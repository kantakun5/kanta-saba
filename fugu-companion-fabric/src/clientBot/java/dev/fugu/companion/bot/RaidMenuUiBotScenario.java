package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.raid.RaidCodexCatalog;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.Rect;
import dev.fugu.companion.client.raid.RaidUiSnapshot;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.companion.fabric.client.hub.HubNetworking;
import dev.fugu.companion.fabric.client.raid.FuguRaidScreen;
import dev.fugu.companion.fabric.client.raid.RaidUiNetworking;
import dev.fugu.companion.fabric.hub.HubMenuModel;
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
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated 9-cut real-client OpenGL verification scenario for B-213:
 * /menu raid_status + op_raid panels, FuguRaidScreen Tabs 0..4 (Sortie, Party, Stats, Codex with
 * B-198 resource pack textures, OP Admin), ← メニュー roundtrip, and classic /raid chest GUI.
 */
public final class RaidMenuUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 9;
    private static final int CODEX_SINGULARITY_INDEX = 24;

    private enum Phase {
        JOIN_AND_PREPARE,
        CUT01_OPEN_MENU_WAIT,
        CUT01_WAIT_RAID_STATUS_PANEL,
        CUT01_SHOT,
        CUT02_SWITCH_ADMIN,
        CUT02_WAIT_OP_RAID_PANEL,
        CUT02_SHOT,
        CUT03_TRIGGER_OPEN_UI,
        CUT03_WAIT_RAID_UI,
        CUT03_SHOT,
        CUT04_PARTY_CREATE,
        CUT04_WAIT_IN_PARTY,
        CUT04_WAIT_PARTY_READY,
        CUT04_SHOT,
        CUT04_PARTY_LEAVE_WAIT,
        CUT05_STATS_SWITCH,
        CUT05_SHOT,
        CUT06_CODEX_SWITCH,
        CUT06_SHOT,
        CUT07_OP_SWITCH,
        CUT07_SHOT,
        CUT08_CLICK_BACK_TO_MENU,
        CUT08_WAIT_MENU_RETURN,
        CUT08_SHOT,
        CUT09_OPEN_CLASSIC_RAID,
        CUT09_WAIT_CLASSIC_CHEST,
        CUT09_SHOT,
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
    private boolean prepSent;
    private boolean partyReadySent;
    private int overlayQuietTicks = 0;
    private int packWaitTicks = 0;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public RaidMenuUiBotScenario(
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
            if (acceptPackConfirmIfOpen(client)) {
                return;
            }
            if (client.gui != null && client.gui.overlay() != null) {
                overlayQuietTicks = 0;
                return;
            }
            overlayQuietTicks = Math.min(overlayQuietTicks + 1, 10_000);
            if (overlayQuietTicks < 12) {
                return;
            }
            if (!"raid-menu-ui".equals(scenario)) {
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
            case CUT01_OPEN_MENU_WAIT -> tickCut01OpenMenuWait(client);
            case CUT01_WAIT_RAID_STATUS_PANEL -> tickCut01WaitRaidStatusPanel(client);
            case CUT01_SHOT -> tickCut01Shot(client, now);
            case CUT02_SWITCH_ADMIN -> tickCut02SwitchAdmin(client);
            case CUT02_WAIT_OP_RAID_PANEL -> tickCut02WaitOpRaidPanel(client);
            case CUT02_SHOT -> tickCut02Shot(client, now);
            case CUT03_TRIGGER_OPEN_UI -> tickCut03TriggerOpenUi(client);
            case CUT03_WAIT_RAID_UI -> tickCut03WaitRaidUi(client);
            case CUT03_SHOT -> tickCut03Shot(client, now);
            case CUT04_PARTY_CREATE -> tickCut04PartyCreate(client);
            case CUT04_WAIT_IN_PARTY -> tickCut04WaitInParty(client);
            case CUT04_WAIT_PARTY_READY -> tickCut04WaitPartyReady(client);
            case CUT04_SHOT -> tickCut04Shot(client, now);
            case CUT04_PARTY_LEAVE_WAIT -> tickCut04PartyLeaveWait(client);
            case CUT05_STATS_SWITCH -> tickCut05StatsSwitch(client);
            case CUT05_SHOT -> tickCut05Shot(client, now);
            case CUT06_CODEX_SWITCH -> tickCut06CodexSwitch(client);
            case CUT06_SHOT -> tickCut06Shot(client, now);
            case CUT07_OP_SWITCH -> tickCut07OpSwitch(client);
            case CUT07_SHOT -> tickCut07Shot(client, now);
            case CUT08_CLICK_BACK_TO_MENU -> tickCut08ClickBackToMenu(client);
            case CUT08_WAIT_MENU_RETURN -> tickCut08WaitMenuReturn(client);
            case CUT08_SHOT -> tickCut08Shot(client, now);
            case CUT09_OPEN_CLASSIC_RAID -> tickCut09OpenClassicRaid(client);
            case CUT09_WAIT_CLASSIC_CHEST -> tickCut09WaitClassicChest(client);
            case CUT09_SHOT -> tickCut09Shot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.getConnection() == null
                || client.gui.screen() != null
                || !HubClientMod.state().isServerSupported()) {
            return;
        }
        if (!isRaidResourcePackLoaded(client) || overlayQuietTicks < 70) {
            packWaitTicks++;
            if (packWaitTicks > 800) {
                throw new IllegalStateException(
                        "Timed out waiting for raid resource pack & quiet overlay (loaded="
                                + isRaidResourcePackLoaded(client)
                                + ", overlayQuietTicks="
                                + overlayQuietTicks
                                + ")");
            }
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
                throw new IllegalStateException("Failed to enter LIFE mode before raid-menu-ui");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        client.options.setCameraType(CameraType.FIRST_PERSON);
        client.options.keyPlayerList.setDown(false);

        if (!prepSent) {
            sendCommand(client, "raid end");
            sendCommand(client, "raid resetcd " + user);
            sendCommand(client, "raid party leave");
            prepSent = true;
            subTicks = 0;
            tickWait = 10;
            return;
        }

        clearClientChat(client);
        clearVanillaToasts(client);
        HubClientMod.requestOpenMenu(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT01_OPEN_MENU_WAIT;
    }

    private void tickCut01OpenMenuWait(Minecraft client) {
        if (!(client.gui.screen() instanceof HubMenuScreen screen) || HubClientMod.state().snapshot() == null) {
            subTicks++;
            if (subTicks == 20 || subTicks == 45) {
                HubClientMod.requestOpenMenu(client);
            }
            if (subTicks > 100) {
                throw new IllegalStateException("HubMenuScreen did not open on requestOpenMenu");
            }
            return;
        }
        if (!"adventure".equals(HubClientMod.state().activeTab())) {
            screen.selectTabForTest("adventure");
        }
        boolean hasRaidStatus =
                HubClientMod.state().visibleEntries().stream()
                        .anyMatch(e -> "raid_status".equals(e.id()));
        if (!hasRaidStatus) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("raid_status entry not visible in /menu adventure tab");
            }
            return;
        }
        screen.selectEntryForTest("raid_status");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT01_WAIT_RAID_STATUS_PANEL;
    }

    private void tickCut01WaitRaidStatusPanel(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        if (view == null
                || !"raid_status".equals(view.entryId())
                || view.sections().isEmpty()
                || view.actions().isEmpty()) {
            subTicks++;
            if (subTicks == 25 || subTicks == 50) {
                HubNetworking.sendInspect("raid_status");
            }
            if (subTicks > 90) {
                throw new IllegalStateException("HubPanelView for raid_status did not load sections/actions");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT01_SHOT;
    }

    private void tickCut01Shot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "01-menu-raid-status.png");
        recordPass("01_menu_raid_status", "HubMenuScreen adventure tab with raid_status inline panel", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT02_SWITCH_ADMIN;
    }

    private void tickCut02SwitchAdmin(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        screen.selectTabForTest("admin");
        boolean hasOpRaid =
                HubClientMod.state().visibleEntries().stream()
                        .anyMatch(e -> "op_raid".equals(e.id()));
        if (!hasOpRaid) {
            throw new IllegalStateException("op_raid entry not visible in /menu admin tab");
        }
        screen.selectEntryForTest("op_raid");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT02_WAIT_OP_RAID_PANEL;
    }

    private void tickCut02WaitOpRaidPanel(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        if (view == null
                || !"op_raid".equals(view.entryId())
                || view.sections().isEmpty()
                || view.actions().isEmpty()) {
            subTicks++;
            if (subTicks == 25 || subTicks == 50) {
                HubNetworking.sendInspect("op_raid");
            }
            if (subTicks > 90) {
                throw new IllegalStateException("HubPanelView for op_raid did not load sections/actions");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT02_SHOT;
    }

    private void tickCut02Shot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "02-menu-op-raid.png");
        recordPass("02_menu_op_raid", "HubMenuScreen admin tab with op_raid inline panel", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT03_TRIGGER_OPEN_UI;
    }

    private void tickCut03TriggerOpenUi(Minecraft client) {
        requireHubScreen(client);
        HubNetworking.sendPanelAction("raid_status", "open_ui", "");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT03_WAIT_RAID_UI;
    }

    private void tickCut03WaitRaidUi(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguRaidScreen raidScreen)) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("FuguRaidScreen did not open from raid_status open_ui action");
            }
            return;
        }
        RaidUiSnapshot snap = raidScreen.snapshot();
        if (!snap.open() || snap.tiers().size() < 4 || !snap.isAdmin()) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "FuguRaidScreen snapshot incomplete (open="
                                + snap.open()
                                + ", tiers="
                                + snap.tiers().size()
                                + ", isAdmin="
                                + snap.isAdmin()
                                + ")");
            }
            return;
        }
        if (raidScreen.activeTab() != 0) {
            raidScreen.selectTab(0);
        }
        moveCursorTo(client, raidScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT03_SHOT;
    }

    private void tickCut03Shot(Minecraft client, long now) {
        FuguRaidScreen raidScreen = requireRaidScreen(client);
        RaidUiSnapshot snap = raidScreen.snapshot();
        captureScreenshot(client, "03-raid-ui-tab0-sortie.png");
        recordPass(
                "03_raid_ui_tab0_sortie",
                "FuguRaidScreen Tab 0 Sortie (tiers=" + snap.tiers().size() + ", admin=" + snap.isAdmin() + ")",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT04_PARTY_CREATE;
    }

    private void tickCut04PartyCreate(Minecraft client) {
        FuguRaidScreen raidScreen = requireRaidScreen(client);
        raidScreen.selectTab(1);
        partyReadySent = false;
        if (!raidScreen.snapshot().inParty()) {
            RaidUiNetworking.partyCreate();
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT04_WAIT_IN_PARTY;
    }

    private void tickCut04WaitInParty(Minecraft client) {
        FuguRaidScreen raidScreen = requireRaidScreen(client);
        RaidUiSnapshot snap = raidScreen.snapshot();
        if (!snap.inParty()) {
            subTicks++;
            if (subTicks == 25) {
                RaidUiNetworking.partyCreate();
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Party did not become active after party_create");
            }
            return;
        }
        if (!snap.partyAllReady() && !partyReadySent) {
            RaidUiNetworking.partyReady();
            partyReadySent = true;
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT04_WAIT_PARTY_READY;
    }

    private void tickCut04WaitPartyReady(Minecraft client) {
        FuguRaidScreen raidScreen = requireRaidScreen(client);
        RaidUiSnapshot snap = raidScreen.snapshot();
        if (!snap.inParty() || !snap.partyAllReady()) {
            subTicks++;
            if (subTicks == 25) {
                RaidUiNetworking.partyReady();
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Party did not become ready (inParty="
                                + snap.inParty()
                                + ", allReady="
                                + snap.partyAllReady()
                                + ")");
            }
            return;
        }
        moveCursorTo(client, raidScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT04_SHOT;
    }

    private void tickCut04Shot(Minecraft client, long now) {
        requireRaidScreen(client);
        captureScreenshot(client, "04-raid-ui-tab1-party.png");
        recordPass("04_raid_ui_tab1_party", "FuguRaidScreen Tab 1 Party created and ready", now);
        RaidUiNetworking.partyLeave();
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT04_PARTY_LEAVE_WAIT;
    }

    private void tickCut04PartyLeaveWait(Minecraft client) {
        FuguRaidScreen raidScreen = requireRaidScreen(client);
        if (raidScreen.snapshot().inParty()) {
            subTicks++;
            if (subTicks == 25) {
                RaidUiNetworking.partyLeave();
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Party did not disband after party_leave");
            }
            return;
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT05_STATS_SWITCH;
    }

    private void tickCut05StatsSwitch(Minecraft client) {
        FuguRaidScreen raidScreen = requireRaidScreen(client);
        raidScreen.selectTab(2);
        moveCursorTo(client, raidScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT05_SHOT;
    }

    private void tickCut05Shot(Minecraft client, long now) {
        requireRaidScreen(client);
        captureScreenshot(client, "05-raid-ui-tab2-stats.png");
        recordPass("05_raid_ui_tab2_stats", "FuguRaidScreen Tab 2 Stats & Top5", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT06_CODEX_SWITCH;
    }

    private void tickCut06CodexSwitch(Minecraft client) {
        FuguRaidScreen raidScreen = requireRaidScreen(client);
        raidScreen.selectTab(3);
        RaidCodexCatalog.CodexEntry expected = RaidCodexCatalog.byFilter(0).get(CODEX_SINGULARITY_INDEX);
        if (!"t5_singularity_core".equals(expected.id())) {
            throw new IllegalStateException(
                    "Expected index " + CODEX_SINGULARITY_INDEX + " to be t5_singularity_core, got " + expected.id());
        }
        raidScreen.selectCodexIndex(CODEX_SINGULARITY_INDEX);
        moveCursorTo(client, raidScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.CUT06_SHOT;
    }

    private void tickCut06Shot(Minecraft client, long now) {
        requireRaidScreen(client);
        captureScreenshot(client, "06-raid-ui-tab3-codex.png");
        recordPass("06_raid_ui_tab3_codex", "FuguRaidScreen Tab 3 Codex showing t5_singularity_core", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT07_OP_SWITCH;
    }

    private void tickCut07OpSwitch(Minecraft client) {
        FuguRaidScreen raidScreen = requireRaidScreen(client);
        RaidUiSnapshot snap = raidScreen.snapshot();
        if (!snap.isAdmin() || snap.adminStatusLine().isBlank() || snap.adminMetricsLine().isBlank()) {
            throw new IllegalStateException(
                    "Admin tab state missing (isAdmin="
                            + snap.isAdmin()
                            + ", status='"
                            + snap.adminStatusLine()
                            + "', metrics='"
                            + snap.adminMetricsLine()
                            + "')");
        }
        raidScreen.selectTab(4);
        moveCursorTo(client, raidScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT07_SHOT;
    }

    private void tickCut07Shot(Minecraft client, long now) {
        requireRaidScreen(client);
        captureScreenshot(client, "07-raid-ui-tab4-op.png");
        recordPass("07_raid_ui_tab4_op", "FuguRaidScreen Tab 4 OP Admin panel", now);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT08_CLICK_BACK_TO_MENU;
    }

    private void tickCut08ClickBackToMenu(Minecraft client) {
        FuguRaidScreen raidScreen = requireRaidScreen(client);
        Rect backRect = raidScreen.layout() != null ? raidScreen.layout().left().backToMenuBtn() : null;
        if (backRect == null || backRect.isEmpty()) {
            throw new IllegalStateException("← メニュー button layout rect is missing or empty");
        }
        double cx = backRect.x() + backRect.width() * 0.5;
        double cy = backRect.y() + backRect.height() * 0.5;
        moveCursorTo(client, raidScreen, cx, cy);
        boolean handled =
                raidScreen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
        if (!handled) {
            throw new IllegalStateException("← メニュー button mouseClicked returned false");
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT08_WAIT_MENU_RETURN;
    }

    private void tickCut08WaitMenuReturn(Minecraft client) {
        if (!(client.gui.screen() instanceof HubMenuScreen screen) || HubClientMod.state().snapshot() == null) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("← メニュー button did not return to HubMenuScreen");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT08_SHOT;
    }

    private void tickCut08Shot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "08-back-to-menu.png");
        recordPass("08_back_to_menu", "Returned from FuguRaidScreen to HubMenuScreen via ← メニュー", now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT09_OPEN_CLASSIC_RAID;
    }

    private void tickCut09OpenClassicRaid(Minecraft client) {
        sendCommand(client, "raid");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT09_WAIT_CLASSIC_CHEST;
    }

    private void tickCut09WaitClassicChest(Minecraft client) {
        Screen active = client.gui.screen();
        if (!(active instanceof AbstractContainerScreen<?> chest)
                || !chest.getTitle().getString().contains("ふぐレイド ロビー")) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "raid");
            }
            if (subTicks > 80) {
                String actualTitle =
                        active instanceof AbstractContainerScreen<?> c ? c.getTitle().getString() : String.valueOf(active);
                throw new IllegalStateException("Classic /raid chest GUI did not open (actual=" + actualTitle + ")");
            }
            return;
        }
        moveCursorTo(client, chest, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT09_SHOT;
    }

    private void tickCut09Shot(Minecraft client, long now) {
        Screen active = client.gui.screen();
        if (!(active instanceof AbstractContainerScreen<?> chest)
                || !chest.getTitle().getString().contains("ふぐレイド ロビー")) {
            throw new IllegalStateException("Classic /raid chest closed unexpectedly before screenshot");
        }
        captureScreenshot(client, "09-classic-raid-chest.png");
        recordPass("09_classic_raid_chest", "Classic /raid chest GUI (" + chest.getTitle().getString() + ")", now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        bestEffortCleanup(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        if (screenshots.size() != EXPECTED_SHOTS) {
            throw new IllegalStateException(
                    "Expected " + EXPECTED_SHOTS + " screenshots, got " + screenshots.size());
        }
        for (ScreenshotRecord shot : screenshots) {
            Path p = Path.of(shot.path());
            if (!Files.isRegularFile(p) || shot.bytes() < MIN_SCREENSHOT_BYTES) {
                throw new IllegalStateException(
                        "Invalid screenshot " + shot.name() + " (bytes=" + shot.bytes() + ")");
            }
        }
        recordPass("cleanup_and_verify", "All 9 screenshots verified (>=10KB) and cleanup sent", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    private static HubMenuScreen requireHubScreen(Minecraft client) {
        if (client.gui.screen() instanceof HubMenuScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected HubMenuScreen, actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private static FuguRaidScreen requireRaidScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguRaidScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguRaidScreen, actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private static boolean isRaidResourcePackLoaded(Minecraft client) {
        if (client == null || client.getResourceManager() == null) {
            return false;
        }
        return client.getResourceManager()
                .getResource(Identifier.fromNamespaceAndPath("fugu_raid", "items/t5_singularity_core.json"))
                .isPresent();
    }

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
            LOG.info("Accepting PackConfirmScreen resource pack via button: {}", chosen.getMessage().getString());
            chosen.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            tickWait = Math.max(tickWait, 130);
            return true;
        }
        return false;
    }

    private static void moveCursorTo(Minecraft client, Screen screen, double guiX, double guiY) {
        if (client == null || screen == null) {
            return;
        }
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = guiX * window.getScreenWidth() / scaledW;
            double rawY = guiY * window.getScreenHeight() / scaledH;
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        try {
            screen.mouseMoved(guiX, guiY);
        } catch (Throwable ignored) {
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

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot raid-menu-ui failed at phase={}: {}", phase, msg, t);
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
        try {
            writeDoneFlag(client, "FAIL");
        } catch (IOException ex) {
            LOG.error("Failed to write done.flag", ex);
        }
        failFlushTicks = 3;
    }

    private void bestEffortCleanup(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.keyPlayerList.setDown(false);
            closeCurrentScreen(client);
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().sendCommand("raid party leave");
                client.getConnection().sendCommand("raid end");
                client.getConnection().sendCommand("raid resetcd " + user);
            }
        } catch (Throwable ignored) {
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

    private void captureScreenshot(Minecraft client, String fileName) {
        if (client.gui != null && client.gui.overlay() != null) {
            throw new IllegalStateException("Overlay active during screenshot " + fileName);
        }
        clearClientChat(client);
        clearVanillaToasts(client);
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

    private void writeDoneFlag(Minecraft client, String status) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("done.flag"),
                "status=" + status + "\nfinishedAtMs=" + System.currentTimeMillis() + "\n",
                StandardCharsets.UTF_8);
    }

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(4096);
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
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append("\n");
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

    private static String escapeJson(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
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
