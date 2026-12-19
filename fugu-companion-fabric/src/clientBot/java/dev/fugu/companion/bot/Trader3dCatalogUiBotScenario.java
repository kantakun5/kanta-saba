package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.DummyShop;
import dev.fugu.companion.client.cooking.CookingClientState;
import dev.fugu.companion.client.cooking.CookingSnapshot;
import dev.fugu.companion.client.fishing.FishingClientState;
import dev.fugu.companion.client.fishing.FishingSnapshot;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.market.MarketSnapshot;
import dev.fugu.companion.client.shop.ShopClientState;
import dev.fugu.companion.client.shop.ShopSnapshot;
import dev.fugu.companion.client.shop.ShopSnapshot.BuyEntry;
import dev.fugu.companion.fabric.client.CombatMenuScreen;
import dev.fugu.companion.fabric.client.MarketTerminalScreen;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.TraderShopScreen;
import dev.fugu.companion.fabric.client.cooking.FuguCookingScreen;
import dev.fugu.companion.fabric.client.fishing.FishingTerminalScreen;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-238 real-client OpenGL scenario ({@code b238-trader-ui}): trader 3D catalog equipment rows
 * under the strict v2 contract, the Fishing shop tab, the Cooking shop tab, the Market
 * fifth「ボード」tab, and the combat training-dummy shop row. Runs under {@code
 * real-client-test.ps1 -NoAutoOp -RequireCompanion}: this bot never requires OP; preparation
 * (trader unlock state, balances) is done server-side via RCON. Assertions accept both locked
 * and unlocked initial states and record the observed reject reasons as metrics. Gate 3 (P1-3 /
 * P2-6): a locked {@code blocks} hub card is accepted, recorded and screenshotted without
 * waiting for a buy view; when a trader is unlocked its rows must carry usable quotes ({@code
 * quotedRows > 0}); the single scenario captures at least six screenshots.
 */
