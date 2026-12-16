package dev.fugu.villager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.util.RayTraceResult;

/** Spawns and restores fixed-trader villagers. */
public final class TraderSpawnService {
    private final TraderCatalog catalog;
    private final TraderKeys keys;
    private final BetterModelHook betterModel;
    private volatile TraderLocationStore locationStore;
    private volatile TraderAuthorityStore authorityStore;

    public TraderSpawnService(
            TraderCatalog catalog, TraderKeys keys, BetterModelHook betterModel) {
        this(catalog, keys, betterModel, null);
    }

    public TraderSpawnService(
            TraderCatalog catalog,
            TraderKeys keys,
            BetterModelHook betterModel,
            TraderLocationStore locationStore) {
        this.catalog = catalog;
        this.keys = keys;
        this.betterModel = betterModel;
        this.locationStore = locationStore;
    }

    public void setLocationStore(TraderLocationStore locationStore) {
        this.locationStore = locationStore;
    }

    public void setAuthorityStore(TraderAuthorityStore authorityStore) {
        this.authorityStore = authorityStore;
    }

    public Villager spawn(Player player, String id) {
        TraderDefinition def =
                catalog.get(id)
                        .orElseThrow(() -> new IllegalArgumentException("unknown trader: " + id));
        Location location = spawnLocation(player);
        return spawnAt(location, def);
    }

    public Villager spawnAt(Location location, String id) {
        TraderDefinition def =
                catalog.get(id)
                        .orElseThrow(() -> new IllegalArgumentException("unknown trader: " + id));
        return spawnAt(location, def);
    }

    private Villager spawnAt(Location location, TraderDefinition def) {
        World world = location.getWorld();
        if (world == null) {
            throw new IllegalArgumentException("world is not loaded");
        }
        Villager spawned =
                world.spawn(
                        location,
                        Villager.class,
                        villager -> {
                            apply(villager, def, true);
                            keys.restockDay(villager, TraderRestockService.dayKey(Instant.now()));
                        });
        // §5.1 route ①: an admin-spawned trader becomes the authoritative NPC for its trader id.
        TraderAuthorityStore authority = authorityStore;
        if (authority != null) {
            authority.bind(
                    def.id(),
                    spawned.getUniqueId(),
                    world.getName(),
                    location.getX(),
                    location.getY(),
                    location.getZ(),
                    "spawn");
        }
        recordLocation(def.id(), spawned);
        return spawned;
    }

    /** Re-applies names, professions, flags, and missing recipes to a loaded trader. */
    public void applyLoaded(Villager villager) {
        String id = keys.traderId(villager);
        if (id == null) {
            return;
        }
        TraderDefinition def = catalog.get(id).orElse(null);
        if (def == null) {
            return;
        }
        boolean missingRecipes =
                villager.getRecipes().isEmpty()
                        || villager.getRecipeCount() != def.items().size();
        apply(villager, def, missingRecipes);
        if (!def.model().isBlank()) {
            betterModel.apply(villager, def.model());
        }
        if (keys.restockDay(villager) == null) {
            keys.restockDay(villager, TraderRestockService.dayKey(Instant.now()));
        }
        recordLocation(id, villager);
    }

    public void reapplyAll() {
        for (World world : Bukkit.getWorlds()) {
            for (Villager villager : world.getEntitiesByClass(Villager.class)) {
                applyLoaded(villager);
            }
        }
    }

    /** Rebuilds recipes from the current catalog (admin reload). */
    public void rebuildAll() {
        for (World world : Bukkit.getWorlds()) {
            for (Villager villager : world.getEntitiesByClass(Villager.class)) {
                String id = keys.traderId(villager);
                if (id == null) {
                    continue;
                }
                catalog.get(id)
                        .ifPresent(
                                def -> {
                                    betterModel.remove(villager);
                                    apply(villager, def, true);
                                    keys.restockDay(
                                            villager, TraderRestockService.dayKey(Instant.now()));
                                    recordLocation(id, villager);
                                });
            }
        }
    }

    public boolean removeLookedAt(Player player) {
        RayTraceResult hit =
                player.getWorld()
                        .rayTraceEntities(
                                player.getEyeLocation(),
                                player.getEyeLocation().getDirection(),
                                6.0,
                                entity ->
                                        entity instanceof Villager
                                                && keys.traderId(entity) != null);
        if (hit == null || !(hit.getHitEntity() instanceof Villager villager)) {
            player.sendMessage("トレーダーを見てください");
            return false;
        }
        String id = keys.traderId(villager);
        betterModel.remove(villager);
        villager.remove();
        TraderAuthorityStore authority = authorityStore;
        if (authority != null
                && authority.isActiveMatch(id, villager.getUniqueId())) {
            authority.revoke(id, "remove:" + player.getUniqueId());
        }
        removeTraderLocationForRemovedEntity(locationStore, id, villager.getUniqueId());
        player.sendMessage("トレーダーを削除しました id=" + id);
        return true;
    }

