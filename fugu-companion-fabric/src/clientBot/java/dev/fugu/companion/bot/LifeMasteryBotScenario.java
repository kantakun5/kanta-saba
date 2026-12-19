package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.life.LifeJob;
import dev.fugu.companion.client.life.LifeScreenModel;
import dev.fugu.companion.client.life.LifeTab;
import dev.fugu.companion.client.life.LifeUiLayoutMath;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Layout;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import dev.fugu.companion.client.life.LifeUiLayoutMath.WeeklyRowLayout;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.life.FuguLifeScreen;
import dev.fugu.companion.fabric.client.life.LifeClientState;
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
 * B-283 real-client OpenGL evidence scenario ({@code life-mastery}, {@code fugubot1}):
 * seeds mastery/weekly state via {@code /lifeadmin} (in order: resetmastery,
 * setlevel, setmain, setmasteryxp, grantxp, clear, giveprep), then drives
 * {@link FuguLifeScreen} tabs 0/1/4 — miner JOB_XP weekly claim, chef boss-item
 * delivery + claim, M5/M10 skills screenshots (plus an M10 shot with
 * reduceMotion ON, restoring the original setting afterwards) and the 達人図鑑
 * before/after screenshots. Cleanup always sends {@code lifeadmin resetmastery}
 * so no verification state remains.
 *
 * <p>Note on the miner XP assertion: C1b {@code grantxp} credits through the JOB_XP
 * ledger path, which also adds mastery XP 1:1 (125,000 + 2,000 = 127,000 before the
 * claim), so the weekly claim (+5,000) lands at 132,000 rather than 130,000. The wait
 * therefore requires CLAIMED + proof 1 + xp &gt;= 130,000 and records the exact value.
 *
 * <p>After {@code /life} opens, the seeded state (miner M5 / chef M10 / 2 eligible
 * weekly rows) is verified against the screen model. If it is not ready within the
 * wait budget, the seeding commands are resent exactly once in the same order as
 * the initial seeding (setlevel, setmain, setmasteryxp, grantxp, clear, giveprep);
 * {@code setmasteryxp} precedes {@code grantxp} and overwrites XP back to the seed
 * values first, so a double grant cannot accumulate beyond the same totals.
 * Verification then resumes; the normal path sends nothing extra.
 */
