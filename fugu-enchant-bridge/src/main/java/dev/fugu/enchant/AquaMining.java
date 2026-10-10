package dev.fugu.enchant;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Aqua Affinity mining helpers: efficiency-like speed + tunnel depth. */
public final class AquaMining {
    private AquaMining() {}

    /** Same shape as Efficiency Bridge: min(cap, 1 + soft²). */
    public static double efficiencyLikeBonus(int soft, double cap) {
        if (soft <= 0) {
            return 0.0;
        }
        return Math.min(cap, 1.0 + (double) soft * (double) soft);
    }

    /**
     * Extra blocks behind the broken face. Instant unlocks +1; every {@code step} levels adds +1
     * more (Lv50 → 2, Lv100 → 3, …).
     */
    public static int tunnelDepth(int soft, boolean instant, int step) {
        if (!instant || soft <= 0) {
            return 0;
        }
        int s = Math.max(1, step);
        return 1 + soft / s;
    }

    public static boolean wouldInstantBreak(Player player, Block block, int aquaSoft, double bonusCap) {
        if (player == null || block == null) {
            return false;
        }
        if (player.getGameMode() == GameMode.CREATIVE) {
            return true;
        }
        Material type = block.getType();
        float hardness = type.getHardness();
        if (hardness < 0.0f) {
            return false;
        }
        if (hardness == 0.0f) {
            return true;
        }
        ItemStack tool = player.getInventory().getItemInMainHand();
        float speed = approximateDestroySpeed(tool, type);
        if (aquaSoft > 0) {
            speed += (float) efficiencyLikeBonus(aquaSoft, bonusCap);
        }
        return speed >= hardness * 30.0f;
    }

    /** Offline-safe tool speed estimate (Paper destroy-speed APIs vary by version). */
    static float approximateDestroySpeed(ItemStack tool, Material blockType) {
        if (tool == null || tool.getType().isAir()) {
            return 1.0f;
        }
        Material toolType = tool.getType();
        String name = toolType.name();
        float base;
        if (name.endsWith("_PICKAXE")) {
            base =
                    switch (toolType) {
                        case WOODEN_PICKAXE -> 2.0f;
                        case STONE_PICKAXE -> 4.0f;
                        case IRON_PICKAXE -> 6.0f;
                        case DIAMOND_PICKAXE -> 8.0f;
                        case NETHERITE_PICKAXE -> 9.0f;
                        case GOLDEN_PICKAXE -> 12.0f;
                        default -> 2.0f;
                    };
        } else if (name.endsWith("_AXE")) {
            base =
                    switch (toolType) {
                        case WOODEN_AXE -> 2.0f;
                        case STONE_AXE -> 4.0f;
                        case IRON_AXE -> 6.0f;
                        case DIAMOND_AXE -> 8.0f;
                        case NETHERITE_AXE -> 9.0f;
                        case GOLDEN_AXE -> 12.0f;
                        default -> 2.0f;
                    };
        } else if (name.endsWith("_SHOVEL")) {
            base =
                    switch (toolType) {
                        case WOODEN_SHOVEL -> 2.0f;
                        case STONE_SHOVEL -> 4.0f;
                        case IRON_SHOVEL -> 6.0f;
                        case DIAMOND_SHOVEL -> 8.0f;
                        case NETHERITE_SHOVEL -> 9.0f;
                        case GOLDEN_SHOVEL -> 12.0f;
                        default -> 2.0f;
                    };
        } else {
            base = 1.0f;
        }
        if (!isLikelyPreferredTool(toolType, blockType)) {
            return Math.min(base, 1.0f);
        }
        return base;
    }

    private static boolean isLikelyPreferredTool(Material tool, Material block) {
        String t = tool.name();
        String b = block.name();
        if (t.endsWith("_PICKAXE")) {
            return b.contains("ORE")
                    || b.contains("STONE")
                    || b.contains("DEEPSLATE")
                    || b.contains("NETHERRACK")
                    || b.contains("OBSIDIAN")
                    || b.contains("COBBLE")
                    || b.contains("BRICK")
                    || b.contains("CONCRETE")
                    || b.equals("ANCIENT_DEBRIS")
                    || b.contains("IRON")
                    || b.contains("GOLD")
                    || b.contains("COPPER")
                    || b.contains("AMETHYST")
                    || b.contains("BASALT")
                    || b.contains("BLACKSTONE")
                    || b.contains("END_STONE")
                    || b.contains("TERRACOTTA")
                    || b.contains("PRISMARINE")
                    || b.contains("QUARTZ")
                    || b.contains("SANDSTONE")
                    || b.contains("ICE")
                    || b.contains("CORAL_BLOCK");
        }
        if (t.endsWith("_AXE")) {
            return b.contains("LOG")
                    || b.contains("WOOD")
                    || b.contains("PLANKS")
                    || b.contains("FENCE")
                    || b.contains("DOOR")
                    || b.contains("SIGN")
                    || b.contains("BAMBOO")
                    || b.contains("CHEST")
                    || b.contains("BARREL")
                    || b.contains("BOOKSHELF")
                    || b.contains("PUMPKIN")
                    || b.contains("MELON");
        }
        if (t.endsWith("_SHOVEL")) {
            return b.contains("DIRT")
                    || b.contains("SAND")
                    || b.contains("GRAVEL")
                    || b.contains("CLAY")
                    || b.contains("SOUL")
                    || b.contains("SNOW")
                    || b.contains("MUD")
                    || b.equals("GRASS_BLOCK")
                    || b.equals("PODZOL")
                    || b.equals("MYCELIUM")
                    || b.equals("FARMLAND");
        }
        return true;
    }
}
