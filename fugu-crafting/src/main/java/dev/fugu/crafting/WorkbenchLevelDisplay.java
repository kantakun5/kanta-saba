package dev.fugu.crafting;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Shows the player's craft bench level and next-level progress right inside the vanilla Crafting
 * Table ({@code WORKBENCH}) window title:
 *
 * <ul>
 *   <li>Overrides the Crafting Table window title via {@link InventoryOpenEvent#titleOverride}
 *       using dark high-contrast colors (&gt;= 5.0:1 WCAG AA on the vanilla {@code #C6C6C6} frame).
 *   <li>Live-updates the Crafting Table title on the next tick after each eligible craft via
 *       {@link InventoryView#setTitle(String)} (preserving exact hex colors via Bukkit {@code §x}
 *       format), ONLY for workbenches whose title this listener owns (never clobbering custom
 *       plugin titles).
 * </ul>
 */
final class WorkbenchLevelDisplay implements Listener {
    static final String WORKBENCH_TYPE = "WORKBENCH";
    static final TextColor TITLE_BASE_COLOR = TextColor.color(0x3F3F3F);
    static final TextColor TITLE_SUB_COLOR = TextColor.color(0x484848);

    private static final LegacyComponentSerializer BUKKIT_HEX_LEGACY =
            LegacyComponentSerializer.builder()
                    .character('§')
                    .hexColors()
                    .useUnusualXRepeatedCharacterHexFormat()
                    .build();

    private final JavaPlugin plugin;
    private final CraftTables tables;
    private final PlayerCraftProgress progress;
    private final Set<UUID> managedWorkbenches = new HashSet<>();
    private final Set<UUID> pendingTitleRefreshes = new HashSet<>();

    WorkbenchLevelDisplay(JavaPlugin plugin, CraftTables tables, PlayerCraftProgress progress) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.tables = Objects.requireNonNull(tables, "tables");
        this.progress = Objects.requireNonNull(progress, "progress");
    }

    /** Package-private constructor for pure-JVM lifecycle tests. */
    WorkbenchLevelDisplay(CraftTables tables) {
        this.plugin = null;
        this.tables = Objects.requireNonNull(tables, "tables");
        this.progress = null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWorkbenchTitle(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        Component override =
                decideTitleOverride(
                        player.getUniqueId(),
                        event.getInventory().getType().name(),
                        event.titleOverride(),
                        progress.count(player));
        if (override != null) {
            event.titleOverride(override);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorkbenchOpenResult(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (event.isCancelled() && isWorkbenchType(event.getInventory().getType().name())) {
            handleClose(player.getUniqueId(), WORKBENCH_TYPE);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorkbenchClosed(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        handleClose(player.getUniqueId(), event.getInventory().getType().name());
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (player == null) {
            return;
        }
        handleQuit(player.getUniqueId());
    }

    /** Schedules a coalesced next-tick Crafting Table title refresh if the player has one open. */
    void refreshIfOpen(Player player, int newCount) {
        if (player == null || plugin == null || progress == null) {
            return;
        }
        UUID id = player.getUniqueId();
        if (!managedWorkbenches.contains(id) || !pendingTitleRefreshes.add(id)) {
            return;
        }
        try {
            plugin.getServer()
                    .getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                pendingTitleRefreshes.remove(id);
                                if (!player.isOnline()) {
                                    handleQuit(id);
                                    return;
                                }
                                InventoryView view = player.getOpenInventory();
                                String topType =
                                        view != null && view.getTopInventory() != null
                                                ? view.getTopInventory().getType().name()
                                                : null;
                                applyRefresh(
                                        id,
                                        true,
                                        topType,
                                        progress.count(player),
                                        legacyTitle -> {
                                            try {
                                                view.setTitle(legacyTitle);
                                            } catch (IllegalArgumentException
                                                    | UnsupportedOperationException ignored) {
                                                // Non-creatable or closing view: ignore safely.
                                            }
                                        });
                            });
        } catch (RuntimeException ex) {
            pendingTitleRefreshes.remove(id);
        }
    }

    /** Clears tracked workbench sessions on plugin disable. */
    void shutdown() {
        managedWorkbenches.clear();
        pendingTitleRefreshes.clear();
    }

    Component decideTitleOverride(
            UUID playerId, String inventoryTypeName, Component existingOverride, int count) {
        if (playerId == null || !isWorkbenchType(inventoryTypeName)) {
            return null;
        }
        if (existingOverride != null) {
            managedWorkbenches.remove(playerId);
            pendingTitleRefreshes.remove(playerId);
            return null;
        }
        managedWorkbenches.add(playerId);
        return workbenchTitle(count, tables);
    }

    void applyRefresh(
            UUID playerId,
            boolean online,
            String openTopTypeName,
            int latestCount,
            Consumer<String> titleSetter) {
        if (playerId == null || !managedWorkbenches.contains(playerId)) {
            return;
        }
        if (!online || !isWorkbenchType(openTopTypeName)) {
            managedWorkbenches.remove(playerId);
            pendingTitleRefreshes.remove(playerId);
            return;
        }
        if (titleSetter != null) {
            titleSetter.accept(workbenchLegacyTitle(latestCount, tables));
        }
    }

    void handleClose(UUID playerId, String closingTypeName) {
        if (playerId == null || !isWorkbenchType(closingTypeName)) {
            return;
        }
        managedWorkbenches.remove(playerId);
        pendingTitleRefreshes.remove(playerId);
    }

    void handleQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        managedWorkbenches.remove(playerId);
        pendingTitleRefreshes.remove(playerId);
    }

    static boolean isWorkbenchType(String inventoryTypeName) {
        return WORKBENCH_TYPE.equals(inventoryTypeName);
    }

    static Component workbenchTitle(int count, CraftTables tables) {
        return workbenchTitleForThresholds(count, effectiveThresholds(tables));
    }

    static Component workbenchTitleForThresholds(int count, int[] rawThresholds) {
        int[] thresholds = normalizeThresholds(rawThresholds);
        int safe = Math.max(0, count);
        int maxLevel = Math.max(1, thresholds.length);
        int level = CraftLevel.level(safe, thresholds);
        Component lv =
                Component.text("Lv." + level, titleLevelColor(level), TextDecoration.BOLD);
        if (level >= maxLevel) {
            return Component.text("作業台 ", TITLE_BASE_COLOR)
                    .append(lv)
                    .append(Component.text(" (最大)", TITLE_SUB_COLOR));
        }
        int nextThreshold = thresholds[level];
        return Component.text("作業台 ", TITLE_BASE_COLOR)
                .append(lv)
                .append(Component.text(" (" + safe + "/" + nextThreshold + ")", TITLE_SUB_COLOR));
    }

    static String workbenchLegacyTitle(int count, CraftTables tables) {
        return BUKKIT_HEX_LEGACY.serialize(workbenchTitle(count, tables));
    }

    static String rerollPanelSubtitle(int count, CraftTables tables) {
        int[] thresholds = effectiveThresholds(tables);
        int safe = Math.max(0, count);
        int maxLevel = Math.max(1, thresholds.length);
        int level = CraftLevel.level(safe, thresholds);
        if (level >= maxLevel) {
            return "作業台 Lv." + level + " 最大（累計 " + safe + "個）";
        }
        int nextThreshold = thresholds[level];
        int toNext = CraftLevel.craftsToNext(safe, thresholds);
        return "作業台 Lv." + level + "（" + safe + "/" + nextThreshold + "・あと" + toNext + "個）";
    }

    /** High-contrast dark colors (&gt;= 5.0:1 WCAG AA on vanilla #C6C6C6 Crafting Table frame). */
    static TextColor titleLevelColor(int level) {
        if (level >= 5) {
            return TextColor.color(0x663E00);
        }
        return switch (level) {
            case 4 -> TextColor.color(0x5B1486);
            case 3 -> TextColor.color(0x0B3D91);
            case 2 -> TextColor.color(0x145214);
            default -> TITLE_BASE_COLOR;
        };
    }

    private static int[] effectiveThresholds(CraftTables tables) {
        CraftTables resolved = tables == null ? CraftTables.defaults() : tables;
        return normalizeThresholds(resolved.thresholds());
    }

    private static int[] normalizeThresholds(int[] thresholds) {
        return thresholds == null || thresholds.length == 0
                ? CraftTables.defaults().thresholds()
                : thresholds;
    }

    int managedCountForTest() {
        return managedWorkbenches.size();
    }
}
