package dev.fugu.qol.feature.b243c3;

import java.util.logging.Level;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-243c-3 external-plugin guard bundle: registers the standard Bukkit listeners (SilkSpawners,
 * adjacency, MinecartTrains) and dynamically hooks the third-party events of VillagerInABukkit,
 * SilkSpawners_v2, Hopplet and Bookshelf when those plugins are (or become) enabled.
 *
 * <p>Profile S isolation: this class (referenced directly from {@code FuguQolPlugin}) exposes no
 * {@code dev.fugu.api.qol.*} type in any public signature or field; SPI lookups live in the
 * package-private {@link B243c3SpiBridgeHelper} behind {@link B243c3ProtectionLookup} and are
 * invoked under {@code try/catch (LinkageError | RuntimeException)} there.
 */
public final class B243c3ExternalPluginGuards implements Listener {

    private static final String VILLAGER_PLUGIN = "VillagerInABukkit";
    private static final String SILK_PLUGIN = "SilkSpawners_v2";
    private static final String HOPPLET_PLUGIN = "Hopplet";
    private static final String BOOKSHELF_PLUGIN = "Bookshelf";

    private final JavaPlugin owner;
    private final B243c3ProtectionLookup lookup;
    private final B243c3VillagerGuard villagerGuard;
    private final B243c3SilkSpawnersGuard silkGuard;
    private final B243c3AdjacencyGuard adjacencyGuard;
    private final B243c3HoppletBookshelfGuard hoppletBookshelfGuard;
    private final B243c3MinecartTrainsGuard minecartGuard;

    B243c3ExternalPluginGuards(JavaPlugin owner, B243c3ProtectionLookup lookup) {
        this.owner = owner;
        this.lookup = lookup == null ? new B243c3ProtectionLookup() : lookup;
        this.villagerGuard = new B243c3VillagerGuard(this.lookup);
        this.silkGuard = new B243c3SilkSpawnersGuard(this.lookup);
        this.adjacencyGuard = new B243c3AdjacencyGuard(this.lookup);
        this.hoppletBookshelfGuard = new B243c3HoppletBookshelfGuard(this.lookup);
        this.minecartGuard = new B243c3MinecartTrainsGuard(this.lookup);
    }

    /**
     * Creates the guard bundle, registers all listeners and hooks the dynamic events of any
     * already-enabled target plugins. Never touches SPI types directly.
     */
    public static B243c3ExternalPluginGuards register(JavaPlugin owner) {
        B243c3ExternalPluginGuards guards = new B243c3ExternalPluginGuards(owner, new B243c3ProtectionLookup());
        var manager = owner.getServer().getPluginManager();
        manager.registerEvents(guards, owner);
        manager.registerEvents(guards.silkGuard, owner);
        manager.registerEvents(guards.adjacencyGuard, owner);
        manager.registerEvents(guards.minecartGuard, owner);
        guards.hookDynamicEventsForEnabledPlugins();
        return guards;
    }

    /** Unregisters every listener owned by this bundle and forgets dynamic registrations. */
    public void cleanup() {
        HandlerList.unregisterAll(this);
        HandlerList.unregisterAll(silkGuard);
        HandlerList.unregisterAll(adjacencyGuard);
        HandlerList.unregisterAll(minecartGuard);
        B243c3DynamicEventAdapter.forgetListener(this);
        minecartGuard.clearSnapshots();
    }

    /** Protection lookup accessor (no SPI type is exposed). */
    public B243c3ProtectionLookup protectionLookup() {
        return lookup;
    }

    // ---- dynamic registration lifecycle ----

    private void hookDynamicEventsForEnabledPlugins() {
        var manager = owner.getServer().getPluginManager();
        hookPlugin(manager.getPlugin(VILLAGER_PLUGIN));
        hookPlugin(manager.getPlugin(SILK_PLUGIN));
        hookPlugin(manager.getPlugin(HOPPLET_PLUGIN));
        hookPlugin(manager.getPlugin(BOOKSHELF_PLUGIN));
    }

    private void hookPlugin(Plugin target) {
        if (target == null) {
            return;
        }
        String name = target.getName();
        try {
            if (VILLAGER_PLUGIN.equalsIgnoreCase(name)) {
                hookVillager(target);
            } else if (SILK_PLUGIN.equalsIgnoreCase(name)) {
                hookSilk(target);
            } else if (HOPPLET_PLUGIN.equalsIgnoreCase(name)) {
                B243c3DynamicEventAdapter.tryRegister(
                        target, owner, "au.lupine.hopplet.event.PreFilterEditByPlayerEvent", this,
                        EventPriority.HIGHEST,
                        (listener, event) -> hoppletBookshelfGuard.handlePreFilterEdit(event));
            } else if (BOOKSHELF_PLUGIN.equalsIgnoreCase(name)) {
                B243c3DynamicEventAdapter.tryRegister(
                        target, owner, "com.loohp.bookshelf.api.events.PlayerOpenBookshelfEvent", this,
                        EventPriority.HIGHEST,
                        (listener, event) -> hoppletBookshelfGuard.handlePlayerOpenBookshelf(event));
            }
        } catch (RuntimeException ex) {
            owner.getLogger().log(Level.WARNING, "B-243c-3 動的フックに失敗しました (" + name + ")", ex);
        }
    }

    private void hookVillager(Plugin target) {
        B243c3DynamicEventAdapter.tryRegister(
                target, owner, "com.imjustdoom.villagerinabucket.event.PreVillagerPickupEvent", this,
                EventPriority.HIGHEST, (listener, event) -> villagerGuard.handlePickup(event));
        B243c3DynamicEventAdapter.tryRegister(
                target, owner,
                "com.imjustdoom.villagerinabucket.event.PreVillagerDispenserPickupEvent", this,
                EventPriority.HIGHEST, (listener, event) -> villagerGuard.handleDispenserPickup(event));
        B243c3DynamicEventAdapter.tryRegister(
                target, owner, "com.imjustdoom.villagerinabucket.event.PreVillagerPlaceEvent", this,
                EventPriority.HIGHEST, (listener, event) -> villagerGuard.handlePlace(event));
        B243c3DynamicEventAdapter.tryRegister(
                target, owner,
                "com.imjustdoom.villagerinabucket.event.PreVillagerDispenserPlaceEvent", this,
                EventPriority.HIGHEST, (listener, event) -> villagerGuard.handleDispenserPlace(event));
    }

    private void hookSilk(Plugin target) {
        B243c3DynamicEventAdapter.tryRegister(
                target, owner, "de.corneliusmay.silkspawners.api.events.SpawnerBreakEvent", this,
                EventPriority.HIGHEST, (listener, event) -> silkGuard.handleSpawnerBreak(event));
        B243c3DynamicEventAdapter.tryRegister(
                target, owner, "de.corneliusmay.silkspawners.api.events.SpawnerPlaceEvent", this,
                EventPriority.HIGHEST, (listener, event) -> silkGuard.handleSpawnerPlace(event));
        B243c3DynamicEventAdapter.tryRegister(
                target, owner, "de.corneliusmay.silkspawners.api.events.SpawnerChangeEvent", this,
                EventPriority.HIGHEST, (listener, event) -> silkGuard.handleSpawnerChange(event));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        if (event != null && event.getPlugin() != null) {
            hookPlugin(event.getPlugin());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        if (event != null && event.getPlugin() != null) {
            B243c3DynamicEventAdapter.forgetPlugin(event.getPlugin().getName());
        }
    }
}
