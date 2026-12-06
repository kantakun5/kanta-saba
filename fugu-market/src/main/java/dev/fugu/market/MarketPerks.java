package dev.fugu.market;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pure-Java Shareholder Perks catalog and eligibility evaluator.
 * Zero-inflation design: grants timed practical buffs and food restore (never spawns sellable items).
 */
public final class MarketPerks {
    public enum EffectKind {
        WATER_BREATHING("水中呼吸"),
        DOLPHINS_GRACE("イルカの好意"),
        LUCK("幸運"),
        SPEED("移動速度上昇"),
        JUMP_BOOST("跳躍力上昇"),
        HASTE("採掘速度上昇"),
        NIGHT_VISION("暗視"),
        REGENERATION("再生能力"),
        HEALTH_BOOST("体力増強"),
        FIRE_RESISTANCE("火炎耐性"),
        RESISTANCE("耐性"),
        STRENGTH("攻撃力上昇"),
        SLOW_FALLING("落下速度低下");

        private final String labelJa;

        EffectKind(String labelJa) {
            this.labelJa = labelJa;
        }

        public String labelJa() {
            return labelJa;
        }
    }

    public record EffectSpec(EffectKind kind, int durationSeconds, int amplifier) {
        public String describe() {
            int mins = Math.max(1, durationSeconds / 60);
            String roman = switch (amplifier) {
                case 0 -> "I";
                case 1 -> "II";
                case 2 -> "III";
                default -> String.valueOf(amplifier + 1);
            };
            return kind.labelJa() + " " + roman + " (" + mins + "分)";
        }
    }

    public record PerkDef(
            String instrumentId,
            String companyName,
            String perkTitle,
            String themeNote,
            List<EffectSpec> tier1Effects,
            List<EffectSpec> tier2Effects,
            boolean restoreFoodTier1,
            boolean restoreFoodTier2) {
        public List<EffectSpec> effectsFor(Tier tier) {
            return tier != null && tier.level() >= 2 ? tier2Effects : tier1Effects;
        }

        public boolean restoresFood(Tier tier) {
            return tier != null && tier.level() >= 2 ? restoreFoodTier2 : restoreFoodTier1;
        }

        public String summarizeEffects(Tier tier) {
            StringBuilder sb = new StringBuilder();
            for (EffectSpec spec : effectsFor(tier)) {
                if (!sb.isEmpty()) {
                    sb.append(" + ");
                }
                sb.append(spec.describe());
            }
            if (restoresFood(tier)) {
                if (!sb.isEmpty()) {
                    sb.append(" + ");
                }
                sb.append("満腹回復");
            }
            return sb.toString();
        }
    }

    public enum Tier {
        NONE(0, "対象外"),
        STANDARD(1, "一般株主"),
        MAJOR(2, "大株主"),
        TOP_HOLDER(2, "筆頭株主");

        private final int level;
        private final String label;

        Tier(int level, String label) {
            this.level = level;
            this.label = label;
        }

        public int level() {
            return level;
        }

        public String label() {
            return label;
        }
    }

    public enum RefuseReason {
        OK,
        DISABLED,
        UNKNOWN,
        FICTION_ONLY,
        NO_POSITION,
        BELOW_MIN_BASIS,
        HOLD_TIME_SHORT,
        ALREADY_CLAIMED,
        DISALLOWED_WORLD
    }

    public record Eligibility(
            boolean eligible,
            Tier tier,
            RefuseReason reason,
            long basisMinor,
            long requiredMinor,
            long holdRemainingMs,
            boolean topHolder,
            boolean claimedToday) {}

    public record ClaimRecord(
            String dayKey,
            UUID player,
            String instrument,
            int tierLevel,
            long claimedAtMs) {}

