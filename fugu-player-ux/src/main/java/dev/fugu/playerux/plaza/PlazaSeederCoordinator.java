package dev.fugu.playerux.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaCookingSeeder;
import dev.fugu.api.plaza.PlazaLoungeSeeder;
import dev.fugu.api.plaza.PlazaPotionSeeder;
import dev.fugu.api.plaza.PlazaTraderSeeder;
import dev.fugu.playerux.FuguPlayerUxPlugin;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginEnableEvent;

/**
 * 公共設備シード SPI の結線調整（B-304 §3.6）。
 *
 * <p>広場が実効有効（所有確認済み {@code worldUid}）のときのみ、
 * {@link PluginEnableEvent} と12回×100 tickリトライで4 SPI（商人・調理台・
 * ラウンジ卓・錬金炉）を呼び出す。spec は全て所有 UID と設計図世代に束縛する。
 */
public final class PlazaSeederCoordinator implements Listener {

    public static final int MAX_RETRY_ATTEMPTS = 12;

    private final FuguPlayerUxPlugin plugin;
    private final PlazaWorldService worldService;
    private int taskId = -1;
    private int attempts;
    private volatile String lastSummary = "未試行";

    public PlazaSeederCoordinator(FuguPlayerUxPlugin plugin, PlazaWorldService worldService) {
        this.plugin = plugin;
        this.worldService = worldService;
    }

    public synchronized void start() {
        if (taskId != -1) {
            return;
        }
        taskId = Bukkit.getScheduler()
                .runTaskTimer(plugin, () -> {
                    attempts++;
                    attemptAll();
                    if (attempts >= MAX_RETRY_ATTEMPTS) {
                        shutdown();
                    }
                }, 100L, 100L)
                .getTaskId();
        attemptAll();
    }

    public synchronized void shutdown() {
        if (taskId != -1) {
            Bukkit.getScheduler().cancelTask(taskId);
            taskId = -1;
        }
    }

    @EventHandler
    public void onPluginEnable(PluginEnableEvent event) {
        if (worldService.isPlazaAvailable()) {
            attemptAll();
        }
    }

    /** 実効有効時のみ4 SPI を呼ぶ（冪等シード。各 SPI の失敗は他へ波及させない）。 */
    public void attemptAll() {
        if (!worldService.isPlazaAvailable()) {
            return;
        }
        UUID uid = worldService.activeWorldUid().orElse(null);
        String worldName = worldService.worldName();
        if (uid == null) {
            return;
        }
        List<String> parts = new ArrayList<>(4);
        parts.add("traders=" + seedTraders(worldName, uid));
        parts.add("cooking=" + seedCooking(worldName, uid));
        parts.add("lounge=" + seedLounge(worldName, uid));
        parts.add("potion=" + seedPotion(worldName, uid));
        lastSummary = String.join(", ", parts);
    }

    private String seedTraders(String worldName, UUID uid) {
        PlazaTraderSeeder seeder = load(PlazaTraderSeeder.class);
        if (seeder == null) {
            return "unavailable";
        }
        try {
            return String.valueOf(seeder.ensureTraders(traderSpecs(worldName, uid)));
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 plaza trader seeding failed", ex);
            return "failed";
        }
    }

    private String seedCooking(String worldName, UUID uid) {
        PlazaCookingSeeder seeder = load(PlazaCookingSeeder.class);
        if (seeder == null) {
            return "unavailable";
        }
        try {
            return String.valueOf(seeder.ensurePublicStations(cookingSpecs(worldName, uid)));
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 plaza cooking seeding failed", ex);
            return "failed";
        }
    }

    private String seedLounge(String worldName, UUID uid) {
        PlazaLoungeSeeder seeder = load(PlazaLoungeSeeder.class);
        if (seeder == null) {
            return "unavailable";
        }
        try {
            return String.valueOf(seeder.ensurePublicTables(loungeSpecs(worldName, uid)));
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 plaza lounge seeding failed", ex);
            return "failed";
        }
    }

    private String seedPotion(String worldName, UUID uid) {
        PlazaPotionSeeder seeder = load(PlazaPotionSeeder.class);
        if (seeder == null) {
            return "unavailable";
        }
        try {
            return String.valueOf(
                    seeder.ensurePublicAlchemyFurnace(potionSpec(worldName, uid)));
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "B-304 plaza potion seeding failed", ex);
            return "failed";
        }
    }

    private <T> T load(Class<T> type) {
        try {
            return Bukkit.getServicesManager().load(type);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    public String statusSummary() {
        return lastSummary + " （試行回数: " + attempts + "/" + MAX_RETRY_ATTEMPTS + "）";
    }

    // ------------------------------------------------------------------ spec builders

    static List<PlazaTraderSeeder.StallSpec> traderSpecs(String worldName, UUID uid) {
        List<PlazaTraderSeeder.StallSpec> specs = new ArrayList<>();
        for (PlazaBlueprint.TraderStallSpec stall : PlazaBlueprint.traderStalls()) {
            specs.add(new PlazaTraderSeeder.StallSpec(stall.traderId(), worldName, uid,
                    AdventurePlazaConstants.BLUEPRINT_GENERATION,
                    stall.x(), stall.y(), stall.z(), stall.yaw()));
        }
        return List.copyOf(specs);
    }

    static List<PlazaCookingSeeder.StationSpec> cookingSpecs(String worldName, UUID uid) {
        List<PlazaCookingSeeder.StationSpec> specs = new ArrayList<>();
        for (PlazaBlueprint.CookingStationPlacement station : PlazaBlueprint.cookingStations()) {
            specs.add(new PlazaCookingSeeder.StationSpec(
                    PlazaCookingSeeder.StationKind.valueOf(station.kind()),
                    worldName, uid, AdventurePlazaConstants.BLUEPRINT_GENERATION,
                    station.supportX(), station.supportY(), station.supportZ(), station.yaw()));
        }
        return List.copyOf(specs);
    }

    static List<PlazaLoungeSeeder.TableSpec> loungeSpecs(String worldName, UUID uid) {
        List<PlazaLoungeSeeder.TableSpec> specs = new ArrayList<>();
        for (PlazaBlueprint.LoungeTablePlacement table : PlazaBlueprint.loungeTables()) {
            specs.add(new PlazaLoungeSeeder.TableSpec(
                    PlazaLoungeSeeder.TableKind.valueOf(table.kind()),
                    worldName, uid, AdventurePlazaConstants.BLUEPRINT_GENERATION,
                    table.originX(), table.originY(), table.originZ(), table.facing()));
        }
        return List.copyOf(specs);
    }

    static PlazaPotionSeeder.FurnaceSpec potionSpec(String worldName, UUID uid) {
        PlazaBlueprint.AlchemyFurnacePlacement furnace = PlazaBlueprint.alchemyFurnace();
        return new PlazaPotionSeeder.FurnaceSpec(worldName, uid,
                AdventurePlazaConstants.BLUEPRINT_GENERATION,
                furnace.originX(), furnace.originY(), furnace.originZ(), furnace.facing());
    }
}
