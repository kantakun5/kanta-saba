package dev.fugu.cooking;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiRecipeRequest;
import dev.fugu.cooking.ai.AiRecipeService;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientGuideCatalog;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.QualityLogic;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingRank;
import dev.fugu.cooking.core.DailyCookingRequest;
import dev.fugu.cooking.daily.DailyCookingRequestService;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.PlacedFeastRow;
import dev.fugu.cooking.db.CookingDatabase.ProfileRow;
import dev.fugu.cooking.farming.CropManager;
import dev.fugu.cooking.feast.FeastDisplayManager;
import dev.fugu.cooking.feast.FeastLogic;
import dev.fugu.cooking.gui.CookingGui;
import dev.fugu.cooking.gui.CookingTexts;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.FishingPdcReader;
import dev.fugu.cooking.pack.CookingResourcePackService;
import dev.fugu.cooking.companion.CookingCompanionBridge;
import dev.fugu.cooking.visual.CookingVisualService;
import dev.fugu.cooking.station.CauldronCookingManager;
import dev.fugu.cooking.station.KitchenStationManager;
import dev.fugu.cooking.station.SkilletCookingManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

/**
 * Command handler and tab completer for {@code /cook} (player GUI/helpers and RCON-capable admin tools).
 */
public final class CookingCommand implements CommandExecutor, TabCompleter {
    private static final List<String> USER_SUBS =
            List.of("classic", "studio", "art", "dex", "ai", "recipes", "shop", "guide", "daily", "rank", "chef", "feast", "toggle", "help");
    private static final List<String> ADMIN_SUBS = List.of(
            "give",
            "giveing",
            "giveseed",
            "giveseasoning",
            "giveskillet",
            "givefish",
            "setrank",
            "clearfeasts",
            "clearcrops",
            "clearskillets",
            "giveutensil",
            "clearstations",
            "fastforward-smokers",
            "status",
            "ai-test",
            "visual-status",
            "visual-test",
            "visual-seed-png");

    private final Plugin plugin;
    private final CookingConfig config;
    private final CookingDatabase database;
    private final CookingResourcePackService resourcePackService;
    private final AiRecipeService aiRecipeService;
    private final CropManager cropManager;
    private final FeastDisplayManager feastManager;
    private final CauldronCookingManager cauldronManager;
    private final SkilletCookingManager skilletManager;
    private final KitchenStationManager kitchenStationManager;
    private final CookingGui cookingGui;
    private final CookingCompanionBridge companionBridge;
    private final CookingVisualService visualService;

    public CookingCommand(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            CookingResourcePackService resourcePackService,
            AiRecipeService aiRecipeService,
            CropManager cropManager,
            FeastDisplayManager feastManager,
            CauldronCookingManager cauldronManager,
            SkilletCookingManager skilletManager,
            KitchenStationManager kitchenStationManager,
            CookingGui cookingGui,
            CookingCompanionBridge companionBridge,
            CookingVisualService visualService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.resourcePackService = Objects.requireNonNull(resourcePackService, "resourcePackService");
        this.aiRecipeService = Objects.requireNonNull(aiRecipeService, "aiRecipeService");
        this.cropManager = Objects.requireNonNull(cropManager, "cropManager");
        this.feastManager = Objects.requireNonNull(feastManager, "feastManager");
        this.cauldronManager = Objects.requireNonNull(cauldronManager, "cauldronManager");
        this.skilletManager = Objects.requireNonNull(skilletManager, "skilletManager");
        this.kitchenStationManager = kitchenStationManager;
        this.cookingGui = Objects.requireNonNull(cookingGui, "cookingGui");
        this.companionBridge = companionBridge;
        this.visualService = visualService;
    }

    /** Backwards-compatible constructor without the B-240 companion/visual services. */
    public CookingCommand(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            CookingResourcePackService resourcePackService,
            AiRecipeService aiRecipeService,
            CropManager cropManager,
            FeastDisplayManager feastManager,
            CauldronCookingManager cauldronManager,
            SkilletCookingManager skilletManager,
            KitchenStationManager kitchenStationManager,
            CookingGui cookingGui) {
        this(plugin, config, database, resourcePackService, aiRecipeService, cropManager,
                feastManager, cauldronManager, skilletManager, kitchenStationManager, cookingGui, null, null);
    }

    /** Backwards-compatible constructor without kitchen stations (admin station commands unavailable). */
    public CookingCommand(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            CookingResourcePackService resourcePackService,
            AiRecipeService aiRecipeService,
            CropManager cropManager,
            FeastDisplayManager feastManager,
            CauldronCookingManager cauldronManager,
            SkilletCookingManager skilletManager,
            CookingGui cookingGui) {
        this(plugin, config, database, resourcePackService, aiRecipeService, cropManager,
                feastManager, cauldronManager, skilletManager, null, cookingGui);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("fugu.cooking.use") && !hasAdminPermission(sender)) {
            CookingTexts.sendError(sender, "権限がありません。");
            return true;
        }
        if (args.length == 0) {
            if (sender instanceof Player player) {
                if (companionBridge != null && companionBridge.hasHello(player)
                        && (player.hasPermission("fugu.cooking.use") || hasAdminPermission(player))) {
                    companionBridge.openUi(player, "classic");
                } else {
                    cookingGui.openDex(player);
                }
            } else {
                sendHelp(sender);
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "classic" -> requirePlayer(sender, cookingGui::openDex);
            case "studio" -> requirePlayer(sender, player -> handleStudio(player, args));
            case "art" -> requirePlayer(sender, player -> handleArt(player, args));
            case "dex", "recipes" -> requirePlayer(sender, cookingGui::openDex);
            case "ai" -> requirePlayer(sender, p -> cookingGui.openAiDex(p, 0));
            case "shop" -> requirePlayer(sender, cookingGui::openShop);
            case "guide" -> requirePlayer(sender, player -> handleGuide(player, args));
            case "daily" -> requirePlayer(sender, this::showDailyRequest);
            case "rank" -> requirePlayer(sender, cookingGui::openRank);
            case "chef" -> requirePlayer(sender, p -> {
                if (args.length >= 2 && "consult".equalsIgnoreCase(args[1])) {
                    cookingGui.triggerChefConsult(p);
                } else {
                    cookingGui.openChefTab(p);
                }
            });
            case "feast" -> requirePlayer(sender, this::showMyFeasts);
            case "toggle" -> requirePlayer(sender, this::toggleMinigame);
            case "help" -> sendHelp(sender);
            case "admin" -> handleAdmin(sender, args);
            default -> {
                CookingTexts.sendWarn(sender, "不明なサブコマンドです: " + args[0]);
                sendHelp(sender);
            }
        }
        return true;
    }

