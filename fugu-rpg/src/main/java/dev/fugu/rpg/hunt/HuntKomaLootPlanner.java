package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * Pure-Java loot table and participant planner for Hunt Koma Battle (B-162).
 *
 * <p>Keeps all randomization, slot sizing, multiplayer GRAND bonus, minimum MEDIUM guarantee, and
 * MVP weighting/proof bonus rules free of Bukkit/soft-dependency classes so they are unit-tested
 * directly.
 */
public final class HuntKomaLootPlanner {
    public static final int BASE_GRAND_PERCENT = 25;
    public static final int MAX_GRAND_SLOTS = 2;
    public static final int SOLO_DRAFT_SLOTS = 3;
    public static final double DEFAULT_MVP_WEIGHT = 1.25d;
    public static final int DEFAULT_MVP_BONUS_PROOFS = 2;

    public enum PlannedTier {
        GRAND,
        MEDIUM,
        SMALL
    }

    public enum RewardKind {
        CRAZY_GEAR_HUNT_BOSS,
        GACHA_TICKET,
        PROOFS_BUNDLE,
        COMBAT_SKILL,
        EXTREME_POTION,
        RARE_MATERIAL_NETHERITE_SCRAP,
        RARE_MATERIAL_ECHO_SHARD
    }

    public record PlannedEntry(
            String id,
            PlannedTier tier,
            RewardKind kind,
            String displayName,
            String gachaTicketRarity,
            int gachaTicketCount,
            int proofs,
            int combatSkillRollTier,
            boolean combatSkillFromBoss,
            int itemCount,
            List<String> loreLines) {
        public PlannedEntry {
            loreLines = loreLines == null ? List.of() : List.copyOf(loreLines);
        }
    }

    public record LootPlan(boolean soloDraft, int grandBonusPercent, List<PlannedEntry> entries) {
        public LootPlan {
            entries = entries == null ? List.of() : List.copyOf(entries);
        }
    }

    public record ParticipantPlan(
            UUID playerId,
            String playerName,
            double weight,
            String mvpLabel,
            int damageMvpProofs,
            int supportMvpProofs) {
        public int totalMvpProofs() {
            return damageMvpProofs + supportMvpProofs;
        }
    }

    private HuntKomaLootPlanner() {}

    public static int slotCount(int participantCount) {
        if (participantCount <= 0) {
            return 0;
        }
        if (participantCount == 1) {
            return SOLO_DRAFT_SLOTS;
        }
        return participantCount;
    }

    public static int grandBonusPercent(int participantCount) {
        if (participantCount <= 1) {
            return 0;
        }
        if (participantCount == 2) {
            return 10;
        }
        if (participantCount == 3) {
            return 20;
        }
        return 35;
    }

    public static int grandChancePercent(int participantCount) {
        return BASE_GRAND_PERCENT + grandBonusPercent(participantCount);
    }

    public static LootPlan plan(
            String encounterId,
            String bossKitId,
            String bossDisplayName,
            int participantCount,
            RandomGenerator rng) {
        Objects.requireNonNull(rng, "rng");
        if (participantCount <= 0) {
            return new LootPlan(false, 0, List.of());
        }
        String safeEncounter = encounterId == null || encounterId.isBlank() ? "hunt" : encounterId;
        String safeBossName = bossDisplayName == null || bossDisplayName.isBlank() ? "ハントボス" : bossDisplayName;
        boolean soloDraft = participantCount == 1;
        int slots = slotCount(participantCount);
        int bonusPercent = grandBonusPercent(participantCount);
        int grandChance = BASE_GRAND_PERCENT + bonusPercent;
        int mediumChance = Math.min(40, 90 - grandChance);

        List<PlannedTier> tiers = new ArrayList<>(slots);
        int grandCount = 0;
        for (int i = 0; i < slots; i++) {
            int roll = rng.nextInt(100);
            PlannedTier tier;
            if (roll < grandChance) {
                if (grandCount < MAX_GRAND_SLOTS) {
                    tier = PlannedTier.GRAND;
                    grandCount++;
                } else {
                    tier = PlannedTier.MEDIUM;
                }
            } else if (roll < grandChance + mediumChance) {
                tier = PlannedTier.MEDIUM;
            } else {
                tier = PlannedTier.SMALL;
            }
            tiers.add(tier);
        }

        boolean hasMediumOrAbove =
                tiers.stream().anyMatch(t -> t == PlannedTier.GRAND || t == PlannedTier.MEDIUM);
        if (!hasMediumOrAbove && !tiers.isEmpty()) {
            int promoteIdx = rng.nextInt(tiers.size());
            tiers.set(promoteIdx, PlannedTier.MEDIUM);
        }

        List<PlannedEntry> entries = new ArrayList<>(slots);
        for (int i = 0; i < tiers.size(); i++) {
            String entryId = safeEncounter + ":slot-" + i;
            entries.add(rollEntry(entryId, tiers.get(i), bossKitId, safeBossName, rng));
        }
        return new LootPlan(soloDraft, bonusPercent, entries);
    }

