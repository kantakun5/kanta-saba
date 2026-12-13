package dev.fugu.lounge.lifegame.engine;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * B-235 Lane A1: pure-Java model types for the 3D Fugu Life board game.
 *
 * <p>JDK standard library only. No Bukkit / Kyori / economy imports.
 * All nested types are used across the engine package as
 * {@code LifeGameModels.JobType} etc. (static-imported in sibling files).</p>
 */
public final class LifeGameModels {

    private LifeGameModels() {
    }

    /** Deterministic randomness injection point (100% reproducible tests). */
    public interface RandomSource {
        int nextInt(int bound);
    }

    /** Course selection. */
    public enum CourseType {
        SHORT_36(36, "ショート・フグ島サクッと一周編"),
        LONG_68(68, "ロング・フグ大陸 波乱万丈一代記");

        private final int totalSpaces;
        private final String displayName;

        CourseType(int totalSpaces, String displayName) {
            this.totalSpaces = totalSpaces;
            this.displayName = displayName;
        }

        public int totalSpaces() {
            return totalSpaces;
        }

        public String displayName() {
            return displayName;
        }
    }

    /**
     * Rate tier. {@code rMinor} = minor units (1 C = 100 minor) per $1,000 of
     * board-money difference. {@code capMinor} = maximum swing per match.
     */
    public enum RateTier {
        FREE(0L, 0L, "無料"),
        LIGHT(100L, 100_000L, "ライト"),
        STANDARD(500L, 500_000L, "スタンダード"),
        HIGH(2_000L, 2_000_000L, "ハイ"),
        WHALE(5_000L, 5_000_000L, "富豪");

        private final long rMinor;
        private final long capMinor;
        private final String displayName;

        RateTier(long rMinor, long capMinor, String displayName) {
            this.rMinor = rMinor;
            this.capMinor = capMinor;
            this.displayName = displayName;
        }

        public long rMinor() {
            return rMinor;
        }

        public long capMinor() {
            return capMinor;
        }

        /** Cap in whole Fugu Coins (capMinor / 100). */
        public long capCoins() {
            return capMinor / 100L;
        }

        public String displayName() {
            return displayName;
        }
    }

    public enum JobRank {
        APPRENTICE("見習い"),
        SKILLED("熟練"),
        MASTER("マスター");

        private final String displayName;

        JobRank(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        public JobRank next() {
            return switch (this) {
                case APPRENTICE -> SKILLED;
                case SKILLED -> MASTER;
                case MASTER -> MASTER;
            };
        }
    }

    /** Eight careers (plan section 3.3 (1)). Salaries are board dollars per payday. */
    public enum JobType {
        FREETER("フリーター", 12_000L, 12_000L, 12_000L,
                "どの職業系・ギルド系マスに止まってもその場で無条件スカウト就職可能"),
        SLAYER_HUNTER("討伐ハンター", 22_000L, 36_000L, 55_000L,
                "ボス・レイド遭遇マスの討伐成功報酬2.0倍、敗北時の治療費半減"),
        LEGENDARY_FISHER("伝説の釣り師", 24_000L, 38_000L, 54_000L,
                "水辺・ナブラ大漁マスで大物追加収入+$20,000、全員参加釣りイベントで有利補正"),
        THREE_STAR_CHEF("三ツ星料理人", 23_000L, 37_000L, 52_000L,
                "結婚・宴会・祝日系マスで他全員からケータリング代$5,000ずつ徴収"),
        ABYSS_RAID_EXPLORER("深淵レイド探索者", 18_000L, 35_000L, 68_000L,
                "深淵レイド近道ルートの生還判定+2補正、保有レイド遺物の最終査定額1.5倍"),
        MARKET_TRADER("金融トレーダー", 20_000L, 40_000L, 65_000L,
                "株・取引所相場マスのプラス配当2.0倍（市場暴落マスの損失1.5倍）"),
        ENCHANT_BLACKSMITH("エンチャント鍛冶師", 25_000L, 39_000L, 56_000L,
                "装備破損・修理・火災などの事故系マイナスマスを完全無効化、給料日に2048LV鍛造ボーナス+$2,048"),
        LOUNGE_DEALER("ラウンジディーラー", 21_000L, 36_000L, 58_000L,
                "全員参加チンチロ／カジノマスで親ボーナス、他プレイヤーのギャンブル敗北時に+$8,000手数料獲得");

