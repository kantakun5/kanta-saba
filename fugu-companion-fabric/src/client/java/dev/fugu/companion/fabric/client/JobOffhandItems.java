package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.motion.JobVisualProfile;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.OffhandKind;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Maps canonical job IDs and main-hand items to vanilla virtual off-hand {@link ItemStack}s. */
public final class JobOffhandItems {
    private JobOffhandItems() {}

    public static ItemStack resolveStack(String jobId, ItemStack mainHand) {
        OffhandKind kind = JobVisualProfile.offhandKind(jobId);
        return switch (kind) {
            case NONE -> ItemStack.EMPTY;
            case TWIN_BLADE -> new ItemStack(resolveTwinBladeItem(mainHand));
            case ARCANE_GRIMOIRE -> new ItemStack(Items.ENCHANTED_BOOK);
            case HOLY_RELIC -> new ItemStack(Items.TOTEM_OF_UNDYING);
            case SOUL_LANTERN -> new ItemStack(Items.SOUL_LANTERN);
            case QUIVER_ARROW -> new ItemStack(Items.SPECTRAL_ARROW);
            case GUARD_BUCKLER -> new ItemStack(Items.SHIELD);
        };
    }

    private static Item resolveTwinBladeItem(ItemStack mainHand) {
        if (mainHand == null || mainHand.isEmpty()) {
            return Items.IRON_SWORD;
        }
        Item item = mainHand.getItem();
        if (item == Items.NETHERITE_SWORD
                || item == Items.DIAMOND_SWORD
                || item == Items.GOLDEN_SWORD
                || item == Items.IRON_SWORD
                || item == Items.STONE_SWORD
                || item == Items.WOODEN_SWORD) {
            return item;
        }
        return Items.IRON_SWORD;
    }

    /** Headless-safe mapping helper used by pure unit tests without Minecraft item bootstrap. */
    public static String resolveVanillaItemKey(OffhandKind kind, String mainHandItemKey) {
        if (kind == null || kind == OffhandKind.NONE) {
            return "";
        }
        return switch (kind) {
            case NONE -> "";
            case TWIN_BLADE -> switch (mainHandItemKey == null ? "" : mainHandItemKey) {
                case "NETHERITE_SWORD",
                        "DIAMOND_SWORD",
                        "GOLDEN_SWORD",
                        "IRON_SWORD",
                        "STONE_SWORD",
                        "WOODEN_SWORD" ->
                        mainHandItemKey;
                default -> "IRON_SWORD";
            };
            case ARCANE_GRIMOIRE -> "ENCHANTED_BOOK";
            case HOLY_RELIC -> "TOTEM_OF_UNDYING";
            case SOUL_LANTERN -> "SOUL_LANTERN";
            case QUIVER_ARROW -> "SPECTRAL_ARROW";
            case GUARD_BUCKLER -> "SHIELD";
        };
    }
}