    public static String normalizeBossKitId(String bossKitId) {
        if (bossKitId == null || bossKitId.isBlank()) {
            return HuntKitKind.NIKILLUM.id();
        }
        return HuntKitKind.parse(bossKitId)
                .map(HuntKitKind::id)
                .orElseGet(() -> bossKitId.trim().toLowerCase(java.util.Locale.ROOT));
    }

    public static String battleTitle(String bossKitId, String bossDisplayName) {
        String resolvedName = bossDisplayName;
        if (resolvedName == null || resolvedName.isBlank()) {
            resolvedName =
                    HuntKitKind.parse(bossKitId)
                            .map(HuntKitKind::displayName)
                            .orElse("ハントボス");
        }
        return resolvedName + " お宝コマバトル";
    }

    static PlannedEntry rollEntry(
            String entryId,
            PlannedTier tier,
            String bossKitId,
            String bossDisplayName,
            RandomGenerator rng) {
        Objects.requireNonNull(tier, "tier");
        Objects.requireNonNull(rng, "rng");
        String normalizedKit = normalizeBossKitId(bossKitId);
        String safeDisplay =
                (bossDisplayName == null || bossDisplayName.isBlank())
                        ? HuntKitKind.parse(normalizedKit)
                                .map(HuntKitKind::displayName)
                                .orElse("ハントボス")
                        : bossDisplayName;
        int roll = rng.nextInt(100);
        return switch (tier) {
            case GRAND -> rollGrand(entryId, normalizedKit, safeDisplay, roll);
            case MEDIUM -> rollMedium(entryId, roll);
            case SMALL -> rollSmall(entryId, roll, rng);
        };
    }

    private static PlannedEntry rollGrand(
            String entryId, String bossKitId, String bossDisplayName, int roll0to99) {
        if (roll0to99 < 50) {
            return new PlannedEntry(
                    entryId,
                    PlannedTier.GRAND,
                    RewardKind.CRAZY_GEAR_HUNT_BOSS,
                    bossDisplayName + "限定イカれ装備",
                    null,
                    0,
                    0,
                    0,
                    false,
                    1,
                    List.of(
                            "大当たり枠",
                            bossDisplayName + "討伐限定の特殊強化装備 (" + bossKitId + ")",
                            "Lv350〜1000（上振れ Lv1100〜1500）"));
        }
        if (roll0to99 < 80) {
            return gachaTicketEntry(
                    entryId,
                    PlannedTier.GRAND,
                    "レジェンダリー ガチャチケ ×1",
                    "LEGENDARY",
                    1,
                    List.of("大当たり枠", "レジェンダリー級ガチャチケット"));
        }
        return gachaTicketEntry(
                entryId,
                PlannedTier.GRAND,
                "アルティメット ガチャチケ ×1",
                "ULTIMATE",
                1,
                List.of("大当たり枠", "最高峰アルティメットガチャチケット"));
    }