        private final String displayName;
        private final long apprenticeSalary;
        private final long skilledSalary;
        private final long masterSalary;
        private final String abilityDescription;

        JobType(String displayName, long apprenticeSalary, long skilledSalary, long masterSalary,
                String abilityDescription) {
            this.displayName = displayName;
            this.apprenticeSalary = apprenticeSalary;
            this.skilledSalary = skilledSalary;
            this.masterSalary = masterSalary;
            this.abilityDescription = abilityDescription;
        }

        public String displayName() {
            return displayName;
        }

        public String abilityDescription() {
            return abilityDescription;
        }

        public long salaryFor(JobRank rank) {
            Objects.requireNonNull(rank, "rank");
            return switch (rank) {
                case APPRENTICE -> apprenticeSalary;
                case SKILLED -> skilledSalary;
                case MASTER -> masterSalary;
            };
        }

        public long apprenticeSalary() {
            return apprenticeSalary;
        }

        public long skilledSalary() {
            return skilledSalary;
        }

        public long masterSalary() {
            return masterSalary;
        }
    }

    public enum PetType {
        WOLF_PUP("チビ狼", "レイド挑戦判定 +1の小補正"),
        CAT_KITTEN("チビ猫", "昇格試験判定 +2の小補正"),
        GOLDEN_FUGU("黄金フグ", "釣り収入マスで +$2,000 の小補正"),
        MINI_DRAGON("ミニドラゴン", "株で勝ったとき +$3,000 の小補正");

        private final String displayName;
        private final String luckDescription;

        PetType(String displayName, String luckDescription) {
            this.displayName = displayName;
            this.luckDescription = luckDescription;
        }

        public String displayName() {
            return displayName;
        }

        public String luckDescription() {
            return luckDescription;
        }
    }

    /** Structural space tags (replaces label substring matching). */
    public enum SpaceTag {
        /** Fishing / waterside income space (fisher & golden fugu bonuses). */
        FISHING,
        /** Accident/repair expense space (blacksmith negation). */
        ACCIDENT,
        /** Training-route tuition space (charge on pass + skilled-job right). */
        TRAINING,
        /** Existing relics can be appraised up here. */
        RELIC_APPRAISE,
        /** Gambling minigame space (dealer fees apply). */
        GAMBLE
    }

    public enum BotPersonality {
        STEADY("堅実派"),
        GAMBLER("ギャンブラー派"),
        RAIDER("レイド特攻派");

        private final String displayName;

