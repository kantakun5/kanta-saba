package dev.fugu.raid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;

/**
 * Wave 4A hack-and-slash chest, boss, and mob drop populator replacing legacy P5 copper/redstone
 * ore bulk stacks with appraised artifacts, sealed skill tomes, extreme potions, tactical
 * consumables, and curated rare utilities.
 */
public final class RaidWave4LootPopulator {
    private record RareUtilityEntry(
            Material material, int minAmount, int maxAmount, int weight) {}

    private static final List<RareUtilityEntry> CURATED_RARES = List.of(
            new RareUtilityEntry(Material.GOLDEN_APPLE, 1, 2, 16),
            new RareUtilityEntry(Material.EXPERIENCE_BOTTLE, 3, 6, 16),
            new RareUtilityEntry(Material.ENDER_PEARL, 2, 4, 14),
            new RareUtilityEntry(Material.DIAMOND, 1, 2, 12),
            new RareUtilityEntry(Material.EMERALD, 2, 4, 12),
            new RareUtilityEntry(Material.ECHO_SHARD, 1, 2, 8),
            new RareUtilityEntry(Material.NETHERITE_SCRAP, 1, 1, 4),
            new RareUtilityEntry(Material.TOTEM_OF_UNDYING, 1, 1, 3),
            new RareUtilityEntry(Material.ENCHANTED_BOOK, 1, 1, 10));
    private static final int TOTAL_RARE_WEIGHT;

    static {
        int sum = 0;
        for (RareUtilityEntry entry : CURATED_RARES) {
            sum += entry.weight();
        }
        TOTAL_RARE_WEIGHT = sum;
    }

    private RaidWave4LootPopulator() {}

    /** Populates all active-run chests with Wave 4A loot scaled by current multiplier. */
    public static void populateRunChests(
            World world,
            RaidBuildPlan plan,
            String runId,
            RaidTier runTier,
            long seed,
            double lootMultiplier,
            RaidGimmickService gimmicks) {
        populateRunChests(world, plan, runId, runTier, seed, lootMultiplier, gimmicks, false);
    }

    /** Populates all active-run chests with Wave 4A + B-173 loot scaled by current multiplier. */
    public static void populateRunChests(
            World world,
            RaidBuildPlan plan,
            String runId,
            RaidTier runTier,
            long seed,
            double lootMultiplier,
            RaidGimmickService gimmicks,
            boolean treasureFever) {
        if (world == null || plan == null || runId == null || runId.isBlank() || Bukkit.getServer() == null) {
            return;
        }
        RaidTier effectiveTier = runTier != null ? runTier : RaidTier.TIER_1;
        double mult = RaidArtifactCatalog.clampEconomyMultiplier(lootMultiplier);
        Map<RaidChestSpec, List<RaidArtifactCatalog.RolledArtifact>> artifactPlan =
                RaidArtifactCatalog.planRunChestArtifacts(effectiveTier, plan.chests(), seed, mult);
        int runTierNum = tierNumber(effectiveTier);
        int tomeTierNum = Math.min(3, runTierNum);

        for (RaidChestSpec chestSpec : plan.chests()) {
            if (chestSpec == null || chestSpec.lootTier() == null || !chestSpec.lootTier().hasLoot()) {
                continue;
            }
            Block block = world.getBlockAt(chestSpec.x(), chestSpec.y(), chestSpec.z());
            if (block == null || block.getType() != Material.CHEST) {
                continue;
            }
            BlockState state = block.getState(false);
            if (!(state instanceof Chest chest)) {
                continue;
            }
            Inventory inv = chest.getBlockInventory();
            if (inv == null) {
                inv = chest.getInventory();
            }
            if (inv == null) {
                continue;
            }
            chest.setLootTable(null);
            inv.clear();

            List<ItemStack> items = new ArrayList<>();
            SplittableRandom rng = new SplittableRandom(RaidTreasureGenerator.mix64(chestSpec.lootSeed() ^ seed));
            boolean isVaultChest =
                    gimmicks != null && gimmicks.isLockedVaultChest(block);

            // 1. Appraised Artifacts
            List<RaidArtifactCatalog.RolledArtifact> arts =
                    artifactPlan.getOrDefault(chestSpec, List.of());
            for (RaidArtifactCatalog.RolledArtifact art : arts) {
                items.add(RaidArtifactItems.createArtifact(art, runId));
            }

            // 2. Unidentified Sealed Skill Tome (35-70% in Vault/T4 chests, scaled lower on T2/T3)
            int tomeChancePct;
            if (isVaultChest || chestSpec.lootTier() == RaidLootTier.TIER_4_ELITE_VAULT) {
                tomeChancePct = effectiveTier == RaidTier.TIER_4 ? 70 : (effectiveTier == RaidTier.TIER_3 ? 60 : 45);
            } else if (chestSpec.lootTier() == RaidLootTier.TIER_3_VAULT) {
                tomeChancePct = effectiveTier == RaidTier.TIER_4 ? 35 : 30;
            } else if (chestSpec.lootTier() == RaidLootTier.TIER_2_ARCHIVE) {
                tomeChancePct = 15;
            } else {
                tomeChancePct = 5;
            }
            if (rng.nextInt(100) < tomeChancePct) {
                items.add(RaidSealedTomeItems.createSealedTome(runId, tomeTierNum, false));
            }

            // 3. FuguPotions extreme potion (low chance on vault/T3/T4 chests if FuguPotions enabled)
            int potionChancePct =
                    (isVaultChest || chestSpec.lootTier().ordinal() >= RaidLootTier.TIER_3_VAULT.ordinal())
                            ? 22
                            : 6;
            if (rng.nextInt(100) < potionChancePct) {
                ItemStack potion = RaidPotionSoftDep.createRandomPotion(rng, runId);
                if (potion != null) {
                    items.add(potion);
                }
            }

            // 4. Tactical items (medkit 20%, smoke_bomb 14%, sonar_compass 12%, revive_syringe 10%, extract_flare 10%)
            if (rng.nextInt(100) < 20) {
                items.add(RaidTacticalItems.createMedkit(runId));
            }
            if (rng.nextInt(100) < 14) {
                items.add(RaidTacticalItems.createSmokeBomb(runId));
            }
            if (rng.nextInt(100) < 12) {
                items.add(RaidTacticalItems.createSonarCompass(runId));
            }
            if (chestSpec.lootTier().ordinal() >= RaidLootTier.TIER_2_ARCHIVE.ordinal()
                    && rng.nextInt(100) < 10) {
                items.add(RaidTacticalItems.createReviveSyringe(runId));
            }
            if (chestSpec.lootTier().ordinal() >= RaidLootTier.TIER_2_ARCHIVE.ordinal()
                    && rng.nextInt(100) < 10) {
                items.add(RaidTacticalItems.createExtractFlare(runId));
            }

            // 5. Curated rare supplements (1-2 slots, +1 under TREASURE_FEVER; NO copper/redstone stacks)
            int rareCount = chestSpec.lootTier().ordinal() >= RaidLootTier.TIER_3_VAULT.ordinal() ? 2 : 1;
            if (treasureFever) {
                rareCount++;
            }
            for (int i = 0; i < rareCount; i++) {
                items.add(createCuratedRare(rng, runId));
            }

            placeRandomSlots(inv, items, rng);
            chest.update(true, false);
        }
    }

