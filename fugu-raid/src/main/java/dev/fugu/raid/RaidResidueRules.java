package dev.fugu.raid;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * B-251 レイド残滓付与の純 Java ルール（Bukkit 非依存）。
 *
 * <p>計画書 {@code B-251 §3.2.1} の確定値: レイド 4 ボスは「脱出成功で参加者全員 1・MVP +1・1 日上限なし」。
 * ここでいう「MVP」はリザルト表示（{@code broadcastMvpSummary}）が実際に見せる全カテゴリの MVP
 * （ダメージ/お宝/救助）を指し、表示と付与対象を一致させる。本人 {@code +1} は本人も脱出成功
 * （{@link RaidParticipantState#EXTRACTED}）している場合に限る。
 * 死亡・時間切れ・途中離脱・切断では一切付与しない。</p>
 */
public final class RaidResidueRules {

    /** 付与種別（冪等キーに使う）。 */
    public enum GrantKind {
        BASE,
        MVP
    }

    /** 脱出成功 1 回あたりの基本付与個数。 */
    public static final int BASE_COUNT = 1;
    /** 表示 MVP 各人への追加付与個数（同一人物が複数カテゴリ MVP の場合は 1 回のみ）。 */
    public static final int MVP_EXTRA_COUNT = 1;

    private RaidResidueRules() {}

    /** レイドティアからボス残滓定義を引く（T1 iron_warden / T2 arch_lich / T3 forge_titan / T4 void_sovereign）。 */
    public static Optional<BossResidueCatalog.Residue> residueForTier(RaidTier tier) {
        if (tier == null) {
            return Optional.empty();
        }
        String bossId =
                switch (tier) {
                    case TIER_1 -> "iron_warden";
                    case TIER_2 -> "arch_lich";
                    case TIER_3 -> "forge_titan";
                    case TIER_4 -> "void_sovereign";
                };
        return residueForBossId(bossId);
    }

    /** ボス ID からレイド残滓定義を引く。ハント区分・未知 ID は空（no-op）。 */
    public static Optional<BossResidueCatalog.Residue> residueForBossId(String bossId) {
        return BossResidueCatalog.byBossId(bossId)
                .filter(r -> r.category() == BossResidueCatalog.Category.RAID);
    }

    /** 基本付与があるのは脱出成功（EXTRACTED）のみ。 */
    public static boolean grantsBase(RaidParticipantState state) {
        return state == RaidParticipantState.EXTRACTED;
    }

    /**
     * 精算結果と MVP かどうかから付与種別一覧を決める。脱出成功以外は常に空。
     * MVP 本人が脱出成功している場合のみ {@link GrantKind#BASE} に {@link GrantKind#MVP} を加える。
     */
    public static List<GrantKind> grantsFor(RaidParticipantState state, boolean isDisplayedMvp) {
        if (!grantsBase(state)) {
            return List.of();
        }
        return isDisplayedMvp ? List.of(GrantKind.BASE, GrantKind.MVP) : List.of(GrantKind.BASE);
    }

    /**
     * リザルト表示 MVP 全員のプレイヤー ID（ダメージ/お宝/救助・同一人物は1回）。
     * 選定ロジックは表示側と同一の {@link RaidMvpTracker} に委譲し、二重実装しない。
     */
    public static List<UUID> displayedMvpIds(RaidMvpTracker.MvpSummary summary) {
        return RaidMvpTracker.displayedMvpPlayerIds(summary);
    }

    /** このプレイヤーが表示 MVP（いずれかのカテゴリ）の誰か。 */
    public static boolean isDisplayedMvp(RaidMvpTracker.MvpSummary summary, UUID playerId) {
        return playerId != null && displayedMvpIds(summary).contains(playerId);
    }

    /**
     * MVP 特典の付与対象: 表示MVPのうち精算結果が {@link RaidParticipantState#EXTRACTED} の人だけ
     * （表示順・重複除去済み）。「参加者状態→付与対象」の純関数として単体テスト可能にする。
     */
    public static List<UUID> bonusRecipients(
            RaidMvpTracker.MvpSummary summary, Function<UUID, RaidParticipantState> stateLookup) {
        if (summary == null || stateLookup == null) {
            return List.of();
        }
        List<UUID> recipients = new ArrayList<>();
        for (UUID mvpId : displayedMvpIds(summary)) {
            if (stateLookup.apply(mvpId) == RaidParticipantState.EXTRACTED) {
                recipients.add(mvpId);
            }
        }
        return List.copyOf(recipients);
    }

    /** ティア既定補完（基本付与側と同一規約）: null は {@link RaidTier#TIER_1}。 */
    public static RaidTier effectiveTier(RaidTier tier) {
        return tier != null ? tier : RaidTier.TIER_1;
    }

    /** 冪等キー: 同一 runId × 同一プレイヤー × 同一残滓 × 同一種別で二重付与しない。 */
    public static String awardKey(
            String runId, UUID playerId, String residueId, GrantKind kind) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("runId must not be blank");
        }
        if (playerId == null) {
            throw new IllegalArgumentException("playerId must not be null");
        }
        if (residueId == null || residueId.isBlank()) {
            throw new IllegalArgumentException("residueId must not be blank");
        }
        if (kind == null) {
            throw new IllegalArgumentException("kind must not be null");
        }
        return "raid-residue:" + runId + ":" + playerId + ":" + residueId + ":" + kind.name().toLowerCase();
    }

    /** メールボックス側の冪等キー（ローカル冪等キーと別系統で、Core 側でも一意に二重配送を防ぐ）。 */
    public static String mailKey(
            String runId, UUID playerId, String residueId, GrantKind kind) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("runId must not be blank");
        }
        if (playerId == null) {
            throw new IllegalArgumentException("playerId must not be null");
        }
        if (residueId == null || residueId.isBlank()) {
            throw new IllegalArgumentException("residueId must not be blank");
        }
        if (kind == null) {
            throw new IllegalArgumentException("kind must not be null");
        }
        return "raid-residue-mail:"
                + runId
                + ":"
                + playerId
                + ":"
                + residueId
                + ":"
                + kind.name().toLowerCase();
    }
}