    private void requirePlayer(CommandSender sender, java.util.function.Consumer<Player> action) {
        if (!(sender instanceof Player player)) {
            CookingTexts.sendWarn(sender, "このコマンドはプレイヤー専用です（管理コマンドは /cook admin ... を利用できます）。");
            return;
        }
        action.accept(player);
    }

    private void showMyFeasts(Player player) {
        List<PlacedFeastRow> feasts = feastManager.listFeastsByOwner(player.getUniqueId());
        if (feasts.isEmpty()) {
            CookingTexts.sendInfo(player, "現在あなたが設置中のごちそう大皿はありません（最大 " + config.maxFeastsPerPlayer() + " 皿）。");
            return;
        }
        CookingTexts.sendHighlight(player, "設置中のごちそう大皿（" + feasts.size() + " / " + config.maxFeastsPerPlayer() + " 皿）:");
        for (PlacedFeastRow row : feasts) {
            CookingTexts.sendInfo(
                    player,
                    "- " + row.displayName() + " " + CookingTexts.starsSolid(row.stars())
                            + " [" + FeastLogic.formatServingsLabel(row.servingsLeft(), row.maxServings()) + "]"
                            + " @ " + row.world() + " (" + row.x() + ", " + row.y() + ", " + row.z() + ")");
        }
    }

    private void toggleMinigame(Player player) {
        long nowMs = System.currentTimeMillis();
        try {
            ProfileRow profile = database.getOrCreateProfile(player.getUniqueId(), nowMs);
            boolean next = !profile.minigameEnabled();
            database.setMinigameEnabled(player.getUniqueId(), next, nowMs);
            CookingTexts.sendSuccess(player, "調理ミニゲームを「" + (next ? "ON" : "簡略化") + "」に切り替えました。");
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to toggle minigame via command", ex);
            CookingTexts.sendError(player, "設定の保存に失敗しました。");
        }
    }

    /** Parses the optional 1-based {@code /cook guide [page]} argument (clamped to 1..pageCount). */
    static int guideUserPage(String raw, int pageCount) {
        int pages = Math.max(1, pageCount);
        int page = 1;
        if (raw != null && !raw.isBlank()) {
            try {
                page = Integer.parseInt(raw.strip());
            } catch (NumberFormatException ex) {
                page = 1;
            }
        }
        return Math.max(1, Math.min(pages, page));
    }

    /** One-line admin-status fragment for today's daily request (parsed by live tests). */
    static String dailyRequestStatusLine(CookingConfig config) {
        DailyCookingRequest request = DailyCookingRequest.forToday(config);
        return String.format(Locale.ROOT, "daily_request=%s required=%d rewardCoins=%d",
                request.ingredientId(), request.requiredCount(), request.rewardCoins());
    }

    private void handleGuide(Player player, String[] args) {
        int page = guideUserPage(args.length >= 2 ? args[1] : null, CookingGui.guidePageCount());
        cookingGui.openGuide(player, page);
    }

    private void showDailyRequest(Player player) {
        DailyCookingRequest request = DailyCookingRequest.forToday(config);
        IngredientId ingredient = request.ingredient();
        int held = DailyCookingRequestService.countHeld(player, ingredient);
        boolean completed = false;
        try {
            completed = database.findDailyRequestClaim(request.dayKey(), player.getUniqueId())
                    .map(CookingDatabase.DailyRequestClaimRow::completed)
                    .orElse(false);
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to load daily-request state", ex);
        }
        String status = DailyCookingRequestService.statusText(held, request.requiredCount(), completed);
        CookingTexts.sendHighlight(player, "【本日のマロン依頼】" + ingredient.displayName());
        CookingTexts.sendInfo(player, "必要数: " + request.requiredCount() + " 個 / 現在の所持数: " + held + " 個");
        CookingTexts.sendInfo(player, "報酬: " + request.rewardCoins() + "C ＋ おまかせ種 1 個");
        CookingTexts.sendInfo(player, "入手先: " + IngredientGuideCatalog.ingredientSourceText(ingredient));
        CookingTexts.sendInfo(player, completed
                ? "状態: 本日完了（納品は完了済みです）"
                : "状態: " + status + "（納品は /cook shop の本日の依頼カードをクリック）");
    }

    private void handleStudio(Player player, String[] args) {
        String comboHash = args.length >= 2 ? args[1] : "";
        if (companionBridge != null && companionBridge.isCompanionCapable(player)) {
            companionBridge.openStudio(player, comboHash.isBlank() ? null : comboHash);
        } else {
            CookingTexts.sendWarn(player,
                    "見た目スタジオは Companion 画面で利用できます（導入すると /cook で料理UIが開きます）。チェスト図鑑を開きました。");
            cookingGui.openDex(player);
        }
    }

