package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.DoubleSupplier;
import org.bukkit.DyeColor;
import org.bukkit.GameRule;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.PiglinAbstract;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Zoglin;
import org.bukkit.entity.Zombie;
import org.bukkit.loot.Lootable;

/**
 * B-248 / B222-D014: independent native Looting generation. The six design conditions below are
 * the only path to extra items/XP; {@code EntityDeathEvent#getDrops()} is never read as a copy
 * source, so picked-up loot (tickets, diamonds, gear) can never be duplicated. Any failed
 * condition yields zero extra items and zero extra XP, leaving vanilla drops/XP untouched.
 */
public final class LootingNativeLootPolicy {

    private LootingNativeLootPolicy() {}

    /** One closed-table entry: plain, cookable (burning), or sheep-wool-only material. */
    public record NativeDropSpec(Material raw, Material cookedWhenBurning, boolean woolIfUnsheared) {
        static NativeDropSpec plain(Material raw) {
            return new NativeDropSpec(Objects.requireNonNull(raw), null, false);
        }

        static NativeDropSpec cookable(Material raw, Material cooked) {
            return new NativeDropSpec(
                    Objects.requireNonNull(raw), Objects.requireNonNull(cooked), false);
        }

        static NativeDropSpec wool(Material raw) {
            return new NativeDropSpec(Objects.requireNonNull(raw), null, true);
        }

        Material resolve(boolean burning, boolean sheared) {
            return resolve(burning, sheared, DyeColor.WHITE);
        }

        Material resolve(boolean burning, boolean sheared, DyeColor sheepColor) {
            if (woolIfUnsheared) {
                // Wool colour follows the sheep itself; {@code raw} is only the WHITE default.
                return sheared ? null : woolMaterialFor(sheepColor);
            }
            return burning && cookedWhenBurning != null ? cookedWhenBurning : raw;
        }

        /** Maps a sheep's dye colour to its wool material; unspecified colour is WHITE. */
        static Material woolMaterialFor(DyeColor sheepColor) {
            DyeColor color = sheepColor == null ? DyeColor.WHITE : sheepColor;
            return switch (color) {
                case WHITE -> Material.WHITE_WOOL;
                case ORANGE -> Material.ORANGE_WOOL;
                case MAGENTA -> Material.MAGENTA_WOOL;
                case LIGHT_BLUE -> Material.LIGHT_BLUE_WOOL;
                case YELLOW -> Material.YELLOW_WOOL;
                case LIME -> Material.LIME_WOOL;
                case PINK -> Material.PINK_WOOL;
                case GRAY -> Material.GRAY_WOOL;
                case LIGHT_GRAY -> Material.LIGHT_GRAY_WOOL;
                case CYAN -> Material.CYAN_WOOL;
                case PURPLE -> Material.PURPLE_WOOL;
                case BLUE -> Material.BLUE_WOOL;
                case BROWN -> Material.BROWN_WOOL;
                case GREEN -> Material.GREEN_WOOL;
                case RED -> Material.RED_WOOL;
                case BLACK -> Material.BLACK_WOOL;
            };
        }
    }

    /** Closed native-material table (design 7.1 condition 6); unlisted types grant nothing. */
    private static final Map<EntityType, List<NativeDropSpec>> TABLE = buildTable();

