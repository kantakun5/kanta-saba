package dev.fugu.paper.menu;

import dev.fugu.paper.reward.DailyChallengeCommand;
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
    private final DifficultyGui difficulty;
    private final AchievementGui achievements;
    private final CoordsGui coords;

    public CoreMenusListener(
            EconomyMenuGui economy,
            DailyChallengeGui daily,
            DailyChallengeCommand dailyCommands,
            HudGui hud,
            DifficultyGui difficulty,
            AchievementGui achievements,
            CoordsGui coords) {
        this.economy = economy;
        this.daily = daily;
        this.dailyCommands = dailyCommands;
        this.hud = hud;
        this.difficulty = difficulty;
        this.achievements = achievements;
        this.coords = coords;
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
            dispatch(player, hud.plugin(), hud.readAction(event.getCurrentItem()));
        } else if (holder instanceof DifficultyGui.Holder && difficulty != null) {
            dispatch(player, difficulty.plugin(), difficulty.readAction(event.getCurrentItem()));
        } else if (holder instanceof AchievementGui.Holder && achievements != null) {
            handleAchievements(player, achievements.readAction(event.getCurrentItem()));
        } else if (holder instanceof CoordsGui.Holder && coords != null) {
            dispatch(player, coords.plugin(), coords.readAction(event.getCurrentItem()));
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

    private void handleDaily(Player player, String action) {
        if (action == null || "noop".equals(action) || dailyCommands == null) {
            return;
        }
        MenuItems.click(player);
        if (DailyChallengeGui.CLOSE.equals(action)) {
            MenuItems.closeToHub(daily.plugin(), player);
            return;
        }
        if (action.startsWith("claim:")) {
            dailyCommands.claimFromGui(player, action.substring("claim:".length()));
            daily.refresh(player);
        }
    }

    private void handleAchievements(Player player, String action) {
        if (action == null || "noop".equals(action)) {
            return;
        }
        MenuItems.click(player);
        if (AchievementGui.CLOSE.equals(action)) {
            MenuItems.closeToHub(achievements.plugin(), player);
            return;
        }
        if (action.startsWith(AchievementGui.LIST_PREFIX)) {
            String category = action.substring(AchievementGui.LIST_PREFIX.length());
            MenuItems.run(achievements.plugin(), player, "achievements list " + category);
        }
    }
}