    private void handleArt(Player player, String[] args) {
        if (visualService == null) {
            CookingTexts.sendError(player, "見た目サービスが利用できません。");
            return;
        }
        String artSub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "list";
        switch (artSub) {
            case "list" -> {
                var arts = visualService.listCustomVisuals(player.getUniqueId());
                if (arts.isEmpty()) {
                    CookingTexts.sendInfo(player, "マイ登録アートはありません（見た目スタジオからPNGを登録できます）。");
                    return;
                }
                CookingTexts.sendHighlight(player, "マイ登録アート（" + arts.size() + " 件）:");
                for (var art : arts) {
                    CookingTexts.sendInfo(player, "- " + art.visualKey() + " "
                            + (art.dishName() == null || art.dishName().isBlank() ? "" : art.dishName() + " ")
                            + art.pngWidth() + "x" + art.pngHeight()
                            + " vessel=" + art.vessel() + " rev=" + art.revision());
                }
            }
            case "delete" -> {
                if (args.length < 3) {
                    CookingTexts.sendWarn(player, "使用法: /cook art delete <visual_id>");
                    return;
                }
                var result = visualService.deleteVisual(player.getUniqueId(), hasAdminPermission(player), args[2]);
                if (result.ok()) {
                    CookingTexts.sendSuccess(player, result.message() + " (" + args[2] + ")");
                } else {
                    CookingTexts.sendError(player, result.message());
                }
            }
            default -> CookingTexts.sendWarn(player, "使用法: /cook art [list|delete <visual_id>]");
        }
    }

    private void sendHelp(CommandSender sender) {
        CookingTexts.sendHighlight(sender, "=== FuguCooking コマンド一覧 ===");
        CookingTexts.sendInfo(sender, "/cook [dex|recipes] - 定番料理図鑑（40種のお手本レシピ帳）を開く");
        CookingTexts.sendInfo(sender, "/cook ai - サーバー共有 AI創作図鑑を開く");
        CookingTexts.sendInfo(sender, "/cook shop - 調味料＆全5器具（鉄フライパン/まな板/石窯/喫茶台/燻製器）ショップを開く（種ショップ・マロン解放後1個" + config.seedCoins() + "C）");
        CookingTexts.sendInfo(sender, "/cook guide [page] - 自給自足ガイド（作物12種＋採取36種）へ直行（ページ 1〜3）");
        CookingTexts.sendInfo(sender, "/cook daily - 本日のマロン食材依頼（必要数・所持数・報酬・入手先）を案内");
        CookingTexts.sendInfo(sender, "/cook rank - 料理人ランク＆シェフ手帳（称号・調味料特典、コイン報酬なし）");
        CookingTexts.sendInfo(sender, "/cook chef [consult] - AIシェフに手持ち食材で相談する");
        CookingTexts.sendInfo(sender, "/cook feast - 設置中のごちそう大皿一覧を見る");
        CookingTexts.sendInfo(sender, "/cook toggle - 調理ミニゲーム ON / 簡略化 を切替");
        CookingTexts.sendInfo(sender, "/cook classic - 54枠チェスト図鑑を明示的に開く");
        CookingTexts.sendInfo(sender, "/cook studio [comboHash] - 見た目スタジオ（AI 24x24＋3D・自作PNG）を開く");
        CookingTexts.sendInfo(sender, "/cook art [list|delete <visual_id>] - マイ登録アートの一覧/削除");
        if (hasAdminPermission(sender)) {
            CookingTexts.sendWarn(sender, "/cook admin <give|giveing|giveseed|giveseasoning|giveskillet|giveutensil|givefish|setrank|clearfeasts|clearcrops|clearskillets|clearstations|fastforward-smokers|status|ai-test|visual-status|visual-test|visual-seed-png>");
        }
    }

    private void handleAdmin(CommandSender sender, String[] args) {
        if (!hasAdminPermission(sender)) {
            CookingTexts.sendError(sender, "管理者権限（fugu.cooking.admin）が必要です。");
            return;
        }
        if (args.length < 2) {
            sendAdminHelp(sender);
            return;
        }
        String adminSub = args[1].toLowerCase(Locale.ROOT);
        switch (adminSub) {
            case "give" -> adminGiveDish(sender, args);
            case "giveing" -> adminGiveIngredient(sender, args);
            case "giveseed" -> adminGiveSeed(sender, args);
            case "giveseasoning" -> adminGiveSeasoning(sender, args);
            case "giveskillet" -> adminGiveSkillet(sender, args);
            case "giveutensil" -> adminGiveUtensil(sender, args);
            case "givefish" -> adminGiveFish(sender, args);
            case "setrank" -> adminSetRank(sender, args);
            case "clearfeasts" -> {
                int removed = feastManager.clearAllFeasts();
                CookingTexts.sendSuccess(sender, "設置済み大皿を全撤去しました（count=" + removed + "）。");
            }
            case "clearcrops" -> {
                int removed = cropManager.clearAllCrops();
                CookingTexts.sendSuccess(sender, "設置済み作物を全撤去しました（count=" + removed + "）。");
            }
            case "clearskillets" -> {
                int removed = skilletManager.clearAllSkillets();
                CookingTexts.sendSuccess(sender, "設置済み鉄フライパンを全撤去しました（count=" + removed + "）。");
            }
            case "clearstations" -> {
                if (kitchenStationManager == null) {
                    CookingTexts.sendError(sender, "キッチン器具マネージャーが利用できません。");
                } else {
                    int removed = kitchenStationManager.clearAllStations();
                    CookingTexts.sendSuccess(sender, "設置済みキッチン器具を全撤去しました（count=" + removed + "）。");
                }
            }
            case "fastforward-smokers" -> adminFastForwardSmokers(sender, args);
            case "status" -> adminStatus(sender);
            case "ai-test" -> adminAiTest(sender, args);
            case "visual-status" -> adminVisualStatus(sender);
            case "visual-test" -> adminVisualTest(sender, args);
            case "visual-seed-png" -> adminVisualSeedPng(sender, args);
            default -> sendAdminHelp(sender);
        }
    }

