package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.auction.AuctionClientState;
import dev.fugu.companion.client.auction.AuctionSnapshot;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.gacha.GachaClientState;
import dev.fugu.companion.client.gacha.GachaSnapshot;
import dev.fugu.companion.fabric.client.auction.AuctionNetworking;
import dev.fugu.companion.fabric.client.auction.FuguAuctionScreen;
import dev.fugu.companion.fabric.client.gacha.FuguGachaScreen;
import dev.fugu.companion.fabric.client.gacha.GachaNetworking;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated real-client OpenGL scenario for B-177 Dedicated Auction House & Gacha Companion UIs.
 * Exercises live FAH1/FAA1 and FGC1/FGK1 packets against a real Paper verify server.
 */
public final class AuctionGachaUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    // B-279 C-04: cuts 11-13 were inserted before 10 (order 01-09,11,12,13,10), so the old
    // 180s budget could hard-timeout before the ps1 default 420s on a slow host. Keep the
    // bot timeout comfortably below the ps1 budget instead. Fix-4 adds codex pages 12b/12c
    // between 12 and 13 (order 01-09,11,12,12b,12c,13,10); shots 01-13 keep their meaning.
    private static final long HARD_TIMEOUT_MS = 300_000L;

    private enum Phase {
        JOIN_AND_PREPARE,
        SEED_AUCTION_STEP,
        AUCTION_OPEN_WAIT,
        AUCTION_BROWSE_SHOT,
        AUCTION_POST_FORM_SHOT,
        AUCTION_MINE_WAIT,
        AUCTION_MINE_SHOT,
        AUCTION_HISTORY_WAIT,
        AUCTION_HISTORY_SHOT,
        AUCTION_CLEANUP_LISTINGS,
        GACHA_SEED_AND_OPEN,
        GACHA_OPEN_WAIT,
        GACHA_IDLE_SHOT,
        GACHA_LIVE_MULTI_WAIT,
        GACHA_LIVE_MULTI_SHOT,
        GACHA_MYTHIC_REVEAL_SHOT,
        GACHA_BONUS_GALLERY_SHOT,
        GACHA_DROP_PITY_LIVE_SHOT,
        GACHA_HISTORY_DEMO_SHOT,
        GACHA_CODEX_DEMO_SHOT,
        GACHA_CODEX_PAGE2_DEMO_SHOT,
        GACHA_CODEX_PAGE3_DEMO_SHOT,
        GACHA_HISTORY_PAGE2_SHOT,
        GACHA_NARROW_DEMO_SHOT,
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
    private int seedIndex;
    private final List<String> cancelQueue = new ArrayList<>();
    private int auctionListingsObserved;
    private long preGachaEventId;
    private int liveGachaOutcomesObserved;
    private boolean finished;
    private boolean lifeModeSent;
    private int failFlushTicks = -1;
    // B-248 09/10 two-step state: tab switch / narrow resize each settle for one tick before the
    // JSON dump + screenshot (09) and the dimension assertions + screenshot (10).
    private boolean dropPityTabSwitched;
    private boolean narrowResizeApplied;
    // B-248 10 two-step: demo multi reveal is triggered on the settled tick, then the screenshot
    // is taken a few ticks later so the captured frame shows the reveal (not the previous frame).
    private boolean narrowDemoTriggered;
    // B-279 11/12/13 two-step state: demo injection + tab/page switch each settle before the shot.
    private boolean historyDemoSwitched;
    private boolean codexDemoSwitched;
    private boolean codexPage2Switched;
    private boolean codexPage3Switched;
    private boolean historyPage2Switched;

    public AuctionGachaUiBotScenario(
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
            clearVanillaToasts(client);
            if (!"auction-gacha-ui".equals(scenario)) {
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
            case SEED_AUCTION_STEP -> tickSeedAuctionStep(client);
            case AUCTION_OPEN_WAIT -> tickAuctionOpenWait(client);
            case AUCTION_BROWSE_SHOT -> tickAuctionBrowseShot(client, now);
            case AUCTION_POST_FORM_SHOT -> tickAuctionPostFormShot(client, now);
            case AUCTION_MINE_WAIT -> tickAuctionMineWait(client);
            case AUCTION_MINE_SHOT -> tickAuctionMineShot(client, now);
            case AUCTION_HISTORY_WAIT -> tickAuctionHistoryWait(client);
            case AUCTION_HISTORY_SHOT -> tickAuctionHistoryShot(client, now);
            case AUCTION_CLEANUP_LISTINGS -> tickAuctionCleanupListings(client);
            case GACHA_SEED_AND_OPEN -> tickGachaSeedAndOpen(client);
            case GACHA_OPEN_WAIT -> tickGachaOpenWait(client);
            case GACHA_IDLE_SHOT -> tickGachaIdleShot(client, now);
            case GACHA_LIVE_MULTI_WAIT -> tickGachaLiveMultiWait(client);
            case GACHA_LIVE_MULTI_SHOT -> tickGachaLiveMultiShot(client, now);
            case GACHA_MYTHIC_REVEAL_SHOT -> tickGachaMythicRevealShot(client, now);
            case GACHA_BONUS_GALLERY_SHOT -> tickGachaBonusGalleryShot(client, now);
            case GACHA_DROP_PITY_LIVE_SHOT -> tickGachaDropPityLiveShot(client, now);
            case GACHA_HISTORY_DEMO_SHOT -> tickGachaHistoryDemoShot(client, now);
            case GACHA_CODEX_DEMO_SHOT -> tickGachaCodexDemoShot(client, now);
            case GACHA_CODEX_PAGE2_DEMO_SHOT -> tickGachaCodexPage2DemoShot(client, now);
            case GACHA_CODEX_PAGE3_DEMO_SHOT -> tickGachaCodexPage3DemoShot(client, now);
            case GACHA_HISTORY_PAGE2_SHOT -> tickGachaHistoryPage2Shot(client, now);
            case GACHA_NARROW_DEMO_SHOT -> tickGachaNarrowDemoShot(client, now);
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
        if (CombatHudState.get().snapshot().isEmpty() && subTicks < 35) {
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
                throw new IllegalStateException("Failed to ensure LIFE mode");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "fugujobs grant " + user + " 15000");
        sendCommand(client, "clear " + user);
        clearVanillaToasts(client);
        clearClientChat(client);
        seedIndex = 0;
        subTicks = 0;
        tickWait = 10;
        phase = Phase.SEED_AUCTION_STEP;
    }

    private void tickSeedAuctionStep(Minecraft client) {
        // Seed 4 varied listings into the permanent Auction House, then hold a netherite sword for quick-post shot.
        switch (seedIndex) {
            case 0 -> {
                sendCommand(client, "item replace entity " + user + " weapon.mainhand with minecraft:diamond_sword 1");
                tickWait = 5;
            }
            case 1 -> {
                sendCommand(client, "enchant " + user + " minecraft:sharpness 5");
                tickWait = 5;
            }
            case 2 -> {
                sendCommand(client, "auction post 250 850 24h");
                tickWait = 8;
            }
            case 3 -> {
                sendCommand(client, "item replace entity " + user + " weapon.mainhand with minecraft:netherite_pickaxe 1");
                tickWait = 5;
            }
            case 4 -> {
                sendCommand(client, "enchant " + user + " minecraft:efficiency 5");
                tickWait = 5;
            }
            case 5 -> {
                sendCommand(client, "auction post 400 1200 48h");
                tickWait = 8;
            }
            case 6 -> {
                sendCommand(client, "item replace entity " + user + " weapon.mainhand with minecraft:totem_of_undying 1");
                tickWait = 5;
            }
            case 7 -> {
                sendCommand(client, "auction post 300 950 24h");
                tickWait = 8;
            }
            case 8 -> {
                sendCommand(client, "item replace entity " + user + " weapon.mainhand with minecraft:diamond_chestplate 1");
                tickWait = 5;
            }
            case 9 -> {
                sendCommand(client, "enchant " + user + " minecraft:protection 4");
                tickWait = 5;
            }
            case 10 -> {
                sendCommand(client, "auction post 200 650 24h");
                tickWait = 8;
            }
            case 11 -> {
                sendCommand(client, "item replace entity " + user + " weapon.mainhand with minecraft:netherite_sword 1");
                tickWait = 5;
            }
            case 12 -> {
                sendCommand(client, "enchant " + user + " minecraft:sharpness 5");
                tickWait = 6;
            }
            default -> {
                clearVanillaToasts(client);
                clearClientChat(client);
                sendCommand(client, "auction");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.AUCTION_OPEN_WAIT;
                return;
            }
        }
        seedIndex++;
    }

    private void tickAuctionOpenWait(Minecraft client) {
        Screen active = client.gui.screen();
        AuctionSnapshot snap = AuctionClientState.get().snapshot();
        if (!(active instanceof FuguAuctionScreen screen)
                || snap == null
                || !snap.open()
                || snap.listings().isEmpty()) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "auction");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "FuguAuctionScreen did not open with listings (screen="
                                + (active == null ? "null" : active.getClass().getSimpleName())
                                + " listings="
                                + (snap == null ? -1 : snap.listings().size())
                                + ")");
            }
            return;
        }
        auctionListingsObserved = snap.listings().size();
        screen.selectFirstListingForTest();
        subTicks = 0;
        tickWait = 5;
        phase = Phase.AUCTION_BROWSE_SHOT;
    }

    private void tickAuctionBrowseShot(Minecraft client, long now) {
        FuguAuctionScreen screen = requireAuctionScreen(client);
        AuctionSnapshot snap = AuctionClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "01-auction-browse.png");
        recordPass(
                "auction_browse",
                "listings=" + snap.listings().size() + " myActive=" + snap.myActiveCount(),
                now);
        screen.setPostModeForTest(true);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.AUCTION_POST_FORM_SHOT;
    }

    private void tickAuctionPostFormShot(Minecraft client, long now) {
        FuguAuctionScreen screen = requireAuctionScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-auction-post-form.png");
        recordPass("auction_post_form", "quick-post form rendered", now);
        screen.setPostModeForTest(false);
        screen.selectTabForTest(AuctionSnapshot.TAB_MINE);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.AUCTION_MINE_WAIT;
    }

    private void tickAuctionMineWait(Minecraft client) {
        FuguAuctionScreen screen = requireAuctionScreen(client);
        AuctionSnapshot snap = AuctionClientState.get().snapshot();
        if (snap == null || !AuctionSnapshot.TAB_MINE.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                AuctionNetworking.tab(AuctionSnapshot.TAB_MINE);
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Auction MINE tab did not load");
            }
            return;
        }
        cancelQueue.clear();
        for (AuctionSnapshot.ListingView lv : snap.listings()) {
            if (lv != null && lv.id() != null && !lv.id().isBlank()) {
                cancelQueue.add(lv.id());
            }
        }
        screen.selectFirstListingForTest();
        subTicks = 0;
        tickWait = 5;
        phase = Phase.AUCTION_MINE_SHOT;
    }

    private void tickAuctionMineShot(Minecraft client, long now) {
        FuguAuctionScreen screen = requireAuctionScreen(client);
        AuctionSnapshot snap = AuctionClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "03-auction-mine.png");
        recordPass("auction_mine", "myListings=" + snap.listings().size(), now);
        screen.selectTabForTest(AuctionSnapshot.TAB_HISTORY);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.AUCTION_HISTORY_WAIT;
    }

    private void tickAuctionHistoryWait(Minecraft client) {
        requireAuctionScreen(client);
        AuctionSnapshot snap = AuctionClientState.get().snapshot();
        if (snap == null || !AuctionSnapshot.TAB_HISTORY.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                AuctionNetworking.tab(AuctionSnapshot.TAB_HISTORY);
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Auction HISTORY tab did not load");
            }
            return;
        }
        subTicks = 0;
        tickWait = 5;
        phase = Phase.AUCTION_HISTORY_SHOT;
    }

    private void tickAuctionHistoryShot(Minecraft client, long now) {
        requireAuctionScreen(client);
        AuctionSnapshot snap = AuctionClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "04-auction-history.png");
        recordPass("auction_history", "historyCount=" + snap.history().size(), now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.AUCTION_CLEANUP_LISTINGS;
    }

    private void tickAuctionCleanupListings(Minecraft client) {
        if (!cancelQueue.isEmpty()) {
            String id = cancelQueue.remove(0);
            AuctionNetworking.cancel(id);
            tickWait = 5;
            return;
        }
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.GACHA_SEED_AND_OPEN;
    }

    private void tickGachaSeedAndOpen(Minecraft client) {
        sendCommand(client, "clear " + user);
        sendCommand(client, "gacha ticket give common 12");
        sendCommand(client, "gacha ticket give rare 5");
        sendCommand(client, "gacha ticket give epic 3");
        sendCommand(client, "gacha ticket give legendary 2");
        sendCommand(client, "gacha ticket give gokujo 1");
        sendCommand(client, "gacha pity set common 6");
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 12;
        phase = Phase.GACHA_OPEN_WAIT;
    }

    private void tickGachaOpenWait(Minecraft client) {
        Screen active = client.gui.screen();
        GachaSnapshot snap = GachaClientState.get().snapshot();
        if (!(active instanceof FuguGachaScreen) || snap == null || !snap.open()) {
            if (subTicks == 0 || subTicks == 25) {
                sendCommand(client, "gacha");
            }
            subTicks++;
            if (subTicks > 85) {
                throw new IllegalStateException(
                        "FuguGachaScreen did not open (screen="
                                + (active == null ? "null" : active.getClass().getSimpleName())
                                + ")");
            }
            return;
        }
        subTicks = 0;
        tickWait = 6;
        phase = Phase.GACHA_IDLE_SHOT;
    }

    private void tickGachaIdleShot(Minecraft client, long now) {
        requireGachaScreen(client);
        GachaSnapshot snap = GachaClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "05-gacha-shrine-idle.png");
        recordPass(
                "gacha_shrine_idle",
                "tickets=" + snap.tickets().size() + " pity=" + snap.pityCount() + "/" + snap.pityThreshold(),
                now);
        preGachaEventId = snap.eventId();
        GachaNetworking.openMulti("COMMON", 10);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.GACHA_LIVE_MULTI_WAIT;
    }

    private void tickGachaLiveMultiWait(Minecraft client) {
        requireGachaScreen(client);
        GachaSnapshot snap = GachaClientState.get().snapshot();
        if (snap == null || snap.eventId() <= preGachaEventId || snap.outcomes().size() < 10) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Live 10-pull did not produce outcomes (eventId="
                                + (snap == null ? -1 : snap.eventId())
                                + " outcomes="
                                + (snap == null ? -1 : snap.outcomes().size())
                                + ")");
            }
            return;
        }
        liveGachaOutcomesObserved = snap.outcomes().size();
        // Wait ~2.6s for spinning + fakeout animation to settle cleanly into REVEAL gallery
        subTicks = 0;
        tickWait = 54;
        phase = Phase.GACHA_LIVE_MULTI_SHOT;
    }

    private void tickGachaLiveMultiShot(Minecraft client, long now) {
        FuguGachaScreen screen = requireGachaScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "06-gacha-live-10pull.png");
        recordPass("gacha_live_10pull", "outcomes=" + liveGachaOutcomesObserved, now);
        screen.triggerDemoSingleRevealForTest("MYTHIC", true);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.GACHA_MYTHIC_REVEAL_SHOT;
    }

    private void tickGachaMythicRevealShot(Minecraft client, long now) {
        FuguGachaScreen screen = requireGachaScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "07-gacha-mythic-reveal.png");
        recordPass("gacha_mythic_reveal", "single spotlight + fakeout particles rendered", now);
        screen.triggerDemoMultiRevealForTest();
        subTicks = 0;
        tickWait = 8;
        phase = Phase.GACHA_BONUS_GALLERY_SHOT;
    }

    private void tickGachaBonusGalleryShot(Minecraft client, long now) {
        requireGachaScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "08-gacha-bonus-gallery.png");
        recordPass("gacha_bonus_gallery", "5x2 + free bonus gallery rendered", now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GACHA_DROP_PITY_LIVE_SHOT;
    }

    /**
     * B-248 mode 09 (live): switches to the drop-pity tab, waits exactly one frame (next tick) so
     * the switch has rendered once, then dumps the accepted real S2C snapshot to
     * {@code 09-gacha-drop-pity-s2c.json} and photographs the tab. The JSON (playerUuid, runId,
     * present/enabled flag, and all five routes with current streak + threshold) is correlated
     * with the ledger dump by the verify wrapper. {@code dropPitiesPresent == false} is a hard
     * failure after the JSON is still written for diagnosis.
     */
    private void tickGachaDropPityLiveShot(Minecraft client, long now) throws IOException {
        FuguGachaScreen screen = requireGachaScreen(client);
        GachaSnapshot snap = GachaClientState.get().snapshot();
        if (!dropPityTabSwitched) {
            if (snap == null || !snap.dropPitiesPresent()) {
                writeDropPityS2cJson(client, snap);
                throw new IllegalStateException(
                        "09 drop pity: dropPitiesPresent=false (playerUuid="
                                + playerUuidOf(client)
                                + " seq="
                                + (snap == null ? -1 : snap.seq())
                                + " epoch="
                                + (snap == null ? -1 : snap.connectionEpoch())
                                + " gen="
                                + (snap == null ? -1 : snap.screenGen())
                                + ")");
            }
            screen.showDropPityTabForTest();
            // Park the cursor in the corner before the one-frame settle so no native tooltip
            // is rendered over the drop-pity tab in the 09 shot.
            parkCursorTopLeft(client);
            dropPityTabSwitched = true;
            tickWait = 1; // exactly one frame: JSON dump + screenshot happen on the next tick
            return;
        }
        // Next tick after the tab switch: re-read the accepted snapshot, dump, then shoot.
        if (snap == null || !snap.dropPitiesPresent()) {
            writeDropPityS2cJson(client, snap);
            throw new IllegalStateException(
                    "09 drop pity: dropPitiesPresent=false after tab switch (playerUuid="
                            + playerUuidOf(client)
                            + " runId="
                            + botRunId()
                            + " seq="
                            + (snap == null ? -1 : snap.seq())
                            + ")");
        }
        writeDropPityS2cJson(client, snap);
        parkCursorTopLeft(client);
        captureScreenshot(client, "09-gacha-drop-pity-live.png");
        recordPass(
                "gacha_drop_pity_live",
                "present="
                        + snap.dropPitiesPresent()
                        + " enabled="
                        + snap.dropPityEnabled()
                        + " rows="
                        + snap.dropPities().size()
                        + " playerUuid="
                        + playerUuidOf(client)
                        + " runId="
                        + botRunId()
                        + " epoch="
                        + snap.connectionEpoch()
                        + " gen="
                        + snap.screenGen(),
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GACHA_HISTORY_DEMO_SHOT;
    }

    /**
     * B-279 mode 11 (demo history page 1, DEMO_VISUAL_ONLY): injects demo history/codex rows
     * into the screen-local snapshot, switches to the history/codex tab on its history
     * sub-page, settles two ticks, then photographs the first history page (10 rows).
     */
    private void tickGachaHistoryDemoShot(Minecraft client, long now) {
        FuguGachaScreen screen = requireGachaScreen(client);
        if (!historyDemoSwitched) {
            screen.triggerDemoHistoryCodexForTest();
            screen.showHistoryTabForTest();
            parkCursorTopLeft(client);
            historyDemoSwitched = true;
            tickWait = 2;
            return;
        }
        parkCursorTopLeft(client);
        captureScreenshot(client, "11-gacha-history.png");
        recordPass(
                "gacha_history_demo",
                "historyTab page=" + screen.historyPageForTest() + " (demo rows, 10/page)",
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GACHA_CODEX_DEMO_SHOT;
    }

    /** B-279 mode 12 (demo codex page 1): switches to the codex sub-page, settles, then shoots. */
    private void tickGachaCodexDemoShot(Minecraft client, long now) {
        FuguGachaScreen screen = requireGachaScreen(client);
        if (!codexDemoSwitched) {
            screen.showCodexTabForTest();
            parkCursorTopLeft(client);
            codexDemoSwitched = true;
            tickWait = 2;
            return;
        }
        parkCursorTopLeft(client);
        captureScreenshot(client, "12-gacha-codex.png");
        recordPass(
                "gacha_codex_demo",
                "codexTab page=" + screen.codexPageForTest() + " (rarity bands + gokujo + collected)",
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GACHA_CODEX_PAGE2_DEMO_SHOT;
    }

    /**
     * B-279 Fix-4 mode 12b (demo codex page 2): steps the codex pager once, settles, then shoots.
     * Fails closed when the demo data does not reach page 2 (the page index would not advance).
     * The {@code 12b-} file is an optional visual-QA cut; {@code real-client-test.ps1} does not
     * gate on it and shots 01-13 keep their names and meanings.
     */
    private void tickGachaCodexPage2DemoShot(Minecraft client, long now) {
        FuguGachaScreen screen = requireGachaScreen(client);
        if (!codexPage2Switched) {
            screen.showCodexTabForTest();
            screen.nextCodexPageForTest();
            parkCursorTopLeft(client);
            codexPage2Switched = true;
            tickWait = 2;
            return;
        }
        if (screen.codexPageForTest() != 1) {
            throw new IllegalStateException(
                    "12b codex page 2: demo codex did not reach page 2 (page="
                            + screen.codexPageForTest()
                            + ", expected 1)");
        }
        parkCursorTopLeft(client);
        captureScreenshot(client, "12b-gacha-codex-page2.png");
        recordPass(
                "gacha_codex_page2_demo",
                "codexTab page=" + screen.codexPageForTest() + " (gokujo marks + collected headings)",
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GACHA_CODEX_PAGE3_DEMO_SHOT;
    }

    /**
     * B-279 Fix-4 mode 12c (demo codex page 3): resets to codex page 1, steps twice, settles,
     * then shoots. Fails closed when the demo data does not reach page 3. Optional cut like 12b.
     */
    private void tickGachaCodexPage3DemoShot(Minecraft client, long now) {
        FuguGachaScreen screen = requireGachaScreen(client);
        if (!codexPage3Switched) {
            screen.showCodexTabForTest();
            screen.nextCodexPageForTest();
            screen.nextCodexPageForTest();
            parkCursorTopLeft(client);
            codexPage3Switched = true;
            tickWait = 2;
            return;
        }
        if (screen.codexPageForTest() != 2) {
            throw new IllegalStateException(
                    "12c codex page 3: demo codex did not reach page 3 (page="
                            + screen.codexPageForTest()
                            + ", expected 2)");
        }
        parkCursorTopLeft(client);
        captureScreenshot(client, "12c-gacha-codex-page3.png");
        recordPass(
                "gacha_codex_page3_demo",
                "codexTab page=" + screen.codexPageForTest() + " (collected uniques remainder)",
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GACHA_HISTORY_PAGE2_SHOT;
    }

    /** B-279 mode 13 (demo history page 2): steps the history pager, settles, then shoots. */
    private void tickGachaHistoryPage2Shot(Minecraft client, long now) {
        FuguGachaScreen screen = requireGachaScreen(client);
        if (!historyPage2Switched) {
            screen.showHistoryTabForTest();
            screen.nextHistoryPageForTest();
            parkCursorTopLeft(client);
            historyPage2Switched = true;
            tickWait = 2;
            return;
        }
        parkCursorTopLeft(client);
        captureScreenshot(client, "13-gacha-history-page2.png");
        recordPass(
                "gacha_history_page2_demo",
                "historyTab page=" + screen.historyPageForTest() + " (pager stepped)",
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GACHA_NARROW_DEMO_SHOT;
    }

    /**
     * B-248 mode 10 (demo narrow layout, DEMO_VISUAL_ONLY): applies {@code setWindowed(720,452)}
     * (only when the window is not already that size), forces {@code setGuiScale(2)} once the
     * framebuffer is 720x452 (the normal automatic GUI-scale calculation clamps to scale 1
     * because 452 is below its minimum logical height), and {@code resize(360,226)}, settles one
     * tick, then asserts the real window size, the GUI scale, the GUI-scaled logical dimensions,
     * and the screen logical size are exactly {@code 720x452 @ scale 2 == 360x226} before the
     * demo-multi shot. A bounded settle (max 10 retries, re-applying the resize each tick)
     * absorbs GLFW size-event latency; it still fails closed with every measured dimension if
     * the target size never materialises. Once settled, the demo reveal is triggered (with the
     * cursor parked in the corner so no tooltip covers the bottom buttons) and the shot is
     * taken three ticks later, after the dimensions are re-asserted, so the captured frame
     * shows the rendered multi reveal rather than the previous (drop-pity tab) frame.
     */
    private void tickGachaNarrowDemoShot(Minecraft client, long now) {
        FuguGachaScreen screen = requireGachaScreen(client);
        Window window = client.getWindow();
        if (!narrowResizeApplied) {
            if (window != null) {
                if (window.getScreenWidth() != 720 || window.getScreenHeight() != 452) {
                    window.setWindowed(720, 452);
                } else if (window.getGuiScale() != 2) {
                    window.setGuiScale(2);
                }
            }
            screen.resize(360, 226);
            narrowResizeApplied = true;
            subTicks = 0;
            tickWait = 1;
            return;
        }
        int windowW = window == null ? -1 : window.getScreenWidth();
        int windowH = window == null ? -1 : window.getScreenHeight();
        int guiScale = window == null ? -1 : window.getGuiScale();
        int guiW = window == null ? -1 : window.getGuiScaledWidth();
        int guiH = window == null ? -1 : window.getGuiScaledHeight();
        int logicalW = screen.logicalWidthForTest();
        int logicalH = screen.logicalHeightForTest();
        boolean settled =
                windowW == 720
                        && windowH == 452
                        && guiScale == 2
                        && guiW == 360
                        && guiH == 226
                        && logicalW == 360
                        && logicalH == 226;
        if (!settled) {
            if (subTicks < 10) {
                subTicks++;
                if (window != null) {
                    if (windowW != 720 || windowH != 452) {
                        window.setWindowed(720, 452);
                    } else if (guiScale != 2) {
                        window.setGuiScale(2);
                    }
                }
                screen.resize(360, 226);
                tickWait = 1;
                return;
            }
            throw new IllegalStateException(
                    "Narrow demo dimensions mismatch: window="
                            + windowW
                            + "x"
                            + windowH
                            + " guiScale="
                            + guiScale
                            + " guiScaled="
                            + guiW
                            + "x"
                            + guiH
                            + " logical="
                            + logicalW
                            + "x"
                            + logicalH
                            + " (expected window=720x452 guiScale=2 guiScaled=360x226 logical=360x226)");
        }
        if (!narrowDemoTriggered) {
            // Stage 1 (settled tick): park the cursor, start the demo reveal, then wait a few
            // frames. Capturing in this same tick would photograph the previous frame.
            screen.resize(360, 226);
            parkCursorTopLeft(client);
            screen.triggerDemoMultiRevealForTest();
            narrowDemoTriggered = true;
            tickWait = 3;
            return;
        }
        // Stage 2 (reached tick): dimensions were re-asserted above; the reveal has rendered
        // and no tooltip is showing, so this frame is the intended narrow-layout demo shot.
        captureScreenshot(client, "10-gacha-narrow-layout.png");
        recordPass(
                "gacha_narrow_layout",
                "window="
                        + windowW
                        + "x"
                        + windowH
                        + " guiScale="
                        + guiScale
                        + " guiScaled="
                        + guiW
                        + "x"
                        + guiH
                        + " logical="
                        + logicalW
                        + "x"
                        + logicalH
                        + " panelH="
                        + (screen.layoutForTest() == null ? -1 : screen.layoutForTest().panelH()),
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CLEANUP;
    }

    /** Canonical B-248 drop-pity routes, always dumped in this order (09 correlation). */
    private static final String[] DROP_PITY_SOURCES = {
        "CHEST", "SILK", "FISHING", "CRAZY_MOB", "SLOT"
    };

    /** Logged-in player UUID for 09 ledger correlation (empty only when no player is loaded). */
    private static String playerUuidOf(Minecraft client) {
        return client != null && client.player != null && client.player.getUUID() != null
                ? client.player.getUUID().toString()
                : "";
    }

    /**
     * Run identifier for 09 correlation: {@code fugu.bot.runId} system property, else the
     * {@code FUGU_BOT_RUN_ID} / {@code FUGU_RUN_ID} / {@code FUGU_B248_RUN_ID} environment
     * variables, else a fixed scenario-plus-start-time identifier unique to this bot process.
     */
    private String botRunId() {
        String prop = System.getProperty("fugu.bot.runId", "").trim();
        if (!prop.isEmpty()) {
            return prop;
        }
        String env = System.getenv("FUGU_BOT_RUN_ID");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        env = System.getenv("FUGU_RUN_ID");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        env = System.getenv("FUGU_B248_RUN_ID");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        return "auction-gacha-ui-" + startedAtMs;
    }

    private void writeDropPityS2cJson(Minecraft client, GachaSnapshot snap) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Path out = dir.resolve("09-gacha-drop-pity-s2c.json");
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\n");
        sb.append("  \"playerUuid\": \"").append(escapeJson(playerUuidOf(client))).append("\",\n");
        sb.append("  \"runId\": \"").append(escapeJson(botRunId())).append("\",\n");
        sb.append("  \"open\": ").append(snap != null && snap.open()).append(",\n");
        sb.append("  \"seq\": ").append(snap == null ? 0 : snap.seq()).append(",\n");
        sb.append("  \"connectionEpoch\": ")
                .append(snap == null ? 0 : snap.connectionEpoch())
                .append(",\n");
        sb.append("  \"screenGen\": ").append(snap == null ? 0 : snap.screenGen()).append(",\n");
        sb.append("  \"dropPitiesPresent\": ")
                .append(snap != null && snap.dropPitiesPresent())
                .append(",\n");
        sb.append("  \"dropPityEnabled\": ")
                .append(snap != null && snap.dropPityEnabled())
                .append(",\n");
        sb.append("  \"upsidePityInclusive\": ")
                .append(snap != null && snap.upsidePityInclusive())
                .append(",\n");
        sb.append("  \"pityCount\": ").append(snap == null ? 0 : snap.pityCount()).append(",\n");
        sb.append("  \"pityThreshold\": ")
                .append(snap == null ? 0 : snap.pityThreshold())
                .append(",\n");
        sb.append("  \"activeSessionId\": \"")
                .append(escapeJson(snap == null ? "" : snap.activeSessionId()))
                .append("\",\n");
        sb.append("  \"activeSessionVersion\": ")
                .append(snap == null ? -1 : snap.activeSessionVersion())
                .append(",\n");
        sb.append("  \"rerollFullCostMinor\": ")
                .append(snap == null ? -1 : snap.rerollFullCostMinor())
                .append(",\n");
        // All five canonical routes are always emitted (missStreak/threshold = -1 when the
        // server did not present that route), so the verify wrapper can correlate per-source
        // values against the ledger dump without guessing which rows were present.
        sb.append("  \"dropPities\": [");
        for (int i = 0; i < DROP_PITY_SOURCES.length; i++) {
            String source = DROP_PITY_SOURCES[i];
            GachaSnapshot.DropPity p = snap == null ? null : snap.dropPityFor(source);
            if (i > 0) {
                sb.append(", ");
            }
            sb.append("{\"source\": \"")
                    .append(escapeJson(source))
                    .append("\", \"missStreak\": ")
                    .append(p == null ? -1 : p.missStreak())
                    .append(", \"threshold\": ")
                    .append(p == null ? -1 : p.threshold())
                    .append('}');
        }
        sb.append("],\n");
        sb.append("  \"dropPityBySource\": {");
        for (int i = 0; i < DROP_PITY_SOURCES.length; i++) {
            String source = DROP_PITY_SOURCES[i];
            GachaSnapshot.DropPity p = snap == null ? null : snap.dropPityFor(source);
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('"').append(escapeJson(source)).append("\": {\"missStreak\": ")
                    .append(p == null ? -1 : p.missStreak())
                    .append(", \"threshold\": ")
                    .append(p == null ? -1 : p.threshold())
                    .append('}');
        }
        sb.append("}\n}\n");
        Files.writeString(out, sb.toString(), StandardCharsets.UTF_8);
    }

    private void tickCleanup(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "clear " + user);
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass(
                "cleanup",
                "auctionListings="
                        + auctionListingsObserved
                        + " liveGachaOutcomes="
                        + liveGachaOutcomesObserved,
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private FuguAuctionScreen requireAuctionScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguAuctionScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguAuctionScreen at phase="
                        + phase
                        + ", actual="
                        + (client.gui.screen() == null
                                ? "null"
                                : client.gui.screen().getClass().getSimpleName()));
    }

    private FuguGachaScreen requireGachaScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguGachaScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguGachaScreen at phase="
                        + phase
                        + ", actual="
                        + (client.gui.screen() == null
                                ? "null"
                                : client.gui.screen().getClass().getSimpleName()));
    }

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    /**
     * Parks the cursor at the top-left corner (raw 4,4) so no native tooltip is rendered over
     * the shot. Mirrors the {@code parkCursorTopLeft} helpers in the other clientBot scenarios:
     * sets the GLFW cursor, syncs {@code MouseHandler} positions, and notifies the active screen
     * of the new (corner) hover position.
     */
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
        String msg =
                t.getClass().getSimpleName()
                        + ": "
                        + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot auction-gacha-ui failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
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
            if (client.getConnection() != null
                    && client.getConnection().getConnection().isConnected()) {
                client.getConnection()
                        .getConnection()
                        .disconnect(Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
        }
        client.stop();
    }

    private void recordPass(String name, String detail, long now) {
        stepResults.add(
                new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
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
        sb.append("    \"auctionListingsObserved\": ").append(auctionListingsObserved).append(",\n");
        sb.append("    \"liveGachaOutcomesObserved\": ").append(liveGachaOutcomesObserved).append("\n");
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
