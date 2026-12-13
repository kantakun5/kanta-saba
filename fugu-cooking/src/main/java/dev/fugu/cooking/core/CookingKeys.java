package dev.fugu.cooking.core;

import java.util.Objects;
import org.bukkit.NamespacedKey;

/**
 * Locked PDC NamespacedKey constants for {@code fugu_cooking:*} and soft-dependency
 * {@code fugu_fishing:*} keys (B-184).
 */
public final class CookingKeys {
    public static final String NAMESPACE = "fugu_cooking";
    public static final String FISHING_NAMESPACE = "fugu_fishing";

    public static final NamespacedKey DISH_ID = key(NAMESPACE, "dish_id");
    public static final NamespacedKey STARS = key(NAMESPACE, "stars");
    public static final NamespacedKey SERVINGS = key(NAMESPACE, "servings");
    public static final NamespacedKey CHEF_UUID = key(NAMESPACE, "chef_uuid");
    public static final NamespacedKey CHEF_NAME = key(NAMESPACE, "chef_name");
    public static final NamespacedKey FEAST_TABLE = key(NAMESPACE, "feast_table");
    public static final NamespacedKey INGREDIENT_ID = key(NAMESPACE, "ingredient_id");
    public static final NamespacedKey SEED_ID = key(NAMESPACE, "seed_id");
    public static final NamespacedKey SEASONING_ID = key(NAMESPACE, "seasoning_id");
    public static final NamespacedKey UTENSIL_ID = key(NAMESPACE, "utensil_id");
    public static final NamespacedKey AI_COMBO_HASH = key(NAMESPACE, "ai_combo_hash");
    public static final NamespacedKey AI_VESSEL = key(NAMESPACE, "ai_vessel");
    public static final NamespacedKey VISUAL_ID = key(NAMESPACE, "visual_id");
    public static final NamespacedKey FISH_CREDIT = key(NAMESPACE, "fish_credit");
    public static final NamespacedKey FISH_HABITAT = key(NAMESPACE, "fish_habitat");

    // Entity & Buff PDC keys for DisplayEntity tracking and 1-slot cooking buff metadata
    public static final NamespacedKey ENTITY_KIND = key(NAMESPACE, "entity_kind");
    public static final NamespacedKey ENTITY_REF_ID = key(NAMESPACE, "entity_ref_id");
    public static final NamespacedKey BUFF_DISH_ID = key(NAMESPACE, "buff_dish_id");
    public static final NamespacedKey BUFF_DISPLAY_NAME = key(NAMESPACE, "buff_display_name");
    public static final NamespacedKey BUFF_STARS = key(NAMESPACE, "buff_stars");
    public static final NamespacedKey BUFF_EXPIRES_AT = key(NAMESPACE, "buff_expires_at");
    public static final NamespacedKey BUFF_REMAINING_TICKS = key(NAMESPACE, "buff_remaining_ticks");
    public static final NamespacedKey BUFF_SATIETY = key(NAMESPACE, "buff_satiety");
    public static final NamespacedKey BUFF_BIZARRE = key(NAMESPACE, "buff_bizarre");
    public static final NamespacedKey BUFF_EFFECTS = key(NAMESPACE, "buff_effects");
    public static final NamespacedKey DROP_REJECTED = key(NAMESPACE, "drop_rejected");

    // B-184 Fishing PDC contract (read-only zero-dependency integration)
    public static final NamespacedKey FISHING_FISH_ID = key(FISHING_NAMESPACE, "fish_id");
    public static final NamespacedKey FISHING_RARITY = key(FISHING_NAMESPACE, "rarity");
    public static final NamespacedKey FISHING_SIZE_CM = key(FISHING_NAMESPACE, "size_cm");
    public static final NamespacedKey FISHING_WEIGHT_KG = key(FISHING_NAMESPACE, "weight_kg");
    public static final NamespacedKey FISHING_CATCHER_UUID = key(FISHING_NAMESPACE, "catcher_uuid");
    public static final NamespacedKey FISHING_CATCHER_NAME = key(FISHING_NAMESPACE, "catcher_name");
    public static final NamespacedKey FISHING_CAUGHT_AT = key(FISHING_NAMESPACE, "caught_at");

    private CookingKeys() {}

    public static NamespacedKey modelKey(String modelId) {
        return key(NAMESPACE, modelId);
    }

    private static NamespacedKey key(String namespace, String path) {
        return Objects.requireNonNull(
                NamespacedKey.fromString(namespace + ":" + path),
                () -> "Invalid NamespacedKey: " + namespace + ":" + path);
    }
}