    private void sendAdminHelp(CommandSender sender) {
        CookingTexts.sendWarn(sender, "管理コマンド一覧:");
        CookingTexts.sendInfo(sender, "/cook admin give <player> <dishId> [stars] [servings]");
        CookingTexts.sendInfo(sender, "/cook admin giveing <player> <ingredientId> [amount]");
        CookingTexts.sendInfo(sender, "/cook admin giveseed <player> <cropType> [amount]");
        CookingTexts.sendInfo(sender, "/cook admin giveseasoning <player> <seasoningType> [amount]");
        CookingTexts.sendInfo(sender, "/cook admin giveskillet <player> [amount]");
        CookingTexts.sendInfo(sender, "/cook admin giveutensil <player> <utensilId> [amount]");
        CookingTexts.sendInfo(sender, "/cook admin givefish <player> <fishId> [sizeCm] [catcherName]");
        CookingTexts.sendInfo(sender, "/cook admin setrank <player> <level>");
        CookingTexts.sendInfo(sender, "/cook admin clearfeasts | clearcrops | clearskillets | clearstations | status");
        CookingTexts.sendInfo(sender, "/cook admin fastforward-smokers <seconds>");
        CookingTexts.sendInfo(sender, "/cook admin ai-test <player> <CAULDRON|SKILLET|CUTTING_BOARD|STONE_OVEN|CAFE_COUNTER|SMOKER_HEARTH> <token1> <token2> ...");
        CookingTexts.sendInfo(sender, "/cook admin visual-status | visual-test <comboHash> [reroll] | visual-seed-png <player> <name>");
    }

    private void adminVisualStatus(CommandSender sender) {
        String remaining = "";
        if (sender instanceof Player player && visualService != null) {
            remaining = " remainingToday=" + visualService.visualRemainingToday(player.getUniqueId())
                    + " cooldownSec=" + ((visualService.visualCooldownRemainingMs(player.getUniqueId()) + 999L) / 1000L);
        }
        sender.sendMessage(Component.text(String.format(Locale.ROOT,
                "visual enabled=%s model=%s base=%s fallback=%s allowExternalGrid=%s dailyLimit=%d cooldownSec=%d maxConcurrent=%d%s",
                config.visualEnabled(), config.visualModel(), config.visualBaseUrl(),
                config.visualFallbackBaseUrl() == null || config.visualFallbackBaseUrl().isBlank() ? "(none)" : config.visualFallbackBaseUrl(),
                config.visualAllowExternalUserImageGrid(), config.visualDailyLimit(),
                config.visualCooldownSeconds(), config.visualMaxConcurrent(), remaining)));
    }

