package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.companion.fabric.client.hub.HubNetworking;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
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
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated real-client OpenGL verification scenario for B-302 minion overhaul (enabled run,
 * V-14 complement): opens {@code /menu} -> economy tab -> {@code minionsell} inline panel with
 * all {@code minion-overhaul.*-enabled} flags true, waits for the 2nd async probe (panel snapshot
 * + milestone summary), then drives select ({@code sl_}) -> upgrade confirm ({@code up_}) ->
 * execute ({@code up_}) -> milestone claim ({@code mt_} / chat mail notice) -> permission
 * gating (the {@code minionsell} entry disappears from {@code /menu} after revoke + deop),
 * photographing each stage.
 *
 * <p>Requires the verify slot prepared by the commander: overhaul flags all true,
 * {@code interval-minutes: 5}, AxMinions migrated, FuguLife installed, a fugubot1-owned lumber
 * minion placed at (10030,150,10000) with forceload, DB actions &gt;= 100, sufficient Core balance.
 * The bot user must be OP (for the {@code /lp permission set ... false} + {@code deop} stage:
 * while OP, LuckPerms keeps {@code hasPermission} true despite the explicit false node, so the
 * deop is required for the entry gating to hide {@code minionsell}). Cleanup always sends the matching
 * {@code permission unset} on both success and failure paths (harmless after deop: it just
 * queues a chat command inside a catch-all; any residue is cleared by the ps1 prep unset).
 */
public final class MinionOverhaulEnabledUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 660_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final Pattern SL_ACTION = Pattern.compile("^sl_[a-z2-7]{26}$");
    private static final Pattern UP_ACTION = Pattern.compile("^up_[a-z2-7]{26}$");
    private static final Pattern MT_ACTION = Pattern.compile("^mt_[a-z2-7]{26}$");
    private static final Pattern CL_ACTION = Pattern.compile("^cl_[a-z2-7]{26}$");
    // Poll budgets in client ticks (20 ticks/sec).
    private static final int OVERHAUL_WAIT_MAX_TICKS = 7200; // 6 minutes (2nd probe lands ~5 min)
    private static final int SELECT_WAIT_MAX_TICKS = 2400; // 120s
    private static final int UPGRADE_WAIT_MAX_TICKS = 1200; // 60s
    private static final int MILESTONE_TYPES_WAIT_MAX_TICKS = 1200; // 60s
    private static final int MILESTONE_CHAT_WAIT_MAX_TICKS = 800; // 40s (spec)
    private static final int PERMISSION_WAIT_MAX_TICKS = 1200; // 60s

    private enum Phase {
        JOIN_AND_PREPARE,
        OPEN_MENU_WAIT,
        WAIT_OVERHAUL_PANEL,
        PANEL_SHOT,
        SELECT_ACT,
        SELECT_WAIT,
        SELECTED_SHOT,
        UP_CONFIRM_ACT,
        UP_CONFIRM_WAIT,
        UP_CONFIRM_SHOT,
        UP_EXECUTE_ACT,
        UP_ACCEPTED_WAIT,
        UP_ACCEPTED_SHOT,
        MILESTONE_DECIDE,
        MILESTONE_START_ACT,
        MILESTONE_TYPES_WAIT,
        MILESTONE_TYPES_SHOT,
        MILESTONE_ISSUE_ACT,
        MILESTONE_CHAT_WAIT,
        MILESTONE_ISSUED_SHOT,
        MILESTONE_EXISTING_SHOT,
        PERM_DENY_ACT,
        PERM_DENY_WAIT,
        PERM_DENY_SHOT,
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
    private int hubWaitTicks;
    private int combatWaitTicks;
    private int lifeWaitTicks;
    private boolean finished;
    private int failFlushTicks = -1;

    private boolean lifeModeSent;
    private int overlayQuietTicks = 0;
    private String panelSummary = "";
    private String lastWaitSummary = "";
    private String selectedSlActionId = "";
    private String upgradeConfirmActionId = "";
    private String upgradeExecuteActionId = "";
    private String milestoneStartActionId = "";
    private String milestoneOptionActionId = "";
    private boolean milestoneExistingState;
    private int permCloseTick = -1;
    private int permLastOpenRequestTick = -999;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public MinionOverhaulEnabledUiBotScenario(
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
            if (!"minion-overhaul-enabled-ui".equals(scenario)) {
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
            case OPEN_MENU_WAIT -> tickOpenMenuWait(client);
            case WAIT_OVERHAUL_PANEL -> tickWaitOverhaulPanel(client);
            case PANEL_SHOT -> tickPanelShot(client, now);
            case SELECT_ACT -> tickSelectAct(client);
            case SELECT_WAIT -> tickSelectWait(client);
            case SELECTED_SHOT -> tickSelectedShot(client, now);
            case UP_CONFIRM_ACT -> tickUpConfirmAct(client);
            case UP_CONFIRM_WAIT -> tickUpConfirmWait(client);
            case UP_CONFIRM_SHOT -> tickUpConfirmShot(client, now);
            case UP_EXECUTE_ACT -> tickUpExecuteAct(client);
            case UP_ACCEPTED_WAIT -> tickUpAcceptedWait(client);
            case UP_ACCEPTED_SHOT -> tickUpAcceptedShot(client, now);
            case MILESTONE_DECIDE -> tickMilestoneDecide(client);
            case MILESTONE_START_ACT -> tickMilestoneStartAct(client);
            case MILESTONE_TYPES_WAIT -> tickMilestoneTypesWait(client);
            case MILESTONE_TYPES_SHOT -> tickMilestoneTypesShot(client, now);
            case MILESTONE_ISSUE_ACT -> tickMilestoneIssueAct(client);
            case MILESTONE_CHAT_WAIT -> tickMilestoneChatWait(client);
            case MILESTONE_ISSUED_SHOT -> tickMilestoneIssuedShot(client, now);
            case MILESTONE_EXISTING_SHOT -> tickMilestoneExistingShot(client, now);
            case PERM_DENY_ACT -> tickPermDenyAct(client);
            case PERM_DENY_WAIT -> tickPermDenyWait(client);
            case PERM_DENY_SHOT -> tickPermDenyShot(client, now);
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
                || client.gui.screen() != null) {
            return;
        }
        if (!HubClientMod.state().isServerSupported()) {
            hubWaitTicks++;
            if (hubWaitTicks == 15 || hubWaitTicks == 45 || hubWaitTicks == 90) {
                HubNetworking.sendHello();
            }
            if (hubWaitTicks > 300) {
                throw new IllegalStateException(
                        "HubClientMod did not complete handshake with fugu-command-hub within 300 ticks");
            }
            return;
        }
        if (CombatHudState.get().snapshot().isEmpty() && combatWaitTicks < 40) {
            combatWaitTicks++;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                lifeWaitTicks = 0;
            }
            lifeWaitTicks++;
            if (lifeWaitTicks > 40) {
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
        client.options.keyPlayerList.setDown(false);

        clearClientChat(client);
        clearVanillaToasts(client);
        HubClientMod.requestOpenMenu(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.OPEN_MENU_WAIT;
    }

    private void tickOpenMenuWait(Minecraft client) {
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
        if (!"economy".equals(HubClientMod.state().activeTab())) {
            screen.selectTabForTest("economy");
        }
        boolean hasMinionsell =
                HubClientMod.state().visibleEntries().stream().anyMatch(e -> "minionsell".equals(e.id()));
        if (!hasMinionsell) {
            subTicks++;
            if (subTicks > 40) {
                String visible =
                        String.join(
                                ",",
                                HubClientMod.state().visibleEntries().stream().map(e -> e.id()).toList());
                throw new IllegalStateException(
                        "minionsell entry not visible in /menu economy tab (activeTab="
                                + HubClientMod.state().activeTab()
                                + ", visible="
                                + visible
                                + ")");
            }
            return;
        }
        screen.selectEntryForTest("minionsell");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.WAIT_OVERHAUL_PANEL;
    }

    private void tickWaitOverhaulPanel(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        subTicks++;
        if (subTicks % 40 == 0) {
            // Re-inspect a few dozen ticks apart: the snapshot/milestone summary only fill in
            // at the 2nd probe (~5 min after plugin enable), so the overhaul shape appears late.
            HubNetworking.sendInspect("minionsell");
        }
        String problem = overhaulPanelProblem(view);
        lastWaitSummary = summarize(view) + " problem=" + problem;
        if (problem != null) {
            if (subTicks > OVERHAUL_WAIT_MAX_TICKS) {
                throw new IllegalStateException(
                        "Overhaul minionsell panel did not appear within "
                                + OVERHAUL_WAIT_MAX_TICKS
                                + " ticks: "
                                + lastWaitSummary);
            }
            return;
        }
        panelSummary = lastWaitSummary;
        selectedSlActionId = firstActionId(view, SL_ACTION);
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.PANEL_SHOT;
    }

    /**
     * Overhaul-enabled panel shape (spec step 2). Returns {@code null} when every condition
     * holds, otherwise a short reason for the still-waiting diagnostic.
     */
    private static String overhaulPanelProblem(HubMenuModel.PanelView view) {
        if (view == null || !"minionsell".equals(view.entryId())) {
            return "no-view";
        }
        List<String> metricLabels = view.metrics().stream().map(m -> m.label()).toList();
        if (!metricLabels.contains("受取待ち")) {
            return "metrics-missing-受取待ち:" + metricLabels;
        }
        if (metricLabels.contains("買取レート")) {
            return "metrics-still-has-買取レート:" + metricLabels;
        }
        List<String> headings = view.sections().stream().map(s -> s.heading()).toList();
        for (String required : List.of("自分のミニオン", "詳細・強化", "マイルストーン")) {
            if (!headings.contains(required)) {
                return "missing-heading-" + required + ":" + headings;
            }
        }
        boolean lumberRow = false;
        boolean milestoneStageRow = false;
        for (HubMenuModel.PanelSection section : view.sections()) {
            for (HubMenuModel.PanelRow row : section.rows()) {
                String joined = row.label() + "|" + row.value() + "|" + row.subtext();
                if (joined.contains("Lumberjack") && joined.contains("Lv")) {
                    lumberRow = true;
                }
                if ("マイルストーン".equals(section.heading()) && "達成段階".equals(row.label())) {
                    milestoneStageRow = true;
                }
            }
        }
        if (!lumberRow) {
            return "no-Lumberjack-Lv-row";
        }
        if (!milestoneStageRow) {
            return "no-達成段階-row";
        }
        if (view.actions().stream().noneMatch(a -> SL_ACTION.matcher(a.id()).matches())) {
            return "no-sl_-action:" + view.actions().stream().map(a -> a.id()).toList();
        }
        return null;
    }

    private void tickPanelShot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "01-enabled-panel.png");
        recordPass(
                "01_enabled_panel",
                "HubMenuScreen economy tab minionsell overhaul panel; " + panelSummary,
                now);
        if (selectedSlActionId.isEmpty()) {
            throw new IllegalStateException("No sl_ action captured from overhaul panel: " + panelSummary);
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SELECT_ACT;
    }

    private void tickSelectAct(Minecraft client) {
        requireHubScreen(client);
        HubNetworking.sendPanelAction("minionsell", selectedSlActionId, "");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SELECT_WAIT;
    }

    private void tickSelectWait(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        subTicks++;
        if (subTicks == 400 || subTicks == 1200) {
            HubNetworking.sendInspect("minionsell");
        }
        boolean selectedShown = hasSelectedRow(view);
        String upId = firstUpgradeAction(view, false);
        lastWaitSummary = summarize(view) + " selectedShown=" + selectedShown + " upId=" + upId;
        if (!selectedShown || upId.isEmpty()) {
            if (subTicks > SELECT_WAIT_MAX_TICKS) {
                throw new IllegalStateException(
                        "Selection (選択中 + 強化する up_) did not appear within "
                                + SELECT_WAIT_MAX_TICKS
                                + " ticks: "
                                + lastWaitSummary);
            }
            return;
        }
        upgradeConfirmActionId = upId;
        panelSummary = lastWaitSummary;
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SELECTED_SHOT;
    }

    private void tickSelectedShot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "02-selected-upgrade.png");
        recordPass(
                "02_selected_upgrade",
                "sl_ "
                        + selectedSlActionId
                        + " selected the minion (選択中 shown) and up_ 強化する appeared as "
                        + upgradeConfirmActionId,
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.UP_CONFIRM_ACT;
    }

    private void tickUpConfirmAct(Minecraft client) {
        requireHubScreen(client);
        HubNetworking.sendPanelAction("minionsell", upgradeConfirmActionId, "");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.UP_CONFIRM_WAIT;
    }

    private void tickUpConfirmWait(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        subTicks++;
        String noticeNorm = norm(view == null ? "" : view.notice());
        String execId = firstUpgradeAction(view, true);
        lastWaitSummary =
                summarize(view) + " notice=" + noticeNorm + " execUpId=" + execId;
        if (!noticeNorm.contains("この強化を実行しますか") || execId.isEmpty()) {
            if (subTicks > UPGRADE_WAIT_MAX_TICKS) {
                throw new IllegalStateException(
                        "Upgrade confirm (確認 notice + 確定 up_) did not appear within "
                                + UPGRADE_WAIT_MAX_TICKS
                                + " ticks: "
                                + lastWaitSummary);
            }
            return;
        }
        upgradeExecuteActionId = execId;
        panelSummary = lastWaitSummary;
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.UP_CONFIRM_SHOT;
    }

    private void tickUpConfirmShot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "03-upgrade-confirm.png");
        recordPass(
                "03_upgrade_confirm",
                "up_ confirm notice (確認: この強化を実行しますか) shown; execute up_="
                        + upgradeExecuteActionId,
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.UP_EXECUTE_ACT;
    }

    private void tickUpExecuteAct(Minecraft client) {
        requireHubScreen(client);
        HubNetworking.sendPanelAction("minionsell", upgradeExecuteActionId, "");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.UP_ACCEPTED_WAIT;
    }

    private void tickUpAcceptedWait(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        subTicks++;
        String noticeNorm = norm(view == null ? "" : view.notice());
        lastWaitSummary = summarize(view) + " notice=" + noticeNorm;
        if (noticeNorm.contains("強化を受け付けました")) {
            panelSummary = lastWaitSummary;
            moveCursorTo(client, screen, 4.0, 4.0);
            clearClientChat(client);
            clearVanillaToasts(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.UP_ACCEPTED_SHOT;
            return;
        }
        if (isFailureNotice(noticeNorm)) {
            throw new IllegalStateException("Upgrade execute rejected (failure notice): " + lastWaitSummary);
        }
        if (subTicks > UPGRADE_WAIT_MAX_TICKS) {
            throw new IllegalStateException(
                    "Upgrade accepted notice (強化を受け付けました) did not appear within "
                            + UPGRADE_WAIT_MAX_TICKS
                            + " ticks: "
                            + lastWaitSummary);
        }
    }

    private void tickUpAcceptedShot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "04-upgrade-accepted.png");
        recordPass(
                "04_upgrade_accepted",
                "up_ execute accepted (notice contains 強化を受け付けました)",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MILESTONE_DECIDE;
    }

    private void tickMilestoneDecide(Minecraft client) {
        requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        String startId = firstMilestoneStartAction(view);
        if (!startId.isEmpty()) {
            milestoneStartActionId = startId;
            milestoneExistingState = false;
            subTicks = 0;
            tickWait = 2;
            phase = Phase.MILESTONE_START_ACT;
            return;
        }
        // Second-run state: a reward is already awaiting/delivered, so no mt_ start action is
        // issued. PASS on the displayed 達成段階 + 受取状況 rows instead (spec step 6).
        boolean stageRow = false;
        boolean statusRow = false;
        if (view != null && "minionsell".equals(view.entryId())) {
            for (HubMenuModel.PanelSection section : view.sections()) {
                if (!"マイルストーン".equals(section.heading())) {
                    continue;
                }
                for (HubMenuModel.PanelRow row : section.rows()) {
                    if ("達成段階".equals(row.label())) {
                        stageRow = true;
                    }
                    if ("受取状況".equals(row.label())) {
                        statusRow = true;
                    }
                }
            }
        }
        if (stageRow && statusRow) {
            milestoneExistingState = true;
            panelSummary = summarize(view);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.MILESTONE_EXISTING_SHOT;
            return;
        }
        throw new IllegalStateException(
                "Milestone: no 報酬受取を開始 mt_ action and no existing 達成段階/受取状況 rows: "
                        + summarize(view));
    }

    private void tickMilestoneStartAct(Minecraft client) {
        requireHubScreen(client);
        HubNetworking.sendPanelAction("minionsell", milestoneStartActionId, "");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.MILESTONE_TYPES_WAIT;
    }

    private void tickMilestoneTypesWait(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        subTicks++;
        String noticeNorm = norm(view == null ? "" : view.notice());
        long mtCount =
                view == null
                        ? 0
                        : view.actions().stream().filter(a -> MT_ACTION.matcher(a.id()).matches()).count();
        boolean hasCl =
                view != null && view.actions().stream().anyMatch(a -> CL_ACTION.matcher(a.id()).matches());
        lastWaitSummary =
                summarize(view) + " notice=" + noticeNorm + " mtCount=" + mtCount + " hasCl=" + hasCl;
        if (!noticeNorm.contains("受け取る種類を選んでください") || mtCount != 7 || !hasCl) {
            if (subTicks > MILESTONE_TYPES_WAIT_MAX_TICKS) {
                throw new IllegalStateException(
                        "Milestone type selection (notice + 7 mt_ + cl_) did not appear within "
                                + MILESTONE_TYPES_WAIT_MAX_TICKS
                                + " ticks: "
                                + lastWaitSummary);
            }
            return;
        }
        milestoneOptionActionId = firstActionId(view, MT_ACTION);
        panelSummary = lastWaitSummary;
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.MILESTONE_TYPES_SHOT;
    }

    private void tickMilestoneTypesShot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "05-milestone-types.png");
        recordPass(
                "05_milestone_types",
                "Milestone type selection shown (受け取る種類を選んでください, 7 mt_ + cl_); first option mt_="
                        + milestoneOptionActionId,
                now);
        if (milestoneOptionActionId.isEmpty()) {
            throw new IllegalStateException("No mt_ type option captured: " + panelSummary);
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MILESTONE_ISSUE_ACT;
    }

    private void tickMilestoneIssueAct(Minecraft client) {
        requireHubScreen(client);
        clearClientChat(client);
        HubNetworking.sendPanelAction("minionsell", milestoneOptionActionId, "");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.MILESTONE_CHAT_WAIT;
    }

    private void tickMilestoneChatWait(Minecraft client) {
        requireHubScreen(client);
        subTicks++;
        List<String> lines = chatLines(client);
        String hit = null;
        String failure = null;
        for (String line : lines) {
            if (line.contains("郵便に届いています")) {
                hit = line;
                break;
            }
            if (failure == null && (line.contains("保留") || line.contains("停止") || line.contains("失敗"))) {
                failure = line;
            }
        }
        if (hit != null) {
            panelSummary = "chatHit=" + hit;
            subTicks = 0;
            tickWait = 4;
            phase = Phase.MILESTONE_ISSUED_SHOT;
            return;
        }
        if (failure != null) {
            throw new IllegalStateException(
                    "Milestone issue failed in chat (保留/停止/失敗): " + failure + " all=" + lines);
        }
        if (subTicks > MILESTONE_CHAT_WAIT_MAX_TICKS) {
            throw new IllegalStateException(
                    "Milestone mail chat (郵便に届いています) did not arrive within "
                            + MILESTONE_CHAT_WAIT_MAX_TICKS
                            + " ticks; chat="
                            + lines);
        }
    }

    private void tickMilestoneIssuedShot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "06-milestone-issued.png");
        recordPass(
                "06_milestone_issued",
                "Milestone type mt_ dispatched; chat mail notice received: " + panelSummary,
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.PERM_DENY_ACT;
    }

    private void tickMilestoneExistingShot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "06-milestone-existing-state.png");
        recordPass(
                "06_milestone_existing_state",
                "No 報酬受取を開始 mt_ action (second-run awaiting/delivered state); "
                        + "milestone section shows 達成段階 and 受取状況 rows: "
                        + panelSummary,
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.PERM_DENY_ACT;
    }

    private void tickPermDenyAct(Minecraft client) {
        requireHubScreen(client);
        if (subTicks == 0) {
            // Step 1: explicit false node. Alone this is NOT enough while the bot is OP:
            // LuckPerms OP handling keeps hasPermission("fugu.minion.sell") true (found in the
            // real-client runs: the /lp set executed correctly but the panel never denied).
            clearClientChat(client);
            sendCommand(client, "lp user " + user + " permission set fugu.minion.sell false");
            subTicks = 1;
            tickWait = 10;
            return;
        }
        // Step 2 (still OP, a few ticks later): deop so the false node actually denies.
        // The wait phase then reopens /menu: with the permission gone the server no longer
        // lists the minionsell entry at all (HubGui.visible gating in the snapshot build, and
        // handlePanel silently returns without a response, so no denied panel view arrives).
        sendCommand(client, "deop " + user);
        permCloseTick = -1;
        permLastOpenRequestTick = -999;
        subTicks = 0;
        tickWait = 20;
        phase = Phase.PERM_DENY_WAIT;
    }

    /**
     * Permission gating is enforced before the panel provider is ever consulted
     * ({@code HubChannelHandler.handlePanel} returns without a response when
     * {@code HubGui.visible(player, entry)} is false, and the server-built menu snapshot only
     * lists visible entries), so after set-false + deop the observable behavior is that the
     * {@code minionsell} entry disappears from {@code /menu}. Close the current menu, reopen
     * it (any HubMenuScreen seen after the close carries the fresh server snapshot), select
     * the economy tab, and wait until {@code minionsell} is no longer listed.
     */
    private void tickPermDenyWait(Minecraft client) {
        subTicks++;
        if (permCloseTick < 0) {
            closeCurrentScreen(client);
            HubClientMod.requestOpenMenu(client);
            permCloseTick = subTicks;
            permLastOpenRequestTick = subTicks;
            return;
        }
        Screen active = client.gui == null ? null : client.gui.screen();
        boolean hubOpen =
                active instanceof HubMenuScreen && HubClientMod.state().snapshot() != null;
        if (!hubOpen) {
            // Re-request periodically (requestOpenMenu debounces at 250ms; 40 ticks is safe).
            if (subTicks - permLastOpenRequestTick >= 40) {
                closeCurrentScreen(client);
                HubClientMod.requestOpenMenu(client);
                permLastOpenRequestTick = subTicks;
            }
            lastWaitSummary = menuWaitSummary(client);
            if (subTicks > PERMISSION_WAIT_MAX_TICKS) {
                throw new IllegalStateException(
                        "/menu did not reopen after permission revoke within "
                                + PERMISSION_WAIT_MAX_TICKS
                                + " ticks: "
                                + lastWaitSummary);
            }
            return;
        }
        HubMenuScreen screen = (HubMenuScreen) active;
        if (!"economy".equals(HubClientMod.state().activeTab())) {
            screen.selectTabForTest("economy");
        }
        List<String> visibleIds =
                HubClientMod.state().visibleEntries().stream().map(e -> e.id()).toList();
        lastWaitSummary =
                "activeTab="
                        + HubClientMod.state().activeTab()
                        + " visibleEntries="
                        + visibleIds
                        + " panel="
                        + summarize(HubClientMod.state().activePanelView());
        boolean snapshotIsFresh = subTicks >= permCloseTick + 2;
        if (snapshotIsFresh && "economy".equals(HubClientMod.state().activeTab())
                && !visibleIds.contains("minionsell")) {
            panelSummary = lastWaitSummary;
            moveCursorTo(client, screen, 4.0, 4.0);
            clearClientChat(client);
            clearVanillaToasts(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.PERM_DENY_SHOT;
            return;
        }
        // Still listed in this snapshot: refetch a fresh menu snapshot periodically instead
        // of polling the stale one forever (the server may have built it before the
        // permission change took effect).
        if (subTicks - permLastOpenRequestTick >= 200) {
            closeCurrentScreen(client);
            HubClientMod.requestOpenMenu(client);
            permCloseTick = subTicks;
            permLastOpenRequestTick = subTicks;
            return;
        }
        if (subTicks > PERMISSION_WAIT_MAX_TICKS) {
            throw new IllegalStateException(
                    "minionsell entry still visible on /menu economy tab after set-false + deop "
                            + "within "
                            + PERMISSION_WAIT_MAX_TICKS
                            + " ticks: "
                            + lastWaitSummary);
        }
    }

    private static String menuWaitSummary(Minecraft client) {
        Screen active = client.gui == null ? null : client.gui.screen();
        List<String> visibleIds =
                HubClientMod.state() == null
                        ? List.of()
                        : HubClientMod.state().visibleEntries().stream().map(e -> e.id()).toList();
        return "screen="
                + (active == null ? "null" : active.getClass().getSimpleName())
                + " snapshot="
                + (HubClientMod.state().snapshot() == null ? "null" : "present")
                + " activeTab="
                + HubClientMod.state().activeTab()
                + " visibleEntries="
                + visibleIds;
    }

    private void tickPermDenyShot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "07-permission-denied.png");
        recordPass(
                "07_permission_denied",
                "After /lp permission set fugu.minion.sell false + deop, reopened /menu no "
                        + "longer lists the minionsell entry (permission gating): "
                        + panelSummary,
                now);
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
        List<String> expected =
                milestoneExistingState
                        ? List.of(
                                "01-enabled-panel.png",
                                "02-selected-upgrade.png",
                                "03-upgrade-confirm.png",
                                "04-upgrade-accepted.png",
                                "06-milestone-existing-state.png",
                                "07-permission-denied.png")
                        : List.of(
                                "01-enabled-panel.png",
                                "02-selected-upgrade.png",
                                "03-upgrade-confirm.png",
                                "04-upgrade-accepted.png",
                                "05-milestone-types.png",
                                "06-milestone-issued.png",
                                "07-permission-denied.png");
        for (String name : expected) {
            ScreenshotRecord shot =
                    screenshots.stream().filter(s -> s.name().equals(name)).findFirst().orElse(null);
            if (shot == null) {
                throw new IllegalStateException("Missing screenshot " + name + "; have=" + screenshotNames());
            }
            Path p = Path.of(shot.path());
            if (!Files.isRegularFile(p) || shot.bytes() < MIN_SCREENSHOT_BYTES) {
                throw new IllegalStateException(
                        "Invalid screenshot " + shot.name() + " (bytes=" + shot.bytes() + ")");
            }
        }
        recordPass(
                "cleanup_and_verify",
                "All required screenshots verified (>=10KB) and /lp permission unset cleanup sent",
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    private List<String> screenshotNames() {
        return screenshots.stream().map(ScreenshotRecord::name).toList();
    }

    private static HubMenuScreen requireHubScreen(Minecraft client) {
        if (client.gui.screen() instanceof HubMenuScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected HubMenuScreen, actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private static boolean hasSelectedRow(HubMenuModel.PanelView view) {
        if (view == null || !"minionsell".equals(view.entryId())) {
            return false;
        }
        for (HubMenuModel.PanelSection section : view.sections()) {
            for (HubMenuModel.PanelRow row : section.rows()) {
                if (row.value().contains("選択中") || row.label().contains("選択中")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * First {@code up_} token whose normalized label matches the requested stage: the plain
     * 強化する button before confirmation, or the 確定: 強化を実行 button after it.
     */
    private static String firstUpgradeAction(HubMenuModel.PanelView view, boolean executeStage) {
        if (view == null || !"minionsell".equals(view.entryId())) {
            return "";
        }
        for (HubMenuModel.PanelAction action : view.actions()) {
            if (!UP_ACTION.matcher(action.id()).matches()) {
                continue;
            }
            String label = norm(action.label());
            if (executeStage) {
                if (label.contains("確定") && label.contains("強化を実行")) {
                    return action.id();
                }
            } else if (label.equals("強化する")) {
                return action.id();
            }
        }
        return "";
    }

    private static String firstMilestoneStartAction(HubMenuModel.PanelView view) {
        if (view == null || !"minionsell".equals(view.entryId())) {
            return "";
        }
        for (HubMenuModel.PanelAction action : view.actions()) {
            if (MT_ACTION.matcher(action.id()).matches()
                    && norm(action.label()).contains("報酬受取を開始")) {
                return action.id();
            }
        }
        return "";
    }

    private static String firstActionId(HubMenuModel.PanelView view, Pattern pattern) {
        if (view == null) {
            return "";
        }
        for (HubMenuModel.PanelAction action : view.actions()) {
            if (pattern.matcher(action.id()).matches()) {
                return action.id();
            }
        }
        return "";
    }

    // Server failure notices actually emitted on these paths (MinionHubPanelProvider
    // handleTokenAction + FuguMinionBridgePlugin dispatchUpgrade): 新規操作は現在無効です /
    // 操作が無効です（期限切れ・…）/ 確認情報が一致しません / 選択対象（対象）が見つかりません /
    // 権限がありません（fugu.minion.admin）/ アップグレードは現在無効です / 金額が確認できません /
    // 強化できません（条件を確認してください）/ 処理中です（REJECTED_DUPLICATE_ACTIVE）/ 処理に失敗しました.
    private static boolean isFailureNotice(String noticeNorm) {
        return noticeNorm.contains("失敗")
                || noticeNorm.contains("無効です")
                || noticeNorm.contains("一致しません")
                || noticeNorm.contains("見つかりません")
                || noticeNorm.contains("権限がありません")
                || noticeNorm.contains("できません")
                || noticeNorm.contains("処理中です")
                || noticeNorm.contains("不正です");
    }

    private static String summarize(HubMenuModel.PanelView view) {
        if (view == null) {
            return "view=null";
        }
        List<String> metricLabels = view.metrics().stream().map(m -> m.label()).toList();
        List<String> headings = view.sections().stream().map(s -> s.heading()).toList();
        List<String> actionIds = view.actions().stream().map(a -> a.id()).toList();
        List<String> labels = view.actions().stream().map(a -> norm(a.label())).toList();
        return "entry="
                + view.entryId()
                + " title="
                + view.title()
                + " badge="
                + view.statusBadge()
                + " metrics="
                + metricLabels
                + " sections="
                + headings
                + " actions="
                + actionIds
                + " actionLabels="
                + labels;
    }

    private static String norm(String raw) {
        return raw == null ? "" : raw.replaceAll("\\s+", " ").trim();
    }

    private static List<String> chatLines(Minecraft client) {
        List<String> lines = new ArrayList<>();
        if (client == null || client.gui == null || client.gui.hud == null) {
            return lines;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (!(chat instanceof ChatMessagesAccessor accessor)) {
            return lines;
        }
        List<GuiMessage> messages = accessor.fugu$allMessages();
        if (messages == null) {
            return lines;
        }
        for (GuiMessage message : messages) {
            if (message != null && message.content() != null) {
                lines.add(message.content().getString().replaceAll("§.", ""));
            }
        }
        return lines;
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
        LOG.error("clientBot minion-overhaul-enabled-ui failed at phase={}: {}", phase, msg, t);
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
                // Always restore the permission revoked in the permission-denied stage,
                // on both the success (tickCleanup) and failure (failAndStop) paths.
                // After the deop this command is permission-denied server-side, which is
                // harmless (client-side sendCommand only queues the chat packet and the
                // whole cleanup is catch-all guarded); the ps1 prep unset clears any residue
                // before the next run, and the unset still works when failing before deop.
                client.getConnection().sendCommand("lp user " + user + " permission unset fugu.minion.sell");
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
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("    \"milestoneExistingState\": ").append(milestoneExistingState).append(",\n");
        sb.append("    \"panelSummary\": \"").append(escapeJson(panelSummary)).append("\"\n");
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