    /**
     * Grants dynamic bonus artifacts when mid-run loot multipliers (Altar +35% / Ambush +15%)
     * exceed the initial chest population multiplier.
     */
    public static void addBonusArtifactIfHigherMultiplier(
            Chest chest,
            RaidTier runTier,
            String runId,
            double deltaMultiplier,
            long seed) {
        if (chest == null
                || runId == null
                || runId.isBlank()
                || !Double.isFinite(deltaMultiplier)
                || deltaMultiplier <= 0.05) {
            return;
        }
        Inventory inv = chest.getBlockInventory();
        if (inv == null) {
            return;
        }
        SplittableRandom rng = new SplittableRandom(RaidTreasureGenerator.mix64(seed));
        int count = deltaMultiplier >= 0.30 ? 2 : 1;
        int maxArtTier = runTier == RaidTier.TIER_4 ? 5 : 4;
        int baseTier = Math.max(1, Math.min(maxArtTier, tierNumber(runTier) + (rng.nextInt(100) < 35 ? 1 : 0)));
        for (int i = 0; i < count; i++) {
            ItemStack bonus = RaidArtifactItems.createArtifact(RaidArtifactCatalog.rollArtifact(baseTier, rng), runId);
            for (int slot = 0; slot < inv.getSize(); slot++) {
                ItemStack cur = inv.getItem(slot);
                if (cur == null || cur.getType().isAir()) {
                    inv.setItem(slot, bonus);
                    break;
                }
            }
        }
        chest.update(true, false);
    }

    /** Populates Wave 4A boss kill drops (artifacts + curated rares, never copper/redstone piles). */
    public static void populateBossDrops(
            List<ItemStack> drops,
            RaidTier runTier,
            String runId,
            long seed,
            double lootMultiplier) {
        if (drops == null || runId == null || runId.isBlank()) {
            return;
        }
        List<RaidArtifactCatalog.RolledArtifact> arts =
                RaidArtifactCatalog.rollBossArtifacts(runTier, seed, lootMultiplier);
        for (RaidArtifactCatalog.RolledArtifact art : arts) {
            drops.add(RaidArtifactItems.createArtifact(art, runId));
        }
        SplittableRandom rng = new SplittableRandom(RaidTreasureGenerator.mix64(seed ^ 0xB055D20DL));
        drops.add(createCuratedRare(rng, runId));
        if (rng.nextInt(100) < 50) {
            drops.add(rollRandomTactical(rng, runId));
        }
    }

