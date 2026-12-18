package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.life.LifeScreenModel;
import dev.fugu.companion.client.life.LifeTab;
import dev.fugu.companion.client.life.LifeUiLayoutMath;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Layout;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.life.FuguLifeScreen;
import dev.fugu.companion.fabric.client.life.LifeClientState;
import dev.fugu.life.core.LifeWireCodec;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-245b Slice 2A §2.2 real-client OpenGL evidence scenario ({@code b245b-slice1-ui},
 * solo {@code fugubot1}): join in LIFE mode at the 50000 arena, mine 10+ floor stone
 * blocks with a diamond pickaxe via the client {@code gameMode} destroy packets, open
 * {@code /life}, switch to the guild-quest tab, click the claimable quest's 受取 button
 * with the mouse, and verify the ACTION_RESULT CONFIRMED/OK plus the claimed quest
 * state. Screenshots: quests completed (before claim) and quests claimed (after claim).
 */
public final class LifeSlice1UiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 360_000L;
    private static final int QUEST_TAB_INDEX = 2;
    private static final int CLAIM_BTN_W = 58;
    private static final int MINE_REQUIRED = 10;
    // Floor stone (y=149) just north of the 50000.5/50000.5 spawn: 2 rows x 5 = 10 blocks.
    // The blocks under the player's feet (z=50000 row) are excluded so mining never drops
    // the player; the phase completes immediately when MINE_REQUIRED blocks are mined.
    private static final List<BlockPos> MINE_TARGETS =
            List.of(
                    new BlockPos(49998, 149, 49998),
                    new BlockPos(49999, 149, 49998),
                    new BlockPos(50000, 149, 49998),
                    new BlockPos(50001, 149, 49998),
                    new BlockPos(50002, 149, 49998),
                    new BlockPos(49998, 149, 49999),
                    new BlockPos(49999, 149, 49999),
                    new BlockPos(50000, 149, 49999),
                    new BlockPos(50001, 149, 49999),
                    new BlockPos(50002, 149, 49999));
    private static final int MINE_TICKS_PER_ATTEMPT = 120;
    private static final int MINE_MAX_ATTEMPTS_PER_BLOCK = 3;

    private enum Phase {
        JOIN_AND_PREPARE,
        MINE_PREP,
        MINE_BLOCKS,
        OPEN_LIFE_SEND,
        OPEN_LIFE_WAIT,
        TAB_QUESTS_WAIT,
        QUESTS_CHECK,
        CLAIM_PREP,
        CLAIM_CLICK,
        CLAIM_WAIT_RESULT,
        CLAIM_VERIFY,
        CLAIM_REOPEN_SEND,
        CLAIM_REOPEN_WAIT,
        CLAIM_REOPEN_TAB_WAIT,
        CLAIM_SHOT,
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
    private boolean lifeModeSent;
    private int overlayCooldownTicks = 0;
    private boolean finished;
    private int failFlushTicks = -1;

    // Mining state (client.gameMode destroy packets against the arena floor).
    private int mineIndex;
    private int mineSuccessCount;
    private int mineTicksForBlock;
    private int mineAttemptsForBlock;
    private boolean mineStarted;
    private boolean mineScreenTicks;

    // Quest claim state.
    private int questReopenCycles;
    private int claimSlot = -1;
    private String claimTemplateId = "";
    private String claimBeforeSignature = "";
    private long claimBeforeVersion = -1L;
    private long claimBeforeGrossMinor = -1L;
    private long claimBeforeNetMinor = -1L;
    private long claimBeforeRewardMinor = -1L;
    private int claimClickAttempts;
    private boolean claimBeforesSaved;
    private LifeWireCodec.ActionResult claimResult;
    // CLAIM_VERIFY reopen path: the server does not push a state page after the payout
    // transitions the quest CLAIMING(2) -> CLAIMED(3), so reopen /life to fetch it.
    private int claimReopenCount;
    private int claimVerifyTicks;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public LifeSlice1UiBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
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
            if (hasActiveOverlay(client)) {
                overlayCooldownTicks = 35;
                return;
            }
            if (overlayCooldownTicks > 0) {
                overlayCooldownTicks--;
                clearVanillaToasts(client);
                return;
            }
            if (!"b245b-slice1-ui".equals(scenario)) {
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
            case MINE_PREP -> tickMinePrep(client, now);
            case MINE_BLOCKS -> tickMineBlocks(client, now);
            case OPEN_LIFE_SEND -> {
                sendCommand(client, "life");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.OPEN_LIFE_WAIT;
            }
            case OPEN_LIFE_WAIT -> tickOpenLifeWait(client, now);
            case TAB_QUESTS_WAIT -> tickTabQuestsWait(client);
            case QUESTS_CHECK -> tickQuestsCheck(client, now);
            case CLAIM_PREP -> tickClaimPrep(client);
            case CLAIM_CLICK -> tickClaimClick(client);
            case CLAIM_WAIT_RESULT -> tickClaimWaitResult(client, now);
            case CLAIM_VERIFY -> tickClaimVerify(client, now);
            case CLAIM_REOPEN_SEND -> tickClaimReopenSend(client);
            case CLAIM_REOPEN_WAIT -> tickClaimReopenWait(client, now);
            case CLAIM_REOPEN_TAB_WAIT -> tickClaimReopenTabWait(client, now);
            case CLAIM_SHOT -> tickClaimShot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // ------------------------------------------------------------------ join / mine prep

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
        recordPass("join_life_mode", "mode=life companionSnapshotReady=true", now);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.MINE_PREP;
    }

    private void tickMinePrep(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            if (active.getClass().getSimpleName().contains("Death")) {
                subTicks++;
                if (subTicks > 400) {
                    throw new IllegalStateException(
                            "Death screen persists during mine prep (screen=" + screenName(client) + ")");
                }
                return;
            }
            closeCurrentScreen(client);
            tickWait = 2;
            return;
        }
        if (ensurePickaxeSelected(player)) {
            recordPass(
                    "mine_pickaxe_ready",
                    "held=diamond_pickaxe selectedSlot=" + player.getInventory().getSelectedSlot()
                            + " pos=" + describePos(player),
                    now);
            mineIndex = 0;
            mineSuccessCount = 0;
            mineTicksForBlock = 0;
            mineAttemptsForBlock = 0;
            mineStarted = false;
            mineScreenTicks = false;
            subTicks = 0;
            tickWait = 4;
            phase = Phase.MINE_BLOCKS;
            return;
        }
        subTicks++;
        if (subTicks > 200) {
            throw new IllegalStateException(
                    "diamond_pickaxe not found in hotbar within 200 ticks (held=" + player.getMainHandItem()
                            + ", pos=" + describePos(player) + ")");
        }
    }

    // ------------------------------------------------------------------ mining

    private void tickMineBlocks(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gameMode == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            mineScreenTicks = true;
            if (active.getClass().getSimpleName().contains("Death")) {
                subTicks++;
                if (subTicks > 400) {
                    throw new IllegalStateException(
                            "Death screen persists during mining (screen=" + screenName(client) + ")");
                }
                return;
            }
            closeCurrentScreen(client);
            tickWait = 2;
            return;
        }
        if (mineScreenTicks) {
            mineScreenTicks = false;
            if (mineStarted) {
                client.gameMode.stopDestroyBlock();
                mineStarted = false;
            }
        }
        if (mineSuccessCount >= MINE_REQUIRED) {
            finishMining(client, now);
            return;
        }
        if (mineIndex >= MINE_TARGETS.size()) {
            finishMining(client, now);
            return;
        }
        BlockPos target = MINE_TARGETS.get(mineIndex);
        if (client.level.getBlockState(target).isAir()) {
            // Already air (arena not filled as expected, or a prediction artifact): skip
            // without counting it as mined progress.
            LOG.info(
                    "b245b-slice1-ui mine target already air, skipping idx={} pos={}",
                    mineIndex,
                    target);
            mineIndex++;
            mineTicksForBlock = 0;
            mineAttemptsForBlock = 0;
            mineStarted = false;
            return;
        }
        ensurePickaxeSelected(player);
        aimAtBlock(player, target);
        if (!mineStarted) {
            client.gameMode.startDestroyBlock(target, Direction.UP);
            mineStarted = true;
        } else {
            client.gameMode.continueDestroyBlock(target, Direction.UP);
        }
        mineTicksForBlock++;
        if (client.level.getBlockState(target).isAir()) {
            client.gameMode.stopDestroyBlock();
            mineStarted = false;
            mineSuccessCount++;
            LOG.info(
                    "b245b-slice1-ui mined block {}/{} at {} (attempts={} ticks={})",
                    mineSuccessCount,
                    MINE_TARGETS.size(),
                    target,
                    mineAttemptsForBlock + 1,
                    mineTicksForBlock);
            mineIndex++;
            mineTicksForBlock = 0;
            mineAttemptsForBlock = 0;
            if (mineSuccessCount >= MINE_REQUIRED) {
                finishMining(client, now);
            }
            return;
        }
        if (mineTicksForBlock >= MINE_TICKS_PER_ATTEMPT) {
            mineAttemptsForBlock++;
            if (mineAttemptsForBlock >= MINE_MAX_ATTEMPTS_PER_BLOCK) {
                client.gameMode.stopDestroyBlock();
                throw new IllegalStateException(
                        "Failed to mine block " + target + " after " + mineAttemptsForBlock
                                + " attempts (held=" + player.getMainHandItem()
                                + ", pos=" + describePos(player)
                                + ", mined=" + mineSuccessCount + "/" + MINE_REQUIRED + ")");
            }
            // Retry: restart the destroy sequence with fresh aim next tick.
            client.gameMode.stopDestroyBlock();
            mineStarted = false;
            mineTicksForBlock = 0;
        }
    }

    private void finishMining(Minecraft client, long now) {
        if (mineSuccessCount < MINE_REQUIRED) {
            throw new IllegalStateException(
                    "Mined only " + mineSuccessCount + " blocks, required " + MINE_REQUIRED
                            + " (targets=" + MINE_TARGETS.size() + ")");
        }
        recordPass(
                "mine_blocks",
                "mined=" + mineSuccessCount + " required=" + MINE_REQUIRED
                        + " held=" + client.player.getMainHandItem()
                        + " pos=" + describePos(client.player),
                now);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.OPEN_LIFE_SEND;
    }

    private static boolean ensurePickaxeSelected(LocalPlayer player) {
        if (player.getMainHandItem().is(Items.DIAMOND_PICKAXE)) {
            return true;
        }
        for (int i = 0; i < 9; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack != null && stack.is(Items.DIAMOND_PICKAXE)) {
                player.getInventory().setSelectedSlot(i);
                break;
            }
        }
        return player.getMainHandItem().is(Items.DIAMOND_PICKAXE);
    }

    private static void aimAtBlock(LocalPlayer player, BlockPos target) {
        double dx = target.getX() + 0.5 - player.getX();
        double dy = target.getY() + 0.5 - (player.getY() + 1.62);
        double dz = target.getZ() + 0.5 - player.getZ();
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        player.setYRot((float) yaw);
        player.setXRot((float) pitch);
    }

    private static String describePos(LocalPlayer player) {
        if (player == null) {
            return "null";
        }
        return String.format(
                Locale.ROOT, "(%.2f,%.2f,%.2f)", player.getX(), player.getY(), player.getZ());
    }

    // ------------------------------------------------------------------ /life open + quest tab

    private void tickOpenLifeWait(Minecraft client, long now) {
        if (client.gui.screen() instanceof FuguLifeScreen
                && LifeClientState.get().screenModel().roster().size() >= 1) {
            recordPass(
                    "life_screen_open",
                    "screen=FuguLifeScreen roster="
                            + LifeClientState.get().screenModel().roster().size()
                            + " stateVersion="
                            + LifeClientState.get().screenModel().stateVersion(),
                    now);
            parkCursorTopLeft(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.TAB_QUESTS_WAIT;
            return;
        }
        subTicks++;
        if (subTicks % 40 == 0) {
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

    private void tickTabQuestsWait(Minecraft client) {
        FuguLifeScreen screen = requireLifeScreen(client, "TAB_QUESTS_WAIT");
        if (screen.activeTabIndex() != QUEST_TAB_INDEX) {
            if (subTicks % 10 == 0) {
                clickTabWidget(screen, QUEST_TAB_INDEX);
            }
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "Quest tab (" + QUEST_TAB_INDEX + ", " + LifeTab.labelOf(QUEST_TAB_INDEX)
                                + ") did not activate, activeTab=" + screen.activeTabIndex());
            }
            return;
        }
        parkCursorTopLeft(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.QUESTS_CHECK;
    }

    private void tickQuestsCheck(Minecraft client, long now) {
        FuguLifeScreen screen = requireLifeScreen(client, "QUESTS_CHECK");
        LifeScreenModel model = LifeClientState.get().screenModel();
        if (model.quests().size() != 3) {
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "Guild quest tab did not show exactly 3 quest rows after 200 ticks (quests="
                                + model.quests().size() + ", expected=3)");
            }
            return;
        }
        if (model.claimableQuests().isEmpty()) {
            // Mining progress may not be reflected in the adopted page yet: close, let the
            // server settle, reopen and re-check (bounded cycles).
            questReopenCycles++;
            if (questReopenCycles > 5) {
                throw new IllegalStateException(
                        "No claimable quest after " + (questReopenCycles - 1)
                                + " reopen cycles (quests=" + describeQuests(model) + ")");
            }
            LOG.info(
                    "b245b-slice1-ui no claimable quest yet (cycle={}/5), reopening /life: {}",
                    questReopenCycles,
                    describeQuests(model));
            closeCurrentScreen(client);
            subTicks = 0;
            tickWait = 40;
            phase = Phase.OPEN_LIFE_SEND;
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "slice1-01-quests-completed.png");
        recordPass(
                "quests_claimable_visible",
                "questsCount=" + model.quests().size() + " quests=" + describeQuests(model)
                        + " reopenCycles=" + questReopenCycles,
                now);
        claimBeforesSaved = false;
        claimClickAttempts = 0;
        claimResult = null;
        claimReopenCount = 0;
        claimVerifyTicks = 0;
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CLAIM_PREP;
    }

    private static String describeQuests(LifeScreenModel model) {
        return model.quests().stream()
                .map(q -> "slot" + q.slot() + ":" + q.tierLabel() + "/" + q.jobName() + "/"
                        + q.progress() + "/" + q.goal() + "/" + q.statusLabel()
                        + (q.claimable() ? ":claimable" : ""))
                .toList()
                .toString();
    }

    // ------------------------------------------------------------------ quest claim click

    private Rect claimButtonRect(FuguLifeScreen screen, int slot) {
        Layout layout = LifeUiLayoutMath.compute(screen.width, screen.height);
        Rect row = layout.quests().questRows().get(slot);
        return new Rect(row.right() - CLAIM_BTN_W - 4, row.y() + 4, CLAIM_BTN_W, 16);
    }

    private void tickClaimPrep(Minecraft client) {
        FuguLifeScreen screen = requireLifeScreen(client, "CLAIM_PREP");
        if (screen.activeTabIndex() != QUEST_TAB_INDEX) {
            if (subTicks % 10 == 0) {
                clickTabWidget(screen, QUEST_TAB_INDEX);
            }
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("Quest tab not active during claim prep");
            }
            return;
        }
        LifeScreenModel model = LifeClientState.get().screenModel();
        if (!claimBeforesSaved) {
            Optional<LifeScreenModel.QuestRowView> target =
                    model.claimableQuests().stream().findFirst();
            if (target.isEmpty()) {
                subTicks++;
                if (subTicks > 200) {
                    throw new IllegalStateException(
                            "Claimable quest disappeared during claim prep (quests=" + describeQuests(model) + ")");
                }
                return;
            }
            LifeScreenModel.QuestRowView quest = target.get();
            claimSlot = quest.slot();
            claimTemplateId = quest.templateId();
            claimBeforeSignature = actionSignature(LifeClientState.get().lastActionResult());
            claimBeforeVersion = model.stateVersion();
            claimBeforeGrossMinor = model.economy().dailyGrossMinor();
            claimBeforeNetMinor = model.economy().netMinor();
            claimBeforeRewardMinor = quest.rewardMinor();
            claimBeforesSaved = true;
            LOG.info(
                    "b245b-slice1-ui claim prep slot={} template={} beforeSig={} versionBefore={}"
                            + " rewardBefore={} grossBefore={} netBefore={}",
                    claimSlot,
                    claimTemplateId,
                    claimBeforeSignature,
                    claimBeforeVersion,
                    claimBeforeRewardMinor,
                    claimBeforeGrossMinor,
                    claimBeforeNetMinor);
        }
        Rect btn = claimButtonRect(screen, claimSlot);
        moveMouseToGuiPos(client, screen, btn.x() + btn.width() * 0.5, btn.y() + btn.height() * 0.5);
        subTicks++;
        if (subTicks >= 6) {
            subTicks = 0;
            tickWait = 2;
            phase = Phase.CLAIM_CLICK;
        }
    }

    private void tickClaimClick(Minecraft client) {
        FuguLifeScreen screen = requireLifeScreen(client, "CLAIM_CLICK");
        Rect btn = claimButtonRect(screen, claimSlot);
        double cx = btn.x() + btn.width() * 0.5;
        double cy = btn.y() + btn.height() * 0.5;
        moveMouseToGuiPos(client, screen, cx, cy);
        boolean hit = screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
        claimClickAttempts++;
        LOG.info(
                "b245b-slice1-ui claim click attempt={} hit={} slot={} at ({},{}) rect={}",
                claimClickAttempts,
                hit,
                claimSlot,
                cx,
                cy,
                btn);
        if (hit) {
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CLAIM_WAIT_RESULT;
            return;
        }
        if (claimClickAttempts >= 3) {
            throw new IllegalStateException(
                    "Claim button click did not hit after " + claimClickAttempts
                            + " attempts (slot=" + claimSlot + ", rect=" + btn + ")");
        }
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CLAIM_PREP;
    }

    private void tickClaimWaitResult(Minecraft client, long now) {
        Optional<LifeWireCodec.ActionResult> current = LifeClientState.get().lastActionResult();
        if (current.isPresent()) {
            LifeWireCodec.ActionResult result = current.get();
            if (!actionSignature(current).equals(claimBeforeSignature)) {
                if (result.outcome() == 1 && "OK".equals(result.reasonCode())) {
                    claimResult = result;
                    claimVerifyTicks = 0;
                    subTicks = 0;
                    tickWait = 6;
                    phase = Phase.CLAIM_VERIFY;
                    return;
                }
                throw new IllegalStateException(
                        "Quest claim ACTION_RESULT not CONFIRMED/OK: requestId=" + result.requestId()
                                + " outcome=" + result.outcome() + " reasonCode=" + result.reasonCode()
                                + " latestVersion=" + result.latestVersion()
                                + " slot=" + claimSlot);
            }
        }
        subTicks++;
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "No new ACTION_RESULT within 300 ticks after claim click (slot=" + claimSlot
                            + ", beforeSig=" + claimBeforeSignature
                            + ", lastAction=" + LifeClientState.get().lastActionMessage() + ")");
        }
    }

    private void tickClaimVerify(Minecraft client, long now) {
        LifeScreenModel model = LifeClientState.get().screenModel();
        Optional<LifeScreenModel.QuestRowView> quest = model.questBySlot(claimSlot);
        boolean notClaimable = quest.isPresent() && !quest.get().claimable();
        boolean versionUp = model.stateVersion() > claimBeforeVersion;
        boolean grossReflected =
                model.economy().dailyGrossMinor() >= claimBeforeGrossMinor + claimBeforeRewardMinor;
        boolean netUp = model.economy().netMinor() > claimBeforeNetMinor;
        // The server transitions CLAIMING(2) -> CLAIMED(3) only after the LIFE_QUEST payout
        // is CONFIRMED (up to a 5s dispatch cycle), so require status==3 before shooting.
        // No state page is pushed for that transition, so the held model can stay at
        // CLAIMING(2) indefinitely: reopen /life (max 2x) to fetch the latest page.
        boolean claimed =
                quest.isPresent()
                        && quest.get().status() == LifeScreenModel.QuestStatus.CLAIMED.wire();
        if ((notClaimable || versionUp) && grossReflected && netUp && claimed) {
            subTicks = 0;
            tickWait = 6;
            phase = Phase.CLAIM_SHOT;
            return;
        }
        claimVerifyTicks++;
        subTicks++;
        if (claimVerifyTicks > 650) {
            throw new IllegalStateException(
                    "Claim result/economy/CLAIMED status not reflected in model within 650 ticks"
                            + " (incl. reopens): " + claimVerifyDetail(model, quest));
        }
        if (subTicks >= 40 && claimReopenCount < 2) {
            claimReopenCount++;
            LOG.info(
                    "b245b-slice1-ui claim still unreflected after {} ticks (status={}, reopen #{}/2),"
                            + " reopening /life: {}",
                    subTicks,
                    quest.map(LifeScreenModel.QuestRowView::status).orElse(-1),
                    claimReopenCount,
                    claimVerifyDetail(model, quest));
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CLAIM_REOPEN_SEND;
        }
    }

    private void tickClaimReopenSend(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "life");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CLAIM_REOPEN_WAIT;
    }

    private void tickClaimReopenWait(Minecraft client, long now) {
        if (client.gui.screen() instanceof FuguLifeScreen
                && LifeClientState.get().screenModel().roster().size() >= 1) {
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CLAIM_REOPEN_TAB_WAIT;
            return;
        }
        claimVerifyTicks++;
        subTicks++;
        if (subTicks % 40 == 0) {
            sendCommand(client, "life");
        }
        if (subTicks > 300 || claimVerifyTicks > 650) {
            LifeScreenModel model = LifeClientState.get().screenModel();
            throw new IllegalStateException(
                    "FuguLifeScreen did not reopen via /life during claim verify (screen="
                            + screenName(client) + "): "
                            + claimVerifyDetail(model, model.questBySlot(claimSlot)));
        }
    }

    private void tickClaimReopenTabWait(Minecraft client, long now) {
        FuguLifeScreen screen = requireLifeScreen(client, "CLAIM_REOPEN_TAB_WAIT");
        if (screen.activeTabIndex() != QUEST_TAB_INDEX) {
            if (subTicks % 10 == 0) {
                clickTabWidget(screen, QUEST_TAB_INDEX);
            }
            claimVerifyTicks++;
            subTicks++;
            if (subTicks > 200 || claimVerifyTicks > 650) {
                LifeScreenModel model = LifeClientState.get().screenModel();
                throw new IllegalStateException(
                        "Guild quest tab did not activate during claim reopen (activeTab="
                                + screen.activeTabIndex() + "): "
                                + claimVerifyDetail(model, model.questBySlot(claimSlot)));
            }
            return;
        }
        parkCursorTopLeft(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CLAIM_VERIFY;
    }

    private String claimVerifyDetail(
            LifeScreenModel model, Optional<LifeScreenModel.QuestRowView> quest) {
        return "slot=" + claimSlot
                + " reopenCount=" + claimReopenCount
                + " verifyTicks=" + claimVerifyTicks
                + " quest=" + quest.map(q -> q.statusLabel() + ":claimable=" + q.claimable()).orElse("absent")
                + " status=" + quest.map(LifeScreenModel.QuestRowView::status).orElse(-1)
                + "(" + quest.map(LifeScreenModel.QuestRowView::statusLabel).orElse("absent") + ")"
                + " expectedStatus=" + LifeScreenModel.QuestStatus.CLAIMED.wire() + "(CLAIMED)"
                + " claimable=" + quest.map(LifeScreenModel.QuestRowView::claimable).orElse(null)
                + " versionBefore=" + claimBeforeVersion
                + " versionAfter=" + model.stateVersion()
                + " rewardMinor=" + claimBeforeRewardMinor
                + " grossBefore=" + claimBeforeGrossMinor
                + " grossAfter=" + model.economy().dailyGrossMinor()
                + " expectedGrossAtLeast=" + (claimBeforeGrossMinor + claimBeforeRewardMinor)
                + " netBefore=" + claimBeforeNetMinor
                + " netAfter=" + model.economy().netMinor();
    }

    private void tickClaimShot(Minecraft client, long now) {
        requireLifeScreen(client, "CLAIM_SHOT");
        LifeScreenModel model = LifeClientState.get().screenModel();
        Optional<LifeScreenModel.QuestRowView> quest = model.questBySlot(claimSlot);
        prepareCleanFrame(client);
        captureScreenshot(client, "slice1-02-quests-claimed.png");
        String resultDetail =
                claimResult == null
                        ? "requestId=? outcome=? reasonCode=?"
                        : "requestId=" + claimResult.requestId() + " outcome=" + claimResult.outcome()
                                + " reasonCode=" + claimResult.reasonCode()
                                + " latestVersion=" + claimResult.latestVersion();
        recordPass(
                "quest_claim_ui_click",
                "slot=" + claimSlot + " template=" + claimTemplateId + " " + resultDetail
                        + " stateVersionBefore=" + claimBeforeVersion
                        + " stateVersionAfter=" + model.stateVersion()
                        + " claimableAfter=" + quest.map(LifeScreenModel.QuestRowView::claimable).orElse(null)
                        + " statusAfter=" + quest.map(LifeScreenModel.QuestRowView::statusLabel).orElse("absent")
                        + " statusWireAfter=" + quest.map(LifeScreenModel.QuestRowView::status).orElse(-1)
                        + "(3=CLAIMED)"
                        + " rewardMinor=" + claimBeforeRewardMinor
                        + " grossBefore=" + claimBeforeGrossMinor
                        + " grossAfter=" + model.economy().dailyGrossMinor()
                        + " netBefore=" + claimBeforeNetMinor
                        + " netAfter=" + model.economy().netMinor()
                        + " lastAction='" + LifeClientState.get().lastActionMessage() + "'"
                        + " clickAttempts=" + claimClickAttempts + " mined=" + mineSuccessCount
                        + " reopenCount=" + claimReopenCount,
                now);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CLEANUP;
    }

    private static String actionSignature(Optional<LifeWireCodec.ActionResult> result) {
        if (result.isEmpty()) {
            return "";
        }
        LifeWireCodec.ActionResult r = result.get();
        return r.requestId() + "|" + r.outcome() + "|" + r.reasonCode();
    }

    // ------------------------------------------------------------------ finish / cleanup

    private void tickCleanup(Minecraft client) {
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass(
                "cleanup",
                "screenshots=" + screenshots.size() + " mined=" + mineSuccessCount
                        + " claimSlot=" + claimSlot + " questReopenCycles=" + questReopenCycles,
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    // ------------------------------------------------------------------ screen interaction helpers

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

    // ------------------------------------------------------------------ frame / report plumbing

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot b245b-slice1-ui failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 8;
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
        StringBuilder sb = new StringBuilder(3072);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.LifeSlice1UiBotScenario\",\n");
        sb.append("  \"fallbackToDefault\": false,\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"passed\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("  \"minedBlocks\": ").append(mineSuccessCount).append(",\n");
        sb.append("  \"claimSlot\": ").append(claimSlot).append(",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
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
        if (client == null) {
            return false;
        }
        try {
            if (client.gui != null && client.gui.overlay() != null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            for (String name : new String[] {"getOverlay", "overlay"}) {
                try {
                    Method m = client.getClass().getMethod(name);
                    if (m.invoke(client) != null) {
                        return true;
                    }
                } catch (NoSuchMethodException ignored) {
                }
            }
            Object gui = client.gui;
            if (gui != null) {
                for (String name : new String[] {"overlay", "getOverlay"}) {
                    try {
                        Method m = gui.getClass().getMethod(name);
                        if (m.invoke(gui) != null) {
                            return true;
                        }
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                try {
                    Field f = gui.getClass().getDeclaredField("overlay");
                    f.setAccessible(true);
                    if (f.get(gui) != null) {
                        return true;
                    }
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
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
