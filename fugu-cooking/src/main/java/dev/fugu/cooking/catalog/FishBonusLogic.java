package dev.fugu.cooking.catalog;

import dev.fugu.cooking.core.CookingBuffCaps;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Pure logic for soft-coupling with B-184 ({@code fugu_fishing:*}) fish PDC metadata.
 * Supports all 35 fish species across 5 rarities, habitat bonuses (Nether Lava / End / Legendary),
 * 100cm+ big-catch bonus, exact preferred-fish bonus, and Epic/Legendary confirmation guard.
 */
public final class FishBonusLogic {
    public static final double BIG_CATCH_SIZE_CM = 100.0;
    public static final String LEGENDARY_HIDDEN_TITLE = "伝説を捌きし料理人";

    public enum FishRarity {
        COMMON(1, false, false),
        UNCOMMON(1, false, false),
        RARE(2, false, false),
        EPIC(2, false, true),
        LEGENDARY(0, true, true);

        private final int qualityBonus;
        private final boolean forceThreeStars;
        private final boolean requiresConfirmGuard;

        FishRarity(int qualityBonus, boolean forceThreeStars, boolean requiresConfirmGuard) {
            this.qualityBonus = qualityBonus;
            this.forceThreeStars = forceThreeStars;
            this.requiresConfirmGuard = requiresConfirmGuard;
        }

        public int qualityBonus() {
            return qualityBonus;
        }

        public boolean forceThreeStars() {
            return forceThreeStars;
        }

        public boolean requiresConfirmGuard() {
            return requiresConfirmGuard;
        }

