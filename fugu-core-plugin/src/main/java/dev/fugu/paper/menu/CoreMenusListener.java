package dev.fugu.paper.menu;

import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.paper.companion.CompanionHudPublisher;
import dev.fugu.paper.companion.CoordinateShareBridge;
import dev.fugu.paper.reward.DailyChallengeCommand;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.InventoryHolder;

public final class CoreMenusListener implements Listener {
    private final EconomyMenuGui economy;
    private final DailyChallengeGui daily;
    private final DailyChallengeCommand dailyCommands;
    private final HudGui hud;
    private final CompanionHudPublisher hudPublisher;
    private final DifficultyGui difficulty;
    private final AchievementGui achievements;
    private final CoordsGui coords;
    private final CoordinateShareBridge coordsBridge;

    public CoreMenusListener(
            EconomyMenuGui economy,
            DailyChallengeGui daily,
            DailyChallengeCommand dailyCommands,
            HudGui hud,
            DifficultyGui difficulty,
            AchievementGui achievements,
            CoordsGui coords) {
        this(economy, daily, dailyCommands, hud, null, difficulty, achievements, coords, null);
    }

    public CoreMenusListener(
            EconomyMenuGui economy,
            DailyChallengeGui daily,
            DailyChallengeCommand dailyCommands,
            HudGui hud,
            CompanionHudPublisher hudPublisher,
            DifficultyGui difficulty,
            AchievementGui achievements,
            CoordsGui coords,
            CoordinateShareBridge coordsBridge) {
        this.economy = economy;
        this.daily = daily;
        this.dailyCommands = dailyCommands;
        this.hud = hud;
        this.hudPublisher = hudPublisher;
        this.difficulty = difficulty;
        this.achievements = achievements;
        this.coords = coords;
        this.coordsBridge = coordsBridge;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (!isOurs(holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        if (holder instanceof EconomyMenuGui.Holder && economy != null) {
            dispatch(player, economy.plugin(), economy.readAction(event.getCurrentItem()));
        } else if (holder instanceof DailyChallengeGui.Holder && daily != null) {
            handleDaily(player, daily.readAction(event.getCurrentItem()));
        } else if (holder instanceof HudGui.Holder && hud != null) {
            handleHud(player, hud.readAction(event.getCurrentItem()));
        } else if (holder instanceof DifficultyGui.Holder && difficulty != null) {
            dispatch(player, difficulty.plugin(), difficulty.readAction(event.getCurrentItem()));
        } else if (holder instanceof AchievementGui.Holder achHolder && achievements != null) {
            handleAchievements(player, achHolder, achievements.readAction(event.getCurrentItem()));
        } else if (holder instanceof CoordsGui.Holder && coords != null) {
            handleCoords(player, coords.readAction(event.getCurrentItem()));
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (isOurs(event.getView().getTopInventory().getHolder())) {
            event.setCancelled(true);
        }
    }

    private static boolean isOurs(InventoryHolder holder) {
        return holder instanceof EconomyMenuGui.Holder
                || holder instanceof DailyChallengeGui.Holder
                || holder instanceof HudGui.Holder
                || holder instanceof DifficultyGui.Holder
                || holder instanceof AchievementGui.Holder
                || holder instanceof CoordsGui.Holder;
    }

    private void dispatch(Player player, org.bukkit.plugin.java.JavaPlugin plugin, String action) {
        if (action == null || action.isBlank() || "noop".equals(action)) {
            return;
        }
        MenuItems.click(player);
        if ("close".equals(action)) {
            MenuItems.closeToHub(plugin, player);
            return;
        }
        if ("fugu claim".equals(action)
                || "fugu mailbox".equals(action)
                || "fugu balance".equals(action)
                || "fugu status".equals(action)) {
            player.performCommand(action);
            if (economy != null
                    && plugin == economy.plugin()
                    && player.getOpenInventory().getTopInventory().getHolder()
                            instanceof EconomyMenuGui.Holder) {
                economy.open(player);
            }
            return;
        }
        MenuItems.run(plugin, player, action);
    }

    private void handleHud(Player player, String action) {
        if (action == null || action.isBlank() || "noop".equals(action)) {
            return;
        }
        MenuItems.click(player);
        if (HudGui.CLOSE.equals(action)) {
            MenuItems.closeToHub(hud.plugin(), player);
            return;
        }
        if (hudPublisher == null) {
            MenuItems.run(hud.plugin(), player, action);
            return;
        }
        if (!player.hasPermission("fugu.hud.use")) {
            player.sendMessage(Component.text("権限がありません (fugu.hud.use)", NamedTextColor.RED));
            return;
        }
        switch (action) {
            case HudGui.MONEY -> {
                hudPublisher.sendHudToggle(player, "hud_money_toggle");
                hud.refresh(player);
            }
            case HudGui.STATS -> {
                hudPublisher.sendHudToggle(player, "hud_stats_toggle");
                hud.refresh(player);
            }
            case HudGui.PERF -> {
                if (!player.isOp()) {
                    player.sendMessage(Component.text("TPS/MSPT表示はOPのみ", NamedTextColor.RED));
                    return;
                }
                hudPublisher.sendHudToggle(player, "hud_perf_toggle");
                hud.refresh(player);
            }
            default -> {}
        }
    }

    private void handleCoords(Player player, String action) {
        if (action == null || action.isBlank() || "noop".equals(action)) {
            return;
        }
        MenuItems.click(player);
        if (CoordsGui.CLOSE.equals(action)) {
            MenuItems.closeToHub(coords.plugin(), player);
            return;
        }
        if (coordsBridge == null) {
            MenuItems.run(coords.plugin(), player, action);
            return;
        }
        switch (action) {
            case CoordsGui.SHARE -> {
                coordsBridge.shareFromCommand(player);
                coords.refresh(player);
            }
            case CoordsGui.PUBLIC -> {
                coordsBridge.setVisibility(player, CoordinateShareService.Visibility.PUBLIC);
                coords.refresh(player);
            }
            case CoordsGui.APPROX -> {
                coordsBridge.setVisibility(player, CoordinateShareService.Visibility.APPROXIMATE);
                coords.refresh(player);
            }
            case CoordsGui.HIDDEN -> {
                coordsBridge.setVisibility(player, CoordinateShareService.Visibility.HIDDEN);
                coords.refresh(player);
            }
            default -> {}
        }
    }

    private void handleDaily(Player player, String action) {
        if (action == null || "noop".equals(action) || dailyCommands == null) {
            return;
        }
        MenuItems.click(player);
        if (DailyChallengeGui.CLOSE.equals(action)) {
            MenuItems.closeToHub(daily.plugin(), player);
            return;
        }
        if (DailyChallengeGui.MAILBOX.equals(action)) {
            if (economy != null) {
                economy.open(player);
            } else {
                MenuItems.run(daily.plugin(), player, "fugu mailbox");
            }
            return;
        }
        if (action.startsWith("claim:")) {
            dailyCommands.claimFromGui(player, action.substring("claim:".length()));
            daily.refresh(player);
        }
    }

    private void handleAchievements(
            Player player, AchievementGui.Holder holder, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        MenuItems.click(player);
        if (AchievementGui.CLOSE.equals(action)) {
            MenuItems.closeToHub(achievements.plugin(), player);
            return;
        }
        if (AchievementGui.ACTION_CATEGORIES.equals(action)) {
            achievements.open(player);
            return;
        }
        if (action.startsWith(AchievementGui.LIST_PREFIX)) {
            String category = action.substring(AchievementGui.LIST_PREFIX.length());
            achievements.openCategory(player, category, 0);
            return;
        }
        if (action.startsWith(AchievementGui.PAGE_PREFIX)) {
            int page;
            try {
                page = Integer.parseInt(action.substring(AchievementGui.PAGE_PREFIX.length()));
            } catch (NumberFormatException ex) {
                return;
            }
            achievements.openCategory(player, holder.category(), page);
        }
    }
}