        BotPersonality(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public enum CarColor {
        RED("赤"),
        BLUE("青"),
        YELLOW("黄"),
        GREEN("緑"),
        PURPLE("紫"),
        WHITE("白");

        private final String displayName;

        CarColor(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public enum SpaceKind {
        START,
        INCOME,
        EXPENSE,
        PAYDAY,
        JOB_STOP,
        MARRIAGE_STOP,
        BRANCH_STOP,
        FAMILY_PET,
        PROPERTY_RELIC,
        STOCK_MARKET,
        RAID_EVENT,
        PARTY_MINIGAME,
        CAREER_PROMOTE,
        GOAL
    }

    public enum PartyMinigameKind {
        CHINCHIRO_ONE_ROLL("一斉チンチロ一投"),
        BLACK_MARKET_AUCTION("闇市一発競り"),
        NABURA_FISHING("ナブラ釣りルーレット"),
        BOSS_RAID_COOP("ボスレイド協力戦");

        private final String displayName;

        PartyMinigameKind(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public enum Phase {
        LOBBY,
        TURN_READY,
        SPINNING,
        MOVING,
        BRANCH_CHOICE,
        CAREER_CHOICE,
        OPTION_CHOICE,
        PARTY_MINIGAME,
        SETTLEMENT
    }

    public enum HighLowGuess {
        HIGH("ハイ"),
        LOW("ロー");

        private final String displayName;

        HighLowGuess(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        /** HIGH wins on 6..10, LOW wins on 1..5. */
        public boolean wins(int roll) {
            return this == HIGH ? roll >= 6 : roll <= 5;
        }
    }

    /** Owned property / relic asset. Appraisal values are board dollars. */
    public record PropertyAsset(String name, long purchasePrice, long appraisalValue, boolean relic) {
        public PropertyAsset {
            Objects.requireNonNull(name, "name");
            if (purchasePrice < 0L || appraisalValue < 0L) {
                throw new IllegalArgumentException("prices must be >= 0");
            }
        }
    }

    /**
     * One board space. {@code u}/{@code v} are normalized 2D map coordinates in
     * [0.04..0.96]^2; {@code lx}/{@code lz} are 3D table-local metres with
     * lx in [-1.15..1.15], lz in [-0.62..0.62] and the central roulette
     * (radius 0.28 m) avoided. {@code amount} is the primary board-dollar
     * magnitude (income / expense / stock base / raid reward base).
     */
    public record BoardSpace(
            String id,
            int index,
            SpaceKind kind,
            String label,
            String tooltip,
            double u,
            double v,
            double lx,
            double lz,
            List<String> nextIds,
            PartyMinigameKind partyKind,
            long amount,
            long optionPrice,
            long optionValue,
            boolean relicSpace,
            Set<SpaceTag> tags) {

        public BoardSpace {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(tooltip, "tooltip");
            nextIds = List.copyOf(Objects.requireNonNull(nextIds, "nextIds"));
            tags = tags == null || tags.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(tags));
        }

        public boolean hasTag(SpaceTag tag) {
            return tags.contains(tag);
        }

        public boolean isBranch() {
            return nextIds.size() > 1;
        }

        public boolean isGoal() {
            return kind == SpaceKind.GOAL;
        }
    }

    /** Immutable directed acyclic board graph. */
    public static final class LifeGameBoardGraph {
        private final CourseType course;
        private final List<BoardSpace> spaces;
        private final String startId;
        private final String goalId;

        public LifeGameBoardGraph(CourseType course, List<BoardSpace> spaces, String startId, String goalId) {
            this.course = Objects.requireNonNull(course, "course");
            this.spaces = List.copyOf(Objects.requireNonNull(spaces, "spaces"));
            this.startId = Objects.requireNonNull(startId, "startId");
            this.goalId = Objects.requireNonNull(goalId, "goalId");
        }

        public CourseType course() {
            return course;
        }

        public List<BoardSpace> spaces() {
            return spaces;
        }

        public int size() {
            return spaces.size();
        }

        public String startId() {
            return startId;
        }

        public String goalId() {
            return goalId;
        }

        public BoardSpace space(String id) {
            for (BoardSpace s : spaces) {
                if (s.id().equals(id)) {
                    return s;
                }
            }
            return null;
        }

        public BoardSpace startSpace() {
            return space(startId);
        }

        public BoardSpace goalSpace() {
            return space(goalId);
        }
    }

    /**
     * Mutable per-seat state (engine-owned). Pins: self(1) + partner(1) +
     * children(max 2) + pets(max 2) = max 6 slots.
     * Package-private mutators are used by the engine and same-package tests.
     */
    public static final class SeatState {
        public static final int MAX_PINS = 6;
        public static final int MAX_CHILDREN = 2;
        public static final int MAX_PETS = 2;
        public static final long INITIAL_CASH = 100_000L;
        public static final long FORFEIT_PENALTY = 100_000L;

        private final int seatIndex;
        private final String displayName;
        private final boolean human;
        private final BotPersonality botPersonality;
        private final CarColor carColor;

        private boolean ready;
        private boolean finished;
        private boolean forfeited;
        private boolean trained;
        private String nodeId;
        private long cash;
        private int promissoryNotes;
        private JobType job;
        private JobRank jobRank;
        private boolean partner;
        private int children;
        private final List<PetType> pets = new ArrayList<>();
        private final List<PropertyAsset> properties = new ArrayList<>();
        private int goalRank;
        private long goalPrize;

        SeatState(int seatIndex, String displayName, boolean human, BotPersonality botPersonality,
                  CarColor carColor, String startNodeId) {
            this.seatIndex = seatIndex;
            this.displayName = Objects.requireNonNull(displayName, "displayName");
            this.human = human;
            this.botPersonality = botPersonality;
            this.carColor = Objects.requireNonNull(carColor, "carColor");
            this.nodeId = Objects.requireNonNull(startNodeId, "startNodeId");
            this.cash = INITIAL_CASH;
            this.job = JobType.FREETER;
            this.jobRank = JobRank.APPRENTICE;
        }

        public int seatIndex() {
            return seatIndex;
        }

        public String displayName() {
            return displayName;
        }

        public boolean human() {
            return human;
        }

        public boolean bot() {
            return !human;
        }

        public BotPersonality botPersonality() {
            return botPersonality;
        }

        public CarColor carColor() {
            return carColor;
        }

        public boolean ready() {
            return ready;
        }

        public boolean finished() {
            return finished;
        }

        public boolean forfeited() {
            return forfeited;
        }

        /** True when the player took the training route (skilled-rank first job). */
        public boolean trained() {
            return trained;
        }

        public String nodeId() {
            return nodeId;
        }

        public long cash() {
            return cash;
        }

        public int promissoryNotes() {
            return promissoryNotes;
        }

        public JobType job() {
            return job;
        }

        public JobRank jobRank() {
            return jobRank;
        }

        public boolean hasPartner() {
            return partner;
        }

        public int childCount() {
            return children;
        }

        public List<PetType> pets() {
            return List.copyOf(pets);
        }

        public List<PropertyAsset> properties() {
            return List.copyOf(properties);
        }

        public int goalRank() {
            return goalRank;
        }

        public long goalPrize() {
            return goalPrize;
        }

        /** Total car pins incl. self pin. Capped at 6 by grant methods. */
        public int totalPins() {
            return 1 + (partner ? 1 : 0) + children + pets.size();
        }

        public long propertyAppraisal() {
            long sum = 0L;
            for (PropertyAsset p : properties) {
                if (!p.relic()) {
                    sum += p.appraisalValue();
                }
            }
            return sum;
        }

        public long relicAppraisal() {
            long sum = 0L;
            for (PropertyAsset p : properties) {
                if (p.relic()) {
                    sum += p.appraisalValue();
                }
            }
            return sum;
        }

        /** Current final-asset estimate using the settlement formula. */
        public long currentFinalAsset() {
            return LifeGameSettlementMath.computeFinalAsset(
                    cash, goalPrize, totalPins(), propertyAppraisal(), relicAppraisal(),
                    promissoryNotes, forfeited, job == JobType.ABYSS_RAID_EXPLORER);
        }

        // ---- package-private mutators (engine + same-package tests) ----

        void setReady(boolean ready) {
            this.ready = ready;
        }

        void setNodeId(String nodeId) {
            this.nodeId = nodeId;
        }

        void setCash(long cash) {
            this.cash = cash;
        }

        void setPromissoryNotes(int notes) {
            this.promissoryNotes = notes;
        }

        void setJob(JobType job, JobRank rank) {
            this.job = Objects.requireNonNull(job, "job");
            this.jobRank = Objects.requireNonNull(rank, "rank");
        }

        void setTrained(boolean trained) {
            this.trained = trained;
        }

        void setFinished(boolean finished) {
            this.finished = finished;
        }

        void setForfeited(boolean forfeited) {
            this.forfeited = forfeited;
        }

        void setGoalRank(int goalRank) {
            this.goalRank = goalRank;
        }

        void setGoalPrize(long goalPrize) {
            this.goalPrize = goalPrize;
        }

        void adjustCash(long delta) {
            this.cash += delta;
        }

        void addNotes(int delta) {
            this.promissoryNotes += delta;
        }

        /** @return true when the pin was granted (slot available). */
        boolean grantPartner() {
            if (partner || totalPins() >= MAX_PINS) {
                return false;
            }
            partner = true;
            return true;
        }

        boolean grantChild() {
            if (children >= MAX_CHILDREN || totalPins() >= MAX_PINS) {
                return false;
            }
            children++;
            return true;
        }

        boolean grantPet(PetType pet) {
            Objects.requireNonNull(pet, "pet");
            if (pets.size() >= MAX_PETS || totalPins() >= MAX_PINS) {
                return false;
            }
            pets.add(pet);
            return true;
        }

        void addProperty(PropertyAsset asset) {
            properties.add(Objects.requireNonNull(asset, "asset"));
        }

        public boolean hasPet(PetType pet) {
            return pets.contains(pet);
        }

        /** RELIC_APPRAISE space: every owned relic appraisal x1.5 (floor). */
        boolean appraiseRelics() {
            boolean any = false;
            for (int i = 0; i < properties.size(); i++) {
                PropertyAsset p = properties.get(i);
                if (p.relic()) {
                    properties.set(i, new PropertyAsset(p.name(), p.purchasePrice(),
                            p.appraisalValue() * 3L / 2L, true));
                    any = true;
                }
            }
            return any;
        }
    }

    /** Immutable read-only snapshot of one seat (for B-235b packet/DB use). */
    public record SeatSnapshot(
            int seatIndex,
            String displayName,
            boolean human,
            BotPersonality botPersonality,
            CarColor carColor,
            boolean ready,
            boolean finished,
            boolean forfeited,
            String nodeId,
            long cash,
            int promissoryNotes,
            JobType job,
            JobRank jobRank,
            boolean hasPartner,
            int childCount,
            List<PetType> pets,
            List<PropertyAsset> properties,
            int goalRank,
            long goalPrize,
            int totalPins,
            long currentFinalAsset) {

        public SeatSnapshot {
            pets = List.copyOf(pets);
            properties = List.copyOf(properties);
        }

        static SeatSnapshot from(SeatState s) {
            return new SeatSnapshot(s.seatIndex(), s.displayName(), s.human(), s.botPersonality(),
                    s.carColor(), s.ready(), s.finished(), s.forfeited(), s.nodeId(), s.cash(),
                    s.promissoryNotes(), s.job(), s.jobRank(), s.hasPartner(), s.childCount(),
                    s.pets(), s.properties(), s.goalRank(), s.goalPrize(), s.totalPins(),
                    s.currentFinalAsset());
        }
    }

    /** Immutable read-only snapshot of the whole match (for B-235b packet/DB use). */
    public record MatchSnapshot(
            CourseType course,
            RateTier rateTier,
            long effectiveCapMinor,
            Phase phase,
            long stateVersion,
            long turnSeq,
            int currentSeatIndex,
            int revealedRoll,
            int pendingSteps,
            List<SeatSnapshot> seats,
            List<OptionDef> currentOptions,
            java.util.Map<Integer, GoalPrediction> predictions) {

        public MatchSnapshot {
            seats = List.copyOf(seats);
            currentOptions = List.copyOf(currentOptions);
            predictions = java.util.Map.copyOf(predictions);
        }
    }

    /** One event-log entry emitted by the engine. */
    public record EventSnapshot(long sequence, int seatIndex, String spaceId, String message,
                                long cashDelta, Phase phaseAfter) {
        public EventSnapshot {
            Objects.requireNonNull(message, "message");
        }
    }

    /**
     * A finished player's High/Low prediction for the next spin.
     * {@code targetTurnSeq} is the turnSeq of the turn whose spin it targets
     * (the next TURN_READY turn at submission time, or the following one once
     * the current spin cycle has started).
     */
    public record GoalPrediction(int seatIndex, HighLowGuess guess, long targetTurnSeq) {
        public GoalPrediction {
            Objects.requireNonNull(guess, "guess");
        }

        public boolean wins(int roll) {
            return guess.wins(roll);
        }
    }

    /** One selectable option in an OPTION_CHOICE / PARTY_MINIGAME / BRANCH_CHOICE phase. */
    public record OptionDef(int index, String id, String label) {
        public OptionDef {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(label, "label");
        }
    }
}