        public static FishRarity parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return COMMON;
            }
            try {
                return valueOf(raw.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return COMMON;
            }
        }
    }

    public enum FishHabitat {
        OVERWORLD,
        NETHER_LAVA,
        END
    }

    public record FishSpecies(String id, String displayName, FishRarity rarity, FishHabitat habitat) {}

    public record FishInput(
            String fishId,
            FishRarity rarity,
            double sizeCm,
            double weightKg,
            String catcherUuid,
            String catcherName,
            long caughtAtMs) {

        public FishInput {
            fishId = Objects.requireNonNullElse(fishId, "").strip().toLowerCase(Locale.ROOT);
            rarity = rarity == null ? FishRarity.COMMON : rarity;
            sizeCm = Double.isFinite(sizeCm) && sizeCm > 0.0 ? sizeCm : 0.0;
            weightKg = Double.isFinite(weightKg) && weightKg > 0.0 ? weightKg : 0.0;
            catcherUuid = Objects.requireNonNullElse(catcherUuid, "").strip();
            catcherName = Objects.requireNonNullElse(catcherName, "").strip();
        }

        public FishInput(
                String fishId,
                FishRarity rarity,
                double sizeCm,
                double weightKg,
                String catcherUuid,
                long caughtAtMs) {
            this(fishId, rarity, sizeCm, weightKg, catcherUuid, "", caughtAtMs);
        }

        public static FishInput of(String fishId, String rarityRaw, double sizeCm) {
            return of(fishId, rarityRaw, sizeCm, "");
        }

        public static FishInput of(String fishId, String rarityRaw, double sizeCm, String catcherName) {
            FishSpecies known = CATALOG.get(fishId == null ? "" : fishId.strip().toLowerCase(Locale.ROOT));
            FishRarity r = (rarityRaw == null || rarityRaw.isBlank()) && known != null
                    ? known.rarity()
                    : FishRarity.parse(rarityRaw);
            return new FishInput(fishId, r, sizeCm, 0.0, "", catcherName, 0L);
        }

        public boolean isBigCatch() {
            return sizeCm >= BIG_CATCH_SIZE_CM;
        }
    }

    public record FishEvaluation(
            int qualityBonus,
            boolean forceThreeStars,
            int extraServings,
            List<BuffSpec> bonusBuffs,
            boolean matchedPreferredFish,
            boolean hasBigCatch,
            boolean hasLegendary,
            boolean requiresConfirmGuard,
            String fishCredit,
            String habitatTag,
            boolean broadcastAnnouncement,
            String hiddenTitleUnlock) {

        public static final FishEvaluation NONE =
                new FishEvaluation(
                        0, false, 0, List.of(), false, false, false, false, "", "", false, "");
    }

    private static final Map<String, FishSpecies> CATALOG;

    static {
        Map<String, FishSpecies> m = new LinkedHashMap<>();
        // Common (12)
        reg(m, "funa", "フナ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "aji", "アジ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "iwashi", "イワシ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "kawa_fugu", "カワフグ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "kasago", "カサゴ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "saba", "サバ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "ayu", "アユ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "yamame", "ヤマメ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "kisu", "キス", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "haze", "ハゼ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "dojou", "ドジョウ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        reg(m, "wakasagi", "ワカサギ", FishRarity.COMMON, FishHabitat.OVERWORLD);
        // Uncommon (10)
        reg(m, "king_salmon", "キングサーモン", FishRarity.UNCOMMON, FishHabitat.OVERWORLD);
        reg(m, "madai", "マダイ", FishRarity.UNCOMMON, FishHabitat.OVERWORLD);
        reg(m, "unagi", "ウナギ", FishRarity.UNCOMMON, FishHabitat.OVERWORLD);
        reg(m, "hirame", "ヒラメ", FishRarity.UNCOMMON, FishHabitat.OVERWORLD);
        reg(m, "torafugu", "トラフグ", FishRarity.UNCOMMON, FishHabitat.OVERWORLD);
        reg(m, "katsuo", "カツオ", FishRarity.UNCOMMON, FishHabitat.OVERWORLD);
        reg(m, "sawara", "サワラ", FishRarity.UNCOMMON, FishHabitat.OVERWORLD);
        reg(m, "namazu", "ナマズ", FishRarity.UNCOMMON, FishHabitat.OVERWORLD);
        reg(m, "magma_loach", "マグマドジョウ", FishRarity.UNCOMMON, FishHabitat.NETHER_LAVA);
        reg(m, "void_guppy", "ヴォイドグッピー", FishRarity.UNCOMMON, FishHabitat.END);
        // Rare (7)
        reg(m, "kuromaguro", "クロマグロ", FishRarity.RARE, FishHabitat.OVERWORLD);
        reg(m, "itou", "イトウ", FishRarity.RARE, FishHabitat.OVERWORLD);
        reg(m, "chouchin_ankou", "チョウチンアンコウ", FishRarity.RARE, FishHabitat.OVERWORLD);
        reg(m, "golden_carp", "黄金鯉", FishRarity.RARE, FishHabitat.OVERWORLD);
        reg(m, "nether_lava_eel", "溶岩ウナギ", FishRarity.RARE, FishHabitat.NETHER_LAVA);
        reg(m, "blaze_snapper", "ブレイズダイ", FishRarity.RARE, FishHabitat.NETHER_LAVA);
        reg(m, "chorus_koi", "コーラスコイ", FishRarity.RARE, FishHabitat.END);
        // Epic (4)
        reg(m, "ryugu_oarfish", "リュウグウノツカイ", FishRarity.EPIC, FishHabitat.OVERWORLD);
        reg(m, "megalodon_pup", "メガロドン幼体", FishRarity.EPIC, FishHabitat.OVERWORLD);
        reg(m, "abyss_kraken", "深海クラーケン", FishRarity.EPIC, FishHabitat.OVERWORLD);
        reg(m, "ender_leviathan", "エンダーリヴァイアサン", FishRarity.EPIC, FishHabitat.END);
        // Legendary (2)
        reg(m, "golden_fugu_king", "伝説の黄金フグ王", FishRarity.LEGENDARY, FishHabitat.OVERWORLD);
        reg(m, "star_sea_whale", "星海のクジラ", FishRarity.LEGENDARY, FishHabitat.END);
        CATALOG = Collections.unmodifiableMap(m);
    }

    private static void reg(
            Map<String, FishSpecies> map, String id, String jpName, FishRarity rarity, FishHabitat habitat) {
        map.put(id, new FishSpecies(id, jpName, rarity, habitat));
    }

    private FishBonusLogic() {}

    public static Map<String, FishSpecies> allSpecies() {
        return CATALOG;
    }

    public static Optional<FishSpecies> findSpecies(String fishId) {
        if (fishId == null || fishId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(CATALOG.get(fishId.strip().toLowerCase(Locale.ROOT)));
    }

    public static String displayNameFor(String fishId) {
        return findSpecies(fishId).map(FishSpecies::displayName).orElse("新鮮な魚");
    }

    public static FishHabitat resolveHabitat(String fishId) {
        if (fishId == null || fishId.isBlank()) {
            return FishHabitat.OVERWORLD;
        }
        String norm = fishId.strip().toLowerCase(Locale.ROOT);
        FishSpecies known = CATALOG.get(norm);
        if (known != null) {
            return known.habitat();
        }
        if (norm.contains("lava") || norm.contains("magma") || norm.contains("nether") || norm.contains("blaze")) {
            return FishHabitat.NETHER_LAVA;
        }
        if (norm.contains("end") || norm.contains("void") || norm.contains("chorus") || norm.contains("star_sea")) {
            return FishHabitat.END;
        }
        return FishHabitat.OVERWORLD;
    }

    public static boolean requiresConfirmationGuard(FishInput fish) {
        return fish != null && fish.rarity().requiresConfirmGuard();
    }

    public static boolean requiresConfirmationGuard(List<FishInput> fishes) {
        if (fishes == null) {
            return false;
        }
        for (FishInput fish : fishes) {
            if (requiresConfirmationGuard(fish)) {
                return true;
            }
        }
        return false;
    }

    public static FishEvaluation evaluate(List<FishInput> fishes, DishDefinition matchedDish) {
        if (fishes == null || fishes.isEmpty()) {
            return FishEvaluation.NONE;
        }
        int bestRarityBonus = 0;
        boolean forceThreeStars = false;
        int extraServings = 0;
        boolean matchedPreferred = false;
        boolean hasBigCatch = false;
        boolean hasLegendary = false;
        boolean confirmGuard = false;
        boolean hasLava = false;
        boolean hasEnd = false;
        List<BuffSpec> rawBonusBuffs = new ArrayList<>();
        FishInput representative = null;
        Set<String> preferredIds = matchedDish == null ? Set.of() : matchedDish.preferredFishIds();

        for (FishInput fish : fishes) {
            if (fish == null || fish.fishId().isEmpty()) {
                continue;
            }
            FishRarity rarity = fish.rarity();
            bestRarityBonus = Math.max(bestRarityBonus, rarity.qualityBonus());
            if (rarity.forceThreeStars()) {
                forceThreeStars = true;
            }
            if (rarity.requiresConfirmGuard()) {
                confirmGuard = true;
            }
            if (rarity == FishRarity.LEGENDARY) {
                hasLegendary = true;
                extraServings = Math.max(extraServings, 2);
            } else if (rarity == FishRarity.EPIC || rarity == FishRarity.RARE) {
                extraServings = Math.max(extraServings, 1);
            }
            if (fish.isBigCatch()) {
                hasBigCatch = true;
                extraServings = Math.max(extraServings, 1);
            }
            if (preferredIds.contains(fish.fishId())) {
                matchedPreferred = true;
            }
            FishHabitat habitat = resolveHabitat(fish.fishId());
            if (habitat == FishHabitat.NETHER_LAVA) {
                hasLava = true;
                rawBonusBuffs.add(BuffSpec.potion("FIRE_RESISTANCE", 0, 240));
            } else if (habitat == FishHabitat.END) {
                hasEnd = true;
                rawBonusBuffs.add(BuffSpec.potion("NIGHT_VISION", 0, 240));
                rawBonusBuffs.add(BuffSpec.potion("SLOW_FALLING", 0, 240));
            }
            if (isHigherPriorityFish(fish, representative, preferredIds)) {
                representative = fish;
            }
        }

        int totalQualityBonus = bestRarityBonus + (matchedPreferred ? 1 : 0) + (hasBigCatch ? 1 : 0);
        String habitatTag = hasLegendary ? "LEGENDARY" : (hasLava ? "NETHER_LAVA" : (hasEnd ? "END" : ""));
        String fishCredit = representative == null ? "" : formatFishCredit(representative, representative.catcherName());
        List<BuffSpec> clampedBuffs = CookingBuffCaps.clampAll(rawBonusBuffs);
        return new FishEvaluation(
                totalQualityBonus,
                forceThreeStars,
                extraServings,
                clampedBuffs,
                matchedPreferred,
                hasBigCatch,
                hasLegendary,
                confirmGuard,
                fishCredit,
                habitatTag,
                hasLegendary,
                hasLegendary ? LEGENDARY_HIDDEN_TITLE : "");
    }

    public static String formatFishCredit(FishInput fish, String overrideCatcherName) {
        if (fish == null || fish.fishId().isEmpty()) {
            return "";
        }
        String catcher = (overrideCatcherName != null && !overrideCatcherName.isBlank())
                ? overrideCatcherName.strip()
                : fish.catcherName();
        StringBuilder sb = new StringBuilder();
        if (!catcher.isEmpty()) {
            sb.append(catcher).append("釣獲 ");
        }
        if (fish.sizeCm() > 0.0) {
            sb.append(String.format(Locale.ROOT, "%.1fcm ", fish.sizeCm()));
        }
        sb.append(displayNameFor(fish.fishId()));
        return sb.toString();
    }

    public static boolean isBigCatchCredit(String fishCredit) {
        if (fishCredit == null || fishCredit.isBlank()) {
            return false;
        }
        int idx = fishCredit.indexOf("cm");
        if (idx <= 0) {
            return false;
        }
        int start = idx - 1;
        while (start >= 0 && (Character.isDigit(fishCredit.charAt(start)) || fishCredit.charAt(start) == '.')) {
            start--;
        }
        try {
            double cm = Double.parseDouble(fishCredit.substring(start + 1, idx));
            return cm >= BIG_CATCH_SIZE_CM;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static boolean isHigherPriorityFish(
            FishInput candidate, FishInput currentBest, Set<String> preferredIds) {
        if (currentBest == null) {
            return true;
        }
        int rarityCmp = Integer.compare(candidate.rarity().ordinal(), currentBest.rarity().ordinal());
        if (rarityCmp != 0) {
            return rarityCmp > 0;
        }
        boolean candPref = preferredIds.contains(candidate.fishId());
        boolean currPref = preferredIds.contains(currentBest.fishId());
        if (candPref != currPref) {
            return candPref;
        }
        int sizeCmp = Double.compare(candidate.sizeCm(), currentBest.sizeCm());
        if (sizeCmp != 0) {
            return sizeCmp > 0;
        }
        return currentBest.catcherName().isEmpty() && !candidate.catcherName().isEmpty();
    }
}
