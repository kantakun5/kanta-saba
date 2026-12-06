package dev.fugu.cooking;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.ai.CookingAiClient;
import dev.fugu.cooking.buff.CookingBuffManager;
import dev.fugu.cooking.buff.DishConsumeListener;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingRank;
import dev.fugu.cooking.core.DailySpecial;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.DexEntry;
import dev.fugu.cooking.db.CookingDatabase.ProfileRow;
import dev.fugu.cooking.economy.CookingEconomy;
import dev.fugu.cooking.economy.CookingEconomy.MilestoneTier;
import dev.fugu.cooking.farming.CropListener;
import dev.fugu.cooking.farming.CropManager;
import dev.fugu.cooking.farming.IngredientDropListener;
import dev.fugu.cooking.feast.FeastDisplayManager;
import dev.fugu.cooking.feast.FeastProtectionListener;
import dev.fugu.cooking.gui.CookingGui;
import dev.fugu.cooking.gui.CookingTexts;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.pack.CookingResourcePackService;
import dev.fugu.cooking.station.CauldronCookingManager;
import dev.fugu.cooking.station.CookCompletionCallback;
import dev.fugu.cooking.station.SkilletCookingManager;
import dev.fugu.cooking.station.StationListener;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Main entry point for FuguCooking: wires SQLite persistence, resource pack HTTP hosting,
 * core economy bridge, Sarashina AI creative recipes, 3D crops, cooking stations, shared feasts,
 * 1-slot buffs, Chest GUI, and {@code /cook} command.
 */
public final class FuguCookingPlugin extends JavaPlugin implements Listener {
    private CookingConfig config;
    private CookingDatabase database;
    private CookingResourcePackService resourcePackService;
    private CookingEconomy economy;
    private CookingAiClient aiClient;
    private AiRecipeService aiRecipeService;
    private CookingBuffManager buffManager;
    private CropManager cropManager;
    private FeastDisplayManager feastManager;
    private CookingGui cookingGui;
    private CauldronCookingManager cauldronManager;
    private SkilletCookingManager skilletManager;
    private NamespacedKey skilletRecipeKey;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        config = CookingConfig.fromConfig(getConfig());

        Path dbPath = getDataFolder().toPath().resolve("cooking.db");
        try {
            database = new CookingDatabase(dbPath);
        } catch (IOException ex) {
            getLogger().log(Level.SEVERE, "cooking.db unreadable; disabling FuguCooking", ex);
            closeDatabaseQuietly();
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        resourcePackService = new CookingResourcePackService(this, config);
        resourcePackService.start();

        economy = new CookingEconomy(config);
        aiClient = new CookingAiClient(config, getDataFolder().toPath(), getLogger());
        aiRecipeService = new AiRecipeService(config, database, aiClient);

        buffManager = new CookingBuffManager(this);
        buffManager.start();

        cropManager = new CropManager(this, config, database);
        cropManager.start();

        feastManager = new FeastDisplayManager(this, config, database, buffManager);
        feastManager.start();

        cookingGui = new CookingGui(this, config, database, economy, aiRecipeService);
        CookCompletionCallback callback = new PluginCookCallback();

        cauldronManager = new CauldronCookingManager(this, config, database, aiRecipeService, callback);
        cauldronManager.start();

        skilletManager = new SkilletCookingManager(this, config, database, aiRecipeService, callback);
        skilletManager.start();

        registerSkilletRecipe();

        PluginManager pm = getServer().getPluginManager();
        pm.registerEvents(new CropListener(cropManager), this);
        pm.registerEvents(new IngredientDropListener(), this);
        pm.registerEvents(new DishConsumeListener(this, buffManager), this);
        pm.registerEvents(new StationListener(cauldronManager, skilletManager), this);
        pm.registerEvents(new FeastProtectionListener(feastManager), this);
        pm.registerEvents(cookingGui, this);
        pm.registerEvents(this, this);

        CookingCommand command = new CookingCommand(
                this,
                config,
                database,
                resourcePackService,
                aiRecipeService,
                cropManager,
                feastManager,
                cauldronManager,
                skilletManager,
                cookingGui);
        PluginCommand cookCommand = getCommand("cook");
        if (cookCommand != null) {
            cookCommand.setExecutor(command);
            cookCommand.setTabCompleter(command);
        }

        getLogger().info("FuguCooking enabled: dishes=" + DishCatalog.allDishes().size()
                + " pack=" + resourcePackService.enabled() + ":" + resourcePackService.boundPort()
                + " ai=" + config.aiEnabled() + ":" + config.aiModel());
    }