    private static final List<PerkDef> ALL_LIST = List.of(
            new PerkDef(
                    "FUGU",
                    "ふぐ水産",
                    "大漁の加護",
                    "海探索・釣り向けの海鮮優待",
                    List.of(
                            new EffectSpec(EffectKind.WATER_BREATHING, 600, 0),
                            new EffectSpec(EffectKind.DOLPHINS_GRACE, 360, 0),
                            new EffectSpec(EffectKind.LUCK, 600, 0)),
                    List.of(
                            new EffectSpec(EffectKind.WATER_BREATHING, 1080, 0),
                            new EffectSpec(EffectKind.DOLPHINS_GRACE, 720, 0),
                            new EffectSpec(EffectKind.LUCK, 1080, 1)),
                    false,
                    true),
            new PerkDef(
                    "SAKURA",
                    "さくら鉄道",
                    "特急フリーパス",
                    "街と拠点の移動を快適にする快速優待",
                    List.of(
                            new EffectSpec(EffectKind.SPEED, 600, 0),
                            new EffectSpec(EffectKind.JUMP_BOOST, 600, 0)),
                    List.of(
                            new EffectSpec(EffectKind.SPEED, 1080, 1),
                            new EffectSpec(EffectKind.JUMP_BOOST, 1080, 1)),
                    false,
                    false),
            new PerkDef(
                    "NEON",
                    "ねおん電機",
                    "高圧オーバークロック",
                    "建築・整地がはかどる作業効率優待",
                    List.of(
                            new EffectSpec(EffectKind.HASTE, 600, 0),
                            new EffectSpec(EffectKind.NIGHT_VISION, 600, 0)),
                    List.of(
                            new EffectSpec(EffectKind.HASTE, 1080, 1),
                            new EffectSpec(EffectKind.NIGHT_VISION, 1080, 0)),
                    false,
                    false),
            new PerkDef(
                    "MOCHI",
                    "もち農場",
                    "豊穣の御膳",
                    "満腹回復＆耐久を整える農園優待",
                    List.of(new EffectSpec(EffectKind.REGENERATION, 180, 0)),
                    List.of(
                            new EffectSpec(EffectKind.HEALTH_BOOST, 1080, 0),
                            new EffectSpec(EffectKind.REGENERATION, 300, 0)),
                    true,
                    true),
            new PerkDef(
                    "YAMA",
                    "やま鉱山",
                    "坑道の守り",
                    "地下採掘・ネザー探索向けの耐熱採掘優待",
                    List.of(
                            new EffectSpec(EffectKind.FIRE_RESISTANCE, 600, 0),
                            new EffectSpec(EffectKind.NIGHT_VISION, 600, 0),
                            new EffectSpec(EffectKind.HASTE, 480, 0)),
                    List.of(
                            new EffectSpec(EffectKind.FIRE_RESISTANCE, 1080, 0),
                            new EffectSpec(EffectKind.NIGHT_VISION, 1080, 0),
                            new EffectSpec(EffectKind.HASTE, 900, 1)),
                    false,
                    false),
            new PerkDef(
                    "TSUKI",
                    "つき醸造",
                    "月光の霊薬",
                    "冒険・モブ討伐を支える特製霊薬優待",
                    List.of(
                            new EffectSpec(EffectKind.RESISTANCE, 480, 0),
                            new EffectSpec(EffectKind.NIGHT_VISION, 600, 0)),
                    List.of(
                            new EffectSpec(EffectKind.RESISTANCE, 900, 0),
                            new EffectSpec(EffectKind.STRENGTH, 720, 0),
                            new EffectSpec(EffectKind.NIGHT_VISION, 1080, 0)),
                    false,
                    false),
            new PerkDef(
                    "KAZE",
                    "かぜ運輸",
                    "追い風便",
                    "高所建築・長距離移動に効く風運優待",
                    List.of(
                            new EffectSpec(EffectKind.SPEED, 600, 0),
                            new EffectSpec(EffectKind.SLOW_FALLING, 360, 0)),
                    List.of(
                            new EffectSpec(EffectKind.SPEED, 1080, 1),
                            new EffectSpec(EffectKind.SLOW_FALLING, 720, 0),
                            new EffectSpec(EffectKind.JUMP_BOOST, 900, 0)),
                    false,
                    false),
            new PerkDef(
                    "HOSHI",
                    "ほし観測",
                    "星詠みの祝福",
                    "夜間探索・トレハン向けの観測所優待",
                    List.of(
                            new EffectSpec(EffectKind.NIGHT_VISION, 900, 0),
                            new EffectSpec(EffectKind.LUCK, 600, 0)),
                    List.of(
                            new EffectSpec(EffectKind.NIGHT_VISION, 1200, 0),
                            new EffectSpec(EffectKind.LUCK, 1080, 1),
                            new EffectSpec(EffectKind.SPEED, 900, 0)),
                    false,
                    false));

