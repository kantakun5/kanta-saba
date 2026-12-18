package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.fishing.FishingClientState;
import dev.fugu.companion.client.fishing.FishingSnapshot;
import dev.fugu.companion.client.fishing.FishingSnapshot.DexEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.DisplayEntry;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.fishing.FishingNetworking;
import dev.fugu.companion.fabric.client.fishing.FishingTerminalScreen;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.companion.fabric.client.hub.HubNetworking;
import dev.fugu.companion.fabric.hub.HubMenuModel;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated real-client OpenGL screenshot scenario for B-184 FuguFishing: /menu inline panel,
 * FishingTerminalScreen Stone UI v2 tabs, /fish classic 54-slot chest GUI, and in-world Aquarium
 * + Gyotaku displays.
 */
public final class FishingUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 220_000L;
    private static final int PLAYER_INV_SLOTS = 36;
    private static final int CLEAN_FRAME_TICKS = 6;

    private static final BlockPos AQUARIUM_FLOOR_POS = new BlockPos(9999, 149, 10003);
    private static final BlockPos AQUARIUM_BLOCK_POS = new BlockPos(9999, 150, 10003);
    private static final BlockPos GYOTAKU_WALL_POS = new BlockPos(10001, 151, 10005);
    private static final BlockPos GYOTAKU_BLOCK_POS = new BlockPos(10001, 151, 10004);

    private enum Phase {
        JOIN_AND_PREPARE,
        PREP_SETTLE_WAIT,
        MENU_OPEN_WAIT,
        MENU_SHOT,
        TERMINAL_FROM_MENU_WAIT,
        DEX_SHOT,
        MARKET_WAIT,
        MARKET_SHOT,
        SHOP_WAIT,
        SHOP_SHOT,
        TOURNEY_WAIT,
        TOURNEY_SHOT,
        BUY_DISPLAYS_WAIT,
        PLACE_AQUARIUM,
        PLACE_GYOTAKU,
        INSERT_DISPLAY_FISH,
        TANKS_OPEN_WAIT,
        TANKS_SHOT,
        CLASSIC_CHEST_WAIT,
        CLASSIC_CHEST_SHOT,
        WORLD_DISPLAY_POSE,
        WORLD_DISPLAY_SHOT,
        CLEAN_FRAME_WAIT,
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
    private Phase afterCleanPhase = Phase.DONE;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int cleanTicks;
    private int subTicks;
    private boolean finished;
    private boolean lifeModeSent;
    private boolean stageBuilt;
    private boolean seedSent;
    private boolean aquariumBuySent;
    private boolean gyotakuBuySent;
    private boolean aquariumPlacedAttempted;
    private boolean gyotakuPlacedAttempted;
    private int aquariumInitialCount;
    private int gyotakuInitialCount;
    private int selectFishWaitTicks;
    private int prepWaitTicks;
    private boolean packAccepted;
    private boolean packLoaded;
    private int packWaitTicks;
    private int overlayClearTicks;
    private int fishInsertStage;
    private int failFlushTicks = -1;
    private boolean pendingFailureCleanupRefresh;

    private int dexEntriesObserved;
    private int discoveredObserved;
    private int inventoryFishObserved;
    private int shopItemsObserved;
    private int displaysObserved;
    private boolean tourneyActiveObserved;
    private String selectedFishId = "";
    private final List<String> placedDisplayIds = new ArrayList<>();

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public FishingUiBotScenario(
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
                if (pendingFailureCleanupRefresh) {
                    pendingFailureCleanupRefresh = false;
                    bestEffortCleanup(client);
                }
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
            if (acceptPackConfirmIfOpen(client)) {
                return;
            }
            // Same gate as CookingUiBotScenario: only once the pack has been confirmed
            // loaded (packLoaded is set in tickJoinAndPrepare), hold every phase while a
            // loading overlay is active or the pack is (re)loading, then settle 40 ticks
            // after the overlay clears before any screenshot phase proceeds. Before
            // packLoaded this gate stays inactive, so JOIN_AND_PREPARE can still run and
            // acceptPackConfirmIfOpen above can fire before the server pack is even sent
            // (no deadlock at world entry / before the first command).
            if (packLoaded
                    && phase != Phase.CLEANUP
                    && phase != Phase.FINISH
                    && phase != Phase.DONE) {
                if (client.gui.overlay() != null || !isFishingResourcePackLoaded(client)) {
                    overlayClearTicks = 0;
                    if (phase == Phase.CLEAN_FRAME_WAIT) {
                        cleanTicks = CLEAN_FRAME_TICKS;
                    }
                    return;
                }
                if (overlayClearTicks < 40) {
                    overlayClearTicks++;
                    return;
                }
            }
            if (!"fishing-ui".equals(scenario)) {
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
            case PREP_SETTLE_WAIT -> tickPrepSettleWait(client);
            case MENU_OPEN_WAIT -> tickMenuOpenWait(client);
            case MENU_SHOT -> tickMenuShot(client, now);
            case TERMINAL_FROM_MENU_WAIT -> tickTerminalFromMenuWait(client);
            case DEX_SHOT -> tickDexShot(client, now);
            case MARKET_WAIT -> tickMarketWait(client);
            case MARKET_SHOT -> tickMarketShot(client, now);
            case SHOP_WAIT -> tickShopWait(client);
            case SHOP_SHOT -> tickShopShot(client, now);
            case TOURNEY_WAIT -> tickTourneyWait(client);
            case TOURNEY_SHOT -> tickTourneyShot(client, now);
            case BUY_DISPLAYS_WAIT -> tickBuyDisplaysWait(client);
            case PLACE_AQUARIUM -> tickPlaceAquarium(client);
            case PLACE_GYOTAKU -> tickPlaceGyotaku(client);
            case INSERT_DISPLAY_FISH -> tickInsertDisplayFish(client);
            case TANKS_OPEN_WAIT -> tickTanksOpenWait(client);
            case TANKS_SHOT -> tickTanksShot(client, now);
            case CLASSIC_CHEST_WAIT -> tickClassicChestWait(client);
            case CLASSIC_CHEST_SHOT -> tickClassicChestShot(client, now);
            case WORLD_DISPLAY_POSE -> tickWorldDisplayPose(client);
            case WORLD_DISPLAY_SHOT -> tickWorldDisplayShot(client, now);
            case CLEAN_FRAME_WAIT -> tickCleanFrameWait(client);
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
        // Wait for the server resource pack (accepted in acceptPackConfirmIfOpen) to finish
        // reloading before any screenshot: without it every friend-fish item model/texture
        // is the purple-black checker. Bounded independently of the join-prep sword wait.
        // acceptPackConfirmIfOpen runs before runTick in onEndTick, so a PackConfirm screen
        // is accepted even while the level/screen guard above holds this tick.
        if (!isFishingResourcePackLoaded(client)) {
            packWaitTicks++;
            if (packWaitTicks % 100 == 0) {
                LOG.info(
                        "Waiting for FuguUnifiedPack.zip resource reload (ticks={}, packAccepted={})",
                        packWaitTicks,
                        packAccepted);
            }
            if (packWaitTicks > 1000) {
                throw new IllegalStateException(
                        "FuguUnifiedPack.zip resource pack did not load within 1000 ticks (missing fugu_fishing:textures/item/fish_funa.png or overlay active, packAccepted="
                                + packAccepted
                                + ", overlay="
                                + (client.gui.overlay() == null
                                        ? "null"
                                        : client.gui.overlay().getClass().getSimpleName())
                                + ")");
            }
            return;
        }
        if (!packLoaded) {
            packLoaded = true;
            LOG.info("FuguUnifiedPack.zip resource pack loaded in {} ticks", packWaitTicks);
        }
        prepWaitTicks++;
        if (!player.getInventory().getItem(0).is(Items.DIAMOND_SWORD) || prepWaitTicks < 30) {
            if (prepWaitTicks > 140) {
                throw new IllegalStateException("RCON join-prep (DIAMOND_SWORD) did not complete");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        CompanionHudState.get().setPerformanceDisplayEnabled(false);
        client.options.setCameraType(CameraType.FIRST_PERSON);

        if (!stageBuilt) {
            sendCommand(client, "effect clear @s");
            sendCommand(client, "team leave @s");
            buildFishingGalleryStage(client);
            sendCommand(client, "tp @s 10000.5 150 9999.5 0 10");
            stageBuilt = true;
            tickWait = 6;
            return;
        }
        if (!seedSent) {
            sendCommand(client, "fugujobs grant " + user + " 50000");
            // B-250 friend-texture representatives first, so the aquarium/gyotaku
            // insert steps (first custom fish in inventory slots) show custom models.
            sendCommand(client, "fish admin catch " + user + " funa");
            sendCommand(client, "fish admin catch " + user + " gold_kanta_fish");
            sendCommand(client, "fish admin catch " + user + " uo_wara");
            sendCommand(client, "fish admin catch " + user + " omaewo_kesu_houhou");
            sendCommand(client, "fish admin catch " + user + " golden_fugu_king");
            sendCommand(client, "fish admin catch " + user + " starlight_whale");
            sendCommand(client, "fish admin catch " + user + " ryugu_no_tsukai");
            sendCommand(client, "fish admin catch " + user + " kuromaguro");
            sendCommand(client, "fish admin catch " + user + " torafugu");
            sendCommand(client, "fish admin starttourney");
            seedSent = true;
            subTicks = 0;
            tickWait = 20;
            phase = Phase.PREP_SETTLE_WAIT;
        }
    }

    private void tickPrepSettleWait(Minecraft client) {
        if (!HubClientMod.state().isServerSupported()) {
            subTicks++;
            if (subTicks == 15) {
                HubNetworking.sendHello();
            }
            if (subTicks > 60) {
                throw new IllegalStateException("HubClientMod did not complete handshake with fugu-command-hub");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "menu");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MENU_OPEN_WAIT;
    }

    private void tickMenuOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof HubMenuScreen screen)) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "menu");
            }
            if (subTicks > 65) {
                throw new IllegalStateException("HubMenuScreen did not open via /menu");
            }
            return;
        }
        var state = HubClientMod.state();
        if (!"adventure".equals(state.activeTab())) {
            screen.selectTabForTest("adventure");
        }
        String selId = state.selectedEntry().map(HubMenuModel.Entry::id).orElse("");
        if (!"fishing".equals(selId)) {
            screen.selectEntryForTest("fishing");
        }
        HubMenuModel.PanelView view = state.activePanelView();
        if (view == null || !"fishing".equals(view.entryId())) {
            subTicks++;
            if (subTicks == 20 || subTicks == 40) {
                screen.selectTabForTest("adventure");
                screen.selectEntryForTest("fishing");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("/menu fishing inline panel did not load");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.MENU_SHOT);
    }

    private void tickMenuShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof HubMenuScreen)) {
            throw new IllegalStateException("HubMenuScreen closed before screenshot");
        }
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        if (view == null || !"fishing".equals(view.entryId())) {
            throw new IllegalStateException("Expected active fishing PanelView during /menu shot");
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "01-menu-fishing-panel.png");
        recordPass("menu_fishing_panel", "entry=fishing title=" + view.title(), now);

        HubMenuModel.PanelAction openAction = findOpenTerminalAction(view);
        if (openAction != null) {
            HubNetworking.sendPanelAction("fishing", openAction.id(), "");
        } else {
            sendCommand(client, "fish");
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.TERMINAL_FROM_MENU_WAIT;
    }

    private void tickTerminalFromMenuWait(Minecraft client) {
        if (!(client.gui.screen() instanceof FishingTerminalScreen screen)
                || !FishingClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "fish");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("FishingTerminalScreen did not open from /menu panel");
            }
            return;
        }
        verifyTerminalTabChrome(screen);
        FishingSnapshot snap = FishingClientState.get().snapshot();
        dexEntriesObserved = snap.dexEntries().size();
        discoveredObserved = snap.discoveredCount();
        inventoryFishObserved = snap.inventoryFish().size();
        shopItemsObserved = snap.shopItems().size();
        // B-255: the dex now carries 67 species, so a populated snapshot must list all of them.
        if (dexEntriesObserved < 67 || discoveredObserved < 1 || inventoryFishObserved < 3) {
            subTicks++;
            if (subTicks == 20) {
                FishingNetworking.refresh(snap.generation());
            }
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "Expected populated FishingSnapshot (dex="
                                + dexEntriesObserved
                                + ", discovered="
                                + discoveredObserved
                                + ", invFish="
                                + inventoryFishObserved
                                + ")");
            }
            return;
        }
        int hoverIdx = findPreferredDiscoveredDexIndex(snap);
        if (hoverIdx >= 0) {
            DexEntry target = snap.filteredDexEntries().get(hoverIdx);
            selectedFishId = target.fishId();
            if (!selectedFishId.equalsIgnoreCase(snap.selectedFishId())) {
                if (selectFishWaitTicks == 0 || selectFishWaitTicks == 15) {
                    screen.selectFishForTest(selectedFishId);
                }
                selectFishWaitTicks++;
                if (selectFishWaitTicks <= 30) {
                    return;
                }
            }
            screen.setHoveredDexSlotForTest(hoverIdx);
        }
        selectFishWaitTicks = 0;
        subTicks = 0;
        startCleanWait(client, Phase.DEX_SHOT);
    }

    private void tickDexShot(Minecraft client, long now) {
        FishingTerminalScreen screen = requireTerminalScreen(client);
        FishingSnapshot snap = FishingClientState.get().snapshot();
        prepareCleanFrame(client);
        captureScreenshot(client, "02-fishing-dex.png");
        recordPass(
                "fishing_terminal_dex",
                "species=" + snap.dexEntries().size() + " discovered=" + snap.discoveredCount(),
                now);
        screen.setHoveredDexSlotForTest(null);
        clickTabButton(screen, "売却");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MARKET_WAIT;
    }

    private void tickMarketWait(Minecraft client) {
        FishingTerminalScreen screen = requireTerminalScreen(client);
        FishingSnapshot snap = FishingClientState.get().snapshot();
        if (!FishingSnapshot.TAB_MARKET.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                clickTabButton(screen, "売却");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("MARKET tab did not open");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.MARKET_SHOT);
    }

    private void tickMarketShot(Minecraft client, long now) {
        FishingTerminalScreen screen = requireTerminalScreen(client);
        FishingSnapshot snap = FishingClientState.get().snapshot();
        prepareCleanFrame(client);
        captureScreenshot(client, "03-fishing-market.png");
        recordPass("fishing_terminal_market", "invFish=" + snap.inventoryFish().size(), now);
        clickTabButton(screen, "お店");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SHOP_WAIT;
    }

    private void tickShopWait(Minecraft client) {
        FishingTerminalScreen screen = requireTerminalScreen(client);
        FishingSnapshot snap = FishingClientState.get().snapshot();
        if (!FishingSnapshot.TAB_SHOP.equals(snap.tab()) || snap.shopItems().size() < 6) {
            subTicks++;
            if (subTicks == 15) {
                clickTabButton(screen, "お店");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("SHOP tab did not load 6 items");
            }
            return;
        }
        shopItemsObserved = snap.shopItems().size();
        subTicks = 0;
        startCleanWait(client, Phase.SHOP_SHOT);
    }

    private void tickShopShot(Minecraft client, long now) {
        FishingTerminalScreen screen = requireTerminalScreen(client);
        FishingSnapshot snap = FishingClientState.get().snapshot();
        prepareCleanFrame(client);
        captureScreenshot(client, "04-fishing-shop.png");
        recordPass("fishing_terminal_shop", "shopItems=" + snap.shopItems().size(), now);
        clickTabButton(screen, "大会");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.TOURNEY_WAIT;
    }

    private void tickTourneyWait(Minecraft client) {
        FishingTerminalScreen screen = requireTerminalScreen(client);
        FishingSnapshot snap = FishingClientState.get().snapshot();
        if (!FishingSnapshot.TAB_TOURNEY.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                clickTabButton(screen, "大会");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("TOURNEY tab did not open");
            }
            return;
        }
        tourneyActiveObserved = snap.tourney().active();
        if (!tourneyActiveObserved && subTicks < 25) {
            if (subTicks == 10) {
                FishingNetworking.refresh(snap.generation());
            }
            subTicks++;
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.TOURNEY_SHOT);
    }

    private void tickTourneyShot(Minecraft client, long now) {
        requireTerminalScreen(client);
        FishingSnapshot snap = FishingClientState.get().snapshot();
        prepareCleanFrame(client);
        captureScreenshot(client, "05-fishing-tourney.png");
        recordPass(
                "fishing_terminal_tourney",
                "active=" + snap.tourney().active() + " mode=" + snap.tourney().mode(),
                now);
        aquariumBuySent = false;
        gyotakuBuySent = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.BUY_DISPLAYS_WAIT;
    }

    private void tickBuyDisplaysWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        FishingSnapshot snap = FishingClientState.get().snapshot();
        int aqSlot = findInventorySlot(player, aquariumKitItem(), "水槽");
        if (aqSlot < 0) {
            if (!aquariumBuySent || subTicks == 25) {
                buyShopKit(snap, "aquarium", "水槽", aquariumKitItem());
                aquariumBuySent = true;
            }
            // B-238: equipment kits arrive as Core mail; claim them into the inventory.
            if (subTicks == 15 || subTicks == 35 || subTicks == 50) {
                sendCommand(client, "fugu claim");
            }
            subTicks++;
            if (subTicks > 65) {
                throw new IllegalStateException("Bought aquarium kit not received");
            }
            return;
        }

        int gySlot = findInventorySlot(player, Items.ITEM_FRAME, "魚拓");
        if (gySlot < 0) {
            if (!gyotakuBuySent) {
                subTicks = 0;
                buyShopKit(snap, "gyotaku", "魚拓", Items.ITEM_FRAME);
                gyotakuBuySent = true;
                return;
            }
            if (subTicks == 25) {
                buyShopKit(snap, "gyotaku", "魚拓", Items.ITEM_FRAME);
            }
            if (subTicks == 15 || subTicks == 35 || subTicks == 50) {
                sendCommand(client, "fugu claim");
            }
            subTicks++;
            if (subTicks > 65) {
                throw new IllegalStateException("Bought gyotaku frame not received");
            }
            return;
        }

        closeCurrentScreen(client);
        sendCommand(client, "tp @s 10000.5 150 10001.5 0 10");
        aquariumPlacedAttempted = false;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.PLACE_AQUARIUM;
    }

    private void tickPlaceAquarium(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return;
        }
        if (!aquariumPlacedAttempted) {
            int slot = findInventorySlot(player, aquariumKitItem(), "水槽");
            if (slot < 0) {
                throw new IllegalStateException("Aquarium kit missing before placement");
            }
            aquariumInitialCount = countMatchingItems(player, aquariumKitItem(), "水槽");
            int hotbar = moveToHotbar(client, player, slot, 1);
            if (hotbar < 0) {
                tickWait = 3;
                return;
            }
            player.getInventory().setSelectedSlot(hotbar);
            aimAt(player, new Vec3(9999.5, 150.0, 10003.5));
            client.gameMode.useItemOn(
                    player,
                    InteractionHand.MAIN_HAND,
                    new BlockHitResult(
                            new Vec3(9999.5, 150.0, 10003.5),
                            Direction.UP,
                            AQUARIUM_FLOOR_POS,
                            false));
            aquariumPlacedAttempted = true;
            subTicks = 0;
            tickWait = 6;
            return;
        }
        boolean kitConsumed = countMatchingItems(player, aquariumKitItem(), "水槽") < aquariumInitialCount;
        boolean displaySpawned = hasNearbyDisplayEntity(client, Vec3.atCenterOf(AQUARIUM_BLOCK_POS), 1.4);
        if (!kitConsumed || !displaySpawned) {
            subTicks++;
            if (subTicks > 35) {
                throw new IllegalStateException(
                        "Placed Glass Aquarium not confirmed in-world (kitConsumed="
                                + kitConsumed
                                + ", displaySpawned="
                                + displaySpawned
                                + ")");
            }
            return;
        }
        gyotakuPlacedAttempted = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.PLACE_GYOTAKU;
    }

    private void tickPlaceGyotaku(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return;
        }
        if (!gyotakuPlacedAttempted) {
            int slot = findInventorySlot(player, Items.ITEM_FRAME, "魚拓");
            if (slot < 0) {
                throw new IllegalStateException("Gyotaku frame missing before placement");
            }
            gyotakuInitialCount = countMatchingItems(player, Items.ITEM_FRAME, "魚拓");
            int hotbar = moveToHotbar(client, player, slot, 2);
            if (hotbar < 0) {
                tickWait = 3;
                return;
            }
            player.getInventory().setSelectedSlot(hotbar);
            aimAt(player, new Vec3(10001.5, 151.5, 10005.0));
            client.gameMode.useItemOn(
                    player,
                    InteractionHand.MAIN_HAND,
                    new BlockHitResult(
                            new Vec3(10001.5, 151.5, 10005.0),
                            Direction.NORTH,
                            GYOTAKU_WALL_POS,
                            false));
            gyotakuPlacedAttempted = true;
            subTicks = 0;
            tickWait = 6;
            return;
        }
        boolean kitConsumed = countMatchingItems(player, Items.ITEM_FRAME, "魚拓") < gyotakuInitialCount;
        boolean displaySpawned = hasNearbyDisplayEntity(client, Vec3.atCenterOf(GYOTAKU_BLOCK_POS), 1.4);
        if (!kitConsumed || !displaySpawned) {
            subTicks++;
            if (subTicks > 35) {
                throw new IllegalStateException(
                        "Placed Gyotaku frame not confirmed in-world (kitConsumed="
                                + kitConsumed
                                + ", displaySpawned="
                                + displaySpawned
                                + ")");
            }
            return;
        }
        fishInsertStage = 0;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.INSERT_DISPLAY_FISH;
    }

    private void tickInsertDisplayFish(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return;
        }
        if (fishInsertStage < 3) {
            int fishSlot = findCustomFishSlot(player);
            if (fishSlot >= 0) {
                int hotbar = moveToHotbar(client, player, fishSlot, 3);
                if (hotbar < 0) {
                    tickWait = 2;
                    return;
                }
                player.getInventory().setSelectedSlot(hotbar);
                interactWithDisplayAt(
                        client,
                        player,
                        AQUARIUM_BLOCK_POS,
                        AQUARIUM_FLOOR_POS,
                        Direction.UP,
                        new Vec3(9999.5, 150.5, 10003.5));
            }
            fishInsertStage++;
            tickWait = 7;
            return;
        }
        if (fishInsertStage == 3) {
            int fishSlot = findCustomFishSlot(player);
            if (fishSlot >= 0) {
                int hotbar = moveToHotbar(client, player, fishSlot, 3);
                if (hotbar < 0) {
                    tickWait = 2;
                    return;
                }
                player.getInventory().setSelectedSlot(hotbar);
                interactWithDisplayAt(
                        client,
                        player,
                        GYOTAKU_BLOCK_POS,
                        GYOTAKU_WALL_POS,
                        Direction.NORTH,
                        new Vec3(10001.5, 151.5, 10004.5));
            }
            fishInsertStage++;
            tickWait = 7;
            return;
        }
        selectEmptyHotbarSlot(player);
        sendCommand(client, "fish tanks");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.TANKS_OPEN_WAIT;
    }

    private void tickTanksOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof FishingTerminalScreen screen)
                || !FishingClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "fish tanks");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("FishingTerminalScreen did not reopen for TANKS tab");
            }
            return;
        }
        FishingSnapshot snap = FishingClientState.get().snapshot();
        if (!FishingSnapshot.TAB_TANKS.equals(snap.tab())) {
            if (subTicks == 0 || subTicks == 15) {
                clickTabButton(screen, "水槽");
            }
            subTicks++;
            if (subTicks > 50) {
                throw new IllegalStateException("TANKS tab did not open");
            }
            return;
        }
        displaysObserved = snap.displays().size();
        placedDisplayIds.clear();
        for (DisplayEntry d : snap.displays()) {
            if (!d.id().isBlank()) {
                placedDisplayIds.add(d.id());
            }
        }
        if (displaysObserved < 2) {
            throw new IllegalStateException("Expected >= 2 displays in TANKS tab, actual=" + displaysObserved);
        }
        subTicks = 0;
        startCleanWait(client, Phase.TANKS_SHOT);
    }

    private void tickTanksShot(Minecraft client, long now) {
        requireTerminalScreen(client);
        FishingSnapshot snap = FishingClientState.get().snapshot();
        prepareCleanFrame(client);
        captureScreenshot(client, "06-fishing-tanks.png");
        recordPass("fishing_terminal_tanks", "displays=" + snap.displays().size(), now);
        closeCurrentScreen(client);
        sendCommand(client, "fish classic");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CLASSIC_CHEST_WAIT;
    }

    private void tickClassicChestWait(Minecraft client) {
        AbstractContainerScreen<?> chest = openChestWithTopSlots(client, 54);
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "fish classic");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("54-slot Paper /fish classic GUI did not open");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.CLASSIC_CHEST_SHOT);
    }

    private void tickClassicChestShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = openChestWithTopSlots(client, 54);
        if (chest == null) {
            throw new IllegalStateException("54-slot /fish classic GUI closed before screenshot");
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "07-fishing-classic-chest.png");
        recordPass(
                "fishing_classic_chest",
                "title="
                        + chest.getTitle().getString()
                        + " slots="
                        + (chest.getMenu().slots.size() - PLAYER_INV_SLOTS),
                now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.WORLD_DISPLAY_POSE;
    }

    private void tickWorldDisplayPose(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        if (client.player != null) {
            selectEmptyHotbarSlot(client.player);
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "tp @s 10000.0 150 9998.4 facing 10000.2 151.1 10004.2");
        subTicks = 0;
        tickWait = 18;
        startCleanWait(client, Phase.WORLD_DISPLAY_SHOT);
    }

    private void tickWorldDisplayShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "Unexpected screen open during world display shot: "
                            + client.gui.screen().getClass().getSimpleName());
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "08-fishing-world-aquarium-gyotaku.png");
        recordPass("fishing_world_aquarium_gyotaku", "displays=" + displaysObserved, now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CLEANUP;
    }

    private void startCleanWait(Minecraft client, Phase nextShotPhase) {
        prepareCleanFrame(client);
        cleanTicks = CLEAN_FRAME_TICKS;
        afterCleanPhase = nextShotPhase;
        phase = Phase.CLEAN_FRAME_WAIT;
    }

    private void tickCleanFrameWait(Minecraft client) {
        prepareCleanFrame(client);
        if (cleanTicks > 0) {
            cleanTicks--;
            return;
        }
        phase = afterCleanPhase;
    }

    private void tickCleanup(Minecraft client) {
        client.options.setCameraType(CameraType.FIRST_PERSON);
        closeCurrentScreen(client);
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
        }
        cleanupPlacedDisplays(client);
        cleanupFishingGalleryStage(client);
        tickWait = 8;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "removed test displays and restored arena cleanly", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    // ======================== Stage & World Interaction Helpers ========================

    private static void buildFishingGalleryStage(Minecraft client) {
        sendCommand(client, "time set 4500");
        sendCommand(client, "weather clear");
        sendCommand(client, "fill 9990 148 9990 10010 148 10010 minecraft:sand");
        sendCommand(client, "fill 9990 149 9990 10010 149 10010 minecraft:water");
        sendCommand(client, "fill 9995 149 9997 10005 149 10006 minecraft:oak_planks");
        sendCommand(client, "fill 9996 150 10005 10004 153 10005 minecraft:spruce_planks");
        sendCommand(client, "fill 9996 150 10005 9996 153 10005 minecraft:dark_oak_log");
        sendCommand(client, "fill 10004 150 10005 10004 153 10005 minecraft:dark_oak_log");
        sendCommand(client, "setblock 9997 152 10004 minecraft:wall_torch[facing=north]");
        sendCommand(client, "setblock 10003 152 10004 minecraft:wall_torch[facing=north]");
        sendCommand(client, "setblock 9997 150 10004 minecraft:lantern");
        sendCommand(client, "setblock 10003 150 10004 minecraft:lantern");
    }

    private static void cleanupFishingGalleryStage(Minecraft client) {
        sendCommand(client, "fill 9990 150 9990 10010 155 10010 minecraft:air");
        sendCommand(client, "fill 9990 148 9990 10010 148 10010 minecraft:air");
        sendCommand(client, "fill 9990 149 9990 10010 149 10010 minecraft:stone");
    }

    private void cleanupPlacedDisplays(Minecraft client) {
        Set<String> ids = new LinkedHashSet<>(placedDisplayIds);
        FishingSnapshot snap = FishingClientState.get().snapshot();
        if (snap != null) {
            for (DisplayEntry d : snap.displays()) {
                if (d != null && !d.id().isBlank()) {
                    ids.add(d.id());
                }
            }
        }
        for (String id : ids) {
            sendCommand(client, "fish display remove " + id);
        }
        placedDisplayIds.clear();
    }

    private static boolean hasNearbyDisplayEntity(Minecraft client, Vec3 center, double radius) {
        if (client == null || client.level == null) {
            return false;
        }
        AABB box = new AABB(center, center).inflate(radius);
        return !client.level.getEntitiesOfClass(Display.BlockDisplay.class, box).isEmpty()
                || !client.level.getEntitiesOfClass(Display.ItemDisplay.class, box).isEmpty();
    }

    private static int countMatchingItems(LocalPlayer player, Item item, String nameHint) {
        if (player == null) {
            return 0;
        }
        Inventory inv = player.getInventory();
        int total = 0;
        for (int i = 0; i < PLAYER_INV_SLOTS; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            boolean matchesHint = nameHint != null && !nameHint.isBlank() && stack.getHoverName().getString().contains(nameHint);
            if (matchesHint || stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static void interactWithDisplayAt(
            Minecraft client,
            LocalPlayer player,
            BlockPos displayPos,
            BlockPos anchorPos,
            Direction anchorFace,
            Vec3 center) {
        aimAt(player, center);
        Entity nearestInteraction = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : client.level.getEntities(player, new AABB(center, center).inflate(2.0))) {
            String type = e.getType().toShortString();
            if ("interaction".equals(type)) {
                double d = e.position().distanceToSqr(center);
                if (d < bestDist) {
                    bestDist = d;
                    nearestInteraction = e;
                }
            }
        }
        if (nearestInteraction != null) {
            client.gameMode.interact(
                    player,
                    nearestInteraction,
                    new EntityHitResult(nearestInteraction, center),
                    InteractionHand.MAIN_HAND);
            return;
        }
        if (!client.level.getBlockState(displayPos).isAir()) {
            client.gameMode.useItemOn(
                    player,
                    InteractionHand.MAIN_HAND,
                    new BlockHitResult(center, Direction.NORTH, displayPos, false));
            return;
        }
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        Vec3.atCenterOf(anchorPos).add(anchorFace.getStepX() * 0.5, anchorFace.getStepY() * 0.5, anchorFace.getStepZ() * 0.5),
                        anchorFace,
                        anchorPos,
                        false));
    }

    private static Item aquariumKitItem() {
        return BuiltInRegistries.ITEM
                .getOptional(Identifier.withDefaultNamespace("light_blue_stained_glass"))
                .orElse(Items.GLASS);
    }

    private static int findInventorySlot(LocalPlayer player, Item item, String nameHint) {
        Inventory inv = player.getInventory();
        if (nameHint != null && !nameHint.isBlank()) {
            for (int i = 0; i < PLAYER_INV_SLOTS; i++) {
                ItemStack stack = inv.getItem(i);
                if (!stack.isEmpty() && stack.getHoverName().getString().contains(nameHint)) {
                    return i;
                }
            }
        }
        for (int i = 0; i < PLAYER_INV_SLOTS; i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                return i;
            }
        }
        return -1;
    }

    private static int findCustomFishSlot(LocalPlayer player) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < PLAYER_INV_SLOTS; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            if (stack.is(Items.COD)
                    || stack.is(Items.SALMON)
                    || stack.is(Items.TROPICAL_FISH)
                    || stack.is(Items.PUFFERFISH)) {
                return i;
            }
        }
        return -1;
    }

    private static int moveToHotbar(
            Minecraft client, LocalPlayer player, int invSlot, int preferredHotbar) {
        if (invSlot >= 0 && invSlot <= 8) {
            return invSlot;
        }
        int menuSlot = invSlot; // main inventory 9..35 maps 1:1 to InventoryMenu slots 9..35
        client.gameMode.handleContainerInput(
                player.inventoryMenu.containerId,
                menuSlot,
                preferredHotbar,
                ContainerInput.SWAP,
                player);
        return preferredHotbar;
    }

    private static void selectEmptyHotbarSlot(LocalPlayer player) {
        if (player == null) {
            return;
        }
        for (int slot = 4; slot < 9; slot++) {
            if (player.getInventory().getItem(slot).isEmpty()) {
                player.getInventory().setSelectedSlot(slot);
                return;
            }
        }
        for (int slot = 0; slot < 4; slot++) {
            if (player.getInventory().getItem(slot).isEmpty()) {
                player.getInventory().setSelectedSlot(slot);
                return;
            }
        }
        player.getInventory().setSelectedSlot(8);
    }

    private static void aimAt(LocalPlayer player, Vec3 target) {
        Vec3 eye = player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        float pitch = (float) (-(Mth.atan2(dy, horiz) * (180.0 / Math.PI)));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
    }

    private static HubMenuModel.PanelAction findOpenTerminalAction(HubMenuModel.PanelView view) {
        if (view == null) {
            return null;
        }
        for (HubMenuModel.PanelAction a : view.actions()) {
            if (a.enabled() && a.label().contains("専用UI")) {
                return a;
            }
        }
        for (HubMenuModel.PanelAction a : view.actions()) {
            if (a.enabled() && "primary".equals(a.style())) {
                return a;
            }
        }
        return null;
    }

    private static int findPreferredDiscoveredDexIndex(FishingSnapshot snap) {
        List<DexEntry> entries = snap.filteredDexEntries();
        for (int i = 0; i < Math.min(20, entries.size()); i++) {
            DexEntry e = entries.get(i);
            if (e.discovered() && "golden_fugu_king".equalsIgnoreCase(e.fishId())) {
                return i;
            }
        }
        for (int i = 0; i < Math.min(20, entries.size()); i++) {
            if (entries.get(i).discovered()) {
                return i;
            }
        }
        return entries.isEmpty() ? -1 : 0;
    }

    /**
     * B-238: aquarium/gyotaku are equipment kits now. Buys the strict v2 quote-bound row when the
     * snapshot carries one; falls back to legacy BUY_ITEM only for non-equipment rows.
     *
     * <p>Gate 3 (patrol P2-7): before any equipment purchase the row's {@code quoteId} / {@code
     * lockedReason} guard is checked explicitly. A locked trader or a missing/expired quote
     * fails immediately with a diagnostic message instead of timing out waiting for a kit that
     * can never arrive.
     */
    private static void buyShopKit(
            FishingSnapshot snap, String idHint, String nameHint, Item fallbackMat) {
        var entry = findShopEntry(snap, idHint, nameHint, fallbackMat);
        if (entry == null) {
            throw new IllegalStateException(
                    "Fishing shop kit row not found (diagnostic): idHint="
                            + idHint
                            + " nameHint="
                            + nameHint
                            + " shopItems="
                            + snap.shopItems().size()
                            + " itemIds="
                            + snap.shopItems().stream().map(row -> row.itemId()).toList());
        }
        if (!entry.equipment()) {
            FishingNetworking.buyItem(entry.itemId(), snap.generation());
            return;
        }
        var reject = entry.resolveEquipmentRejectReason(snap.equipmentContractVersion());
        boolean usableQuote = entry.hasUsableEquipmentQuote(snap.equipmentContractVersion());
        if (reject != null || !usableQuote) {
            throw new IllegalStateException(
                    "Fishing equipment kit not purchasable (diagnostic), aborting purchase instead of timing out: itemId="
                            + entry.itemId()
                            + " nameJa="
                            + entry.nameJa()
                            + " unlocked="
                            + entry.unlocked()
                            + " quoteIdPresent="
                            + (!entry.quoteId().isBlank())
                            + " lockedReason='"
                            + entry.lockedReason()
                            + "' reject="
                            + (reject == null ? "null" : reject.name())
                            + " contractVersion="
                            + snap.equipmentContractVersion()
                            + " traderLocationHint='"
                            + entry.traderLocationHint()
                            + "'");
        }
        if (!FishingNetworking.buyEquipment(entry, snap.generation())) {
            throw new IllegalStateException(
                    "Fishing equipment buy send rejected (diagnostic): itemId="
                            + entry.itemId()
                            + " quoteIdPresent=true generation="
                            + snap.generation());
        }
    }

    private static FishingSnapshot.ShopItemEntry findShopEntry(
            FishingSnapshot snap, String idHint, String nameHint, Item fallbackMat) {
        for (var item : snap.shopItems()) {
            if (item.itemId().toLowerCase(Locale.ROOT).contains(idHint)
                    || item.nameJa().contains(nameHint)) {
                return item;
            }
        }
        String key = fallbackMat.builtInRegistryHolder().key().identifier().getPath();
        for (var item : snap.shopItems()) {
            if (item.material().equalsIgnoreCase(key)) {
                return item;
            }
        }
        return null;
    }

    private FishingTerminalScreen requireTerminalScreen(Minecraft client) {
        if (client.gui.screen() instanceof FishingTerminalScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FishingTerminalScreen at phase="
                        + phase
                        + ", actual="
                        + (client.gui.screen() == null
                                ? "null"
                                : client.gui.screen().getClass().getSimpleName()));
    }

    private static void verifyTerminalTabChrome(FishingTerminalScreen screen) {
        boolean dex = false;
        boolean market = false;
        boolean shop = false;
        boolean records = false;
        boolean tourney = false;
        boolean tanks = false;
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof McCreativeTabButton btn) {
                switch (btn.getMessage().getString().trim()) {
                    case "図鑑" -> dex = true;
                    case "売却" -> market = true;
                    case "お店" -> shop = true;
                    case "記録" -> records = true;
                    case "大会" -> tourney = true;
                    case "水槽" -> tanks = true;
                    default -> {}
                }
            }
        }
        if (!dex || !market || !shop || !records || !tourney || !tanks) {
            throw new IllegalStateException("Missing expected fishing tab buttons");
        }
    }

    private static void clickTabButton(FishingTerminalScreen screen, String tabLabel) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof McCreativeTabButton btn
                    && tabLabel.equals(btn.getMessage().getString().trim())) {
                double cx = btn.getX() + btn.getWidth() * 0.5;
                double cy = btn.getY() + btn.getHeight() * 0.5;
                btn.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                return;
            }
        }
        throw new IllegalStateException("Could not find fishing tab button: " + tabLabel);
    }

    private static void prepareCleanFrame(Minecraft client) {
        clearClientChat(client);
        clearVanillaToasts(client);
        CompanionHudState.get().setClientUpdateNotice("");
        CompanionHudState.get().setPerformanceDisplayEnabled(false);
        if (client != null && client.gui != null && client.gui.screen() != null) {
            parkCursorTopLeft(client);
        }
    }

    private static void parkCursorTopLeft(Minecraft client) {
        if (client == null) {
            return;
        }
        Window window = client.getWindow();
        if (window != null) {
            try {
                GLFW.glfwSetCursorPos(window.handle(), 4.0, 4.0);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), 4.0, 4.0);
            Screen active = client.gui == null ? null : client.gui.screen();
            if (active != null) {
                double guiX = 4.0 * window.getGuiScaledWidth() / Math.max(1.0, window.getScreenWidth());
                double guiY = 4.0 * window.getGuiScaledHeight() / Math.max(1.0, window.getScreenHeight());
                try {
                    active.mouseMoved(guiX, guiY);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void updateMouseHandlerPos(
            MouseHandler mouseHandler, long windowHandle, double rawX, double rawY) {
        if (mouseHandler == null) {
            return;
        }
        if (!mouseReflectionInit) {
            mouseReflectionInit = true;
            try {
                Method m = MouseHandler.class.getDeclaredMethod("onMove", long.class, double.class, double.class);
                m.setAccessible(true);
                mouseOnMoveMethod = m;
            } catch (Throwable ignored) {
                mouseOnMoveMethod = null;
            }
            try {
                Field xf = MouseHandler.class.getDeclaredField("xpos");
                xf.setAccessible(true);
                Field yf = MouseHandler.class.getDeclaredField("ypos");
                yf.setAccessible(true);
                mouseXposField = xf;
                mouseYposField = yf;
            } catch (Throwable ignored) {
                mouseXposField = null;
                mouseYposField = null;
            }
        }
        if (mouseOnMoveMethod != null) {
            try {
                mouseOnMoveMethod.invoke(mouseHandler, windowHandle, rawX, rawY);
            } catch (Throwable ignored) {
            }
        }
        if (Math.abs(mouseHandler.xpos() - rawX) > 0.5 || Math.abs(mouseHandler.ypos() - rawY) > 0.5) {
            try {
                if (mouseXposField != null && mouseYposField != null) {
                    mouseXposField.setDouble(mouseHandler, rawX);
                    mouseYposField.setDouble(mouseHandler, rawY);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static AbstractContainerScreen<?> openChestWithTopSlots(
            Minecraft client, int expectedTopSlots) {
        Screen active = client.gui.screen();
        if (!(active instanceof AbstractContainerScreen<?> chest)) {
            return null;
        }
        int topSlots = chest.getMenu().slots.size() - PLAYER_INV_SLOTS;
        return topSlots == expectedTopSlots ? chest : null;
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
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot fishing-ui failed at phase={}: {}", phase, msg, t);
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
        if ((aquariumPlacedAttempted || gyotakuPlacedAttempted)
                && placedDisplayIds.isEmpty()
                && (FishingClientState.get().snapshot() == null || FishingClientState.get().snapshot().displays().isEmpty())
                && client != null
                && client.getConnection() != null
                && client.getConnection().getConnection().isConnected()) {
            try {
                sendCommand(client, "fish tanks");
                pendingFailureCleanupRefresh = true;
                failFlushTicks = 6;
                return;
            } catch (Throwable ignored) {
            }
        }
        failFlushTicks = 3;
    }

    private void bestEffortCleanup(Minecraft client) {
        if (client == null || client.getConnection() == null) {
            return;
        }
        try {
            if (client.options != null) {
                client.options.setCameraType(CameraType.FIRST_PERSON);
            }
            if (!client.getConnection().getConnection().isConnected()) {
                return;
            }
            closeCurrentScreen(client);
            if (client.gui != null && client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
            cleanupPlacedDisplays(client);
            cleanupFishingGalleryStage(client);
        } catch (Throwable ignored) {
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
        sb.append("    \"dexEntriesObserved\": ").append(dexEntriesObserved).append(",\n");
        sb.append("    \"discoveredObserved\": ").append(discoveredObserved).append(",\n");
        sb.append("    \"inventoryFishObserved\": ").append(inventoryFishObserved).append(",\n");
        sb.append("    \"shopItemsObserved\": ").append(shopItemsObserved).append(",\n");
        sb.append("    \"displaysObserved\": ").append(displaysObserved).append(",\n");
        sb.append("    \"tourneyActiveObserved\": ").append(tourneyActiveObserved).append("\n");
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

    /**
     * True only when the integrated fishing pack is actually applied: a friend-fish texture
     * is present in the resource manager and no loading overlay is active. Mirrors
     * CookingUiBotScenario.isCookingResourcePackLoaded.
     */
    private static boolean isFishingResourcePackLoaded(Minecraft client) {
        if (client == null || client.getResourceManager() == null || client.gui == null) {
            return false;
        }
        return client.gui.overlay() == null
                && client
                        .getResourceManager()
                        .getResource(
                                Identifier.fromNamespaceAndPath(
                                        "fugu_fishing", "textures/item/fish_funa.png"))
                        .isPresent();
    }

    /**
     * Accepts (never declines) the server resource-pack prompt: prefer yes/proceed/accept/
     * download/承諾/同意 buttons, avoid いいえ/拒否/no/decline/cancel, and record {@code
     * packAccepted}. Declining here was the root cause of every purple-black checker
     * friend-fish texture in the B-250 Vision QA (FuguUnifiedPack.zip never loaded).
     */
    private boolean acceptPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        Button acceptBtn = null;
        Button fallbackNonDecline = null;
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().trim().toLowerCase(Locale.ROOT);
                boolean isDecline =
                        label.contains("いいえ")
                                || label.contains("拒否")
                                || label.equals("no")
                                || label.contains("decline")
                                || label.contains("キャンセル")
                                || label.contains("cancel")
                                || label.contains("disconnect")
                                || label.contains("切断");
                if (isDecline) {
                    continue;
                }
                if (fallbackNonDecline == null) {
                    fallbackNonDecline = button;
                }
                if (label.contains("はい")
                        || label.contains("yes")
                        || label.contains("proceed")
                        || label.contains("accept")
                        || label.contains("download")
                        || label.contains("承諾")
                        || label.contains("同意")) {
                    acceptBtn = button;
                    break;
                }
            }
        }
        Button chosen = acceptBtn != null ? acceptBtn : fallbackNonDecline;
        if (chosen != null) {
            double cx = chosen.getX() + chosen.getWidth() * 0.5;
            double cy = chosen.getY() + chosen.getHeight() * 0.5;
            LOG.info(
                    "Accepting PackConfirmScreen resource pack via button: {}",
                    chosen.getMessage().getString());
            chosen.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            packAccepted = true;
            tickWait = Math.max(tickWait, 40);
            return true;
        }
        return false;
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null
                && client.gui != null
                && client.gui.hud != null
                && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