    private static Map<EntityType, List<NativeDropSpec>> buildTable() {
        Map<EntityType, List<NativeDropSpec>> table = new EnumMap<>(EntityType.class);
        put(table, EntityType.ZOMBIE, EntityType.HUSK, EntityType.DROWNED,
                List.of(NativeDropSpec.plain(Material.ROTTEN_FLESH)));
        put(table, EntityType.SKELETON, EntityType.STRAY, EntityType.BOGGED,
                List.of(NativeDropSpec.plain(Material.BONE), NativeDropSpec.plain(Material.ARROW)));
        put(table, EntityType.WITHER_SKELETON,
                List.of(NativeDropSpec.plain(Material.COAL), NativeDropSpec.plain(Material.BONE)));
        put(table, EntityType.CREEPER, List.of(NativeDropSpec.plain(Material.GUNPOWDER)));
        put(table, EntityType.SPIDER, EntityType.CAVE_SPIDER,
                List.of(NativeDropSpec.plain(Material.STRING),
                        NativeDropSpec.plain(Material.SPIDER_EYE)));
        put(table, EntityType.ENDERMAN, List.of(NativeDropSpec.plain(Material.ENDER_PEARL)));
        put(table, EntityType.BLAZE, List.of(NativeDropSpec.plain(Material.BLAZE_ROD)));
        put(table, EntityType.GHAST,
                List.of(NativeDropSpec.plain(Material.GUNPOWDER),
                        NativeDropSpec.plain(Material.GHAST_TEAR)));
        put(table, EntityType.MAGMA_CUBE, List.of(NativeDropSpec.plain(Material.MAGMA_CREAM)));
        put(table, EntityType.SLIME, List.of(NativeDropSpec.plain(Material.SLIME_BALL)));
        put(table, EntityType.WITCH,
                List.of(NativeDropSpec.plain(Material.REDSTONE),
                        NativeDropSpec.plain(Material.GLOWSTONE_DUST),
                        NativeDropSpec.plain(Material.SUGAR),
                        NativeDropSpec.plain(Material.GLASS_BOTTLE)));
        put(table, EntityType.PHANTOM, List.of(NativeDropSpec.plain(Material.PHANTOM_MEMBRANE)));
        put(table, EntityType.GUARDIAN, EntityType.ELDER_GUARDIAN,
                List.of(NativeDropSpec.plain(Material.PRISMARINE_SHARD)));
        put(table, EntityType.SHULKER, List.of(NativeDropSpec.plain(Material.SHULKER_SHELL)));
        put(table, EntityType.PIGLIN, EntityType.ZOMBIFIED_PIGLIN,
                List.of(NativeDropSpec.plain(Material.GOLD_NUGGET),
                        NativeDropSpec.plain(Material.ROTTEN_FLESH)));
        put(table, EntityType.COW, EntityType.MOOSHROOM,
                List.of(NativeDropSpec.cookable(Material.BEEF, Material.COOKED_BEEF),
                        NativeDropSpec.plain(Material.LEATHER)));
        put(table, EntityType.PIG,
                List.of(NativeDropSpec.cookable(Material.PORKCHOP, Material.COOKED_PORKCHOP)));
        put(table, EntityType.CHICKEN,
                List.of(NativeDropSpec.cookable(Material.CHICKEN, Material.COOKED_CHICKEN),
                        NativeDropSpec.plain(Material.FEATHER)));
        put(table, EntityType.SHEEP,
                List.of(NativeDropSpec.cookable(Material.MUTTON, Material.COOKED_MUTTON),
                        NativeDropSpec.wool(Material.WHITE_WOOL)));
        put(table, EntityType.RABBIT,
                List.of(NativeDropSpec.plain(Material.RABBIT_HIDE),
                        NativeDropSpec.cookable(Material.RABBIT, Material.COOKED_RABBIT)));
        put(table, EntityType.SQUID, List.of(NativeDropSpec.plain(Material.INK_SAC)));
        put(table, EntityType.GLOW_SQUID, List.of(NativeDropSpec.plain(Material.GLOW_INK_SAC)));
        put(table, EntityType.IRON_GOLEM, List.of(NativeDropSpec.plain(Material.IRON_INGOT)));
        return Map.copyOf(table);
    }

    private static void put(
            Map<EntityType, List<NativeDropSpec>> table,
            EntityType first,
            List<NativeDropSpec> specs) {
        table.put(first, specs);
    }

    private static void put(
            Map<EntityType, List<NativeDropSpec>> table,
            EntityType first,
            EntityType second,
            List<NativeDropSpec> specs) {
        table.put(first, specs);
        table.put(second, specs);
    }

    private static void put(
            Map<EntityType, List<NativeDropSpec>> table,
            EntityType first,
            EntityType second,
            EntityType third,
            List<NativeDropSpec> specs) {
        table.put(first, specs);
        table.put(second, specs);
        table.put(third, specs);
    }

