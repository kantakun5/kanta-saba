package dev.fugu.tv.furniture;

import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** TV furniture item factory and identification (single issuance source). */
public final class TvItems {

    public static final String NAMESPACE = "fugu_tv";
    public static final NamespacedKey KEY_PLACE_ITEM = new NamespacedKey(NAMESPACE, "place_item");
    public static final NamespacedKey KEY_PLACEMENT_TOKEN = new NamespacedKey(NAMESPACE, "placement_token");
    public static final NamespacedKey KEY_EQUIPMENT_TAG = new NamespacedKey(NAMESPACE, "equipment_tag");
    public static final NamespacedKey KEY_TV_ID = new NamespacedKey(NAMESPACE, "tv_id");
    public static final NamespacedKey KEY_INSTALLATION_GENERATION =
            new NamespacedKey(NAMESPACE, "installation_generation");
    public static final NamespacedKey KEY_BOOT_INSTANCE_ID = new NamespacedKey(NAMESPACE, "boot_instance_id");
    public static final String BASE_MATERIAL_NAME = "POLISHED_BLACKSTONE_SLAB";

    public TvItems() {}

    public ItemStack create(TvFurnitureSpec spec, String placementToken) {
        if (spec == null || placementToken == null || placementToken.isBlank()) {
            throw new IllegalArgumentException("spec and placementToken required");
        }
        ItemStack stack = new ItemStack(Material.POLISHED_BLACKSTONE_SLAB, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setMaxStackSize(1);
            meta.setItemModel(NamespacedKey.fromString(spec.skuId()));
            // CUSTOM_NAME non-empty is the second crafting barrier (isUsableForCrafting==false).
            meta.displayName(Component.text(displayNameFor(spec)));
            meta.getPersistentDataContainer().set(KEY_PLACE_ITEM, PersistentDataType.BYTE, (byte) 1);
            meta.getPersistentDataContainer().set(KEY_PLACEMENT_TOKEN, PersistentDataType.STRING, placementToken);
            meta.getPersistentDataContainer().set(KEY_EQUIPMENT_TAG, PersistentDataType.STRING, spec.skuId());
            stack.setItemMeta(meta);
        }
        stack.setAmount(1);
        return stack;
    }

    public static String displayNameFor(TvFurnitureSpec spec) {
        return switch (spec) {
            case SMALL_1X1 -> "Fugu TV 1x1";
            case WIDE_3X2 -> "Fugu TV 3x2";
            case THEATER_4X3 -> "Fugu TV 4x3";
        };
    }

    /** True if any of the 3 item PDC keys is present (even with malformed type). */
    public static boolean isAnyTvItem(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        var pdc = meta.getPersistentDataContainer();
        if (pdc.has(KEY_PLACE_ITEM) || pdc.has(KEY_PLACEMENT_TOKEN) || pdc.has(KEY_EQUIPMENT_TAG)) {
            return true;
        }
        return containsTvInBundle(meta);
    }

    public static boolean containsTvItem(ItemStack stack) {
        return isAnyTvItem(stack);
    }

    public static boolean containsTvInBundle(ItemMeta meta) {
        if (meta instanceof BundleMeta bundle) {
            for (ItemStack inner : bundle.getItems()) {
                if (isAnyTvItem(inner)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean isBundle(ItemStack stack) {
        return stack != null && stack.hasItemMeta() && stack.getItemMeta() instanceof BundleMeta;
    }

    public static String placementTokenOf(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        try {
            return meta.getPersistentDataContainer().get(KEY_PLACEMENT_TOKEN, PersistentDataType.STRING);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static String equipmentTagOf(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        try {
            return meta.getPersistentDataContainer().get(KEY_EQUIPMENT_TAG, PersistentDataType.STRING);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static boolean hasAnyTvItem(ItemStack[] stacks) {
        if (stacks == null) {
            return false;
        }
        for (ItemStack s : stacks) {
            if (isAnyTvItem(s)) {
                return true;
            }
        }
        return false;
    }

    /** Deterministic fingerprint for pre-submission identity checks. */
    public static String fingerprint(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "air";
        }
        String base;
        try {
            base = Base64.getEncoder().encodeToString(stack.serializeAsBytes());
        } catch (RuntimeException e) {
            base = stack.getType().name() + ":" + stack.getAmount() + ":" + placementTokenOf(stack);
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(base.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
