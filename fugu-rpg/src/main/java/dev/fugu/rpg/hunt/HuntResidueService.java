package dev.fugu.rpg.hunt;

import dev.fugu.api.item.BossResidueCatalog;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * ハント残滓の付与と保留配布（B-251 Slice 1・レーン A1、敵対的パトロール P1-2 是正）。
 *
 * <p>配送は FuguCore メールボックス（{@link HuntResidueMailbox}、冪等キー
 * {@code hunt-residue-mail:<encounterId>:<uuid>:<residueId>:base|mvp}）を第一経路とし、
 * 「配布→保存」の窓をなくす。{@code DELIVERED} 確定後にローカル冪等マークと日次枠を記録して
 * 同期保存する。メール配送が確定しない場合（利用不可・拒否・結果不明）は成功扱いにせず、
 * 保留トークンを**先に同期永続化**してから通知する（保存失敗時は警告＋無通知で未確定のまま）。
 * インベントリ直接配布はメールボックス利用不可時のフォールバックに限定し、その場合も
 * 保留の永続化が先行する。地面ドロップはしない。
 * 旧形式保留（Base64 ItemStack 文字列）は初回配送時に新形式トークンへ移行し、
 * 同一トークンからは決定的なメールキーで二重配送を防ぐ。</p>
 */
public final class HuntResidueService {
    /** 復元不能な保留を退避するまでの再試行回数（P2-4）。 */
    static final int MAX_PENDING_DECODE_ATTEMPTS = 3;

    /** EXPLICIT_REJECTED の保留を退避するまでの再試行回数（P2-3・恒久拒否のみ。一時障害は退避しない）。 */
    static final int MAX_REJECTED_ATTEMPTS = 5;

    private final JavaPlugin plugin;
    private final HuntResidueStore store;
    private final Logger logger;
    private final HuntResidueMailbox mailbox;
    private final Path dataFolder;
    private final Function<UUID, Player> playerLookup;
    private final Function<BossResidueCatalog.Residue, Optional<ItemStack>> itemFactory;

