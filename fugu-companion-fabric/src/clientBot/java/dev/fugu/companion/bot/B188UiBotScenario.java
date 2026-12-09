package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.signshop.SignShopClientState;
import dev.fugu.companion.client.signshop.SignShopSnapshot;
import dev.fugu.companion.client.treasury.TreasuryClientState;
import dev.fugu.companion.client.treasury.TreasurySnapshot;
import dev.fugu.companion.fabric.client.signshop.SignShopScreen;
import dev.fugu.companion.fabric.client.treasury.TreasuryTaxScreen;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

/** Automated real-client OpenGL scenario for B-188 Sign-Shop & Tax/Treasury Companion UIs. */
public final class B188UiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;

    private enum Phase {
        JOIN_AND_PREPARE,
        SETUP_CHESTS_AND_SHOPS,
        CREATE_SHOP_1,
        CREATE_SHOP_2,
        SEED_TREASURY,
        OPEN_SIGNSHOP_BROWSE,
        SIGNSHOP_BROWSE_WAIT,
        SIGNSHOP_BROWSE_SHOT,
        SIGNSHOP_MANAGE_WAIT,
        SIGNSHOP_MANAGE_SHOT,
        OPEN_QUICK_CREATE,
        SIGNSHOP_CREATE_WAIT,
        SIGNSHOP_CREATE_SHOT,
        OPEN_TREASURY,
        TREASURY_OVERVIEW_WAIT,
        TREASURY_OVERVIEW_SHOT,
        TREASURY_HISTORY_WAIT,
        TREASURY_HISTORY_SHOT,
        TREASURY_ADMIN_WAIT,
        TREASURY_ADMIN_SHOT,
        CLEANUP_SHOP_1,
        CLEANUP_SHOP_2,
        CLEANUP_FINAL,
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
    private boolean lifeModeSent;
    private int failFlushTicks = -1;

    private int browseShopCount;
    private int myShopCount;
    private long treasuryBalanceObserved;
    private boolean boostActiveObserved;

    public B188UiBotScenario(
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
            case SETUP_CHESTS_AND_SHOPS -> tickSetupChests(client);
            case CREATE_SHOP_1 -> tickCreateShop1(client);
            case CREATE_SHOP_2 -> tickCreateShop2(client);
            case SEED_TREASURY -> tickSeedTreasury(client);
            case OPEN_SIGNSHOP_BROWSE -> tickOpenSignShopBrowse(client);
            case SIGNSHOP_BROWSE_WAIT -> tickSignShopBrowseWait(client);
            case SIGNSHOP_BROWSE_SHOT -> tickSignShopBrowseShot(client, now);
            case SIGNSHOP_MANAGE_WAIT -> tickSignShopManageWait(client);
            case SIGNSHOP_MANAGE_SHOT -> tickSignShopManageShot(client, now);
            case OPEN_QUICK_CREATE -> tickOpenQuickCreate(client);
            case SIGNSHOP_CREATE_WAIT -> tickSignShopCreateWait(client);
            case SIGNSHOP_CREATE_SHOT -> tickSignShopCreateShot(client, now);
            case OPEN_TREASURY -> tickOpenTreasury(client);
            case TREASURY_OVERVIEW_WAIT -> tickTreasuryOverviewWait(client);
            case TREASURY_OVERVIEW_SHOT -> tickTreasuryOverviewShot(client, now);
            case TREASURY_HISTORY_WAIT -> tickTreasuryHistoryWait(client);
            case TREASURY_HISTORY_SHOT -> tickTreasuryHistoryShot(client, now);
            case TREASURY_ADMIN_WAIT -> tickTreasuryAdminWait(client);
            case TREASURY_ADMIN_SHOT -> tickTreasuryAdminShot(client, now);
            case CLEANUP_SHOP_1 -> tickCleanupShop1(client);
            case CLEANUP_SHOP_2 -> tickCleanupShop2(client);
            case CLEANUP_FINAL -> tickCleanupFinal(client);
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
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SETUP_CHESTS_AND_SHOPS;
    }

    private void tickSetupChests(Minecraft client) {
        // Place clean test platform + 3 chests in isolated arena
        sendCommand(client, "fill 9996 149 9998 10004 149 10005 minecraft:stone_bricks");
        sendCommand(client, "fill 9996 150 9998 10004 153 10005 minecraft:air");
        sendCommand(client, "setblock 10000 150 10003 minecraft:chest[facing=north]");
        sendCommand(client, "setblock 10002 150 10003 minecraft:chest[facing=north]");
        sendCommand(client, "setblock 9998 150 10003 minecraft:barrel[facing=north]");
        sendCommand(
                client,
                "data merge block 10000 150 10003 {Items:[{Slot:0b,id:'minecraft:diamond',count:24}]}");
        sendCommand(client, "clear " + user);
        sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond 1");
        sendCommand(client, "item replace entity " + user + " hotbar.1 with minecraft:emerald 1");
        sendCommand(client, "item replace entity " + user + " hotbar.2 with minecraft:golden_apple 1");
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(0);
        }
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 0 22");
        tickWait = 12;
        phase = Phase.CREATE_SHOP_1;
    }

    private void tickCreateShop1(Minecraft client) {
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(0);
        }
        sendCommand(client, "fugushop create 500 販売");
        sendCommand(client, "tp " + user + " 10002.5 150 10000.5 0 22");
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(1);
        }
        tickWait = 10;
        phase = Phase.CREATE_SHOP_2;
    }

    private void tickCreateShop2(Minecraft client) {
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(1);
        }
        sendCommand(client, "fugushop create 300 買取");
        tickWait = 10;
        phase = Phase.SEED_TREASURY;
    }

    private void tickSeedTreasury(Minecraft client) {
        // Grant Jobs income so tax bracket + treasury pool are populated, then activate a short boost
        sendCommand(client, "fugujobs grant " + user + " 60000");
        tickWait = 16;
        phase = Phase.OPEN_SIGNSHOP_BROWSE;
    }

    private void tickOpenSignShopBrowse(Minecraft client) {
        sendCommand(client, "treasury dividend 40");
        sendCommand(client, "treasury grant " + user + " 25 B188デモ還元");
        sendCommand(client, "treasury boost 500 25 30");
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "fugushop");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SIGNSHOP_BROWSE_WAIT;
    }

    private void tickSignShopBrowseWait(Minecraft client) {
        if (!(client.gui.screen() instanceof SignShopScreen screen)
                || !SignShopClientState.get().hasSnapshot()
                || SignShopClientState.get().snapshot().browseEntries().isEmpty()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "fugushop");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("SignShopScreen Browse did not open with shops");
            }
            return;
        }
        browseShopCount = SignShopClientState.get().snapshot().browseEntries().size();
        screen.selectBrowseIndexForTest(0);
        screen.hoverBrowseIndexForTest(0);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SIGNSHOP_BROWSE_SHOT;
    }

    private void tickSignShopBrowseShot(Minecraft client, long now) {
        SignShopScreen screen = requireSignShopScreen(client);
        screen.selectBrowseIndexForTest(0);
        screen.hoverBrowseIndexForTest(0);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-signshop-browse.png");
        recordPass("signshop_browse", "shops=" + browseShopCount, now);
        screen.hoverBrowseIndexForTest(null);
        screen.switchTabForTest(SignShopSnapshot.TAB_MANAGE);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SIGNSHOP_MANAGE_WAIT;
    }

    private void tickSignShopManageWait(Minecraft client) {
        requireSignShopScreen(client);
        SignShopSnapshot snap = SignShopClientState.get().snapshot();
        if (!SignShopSnapshot.TAB_MANAGE.equals(snap.activeTab()) || snap.myShops().isEmpty()) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "SignShopScreen Manage tab did not load (tab="
                                + snap.activeTab()
                                + ", myShops="
                                + snap.myShops().size()
                                + ")");
            }
            return;
        }
        myShopCount = snap.myShops().size();
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SIGNSHOP_MANAGE_SHOT;
    }

    private void tickSignShopManageShot(Minecraft client, long now) {
        requireSignShopScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-signshop-manage.png");
        recordPass("signshop_manage", "myShops=" + myShopCount, now);
        closeCurrentScreen(client);
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(2);
        }
        sendCommand(client, "tp " + user + " 9998.5 150 10000.5 0 22");
        subTicks = 0;
        tickWait = 10;
        phase = Phase.OPEN_QUICK_CREATE;
    }

    private void tickOpenQuickCreate(Minecraft client) {
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(2);
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "fugushop create");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SIGNSHOP_CREATE_WAIT;
    }

    private void tickSignShopCreateWait(Minecraft client) {
        if (!(client.gui.screen() instanceof SignShopScreen screen)
                || !SignShopSnapshot.TAB_CREATE.equals(SignShopClientState.get().snapshot().activeTab())) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "fugushop create");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("SignShopScreen Quick Create mode did not open");
            }
            return;
        }
        screen.setDraftPriceForTest("750");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SIGNSHOP_CREATE_SHOT;
    }

    private void tickSignShopCreateShot(Minecraft client, long now) {
        requireSignShopScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-signshop-quick-create.png");
        recordPass("signshop_quick_create", "draft=golden_apple price=750", now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.OPEN_TREASURY;
    }

    private void tickOpenTreasury(Minecraft client) {
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "treasury");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.TREASURY_OVERVIEW_WAIT;
    }

    private void tickTreasuryOverviewWait(Minecraft client) {
        if (!(client.gui.screen() instanceof TreasuryTaxScreen)
                || !TreasuryClientState.get().hasSnapshot()
                || !TreasurySnapshot.TAB_OVERVIEW.equals(TreasuryClientState.get().snapshot().activeTab())) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "treasury");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("TreasuryTaxScreen Overview did not open");
            }
            return;
        }
        TreasurySnapshot snap = TreasuryClientState.get().snapshot();
        treasuryBalanceObserved = snap.treasuryBalanceMinor();
        boostActiveObserved = snap.boostActive();
        subTicks = 0;
        tickWait = 3;
        phase = Phase.TREASURY_OVERVIEW_SHOT;
    }

    private void tickTreasuryOverviewShot(Minecraft client, long now) {
        TreasuryTaxScreen screen = requireTreasuryScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "04-treasury-overview.png");
        recordPass(
                "treasury_overview",
                "balMinor=" + treasuryBalanceObserved + " boost=" + boostActiveObserved,
                now);
        screen.switchTabForTest(TreasurySnapshot.TAB_HISTORY);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.TREASURY_HISTORY_WAIT;
    }

    private void tickTreasuryHistoryWait(Minecraft client) {
        requireTreasuryScreen(client);
        if (!TreasurySnapshot.TAB_HISTORY.equals(TreasuryClientState.get().snapshot().activeTab())) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("TreasuryTaxScreen History tab did not open");
            }
            return;
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.TREASURY_HISTORY_SHOT;
    }

    private void tickTreasuryHistoryShot(Minecraft client, long now) {
        TreasuryTaxScreen screen = requireTreasuryScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "05-treasury-history.png");
        recordPass(
                "treasury_history",
                "rows=" + TreasuryClientState.get().snapshot().history().size(),
                now);
        screen.switchTabForTest(TreasurySnapshot.TAB_ADMIN);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.TREASURY_ADMIN_WAIT;
    }

    private void tickTreasuryAdminWait(Minecraft client) {
        requireTreasuryScreen(client);
        TreasurySnapshot snap = TreasuryClientState.get().snapshot();
        if (!snap.isAdmin() || !TreasurySnapshot.TAB_ADMIN.equals(snap.activeTab())) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "TreasuryTaxScreen Admin tab did not open (isAdmin="
                                + snap.isAdmin()
                                + ", tab="
                                + snap.activeTab()
                                + ")");
            }
            return;
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.TREASURY_ADMIN_SHOT;
    }

    private void tickTreasuryAdminShot(Minecraft client, long now) {
        requireTreasuryScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "06-treasury-admin.png");
        recordPass("treasury_admin", "isAdmin=true", now);
        closeCurrentScreen(client);
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 0 22");
        tickWait = 8;
        phase = Phase.CLEANUP_SHOP_1;
    }

    private void tickCleanupShop1(Minecraft client) {
        sendCommand(client, "fugushop remove");
        sendCommand(client, "tp " + user + " 10002.5 150 10000.5 0 22");
        tickWait = 8;
        phase = Phase.CLEANUP_SHOP_2;
    }

    private void tickCleanupShop2(Minecraft client) {
        sendCommand(client, "fugushop remove");
        sendCommand(client, "treasury boost stop");
        tickWait = 6;
        phase = Phase.CLEANUP_FINAL;
    }

    private void tickCleanupFinal(Minecraft client) {
        sendCommand(client, "fill 9996 150 9998 10004 153 10005 minecraft:air");
        sendCommand(client, "clear " + user);
        sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(0);
        }
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "test shops, boost, blocks removed and hotbar restored", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private SignShopScreen requireSignShopScreen(Minecraft client) {
        if (client.gui.screen() instanceof SignShopScreen s) {
            return s;
        }
        throw new IllegalStateException(
                "Expected SignShopScreen at phase="
                        + phase
                        + ", actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private TreasuryTaxScreen requireTreasuryScreen(Minecraft client) {
        if (client.gui.screen() instanceof TreasuryTaxScreen s) {
            return s;
        }
        throw new IllegalStateException(
                "Expected TreasuryTaxScreen at phase="
                        + phase
                        + ", actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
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
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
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
            client.getConnection().sendCommand("treasury boost stop");
            client.getConnection().sendCommand("fill 9996 150 9998 10004 153 10005 minecraft:air");
            client.getConnection().sendCommand("clear " + user);
            client.getConnection()
                    .sendCommand("item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
        } catch (Throwable ignored) {
            // best effort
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
            // best effort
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
                                new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), size));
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
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("scenario", scenario);
        root.put("pass", "PASS".equals(status));
        root.put("status", status);
        root.put("user", user);
        root.put("target", host + ":" + port);
        root.put("error", error);
        root.put("startedAtMs", startedAtMs);
        root.put("finishedAtMs", now);
        root.put("elapsedMs", Math.max(0L, now - startedAtMs));
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("browseShopCount", browseShopCount);
        metrics.put("myShopCount", myShopCount);
        metrics.put("treasuryBalanceObserved", treasuryBalanceObserved);
        metrics.put("boostActiveObserved", boostActiveObserved);
        root.put("metrics", metrics);
        List<Map<String, Object>> steps = new ArrayList<>();
        for (StepResult s : stepResults) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", s.name());
            row.put("status", s.status());
            row.put("detail", s.detail());
            row.put("durationMs", s.durationMs());
            steps.add(row);
        }
        root.put("steps", steps);
        List<Map<String, Object>> shots = new ArrayList<>();
        for (ScreenshotRecord sc : screenshots) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", sc.name());
            row.put("path", sc.path());
            row.put("bytes", sc.bytes());
            shots.add(row);
        }
        root.put("screenshots", shots);
        Gson gson = new GsonBuilder().serializeNulls().setPrettyPrinting().create();
        Files.writeString(reportPath, gson.toJson(root), StandardCharsets.UTF_8);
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

}