    @Override
    public void onDisable() {
        if (skilletRecipeKey != null) {
            try {
                getServer().removeRecipe(skilletRecipeKey);
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "failed to remove iron_skillet recipe", ex);
            }
            skilletRecipeKey = null;
        }
        if (cauldronManager != null) {
            try {
                cauldronManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "cauldronManager stop failed", ex);
            }
            cauldronManager = null;
        }
        if (skilletManager != null) {
            try {
                skilletManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "skilletManager stop failed", ex);
            }
            skilletManager = null;
        }
        if (feastManager != null) {
            try {
                feastManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "feastManager stop failed", ex);
            }
            feastManager = null;
        }
        if (cropManager != null) {
            try {
                cropManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "cropManager stop failed", ex);
            }
            cropManager = null;
        }
        if (buffManager != null) {
            try {
                buffManager.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "buffManager stop failed", ex);
            }
            buffManager = null;
        }
        if (resourcePackService != null) {
            try {
                resourcePackService.stop();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "resourcePackService stop failed", ex);
            }
            resourcePackService = null;
        }
        if (aiClient != null) {
            try {
                aiClient.close();
            } catch (RuntimeException ex) {
                getLogger().log(Level.WARNING, "aiClient close failed", ex);
            }
            aiClient = null;
        }
        if (cookingGui != null) {
            cookingGui.awaitPendingPurchases(1_000L);
        }
        closeDatabaseQuietly();
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        deliverPendingShopPurchases(player);
        if (!isEnabled() || resourcePackService == null || !resourcePackService.enabled()) {
            return;
        }
        getServer().getScheduler().runTaskLater(this, () -> {
            if (isEnabled() && resourcePackService != null && player.isOnline()) {
                resourcePackService.sendTo(player);
            }
        }, 20L);
    }

    @EventHandler
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        if (!isEnabled()) {
            return;
        }
        Player player = event.getPlayer();
        getServer().getScheduler().runTask(this, () -> {
            if (isEnabled() && player.isOnline() && !player.isDead()) {
                deliverPendingShopPurchases(player);
            }
        });
    }

    private void deliverPendingShopPurchases(Player player) {
        if (database == null || database.isClosed() || player == null || !player.isOnline()) {
            return;
        }
        try {
            var pending = database.listPendingDeliveries(player.getUniqueId());
            for (CookingDatabase.PendingDeliveryRow row : pending) {
                if (!database.deletePendingDelivery(row.id())) {
                    continue;
                }
                String label;
                if ("seasoning".equals(row.itemKind())) {
                    Optional<SeasoningType> typeOpt = SeasoningType.byId(row.itemId());
                    if (typeOpt.isEmpty()) {
                        continue;
                    }
                    SeasoningType type = typeOpt.get();
                    label = type.displayName();
                    givePendingStack(player, CookingItems.createSeasoning(type, Math.max(1, row.amount())));
                } else if ("skillet".equals(row.itemKind())) {
                    label = "鉄フライパン";
                    int count = Math.max(1, row.amount());
                    for (int i = 0; i < count; i++) {
                        givePendingStack(player, CookingItems.createIronSkillet(1));
                    }
                } else {
                    continue;
                }
                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.25f);
                CookingTexts.sendSuccess(player, "オフライン中のショップ購入品「" + label + "」を受け取りました！");
            }
        } catch (SQLException ex) {
            getLogger().log(Level.WARNING, "Failed to deliver pending shop purchases for " + player.getName(), ex);
        }
    }

    private static void givePendingStack(Player player, ItemStack stack) {
        var overflow = player.getInventory().addItem(stack);
        for (ItemStack extra : overflow.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), extra);
        }
    }

    private void registerSkilletRecipe() {
        skilletRecipeKey = new NamespacedKey(this, "iron_skillet_craft");
        getServer().removeRecipe(skilletRecipeKey);
        ShapedRecipe recipe = new ShapedRecipe(skilletRecipeKey, CookingItems.createIronSkillet(1));
        recipe.shape("III", " S ");
        recipe.setIngredient('I', Material.IRON_INGOT);
        recipe.setIngredient('S', Material.STICK);
        getServer().addRecipe(recipe);
    }

    private void closeDatabaseQuietly() {
        if (database != null) {
            try {
                database.close();
            } catch (IOException ex) {
                getLogger().log(Level.WARNING, "cooking db close failed", ex);
            }
            database = null;
        }
    }

    private final class PluginCookCallback implements CookCompletionCallback {
        @Override
        public void onCookComplete(CookOutcome outcome) {
            if (outcome == null || database == null) {
                return;
            }
            Player player = outcome.player();
            UUID playerUuid = player.getUniqueId();
            long nowMs = System.currentTimeMillis();

            ProfileRow beforeProfile;
            try {
                beforeProfile = database.getOrCreateProfile(playerUuid, nowMs);
            } catch (SQLException ex) {
                getLogger().log(Level.WARNING, "Failed to load profile before cook complete", ex);
                beforeProfile = null;
            }

            switch (outcome.kind()) {
                case STANDARD_DISH -> handleStandardComplete(player, playerUuid, outcome, beforeProfile, nowMs);
                case AI_CUSTOM -> handleAiComplete(player, playerUuid, outcome, beforeProfile, nowMs);
                case AGED_CHEESE -> handleAgedCheeseComplete(player, playerUuid, beforeProfile, nowMs);
            }
        }

        @Override
        public boolean onOpenRecipeBook(Player player, DishStation station) {
            if (player == null || cookingGui == null) {
                return false;
            }
            cookingGui.openDex(player);
            return true;
        }
    }

    private void handleStandardComplete(
            Player player,
            UUID playerUuid,
            CookCompletionCallback.CookOutcome outcome,
            ProfileRow beforeProfile,
            long nowMs) {
        DishDefinition dish = outcome.standardDish();
        if (dish == null) {
            return;
        }
        try {
            Optional<DexEntry> prevDex = database.getDexEntry(playerUuid, dish.id());
            int prevBestStars = prevDex.map(DexEntry::bestStars).orElse(0);
            DexEntry entry = database.recordCook(playerUuid, dish.id(), outcome.stars(), nowMs);

            long xp = 15L
                    + (outcome.stars() * 5L)
                    + (outcome.preferredStationMatched() ? 10L : 0L)
                    + (dish.isFeastPlatter() ? 15L : 0L);
            boolean dailyDouble = DailySpecial.forToday().id().equals(dish.id())
                    && database.tryClaimDailyBonusDay(playerUuid, DailySpecial.currentDayKey(), nowMs);
            if (dailyDouble) {
                xp *= 2L;
            }

            ProfileRow afterProfile = database.addXpAndUpdateRank(playerUuid, xp, nowMs);
            if (entry.cookCount() == 1) {
                CookingTexts.sendHighlight(player, "新レシピ発見！図鑑に「" + dish.displayName() + "」を登録しました！");
            }
            if (dailyDouble) {
                CookingTexts.sendHighlight(player, "本日のまかないボーナス！獲得XP 2倍（+" + xp + " XP）");
            } else {
                CookingTexts.sendInfo(
                        player,
                        "「" + dish.displayName() + " " + CookingTexts.starsSolid(outcome.stars())
                                + "」が完成！（+" + xp + " XP）");
            }

            notifyRankUpIfNeeded(player, beforeProfile, afterProfile);

            boolean newlyCooked = entry.cookCount() == 1;
            boolean newlyThreeStar = outcome.stars() >= 3 && prevBestStars < 3;
            if (newlyCooked || newlyThreeStar) {
                notifyClaimableMilestones(player, playerUuid, afterProfile, newlyCooked, newlyThreeStar);
            }
            handleLegendaryFishOutcome(player, playerUuid, outcome, afterProfile, nowMs);
        } catch (SQLException ex) {
            getLogger().log(Level.WARNING, "Failed to record standard cook completion", ex);
        }
    }

    private void handleAiComplete(
            Player player,
            UUID playerUuid,
            CookCompletionCallback.CookOutcome outcome,
            ProfileRow beforeProfile,
            long nowMs) {
        long xp = outcome.bizarre() ? 5L : (15L + outcome.stars() * 5L);
        try {
            ProfileRow afterProfile = database.addXpAndUpdateRank(playerUuid, xp, nowMs);
            AiRecipeRecord ai = outcome.aiRecipe();
            if (ai != null) {
                if (outcome.bizarre()) {
                    CookingTexts.sendWarn(player, "AI珍味「" + ai.displayName() + "」が誕生…（+" + xp + " XP）");
                } else {
                    CookingTexts.sendInfo(
                            player,
                            "AI創作「" + ai.displayName() + " " + CookingTexts.starsSolid(outcome.stars())
                                    + "」が完成！（+" + xp + " XP）");
                }
                if (!ai.comment().isBlank()) {
                    CookingTexts.sendInfo(player, "[AI食レポ] 「" + ai.comment() + "」");
                }
                if (!ai.fromCache()) {
                    CookingTexts.sendHighlight(
                            player,
                            "初考案レシピ登録！考案者クレジット: " + player.getName() + "（共有図鑑へ保存）");
                } else if (!ai.discovererName().isBlank()) {
                    CookingTexts.sendInfo(
                            player,
                            "考案者: " + ai.discovererName() + "（累計調理 " + ai.timesCooked() + " 回）");
                }
            }
            notifyRankUpIfNeeded(player, beforeProfile, afterProfile);
            handleLegendaryFishOutcome(player, playerUuid, outcome, afterProfile, nowMs);
        } catch (SQLException ex) {
            getLogger().log(Level.WARNING, "Failed to record AI cook completion", ex);
        }
    }

    private void handleAgedCheeseComplete(
            Player player, UUID playerUuid, ProfileRow beforeProfile, long nowMs) {
        long xp = 10L;
        try {
            ProfileRow afterProfile = database.addXpAndUpdateRank(playerUuid, xp, nowMs);
            CookingTexts.sendSuccess(player, "熟成チーズ ×2 が完成しました！（+" + xp + " XP）");
            notifyRankUpIfNeeded(player, beforeProfile, afterProfile);
        } catch (SQLException ex) {
            getLogger().log(Level.WARNING, "Failed to record aged cheese cook completion", ex);
        }
    }

    private void notifyRankUpIfNeeded(Player player, ProfileRow beforeProfile, ProfileRow afterProfile) {
        if (beforeProfile == null || afterProfile == null) {
            return;
        }
        if (afterProfile.rankLevel() <= beforeProfile.rankLevel()) {
            return;
        }
        CookingRank rank = CookingRank.forLevel(afterProfile.rankLevel());
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.25f);
        String extra = rank.extraFeastServings() > 0
                ? " / 特典: 大皿 +" + rank.extraFeastServings() + "人前"
                : (rank.qualityBonusPercent() > 0 ? " / 品質補正 +" + rank.qualityBonusPercent() + "%" : "");
        CookingTexts.sendHighlight(
                player,
                "料理人ランクアップ！ Lv." + rank.level() + "「" + rank.title() + "」" + extra);
    }

    private void notifyClaimableMilestones(
            Player player,
            UUID playerUuid,
            ProfileRow profile,
            boolean newlyCooked,
            boolean newlyThreeStar) throws SQLException {
        int cookedCount = database.countStandardDishesCooked(playerUuid, DishCatalog.allIds());
        int threeStarCount = database.countStandardDishesThreeStar(playerUuid, DishCatalog.allIds());
        for (MilestoneTier tier : MilestoneTier.values()) {
            if (profile.hasClaimedMilestone(tier.id())) {
                continue;
            }
            if (tier.requiresAllThreeStar()) {
                if (newlyThreeStar && threeStarCount >= tier.requiredDishes()) {
                    CookingTexts.sendHighlight(
                            player,
                            "全30種 ★★★ マスター達成！「/cook rank」から報酬（"
                                    + CookingTexts.formatCoins(tier.rewardCoins(config))
                                    + "）を受け取れます！");
                }
            } else if (newlyCooked && cookedCount >= tier.requiredDishes()) {
                CookingTexts.sendHighlight(
                        player,
                        "図鑑 " + tier.requiredDishes() + "種達成！「/cook rank」から報酬（"
                                + CookingTexts.formatCoins(tier.rewardCoins(config))
                                + "）を受け取れます！");
            }
        }
    }

    private void handleLegendaryFishOutcome(
            Player player,
            UUID playerUuid,
            CookCompletionCallback.CookOutcome outcome,
            ProfileRow profile,
            long nowMs) throws SQLException {
        if (!outcome.fishEvaluation().hasLegendary()) {
            return;
        }
        String hiddenTitle = outcome.fishEvaluation().hiddenTitleUnlock();
        if (!hiddenTitle.isBlank()
                && profile != null
                && profile.title().isBlank()
                && !config.all3StarTitle().equals(profile.title())) {
            database.setTitle(playerUuid, hiddenTitle, nowMs);
            CookingTexts.sendHighlight(player, "特別称号「" + hiddenTitle + "」を獲得しました！");
        }
        String fishCredit = outcome.fishEvaluation().fishCredit().isBlank()
                ? "伝説の魚"
                : outcome.fishEvaluation().fishCredit();
        Bukkit.broadcast(CookingTexts.highlight(
                player.getName()
                        + " が伝説の魚「"
                        + fishCredit
                        + "」を捌き、「"
                        + outcome.displayName()
                        + " "
                        + CookingTexts.starsSolid(outcome.stars())
                        + "」を完成させました！"));
    }
}
