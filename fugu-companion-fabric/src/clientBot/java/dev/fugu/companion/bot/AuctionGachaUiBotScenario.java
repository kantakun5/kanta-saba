package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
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
 * Automated real-client OpenGL scenario for B-177 Dedicated Auction House & Gacha Companion UIs.
 * Exercises live FAH1/FAA1 and FGC1/FGK1 packets against a real Paper verify server.
 */
public final class AuctionGachaUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;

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
        phase = Phase.CLEANUP;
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