    /** Rolls one of the 5 raid tactical utility items deterministically. */
    public static ItemStack rollRandomTactical(SplittableRandom rng, String runId) {
        int pick = rng.nextInt(100);
        if (pick < 28) {
            return RaidTacticalItems.createMedkit(runId);
        }
        if (pick < 52) {
            return RaidTacticalItems.createSmokeBomb(runId);
        }
        if (pick < 72) {
            return RaidTacticalItems.createSonarCompass(runId);
        }
        if (pick < 88) {
            return RaidTacticalItems.createReviveSyringe(runId);
        }
        return RaidTacticalItems.createExtractFlare(runId);
    }

    /** Rolls curated Wave 4A mob drops for active tiered runs (elites roll sealed tome + artifact chance). */
    public static List<ItemStack> rollTieredMobDrops(
            RaidMobArchetype archetype, RaidTier runTier, String runId, long seed) {
        if (archetype == null || runId == null || runId.isBlank()) {
            return List.of();
        }
        List<ItemStack> drops = new ArrayList<>();
        SplittableRandom rng = new SplittableRandom(RaidTreasureGenerator.mix64(seed ^ 0x40BD20DL));
        int runTierNum = tierNumber(runTier);
        int tomeTierNum = Math.min(3, runTierNum);
        if (archetype.elite()) {
            // Guaranteed Tier 1-4 artifact + 30% chance elite Sealed Skill Tome
            int aTier = switch (runTier != null ? runTier : RaidTier.TIER_1) {
                case TIER_4 -> 4;
                case TIER_3 -> 3;
                case TIER_2 -> 2;
                case TIER_1 -> 1;
            };
            drops.add(RaidArtifactItems.createArtifact(RaidArtifactCatalog.rollArtifact(aTier, rng), runId));
            if (rng.nextInt(100) < 30) {
                drops.add(RaidSealedTomeItems.createSealedTome(runId, tomeTierNum, false));
            }
            if (rng.nextInt(100) < 25) {
                drops.add(rollRandomTactical(rng, runId));
            }
        } else {
            // Normal mobs: curated rare or small chance (18%) of artifact / tactical item
            if (rng.nextInt(100) < 18) {
                int aTier = switch (runTier != null ? runTier : RaidTier.TIER_1) {
                    case TIER_4 -> 3;
                    case TIER_3 -> 2;
                    default -> 1;
                };
                drops.add(RaidArtifactItems.createArtifact(RaidArtifactCatalog.rollArtifact(aTier, rng), runId));
            }
            if (rng.nextInt(100) < 10) {
                drops.add(
                        rng.nextInt(100) < 60
                                ? RaidTacticalItems.createMedkit(runId)
                                : RaidTacticalItems.createSmokeBomb(runId));
            }
            if (drops.isEmpty() || rng.nextInt(100) < 40) {
                drops.add(createCuratedRare(rng, runId));
            }
        }
        return drops;
    }

    private static ItemStack createCuratedRare(SplittableRandom rng, String runId) {
        int pick = rng.nextInt(TOTAL_RARE_WEIGHT);
        int cum = 0;
        RareUtilityEntry chosen = CURATED_RARES.get(0);
        for (RareUtilityEntry e : CURATED_RARES) {
            cum += e.weight();
            if (pick < cum) {
                chosen = e;
                break;
            }
        }
        int amount =
                chosen.minAmount() == chosen.maxAmount()
                        ? chosen.minAmount()
                        : chosen.minAmount() + rng.nextInt(chosen.maxAmount() - chosen.minAmount() + 1);
        ItemStack stack = new ItemStack(chosen.material(), amount);
        if (chosen.material() == Material.ENCHANTED_BOOK && stack.getItemMeta() instanceof EnchantmentStorageMeta bookMeta) {
            Enchantment[] pool = {
                Enchantment.SHARPNESS,
                Enchantment.PROTECTION,
                Enchantment.EFFICIENCY,
                Enchantment.UNBREAKING,
                Enchantment.FORTUNE,
                Enchantment.LOOTING
            };
            Enchantment ench = pool[rng.nextInt(pool.length)];
            int lv = 1 + rng.nextInt(Math.max(1, Math.min(3, ench.getMaxLevel())));
            bookMeta.addStoredEnchant(ench, lv, true);
            stack.setItemMeta(bookMeta);
        }
        RaidLootTag.markActiveRun(stack, runId);
        return stack;
    }

    private static void placeRandomSlots(
            Inventory inv, List<ItemStack> items, SplittableRandom rng) {
        int size = Math.min(inv.getSize(), 27);
        if (size <= 0 || items.isEmpty()) {
            return;
        }
        List<Integer> slots = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            slots.add(i);
        }
        for (int i = size - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            Collections.swap(slots, i, j);
        }
        int count = Math.min(items.size(), size);
        for (int i = 0; i < count; i++) {
            inv.setItem(slots.get(i), items.get(i));
        }
    }

    private static int tierNumber(RaidTier tier) {
        if (tier == null) {
            return 1;
        }
        return switch (tier) {
            case TIER_1 -> 1;
            case TIER_2 -> 2;
            case TIER_3 -> 3;
            case TIER_4 -> 4;
        };
    }
}
