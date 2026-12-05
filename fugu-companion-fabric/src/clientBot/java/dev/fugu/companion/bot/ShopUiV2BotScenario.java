package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.shop.ShopClientState;
import dev.fugu.companion.client.shop.ShopSnapshot;
import dev.fugu.companion.client.shop.ShopSnapshot.BuyEntry;
import dev.fugu.companion.client.shop.ShopSnapshot.SellEntry;
import dev.fugu.companion.client.shop.ShopSnapshot.TraderCard;
import dev.fugu.companion.fabric.client.TraderShopScreen;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated real-client screenshot scenario for the B-145 2-pane 3D Companion shop UI. */
public final class ShopUiV2BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 200_000L;
    private static final AABB ARENA_VILLAGER_BOX = new AABB(9985.0, 145.0, 9985.0, 10018.0, 160.0, 10018.0);
    private static final int MAX_PURGE_ATTEMPTS = 60;
    private static final String POKKE_HAGGLE_TEXT =
            "いつも旅の道具を買ってる常連だよ！バックパックもまとめ買いしたいから少し負けてくれない？";
    private static final List<String> EXTREME_POTION_KEYWORDS =
            List.of("効果2倍", "低重力", "高重力", "小さくなる", "大きくなる", "ポーション");

    private enum Phase {
        JOIN_AND_PREPARE,
        SHOP_OPEN_WAIT,
        POKKE_BUY_WAIT,
        POKKE_BUY_SHOT,
        POKKE_HAGGLE_WAIT,
        POKKE_HAGGLE_SHOT,
        ZAN_PREPARE_ITEMS,
        ZAN_OPEN_WAIT,
        ZAN_SELL_WAIT,
        ZAN_SELL_SHOT,
        LILA_BUY_WAIT,
        LILA_BUY_SHOT,
        HUB_WAIT,
        HUB_SHOT,
        GARUDO_BUY_WAIT,
        GARUDO_BUY_SHOT,
        WORLD_PURGE_EXISTING,
        WORLD_SPAWN_HEROES,
        WORLD_FACE_PLAYERS,
        WORLD_WAIT_RENDER,
        WORLD_SHOT,
        WORLD6_PURGE_HEROES,
        WORLD6_SPAWN_NEW,
        WORLD6_FACE_PLAYERS,
        WORLD6_WAIT_RENDER,
        WORLD6_SHOT,
        CLEANUP,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    private record TraderSpawn(String id, double x, double z) {}

    private static final List<TraderSpawn> HERO_TRADERS =
            List.of(
                    new TraderSpawn("general", 9998.5, 10003.5),
                    new TraderSpawn("blackmarket", 10000.5, 10003.5),
                    new TraderSpawn("potion", 10002.5, 10003.5));

    private static final List<TraderSpawn> PHASE2_TRADERS =
            List.of(
                    new TraderSpawn("weapons", 9997.0, 10002.6),
                    new TraderSpawn("armor", 9998.4, 10003.3),
                    new TraderSpawn("food", 9999.8, 10003.7),
                    new TraderSpawn("ores", 10001.2, 10003.7),
                    new TraderSpawn("magic", 10002.6, 10003.3),
                    new TraderSpawn("blocks", 10004.0, 10002.6));

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();

    private final List<StepResult> stepResults = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    private Phase phase = Phase.JOIN_AND_PREPARE;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;

    private boolean lifeModeSent;
    private boolean prepCmdsSent;
    private boolean zanRetrySent;
    private boolean zanSellTabRequested;
    private int haggleDiscountBpsObserved;
    private String extremePotionName = "";
    private int villagersVisible;
    private int purgeStep;
    private int purgeAttempts;
    private int failFlushTicks = -1;

    public ShopUiV2BotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
    }

    public void onEndTick(Minecraft client) {
        if (failFlushTicks >= 0) {
            if (failFlushTicks == 0) {
                failFlushTicks = -1;
                shutdownClient(client);
            } else {
                failFlushTicks--;
            }
            return;
        }
        if (finished) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (now - startedAtMs > HARD_TIMEOUT_MS) {
                throw new IllegalStateException(
                        "Hard timeout exceeded (" + HARD_TIMEOUT_MS + " ms) at phase=" + phase);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException(
                        "Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"shop-ui-v2".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (finished) {
            return;
        }
        failAndStop(
                client,
                new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client);
            case SHOP_OPEN_WAIT -> tickShopOpenWait(client);
            case POKKE_BUY_WAIT -> tickPokkeBuyWait(client);
            case POKKE_BUY_SHOT -> tickPokkeBuyShot(client, now);
            case POKKE_HAGGLE_WAIT -> tickPokkeHaggleWait(client);
            case POKKE_HAGGLE_SHOT -> tickPokkeHaggleShot(client, now);
            case ZAN_PREPARE_ITEMS -> tickZanPrepareItems(client);
            case ZAN_OPEN_WAIT -> tickZanOpenWait(client);
            case ZAN_SELL_WAIT -> tickZanSellWait(client);
            case ZAN_SELL_SHOT -> tickZanSellShot(client, now);
            case LILA_BUY_WAIT -> tickLilaBuyWait(client);
            case LILA_BUY_SHOT -> tickLilaBuyShot(client, now);
            case HUB_WAIT -> tickHubWait(client);
            case HUB_SHOT -> tickHubShot(client, now);
            case GARUDO_BUY_WAIT -> tickGarudoBuyWait(client);
            case GARUDO_BUY_SHOT -> tickGarudoBuyShot(client, now);
            case WORLD_PURGE_EXISTING -> tickWorldPurgeExisting(client);
            case WORLD_SPAWN_HEROES -> tickWorldSpawnHeroes(client);
            case WORLD_FACE_PLAYERS -> tickWorldFacePlayers(client);
            case WORLD_WAIT_RENDER -> tickWorldWaitRender(client);
            case WORLD_SHOT -> tickWorldShot(client, now);
            case WORLD6_PURGE_HEROES -> tickWorld6PurgeHeroes(client);
            case WORLD6_SPAWN_NEW -> tickWorld6SpawnNew(client);
            case WORLD6_FACE_PLAYERS -> tickWorld6FacePlayers(client);
            case WORLD6_WAIT_RENDER -> tickWorld6WaitRender(client);
            case WORLD6_SHOT -> tickWorld6Shot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        if (CombatHudState.get().snapshot().isEmpty() && subTicks < 40) {
            subTicks++;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to ensure LIFE mode on join");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (!prepCmdsSent) {
            sendCommand(client, "fuguvillager unlock " + user + " --all");
            sendCommand(client, "fuguvillager hagglereset " + user);
            sendCommand(client, "fuguvillager restock");
            prepCmdsSent = true;
            subTicks = 0;
            tickWait = 8;
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "shop");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SHOP_OPEN_WAIT;
    }

    private void tickShopOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof TraderShopScreen shopScreen)
                || !ShopClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "shop");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("TraderShopScreen did not open after /shop");
            }
            return;
        }
        verifyShopTabChrome(shopScreen);
        shopScreen.openTraderForTest("general");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.POKKE_BUY_WAIT;
    }

    private static void verifyShopTabChrome(TraderShopScreen shopScreen) {
        boolean hasBuy = false;
        boolean hasSell = false;
        boolean hasDelivery = false;
        boolean hasHub = false;
        for (AbstractWidget widget : Screens.getWidgets(shopScreen)) {
            String widgetLabel = widget.getMessage().getString();
            if (widgetLabel.contains("3D回転")
                    || widgetLabel.contains("3Dドラッグ")
                    || widgetLabel.contains("最大-10%")) {
                throw new IllegalStateException("Forbidden dock hint text present in widget: " + widgetLabel);
            }
            if (widget instanceof Button button) {
                String label = button.getMessage().getString();
                if (label.contains("旧GUI")) {
                    throw new IllegalStateException("Legacy 旧GUI button must not be present");
                }
                switch (label.trim()) {
                    case "購入" -> hasBuy = true;
                    case "売却" -> hasSell = true;
                    case "納品" -> hasDelivery = true;
                    case "全商人" -> hasHub = true;
                    default -> {}
                }
            }
        }
        if (!hasBuy || !hasSell || !hasDelivery || !hasHub) {
            throw new IllegalStateException(
                    "Missing expected shop tab buttons (buy="
                            + hasBuy
                            + ", sell="
                            + hasSell
                            + ", delivery="
                            + hasDelivery
                            + ", hub="
                            + hasHub
                            + ")");
        }
    }

    private void tickPokkeBuyWait(Minecraft client) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        if (!"general".equals(snap.traderId())
                || !"BUY".equals(snap.view())
                || snap.buyItems().isEmpty()) {
            subTicks++;
            if (subTicks == 20) {
                shopScreen.openTraderForTest("general");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Pokke BUY view did not load");
            }
            return;
        }
        int bagIdx = findBuyIndex(snap.buyItems(), List.of("バックパック"));
        if (bagIdx < 0) {
            bagIdx = 0;
        }
        shopScreen.setPreviewYawForTest(22.0f);
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(bagIdx);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.POKKE_BUY_SHOT;
    }

    private void tickPokkeBuyShot(Minecraft client, long now) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        int bagIdx = findBuyIndex(snap.buyItems(), List.of("バックパック"));
        if (bagIdx < 0) {
            bagIdx = 0;
        }
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(bagIdx);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-shop-ui-pokke-buy.png");
        recordPass(
                "shop_ui_pokke_buy",
                "trader=" + snap.traderId() + " items=" + snap.buyItems().size(),
                now);
        shopScreen.submitTalkForTest(POKKE_HAGGLE_TEXT);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.POKKE_HAGGLE_WAIT;
    }

    private void tickPokkeHaggleWait(Minecraft client) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        if (ShopClientState.get().isAiThinking() || snap.haggleTurnsUsed() < 1) {
            subTicks++;
            if (subTicks > 550) {
                throw new IllegalStateException(
                        "AI haggle response timed out (thinking="
                                + ShopClientState.get().isAiThinking()
                                + ", turnsUsed="
                                + snap.haggleTurnsUsed()
                                + ")");
            }
            return;
        }
        haggleDiscountBpsObserved = snap.haggleDiscountBps();
        int bagIdx = findBuyIndex(snap.buyItems(), List.of("バックパック"));
        if (bagIdx < 0) {
            bagIdx = 0;
        }
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(bagIdx);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.POKKE_HAGGLE_SHOT;
    }

    private void tickPokkeHaggleShot(Minecraft client, long now) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        int bagIdx = findBuyIndex(snap.buyItems(), List.of("バックパック"));
        if (bagIdx < 0) {
            bagIdx = 0;
        }
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(bagIdx);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-shop-ui-pokke-haggle-deal.png");
        recordPass(
                "shop_ui_pokke_haggle_deal",
                "turns=" + snap.haggleTurnsUsed() + " haggleBps=" + haggleDiscountBpsObserved + " emotion=" + snap.emotion(),
                now);

        closeCurrentScreen(client);
        sendCommand(client, "clear " + user);
        sendCommand(client, "give " + user + " minecraft:diamond 4");
        sendCommand(client, "give " + user + " minecraft:iron_ingot 8");
        sendCommand(client, "fuguenchant give diamond_sword sharpness 500 " + user);
        zanRetrySent = false;
        zanSellTabRequested = false;
        subTicks = 0;
        tickWait = 8;
        phase = Phase.ZAN_PREPARE_ITEMS;
    }

    private void tickZanPrepareItems(Minecraft client) {
        LocalPlayer player = client.player;
        int diamonds = countInventoryItem(player, Items.DIAMOND);
        int irons = countInventoryItem(player, Items.IRON_INGOT);
        int swords = countInventoryItem(player, Items.DIAMOND_SWORD);
        if (diamonds < 1 || irons < 1 || swords < 1) {
            subTicks++;
            if (subTicks == 20 && !zanRetrySent) {
                zanRetrySent = true;
                if (diamonds < 1) {
                    sendCommand(client, "give " + user + " minecraft:diamond 4");
                }
                if (irons < 1) {
                    sendCommand(client, "give " + user + " minecraft:iron_ingot 8");
                }
                if (swords < 1) {
                    sendCommand(client, "fuguenchant give diamond_sword sharpness 500 " + user);
                }
            }
            if (subTicks > 55) {
                throw new IllegalStateException(
                        "Zan prep items missing (diamonds="
                                + diamonds
                                + ", irons="
                                + irons
                                + ", swords="
                                + swords
                                + ")");
            }
            return;
        }
        sendCommand(client, "shop");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.ZAN_OPEN_WAIT;
    }

    private void tickZanOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof TraderShopScreen shopScreen)) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "shop");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("TraderShopScreen did not reopen for Zan");
            }
            return;
        }
        shopScreen.openTraderForTest("blackmarket");
        zanSellTabRequested = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.ZAN_SELL_WAIT;
    }

    private void tickZanSellWait(Minecraft client) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        if (!"blackmarket".equals(snap.traderId())) {
            subTicks++;
            if (subTicks == 20) {
                shopScreen.openTraderForTest("blackmarket");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Zan trader did not open");
            }
            return;
        }
        if (!"SELL".equals(snap.view())) {
            if (!zanSellTabRequested) {
                shopScreen.clickTabForTest("SELL");
                zanSellTabRequested = true;
            }
            subTicks++;
            if (subTicks == 20) {
                shopScreen.clickTabForTest("SELL");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Zan SELL tab did not open");
            }
            return;
        }
        int swordIdx = findSellIndex(snap.sellItems(), "DIAMOND_SWORD");
        if (swordIdx < 0) {
            subTicks++;
            if (subTicks == 15) {
                shopScreen.clickTabForTest("SELL");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("Enchanted diamond_sword missing in Zan SELL view");
            }
            return;
        }
        shopScreen.setPreviewYawForTest(22.0f);
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(swordIdx);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.ZAN_SELL_SHOT;
    }

    private void tickZanSellShot(Minecraft client, long now) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        int swordIdx = findSellIndex(snap.sellItems(), "DIAMOND_SWORD");
        if (swordIdx < 0) {
            throw new IllegalStateException("Enchanted diamond_sword disappeared before screenshot");
        }
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(swordIdx);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-shop-ui-zan-blackmarket-sell.png");
        SellEntry sword = snap.sellItems().get(swordIdx);
        recordPass(
                "shop_ui_zan_blackmarket_sell",
                "swordPrice=" + sword.unitSellMinor() + " enchantBonus=" + sword.enchantBonusMinor(),
                now);
        shopScreen.openTraderForTest("potion");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.LILA_BUY_WAIT;
    }

    private void tickLilaBuyWait(Minecraft client) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        if (!"potion".equals(snap.traderId())
                || !"BUY".equals(snap.view())
                || snap.buyItems().isEmpty()) {
            subTicks++;
            if (subTicks == 20) {
                shopScreen.openTraderForTest("potion");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Lila potion BUY view did not load");
            }
            return;
        }
        int potionIdx = findBuyIndex(snap.buyItems(), EXTREME_POTION_KEYWORDS);
        if (potionIdx < 0) {
            potionIdx = 0;
        }
        extremePotionName = snap.buyItems().get(potionIdx).displayName();
        shopScreen.setPreviewYawForTest(22.0f);
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(potionIdx);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.LILA_BUY_SHOT;
    }

    private void tickLilaBuyShot(Minecraft client, long now) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        int potionIdx = findBuyIndex(snap.buyItems(), EXTREME_POTION_KEYWORDS);
        if (potionIdx < 0) {
            potionIdx = 0;
        }
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(potionIdx);
        clearVanillaToasts(client);
        captureScreenshot(client, "04-shop-ui-lila-potion-extreme.png");
        recordPass(
                "shop_ui_lila_potion_extreme",
                "potion=" + extremePotionName + " items=" + snap.buyItems().size(),
                now);
        shopScreen.openHubForTest();
        subTicks = 0;
        tickWait = 2;
        phase = Phase.HUB_WAIT;
    }

    private void tickHubWait(Minecraft client) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        if (!"HUB".equals(snap.view()) || snap.traders().size() < 9) {
            subTicks++;
            if (subTicks == 20) {
                shopScreen.openHubForTest();
            }
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "HUB view did not load 9 traders (view=" + snap.view() + ", count=" + snap.traders().size() + ")");
            }
            return;
        }
        int generalIdx = findHubIndex(snap.traders(), "general");
        if (generalIdx < 0) {
            generalIdx = 0;
        }
        shopScreen.setPreviewYawForTest(22.0f);
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(generalIdx);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.HUB_SHOT;
    }

    private void tickHubShot(Minecraft client, long now) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        int generalIdx = findHubIndex(snap.traders(), "general");
        if (generalIdx < 0) {
            generalIdx = 0;
        }
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(generalIdx);
        clearVanillaToasts(client);
        captureScreenshot(client, "05-shop-ui-hub-9traders.png");
        recordPass(
                "shop_ui_hub_9traders",
                "traders=" + snap.traders().size(),
                now);

        shopScreen.openTraderForTest("weapons");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.GARUDO_BUY_WAIT;
    }

    private void tickGarudoBuyWait(Minecraft client) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        if (!"weapons".equals(snap.traderId())
                || !"BUY".equals(snap.view())
                || snap.buyItems().isEmpty()) {
            subTicks++;
            if (subTicks == 20) {
                shopScreen.openTraderForTest("weapons");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Garudo weapons BUY view did not load");
            }
            return;
        }
        shopScreen.setPreviewYawForTest(22.0f);
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(0);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GARUDO_BUY_SHOT;
    }

    private void tickGarudoBuyShot(Minecraft client, long now) {
        TraderShopScreen shopScreen = requireShopScreen(client);
        ShopSnapshot snap = ShopClientState.get().snapshot();
        shopScreen.finishTypewriterForTest();
        shopScreen.hoverCardIndexForTest(0);
        clearVanillaToasts(client);
        captureScreenshot(client, "07-shop-ui-garudo-weapons.png");
        recordPass(
                "shop_ui_garudo_weapons",
                "trader=" + snap.traderId() + " items=" + snap.buyItems().size(),
                now);

        closeCurrentScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        sendCommand(client, "gamemode survival " + user);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
        }
        purgeStep = 0;
        purgeAttempts = 0;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WORLD_PURGE_EXISTING;
    }

    private void tickWorldPurgeExisting(Minecraft client) {
        if (!tickPurgeArenaVillagers(client, "world_purge_existing")) {
            return;
        }
        List<Villager> remaining = findArenaVillagers(client);
        if (!remaining.isEmpty()) {
            throw new IllegalStateException(
                    "Arena villagers still present before spawn: " + remaining.size());
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WORLD_SPAWN_HEROES;
    }

    private void tickWorldSpawnHeroes(Minecraft client) {
        for (TraderSpawn trader : HERO_TRADERS) {
            sendCommand(
                    client,
                    String.format(
                            Locale.ROOT,
                            "fuguvillager spawn %s world %.2f 150 %.2f",
                            trader.id(),
                            trader.x(),
                            trader.z()));
        }
        sendCommand(client, "tp " + user + " 10000.5 150 9998.6 0 4");
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WORLD_FACE_PLAYERS;
    }

    private void tickWorldFacePlayers(Minecraft client) {
        sendCommand(
                client,
                "execute in minecraft:overworld positioned 10000.5 151 9998.6 as @e[type=minecraft:villager,distance=..30] at @s run tp @s ~ ~ ~ facing 10000.5 151.3 9998.6");
        subTicks = 0;
        tickWait = 50;
        phase = Phase.WORLD_WAIT_RENDER;
    }

    private void tickWorldWaitRender(Minecraft client) {
        villagersVisible = findArenaVillagers(client).size();
        if (villagersVisible > HERO_TRADERS.size()) {
            throw new IllegalStateException(
                    "Duplicate hero traders in arena world: expected="
                            + HERO_TRADERS.size()
                            + ", found="
                            + villagersVisible);
        }
        if (villagersVisible < HERO_TRADERS.size()) {
            subTicks++;
            if (subTicks > 25) {
                throw new IllegalStateException(
                        "Expected "
                                + HERO_TRADERS.size()
                                + " hero traders in arena world, found="
                                + villagersVisible);
            }
            return;
        }
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.WORLD_SHOT;
    }

    private void tickWorldShot(Minecraft client, long now) {
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "06-world-3-redesigned-traders.png");
        recordPass("world_3_redesigned_traders", "villagers=" + villagersVisible, now);
        purgeStep = 0;
        purgeAttempts = 0;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WORLD6_PURGE_HEROES;
    }

    private void tickWorld6PurgeHeroes(Minecraft client) {
        if (!tickPurgeArenaVillagers(client, "world6_purge_heroes")) {
            return;
        }
        List<Villager> remaining = findArenaVillagers(client);
        if (!remaining.isEmpty()) {
            throw new IllegalStateException(
                    "Hero villagers still present before Phase 2 spawn: " + remaining.size());
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WORLD6_SPAWN_NEW;
    }

    private void tickWorld6SpawnNew(Minecraft client) {
        for (TraderSpawn trader : PHASE2_TRADERS) {
            sendCommand(
                    client,
                    String.format(
                            Locale.ROOT,
                            "fuguvillager spawn %s world %.2f 150 %.2f",
                            trader.id(),
                            trader.x(),
                            trader.z()));
        }
        sendCommand(client, "tp " + user + " 10000.5 150 9997.4 0 4");
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WORLD6_FACE_PLAYERS;
    }

    private void tickWorld6FacePlayers(Minecraft client) {
        sendCommand(
                client,
                "execute in minecraft:overworld positioned 10000.5 151 9997.4 as @e[type=minecraft:villager,distance=..30] at @s run tp @s ~ ~ ~ facing 10000.5 151.3 9997.4");
        subTicks = 0;
        tickWait = 55;
        phase = Phase.WORLD6_WAIT_RENDER;
    }

    private void tickWorld6WaitRender(Minecraft client) {
        villagersVisible = findArenaVillagers(client).size();
        if (villagersVisible > PHASE2_TRADERS.size()) {
            throw new IllegalStateException(
                    "Duplicate Phase 2 traders in arena world: expected="
                            + PHASE2_TRADERS.size()
                            + ", found="
                            + villagersVisible);
        }
        if (villagersVisible < PHASE2_TRADERS.size()) {
            subTicks++;
            if (subTicks > 25) {
                throw new IllegalStateException(
                        "Expected "
                                + PHASE2_TRADERS.size()
                                + " Phase 2 traders in arena world, found="
                                + villagersVisible);
            }
            return;
        }
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.WORLD6_SHOT;
    }

    private void tickWorld6Shot(Minecraft client, long now) {
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "08-world-6-new-redesigned-traders.png");
        recordPass("world_6_new_redesigned_traders", "villagers=" + villagersVisible, now);
        purgeStep = 0;
        purgeAttempts = 0;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        if (!tickPurgeArenaVillagers(client, "cleanup")) {
            return;
        }
        List<Villager> remaining = findArenaVillagers(client);
        if (!remaining.isEmpty()) {
            throw new IllegalStateException(
                    "Arena villagers remained after cleanup: " + remaining.size());
        }
        sendCommand(client, "fuguvillager hagglereset " + user);
        sendCommand(client, "clear " + user);
        sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(0);
        }
        tickWait = 5;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "arena villagers removed, haggle reset, and hotbar.0 restored", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private TraderShopScreen requireShopScreen(Minecraft client) {
        if (client.gui.screen() instanceof TraderShopScreen shopScreen) {
            return shopScreen;
        }
        throw new IllegalStateException(
                "Expected TraderShopScreen at phase="
                        + phase
                        + ", actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private static int findBuyIndex(List<BuyEntry> items, List<String> keywords) {
        for (String kw : keywords) {
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).displayName().contains(kw)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findSellIndex(List<SellEntry> items, String materialNeedle) {
        String needle = materialNeedle.toUpperCase(Locale.ROOT);
        for (int i = 0; i < items.size(); i++) {
            String mat = items.get(i).material().toUpperCase(Locale.ROOT);
            if (mat.contains(needle)) {
                return i;
            }
        }
        return -1;
    }

    private static int findHubIndex(List<TraderCard> traders, String id) {
        for (int i = 0; i < traders.size(); i++) {
            if (id.equalsIgnoreCase(traders.get(i).id())) {
                return i;
            }
        }
        return -1;
    }

    private static int countInventoryItem(LocalPlayer player, Item item) {
        if (player == null) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private boolean tickPurgeArenaVillagers(Minecraft client, String stageLabel) {
        List<Villager> villagers = findArenaVillagers(client);
        if (villagers.isEmpty()) {
            return true;
        }
        if (purgeAttempts >= MAX_PURGE_ATTEMPTS) {
            throw new IllegalStateException(
                    "Failed to remove all arena villagers during "
                            + stageLabel
                            + " after "
                            + purgeAttempts
                            + " attempts (remaining="
                            + villagers.size()
                            + ")");
        }
        if (purgeStep == 0) {
            Villager target = villagers.get(purgeAttempts % villagers.size());
            double px = target.getX();
            double py = target.getY();
            double pz = target.getZ() - 1.5;
            sendCommand(
                    client,
                    String.format(
                            Locale.ROOT,
                            "tp %s %.2f %.2f %.2f 0 20",
                            user,
                            px,
                            py,
                            pz));
            purgeStep = 1;
            tickWait = 5;
            return false;
        }
        sendCommand(client, "fuguvillager remove");
        purgeAttempts++;
        purgeStep = 0;
        tickWait = 4;
        return false;
    }

    private static List<Villager> findArenaVillagers(Minecraft client) {
        if (client.level == null) {
            return List.of();
        }
        return client.level.getEntitiesOfClass(
                Villager.class, ARENA_VILLAGER_BOX, v -> !v.isRemoved());
    }

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            try {
                active.onClose();
            } catch (Throwable ignored) {
                // fall through
            }
            if (client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
        }
    }

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg =
                t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        bestEffortCleanup(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT),
                        "FAIL",
                        msg,
                        Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 3;
    }

    private void bestEffortCleanup(Minecraft client) {
        if (client == null || client.getConnection() == null) {
            return;
        }
        try {
            if (!client.getConnection().getConnection().isConnected()) {
                return;
            }
            closeCurrentScreen(client);
            client.getConnection()
                    .sendCommand(
                            "execute in minecraft:overworld positioned 10000 150 10002 run kill @e[type=minecraft:villager,distance=..35]");
            client.getConnection().sendCommand("fuguvillager hagglereset " + user);
            client.getConnection().sendCommand("clear " + user);
            client.getConnection()
                    .sendCommand("item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
        } catch (Throwable ignored) {
            // best-effort cleanup
        }
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection().disconnect(Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
            // best-effort disconnect
        }
        client.stop();
    }

    private void recordPass(String name, String detail, long now) {
        stepResults.add(new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        Path dir = resolveOutDir(client);
        Path outPath = dir.resolve(fileName);
        screenshotInFlight.set(true);
        Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(),
                img -> {
                    try (NativeImage nativeImage = img) {
                        Files.createDirectories(outPath.getParent());
                        nativeImage.writeToFile(outPath);
                        long size = Files.size(outPath);
                        screenshots.add(
                                new ScreenshotRecord(
                                        fileName, outPath.toAbsolutePath().toString(), size));
                    } catch (Throwable t) {
                        screenshotError.compareAndSet(null, t);
                    } finally {
                        screenshotInFlight.set(false);
                    }
                });
    }

    private Path resolveOutDir(Minecraft client) {
        if (outDirRaw != null && !outDirRaw.isBlank()) {
            return Path.of(outDirRaw);
        }
        if (client != null && client.gameDirectory != null) {
            return client.gameDirectory.toPath().resolve("bot-report");
        }
        return Path.of("bot-report");
    }

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ")
                .append(error == null ? "null" : "\"" + escapeJson(error) + "\"")
                .append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"haggleDiscountBps\": ").append(haggleDiscountBpsObserved).append(",\n");
        sb.append("    \"extremePotionName\": \"").append(escapeJson(extremePotionName)).append("\",\n");
        sb.append("    \"villagersVisible\": ").append(villagersVisible).append("\n");
        sb.append("  },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"")
                    .append(escapeJson(step.name()))
                    .append("\", \"status\": \"")
                    .append(escapeJson(step.status()))
                    .append("\", \"detail\": \"")
                    .append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ")
                    .append(step.durationMs())
                    .append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"")
                    .append(escapeJson(shot.name()))
                    .append("\", \"path\": \"")
                    .append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ")
                    .append(shot.bytes())
                    .append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ")
                        || label.contains("拒否")
                        || label.contains("no")
                        || label.contains("decline")
                        || label.contains("キャンセル")
                        || label.contains("cancel")) {
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                    tickWait = Math.max(tickWait, 2);
                    return true;
                }
            }
        }
        active.onClose();
        if (client.gui.screen() == active) {
            client.gui.setScreen(null);
        }
        tickWait = Math.max(tickWait, 2);
        return true;
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null
                && client.gui != null
                && client.gui.hud != null
                && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