    static void removeTraderLocationForRemovedEntity(
            TraderLocationStore store, String traderId, UUID entityUuid) {
        if (store == null) {
            return;
        }
        int removed = store.removeByEntityUuid(entityUuid);
        if (removed == 0 && traderId != null && !traderId.isBlank()) {
            store.get(traderId)
                    .filter(loc -> loc.entityUuid() == null)
                    .ifPresent(loc -> store.remove(traderId));
        }
    }

    /**
     * Fail-closed location-cache gate (design §5.1): no authority store wired means no cache
     * update at all; with one, only an active registry match qualifies. Pure for unit tests.
     */
    static boolean shouldRecordLocation(
            TraderAuthorityStore authority, String traderId, UUID entityUuid) {
        return authority != null && authority.isActiveMatch(traderId, entityUuid);
    }

    private void recordLocation(String traderId, Villager villager) {
        TraderLocationStore store = locationStore;
        if (store == null || traderId == null || villager == null || !villager.isValid()) {
            return;
        }
        TraderAuthorityStore authority = authorityStore;
        if (!shouldRecordLocation(authority, traderId, villager.getUniqueId())) {
            return;
        }
        Location loc = villager.getLocation();
        World world = loc.getWorld();
        if (world == null) {
            return;
        }
        store.upsert(
                traderId,
                world.getName(),
                loc.getX(),
                loc.getY(),
                loc.getZ(),
                villager.getUniqueId(),
                System.currentTimeMillis());
    }

    private void apply(Villager villager, TraderDefinition def, boolean resetRecipes) {
        villager.customName(Component.text(def.displayName(), NamedTextColor.GOLD));
        villager.setCustomNameVisible(true);
        villager.setProfession(profession(def.profession()));
        villager.setVillagerType(type(def.type()));
        villager.setVillagerLevel(5);
        villager.setAI(false);
        villager.setInvulnerable(true);
        villager.setPersistent(true);
        villager.setRemoveWhenFarAway(false);
        villager.setCollidable(false);
        villager.setSilent(true);
        keys.traderId(villager, def.id());
        if (resetRecipes || villager.getRecipes().isEmpty()) {
            villager.setRecipes(buildRecipes(def));
        }
        if (resetRecipes && !def.model().isBlank()) {
            betterModel.apply(villager, def.model());
        }
    }

    private static List<MerchantRecipe> buildRecipes(TraderDefinition def) {
        List<MerchantRecipe> recipes = new ArrayList<>();
        for (TraderItem item : def.items()) {
            MerchantRecipe recipe =
                    new MerchantRecipe(item.createStack(), 0, Math.max(1, item.stock()), false);
            recipe.addIngredient(ItemStack.of(Material.EMERALD, 1));
            recipes.add(recipe);
        }
        return recipes;
    }

    private static Location spawnLocation(Player player) {
        Block target = player.getTargetBlockExact(5);
        Location location;
        if (target != null && !target.getType().isAir() && !target.isLiquid()) {
            location = target.getRelative(BlockFace.UP).getLocation().add(0.5, 0.0, 0.5);
        } else {
            location =
                    player.getLocation()
                            .clone()
                            .add(
                                    player.getLocation()
                                            .getDirection()
                                            .setY(0)
                                            .normalize()
                                            .multiply(2));
        }
        location.setYaw(player.getLocation().getYaw());
        location.setPitch(0.0f);
        return location;
    }

    public static Villager.Profession profession(String raw) {
        return switch (raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT)) {
            case "ARMORER" -> Villager.Profession.ARMORER;
            case "BUTCHER" -> Villager.Profession.BUTCHER;
            case "CARTOGRAPHER" -> Villager.Profession.CARTOGRAPHER;
            case "CLERIC" -> Villager.Profession.CLERIC;
            case "FARMER" -> Villager.Profession.FARMER;
            case "FISHERMAN" -> Villager.Profession.FISHERMAN;
            case "FLETCHER" -> Villager.Profession.FLETCHER;
            case "LEATHERWORKER" -> Villager.Profession.LEATHERWORKER;
            case "LIBRARIAN" -> Villager.Profession.LIBRARIAN;
            case "MASON" -> Villager.Profession.MASON;
            case "SHEPHERD" -> Villager.Profession.SHEPHERD;
            case "TOOLSMITH" -> Villager.Profession.TOOLSMITH;
            case "WEAPONSMITH" -> Villager.Profession.WEAPONSMITH;
            default -> Villager.Profession.NITWIT;
        };
    }

    public static Villager.Type type(String raw) {
        return switch (raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT)) {
            case "DESERT" -> Villager.Type.DESERT;
            case "JUNGLE" -> Villager.Type.JUNGLE;
            case "SAVANNA" -> Villager.Type.SAVANNA;
            case "SNOW" -> Villager.Type.SNOW;
            case "SWAMP" -> Villager.Type.SWAMP;
            case "TAIGA" -> Villager.Type.TAIGA;
            default -> Villager.Type.PLAINS;
        };
    }
}