    /** Condition 1 whitelist (design 7.1); {@code null}/CUSTOM/etc. are refused. */
    static final Set<String> NATURAL_SPAWN_REASONS =
            Set.of(
                    "NATURAL", "CHUNK_GEN", "SPAWNER", "TRIAL_SPAWNER", "REINFORCEMENTS",
                    "PATROL", "RAID", "NETHER_PORTAL", "VILLAGE_INVASION", "BREEDING", "EGG",
                    "BUILD_IRONGOLEM", "BUILD_SNOWMAN", "SLIME_SPLIT", "CURED", "DROWNED",
                    "INFECTION", "METAMORPHOSIS", "LIGHTNING", "JOCKEY", "TRAP",
                    "SILVERFISH_BLOCK", "BEEHIVE", "PIGLIN_ZOMBIFIED", "VILLAGE_DEFENSE",
                    "OCELOT_BABY", "MOUNT");

    static final Set<String> EXACT_EXCLUDED_TAGS =
            Set.of("fugu_combat_minion", "fugu_combat_training_dummy", "fugu_combat_studio_dummy",
                    "boss");

    static final List<String> EXCLUDED_TAG_PREFIXES = List.of("fugu_hunt_", "fugu_raid_", "fugu_pet");

    static final Set<String> EXACT_EXCLUDED_PDC_KEYS =
            Set.of(
                    "fugucombat:necro_minion_owner",
                    "fuguplayerux:pet_owner",
                    "fuguplayerux:pet_id",
                    "fugu_potions:decoy_owner");

    /**
     * Pure snapshot of every fact the six conditions inspect. {@code adult} is {@code null} for
     * non-{@code Ageable} entities, {@code slimeSize} {@code null} for non-{@code Slime},
     * {@code sheared} {@code null} for non-{@code Sheep}. {@code sheepColor} is the sheep's dye
     * colour (used only for the wool entry) and is normalised to {@link DyeColor#WHITE} when
     * unspecified, so sheep wool is never fixed to white for a coloured sheep.
     */
    public record Snapshot(
            String spawnReason,
            String worldName,
            boolean doMobLoot,
            boolean player,
            boolean mob,
            boolean tamed,
            Boolean adult,
            boolean concreteBaby,
            Integer slimeSize,
            Set<String> scoreboardTags,
            Set<String> pdcKeys,
            String lootTableKey,
            EntityType entityType,
            boolean burning,
            Boolean sheared,
            DyeColor sheepColor) {

        public Snapshot {
            scoreboardTags = scoreboardTags == null ? Set.of() : Set.copyOf(scoreboardTags);
            pdcKeys = pdcKeys == null ? Set.of() : Set.copyOf(pdcKeys);
            sheepColor = sheepColor == null ? DyeColor.WHITE : sheepColor;
        }

        /** Backwards-compatible constructor without a sheep colour (defaults to WHITE). */
        public Snapshot(
                String spawnReason,
                String worldName,
                boolean doMobLoot,
                boolean player,
                boolean mob,
                boolean tamed,
                Boolean adult,
                boolean concreteBaby,
                Integer slimeSize,
                Set<String> scoreboardTags,
                Set<String> pdcKeys,
                String lootTableKey,
                EntityType entityType,
                boolean burning,
                Boolean sheared) {
            this(
                    spawnReason,
                    worldName,
                    doMobLoot,
                    player,
                    mob,
                    tamed,
                    adult,
                    concreteBaby,
                    slimeSize,
                    scoreboardTags,
                    pdcKeys,
                    lootTableKey,
                    entityType,
                    burning,
                    sheared,
                    null);
        }
    }

    /** One generated native drop (material + generated amount, before stack packing). */
    public record DropAmount(Material material, int amount) {}

    /**
     * Extra drops/XP produced by {@link #resolve}; both are zero when any condition fails.
     * Materials/amounts (not {@code ItemStack}s) keep the policy unit-testable off-server; the
     * listener packs these into stacks and appends them to the vanilla death drops.
     */
    public record Result(List<DropAmount> items, int addedXp) {
        public static final Result NONE = new Result(List.of(), 0);
    }

