package dev.fugu.companion.client.life;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure display model for {@code FuguLifeScreen} (design §6.1). All values are pass-through
 * conversions of server-supplied numbers; no new balance values are introduced here.
 * Economy amounts stay in {@code minor} units (1 C = 100 minor, {@code fugu-life-core} convention).
 */
public record LifeScreenModel(
        List<LifeRosterView> roster,
        List<SkillSlotView> skillSlots,
        List<QuestRowView> quests,
        EconomyView economy,
        List<MilestoneRowView> milestones,
        SettingsFlagsView settings,
        String dayKey,
        long stateVersion) {

    public static final LifeScreenModel EMPTY =
            new LifeScreenModel(
                    List.of(),
                    List.of(),
                    List.of(),
                    new EconomyView(0L, 0L, 0, false, false),
                    List.of(),
                    new SettingsFlagsView(true, 0, false, -1, 0L),
                    "",
                    0L);

    public LifeScreenModel {
        roster = copyNonNull(roster);
        skillSlots = copyNonNull(skillSlots);
        quests = copyNonNull(quests);
        economy = economy == null ? EMPTY.economy() : economy;
        milestones = copyNonNull(milestones);
        settings = settings == null ? EMPTY.settings() : settings;
        dayKey = dayKey == null ? "" : dayKey;
        stateVersion = Math.max(0L, stateVersion);
    }

    public static LifeScreenModel empty() {
        return EMPTY;
    }

    public Optional<LifeRosterView> rosterForJob(int jobId) {
        return roster.stream().filter(r -> r.jobId() == jobId).findFirst();
    }

    /** Main jobs in main-slot order (slot 1 first). */
    public List<LifeRosterView> mainJobs() {
        List<LifeRosterView> out = new ArrayList<>();
        for (LifeRosterView row : roster) {
            if (row.main()) {
                out.add(row);
            }
        }
        out.sort(Comparator.comparingInt(LifeRosterView::mainSlot));
        return List.copyOf(out);
    }

    public List<Integer> mainJobIds() {
        return mainJobs().stream().map(LifeRosterView::jobId).toList();
    }

    public List<SkillSlotView> skillSlotsForJob(int jobId) {
        return skillSlots.stream().filter(s -> s.jobId() == jobId).toList();
    }

    public Optional<QuestRowView> questBySlot(int slot) {
        return quests.stream().filter(q -> q.slot() == slot).findFirst();
    }

    public List<QuestRowView> claimableQuests() {
        return quests.stream().filter(QuestRowView::claimable).toList();
    }

    public List<QuestRowView> rerollableQuests() {
        return quests.stream().filter(QuestRowView::rerollable).toList();
    }

    public List<MilestoneRowView> claimableMilestones() {
        return milestones.stream().filter(MilestoneRowView::claimable).toList();
    }

    private static <T> List<T> copyNonNull(List<T> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().filter(Objects::nonNull).toList();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double fraction(long numerator, long denominator) {
        if (denominator <= 0L) {
            return 0.0;
        }
        double v = (double) numerator / (double) denominator;
        return Math.max(0.0, Math.min(1.0, v));
    }

    /** Quest tier (§3.6 enum: {@code 0=BEGINNER, 1=INTERMEDIATE, 2=EXPERT}). */
    public enum QuestTier {
        BEGINNER(0, "初級"),
        INTERMEDIATE(1, "中級"),
        EXPERT(2, "熟練");

        private final int wire;
        private final String label;

        QuestTier(int wire, String label) {
            this.wire = wire;
            this.label = label;
        }

        public int wire() {
            return wire;
        }

        public String label() {
            return label;
        }

        public static QuestTier fromWire(int wire) {
            return switch (clamp(wire, 0, 2)) {
                case 1 -> INTERMEDIATE;
                case 2 -> EXPERT;
                default -> BEGINNER;
            };
        }

        public static String labelOfWire(int wire) {
            return fromWire(wire).label();
        }
    }

    /** Quest status (§3.6 enum {@code 0..5}). */
    public enum QuestStatus {
        ACTIVE(0, "進行中"),
        COMPLETED(1, "完了（受取可能）"),
        CLAIMING(2, "受取中"),
        CLAIMED(3, "受取済み"),
        UNKNOWN_PENDING(4, "不明（保留）"),
        QUARANTINED(5, "隔離中");

        private final int wire;
        private final String label;

        QuestStatus(int wire, String label) {
            this.wire = wire;
            this.label = label;
        }

        public int wire() {
            return wire;
        }

        public String label() {
            return label;
        }

        /** Status for a wire value, or {@code null} when outside {@code 0..5}. */
        public static QuestStatus fromWireOrNull(int wire) {
            for (QuestStatus s : values()) {
                if (s.wire == wire) {
                    return s;
                }
            }
            return null;
        }
    }

    /** Milestone status (§3.6 enum {@code 0..5}). */
    public enum MilestoneStatus {
        LOCKED(0, "ロック中"),
        CLAIMABLE(1, "受取可能"),
        CLAIMING(2, "受取中"),
        CLAIMED(3, "受取済み"),
        UNKNOWN_PENDING(4, "不明（保留）"),
        QUARANTINED(5, "隔離中");

        private final int wire;
        private final String label;

        MilestoneStatus(int wire, String label) {
            this.wire = wire;
            this.label = label;
        }

        public int wire() {
            return wire;
        }

        public String label() {
            return label;
        }

        public static MilestoneStatus fromWireOrNull(int wire) {
            for (MilestoneStatus s : values()) {
                if (s.wire == wire) {
                    return s;
                }
            }
            return null;
        }
    }

    /** Wand ghost preview mode (§3.6 enum {@code 0=OFF, 1=OUTLINE, 2=FULL_GHOST}). */
    public enum WandPreviewMode {
        OFF(0, "オフ"),
        OUTLINE(1, "輪郭のみ"),
        FULL_GHOST(2, "ゴースト表示");

        private final int wire;
        private final String label;

        WandPreviewMode(int wire, String label) {
            this.wire = wire;
            this.label = label;
        }

        public int wire() {
            return wire;
        }

        public String label() {
            return label;
        }

        public static WandPreviewMode fromWire(int wire) {
            return switch (clamp(wire, 0, 2)) {
                case 1 -> OUTLINE;
                case 2 -> FULL_GHOST;
                default -> OFF;
            };
        }
    }

    /**
     * One job card in the roster tab. {@code mainSlot} is {@code -1} for non-mains,
     * otherwise {@code 0} (main slot 1) or {@code 1} (main slot 2).
     */
    public record LifeRosterView(
            int jobId,
            int level,
            int rankTier,
            long xpInLevel,
            long xpToNext,
            boolean main,
            int mainSlot) {

        public LifeRosterView {
            level = clamp(level, 1, 100);
            rankTier = clamp(rankTier, 1, 10);
            xpInLevel = Math.max(0L, xpInLevel);
            xpToNext = Math.max(0L, xpToNext);
            mainSlot = main ? clamp(mainSlot, 0, 1) : -1;
        }

        public static LifeRosterView of(
                int jobId, int level, int rankTier, long xpInLevel, long xpToNext,
                boolean main, int mainSlot) {
            return new LifeRosterView(jobId, level, rankTier, xpInLevel, xpToNext, main, mainSlot);
        }

        /** Derives {@code main}/{@code mainSlot} from the server main-job id list. */
        public static LifeRosterView of(
                int jobId, int level, int rankTier, long xpInLevel, long xpToNext,
                List<Integer> mainJobIds) {
            int idx = mainJobIds == null ? -1 : mainJobIds.indexOf(jobId);
            return new LifeRosterView(
                    jobId, level, rankTier, xpInLevel, xpToNext, idx >= 0, Math.max(-1, idx));
        }

        public LifeJob job() {
            return LifeJob.fromOrdinal(jobId);
        }

        public String jobName() {
            return LifeJob.japaneseNameOf(jobId);
        }

        public String rankTitle() {
            return rankTitleForTier(rankTier);
        }

        public String directCommand() {
            return LifeJob.directCommandOf(jobId);
        }

        public String directCommandDisplay() {
            String cmd = directCommand();
            return cmd.isEmpty() ? "" : "/" + cmd;
        }

        public List<String> directCommands() {
            LifeJob job = job();
            return job == null ? List.of() : job.directCommands();
        }

        public boolean isMaxLevel() {
            return level >= 100;
        }

        /** XP progress {@code 0.0..1.0}; {@code 1.0} at Lv100. */
        public double xpFraction() {
            if (isMaxLevel()) {
                return 1.0;
            }
            return fraction(xpInLevel, xpToNext);
        }

        public int xpPercent() {
            return (int) Math.round(xpFraction() * 100.0);
        }

        public String levelLabel() {
            return "Lv" + level;
        }

        /**
         * Main/sub tag for the skills header (B-284): main jobs show the +20%
         * work reward/XP bonus, non-mains show the 50% work-XP rate.
         */
        public String mainTagLabel() {
            return main ? "（メイン +20%）" : "（サブ XP 50%）";
        }

        /** Main/sub tag for the left dock, including the 1-based main slot for mains. */
        public String mainSlotTagLabel() {
            return main ? "（メイン" + (mainSlot + 1) + " +20%）" : "（サブ XP 50%）";
        }

        /** Rank title for a tier {@code 1..10} (mirrors {@code LifeXpCurve.rankTitle}). */
        public static String rankTitleForTier(int rankTier) {
            return switch (clamp(rankTier, 1, 10)) {
                case 1 -> "見習い";
                case 2 -> "徒弟";
                case 3 -> "一人前";
                case 4 -> "熟練";
                case 5 -> "匠";
                case 6 -> "達人";
                case 7 -> "巨匠";
                case 8 -> "師範";
                case 9 -> "伝説";
                default -> "究極";
            };
        }

        /** Rank tier for a level (mirrors {@code LifeXpCurve.rankTier}). */
        public static int rankTierForLevel(int level) {
            int lv = clamp(level, 1, 100);
            if (lv < 10) {
                return 1;
            }
            if (lv < 80) {
                return (lv / 10) + 1;
            }
            if (lv < 100) {
                return 9;
            }
            return 10;
        }

        public static String rankTitleForLevel(int level) {
            return rankTitleForTier(rankTierForLevel(level));
        }
    }

    /** One active-skill slot assignment row (slots are {@code 1..2}, ordinals {@code 0..1}). */
    public record SkillSlotView(int jobId, int slot, int skillOrdinal, boolean unlocked) {

        public SkillSlotView {
            slot = clamp(slot, 1, 2);
            skillOrdinal = clamp(skillOrdinal, 0, 1);
        }

        public static SkillSlotView of(int jobId, int slot, int skillOrdinal, boolean unlocked) {
            return new SkillSlotView(jobId, slot, skillOrdinal, unlocked);
        }

        /** Unlock rule: slot 1 always, slot 2 from Lv25. */
        public static SkillSlotView of(int jobId, int slot, int skillOrdinal, int level) {
            int safeSlot = clamp(slot, 1, 2);
            return new SkillSlotView(jobId, safeSlot, skillOrdinal, safeSlot == 1 || level >= 25);
        }

        public String jobName() {
            return LifeJob.japaneseNameOf(jobId);
        }

        /** Resolved skill id ({@code jobId * 2 + skillOrdinal}), or {@code -1} for an invalid job. */
        public int skillId() {
            return LifeJob.isValidOrdinal(jobId) ? jobId * 2 + skillOrdinal : -1;
        }

        public String slotLabel() {
            return "スロット" + slot;
        }

        public boolean isSlot1() {
            return slot == 1;
        }

        public boolean isSlot2() {
            return slot == 2;
        }
    }

    /**
     * One guild-quest row. {@code claimable} mirrors quest status {@code COMPLETED};
     * {@code rerollable} mirrors status {@code ACTIVE} while the daily reroll is unused.
     */
    public record QuestRowView(
            int slot,
            int tier,
            int jobId,
            String templateId,
            int progress,
            int goal,
            long rewardMinor,
            long rewardXp,
            int status,
            boolean claimable,
            boolean rerollable) {

        public QuestRowView {
            slot = clamp(slot, 0, 2);
            tier = clamp(tier, 0, 2);
            templateId = templateId == null ? "" : templateId;
            progress = Math.max(0, progress);
            goal = Math.max(1, goal);
            rewardMinor = Math.max(0L, rewardMinor);
            rewardXp = Math.max(0L, rewardXp);
            status = clamp(status, 0, 5);
        }

        /** Derives claim/reroll availability from the wire status and the daily reroll right. */
        public static QuestRowView of(
                int slot, int tier, int jobId, String templateId, int progress, int goal,
                long rewardMinor, long rewardXp, int status, boolean dailyRerollUsed) {
            boolean claimable = status == QuestStatus.COMPLETED.wire();
            boolean rerollable = status == QuestStatus.ACTIVE.wire() && !dailyRerollUsed;
            return new QuestRowView(
                    slot, tier, jobId, templateId, progress, goal,
                    rewardMinor, rewardXp, status, claimable, rerollable);
        }

        /** Explicit claim/reroll flags supplied by the caller (server-derived). */
        public static QuestRowView withClaimFlags(
                int slot, int tier, int jobId, String templateId, int progress, int goal,
                long rewardMinor, long rewardXp, int status,
                boolean claimable, boolean rerollable) {
            return new QuestRowView(
                    slot, tier, jobId, templateId, progress, goal,
                    rewardMinor, rewardXp, status, claimable, rerollable);
        }

        public String jobName() {
            return LifeJob.japaneseNameOf(jobId);
        }

        public String tierLabel() {
            return QuestTier.labelOfWire(tier);
        }

        public QuestStatus statusEnum() {
            return QuestStatus.fromWireOrNull(status);
        }

        public String statusLabel() {
            QuestStatus s = statusEnum();
            return s == null ? "状態" + status : s.label();
        }

        public boolean isComplete() {
            return goal > 0 && progress >= goal;
        }

        public double progressFraction() {
            return fraction(progress, goal);
        }
    }

    /** Daily economy / progressive-tax display (tax tiers {@code 0=0%, 1=5%, 2=10%}). */
    public record EconomyView(
            long dailyGrossMinor,
            long dailyTaxMinor,
            int taxTier,
            boolean freeSwitchUsedToday,
            boolean hasPendingSwitch) {

        /** 15,000 C in minor. */
        public static final long TAX_TIER1_LIMIT_MINOR = 1_500_000L;
        /** 50,000 C in minor. */
        public static final long TAX_TIER2_LIMIT_MINOR = 5_000_000L;

        public EconomyView {
            dailyGrossMinor = Math.max(0L, dailyGrossMinor);
            dailyTaxMinor = Math.max(0L, dailyTaxMinor);
            taxTier = clamp(taxTier, 0, 2);
        }

        public static EconomyView of(
                long dailyGrossMinor, long dailyTaxMinor, int taxTier,
                boolean freeSwitchUsedToday, boolean hasPendingSwitch) {
            return new EconomyView(
                    dailyGrossMinor, dailyTaxMinor, taxTier, freeSwitchUsedToday, hasPendingSwitch);
        }

        public long netMinor() {
            return Math.max(0L, dailyGrossMinor - dailyTaxMinor);
        }

        public String taxTierLabel() {
            return switch (taxTier) {
                case 1 -> "5%";
                case 2 -> "10%";
                default -> "0%";
            };
        }

        /** Progress through the tax-free bracket (0..15k C), {@code 0.0..1.0}. */
        public double tier1ProgressFraction() {
            return fraction(dailyGrossMinor, TAX_TIER1_LIMIT_MINOR);
        }

        /** Progress through the 5% bracket (15k..50k C), {@code 0.0..1.0}. */
        public double tier2ProgressFraction() {
            return fraction(
                    dailyGrossMinor - TAX_TIER1_LIMIT_MINOR,
                    TAX_TIER2_LIMIT_MINOR - TAX_TIER1_LIMIT_MINOR);
        }

        /** Display hint only; the server decides whether a free switch is accepted. */
        public boolean canFreeSwitchToday() {
            return !freeSwitchUsedToday && !hasPendingSwitch;
        }
    }

    /** One milestone reward row; {@code claimable} mirrors milestone status {@code CLAIMABLE}. */
    public record MilestoneRowView(
            int jobId, int milestoneLevel, long rewardMinor, int status, boolean claimable) {

        public MilestoneRowView {
            milestoneLevel = Math.max(0, milestoneLevel);
            rewardMinor = Math.max(0L, rewardMinor);
            status = clamp(status, 0, 5);
        }

        public static MilestoneRowView of(
                int jobId, int milestoneLevel, long rewardMinor, int status) {
            return new MilestoneRowView(
                    jobId, milestoneLevel, rewardMinor, status,
                    status == MilestoneStatus.CLAIMABLE.wire());
        }

        public static MilestoneRowView withClaimable(
                int jobId, int milestoneLevel, long rewardMinor, int status, boolean claimable) {
            return new MilestoneRowView(jobId, milestoneLevel, rewardMinor, status, claimable);
        }

        public String jobName() {
            return LifeJob.japaneseNameOf(jobId);
        }

        public MilestoneStatus statusEnum() {
            return MilestoneStatus.fromWireOrNull(status);
        }

        public String statusLabel() {
            MilestoneStatus s = statusEnum();
            return s == null ? "状態" + status : s.label();
        }

        /**
         * B-284 main-only rule: a Lv60/80/100 milestone the job has already reached
         * while occupying no main slot stays {@code LOCKED} on the server, so
         * the row is shown as main-only instead of plain locked. {@code Lv10/25/40}
         * rows and unreached rows keep the plain locked label.
         */
        public boolean mainOnly(boolean isMain, int jobLevel) {
            return status == MilestoneStatus.LOCKED.wire()
                    && isMainOnlyMilestoneLevel(milestoneLevel)
                    && !isMain
                    && jobLevel >= milestoneLevel;
        }

        public boolean mainOnly(LifeRosterView roster) {
            return roster != null && mainOnly(roster.main(), roster.level());
        }

        /** Status label honoring the B-284 main-only rule for Lv60/80/100 milestones. */
        public String statusLabel(boolean isMain, int jobLevel) {
            return mainOnly(isMain, jobLevel) ? "メイン限定" : statusLabel();
        }

        public String statusLabel(LifeRosterView roster) {
            return roster == null ? statusLabel() : statusLabel(roster.main(), roster.level());
        }

        public boolean reachedAt(int level) {
            return level >= milestoneLevel;
        }

        /** B-284: Lv60/80/100 milestone rewards are main-only (mirrors the core rule). */
        public static boolean isMainOnlyMilestoneLevel(int level) {
            return level == 60 || level == 80 || level == 100;
        }

        /** Confirmed milestone levels {@code {10, 25, 40, 60, 80, 100}}. */
        public static boolean isMilestoneLevel(int level) {
            return level == 10 || level == 25 || level == 40
                    || level == 60 || level == 80 || level == 100;
        }
    }

    /** Settings and feature-flag display (§3.6 sec6; undefined flag bits are masked out). */
    public record SettingsFlagsView(
            boolean hudEnabled,
            int wandPreviewMode,
            boolean autoConsentDeny,
            int pinnedQuestSlot,
            long featureFlagsMask) {

        public static final long FLAG_PAID_SWITCH = 1L << 0;
        public static final long FLAG_WAND_EXEC = 1L << 1;
        public static final long FLAG_ESCROW = 1L << 2;
        public static final long FLAG_REAL_PAYOUT = 1L << 3;
        public static final long DEFINED_FLAGS_MASK =
                FLAG_PAID_SWITCH | FLAG_WAND_EXEC | FLAG_ESCROW | FLAG_REAL_PAYOUT;

        public SettingsFlagsView {
            wandPreviewMode = clamp(wandPreviewMode, 0, 2);
            pinnedQuestSlot = clamp(pinnedQuestSlot, -1, 2);
            featureFlagsMask = Math.max(0L, featureFlagsMask) & DEFINED_FLAGS_MASK;
        }

        public static SettingsFlagsView of(
                boolean hudEnabled, int wandPreviewMode, boolean autoConsentDeny,
                int pinnedQuestSlot, long featureFlagsMask) {
            return new SettingsFlagsView(
                    hudEnabled, wandPreviewMode, autoConsentDeny, pinnedQuestSlot, featureFlagsMask);
        }

        public WandPreviewMode wandModeEnum() {
            return WandPreviewMode.fromWire(wandPreviewMode);
        }

        public String wandModeLabel() {
            return wandModeEnum().label();
        }

        public boolean hasFeatureFlag(long flagBit) {
            return flagBit != 0L && (featureFlagsMask & flagBit) == flagBit;
        }

        public boolean isPaidSwitchEnabled() {
            return hasFeatureFlag(FLAG_PAID_SWITCH);
        }

        public boolean isWandExecEnabled() {
            return hasFeatureFlag(FLAG_WAND_EXEC);
        }

        public boolean isEscrowEnabled() {
            return hasFeatureFlag(FLAG_ESCROW);
        }

        public boolean isRealPayoutEnabled() {
            return hasFeatureFlag(FLAG_REAL_PAYOUT);
        }

        /** {@code -1} means no quest is pinned. */
        public boolean hasPinnedQuest() {
            return pinnedQuestSlot >= 0;
        }

        public String pinnedSlotLabel() {
            return hasPinnedQuest() ? "依頼枠" + (pinnedQuestSlot + 1) : "なし";
        }
    }
}