    private void adminVisualTest(CommandSender sender, String[] args) {
        if (visualService == null) {
            CookingTexts.sendError(sender, "見た目サービスが利用できません。");
            return;
        }
        if (!(sender instanceof Player player)) {
            CookingTexts.sendWarn(sender, "visual-test はプレイヤーとして実行してください。");
            return;
        }
        if (args.length < 3) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin visual-test <comboHash> [reroll]");
            return;
        }
        String comboHash = args[2];
        boolean reroll = args.length >= 4 && ("reroll".equalsIgnoreCase(args[3]) || "true".equalsIgnoreCase(args[3]));
        CookingTexts.sendInfo(sender, "AI見た目テスト生成中 (" + comboHash + ")...");
        UUID targetUuid = player.getUniqueId();
        visualService.generateAiVisualAsync(
                        targetUuid, player.getName(), hasAdminPermission(player), comboHash, "", "", reroll)
                .whenComplete((result, err) -> {
                    if (!plugin.isEnabled()) {
                        return;
                    }
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        if (err != null || result == null) {
                            CookingTexts.sendError(sender, "visual-test に失敗しました。");
                            return;
                        }
                        if (result.ok()) {
                            CookingTexts.sendSuccess(sender, result.message()
                                    + " key=" + (result.visual() == null ? "" : result.visual().visualKey())
                                    + " consumed=" + result.consumedQuota()
                                    + " rerollUsed=" + result.rerollUsed());
                        } else {
                            CookingTexts.sendError(sender, result.message());
                        }
                    });
                });
    }

    private void adminVisualSeedPng(CommandSender sender, String[] args) {
        if (visualService == null) {
            CookingTexts.sendError(sender, "見た目サービスが利用できません。");
            return;
        }
        if (args.length < 4) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin visual-seed-png <player> <name>");
            return;
        }
        Player target = resolveOnlinePlayer(sender, args[2]);
        if (target == null) {
            return;
        }
        String name = String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length));
        byte[] seedPng = seedCheckerPng();
        var result = visualService.registerCustomVisualFromRaw(
                target.getUniqueId(), target.getName(), name, seedPng, "plate");
        if (result.ok() && result.visual() != null) {
            CookingTexts.sendSuccess(sender, target.getName() + " へテストPNGアート "
                    + result.visual().visualKey() + " を登録しました。");
            ItemStack visualItem = CookingItems.createDisplayModelItem("dish_steam_rice");
            ItemMeta visualMeta = visualItem.getItemMeta();
            if (visualMeta != null) {
                visualMeta.displayName(Component.text(name, NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false));
                visualMeta.lore(List.of(Component.text("カスタム見た目適用済み", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false)));
                visualItem.setItemMeta(visualMeta);
            }
            giveOrDrop(target, CookingItems.withVisualId(visualItem, result.visual().visualKey()));
        } else {
            CookingTexts.sendError(sender, result.message());
        }
    }

    private static byte[] seedCheckerPng() {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(
                16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean checker = ((x / 4) + (y / 4)) % 2 == 0;
                img.setRGB(x, y, checker ? 0xFFD94B2B : 0xFFF4E2C6);
            }
        }
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        try {
            javax.imageio.ImageIO.write(img, "png", baos);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("seed png encode failed", ex);
        }
        return baos.toByteArray();
    }

    private void adminGiveDish(CommandSender sender, String[] args) {
        if (args.length < 4) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin give <player> <dishId> [stars] [servings]");
            return;
        }
        Player target = resolveOnlinePlayer(sender, args[2]);
        if (target == null) {
            return;
        }
        Optional<DishDefinition> dishOpt = DishCatalog.byId(args[3]);
        if (dishOpt.isEmpty()) {
            CookingTexts.sendError(sender, "不明な料理IDです: " + args[3]);
            return;
        }
        DishDefinition dish = dishOpt.get();
        if (dish.isBossDish() && !config.bossDishesEnabled()) {
            CookingTexts.sendError(sender, "ボス料理は現在無効です（boss-dishes.enabled: false）: " + dish.displayName());
            return;
        }
        int stars = args.length >= 5 ? clamp(parseIntOr(args[4], 1), 1, 3) : 1;
        int defaultServings = QualityLogic.computeFeastServings(
                config.feastBaseServings(), config.feastMaxServings(), 1, FishBonusLogic.FishEvaluation.NONE);
        int servings = args.length >= 6 ? clamp(parseIntOr(args[5], defaultServings), 1, 8) : defaultServings;

        List<BuffSpec> finalBuffs = scaleBuffsForStars(dish.buffs(), stars);
        boolean hasSatiety = dish.satiety() || finalBuffs.stream().anyMatch(BuffSpec::satiety);
        ItemStack item = CookingItems.createStandardDish(
                dish,
                stars,
                servings,
                target.getUniqueId(),
                target.getName(),
                FishBonusLogic.FishEvaluation.NONE,
                finalBuffs,
                hasSatiety);
        giveOrDrop(target, item);
        CookingTexts.sendSuccess(
                sender,
                target.getName() + " へ " + dish.displayName() + " " + CookingTexts.starsSolid(stars)
                        + " (servings=" + servings + ") を付与しました。");
    }

    private void adminGiveIngredient(CommandSender sender, String[] args) {
        if (args.length < 4) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin giveing <player> <ingredientId> [amount]");
            return;
        }
        Player target = resolveOnlinePlayer(sender, args[2]);
        if (target == null) {
            return;
        }
        Optional<IngredientId> ingOpt = IngredientId.byId(args[3]);
        if (ingOpt.isEmpty()) {
            CookingTexts.sendError(sender, "不明な食材IDです: " + args[3]);
            return;
        }
        int amount = args.length >= 5 ? clamp(parseIntOr(args[4], 1), 1, 64) : 1;
        giveOrDrop(target, CookingItems.createIngredient(ingOpt.get(), amount));
        CookingTexts.sendSuccess(sender, target.getName() + " へ " + ingOpt.get().displayName() + " x" + amount + " を付与しました。");
    }

    private void adminGiveSeed(CommandSender sender, String[] args) {
        if (args.length < 4) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin giveseed <player> <cropType> [amount]");
            return;
        }
        Player target = resolveOnlinePlayer(sender, args[2]);
        if (target == null) {
            return;
        }
        Optional<CropType> cropOpt = CropType.byId(args[3]);
        if (cropOpt.isEmpty()) {
            CookingTexts.sendError(sender, "不明な作物IDです: " + args[3]);
            return;
        }
        int amount = args.length >= 5 ? clamp(parseIntOr(args[4], 1), 1, 64) : 1;
        giveOrDrop(target, CookingItems.createSeed(cropOpt.get(), amount));
        CookingTexts.sendSuccess(sender, target.getName() + " へ " + cropOpt.get().seedDisplayName() + " x" + amount + " を付与しました。");
    }

    private void adminGiveSeasoning(CommandSender sender, String[] args) {
        if (args.length < 4) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin giveseasoning <player> <seasoningType> [amount]");
            return;
        }
        Player target = resolveOnlinePlayer(sender, args[2]);
        if (target == null) {
            return;
        }
        Optional<SeasoningType> seasoningOpt = SeasoningType.byId(args[3]);
        if (seasoningOpt.isEmpty()) {
            CookingTexts.sendError(sender, "不明な調味料IDです: " + args[3]);
            return;
        }
        int amount = args.length >= 5 ? clamp(parseIntOr(args[4], 1), 1, 64) : 1;
        giveOrDrop(target, CookingItems.createSeasoning(seasoningOpt.get(), amount));
        CookingTexts.sendSuccess(sender, target.getName() + " へ " + seasoningOpt.get().displayName() + " x" + amount + " を付与しました。");
    }

    private void adminGiveSkillet(CommandSender sender, String[] args) {
        if (args.length < 3) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin giveskillet <player> [amount]");
            return;
        }
        Player target = resolveOnlinePlayer(sender, args[2]);
        if (target == null) {
            return;
        }
        int amount = args.length >= 4 ? clamp(parseIntOr(args[3], 1), 1, 16) : 1;
        for (int i = 0; i < amount; i++) {
            giveOrDrop(target, CookingItems.createIronSkillet(1));
        }
        CookingTexts.sendSuccess(sender, target.getName() + " へ 鉄フライパン x" + amount + " を付与しました。");
    }

    private void adminGiveUtensil(CommandSender sender, String[] args) {
        if (args.length < 4) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin giveutensil <player> <utensilId> [amount]");
            return;
        }
        Player target = resolveOnlinePlayer(sender, args[2]);
        if (target == null) {
            return;
        }
        Optional<UtensilType> utensilOpt = UtensilType.byId(args[3]);
        if (utensilOpt.isEmpty()) {
            CookingTexts.sendError(sender, "不明な器具IDです: " + args[3]);
            return;
        }
        UtensilType utensil = utensilOpt.get();
        int amount = args.length >= 5 ? clamp(parseIntOr(args[4], 1), 1, 16) : 1;
        for (int i = 0; i < amount; i++) {
            giveOrDrop(target, CookingItems.createUtensil(utensil, 1));
        }
        CookingTexts.sendSuccess(sender, target.getName() + " へ " + utensil.displayName() + " x" + amount + " を付与しました。");
    }

    private void adminFastForwardSmokers(CommandSender sender, String[] args) {
        if (kitchenStationManager == null) {
            CookingTexts.sendError(sender, "キッチン器具マネージャーが利用できません。");
            return;
        }
        if (args.length < 3) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin fastforward-smokers <seconds>");
            return;
        }
        long seconds = parseLongOr(args[2], 0L);
        if (seconds < 0L) {
            CookingTexts.sendError(sender, "秒数は0以上を指定してください: " + args[2]);
            return;
        }
        int updated = kitchenStationManager.fastForwardAllSmokers(seconds);
        CookingTexts.sendSuccess(
                sender,
                "燻製ジョブを " + seconds + " 秒巻き戻しました（updated=" + updated
                        + ", active=" + kitchenStationManager.activeSmokerJobCount() + "）。");
    }

    private void adminGiveFish(CommandSender sender, String[] args) {
        if (args.length < 4) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin givefish <player> <fishId> [sizeCm] [catcherName]");
            return;
        }
        Player target = resolveOnlinePlayer(sender, args[2]);
        if (target == null) {
            return;
        }
        String fishId = args[3].strip().toLowerCase(Locale.ROOT);
        double sizeCm = args.length >= 5 ? parseDoubleOr(args[4], 45.0) : 45.0;
        String catcherName;
        if (args.length >= 6) {
            StringBuilder sb = new StringBuilder();
            for (int i = 5; i < args.length; i++) {
                if (i > 5) sb.append(' ');
                sb.append(args[i]);
            }
            catcherName = sb.toString();
        } else {
            catcherName = sender.getName();
        }
        ItemStack fishItem = FishingPdcReader.createTestFishItem(fishId, sizeCm, catcherName);
        giveOrDrop(target, fishItem);
        CookingTexts.sendSuccess(
                sender,
                target.getName() + " へテスト魚 " + FishBonusLogic.displayNameFor(fishId) + " (" + fishId
                        + ", " + sizeCm + "cm, catcher=" + catcherName + ") を付与しました。");
    }

    private void adminSetRank(CommandSender sender, String[] args) {
        if (args.length < 4) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin setrank <player> <level>");
            return;
        }
        UUID targetUuid = null;
        String targetName = args[2];
        Player online = findOnlinePlayer(args[2]);
        if (online != null) {
            targetUuid = online.getUniqueId();
            targetName = online.getName();
        } else {
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(args[2]);
            if (cached != null) {
                targetUuid = cached.getUniqueId();
                if (cached.getName() != null) {
                    targetName = cached.getName();
                }
            }
        }
        if (targetUuid == null) {
            CookingTexts.sendError(sender, "対象プレイヤーが見つかりません: " + args[2]);
            return;
        }
        int level = clamp(parseIntOr(args[3], 1), 1, 10);
        try {
            ProfileRow updated = database.setRankLevel(targetUuid, level, System.currentTimeMillis());
            CookingRank rank = CookingRank.forLevel(updated.rankLevel());
            CookingTexts.sendSuccess(
                    sender,
                    targetName + " の料理人ランクを Lv." + rank.level() + "「" + rank.title() + "」(xp=" + updated.xp() + ") に設定しました。");
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to setrank for " + targetName, ex);
            CookingTexts.sendError(sender, "ランク更新に失敗しました。");
        }
    }

    private void adminStatus(CommandSender sender) {
        int crops = cropManager.countLoadedVisualEntities();
        int skillets = skilletManager.countLoadedVisualEntities();
        int pots = cauldronManager.countLoadedVisualEntities();
        int feasts = feastManager.countLoadedVisualEntities();
        int kitchens = kitchenStationManager == null ? 0 : kitchenStationManager.countLoadedVisualEntities();
        int stations = kitchenStationManager == null ? 0 : kitchenStationManager.activeStationCount();
        int smokers = kitchenStationManager == null ? 0 : kitchenStationManager.activeSmokerJobCount();
        int total = crops + skillets + pots + feasts + kitchens;
        boolean dbOk = database.integrityCheck();
        int aiRecipes = 0;
        try {
            aiRecipes = database.countAiRecipes();
        } catch (SQLException ignored) {
        }
        String statusLine = String.format(
                Locale.ROOT,
                "crops=%d skillets=%d pots=%d feasts=%d kitchens=%d total=%d pack=%s:%d ai=%s:%s db=%s unified=%s stations=%d smokers=%d dishes=%d %s",
                crops,
                skillets,
                pots,
                feasts,
                kitchens,
                total,
                resourcePackService.enabled(),
                resourcePackService.boundPort(),
                config.aiEnabled(),
                config.aiModel(),
                dbOk ? "ok" : "err",
                resourcePackService.isDelegatedToUnified(),
                stations,
                smokers,
                DishCatalog.visibleDishes(config.bossDishesEnabled()).size(),
                dailyRequestStatusLine(config));
        sender.sendMessage(Component.text(statusLine));
        CookingTexts.sendInfo(
                sender,
                "定番料理=" + DishCatalog.allDishes().size()
                        + " AIレシピ登録数=" + aiRecipes
                        + (resourcePackService.enabled() ? " packUrl=" + resourcePackService.downloadUrl() : ""));
    }

    private void adminAiTest(CommandSender sender, String[] args) {
        if (args.length < 5) {
            CookingTexts.sendWarn(sender, "使用法: /cook admin ai-test <player> <CAULDRON|SKILLET|CUTTING_BOARD|STONE_OVEN|CAFE_COUNTER|SMOKER_HEARTH> <token1> [token2...]");
            return;
        }
        Player target = resolveOnlinePlayer(sender, args[2]);
        if (target == null) {
            return;
        }
        DishStation station;
        try {
            station = DishStation.valueOf(args[3].strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            CookingTexts.sendError(sender, "器具は CAULDRON/SKILLET/CUTTING_BOARD/STONE_OVEN/CAFE_COUNTER/SMOKER_HEARTH のいずれかを指定してください: " + args[3]);
            return;
        }
        List<IngredientToken> tokens = new ArrayList<>();
        List<FishBonusLogic.FishInput> fishes = new ArrayList<>();
        for (int i = 4; i < args.length; i++) {
            try {
                IngredientToken token = parseAdminToken(args[i]);
                tokens.add(token);
                if (token.kind() == IngredientToken.Kind.CUSTOM_FISH) {
                    fishes.add(FishBonusLogic.FishInput.of(token.id(), null, 60.0));
                }
            } catch (IllegalArgumentException ex) {
                CookingTexts.sendError(sender, "不正なトークン: " + args[i]);
                return;
            }
        }
        FishBonusLogic.FishEvaluation fishEval = fishes.isEmpty()
                ? FishBonusLogic.FishEvaluation.NONE
                : FishBonusLogic.evaluate(fishes, null);
        AiRecipeRequest req = AiRecipeRequest.from(station, tokens, fishEval);
        if (req.ingredients().isEmpty()) {
            CookingTexts.sendError(sender, "有効なメイン食材トークンを1つ以上指定してください。");
            return;
        }

        CookingTexts.sendInfo(sender, "AI創作テスト実行中 (" + req.comboHash() + ")...");
        UUID targetUuid = target.getUniqueId();
        String targetName = target.getName();
        aiRecipeService.getOrGenerateAsync(targetUuid, targetName, req).whenComplete((record, err) -> {
            if (!plugin.isEnabled()) {
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (!plugin.isEnabled()) {
                    return;
                }
                if (err != null || record == null) {
                        plugin.getLogger().warning("admin ai-test failed combo=" + req.comboHash());
                        CookingTexts.sendError(sender, "AI創作テストに失敗しました。");
                        return;
                    }
                    int stars = record.bizarre() ? 1 : 2;
                    int servings = QualityLogic.computeFeastServings(
                            config.feastBaseServings(), config.feastMaxServings(), 1, fishEval);
                    List<BuffSpec> finalBuffs = record.bizarre()
                            ? record.buffs()
                            : scaleBuffsForStars(record.buffs(), stars);
                    boolean hasSatiety = !record.bizarre() && finalBuffs.stream().anyMatch(BuffSpec::satiety);
                    ItemStack dish = CookingItems.createAiDish(
                            record, stars, servings, targetUuid, targetName, fishEval, finalBuffs, hasSatiety);
                    Player onlineTarget = Bukkit.getPlayer(targetUuid);
                    if (onlineTarget != null && onlineTarget.isOnline()) {
                        giveOrDrop(onlineTarget, dish);
                    }
                    plugin.getLogger().info("admin ai-test ok combo=" + record.comboHash()
                            + " name=" + record.displayName()
                            + " vessel=" + record.vessel().id()
                            + " fromAi=" + record.fromAi()
                            + " fromCache=" + record.fromCache()
                            + " bizarre=" + record.bizarre());
                    CookingTexts.sendSuccess(
                            sender,
                            "ai-test 完了: " + record.displayName() + " [" + record.comboHash() + "]"
                                    + " vessel=" + record.vessel().id()
                                    + " synergy=" + record.synergy()
                                    + " fromAi=" + record.fromAi()
                                    + " fromCache=" + record.fromCache()
                                    + " bizarre=" + record.bizarre());
            });
        });
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> candidates = new ArrayList<>(USER_SUBS);
            if (hasAdminPermission(sender)) {
                candidates.add("admin");
            }
            return prefixFilter(candidates, args[0]);
        }
        if ("guide".equalsIgnoreCase(args[0]) && args.length == 2) {
            List<String> pages = new ArrayList<>();
            for (int p = 1; p <= CookingGui.guidePageCount(); p++) {
                pages.add(String.valueOf(p));
            }
            return prefixFilter(pages, args[1]);
        }
        if ("chef".equalsIgnoreCase(args[0]) && args.length == 2) {
            return prefixFilter(List.of("consult"), args[1]);
        }
        if ("art".equalsIgnoreCase(args[0]) && args.length == 2) {
            return prefixFilter(List.of("list", "delete"), args[1]);
        }
        if ("studio".equalsIgnoreCase(args[0])) {
            return List.of();
        }
        if (!"admin".equalsIgnoreCase(args[0]) || !hasAdminPermission(sender)) {
            return List.of();
        }
        if (args.length == 2) {
            return prefixFilter(ADMIN_SUBS, args[1]);
        }
        String adminSub = args[1].toLowerCase(Locale.ROOT);
        if (args.length == 3 && "fastforward-smokers".equals(adminSub)) {
            return prefixFilter(List.of("60", "120", "240", "360", "3600"), args[2]);
        }
        if (args.length == 3 && expectsPlayerArg(adminSub)) {
            List<String> names = Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
            return prefixFilter(names, args[2]);
        }
        if (args.length == 4) {
            return switch (adminSub) {
                case "give" -> prefixFilter(dishIdsForGiveCompletion(config.bossDishesEnabled()), args[3]);
                case "giveing" -> prefixFilter(java.util.Arrays.stream(IngredientId.values()).map(IngredientId::id).toList(), args[3]);
                case "giveseed" -> prefixFilter(java.util.Arrays.stream(CropType.values()).map(CropType::id).toList(), args[3]);
                case "giveseasoning" -> prefixFilter(java.util.Arrays.stream(SeasoningType.values()).map(SeasoningType::id).toList(), args[3]);
                case "giveutensil" -> prefixFilter(
                        java.util.Arrays.stream(UtensilType.values()).map(UtensilType::id).toList(), args[3]);
                case "givefish" -> prefixFilter(FishBonusLogic.allSpecies().keySet(), args[3]);
                case "setrank" -> prefixFilter(List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10"), args[3]);
                case "ai-test" -> prefixFilter(
                        java.util.Arrays.stream(DishStation.values()).map(DishStation::name).toList(), args[3]);
                default -> List.of();
            };
        }
        if (args.length >= 5 && "ai-test".equals(adminSub)) {
            List<String> suggestions = new ArrayList<>();
            for (IngredientId ing : IngredientId.values()) {
                suggestions.add("ing:" + ing.id());
            }
            suggestions.add("mat:WHEAT");
            suggestions.add("mat:EGG");
            suggestions.add("mat:SALMON");
            suggestions.add("mat:SUGAR");
            suggestions.add("fish:torafugu");
            return prefixFilter(suggestions, args[args.length - 1]);
        }
        return List.of();
    }

    /** admin give の料理ID補完候補。ゲートOFF時はボス料理IDを含めない（P2-1）。 */
    static List<String> dishIdsForGiveCompletion(boolean bossDishesEnabled) {
        return DishCatalog.visibleDishes(bossDishesEnabled).stream()
                .map(DishDefinition::id)
                .toList();
    }

    private static boolean expectsPlayerArg(String adminSub) {
        return switch (adminSub) {
            case "give", "giveing", "giveseed", "giveseasoning", "giveskillet", "giveutensil", "givefish", "setrank", "ai-test", "visual-seed-png" -> true;
            default -> false;
        };
    }

    private static boolean hasAdminPermission(CommandSender sender) {
        return sender.isOp() || sender.hasPermission("fugu.cooking.admin");
    }

    private static Player resolveOnlinePlayer(CommandSender sender, String name) {
        Player player = findOnlinePlayer(name);
        if (player == null) {
            CookingTexts.sendError(sender, "オンラインプレイヤーが見つかりません: " + name);
        }
        return player;
    }

    private static Player findOnlinePlayer(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        Player exact = Bukkit.getPlayerExact(name.strip());
        return exact != null ? exact : Bukkit.getPlayer(name.strip());
    }

    private static IngredientToken parseAdminToken(String raw) {
        String trimmed = raw == null ? "" : raw.strip();
        if (trimmed.contains(":")) {
            return IngredientToken.parse(trimmed);
        }
        Optional<IngredientId> ing = IngredientId.byId(trimmed);
        if (ing.isPresent()) {
            return IngredientToken.ofIngredient(ing.get());
        }
        Optional<SeasoningType> seasoning = SeasoningType.byId(trimmed);
        if (seasoning.isPresent()) {
            return IngredientToken.ofSeasoning(seasoning.get());
        }
        Material mat = Material.matchMaterial(trimmed.toUpperCase(Locale.ROOT));
        if (mat != null) {
            return IngredientToken.ofMaterial(mat.name());
        }
        return IngredientToken.parse("mat:" + trimmed.toUpperCase(Locale.ROOT));
    }

    private static List<BuffSpec> scaleBuffsForStars(List<BuffSpec> baseBuffs, int stars) {
        double mult = stars >= 3 ? 1.5 : (stars == 2 ? 1.25 : 1.0);
        boolean ampUpgrade = stars >= 2;
        List<BuffSpec> scaled = new ArrayList<>();
        if (baseBuffs != null) {
            for (BuffSpec spec : baseBuffs) {
                if (spec == null || !spec.hasPotionEffect()) {
                    continue;
                }
                int nextAmp = ampUpgrade ? spec.amplifier() + 1 : spec.amplifier();
                int nextDur = (int) Math.round(spec.durationSeconds() * mult);
                CookingBuffCaps.clamp(new BuffSpec(spec.effectType(), nextAmp, nextDur, spec.satiety()))
                        .ifPresent(scaled::add);
            }
        }
        return CookingBuffCaps.clampAll(scaled);
    }

    private static List<String> prefixFilter(Iterable<String> candidates, String prefixRaw) {
        String prefix = prefixRaw == null ? "" : prefixRaw.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                out.add(c);
            }
        }
        return out;
    }

    private static int parseIntOr(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.strip());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static long parseLongOr(String raw, long fallback) {
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static double parseDoubleOr(String raw, double fallback) {
        try {
            double val = Double.parseDouble(raw.strip());
            return Double.isFinite(val) ? val : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void giveOrDrop(Player player, ItemStack item) {
        if (player == null || item == null || item.getType().isAir()) {
            return;
        }
        var overflow = player.getInventory().addItem(item);
        for (ItemStack extra : overflow.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), extra);
        }
    }
}