public final class LifeMasteryBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 400_000L;
    private static final int EXPECTED_SHOTS = 9;
    private static final int PREP_COMMAND_WAIT_TICKS = 20;

    private enum Phase {
        JOIN_AND_PREPARE,
        PREP_COMMANDS,
        OPEN_LIFE_SEND,
        OPEN_LIFE_WAIT,
        PREP_VERIFY_WAIT,
        PREP_RECOVERY_SEND,
        ROSTER_SHOT,
        GOTO_CODEX_BEFORE_WAIT,
        CODEX_BEFORE_SHOT,
        GOTO_ROSTER_MINER_WAIT,
        ROSTER_MINER_CLICK_PREP,
        ROSTER_MINER_VERIFY,
        GOTO_SKILLS_MINER_WAIT,
        SKILLS_M5_SHOT,
        WEEKLY_MINER_XP_CLICK_PREP,
        WEEKLY_MINER_XP_WAIT,
        WEEKLY_MINER_XP_SHOT,
        WEEKLY_MINER_CLAIM_CLICK_PREP,
        WEEKLY_MINER_CLAIM_WAIT,
        WEEKLY_MINER_CLAIMED_SHOT,
        WEEKLY_CHEF_BOSS_CLICK_PREP,
        WEEKLY_CHEF_BOSS_WAIT,
        WEEKLY_CHEF_BOSS_SHOT,
        WEEKLY_CHEF_CLAIM_CLICK_PREP,
        WEEKLY_CHEF_CLAIM_WAIT,
        GOTO_ROSTER_CHEF_WAIT,
        ROSTER_CHEF_CLICK_PREP,
        ROSTER_CHEF_VERIFY,
        GOTO_SKILLS_CHEF_WAIT,
        SKILLS_M10_SHOT,
        REDUCED_MOTION_ENABLE,
        REDUCED_MOTION_SHOT,
        REDUCED_MOTION_RESTORE,
        GOTO_CODEX_AFTER_WAIT,
        CODEX_AFTER_SHOT,
        CLEANUP,
        FINISH,
        DONE
    }

    private enum WeeklyButton {
        BOSS,
        XP,
        CLAIM
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final List<String> prepCommands;
    private final List<String> recoveryCommands;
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
    private int prepIndex;
    private int recoveryIndex;
    private boolean prepRecoverySent;
    private boolean prepVerifyLifeResent;
    private boolean reduceMotionOriginal;
    private boolean reduceMotionToggledByBot;
    private boolean reduceMotionCaptured;
    private boolean lastClickHit;
    private String lastClickDesc = "";

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public LifeMasteryBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
        // B-283 §2.6 verification seeding (fugubot1 by default via fugu.bot.user).
        // Inventory is cleared right before giveprep so the delivered boss tool is
        // the only matching item regardless of any join-time kit.
        this.prepCommands =
                List.of(
                        "lifeadmin resetmastery " + user,
                        "lifeadmin setlevel " + user + " MINER 100",
                        "lifeadmin setlevel " + user + " HARVESTER_CHEF 100",
                        "lifeadmin setlevel " + user + " ANGLER 25",
                        "lifeadmin setmain " + user + " MINER HARVESTER_CHEF",
                        "lifeadmin setmasteryxp " + user + " MINER 125000",
                        "lifeadmin setmasteryxp " + user + " HARVESTER_CHEF 250000",
                        "lifeadmin grantxp " + user + " MINER 2000",
                        "clear " + user,
                        "lifeadmin giveprep " + user + " tool 1");
        // One-shot recovery resend if the first seeding did not land (see class
        // javadoc): setmasteryxp overwrites XP to the seeds, then grantxp re-adds
        // the same 2,000, so totals match the normal path exactly.
        this.recoveryCommands =
                List.of(
                        "lifeadmin setlevel " + user + " MINER 100",
                        "lifeadmin setlevel " + user + " HARVESTER_CHEF 100",
                        "lifeadmin setmain " + user + " MINER HARVESTER_CHEF",
                        "lifeadmin setmasteryxp " + user + " MINER 125000",
                        "lifeadmin setmasteryxp " + user + " HARVESTER_CHEF 250000",
                        "lifeadmin grantxp " + user + " MINER 2000",
                        "clear " + user,
                        "lifeadmin giveprep " + user + " tool 1");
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
            if (hasActiveOverlay(client)) {
                return;
            }
            if (!"life-mastery".equals(scenario)) {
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
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client, now);
            case PREP_COMMANDS -> tickPrepCommands(client, now);
            case OPEN_LIFE_SEND -> {
                sendCommand(client, "life");
                advance(Phase.OPEN_LIFE_WAIT, 8);
            }
            case OPEN_LIFE_WAIT -> tickOpenLifeWait(client, now);
            case PREP_VERIFY_WAIT -> tickPrepVerifyWait(client, now);
            case PREP_RECOVERY_SEND -> tickPrepRecoverySend(client, now);
            case ROSTER_SHOT -> tickShot(
                    client, now, "01-life-roster.png", "life_roster",
                    "screen=FuguLifeScreen " + describeState(LifeClientState.get().screenModel()),
                    Phase.GOTO_CODEX_BEFORE_WAIT);
            case GOTO_CODEX_BEFORE_WAIT -> tickGotoTab(client, 4, Phase.CODEX_BEFORE_SHOT, "codex_before");
            case CODEX_BEFORE_SHOT -> tickCodexBeforeShot(client, now);
            case GOTO_ROSTER_MINER_WAIT -> tickGotoTab(client, 0, Phase.ROSTER_MINER_CLICK_PREP, "roster_miner");
            case ROSTER_MINER_CLICK_PREP -> tickRosterClickPrep(client, 0, Phase.ROSTER_MINER_VERIFY);
            case ROSTER_MINER_VERIFY -> tickSelectedJobVerify(client, 0, Phase.GOTO_SKILLS_MINER_WAIT);
            case GOTO_SKILLS_MINER_WAIT -> tickGotoSkillsMinerWait(client);
            case SKILLS_M5_SHOT -> tickSkillsM5Shot(client, now);
            case WEEKLY_MINER_XP_CLICK_PREP ->
                    tickWeeklyClickPrep(client, 0, WeeklyButton.XP, Phase.WEEKLY_MINER_XP_WAIT);
            case WEEKLY_MINER_XP_WAIT ->
                    tickWeeklyStateWait(
                            client, 0,
                            LifeScreenModel.WeeklyTrialRowView.CHOICE_JOB_XP,
                            LifeScreenModel.WeeklyTrialRowView.STATUS_COMPLETED,
                            Phase.WEEKLY_MINER_XP_SHOT);
            case WEEKLY_MINER_XP_SHOT -> tickShot(
                    client, now, "04-weekly-xp-ready.png", "weekly_miner_xp_ready",
                    weeklyDetail(LifeClientState.get().screenModel(), 0)
                            + " " + masteryDetail(LifeClientState.get().screenModel(), 0),
                    Phase.WEEKLY_MINER_CLAIM_CLICK_PREP);
            case WEEKLY_MINER_CLAIM_CLICK_PREP ->
                    tickWeeklyClickPrep(client, 0, WeeklyButton.CLAIM, Phase.WEEKLY_MINER_CLAIM_WAIT);
            case WEEKLY_MINER_CLAIM_WAIT -> tickMinerClaimWait(client);
            case WEEKLY_MINER_CLAIMED_SHOT -> tickShot(
                    client, now, "05-weekly-claimed.png", "weekly_miner_claimed",
                    weeklyDetail(LifeClientState.get().screenModel(), 0)
                            + " " + masteryDetail(LifeClientState.get().screenModel(), 0)
                            + " " + codexDetail(LifeClientState.get().screenModel(), 0),
                    Phase.WEEKLY_CHEF_BOSS_CLICK_PREP);
            case WEEKLY_CHEF_BOSS_CLICK_PREP ->
                    tickWeeklyClickPrep(client, 1, WeeklyButton.BOSS, Phase.WEEKLY_CHEF_BOSS_WAIT);
            case WEEKLY_CHEF_BOSS_WAIT ->
                    tickWeeklyStateWait(
                            client, 1,
                            LifeScreenModel.WeeklyTrialRowView.CHOICE_BOSS_ITEM,
                            LifeScreenModel.WeeklyTrialRowView.STATUS_COMPLETED,
                            Phase.WEEKLY_CHEF_BOSS_SHOT);
            case WEEKLY_CHEF_BOSS_SHOT -> tickShot(
                    client, now, "06-weekly-boss-delivered.png", "weekly_chef_boss_delivered",
                    weeklyDetail(LifeClientState.get().screenModel(), 1)
                            + " " + codexDetail(LifeClientState.get().screenModel(), 1),
                    Phase.WEEKLY_CHEF_CLAIM_CLICK_PREP);
            case WEEKLY_CHEF_CLAIM_CLICK_PREP ->
                    tickWeeklyClickPrep(client, 1, WeeklyButton.CLAIM, Phase.WEEKLY_CHEF_CLAIM_WAIT);
            case WEEKLY_CHEF_CLAIM_WAIT -> tickChefClaimWait(client, now);
            case GOTO_ROSTER_CHEF_WAIT -> tickGotoTab(client, 0, Phase.ROSTER_CHEF_CLICK_PREP, "roster_chef");
            case ROSTER_CHEF_CLICK_PREP -> tickRosterClickPrep(client, 1, Phase.ROSTER_CHEF_VERIFY);
            case ROSTER_CHEF_VERIFY -> tickSelectedJobVerify(client, 1, Phase.GOTO_SKILLS_CHEF_WAIT);
            case GOTO_SKILLS_CHEF_WAIT -> tickGotoSkillsChefWait(client);
            case SKILLS_M10_SHOT -> tickSkillsM10Shot(client, now);
            case REDUCED_MOTION_ENABLE -> tickReducedMotionEnable(client);
            case REDUCED_MOTION_SHOT -> tickReducedMotionShot(client, now);
            case REDUCED_MOTION_RESTORE -> tickReducedMotionRestore(client);
            case GOTO_CODEX_AFTER_WAIT -> tickGotoTab(client, 4, Phase.CODEX_AFTER_SHOT, "codex_after");
            case CODEX_AFTER_SHOT -> tickCodexAfterShot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // ------------------------------------------------------------------ join / prep

    private void tickJoinAndPrepare(Minecraft client, long now) {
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
            if (subTicks > 80) {
                throw new IllegalStateException("Failed to enter LIFE mode on join");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        clearVanillaToasts(client);
        clearClientChat(client);
        recordPass("join_life_mode", "mode=life user=" + user, now);
        advance(Phase.PREP_COMMANDS, 6);
    }

    private void tickPrepCommands(Minecraft client, long now) {
        if (prepIndex >= prepCommands.size()) {
            recordPass(
                    "prepare_mastery_state",
                    "user=" + user + " commands=" + prepCommands + " waitTicksEach=" + PREP_COMMAND_WAIT_TICKS,
                    now);
            advance(Phase.OPEN_LIFE_SEND, 4);
            return;
        }
        String cmd = prepCommands.get(prepIndex++);
        sendCommand(client, cmd);
        LOG.info("life-mastery prep ({}/{}): /{}", prepIndex, prepCommands.size(), cmd);
        tickWait = PREP_COMMAND_WAIT_TICKS;
    }

    private void tickOpenLifeWait(Minecraft client, long now) {
        if (client.gui.screen() instanceof FuguLifeScreen
                && LifeClientState.get().screenModel().roster().size() >= 7) {
            recordPass(
                    "life_screen_open",
                    "screen=FuguLifeScreen roster=" + LifeClientState.get().screenModel().roster().size()
                            + " stateVersion=" + LifeClientState.get().screenModel().stateVersion(),
                    now);
            parkCursorTopLeft(client);
            advance(Phase.PREP_VERIFY_WAIT, 6);
            return;
        }
        subTicks++;
        if (subTicks == 40 || subTicks == 120) {
            sendCommand(client, "life");
        }
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "FuguLifeScreen did not open with a roster page via /life (screen="
                            + screenName(client)
                            + ", roster="
                            + LifeClientState.get().screenModel().roster().size()
                            + ")");
        }
    }

    // ------------------------------------------------------------------ prep verification / recovery

    /**
     * Seeded-state check against the live screen model: miner M5, chef M10, and
     * exactly 2 weekly rows that are still unchosen (NONE) and eligible.
     */
    private static boolean isPrepStateReady(LifeScreenModel model) {
        boolean minerM5 = model.masteryForJob(0).map(m -> m.rank() == 5).orElse(false);
        boolean chefM10 = model.masteryForJob(1).map(m -> m.rank() == 10).orElse(false);
        boolean weeklyReady =
                model.weeklyTrial().rows().size() == 2
                        && model.weeklyTrial().rows().stream()
                                .allMatch(r -> r.choice() == LifeScreenModel.WeeklyTrialRowView.CHOICE_NONE
                                        && r.eligible());
        return minerM5 && chefM10 && weeklyReady;
    }

    private void tickPrepVerifyWait(Minecraft client, long now) {
        LifeScreenModel model = LifeClientState.get().screenModel();
        if (isPrepStateReady(model)) {
            recordPass("prepare_state_verified", describeState(model), now);
            parkCursorTopLeft(client);
            advance(Phase.ROSTER_SHOT, 6);
            return;
        }
        subTicks++;
        // One read-only refresh in case the first page predates the seeding writes.
        if (subTicks == 120 && !prepVerifyLifeResent) {
            prepVerifyLifeResent = true;
            sendCommand(client, "life");
        }
        if (subTicks > 300) {
            if (!prepRecoverySent) {
                prepRecoverySent = true;
                recoveryIndex = 0;
                advance(Phase.PREP_RECOVERY_SEND, 4);
                return;
            }
            throw new IllegalStateException(
                    "Seeded mastery state not ready after one recovery resend "
                            + "(expected miner M5, chef M10, 2 NONE+eligible weekly rows): "
                            + describeState(model));
        }
    }

    private void tickPrepRecoverySend(Minecraft client, long now) {
        if (recoveryIndex >= recoveryCommands.size()) {
            recordPass("prepare_recovery_resent", "commands=" + recoveryCommands, now);
            sendCommand(client, "life");
            prepVerifyLifeResent = true;
            advance(Phase.PREP_VERIFY_WAIT, 20);
            return;
        }
        String cmd = recoveryCommands.get(recoveryIndex++);
        sendCommand(client, cmd);
        LOG.info("life-mastery recovery ({}/{}): /{}", recoveryIndex, recoveryCommands.size(), cmd);
        tickWait = PREP_COMMAND_WAIT_TICKS;
    }

    // ------------------------------------------------------------------ tabs / selection

    private void tickGotoTab(Minecraft client, int tab, Phase next, String what) {
        FuguLifeScreen screen = requireLifeScreen(client, what);
        if (screen.activeTabIndex() == tab) {
            parkCursorTopLeft(client);
            advance(next, 6);
            return;
        }
        if (subTicks % 10 == 0) {
            clickTabWidget(screen, tab);
        }
        subTicks++;
        if (subTicks > 200) {
            throw new IllegalStateException(
                    "Tab " + tab + " (" + LifeTab.labelOf(tab) + ") did not activate for "
                            + what + ", activeTab=" + screen.activeTabIndex());
        }
    }

    private void tickRosterClickPrep(Minecraft client, int jobId, Phase next) {
        FuguLifeScreen screen = requireLifeScreen(client, "roster click job=" + jobId);
        if (screen.activeTabIndex() != 0) {
            throw new IllegalStateException(
                    "Roster click requires tab 0, activeTab=" + screen.activeTabIndex());
        }
        Layout layout = LifeUiLayoutMath.compute(screen.width, screen.height);
        Rect row = layout.roster().jobRows().get(jobId);
        Rect badge = layout.roster().mainBadgeRect(row);
        // Centre-left of the row: right of the main badge, well left of the direct-command button.
        double cx = Math.max(badge.right() + 8.0, row.x() + row.width() * 0.33);
        double cy = row.y() + row.height() * 0.5;
        moveMouseToGuiPos(client, screen, cx, cy);
        subTicks++;
        if (subTicks >= 6) {
            lastClickHit =
                    screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
            lastClickDesc = "roster job=" + jobId + "(" + LifeJob.japaneseNameOf(jobId) + ") at (" + cx + "," + cy + ")";
            LOG.info("life-mastery {} hit={}", lastClickDesc, lastClickHit);
            advance(next, 8);
        }
    }

    private void tickSelectedJobVerify(Minecraft client, int jobId, Phase next) {
        FuguLifeScreen screen = requireLifeScreen(client, "selected job verify job=" + jobId);
        if (screen.selectedJobId() == jobId) {
            advance(next, 4);
            return;
        }
        subTicks++;
        if (subTicks > 120) {
            throw new IllegalStateException(
                    "Roster click did not select job " + jobId
                            + " (selected=" + screen.selectedJobId()
                            + ", lastClick=" + lastClickDesc + " hit=" + lastClickHit + ")");
        }
    }

    private void tickGotoSkillsMinerWait(Minecraft client) {
        FuguLifeScreen screen = requireLifeScreen(client, "skills miner wait");
        if (screen.activeTabIndex() != 1) {
            if (subTicks % 10 == 0) {
                clickTabWidget(screen, 1);
            }
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("Skills tab did not activate for miner");
            }
            return;
        }
        LifeScreenModel model = LifeClientState.get().screenModel();
        boolean rowsReady =
                model.weeklyTrial().rows().size() == 2
                        && model.weeklyTrial().rows().stream()
                                .allMatch(r -> r.choice() == LifeScreenModel.WeeklyTrialRowView.CHOICE_NONE
                                        && r.eligible());
        boolean minerM5 =
                model.masteryForJob(0).map(m -> m.rank() == 5).orElse(false);
        if (screen.selectedJobId() == 0 && rowsReady && minerM5) {
            parkCursorTopLeft(client);
            advance(Phase.SKILLS_M5_SHOT, 6);
            return;
        }
        subTicks++;
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "Miner skills state not ready (selected=" + screen.selectedJobId()
                            + ", rowsReady=" + rowsReady + ", minerM5=" + minerM5 + ") "
                            + describeState(model));
        }
    }

    private void tickGotoSkillsChefWait(Minecraft client) {
        FuguLifeScreen screen = requireLifeScreen(client, "skills chef wait");
        if (screen.activeTabIndex() != 1) {
            if (subTicks % 10 == 0) {
                clickTabWidget(screen, 1);
            }
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("Skills tab did not activate for chef");
            }
            return;
        }
        LifeScreenModel model = LifeClientState.get().screenModel();
        boolean chefM10 =
                model.masteryForJob(1).map(m -> m.rank() == 10).orElse(false);
        if (screen.selectedJobId() == 1 && chefM10) {
            parkCursorTopLeft(client);
            advance(Phase.SKILLS_M10_SHOT, 6);
            return;
        }
        subTicks++;
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "Chef skills state not ready (selected=" + screen.selectedJobId()
                            + ", chefM10=" + chefM10 + ") " + describeState(model));
        }
    }

    // ------------------------------------------------------------------ weekly clicks / waits

    private void tickWeeklyClickPrep(Minecraft client, int jobId, WeeklyButton kind, Phase next) {
        FuguLifeScreen screen = requireLifeScreen(client, "weekly click job=" + jobId + " " + kind);
        if (screen.activeTabIndex() != 1) {
            throw new IllegalStateException(
                    "Weekly click requires skills tab, activeTab=" + screen.activeTabIndex());
        }
        LifeScreenModel model = LifeClientState.get().screenModel();
        int rowIndex = -1;
        for (int i = 0; i < model.weeklyTrial().rows().size(); i++) {
            if (model.weeklyTrial().rows().get(i).jobId() == jobId) {
                rowIndex = i;
                break;
            }
        }
        if (rowIndex < 0) {
            throw new IllegalStateException(
                    "Weekly row for job " + jobId + " not found: " + describeState(model));
        }
        Layout layout = LifeUiLayoutMath.compute(screen.width, screen.height);
        List<WeeklyRowLayout> layouts = layout.skills().weeklyRowLayouts();
        if (rowIndex >= layouts.size()) {
            throw new IllegalStateException(
                    "Weekly layout missing for row index " + rowIndex + ": " + describeState(model));
        }
        WeeklyRowLayout wLayout = layouts.get(rowIndex);
        Rect btn =
                switch (kind) {
                    case BOSS -> wLayout.bossBtn();
                    case XP -> wLayout.xpBtn();
                    case CLAIM -> wLayout.claimBtn();
                };
        double cx = btn.x() + btn.width() * 0.5;
        double cy = btn.y() + btn.height() * 0.5;
        moveMouseToGuiPos(client, screen, cx, cy);
        subTicks++;
        if (subTicks >= 6) {
            lastClickHit =
                    screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
            lastClickDesc =
                    "weekly job=" + jobId + " button=" + kind + " rowIndex=" + rowIndex
                            + " at (" + cx + "," + cy + ")";
            LOG.info("life-mastery {} hit={}", lastClickDesc, lastClickHit);
            advance(next, 8);
        }
    }

    private void tickWeeklyStateWait(Minecraft client, int jobId, int choice, int status, Phase next) {
        requireLifeScreen(client, "weekly wait job=" + jobId);
        LifeScreenModel model = LifeClientState.get().screenModel();
        var row = model.weeklyTrialRowForJob(jobId).orElse(null);
        if (row != null && row.choice() == choice && row.status() == status) {
            advance(next, 6);
            return;
        }
        subTicks++;
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "Weekly state not reached for job " + jobId
                            + " (expected choice=" + choice + " status=" + status + ") "
                            + describeState(model)
                            + " lastClick=" + lastClickDesc + " hit=" + lastClickHit
                            + " lastAction='" + LifeClientState.get().lastActionMessage() + "'");
        }
    }

    private void tickMinerClaimWait(Minecraft client) {
        requireLifeScreen(client, "weekly miner claim wait");
        LifeScreenModel model = LifeClientState.get().screenModel();
        var row = model.weeklyTrialRowForJob(0).orElse(null);
        var miner = model.masteryForJob(0).orElse(null);
        // grantxp credits mastery XP 1:1 on the server (127,000 pre-claim), so the
        // claim lands at 132,000; >= 130,000 covers both crediting semantics while
        // CLAIMED + proof=1 remain the strict gates. Exact xp is recorded in the shot detail.
        boolean ready =
                row != null
                        && row.status() == LifeScreenModel.WeeklyTrialRowView.STATUS_CLAIMED
                        && miner != null
                        && miner.proofCount() == 1
                        && miner.masteryXp() >= 130_000L;
        if (ready) {
            advance(Phase.WEEKLY_MINER_CLAIMED_SHOT, 6);
            return;
        }
        subTicks++;
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "Miner weekly claim not applied (expected CLAIMED proof=1 xp>=130000) "
                            + describeState(model)
                            + " lastClick=" + lastClickDesc + " hit=" + lastClickHit
                            + " lastAction='" + LifeClientState.get().lastActionMessage() + "'");
        }
    }

    private void tickChefClaimWait(Minecraft client, long now) {
        requireLifeScreen(client, "weekly chef claim wait");
        LifeScreenModel model = LifeClientState.get().screenModel();
        var row = model.weeklyTrialRowForJob(1).orElse(null);
        var chef = model.masteryForJob(1).orElse(null);
        boolean ready =
                row != null
                        && row.status() == LifeScreenModel.WeeklyTrialRowView.STATUS_CLAIMED
                        && chef != null
                        && chef.proofCount() == 1;
        if (ready) {
            recordPass(
                    "weekly_chef_claimed",
                    weeklyDetail(model, 1) + " " + masteryDetail(model, 1)
                            + " " + codexDetail(model, 1),
                    now);
            advance(Phase.GOTO_ROSTER_CHEF_WAIT, 6);
            return;
        }
        subTicks++;
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "Chef weekly claim not applied (expected CLAIMED proof=1) "
                            + describeState(model)
                            + " lastClick=" + lastClickDesc + " hit=" + lastClickHit
                            + " lastAction='" + LifeClientState.get().lastActionMessage() + "'");
        }
    }

    // ------------------------------------------------------------------ shots

    private void tickShot(
            Minecraft client, long now, String fileName, String stepName, String detail, Phase next) {
        requireLifeScreen(client, "shot " + fileName);
        prepareCleanFrame(client);
        captureScreenshot(client, fileName);
        recordPass(stepName, detail + " screenshot=" + fileName, now);
        advance(next, 6);
    }

    private void tickSkillsM5Shot(Minecraft client, long now) {
        LifeScreenModel model = LifeClientState.get().screenModel();
        var miner = model.masteryForJob(0).orElse(null);
        if (miner == null || miner.rank() != 5) {
            throw new IllegalStateException("Expected miner M5 for 03 shot: " + describeState(model));
        }
        tickShot(
                client, now, "03-skills-m5-miner.png", "skills_m5_miner",
                masteryDetail(model, 0) + " passive=" + miner.passiveTierLabel()
                        + " " + miner.passiveName() + " " + miner.passiveValueLabel()
                        + " cd=-" + miner.cooldownReductionPercent() + "% "
                        + weeklyDetail(model, 0) + " " + weeklyDetail(model, 1),
                Phase.WEEKLY_MINER_XP_CLICK_PREP);
    }

    private void tickSkillsM10Shot(Minecraft client, long now) {
        LifeScreenModel model = LifeClientState.get().screenModel();
        var chef = model.masteryForJob(1).orElse(null);
        if (chef == null || chef.rank() != 10) {
            throw new IllegalStateException("Expected chef M10 for 07 shot: " + describeState(model));
        }
        tickShot(
                client, now, "07-skills-m10-chef.png", "skills_m10_chef",
                masteryDetail(model, 1) + " passive=" + chef.passiveTierLabel()
                        + " " + chef.passiveName() + " " + chef.passiveValueLabel()
                        + " cd=-" + chef.cooldownReductionPercent() + "% ultimate=" + chef.ultimateUnlocked()
                        + " " + weeklyDetail(model, 1),
                Phase.REDUCED_MOTION_ENABLE);
    }

    // ------------------------------------------------------------------ reduceMotion shot (B-283 §4 evidence)

    /**
     * Saves the original reduceMotion value and turns it ON for the M10 stillness
     * evidence shot. When it was already ON the setting is left completely untouched;
     * when this bot turned it ON, {@link #restoreReduceMotionIfToggled()} always
     * flips it back (success, failure and disconnect paths included).
     */
    private void tickReducedMotionEnable(Minecraft client) {
        requireLifeScreen(client, "reduceMotion enable");
        reduceMotionOriginal = FovClientSettings.reduceMotion();
        if (!reduceMotionOriginal) {
            FovClientSettings.toggleReduceMotion();
            reduceMotionToggledByBot = true;
            LOG.info("life-mastery reduceMotion ON for 09 shot (original=false, toggledByBot=true)");
        } else {
            LOG.info("life-mastery reduceMotion already ON for 09 shot (original=true, left untouched)");
        }
        if (!FovClientSettings.reduceMotion()) {
            throw new IllegalStateException("reduceMotion could not be enabled for the 09 shot");
        }
        advance(Phase.REDUCED_MOTION_SHOT, 10);
    }

    private void tickReducedMotionShot(Minecraft client, long now) {
        requireLifeScreen(client, "reduceMotion shot");
        if (!FovClientSettings.reduceMotion()) {
            throw new IllegalStateException("reduceMotion is not ON at the 09 shot");
        }
        LifeScreenModel model = LifeClientState.get().screenModel();
        boolean chefM10 =
                model.masteryForJob(1).map(m -> m.rank() == 10).orElse(false);
        if (!chefM10) {
            throw new IllegalStateException("Expected chef M10 for 09 shot: " + describeState(model));
        }
        reduceMotionCaptured = true;
        tickShot(
                client, now, "09-skills-m10-reduced-motion.png", "skills_m10_reduced_motion",
                masteryDetail(model, 1)
                        + " reduceMotion=true original=" + reduceMotionOriginal
                        + " toggledByBot=" + reduceMotionToggledByBot,
                Phase.REDUCED_MOTION_RESTORE);
    }

    private void tickReducedMotionRestore(Minecraft client) {
        requireLifeScreen(client, "reduceMotion restore");
        restoreReduceMotionIfToggled();
        parkCursorTopLeft(client);
        advance(Phase.GOTO_CODEX_AFTER_WAIT, 6);
    }

    /**
     * Restores the pre-toggle reduceMotion value (false) iff this bot turned it ON.
     * No-op when reduceMotion was already ON at capture time. Also invoked from the
     * failure/disconnect cleanup so a failed run never leaves the setting flipped.
     */
    private void restoreReduceMotionIfToggled() {
        if (!reduceMotionToggledByBot) {
            return;
        }
        try {
            if (FovClientSettings.reduceMotion()) {
                FovClientSettings.toggleReduceMotion();
            }
            LOG.info("life-mastery reduceMotion restored to original false");
        } catch (Throwable t) {
            LOG.warn("life-mastery reduceMotion restore failed: {}", t.getMessage());
        } finally {
            reduceMotionToggledByBot = false;
        }
    }

    private void tickCodexBeforeShot(Minecraft client, long now) {
        LifeScreenModel model = LifeClientState.get().screenModel();
        var chefCodex = model.codexForJob(1).orElse(null);
        if (chefCodex == null || !chefCodex.slotUnlocked(3)) {
            throw new IllegalStateException(
                    "Expected chef codex slot3 (極意品) unlocked before weekly claims: "
                            + describeState(model));
        }
        tickShot(
                client, now, "02-codex-before.png", "codex_before",
                "totalCodex=" + model.totalCodexUnlocked() + "/35 " + codexDetail(model, 1),
                Phase.GOTO_ROSTER_MINER_WAIT);
    }

    private void tickCodexAfterShot(Minecraft client, long now) {
        LifeScreenModel model = LifeClientState.get().screenModel();
        var minerCodex = model.codexForJob(0).orElse(null);
        var chefCodex = model.codexForJob(1).orElse(null);
        boolean ok =
                minerCodex != null && minerCodex.slotUnlocked(4)
                        && chefCodex != null
                        && chefCodex.slotUnlocked(2)
                        && chefCodex.slotUnlocked(3)
                        && chefCodex.slotUnlocked(4)
                        && model.totalCodexUnlocked() == 4
                        && model.totalProofCount() == 2L;
        if (!ok) {
            throw new IllegalStateException(
                    "Expected codex after (miner weekly=1, chef tool/mastery/weekly=3, total 4/35, proofs 2): "
                            + describeState(model));
        }
        tickShot(
                client, now, "08-codex-after.png", "codex_after",
                "totalCodex=" + model.totalCodexUnlocked() + "/35 totalProof=" + model.totalProofCount()
                        + " " + codexDetail(model, 0) + " " + codexDetail(model, 1)
                        + " chefTitle=" + chefCodex.titleUnlocked()
                        + " chefBadge=" + chefCodex.badgeUnlocked()
                        + " chefParticle=" + chefCodex.particleUnlocked(),
                Phase.CLEANUP);
    }

    // ------------------------------------------------------------------ cleanup / finish

    private void tickCleanup(Minecraft client) {
        restoreReduceMotionIfToggled();
        closeCurrentScreen(client);
        try {
            sendCommand(client, "lifeadmin resetmastery " + user);
        } catch (Throwable ignored) {
        }
        advance(Phase.FINISH, 20);
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass(
                "cleanup",
                "resetmasterySent=true screenshots=" + screenshots.size()
                        + " expectedScreenshots=" + EXPECTED_SHOTS,
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    // ------------------------------------------------------------------ helpers

    private void advance(Phase next, int waitTicks) {
        phase = next;
        subTicks = 0;
        tickWait = waitTicks;
    }

    private FuguLifeScreen requireLifeScreen(Minecraft client, String where) {
        if (client.gui.screen() instanceof FuguLifeScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguLifeScreen at " + where + ", actual=" + screenName(client));
    }

    private static String screenName(Minecraft client) {
        if (client == null || client.gui == null || client.gui.screen() == null) {
            return "null";
        }
        return client.gui.screen().getClass().getSimpleName();
    }

    private static McCreativeTabButton findTabWidget(FuguLifeScreen screen, int tabIndex) {
        String label = LifeTab.labelOf(tabIndex);
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof McCreativeTabButton btn
                    && label.equals(btn.getMessage().getString().trim())) {
                return btn;
            }
        }
        return null;
    }

    private static boolean clickTabWidget(FuguLifeScreen screen, int tabIndex) {
        McCreativeTabButton btn = findTabWidget(screen, tabIndex);
        if (btn != null) {
            double cx = btn.getX() + btn.getWidth() * 0.5;
            double cy = btn.getY() + btn.getHeight() * 0.5;
            btn.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            return true;
        }
        Layout layout = LifeUiLayoutMath.compute(screen.width, screen.height);
        Rect tab = layout.tabRect(tabIndex);
        double cx = tab.x() + tab.width() * 0.5;
        double cy = tab.y() + tab.height() * 0.5;
        return screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
    }

    private static String masteryDetail(LifeScreenModel model, int jobId) {
        return model.masteryForJob(jobId)
                .map(m -> "mastery[" + m.jobId() + " " + m.jobName() + " rank=" + m.rankLabel()
                        + " xp=" + m.masteryXp() + " proof=" + m.proofCount() + "]")
                .orElse("mastery[" + jobId + " absent]");
    }

    private static String weeklyDetail(LifeScreenModel model, int jobId) {
        return model.weeklyTrialRowForJob(jobId)
                .map(r -> "weekly[" + r.jobId() + " " + r.jobName() + " choice=" + r.choice()
                        + " status=" + r.status() + " progress=" + r.progressXp()
                        + " eligible=" + r.eligible() + " claimable=" + r.claimable() + "]")
                .orElse("weekly[" + jobId + " absent]");
    }

    private static String codexDetail(LifeScreenModel model, int jobId) {
        return model.codexForJob(jobId)
                .map(c -> "codex[" + c.jobId() + " " + c.jobName() + " mask=" + c.slotMask()
                        + " count=" + c.unlockedCount() + "]")
                .orElse("codex[" + jobId + " absent]");
    }

    private static String describeState(LifeScreenModel model) {
        StringBuilder sb = new StringBuilder();
        sb.append("week=").append(model.weeklyTrial().weekKey().isBlank() ? "―" : model.weeklyTrial().weekKey());
        sb.append(" mains=").append(model.mainJobIds());
        sb.append(" mastery=[");
        for (int i = 0; i < model.mastery().size(); i++) {
            LifeScreenModel.MasteryView m = model.mastery().get(i);
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(m.jobId()).append(":").append(m.rankLabel())
                    .append(" xp=").append(m.masteryXp()).append(" proof=").append(m.proofCount());
        }
        sb.append("] weekly=[");
        for (int i = 0; i < model.weeklyTrial().rows().size(); i++) {
            LifeScreenModel.WeeklyTrialRowView r = model.weeklyTrial().rows().get(i);
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(r.jobId()).append(":choice=").append(r.choice())
                    .append(" status=").append(r.status()).append(" progress=").append(r.progressXp())
                    .append(" eligible=").append(r.eligible());
        }
        sb.append("] codexTotal=").append(model.totalCodexUnlocked()).append("/35 codex=[");
        for (int i = 0; i < model.codex().size(); i++) {
            LifeScreenModel.CodexJobView c = model.codex().get(i);
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(c.jobId()).append(":mask=").append(c.slotMask());
        }
        sb.append("] totalProof=").append(model.totalProofCount());
        return sb.toString();
    }

    // ------------------------------------------------------------------ frame / report plumbing

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot life-mastery failed at phase={}: {}", phase, msg, t);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        bestEffortCleanup(client);
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 8;
    }

    private void bestEffortCleanup(Minecraft client) {
        restoreReduceMotionIfToggled();
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null
                    && client.getConnection().getConnection().isConnected()) {
                sendCommand(client, "lifeadmin resetmastery " + user);
            }
        } catch (Throwable ignored) {
        }
        closeCurrentScreen(client);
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
                        if (size <= 0L) {
                            screenshotError.compareAndSet(
                                    null, new IllegalStateException("Screenshot size 0: " + fileName));
                        }
                        screenshots.add(new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), size));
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
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.LifeMasteryBotScenario\",\n");
        sb.append("  \"fallbackToDefault\": false,\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"passed\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("    \"expectedScreenshots\": ").append(EXPECTED_SHOTS).append(",\n");
        sb.append("    \"prepCommands\": ").append(prepCommands.size()).append(",\n");
        sb.append("    \"reduceMotionShot\": ").append(reduceMotionCaptured).append("\n");
        sb.append("  },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(step.name()))
                    .append("\", \"status\": \"").append(escapeJson(step.status()))
                    .append("\", \"detail\": \"").append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ").append(step.durationMs()).append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(shot.name()))
                    .append("\", \"path\": \"").append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ").append(shot.bytes()).append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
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
                boolean isDecline = label.contains("いいえ")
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
            LOG.info("Accepting PackConfirmScreen resource pack via button: {}", chosen.getMessage().getString());
            chosen.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            tickWait = Math.max(tickWait, 40);
            return true;
        }
        return false;
    }

    private static boolean hasActiveOverlay(Minecraft client) {
        if (client == null || client.gui == null) {
            return false;
        }
        try {
            return client.gui.overlay() != null;
        } catch (Throwable ignored) {
            return false;
        }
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

    private static void moveMouseToGuiPos(Minecraft client, Screen screen, double guiX, double guiY) {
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

    private static void clearClientChat(Minecraft client) {
        if (client != null && client.gui != null && client.gui.hud != null && client.gui.hud.getChat() != null) {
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
                default -> out.append(c < 0x20 ? String.format(Locale.ROOT, "\\u%04x", (int) c) : c);
            }
        }
        return out.toString();
    }
}