    private static PlannedEntry rollMedium(String entryId, int roll0to99) {
        if (roll0to99 < 35) {
            return gachaTicketEntry(
                    entryId,
                    PlannedTier.MEDIUM,
                    "エピック ガチャチケ ×1",
                    "EPIC",
                    1,
                    List.of("中当たり枠", "エピックガチャチケット"));
        }
        if (roll0to99 < 65) {
            return gachaTicketEntry(
                    entryId,
                    PlannedTier.MEDIUM,
                    "レア ガチャチケ ×1",
                    "RARE",
                    1,
                    List.of("中当たり枠", "レアガチャチケット"));
        }
        if (roll0to99 < 85) {
            return new PlannedEntry(
                    entryId,
                    PlannedTier.MEDIUM,
                    RewardKind.PROOFS_BUNDLE,
                    "狩人の証 ×5 束",
                    null,
                    0,
                    5,
                    0,
                    false,
                    0,
                    List.of("中当たり枠", "狩人の証 5個を即時付与"));
        }
        return new PlannedEntry(
                entryId,
                PlannedTier.MEDIUM,
                RewardKind.COMBAT_SKILL,
                "高レア戦闘スキル枠",
                null,
                0,
                0,
                2,
                true,
                1,
                List.of("中当たり枠", "ハントボス高レア戦闘スキル抽選"));
    }

    private static PlannedEntry rollSmall(String entryId, int roll0to99, RandomGenerator rng) {
        if (roll0to99 < 45) {
            return gachaTicketEntry(
                    entryId,
                    PlannedTier.SMALL,
                    "アンコモン ガチャチケ ×2",
                    "UNCOMMON",
                    2,
                    List.of("小当たり枠", "アンコモンガチャチケット 2枚"));
        }
        if (roll0to99 < 75) {
            return new PlannedEntry(
                    entryId,
                    PlannedTier.SMALL,
                    RewardKind.EXTREME_POTION,
                    "極端ポーション ×2",
                    null,
                    0,
                    0,
                    0,
                    false,
                    2,
                    List.of("小当たり枠", "特殊極端ポーション 2本（未導入時は金リンゴ×4）"));
        }
        if (rng.nextBoolean()) {
            return new PlannedEntry(
                    entryId,
                    PlannedTier.SMALL,
                    RewardKind.RARE_MATERIAL_NETHERITE_SCRAP,
                    "ネザライトの欠片 ×2",
                    null,
                    0,
                    0,
                    0,
                    false,
                    2,
                    List.of("小当たり枠", "希少素材: ネザライトの欠片 2個"));
        }
        return new PlannedEntry(
                entryId,
                PlannedTier.SMALL,
                RewardKind.RARE_MATERIAL_ECHO_SHARD,
                "残響の欠片 ×3",
                null,
                0,
                0,
                0,
                false,
                3,
                List.of("小当たり枠", "希少素材: 残響の欠片 3個"));
    }

    private static PlannedEntry gachaTicketEntry(
            String entryId,
            PlannedTier tier,
            String displayName,
            String rarity,
            int count,
            List<String> loreLines) {
        return new PlannedEntry(
                entryId,
                tier,
                RewardKind.GACHA_TICKET,
                displayName,
                rarity,
                count,
                0,
                0,
                false,
                0,
                loreLines);
    }

    public static List<ParticipantPlan> planParticipants(
            List<UUID> eligible,
            Map<UUID, String> playerNames,
            Optional<UUID> damageMvp,
            Optional<UUID> supportMvp,
            double mvpWeight,
            int mvpBonusProofs) {
        if (eligible == null || eligible.isEmpty()) {
            return List.of();
        }
        double safeWeight =
                Double.isFinite(mvpWeight) && mvpWeight > 0.0d ? mvpWeight : DEFAULT_MVP_WEIGHT;
        int safeProofs = Math.max(0, mvpBonusProofs);
        List<ParticipantPlan> out = new ArrayList<>(eligible.size());
        for (UUID id : eligible) {
            if (id == null) {
                continue;
            }
            boolean isDmg = damageMvp != null && damageMvp.isPresent() && damageMvp.get().equals(id);
            boolean isSup = supportMvp != null && supportMvp.isPresent() && supportMvp.get().equals(id);
            String label;
            if (isDmg && isSup) {
                label = "W-MVP";
            } else if (isDmg) {
                label = "与ダメMVP";
            } else if (isSup) {
                label = "支援MVP";
            } else {
                label = "";
            }
            double weight = (isDmg || isSup) ? safeWeight : 1.0d;
            String name = playerNames == null ? null : playerNames.get(id);
            if (name == null || name.isBlank()) {
                name = id.toString().substring(0, 8);
            }
            out.add(
                    new ParticipantPlan(
                            id,
                            name,
                            weight,
                            label,
                            isDmg ? safeProofs : 0,
                            isSup ? safeProofs : 0));
        }
        return List.copyOf(out);
    }
}