public final class Trader3dCatalogUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 200_000L;

    private enum Phase {
        JOIN_AND_PREPARE,
        SHOP_OPEN_WAIT,
        SHOP_HUB_SHOT,
        SHOP_BLOCKS_WAIT,
        SHOP_BLOCKS_SHOT,
        SHOP_BLOCKS_LOCKED_WAIT,
        SHOP_BLOCKS_LOCKED_SHOT,
        FISHING_OPEN_WAIT,
        FISHING_SHOP_WAIT,
        FISHING_SHOT,
        COOKING_OPEN_WAIT,
        COOKING_SHOP_WAIT,
        COOKING_SHOT,
        MARKET_OPEN_WAIT,
        BOARD_WAIT,
        BOARD_SHOT,
        COMBAT_STATE_WAIT,
        COMBAT_SHOT,
        CLEANUP,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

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
    private int failFlushTicks = -1;

    private boolean lifeModeSent;
    private boolean shopBlocksUnlocked;
    private String shopBlocksState = "";
    private int shopEquipmentContractVersion;
    private int shopEquipmentRows;
    private int shopEquipmentQuotedRows;
    private String shopFirstRejectReason = "";
    private int fishingEquipmentContractVersion;
    private int fishingEquipmentRows;
    private int fishingEquipmentQuotedRows;
    private boolean fishingEquipmentUnlocked;
    private String fishingFirstRejectReason = "";
    private int cookingEquipmentContractVersion;
    private int cookingEquipmentRows;
    private int cookingEquipmentQuotedRows;
    private boolean cookingEquipmentUnlocked;
    private String cookingFirstRejectReason = "";
    private int boardEquipmentContractVersion;
    private int boardRows;
    private int boardQuotedRows;
    private String boardFirstRejectReason = "";
    private boolean boardTabButtonFound;
    private int combatEquipmentContractVersion;
    private long combatDummyPriceMinor;
    private boolean combatDummyUnlocked;
    private boolean combatDummyQuoted;
    private String combatDummyRejectReason = "";

    public Trader3dCatalogUiBotScenario(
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
                throw new IllegalStateException("Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"b238-trader-ui".equals(scenario)) {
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
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client);
            case SHOP_OPEN_WAIT -> tickShopOpenWait(client);
            case SHOP_HUB_SHOT -> tickShopHubShot(client, now);
            case SHOP_BLOCKS_WAIT -> tickShopBlocksWait(client);
            case SHOP_BLOCKS_SHOT -> tickShopBlocksShot(client, now);
            case SHOP_BLOCKS_LOCKED_WAIT -> tickShopBlocksLockedWait(client);
            case SHOP_BLOCKS_LOCKED_SHOT -> tickShopBlocksLockedShot(client, now);
            case FISHING_OPEN_WAIT -> tickFishingOpenWait(client);
            case FISHING_SHOP_WAIT -> tickFishingShopWait(client);
            case FISHING_SHOT -> tickFishingShot(client, now);
            case COOKING_OPEN_WAIT -> tickCookingOpenWait(client);
            case COOKING_SHOP_WAIT -> tickCookingShopWait(client);
            case COOKING_SHOT -> tickCookingShot(client, now);
            case MARKET_OPEN_WAIT -> tickMarketOpenWait(client);
            case BOARD_WAIT -> tickBoardWait(client);
            case BOARD_SHOT -> tickBoardShot(client, now);
            case COMBAT_STATE_WAIT -> tickCombatStateWait(client);
            case COMBAT_SHOT -> tickCombatShot(client, now);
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
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "shop");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SHOP_OPEN_WAIT;
    }

    private void tickShopOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof TraderShopScreen) || !ShopClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "shop");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("TraderShopScreen did not open after /shop");
            }
            return;
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SHOP_HUB_SHOT;
    }

    private void tickShopHubShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof TraderShopScreen screen)) {
            throw new IllegalStateException("TraderShopScreen closed before hub screenshot");
        }
        ShopSnapshot hubSnap = ShopClientState.get().snapshot();
        ShopSnapshot.TraderCard blocksCard = null;
        for (ShopSnapshot.TraderCard card : hubSnap.traders()) {
            if ("blocks".equals(card.id())) {
                blocksCard = card;
                break;
            }
        }
        if (blocksCard == null) {
            throw new IllegalStateException(
                    "HUB snapshot has no blocks trader card (traders=" + hubSnap.traders().size() + ")");
        }
        // Gate 3 (P1-3): decide locked vs unlocked from the HUB card itself. A locked initial
        // state must not wait 80 ticks for a blocks buy view that will never load.
        shopBlocksUnlocked = blocksCard.unlocked();
        shopBlocksState = blocksCard.unlocked() ? "UNLOCKED" : "LOCKED";
        captureScreenshot(client, "01-b238-shop-hub.png");
        recordPass(
                "b238_shop_hub",
                "traders=" + hubSnap.traders().size() + " blocksState=" + shopBlocksState,
                now);
        screen.openTraderForTest("blocks");
        subTicks = 0;
        tickWait = 2;
        phase = shopBlocksUnlocked ? Phase.SHOP_BLOCKS_WAIT : Phase.SHOP_BLOCKS_LOCKED_WAIT;
    }

    private void tickShopBlocksWait(Minecraft client) {
        ShopSnapshot snap = ShopClientState.get().snapshot();
        boolean ready =
                !(client.gui.screen() instanceof TraderShopScreen)
                        ? false
                        : "blocks".equals(snap.traderId())
                                && !snap.buyItems().isEmpty()
                                && snap.buyItems().stream().anyMatch(BuyEntry::equipment);
        if (!ready) {
            subTicks++;
            if (subTicks == 20 || subTicks == 40) {
                if (client.gui.screen() instanceof TraderShopScreen screen) {
                    screen.openTraderForTest("blocks");
                }
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Shop blocks view with equipment rows did not load (traderId="
                                + snap.traderId()
                                + ", buyItems="
                                + snap.buyItems().size()
                                + ")");
            }
            return;
        }
        shopEquipmentContractVersion = snap.equipmentContractVersion();
        shopEquipmentRows = 0;
        shopEquipmentQuotedRows = 0;
        shopFirstRejectReason = "";
        for (BuyEntry entry : snap.buyItems()) {
            if (!entry.equipment()) {
                continue;
            }
            shopEquipmentRows++;
            if (entry.hasUsableEquipmentQuote(snap.equipmentContractVersion())) {
                shopEquipmentQuotedRows++;
            }
            if (shopFirstRejectReason.isEmpty()) {
                var reject = entry.resolveEquipmentRejectReason(snap.equipmentContractVersion());
                shopFirstRejectReason = reject == null ? "" : reject.name();
            }
        }
        if (shopEquipmentContractVersion != 2) {
            throw new IllegalStateException(
                    "Expected strict equipmentContractVersion=2, actual=" + shopEquipmentContractVersion);
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SHOP_BLOCKS_SHOT;
    }

    private void tickShopBlocksShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof TraderShopScreen)) {
            throw new IllegalStateException("TraderShopScreen closed before blocks screenshot");
        }
        captureScreenshot(client, "02-b238-shop-blocks-equipment.png");
        recordPass(
                "b238_shop_blocks_equipment",
                "equipmentRows=" + shopEquipmentRows + " quotedRows=" + shopEquipmentQuotedRows
                        + " firstReject=" + shopFirstRejectReason,
                now);
        if (shopEquipmentContractVersion != 2) {
            throw new IllegalStateException(
                    "Expected strict equipmentContractVersion=2, actual=" + shopEquipmentContractVersion);
        }
        // Gate 3 (P2-6): in the unlocked state quotedRows > 0 is part of the pass condition.
        if (shopBlocksUnlocked && shopEquipmentQuotedRows <= 0) {
            throw new IllegalStateException(
                    "blocks trader is unlocked but no equipment row carries a usable quote (quotedRows="
                            + shopEquipmentQuotedRows
                            + ", firstReject="
                            + shopFirstRejectReason
                            + ")");
        }
        closeCurrentScreen(client);
        sendCommand(client, "fish");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.FISHING_OPEN_WAIT;
    }

    /**
     * Gate 3 (P1-3): locked initial state. Records whatever the blocks open attempt produced
     * (hub or a locked buy view) and screenshots it, then continues instead of timing out.
     */
    private void tickShopBlocksLockedWait(Minecraft client) {
        ShopSnapshot snap = ShopClientState.get().snapshot();
        if ("blocks".equals(snap.traderId())) {
            shopEquipmentContractVersion = snap.equipmentContractVersion();
            shopEquipmentRows = 0;
            shopEquipmentQuotedRows = 0;
            shopFirstRejectReason = "";
            for (BuyEntry entry : snap.buyItems()) {
                if (!entry.equipment()) {
                    continue;
                }
                shopEquipmentRows++;
                if (entry.hasUsableEquipmentQuote(snap.equipmentContractVersion())) {
                    shopEquipmentQuotedRows++;
                }
                if (shopFirstRejectReason.isEmpty()) {
                    var reject = entry.resolveEquipmentRejectReason(snap.equipmentContractVersion());
                    shopFirstRejectReason = reject == null ? "" : reject.name();
                }
            }
            subTicks = 0;
            tickWait = 4;
            phase = Phase.SHOP_BLOCKS_LOCKED_SHOT;
            return;
        }
        subTicks++;
        if (subTicks == 10 || subTicks == 20) {
            if (client.gui.screen() instanceof TraderShopScreen screen) {
                screen.openTraderForTest("blocks");
            }
        }
        if (subTicks > 30) {
            subTicks = 0;
            tickWait = 4;
            phase = Phase.SHOP_BLOCKS_LOCKED_SHOT;
        }
    }

    private void tickShopBlocksLockedShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof TraderShopScreen)) {
            throw new IllegalStateException("TraderShopScreen closed before locked-blocks screenshot");
        }
        ShopSnapshot snap = ShopClientState.get().snapshot();
        captureScreenshot(client, "02-b238-shop-blocks-locked.png");
        recordPass(
                "b238_shop_blocks_locked_accepted",
                "blocksState=LOCKED cardUnlocked=false view="
                        + snap.view()
                        + " traderId="
                        + snap.traderId()
                        + " equipmentRows="
                        + shopEquipmentRows
                        + " quotedRows="
                        + shopEquipmentQuotedRows
                        + " firstReject="
                        + shopFirstRejectReason,
                now);
        closeCurrentScreen(client);
        sendCommand(client, "fish");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.FISHING_OPEN_WAIT;
    }

    private void tickFishingOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof FishingTerminalScreen) || !FishingClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "fish");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("FishingTerminalScreen did not open after /fish");
            }
            return;
        }
        FishingSnapshot snap = FishingClientState.get().snapshot();
        if (!FishingSnapshot.TAB_SHOP.equals(snap.tab())) {
            clickFishingTabButton(client, "お店");
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.FISHING_SHOP_WAIT;
    }

    private void tickFishingShopWait(Minecraft client) {
        if (!(client.gui.screen() instanceof FishingTerminalScreen)) {
            throw new IllegalStateException("FishingTerminalScreen closed before shop tab");
        }
        FishingSnapshot snap = FishingClientState.get().snapshot();
        int equipmentRows = 0;
        int quotedRows = 0;
        boolean anyUnlocked = false;
        String firstReject = "";
        for (FishingSnapshot.ShopItemEntry entry : snap.shopItems()) {
            if (!entry.equipment()) {
                continue;
            }
            equipmentRows++;
            anyUnlocked |= entry.unlocked();
            if (entry.hasUsableEquipmentQuote(snap.equipmentContractVersion())) {
                quotedRows++;
            }
            if (firstReject.isEmpty()) {
                var reject = entry.resolveEquipmentRejectReason(snap.equipmentContractVersion());
                firstReject = reject == null ? "" : reject.name();
            }
        }
        if (!FishingSnapshot.TAB_SHOP.equals(snap.tab()) || equipmentRows <= 0) {
            subTicks++;
            if (subTicks == 15 || subTicks == 35) {
                clickFishingTabButton(client, "お店");
            }
            if (subTicks > 70) {
                throw new IllegalStateException(
                        "Fishing SHOP tab with equipment rows did not load (tab="
                                + snap.tab()
                                + ", shopItems="
                                + snap.shopItems().size()
                                + ", equipmentRows="
                                + equipmentRows
                                + ")");
            }
            return;
        }
        fishingEquipmentContractVersion = snap.equipmentContractVersion();
        fishingEquipmentRows = equipmentRows;
        fishingEquipmentQuotedRows = quotedRows;
        fishingEquipmentUnlocked = anyUnlocked;
        fishingFirstRejectReason = firstReject;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.FISHING_SHOT;
    }

    private void tickFishingShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof FishingTerminalScreen)) {
            throw new IllegalStateException("FishingTerminalScreen closed before screenshot");
        }
        captureScreenshot(client, "03-b238-fishing-shop-equipment.png");
        recordPass(
                "b238_fishing_shop_equipment",
                "equipmentRows=" + fishingEquipmentRows + " quotedRows=" + fishingEquipmentQuotedRows
                        + " unlocked=" + fishingEquipmentUnlocked
                        + " firstReject=" + fishingFirstRejectReason,
                now);
        if (fishingEquipmentContractVersion != 2) {
            throw new IllegalStateException(
                    "Expected strict equipmentContractVersion=2, actual=" + fishingEquipmentContractVersion);
        }
        if (fishingEquipmentUnlocked && fishingEquipmentQuotedRows <= 0) {
            throw new IllegalStateException(
                    "Fishing equipment rows are unlocked but carry no usable quote (quotedRows="
                            + fishingEquipmentQuotedRows
                            + ", firstReject="
                            + fishingFirstRejectReason
                            + ")");
        }
        closeCurrentScreen(client);
        sendCommand(client, "cook");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.COOKING_OPEN_WAIT;
    }

    private void tickCookingOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguCookingScreen screen) || !CookingClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "cook");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("FuguCookingScreen did not open after /cook");
            }
            return;
        }
        screen.selectTabForTest(CookingSnapshot.TAB_SHOP);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.COOKING_SHOP_WAIT;
    }

    private void tickCookingShopWait(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguCookingScreen screen)) {
            throw new IllegalStateException("FuguCookingScreen closed before shop tab");
        }
        CookingSnapshot snap = CookingClientState.get().snapshot();
        int equipmentRows = 0;
        int quotedRows = 0;
        boolean anyUnlocked = snap.shop().foodTraderUnlocked();
        String firstReject = "";
        for (CookingSnapshot.ShopItem entry : snap.shop().items()) {
            if (!entry.equipment()) {
                continue;
            }
            equipmentRows++;
            anyUnlocked |= entry.unlocked();
            if (entry.hasUsableEquipmentQuote(snap.equipmentContractVersion())) {
                quotedRows++;
            }
            if (firstReject.isEmpty()) {
                var reject = entry.resolveEquipmentRejectReason(snap.equipmentContractVersion());
                firstReject = reject == null ? "" : reject.name();
            }
        }
        boolean ready =
                CookingSnapshot.TAB_SHOP.equals(screen.activeTab())
                        && CookingSnapshot.TAB_SHOP.equals(snap.tab())
                        && equipmentRows > 0;
        if (!ready) {
            subTicks++;
            if (subTicks == 15 || subTicks == 35) {
                screen.selectTabForTest(CookingSnapshot.TAB_SHOP);
            }
            if (subTicks > 70) {
                throw new IllegalStateException(
                        "Cooking SHOP tab with equipment rows did not load (tab="
                                + snap.tab()
                                + ", items="
                                + snap.shop().items().size()
                                + ", equipmentRows="
                                + equipmentRows
                                + ")");
            }
            return;
        }
        cookingEquipmentContractVersion = snap.equipmentContractVersion();
        cookingEquipmentRows = equipmentRows;
        cookingEquipmentQuotedRows = quotedRows;
        cookingEquipmentUnlocked = anyUnlocked;
        cookingFirstRejectReason = firstReject;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.COOKING_SHOT;
    }

    private void tickCookingShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof FuguCookingScreen)) {
            throw new IllegalStateException("FuguCookingScreen closed before screenshot");
        }
        captureScreenshot(client, "04-b238-cooking-shop-equipment.png");
        recordPass(
                "b238_cooking_shop_equipment",
                "equipmentRows=" + cookingEquipmentRows + " quotedRows=" + cookingEquipmentQuotedRows
                        + " unlocked=" + cookingEquipmentUnlocked
                        + " firstReject=" + cookingFirstRejectReason,
                now);
        if (cookingEquipmentContractVersion != 2) {
            throw new IllegalStateException(
                    "Expected strict equipmentContractVersion=2, actual=" + cookingEquipmentContractVersion);
        }
        if (cookingEquipmentUnlocked && cookingEquipmentQuotedRows <= 0) {
            throw new IllegalStateException(
                    "Cooking equipment rows are unlocked but carry no usable quote (quotedRows="
                            + cookingEquipmentQuotedRows
                            + ", firstReject="
                            + cookingFirstRejectReason
                            + ")");
        }
        closeCurrentScreen(client);
        sendCommand(client, "kabu");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MARKET_OPEN_WAIT;
    }

    private static void clickFishingTabButton(Minecraft client, String tabLabel) {
        if (!(client.gui.screen() instanceof FishingTerminalScreen screen)) {
            return;
        }
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof McCreativeTabButton btn
                    && tabLabel.equals(btn.getMessage().getString().trim())) {
                double cx = btn.getX() + btn.getWidth() * 0.5;
                double cy = btn.getHeight() * 0.5 + btn.getY();
                btn.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                return;
            }
        }
        throw new IllegalStateException("Could not find fishing tab button: " + tabLabel);
    }

    private void tickMarketOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof MarketTerminalScreen) || !MarketClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "kabu");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("MarketTerminalScreen did not open after /kabu");
            }
            return;
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.BOARD_WAIT;
    }

    private void tickBoardWait(Minecraft client) {
        if (!(client.gui.screen() instanceof MarketTerminalScreen screen)) {
            throw new IllegalStateException("MarketTerminalScreen closed before board tab");
        }
        MarketSnapshot snap = MarketClientState.get().snapshot();
        if (!MarketSnapshot.TAB_BOARD.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 1 || subTicks == 20 || subTicks == 40) {
                screen.switchTabForTest(MarketSnapshot.TAB_BOARD);
            }
            if (subTicks > 80) {
                throw new IllegalStateException("BOARD tab did not open (tab=" + snap.tab() + ")");
            }
            return;
        }
        if (snap.boardCatalog().isEmpty()) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("BOARD tab has no boardCatalog rows");
            }
            return;
        }
        boardEquipmentContractVersion = snap.equipmentContractVersion();
        boardRows = snap.boardCatalog().size();
        boardQuotedRows = 0;
        boardFirstRejectReason = "";
        for (var row : snap.boardCatalog()) {
            if (row.hasUsableEquipmentQuote(snap.equipmentContractVersion())) {
                boardQuotedRows++;
            }
            if (boardFirstRejectReason.isEmpty()) {
                var reject = row.resolveRejectReason(snap.equipmentContractVersion());
                boardFirstRejectReason = reject == null ? "" : reject.name();
            }
        }
        boardTabButtonFound = hasBoardTabButton(screen);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.BOARD_SHOT;
    }

    private void tickBoardShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof MarketTerminalScreen)) {
            throw new IllegalStateException("MarketTerminalScreen closed before board screenshot");
        }
        captureScreenshot(client, "05-b238-market-board-tab.png");
        recordPass(
                "b238_market_board_tab",
                "rows=" + boardRows + " quotedRows=" + boardQuotedRows
                        + " firstReject=" + boardFirstRejectReason
                        + " tabButton=" + boardTabButtonFound,
                now);
        if (!boardTabButtonFound) {
            throw new IllegalStateException("MarketTerminalScreen missing fifth「ボード」tab button");
        }
        if (boardEquipmentContractVersion != 2) {
            throw new IllegalStateException(
                    "Expected strict equipmentContractVersion=2, actual=" + boardEquipmentContractVersion);
        }
        boolean boardUnlockedObserved =
                MarketClientState.get().snapshot().boardCatalog().stream().anyMatch(row -> row.unlocked());
        if (boardQuotedRows <= 0 && boardUnlockedObserved) {
            throw new IllegalStateException(
                    "Board rows are in the unlocked trader state but carry no usable quote (quotedRows=0, firstReject="
                            + boardFirstRejectReason
                            + ")");
        }
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.COMBAT_STATE_WAIT;
    }

    private void tickCombatStateWait(Minecraft client) {
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElse(null);
        DummyShop shop = snap == null ? null : snap.dummyShop();
        if (shop == null) {
            subTicks++;
            if (subTicks > 120) {
                throw new IllegalStateException("Combat dummyShop row never arrived in combat_state_s2c");
            }
            return;
        }
        combatEquipmentContractVersion = snap.equipmentContractVersion();
        combatDummyPriceMinor = shop.priceMinor();
        combatDummyUnlocked = shop.unlocked();
        combatDummyQuoted = shop.hasUsableEquipmentQuote(snap.equipmentContractVersion());
        var reject = shop.resolveRejectReason(snap.equipmentContractVersion());
        combatDummyRejectReason = reject == null ? "" : reject.name();
        if (!(client.gui.screen() instanceof CombatMenuScreen)) {
            client.gui.setScreen(new CombatMenuScreen(null));
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.COMBAT_SHOT;
    }

    private void tickCombatShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof CombatMenuScreen combatScreen)) {
            throw new IllegalStateException(
                    "CombatMenuScreen is not open before combat dummy screenshot (screen="
                            + client.gui.screen()
                            + ")");
        }
        boolean dummyButtonFound = false;
        for (AbstractWidget widget : Screens.getWidgets(combatScreen)) {
            if (widget instanceof Button button
                    && button.getMessage().getString().contains("訓練かかし")) {
                dummyButtonFound = true;
                break;
            }
        }
        if (!dummyButtonFound) {
            throw new IllegalStateException(
                    "CombatMenuScreen has no「訓練かかし」button before combat dummy screenshot");
        }
        captureScreenshot(client, "06-b238-combat-dummy-state.png");
        recordPass(
                "b238_combat_dummy_shop",
                "priceMinor=" + combatDummyPriceMinor + " unlocked=" + combatDummyUnlocked
                        + " quoted=" + combatDummyQuoted + " reject=" + combatDummyRejectReason,
                now);
        if (combatDummyUnlocked && !combatDummyQuoted) {
            throw new IllegalStateException(
                    "Combat dummy shop row is unlocked but carries no usable quote (reject="
                            + combatDummyRejectReason
                            + ")");
        }
        if (combatEquipmentContractVersion != 2) {
            throw new IllegalStateException(
                    "Expected strict equipmentContractVersion=2, actual=" + combatEquipmentContractVersion);
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        client.options.setCameraType(CameraType.FIRST_PERSON);
        closeCurrentScreen(client);
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
        }
        tickWait = 4;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "closed trader/market screens", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private static boolean hasBoardTabButton(MarketTerminalScreen screen) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof McCreativeTabButton btn
                    && "ボード".equals(btn.getMessage().getString().trim())) {
                return true;
            }
        }
        return false;
    }

    private static void closeCurrentScreen(Minecraft client) {
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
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
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        try {
            if (client != null) {
                closeCurrentScreen(client);
            }
        } catch (Throwable ignored) {
            // best-effort cleanup
        }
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
        sb.append("    \"shopEquipmentContractVersion\": ").append(shopEquipmentContractVersion).append(",\n");
        sb.append("    \"shopBlocksUnlocked\": ").append(shopBlocksUnlocked).append(",\n");
        sb.append("    \"shopBlocksState\": \"").append(escapeJson(shopBlocksState)).append("\",\n");
        sb.append("    \"shopEquipmentRows\": ").append(shopEquipmentRows).append(",\n");
        sb.append("    \"shopEquipmentQuotedRows\": ").append(shopEquipmentQuotedRows).append(",\n");
        sb.append("    \"shopFirstRejectReason\": \"").append(escapeJson(shopFirstRejectReason)).append("\",\n");
        sb.append("    \"fishingEquipmentContractVersion\": ").append(fishingEquipmentContractVersion).append(",\n");
        sb.append("    \"fishingEquipmentRows\": ").append(fishingEquipmentRows).append(",\n");
        sb.append("    \"fishingEquipmentQuotedRows\": ").append(fishingEquipmentQuotedRows).append(",\n");
        sb.append("    \"fishingEquipmentUnlocked\": ").append(fishingEquipmentUnlocked).append(",\n");
        sb.append("    \"fishingFirstRejectReason\": \"").append(escapeJson(fishingFirstRejectReason)).append("\",\n");
        sb.append("    \"cookingEquipmentContractVersion\": ").append(cookingEquipmentContractVersion).append(",\n");
        sb.append("    \"cookingEquipmentRows\": ").append(cookingEquipmentRows).append(",\n");
        sb.append("    \"cookingEquipmentQuotedRows\": ").append(cookingEquipmentQuotedRows).append(",\n");
        sb.append("    \"cookingEquipmentUnlocked\": ").append(cookingEquipmentUnlocked).append(",\n");
        sb.append("    \"cookingFirstRejectReason\": \"").append(escapeJson(cookingFirstRejectReason)).append("\",\n");
        sb.append("    \"boardEquipmentContractVersion\": ").append(boardEquipmentContractVersion).append(",\n");
        sb.append("    \"boardRows\": ").append(boardRows).append(",\n");
        sb.append("    \"boardQuotedRows\": ").append(boardQuotedRows).append(",\n");
        sb.append("    \"boardFirstRejectReason\": \"").append(escapeJson(boardFirstRejectReason)).append("\",\n");
        sb.append("    \"boardTabButtonFound\": ").append(boardTabButtonFound).append(",\n");
        sb.append("    \"combatEquipmentContractVersion\": ").append(combatEquipmentContractVersion).append(",\n");
        sb.append("    \"combatDummyPriceMinor\": ").append(combatDummyPriceMinor).append(",\n");
        sb.append("    \"combatDummyUnlocked\": ").append(combatDummyUnlocked).append(",\n");
        sb.append("    \"combatDummyQuoted\": ").append(combatDummyQuoted).append(",\n");
        sb.append("    \"combatDummyRejectReason\": \"").append(escapeJson(combatDummyRejectReason)).append("\"\n");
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
