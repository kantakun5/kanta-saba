package dev.fugu.raid;

import dev.fugu.api.item.BossResidueCatalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-251 レイド残滓の付与サービス（P4 是正: WAL 順序の是正＋メールボックス配送）。
 *
 * <p>付与条件は {@link RaidResidueRules} が正本。配送は FuguCore メールボックス
 * （{@link RaidMailboxFallback#deliverByKey(UUID, String, String, int)}、冪等キー
 * {@code raid-residue-mail:<runId>:<uuid>:<residueId>:base|mvp}）を第一経路とし、
 * 「配布してから保存」の窓（消失・再配布の両方）をなくす。メールボックスが利用できない場合のみ
 * 保留リストへフォールバックするが、その場合も「先に永続化（{@code save}）→成功時のみ通知」の順で行い、
 * 保存失敗時は保留と冪等キーを巻き戻して再試行可能にし、成功扱いにしない。保留分の再配送も
 * 同一メールボックスキーで行うため、再ログイン・再起動をまたいでも二重配送にならない
 * （地面ドロップはしない）。旧形式保留の直接配布は、配布前に除去を永続化してから行う。</p>
 */
public final class RaidResidueService {
    private final Logger logger;
    private final RaidResidueStore store;
    private final RaidMailboxFallback mailbox;

    public RaidResidueService(JavaPlugin plugin, RaidResidueStore store, RaidMailboxFallback mailbox) {
        this(
                Objects.requireNonNull(plugin, "plugin").getLogger(),
                Objects.requireNonNull(store, "store"),
                mailbox);
    }

    public RaidResidueService(Logger logger, RaidResidueStore store, RaidMailboxFallback mailbox) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.store = Objects.requireNonNull(store, "store");
        this.mailbox = mailbox;
    }

    public RaidResidueStore store() {
        return store;
    }

    /**
     * 脱出成功したプレイヤーへ基本残滓 1 個を付与する。
     *
     * @return 配送確定（メールボックス DELIVERED）または保留の永続化成功で {@code true}。
     *     失敗・中断・重複・対象外ティア・保存/配送失敗は {@code false}（成功通知も行わない）
     */
    public boolean grantBaseOnExtracted(
            Player player, String runId, RaidTier tier, RaidParticipantState state) {
        if (player == null || !RaidResidueRules.grantsBase(state)) {
            return false;
        }
        return grantOne(player, player.getUniqueId(), runId, tier, RaidResidueRules.GrantKind.BASE);
    }

    /**
     * 表示 MVP 本人への追加 1 個。ラン終了時（全員精算後）に表示MVP全員分を呼ぶ想定で、
     * 本人が脱出成功していない場合は付与しない。同一人物の重複呼び出しは冪等キーで無効化される。
     */
    public boolean grantMvpBonus(String runId, RaidTier tier, UUID mvpPlayerId, boolean mvpExtracted) {
        if (mvpPlayerId == null || !mvpExtracted) {
            return false;
        }
        Player online = null;
        try {
            online = Bukkit.getPlayer(mvpPlayerId);
        } catch (Throwable ignored) {
            online = null;
        }
        return grantOne(online, mvpPlayerId, runId, tier, RaidResidueRules.GrantKind.MVP);
    }

    /**
     * ログイン時の保留再配送。メールボックス経由の保留は同一キーで再送するため冪等
     * （旧形式の素の residueId 保留はインベントリ直接配布へフォールバックするが、
     * 配布前に除去を永続化する）。未知の residueId は退避ファイルへ記録してから除去し、
     * 記録できなければ保留として残す。
     * 配送できた個数を返し、保留の更新は保存が成功した場合のみ成功通知する。
     */
    public int deliverPending(Player player) {
        if (player == null || player.getUniqueId() == null) {
            return 0;
        }
        UUID uuid = player.getUniqueId();
        List<String> pending = store.pendingOf(uuid);
        if (pending.isEmpty()) {
            return 0;
        }
        List<String> remaining = new ArrayList<>();
        List<String> unknownCandidates = new ArrayList<>();
        int delivered = 0;
        for (int index = 0; index < pending.size(); index++) {
            String token = pending.get(index);
            PendingToken parsed = PendingToken.parse(token);
            BossResidueCatalog.Residue residue =
                    BossResidueCatalog.byResidueId(parsed.residueId()).orElse(null);
            if (residue == null) {
                // 無言で永久破棄しない: 末尾の退避記録が成功するまで保留として残し、
                // 記録成功後に除去する（記録失敗時は保留維持で消失させない）。
                logger.warning(
                        "Unknown pending raid residue id="
                                + parsed.residueId()
                                + " player="
                                + uuid
                                + "; recording to retire file before dropping");
                remaining.add(token);
                unknownCandidates.add(token);
                continue;
            }
            if (parsed.mailKey() != null) {
                if (deliverViaMailbox(uuid, parsed.mailKey(), residue)) {
                    delivered++;
                } else {
                    remaining.add(token);
                }
            } else {
                // 旧形式直接配布: 「除去保存→配布」の順にする。配布前に pending 除去を
                // 永続化できない場合は配布せず保留を維持する（保存失敗＋再起動での二重付与を防ぐ）。
                List<String> prospective = new ArrayList<>(remaining);
                prospective.addAll(pending.subList(index + 1, pending.size()));
                store.replacePending(uuid, prospective);
                if (!store.save()) {
                    logger.log(
                            Level.SEVERE,
                            "Failed persisting raid residue pending removal before direct delivery player="
                                    + uuid
                                    + " residue="
                                    + residue.residueId()
                                    + "; NOT delivering directly, token retained pending");
                    remaining.add(token);
                    continue;
                }
                if (deliverDirect(player, residue)) {
                    delivered++;
                } else {
                    // 配布失敗・残りは再格納して直ちに永続化する（失敗時は末尾保存で再試行）。
                    remaining.add(token);
                    List<String> restore = new ArrayList<>(remaining);
                    restore.addAll(pending.subList(index + 1, pending.size()));
                    store.replacePending(uuid, restore);
                    if (!store.save()) {
                        logger.log(
                                Level.SEVERE,
                                "Failed re-persisting raid residue pending after direct delivery failure player="
                                        + uuid
                                        + " residue="
                                        + residue.residueId()
                                        + "; token retained in memory for final save retry");
                    }
                }
            }
        }
        if (!unknownCandidates.isEmpty()) {
            if (appendUnknownPendingRecord(uuid, unknownCandidates)) {
                for (String unknownToken : unknownCandidates) {
                    remaining.remove(unknownToken);
                }
                logger.warning(
                        "Retired unknown pending raid residues to retire file player="
                                + uuid
                                + " count="
                                + unknownCandidates.size());
            } else {
                logger.log(
                        Level.SEVERE,
                        "Failed recording unknown pending raid residues player="
                                + uuid
                                + "; tokens retained pending so they are not lost");
            }
        }
        store.replacePending(uuid, remaining);
        if (!store.save()) {
            // メールボックス送達済みトークンがディスクに残っても、同一 mailKey の冪等性により
            // 次回ログイン時の再送で二重付与にはならない（Core 側が同一キーを1回だけコミット）。
            // 旧形式直接配布分は配布前に除去を永続化済みのため、ディスク上の保留からは消えている。
            logger.log(
                    Level.SEVERE,
                    "Failed saving raid-residue.yml after deliverPending player="
                            + player.getName()
                            + "; pending entries retained for idempotent retry");
            return 0;
        }
        if (delivered > 0) {
            player.sendMessage(
                    "§6[ボス残滓] §a保留されていたボス残滓 x" + delivered + " の再配送を受け取りました！");
        }
        return delivered;
    }

    /**
     * 未知 residueId の保留トークンを退避ファイルへ追記する。成功したら {@code true}。
     * 記録できなかった保留は呼び出し側で保留のまま保持し、消失させない。
     */
    private boolean appendUnknownPendingRecord(UUID playerId, List<String> tokens) {
        Path storePath = store.storeFile();
        Path parent = storePath == null ? null : storePath.getParent();
        if (parent == null || tokens == null || tokens.isEmpty()) {
            return false;
        }
        try {
            Files.createDirectories(parent);
            Path out = parent.resolve("raid-residue.unknown-pending.txt");
            StringBuilder body = new StringBuilder();
            for (String token : tokens) {
                body.append("player=").append(playerId).append(" token=").append(token).append('\n');
            }
            Files.writeString(
                    out,
                    body.toString(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed recording unknown raid residue pending player=" + playerId, ex);
            return false;
        }
    }

    /** {@code onDisable} 用 flush。 */
    public boolean flush() {
        return store.save();
    }

    private boolean grantOne(
            Player player, UUID playerId, String runId, RaidTier tier, RaidResidueRules.GrantKind kind) {
        if (playerId == null || runId == null || runId.isBlank()) {
            return false;
        }
        BossResidueCatalog.Residue residue = RaidResidueRules.residueForTier(tier).orElse(null);
        if (residue == null) {
            return false;
        }
        String awardKey =
                RaidResidueRules.awardKey(runId, playerId, residue.residueId(), kind);
        if (!store.tryClaimAward(awardKey)) {
            return false;
        }
        String mailKey =
                RaidResidueRules.mailKey(runId, playerId, residue.residueId(), kind);
        RaidMailboxFallback.DeliveryOutcome outcome = deliverViaMailboxOutcome(playerId, mailKey, residue);
        if (outcome == RaidMailboxFallback.DeliveryOutcome.DELIVERED) {
            // メールボックス側で原子的に確定済み。ローカル冪等キーの保存失敗時は警告のみ
            // （再付与経路はセッション一-shot＋同一メールボックスキーで二重化しない）。
            if (!store.save()) {
                logger.log(
                        Level.SEVERE,
                        "Failed saving raid-residue.yml after mailbox delivery kind="
                                + kind
                                + " runId="
                                + runId
                                + " player="
                                + playerId
                                + "; mailbox idempotency key prevents duplicate delivery");
            }
            if (player != null && player.isOnline()) {
                String label = kind == RaidResidueRules.GrantKind.MVP ? "MVP特典: " : "";
                player.sendMessage(
                        "§6[ボス残滓] §e"
                                + label
                                + residue.displayName()
                                + " x1 を郵便へ送りました: /fugu claim");
            }
            return true;
        }
        // DELIVERED 以外（Core停止・拒否・結果不明）は成功扱いにせず、永続化先行で保留へ倒す。
        return fallbackToPending(player, playerId, residue, mailKey, awardKey, kind, outcome);
    }

    private boolean fallbackToPending(
            Player player,
            UUID playerId,
            BossResidueCatalog.Residue residue,
            String mailKey,
            String awardKey,
            RaidResidueRules.GrantKind kind,
            RaidMailboxFallback.DeliveryOutcome outcome) {
        logger.log(
                Level.WARNING,
                "Raid residue mailbox delivery not confirmed outcome="
                        + outcome
                        + " kind="
                        + kind
                        + " player="
                        + playerId
                        + " key="
                        + mailKey
                        + "; falling back to persisted pending (save-first)");
        String token = PendingTokenCodec.encode(residue.residueId(), mailKey);
        store.addPending(playerId, token);
        if (!store.save()) {
            // 保存失敗時は award キーと追加した pending を巻き戻し、再試行可能にする。
            // この巻き戻しがないと、後続の flush で award キーだけ（または保留なしで）が
            // 永続化され、残滓が永久に失われる（B-251 パトロール）。
            store.removePending(playerId, token);
            store.removeAwarded(awardKey);
            logger.log(
                    Level.SEVERE,
                    "Failed persisting raid residue pending player="
                            + playerId
                            + " residue="
                            + residue.residueId()
                            + "; rolled back pending token and award key;"
                            + " NOT notifying success");
            return false;
        }
        if (player != null && player.isOnline()) {
            player.sendMessage(
                    "§e[ボス残滓] 郵便が利用できないため、"
                            + residue.displayName()
                            + " を保留しました（次回ログイン時に再配送します）。");
        }
        return true;
    }

    private boolean deliverViaMailbox(UUID playerId, String mailKey, BossResidueCatalog.Residue residue) {
        return deliverViaMailboxOutcome(playerId, mailKey, residue)
                == RaidMailboxFallback.DeliveryOutcome.DELIVERED;
    }

    private RaidMailboxFallback.DeliveryOutcome deliverViaMailboxOutcome(
            UUID playerId, String mailKey, BossResidueCatalog.Residue residue) {
        if (mailbox == null) {
            return RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE;
        }
        String itemB64;
        try {
            ItemStack stack = RaidResidueItems.createResidue(residue);
            itemB64 = Base64.getEncoder().encodeToString(stack.serializeAsBytes());
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "Failed creating raid residue " + residue.residueId(), ex);
            return RaidMailboxFallback.DeliveryOutcome.EXPLICIT_REJECTED;
        }
        try {
            RaidMailboxFallback.DeliveryOutcome outcome =
                    mailbox.deliverByKey(playerId, mailKey, itemB64, 1);
            return outcome == null ? RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN : outcome;
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.WARNING, "Raid residue mailbox delivery threw; outcome unknown key=" + mailKey, ex);
            return RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN;
        }
    }

    /** 旧形式保留（素の residueId）の直接配布。残滓は地面に落とさない（失敗時は保留のまま）。 */
    private boolean deliverDirect(Player player, BossResidueCatalog.Residue residue) {
        if (player == null || !player.isOnline() || player.getInventory() == null) {
            return false;
        }
        ItemStack stack;
        try {
            stack = RaidResidueItems.createResidue(residue);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "Failed creating raid residue " + residue.residueId(), ex);
            return false;
        }
        HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
        return leftover == null || leftover.isEmpty();
    }

    /**
     * 保留トークン: {@code <residueId>|<mailKey>}（新形式）/ {@code <residueId>}（旧形式・直接配布）。
     */
    private record PendingToken(String residueId, String mailKey) {
        static PendingToken parse(String token) {
            if (token == null) {
                return new PendingToken("", null);
            }
            int idx = token.indexOf('|');
            if (idx < 0) {
                return new PendingToken(token, null);
            }
            String residueId = token.substring(0, idx);
            String mailKey = token.substring(idx + 1);
            return new PendingToken(residueId, mailKey.isBlank() ? null : mailKey);
        }
    }

    private static final class PendingTokenCodec {
        private PendingTokenCodec() {}

        static String encode(String residueId, String mailKey) {
            return residueId + "|" + mailKey;
        }
    }
}