    public HuntResidueService(JavaPlugin plugin) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.store = new HuntResidueStore(new File(plugin.getDataFolder(), HuntResidueStore.FILE_NAME), logger);
        this.mailbox = new HuntResidueMailbox(plugin);
        this.dataFolder = plugin.getDataFolder().toPath();
        this.playerLookup =
                playerId -> {
                    try {
                        return Bukkit.getPlayer(playerId);
                    } catch (Throwable ignored) {
                        return null;
                    }
                };
        this.itemFactory = HuntResidueItems::create;
        wireDelayedScheduler();
    }

    HuntResidueService(
            Logger logger,
            HuntResidueStore store,
            HuntResidueMailbox mailbox,
            Path dataFolder,
            Function<UUID, Player> playerLookup,
            Function<BossResidueCatalog.Residue, Optional<ItemStack>> itemFactory) {
        this.plugin = null;
        this.logger = logger == null ? Logger.getLogger(HuntResidueService.class.getName()) : logger;
        this.store = Objects.requireNonNull(store, "store");
        this.mailbox = mailbox;
        this.dataFolder = dataFolder != null ? dataFolder : store.file().getParent();
        this.playerLookup = playerLookup != null ? playerLookup : id -> null;
        this.itemFactory = itemFactory != null ? itemFactory : HuntResidueItems::create;
    }

    /** デバウンス後の書込をBukkit非同期スケジューラで実行する（実行時に解決し、構築時は触らない）。 */
    private void wireDelayedScheduler() {
        if (plugin == null || store == null) {
            return;
        }
        store.setDelayedScheduler(
                (task, delayMillis) -> {
                    long ticks = Math.max(1L, delayMillis / 50L);
                    org.bukkit.scheduler.BukkitTask scheduled =
                            plugin.getServer()
                                    .getScheduler()
                                    .runTaskLaterAsynchronously(plugin, task, ticks);
                    return scheduled::cancel;
                });
    }

    /**
     * 計画件数の分だけ配布を試み、実際に成功した件数を返す。
     * {@code deliverOne} は対象インデックスを受け取り、配布に成功したら {@code true} を返す。
     */
    static int deliverPlannedItems(int plannedCount, java.util.function.IntPredicate deliverOne) {
        if (plannedCount <= 0 || deliverOne == null) {
            return 0;
        }
        int delivered = 0;
        for (int i = 0; i < plannedCount; i++) {
            if (deliverOne.test(i)) {
                delivered++;
            }
        }
        return delivered;
    }

    /**
     * 参加者ごとに付与処理を例外隔離して実行する。
     * 1人の例外は {@code onError} へ渡して記録し、後続参加者の処理を継続する。
     * 正常に完了した人数を返す。null要素は記録せずスキップする。
     */
    static int grantForEligibleIsolated(
            List<UUID> eligible, Consumer<UUID> perPlayer, BiConsumer<UUID, Throwable> onError) {
        if (eligible == null || perPlayer == null) {
            return 0;
        }
        int succeeded = 0;
        for (UUID playerId : eligible) {
            if (playerId == null) {
                continue;
            }
            try {
                perPlayer.accept(playerId);
                succeeded++;
            } catch (Throwable ex) {
                if (onError != null) {
                    try {
                        onError.accept(playerId, ex);
                    } catch (Throwable ignored) {
                        // 記録側の失敗で後続参加者を止めない。
                    }
                }
            }
        }
        return succeeded;
    }

    public HuntResidueStore store() {
        return store;
    }

    /**
     * 討伐成功時の残滓付与。参加資格者ごとに planar の基本/MVP内訳を種別単位で配送し、
     * 冪等キーは encounter × player × residue × kind。配送失敗時は確定済みにせず、
     * 保留トークンを先に永続化した場合のみ確定する（P2-1）。
     */
    public void grantOnDefeat(
            String encounterId,
            String bossId,
            List<UUID> eligible,
            Optional<UUID> damageMvp,
            Optional<UUID> supportMvp) {
        if (encounterId == null || encounterId.isBlank() || eligible == null || eligible.isEmpty()) {
            return;
        }
        Optional<BossResidueCatalog.Residue> resolved = HuntResidueGrantPlanner.resolveHuntResidue(bossId);
        if (resolved.isEmpty()) {
            return;
        }
        BossResidueCatalog.Residue residue = resolved.get();
        String todayKey = HuntResidueDayKey.currentDayKey();
        AtomicBoolean changed = new AtomicBoolean(false);
        grantForEligibleIsolated(
                eligible,
                playerId -> {
                    if (grantForPlayer(
                            encounterId, residue, todayKey, playerId, damageMvp, supportMvp)) {
                        changed.set(true);
                    }
                },
                (playerId, ex) ->
                        logger.log(
                                Level.WARNING,
                                "hunt residue grant failed player=" + playerId
                                        + " encounter=" + encounterId
                                        + " boss=" + residue.bossId(),
                                ex));
        if (changed.get() || store.isDirty()) {
            if (!store.saveAsync()) {
                logger.log(
                        Level.WARNING,
                        "hunt residue async save scheduling failed encounter=" + encounterId
                                + "; dirty state retained for next flush retry");
            }
        }
    }

    private enum SlotOutcome {
        MAILBOX_DELIVERED,
        PENDING_SAVED,
        FAILED,
        ALREADY
    }

    /** 1参加者分の付与。何れかの種別で新規に確定/退避したら {@code true}。 */
    private boolean grantForPlayer(
            String encounterId,
            BossResidueCatalog.Residue residue,
            String todayKey,
            UUID playerId,
            Optional<UUID> damageMvp,
            Optional<UUID> supportMvp) {
        boolean mvp =
                (damageMvp != null && damageMvp.filter(playerId::equals).isPresent())
                        || (supportMvp != null && supportMvp.filter(playerId::equals).isPresent());
        int already = store.grantedToday(playerId, residue.bossId(), todayKey);
        int roll = ThreadLocalRandom.current().nextInt(100);
        HuntResidueGrantPlanner.Plan plan =
                HuntResidueGrantPlanner.plan(residue, already, mvp, roll);
        int mailboxDelivered = 0;
        int pendingSaved = 0;
        boolean touched = false;
        if (plan.baseCount() > 0) {
            SlotOutcome outcome = processSlot(encounterId, residue, todayKey, playerId, "base");
            if (outcome == SlotOutcome.MAILBOX_DELIVERED) {
                mailboxDelivered++;
            } else if (outcome == SlotOutcome.PENDING_SAVED) {
                pendingSaved++;
            }
            touched |= outcome != SlotOutcome.ALREADY;
        }
        if (plan.mvpCount() > 0) {
            SlotOutcome outcome = processSlot(encounterId, residue, todayKey, playerId, "mvp");
            if (outcome == SlotOutcome.MAILBOX_DELIVERED) {
                mailboxDelivered++;
            } else if (outcome == SlotOutcome.PENDING_SAVED) {
                pendingSaved++;
            }
            touched |= outcome != SlotOutcome.ALREADY;
        }
        Player online = safeLookup(playerId);
        if (online != null && online.isOnline()) {
            if (mailboxDelivered > 0) {
                online.sendMessage(
                        HuntService.PREFIX + "ボス残滓「" + residue.displayName() + "」×" + mailboxDelivered
                                + " を郵便へ送りました: /fugu claim");
            }
            if (pendingSaved > 0) {
                online.sendMessage(
                        HuntService.PREFIX + "郵便が利用できないため、ボス残滓「" + residue.displayName()
                                + "」×" + pendingSaved + " を保留しました（次回ログイン時に再配送します）");
            }
        }
        return touched;
    }

    private Player safeLookup(UUID playerId) {
        try {
            return playerLookup.apply(playerId);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String createEncoded(BossResidueCatalog.Residue residue) {
        Optional<ItemStack> created;
        try {
            created = itemFactory.apply(residue);
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "hunt residue item creation failed boss=" + residue.bossId(), ex);
            return "";
        }
        if (created == null || created.isEmpty()) {
            logger.warning("hunt residue material missing boss=" + residue.bossId());
            return "";
        }
        try {
            return HuntResidueItems.encode(created.get());
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "hunt residue item encode failed boss=" + residue.bossId(), ex);
            return "";
        }
    }

    private SlotOutcome processSlot(
            String encounterId,
            BossResidueCatalog.Residue residue,
            String todayKey,
            UUID playerId,
            String kind) {
        String awardKey =
                HuntResidueMailbox.awardKey(encounterId, playerId, residue.residueId(), kind);
        if (store.hasAwarded(playerId, awardKey)) {
            return SlotOutcome.ALREADY;
        }
        String mailKey = HuntResidueMailbox.mailKey(encounterId, playerId, residue.residueId(), kind);
        String encoded = createEncoded(residue);
        HuntResidueMailbox.DeliveryOutcome outcome =
                encoded.isBlank()
                        ? HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED
                        : deliverViaMailboxOutcome(playerId, mailKey, encoded);
        if (outcome == HuntResidueMailbox.DeliveryOutcome.DELIVERED) {
            // メールボックス側で原子的に確定済み。ローカル確定を記録して同期保存する。
            store.markAwarded(playerId, awardKey, todayKey);
            store.addGranted(playerId, residue.bossId(), todayKey, 1);
            if (!store.save()) {
                logger.log(
                        Level.SEVERE,
                        "Failed saving hunt-residue.yml after mailbox delivery player=" + playerId
                                + " key=" + mailKey
                                + "; mailbox idempotency key prevents duplicate delivery");
            }
            return SlotOutcome.MAILBOX_DELIVERED;
        }
        // DELIVERED以外は成功扱いにせず、保留トークンを先に永続化してから確定する（WAL）。
        logger.log(
                Level.WARNING,
                "hunt residue mailbox delivery not confirmed outcome=" + outcome
                        + " player=" + playerId + " key=" + mailKey
                        + "; falling back to persisted pending (save-first)");
        String token = PendingToken.encode(residue.residueId(), mailKey, encoded);
        store.addPending(playerId, token);
        if (!store.save()) {
            logger.log(
                    Level.SEVERE,
                    "Failed persisting hunt residue pending player=" + playerId
                            + " residue=" + residue.residueId()
                            + " key=" + mailKey
                            + "; NOT marking award, NOT granting daily frame, NOT notifying success");
            return SlotOutcome.FAILED;
        }
        store.markAwarded(playerId, awardKey, todayKey);
        store.addGranted(playerId, residue.bossId(), todayKey, 1);
        if (!store.save()) {
            // P2-4: 第2保存失敗時はダーティを保持したまま（ストア側で未書込時はdirtyを落とさない）
            // 次回flush/書込で必ず再試行する。保留トークンは第1保存で保全済みのため消失はしない。
            logger.log(
                    Level.SEVERE,
                    "Failed saving hunt residue award marks player=" + playerId
                            + " key=" + mailKey
                            + "; pending token is durable, dirty retained for next flush retry");
        }
        return SlotOutcome.PENDING_SAVED;
    }

    private HuntResidueMailbox.DeliveryOutcome deliverViaMailboxOutcome(
            UUID playerId, String mailKey, String encoded) {
        if (mailbox == null) {
            return HuntResidueMailbox.DeliveryOutcome.CORE_UNAVAILABLE;
        }
        try {
            HuntResidueMailbox.DeliveryOutcome outcome = mailbox.deliverByKey(playerId, mailKey, encoded, 1);
            return outcome == null
                    ? HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN
                    : outcome;
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "hunt residue mailbox delivery threw; outcome unknown key=" + mailKey, ex);
            return HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN;
        }
    }

    /**
     * ログイン時の保留再配送。メールボックス経由の保留は同一キーで再送するため冪等。
     * 保留の更新は同期保存が成功した場合のみ成功通知する（保存失敗時は無通知で0を返す）。
     * 復元不能な保留は3回再試行後に退避し、恒久拒否（EXPLICIT_REJECTED）は5回で退避して
     * プレイヤーへサポート連絡を案内する。一時障害（利用不可・結果不明）は退避せず再試行する。
     */
    public int deliverPending(Player player) {
        if (player == null || !player.isOnline() || player.getUniqueId() == null) {
            return 0;
        }
        UUID playerId = player.getUniqueId();
        List<String> pending = store.pendingEncoded(playerId);
        if (pending.isEmpty()) {
            return 0;
        }
        List<String> remaining = new ArrayList<>();
        List<String> retireCandidates = new ArrayList<>();
        List<String> rejectedCandidates = new ArrayList<>();
        int delivered = 0;
        for (int i = 0; i < pending.size(); i++) {
            String token = pending.get(i);
            int rejectedAtt = rejectedAttempts(token);
            String withoutRejected = rejectedOriginal(token);
            int attempts = corruptAttempts(withoutRejected);
            String original = corruptOriginal(withoutRejected);
            ResolvedPending resolved = resolvePending(playerId, original);
            if (resolved == null) {
                int nextAttempts = attempts + 1;
                if (nextAttempts >= MAX_PENDING_DECODE_ATTEMPTS) {
                    logger.log(
                            Level.WARNING,
                            "hunt residue pending token undecodable after " + MAX_PENDING_DECODE_ATTEMPTS
                                    + " attempts player=" + playerId + "; retiring to corrupt-pending file token="
                                    + original);
                    retireCandidates.add(original);
                } else {
                    remaining.add(encodeCorruptAttempts(original, nextAttempts));
                }
                continue;
            }
            BossResidueCatalog.Residue residue = resolved.residue();
            String migratedToken =
                    PendingToken.encode(residue.residueId(), resolved.mailKey(), resolved.encoded());
            String encoded = resolved.encoded();
            HuntResidueMailbox.DeliveryOutcome outcome;
            if (encoded.isBlank()) {
                encoded = createEncoded(residue);
                migratedToken =
                        PendingToken.encode(residue.residueId(), resolved.mailKey(), encoded);
                outcome =
                        encoded.isBlank()
                                ? HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED
                                : deliverViaMailboxOutcome(playerId, resolved.mailKey(), encoded);
            } else {
                outcome = deliverViaMailboxOutcome(playerId, resolved.mailKey(), encoded);
            }
            if (outcome == HuntResidueMailbox.DeliveryOutcome.DELIVERED) {
                delivered++;
                continue;
            }
            if (outcome == HuntResidueMailbox.DeliveryOutcome.CORE_UNAVAILABLE) {
                // インベントリ直接配布フォールバック: 先に保留を永続化してから配布する。
                List<String> prospective = new ArrayList<>(remaining);
                prospective.add(withRejectedAttempts(migratedToken, rejectedAtt));
                prospective.addAll(pending.subList(i + 1, pending.size()));
                store.replacePending(playerId, prospective);
                if (!store.save()) {
                    logger.log(
                            Level.SEVERE,
                            "Failed persisting hunt residue pending before direct delivery player="
                                    + playerId
                                    + "; NOT delivering directly, NOT notifying success");
                    remaining.add(withRejectedAttempts(migratedToken, rejectedAtt));
                    continue;
                }
                ItemStack directStack = decodeOrCreate(residue, resolved.encoded());
                if (directStack == null) {
                    // 符号化済み文字列が壊れている場合は復元不能として試行回数に数える。
                    int nextAttempts = attempts + 1;
                    if (nextAttempts >= MAX_PENDING_DECODE_ATTEMPTS) {
                        retireCandidates.add(original);
                    } else {
                        remaining.add(encodeCorruptAttempts(migratedToken, nextAttempts));
                    }
                    continue;
                }
                Map<Integer, ItemStack> leftover = player.getInventory().addItem(directStack.clone());
                if (leftover == null || leftover.isEmpty()) {
                    delivered++;
                } else {
                    ItemStack rest = leftover.values().stream().findFirst().orElse(directStack);
                    remaining.add(
                            withRejectedAttempts(
                                    PendingToken.encode(
                                            residue.residueId(),
                                            resolved.mailKey(),
                                            HuntResidueItems.encode(rest)),
                                    rejectedAtt));
                }
                continue;
            }
            if (outcome == HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED) {
                // P2-3: 恒久拒否は試行回数を記録し、5回で退避する（一時障害とは分ける）。
                int nextRejected = rejectedAtt + 1;
                if (nextRejected >= MAX_REJECTED_ATTEMPTS) {
                    logger.log(
                            Level.WARNING,
                            "hunt residue pending token explicitly rejected after " + MAX_REJECTED_ATTEMPTS
                                    + " attempts player=" + playerId
                                    + "; retiring to rejected file token=" + migratedToken);
                    rejectedCandidates.add(migratedToken);
                } else {
                    remaining.add(encodeRejectedAttempts(migratedToken, nextRejected));
                }
                continue;
            }
            // OUTCOME_UNKNOWN は一時障害として扱い、退避せず同一メールキーで次回再送する（拒否回数は保持）。
            remaining.add(withRejectedAttempts(migratedToken, rejectedAtt));
        }
        boolean retired = false;
        if (!retireCandidates.isEmpty()) {
            retired = appendCorruptPending(dataFolder, playerId, retireCandidates);
            if (!retired) {
                for (String original : retireCandidates) {
                    remaining.add(encodeCorruptAttempts(original, MAX_PENDING_DECODE_ATTEMPTS));
                }
            }
        }
        boolean rejectedRetired = false;
        if (!rejectedCandidates.isEmpty()) {
            rejectedRetired = appendRejectedPending(dataFolder, playerId, rejectedCandidates);
            if (!rejectedRetired) {
                for (String original : rejectedCandidates) {
                    remaining.add(encodeRejectedAttempts(original, MAX_REJECTED_ATTEMPTS));
                }
            }
        }
        store.replacePending(playerId, remaining);
        if (!store.save()) {
            logger.log(
                    Level.SEVERE,
                    "Failed saving hunt-residue.yml after deliverPending player=" + playerId
                            + "; pending entries retained for idempotent retry");
            return 0;
        }
        if (delivered > 0) {
            player.sendMessage(
                    HuntService.PREFIX + "保留中のボス残滓 ×" + delivered + " を配布しました");
        }
        if (retired || rejectedRetired) {
            player.sendMessage(
                    HuntService.PREFIX
                            + "一部のボス残滓の復元に失敗しました。アイテムを取り戻すためサポートに連絡してください");
        }
        return delivered;
    }

    private ItemStack decodeOrCreate(BossResidueCatalog.Residue residue, String encoded) {
        if (encoded != null && !encoded.isBlank()) {
            return HuntResidueItems.decode(encoded);
        }
        try {
            return itemFactory.apply(residue).orElse(null);
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "hunt residue recreate failed boss=" + residue.bossId(), ex);
            return null;
        }
    }

    /** 保留トークンを残滓定義とメールキーへ解決する。解決できなければ null（復元不能）。 */
    private ResolvedPending resolvePending(UUID playerId, String original) {
        if (original == null || original.isBlank()) {
            return null;
        }
        PendingToken parsed = PendingToken.parse(original);
        Optional<BossResidueCatalog.Residue> byResidue =
                BossResidueCatalog.byResidueId(parsed.residueId());
        if (byResidue.isPresent()) {
            String mailKey = parsed.mailKey() != null
                    ? parsed.mailKey()
                    : legacyMailKey(playerId, original);
            return new ResolvedPending(byResidue.get(), mailKey, parsed.encoded());
        }
        if (parsed.mailKey() != null || parsed.residueId().contains("|")) {
            return null;
        }
        // 旧形式: Base64 ItemStack 文字列（PDCの残滓IDで種別を解決し、新形式へ移行する）。
        ItemStack decoded = HuntResidueItems.decode(original);
        if (decoded == null) {
            return null;
        }
        Optional<BossResidueCatalog.Residue> residue =
                HuntResidueItems.residueIdOf(decoded)
                        .flatMap(BossResidueCatalog::byResidueId)
                        .or(() -> residueForMaterial(decoded.getType()));
        if (residue.isEmpty()) {
            return null;
        }
        return new ResolvedPending(residue.get(), legacyMailKey(playerId, original), original);
    }

    private static Optional<BossResidueCatalog.Residue> residueForMaterial(org.bukkit.Material material) {
        if (material == null) {
            return Optional.empty();
        }
        for (BossResidueCatalog.Residue candidate : BossResidueCatalog.hunt()) {
            if (HuntResidueItems.materialFor(candidate.bossId())
                    .filter(material::equals)
                    .isPresent()) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    /** 旧形式トークン用の決定的メールキー（同一トークン→同一キーで二重配送を防ぐ）。 */
    static String legacyMailKey(UUID playerId, String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((playerId + ":" + token).getBytes(StandardCharsets.UTF_8));
            return "hunt-residue-mail:legacy:" + playerId + ":" + HexFormat.of().formatHex(hash).substring(0, 32);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record ResolvedPending(
            BossResidueCatalog.Residue residue, String mailKey, String encoded) {}

    /**
     * 保留トークン: {@code <residueId>|<mailKey>|<encoded>}（新形式、encodedは空可）。
     * 旧形式は素のBase64文字列、または素の residueId。
     */
    record PendingToken(String residueId, String mailKey, String encoded) {
        static String encode(String residueId, String mailKey, String encoded) {
            return residueId + "|" + (mailKey == null ? "" : mailKey) + "|" + (encoded == null ? "" : encoded);
        }

        static PendingToken parse(String token) {
            if (token == null) {
                return new PendingToken("", null, "");
            }
            if (!token.contains("|")) {
                return new PendingToken(token, null, "");
            }
            String[] parts = token.split("\\|", -1);
            String residueId = parts[0];
            String mailKey = parts.length > 1 && !parts[1].isBlank() ? parts[1] : null;
            StringBuilder encoded = new StringBuilder();
            for (int i = 2; i < parts.length; i++) {
                if (i > 2) {
                    encoded.append('|');
                }
                encoded.append(parts[i]);
            }
            return new PendingToken(residueId, mailKey, encoded.toString());
        }

        @Override
        public String toString() {
            return residueId + "|" + (mailKey == null ? "" : mailKey) + "|" + encoded;
        }
    }

    private static final String CORRUPT_PREFIX = "corrupt:";

    static int corruptAttempts(String token) {
        if (token == null || !token.startsWith(CORRUPT_PREFIX)) {
            return 0;
        }
        int nextColon = token.indexOf(':', CORRUPT_PREFIX.length());
        if (nextColon < 0) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(token.substring(CORRUPT_PREFIX.length(), nextColon)));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    static String corruptOriginal(String token) {
        if (token == null || !token.startsWith(CORRUPT_PREFIX)) {
            return token == null ? "" : token;
        }
        int nextColon = token.indexOf(':', CORRUPT_PREFIX.length());
        return nextColon < 0 ? token : token.substring(nextColon + 1);
    }

    static String encodeCorruptAttempts(String originalToken, int attempts) {
        return CORRUPT_PREFIX + attempts + ":" + originalToken;
    }

    private static final String REJECTED_PREFIX = "rejected:";

    static int rejectedAttempts(String token) {
        if (token == null || !token.startsWith(REJECTED_PREFIX)) {
            return 0;
        }
        int nextColon = token.indexOf(':', REJECTED_PREFIX.length());
        if (nextColon < 0) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(token.substring(REJECTED_PREFIX.length(), nextColon)));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    static String rejectedOriginal(String token) {
        if (token == null || !token.startsWith(REJECTED_PREFIX)) {
            return token == null ? "" : token;
        }
        int nextColon = token.indexOf(':', REJECTED_PREFIX.length());
        return nextColon < 0 ? token : token.substring(nextColon + 1);
    }

    static String encodeRejectedAttempts(String token, int attempts) {
        return REJECTED_PREFIX + attempts + ":" + token;
    }

    static String withRejectedAttempts(String token, int attempts) {
        return attempts > 0 ? encodeRejectedAttempts(token, attempts) : token;
    }

    /** 復元不能な保留を管理者向け退避ファイルへ書く。成功したら {@code true}。 */
    static boolean appendCorruptPending(Path dataFolder, UUID playerId, List<String> tokens) {
        return appendRetireFile(dataFolder, playerId, tokens, "hunt-residue.corrupt-pending-");
    }

    /** 恒久拒否された保留を専用退避ファイルへ書く。成功したら {@code true}。 */
    static boolean appendRejectedPending(Path dataFolder, UUID playerId, List<String> tokens) {
        return appendRetireFile(dataFolder, playerId, tokens, "hunt-residue.rejected-");
    }

    private static boolean appendRetireFile(
            Path dataFolder, UUID playerId, List<String> tokens, String filePrefix) {
        if (dataFolder == null || tokens == null || tokens.isEmpty()) {
            return false;
        }
        try {
            Files.createDirectories(dataFolder);
            Path out = dataFolder.resolve(filePrefix + System.currentTimeMillis() + ".txt");
            StringBuilder body = new StringBuilder();
            for (String token : tokens) {
                body.append("player=").append(playerId).append(" token=").append(token).append('\n');
            }
            Files.writeString(
                    out, body.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            return true;
        } catch (IOException | RuntimeException ex) {
            Logger.getLogger(HuntResidueService.class.getName())
                    .log(Level.WARNING, "hunt residue pending retire write failed prefix=" + filePrefix, ex);
            return false;
        }
    }

    public void flush() {
        store.flush();
    }
}