    private static final Map<String, PerkDef> BY_ID = buildIndex();

    private static Map<String, PerkDef> buildIndex() {
        Map<String, PerkDef> map = new LinkedHashMap<>();
        for (PerkDef d : ALL_LIST) {
            map.put(d.instrumentId(), d);
        }
        return Map.copyOf(map);
    }

    private MarketPerks() {}

    public static List<PerkDef> all() {
        return ALL_LIST;
    }

    public static PerkDef find(String rawInstrument) {
        MarketCatalog.Def def = MarketCatalog.find(rawInstrument);
        return def == null ? null : BY_ID.get(def.id());
    }

    public static Eligibility evaluate(
            UUID player,
            String instrumentId,
            MarketBook book,
            MarketRules rules,
            MarketRanking.Snapshot ranking,
            boolean claimedToday,
            long nowMs) {
        if (rules == null || !rules.perksEnabled()) {
            return new Eligibility(false, Tier.NONE, RefuseReason.DISABLED, 0L, 0L, 0L, false, claimedToday);
        }
        MarketCatalog.Def def = MarketCatalog.find(instrumentId);
        if (def == null) {
            return new Eligibility(false, Tier.NONE, RefuseReason.UNKNOWN, 0L, 0L, 0L, false, claimedToday);
        }
        if (def.kind() != MarketCatalog.Kind.FICTION || !BY_ID.containsKey(def.id())) {
            return new Eligibility(false, Tier.NONE, RefuseReason.FICTION_ONLY, 0L, 0L, 0L, false, claimedToday);
        }
        long tier1Min = Math.max(1L, rules.perkTier1Minor());
        long tier2Min = Math.max(tier1Min, rules.perkTier2Minor());
        if (player == null || book == null) {
            return new Eligibility(false, Tier.NONE, RefuseReason.NO_POSITION, 0L, tier1Min, 0L, false, claimedToday);
        }
        MarketBook.Pos pos = book.positionOf(player, def.id());
        if (pos == null || pos.costMinor <= 0L || pos.unitsScaled <= 0L) {
            return new Eligibility(false, Tier.NONE, RefuseReason.NO_POSITION, 0L, tier1Min, 0L, false, claimedToday);
        }
        MarketBook.Inst inst = book.instrument(def.id());
        long valuation =
                (inst != null && inst.index > 0L)
                        ? MarketMath.positionValueMinor(pos.unitsScaled, rules.baseUnitMinor(), inst.index)
                        : pos.costMinor;
        long basis = Math.max(0L, Math.min(pos.costMinor, valuation));
        boolean isTop = ranking != null && ranking.isTopHolder(def.id(), player);

        Tier tier;
        if (basis < tier1Min) {
            return new Eligibility(false, Tier.NONE, RefuseReason.BELOW_MIN_BASIS, basis, tier1Min, 0L, false, claimedToday);
        } else if (isTop) {
            tier = Tier.TOP_HOLDER;
        } else if (basis >= tier2Min) {
            tier = Tier.MAJOR;
        } else {
            tier = Tier.STANDARD;
        }

        long minHoldMs = (long) Math.max(0, rules.perkMinHoldHours()) * 3_600_000L;
        if (minHoldMs > 0L) {
            long heldMs = pos.firstBoughtAtMs > 0L ? Math.max(0L, nowMs - pos.firstBoughtAtMs) : 0L;
            if (heldMs < minHoldMs) {
                return new Eligibility(
                        false,
                        tier,
                        RefuseReason.HOLD_TIME_SHORT,
                        basis,
                        tier1Min,
                        minHoldMs - heldMs,
                        isTop,
                        claimedToday);
            }
        }
        if (claimedToday) {
            return new Eligibility(false, tier, RefuseReason.ALREADY_CLAIMED, basis, tier1Min, 0L, isTop, true);
        }
        return new Eligibility(true, tier, RefuseReason.OK, basis, tier1Min, 0L, isTop, false);
    }
}