    /** Extracts a {@link Snapshot} from a live entity; {@code null} (fail-closed) on any error. */
    public static Snapshot fromEntity(LivingEntity entity) {
        if (entity == null) {
            return null;
        }
        try {
            boolean doMobLoot = false;
            if (entity.getWorld() != null) {
                doMobLoot = Boolean.TRUE.equals(
                        entity.getWorld().getGameRuleValue(GameRule.DO_MOB_LOOT));
            }
            String lootTableKey = null;
            if (entity instanceof Lootable lootable && lootable.getLootTable() != null) {
                NamespacedKey key = lootable.getLootTable().getKey();
                lootTableKey = key == null ? null : key.toString();
            }
            List<String> pdcKeys = new ArrayList<>();
            for (NamespacedKey key : entity.getPersistentDataContainer().getKeys()) {
                pdcKeys.add(key.toString());
            }
            boolean concreteBaby =
                    (entity instanceof Zombie zombie && zombie.isBaby())
                            || (entity instanceof PiglinAbstract piglin && piglin.isBaby())
                            || (entity instanceof Zoglin zoglin && zoglin.isBaby());
            return new Snapshot(
                    entity.getEntitySpawnReason() == null
                            ? null
                            : entity.getEntitySpawnReason().name(),
                    entity.getWorld() == null ? null : entity.getWorld().getName(),
                    doMobLoot,
                    entity instanceof Player,
                    entity instanceof Mob,
                    entity instanceof Tameable tameable && tameable.isTamed(),
                    entity instanceof Ageable ageable ? ageable.isAdult() : null,
                    concreteBaby,
                    entity instanceof Slime slime ? slime.getSize() : null,
                    Set.copyOf(entity.getScoreboardTags()),
                    Set.copyOf(pdcKeys),
                    lootTableKey,
                    entity.getType(),
                    entity.getFireTicks() > 0,
                    entity instanceof Sheep sheep ? sheep.isSheared() : null,
                    entity instanceof Sheep sheep ? sheep.getColor() : null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isNaturalSpawnReason(String spawnReason) {
        return spawnReason != null && NATURAL_SPAWN_REASONS.contains(spawnReason);
    }

    static boolean isAllowedWorld(String worldName, Set<String> allowedWorlds) {
        if (worldName == null || allowedWorlds == null || allowedWorlds.isEmpty()) {
            return false;
        }
        if (worldName.startsWith("fugu_raid") || worldName.startsWith("fugu_hunt")) {
            return false;
        }
        return allowedWorlds.contains(worldName);
    }

    static boolean hasExcludedTag(Set<String> tags) {
        if (tags == null) {
            return false;
        }
        for (String tag : tags) {
            if (tag == null) {
                continue;
            }
            if (EXACT_EXCLUDED_TAGS.contains(tag)) {
                return true;
            }
            for (String prefix : EXCLUDED_TAG_PREFIXES) {
                if (tag.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean hasExcludedPdcKey(Set<String> pdcKeys) {
        if (pdcKeys == null) {
            return false;
        }
        for (String key : pdcKeys) {
            if (key == null) {
                continue;
            }
            if (EXACT_EXCLUDED_PDC_KEYS.contains(key)) {
                return true;
            }
            int colon = key.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String namespace = key.substring(0, colon);
            String path = key.substring(colon + 1);
            if (namespace.equals("fugu_raid")) {
                return true;
            }
            if (namespace.equals("fugucombat") && path.startsWith("training_dummy_")) {
                return true;
            }
        }
        return false;
    }

    static boolean hasVanillaEntityLootTable(String lootTableKey) {
        if (lootTableKey == null) {
            return false;
        }
        int colon = lootTableKey.indexOf(':');
        if (colon <= 0) {
            return false;
        }
        return lootTableKey.substring(0, colon).equals("minecraft")
                && lootTableKey.substring(colon + 1).startsWith("entities/");
    }

    /** Raw table specs for a type (empty when unlisted, i.e. condition 6 fails). */
    static List<NativeDropSpec> specsFor(EntityType type) {
        if (type == null) {
            return List.of();
        }
        return TABLE.getOrDefault(type, List.of());
    }

    /**
     * Resolved materials for a type: burning swaps cookable entries, a sheared sheep loses only
     * its wool entry (mutton/XP unaffected).
     */
    static List<Material> materialsFor(EntityType type, boolean burning, boolean sheared) {
        return materialsFor(type, burning, sheared, DyeColor.WHITE);
    }

    static List<Material> materialsFor(
            EntityType type, boolean burning, boolean sheared, DyeColor sheepColor) {
        List<Material> materials = new ArrayList<>();
        for (NativeDropSpec spec : specsFor(type)) {
            Material resolved = spec.resolve(burning, sheared, sheepColor);
            if (resolved != null) {
                materials.add(resolved);
            }
        }
        return List.copyOf(materials);
    }

    /** All six conditions; identical for extra items and extra XP. */
    public static boolean isEligible(Snapshot snapshot, Set<String> allowedWorlds) {
        if (snapshot == null) {
            return false;
        }
        // 1. Natural-origin spawn reason.
        if (!isNaturalSpawnReason(snapshot.spawnReason())) {
            return false;
        }
        // 2. World + mob-loot rule.
        if (!snapshot.doMobLoot() || !isAllowedWorld(snapshot.worldName(), allowedWorlds)) {
            return false;
        }
        // 3. Kind / ownership / every baby excluded / slime size.
        if (snapshot.player() || !snapshot.mob() || snapshot.tamed()) {
            return false;
        }
        if (snapshot.adult() != null && !snapshot.adult()) {
            return false;
        }
        if (snapshot.concreteBaby()) {
            return false;
        }
        if (snapshot.slimeSize() != null && snapshot.slimeSize() != 1) {
            return false;
        }
        // 4. Fugu scoreboard tags / PDC double wall.
        if (hasExcludedTag(snapshot.scoreboardTags())
                || hasExcludedPdcKey(snapshot.pdcKeys())) {
            return false;
        }
        // 5. Vanilla entity loot table.
        if (!hasVanillaEntityLootTable(snapshot.lootTableKey())) {
            return false;
        }
        // 6. Registered in the closed native-material table.
        boolean sheared = snapshot.sheared() != null && snapshot.sheared();
        return !materialsFor(snapshot.entityType(), snapshot.burning(), sheared, snapshot.sheepColor())
                .isEmpty();
    }

    /** Existing 50%-per-roll extra generation, applied only to native table entries. */
    static int rollExtras(int rolls, DoubleSupplier rng) {
        if (rolls <= 0 || rng == null) {
            return 0;
        }
        int extras = 0;
        for (int i = 0; i < rolls; i++) {
            if (rng.getAsDouble() < 0.50) {
                extras++;
            }
        }
        return extras;
    }

    /**
     * Resolves extra drops/XP for a snapshot. The snapshot carries no death-drop list, so mob
     * picked-up loot is structurally incapable of being copied here.
     */
    public static Result resolve(
            Snapshot snapshot, Set<String> allowedWorlds, int rolls, DoubleSupplier rng) {
        if (rolls <= 0 || !isEligible(snapshot, allowedWorlds)) {
            return Result.NONE;
        }
        boolean sheared = snapshot.sheared() != null && snapshot.sheared();
        List<DropAmount> items = new ArrayList<>();
        for (Material material :
                materialsFor(snapshot.entityType(), snapshot.burning(), sheared, snapshot.sheepColor())) {
            int extras = rollExtras(rolls, rng);
            if (extras > 0) {
                items.add(new DropAmount(material, extras));
            }
        }
        return new Result(List.copyOf(items), rolls);
    }

    /** Exposed for patrol/test audit of the closed table (unmodifiable view). */
    static Map<EntityType, List<NativeDropSpec>> table() {
        Map<EntityType, List<NativeDropSpec>> copy = new LinkedHashMap<>();
        TABLE.forEach((type, specs) -> copy.put(type, List.copyOf(specs)));
        return Map.copyOf(copy);
    }
}
