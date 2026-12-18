package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.quickaction.QuickActionClientState;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import dev.fugu.companion.fabric.client.onboarding.OnboardingClientController;
import dev.fugu.companion.fabric.client.onboarding.OnboardingNetworking;
import dev.fugu.companion.fabric.client.quickaction.PlayerQuickActionScreen;
import java.io.IOException;
import java.lang.reflect.Constructor;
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
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-239 Lane D real-client OpenGL evidence scenario ({@code navigation-wave-d}, {@code fugubot1}):
 * welcome guide (auto-offer or {@code /onboarding guide} replay) -> mini HUD 3 steps ->
 * hub menu (/menu) -> first-action mining toast -> trader unlock + class/combat step ->
 * celebrate (mini HUD disappears) -> {@code /kasegi} WALK guide -> face-to-face quick action
 * menu (shift+right-click on the peer). Evidence flags are observation-based where the
 * client exposes state: mini HUD via the onboarding snapshot's visibility predicate, the
 * first-action toast via {@link OnboardingClientController#hasShownToast}, /kasegi via the
 * container title, and quick-action execution via {@link QuickActionClientState}'s matched
 * RESULT_EXECUTED. Peer is driven by {@link NavigationWaveDPeerBotScenario} ({@code fugubot2}).
 */
public final class NavigationWaveDBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    // ps1 TimeoutSec for navigation-wave-d is 600s; the peer (720s self-timeout) starts
    // first, so the host budget sits well inside both.
    private static final long HARD_TIMEOUT_MS = 540_000L;
    private static final String PEER_USER = "fugubot2";

    private enum Phase {
        JOIN_AND_PREPARE,
        WELCOME_SHOT,
        CLOSE_WELCOME,
        MINI_HUD_SHOT,
        HUB_SEND,
        HUB_WAIT_SHOT,
        TOAST_PREP_CLEAR,
        TOAST_PREP_GIVE,
        TOAST_PREP_SETBLOCK,
        TOAST_BREAK_WAIT,
        TOAST_SHOT,
        TRADER_UNLOCK_SEND,
        TRADER_WAIT,
        CLASS_SEND,
        MODE_COMBAT_SEND,
        MODE_LIFE_SEND,
        CELEBRATE_WAIT,
        CELEBRATE_SHOT,
        KASEGI_SEND,
        KASEGI_WAIT_SHOT,
        KASEGI_CLOSE,
        DIGEST_SKIP,
        PEER_WAIT,
        FACE_PEER_AIM,
        QUICK_TRY,
        QUICK_SHOT,
        QUICK_CLICK_INVITE,
        QUICK_CLOSE_WAIT,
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
    private int overlayCooldownTicks;
    private boolean finished;
    private int failFlushTicks = -1;

    private boolean lifeModeSent;
    private boolean welcomeAuto;
    private boolean welcomeGuideSent;
    private boolean welcomeSkipped;
    private String welcomeScreenClass = "";
    private BlockPos toastBlockPos;
    private boolean toastBroken;
    private boolean celebrateChatSeen;
    private boolean peerReadySeen;
    private int quickAttempts;
    private String quickScreenClass = "";
    private String quickClickMethod = "";
    // B-239 patrol strictness: required evidence fields (report.json + ps1 gate).
    private boolean welcomeShown;
    private boolean miniHudShown;
    private boolean hubShown;
    private boolean toastShown;
    private long toastFirstActiveMs;
    private int toastMiningRetries;
    private boolean toastBlockSeen;
    private boolean traderUnlockChatSeen;
    private boolean kasegiShown;
    private boolean quickActionShown;
    private boolean quickActionExecuted;
    private long quickSessionId;
    private boolean partyCreateSent;
    private boolean partyCreateChatSeen;
    private int partyCreateWaitTicks;
    private boolean partyDisbandSent;
    private int partyDisbandWaitTicks;
    private int quickAimTicks;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public NavigationWaveDBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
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
            if (!"navigation-wave-d".equals(scenario)) {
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
            case WELCOME_SHOT -> tickWelcomeShot(client, now);
            case CLOSE_WELCOME -> tickCloseWelcome(client, now);
            case MINI_HUD_SHOT -> tickMiniHudShot(client, now);
            case HUB_SEND -> {
                closeCurrentScreen(client);
                sendCommand(client, "menu");
                subTicks = 0;
                tickWait = 10;
                phase = Phase.HUB_WAIT_SHOT;
            }
            case HUB_WAIT_SHOT -> tickHubWaitShot(client, now);
            case TOAST_PREP_CLEAR -> {
                sendCommand(client, "clear @s");
                subTicks = 0;
                tickWait = 60;
                phase = Phase.TOAST_PREP_GIVE;
            }
            case TOAST_PREP_GIVE -> {
                sendCommand(client, "give @s minecraft:wooden_pickaxe 1");
                subTicks = 0;
                tickWait = 60;
                phase = Phase.TOAST_PREP_SETBLOCK;
            }
            case TOAST_PREP_SETBLOCK -> tickToastPrepSetblock(client, now);
            case TOAST_BREAK_WAIT -> tickToastBreakWait(client, now);
            case TOAST_SHOT -> tickToastShot(client, now);
            case TRADER_UNLOCK_SEND -> {
                closeCurrentScreen(client);
                sendCommand(client, "fuguvillager unlock " + user + " weapons b239-real-client-test");
                subTicks = 0;
                tickWait = 20;
                phase = Phase.TRADER_WAIT;
            }
            case TRADER_WAIT -> {
                if (hasChatLineContaining(client, "解放")) {
                    traderUnlockChatSeen = true;
                }
                subTicks++;
                if (subTicks >= 140) {
                    recordPass("step_trader_unlock_sent", "cmd=/fuguvillager unlock " + user + " weapons (server async detection)", now);
                    subTicks = 0;
                    tickWait = 20;
                    phase = Phase.CLASS_SEND;
                }
            }
            case CLASS_SEND -> {
                sendCommand(client, "class warrior");
                subTicks = 0;
                tickWait = 60;
                phase = Phase.MODE_COMBAT_SEND;
            }
            case MODE_COMBAT_SEND -> {
                sendCommand(client, "combat mode combat");
                subTicks = 0;
                tickWait = 90;
                phase = Phase.MODE_LIFE_SEND;
            }
            case MODE_LIFE_SEND -> {
                sendCommand(client, "combat mode life");
                recordPass(
                        "step_combat_class_and_mode",
                        "cmds=/class warrior + /combat mode combat -> life (server 1s polling detects class+combat)",
                        now);
                subTicks = 0;
                tickWait = 10;
                phase = Phase.CELEBRATE_WAIT;
            }
            case CELEBRATE_WAIT -> tickCelebrateWait(client, now);
            case CELEBRATE_SHOT -> tickCelebrateShot(client, now);
            case KASEGI_SEND -> {
                closeCurrentScreen(client);
                sendCommand(client, "kasegi");
                subTicks = 0;
                tickWait = 10;
                phase = Phase.KASEGI_WAIT_SHOT;
            }
            case KASEGI_WAIT_SHOT -> tickKasegiWaitShot(client, now);
            case KASEGI_CLOSE -> {
                closeCurrentScreen(client);
                subTicks = 0;
                tickWait = 20;
                phase = Phase.DIGEST_SKIP;
            }
            case DIGEST_SKIP -> {
                recordSkip(
                        "return_digest",
                        "not forced in real-client run: requires >=6h absence fixture (covered by 2-Bot scenario + unit tests)",
                        now);
                subTicks = 0;
                tickWait = 4;
                phase = Phase.PEER_WAIT;
            }
            case PEER_WAIT -> tickPeerWait(client, now);
            case FACE_PEER_AIM -> tickFacePeerAim(client, now);
            case QUICK_TRY -> tickQuickTry(client);
            case QUICK_SHOT -> tickQuickShot(client, now);
            case QUICK_CLICK_INVITE -> tickQuickClickInvite(client, now);
            case QUICK_CLOSE_WAIT -> tickQuickCloseWait(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // ------------------------------------------------------------------ join / welcome

    private void tickJoinAndPrepare(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null) {
            return;
        }
        String screen = screenName(client);
        if (isWelcomeScreen(screen)) {
            welcomeScreenClass = screen;
            subTicks = 0;
            tickWait = 15;
            phase = Phase.WELCOME_SHOT;
            return;
        }
        if (client.gui.screen() != null) {
            // Some other screen (title/death/etc.): wait for it to clear.
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException("Unexpected blocking screen on join: " + screen);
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
            if (subTicks > 80) {
                throw new IllegalStateException("Failed to enter LIFE mode on join");
            }
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        clearVanillaToasts(client);
        clearClientChat(client);
        recordPass("join_life_mode", "mode=life companionSnapshotReady=true user=" + user, now);
        subTicks = 0;
        tickWait = 6;
        // Welcome may be offered with a delay after channel registration; watch for it.
        phase = Phase.WELCOME_SHOT;
    }

    private void tickWelcomeShot(Minecraft client, long now) {
        String screen = screenName(client);
        if (isWelcomeScreen(screen)) {
            if (!welcomeAuto && !welcomeGuideSent) {
                welcomeAuto = true;
            }
            welcomeScreenClass = screen;
            welcomeShown = true;
            subTicks = 0;
            captureScreenshot(client, "01-welcome-guide.png");
            recordPass(
                    "welcome_guide_screen",
                    "screen=" + screen + " path=" + (welcomeAuto ? "auto-offer" : "guide-replay")
                            + " guideSent=" + welcomeGuideSent,
                    now);
            tickWait = 8;
            phase = Phase.CLOSE_WELCOME;
            return;
        }
        if (welcomeSkipped) {
            subTicks = 0;
            tickWait = 4;
            phase = Phase.MINI_HUD_SHOT;
            return;
        }
        subTicks++;
        if (!welcomeGuideSent && subTicks == 60) {
            sendCommand(client, "onboarding guide");
            welcomeGuideSent = true;
            subTicks = 0;
            return;
        }
        if (subTicks > 400) {
            // Strict (patrol): an undetected welcome screen is a FAIL, not a SKIP.
            throw new IllegalStateException(
                    "Welcome screen not detected within 400 ticks (auto offer and /onboarding guide replay "
                            + "produced no Welcome/Onboarding/Guide screen; screen=" + screen
                            + ", guideSent=" + welcomeGuideSent + ")");
        }
    }

    private void tickCloseWelcome(Minecraft client, long now) {
        Screen active = client.gui.screen();
        if (active == null) {
            recordPass("welcome_close", "screen=null", now);
            subTicks = 0;
            tickWait = 15;
            phase = Phase.MINI_HUD_SHOT;
            return;
        }
        if (!clickButtonContaining(client, active, "はじめる")) {
            dispatchEsc(active);
        }
        subTicks++;
        if (subTicks > 120) {
            closeCurrentScreen(client);
        }
    }

    private void tickMiniHudShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("Screen did not close before mini HUD shot: " + screenName(client));
            }
            return;
        }
        subTicks++;
        if (subTicks < 15) {
            return;
        }
        // Observation-based (C2): the server snapshot must actually report the mini HUD
        // visible (hudVisible && !hidden && !completed && capabilities) — not merely
        // "a world screenshot was taken".
        var snap = OnboardingNetworking.snapshotView();
        if (snap.isPresent() && snap.get().isMiniHudVisible()) {
            clearVanillaToasts(client);
            miniHudShown = true;
            captureScreenshot(client, "02-mini-hud-steps.png");
            recordPass(
                    "mini_hud_steps",
                    "observed snapshot isMiniHudVisible=true hudVisible=true completed=false stepsMask="
                            + snap.get().stepsMask() + " welcomeAuto=" + welcomeAuto
                            + " welcomeSkipped=" + welcomeSkipped,
                    now);
            subTicks = 0;
            tickWait = 60; // command-gap spacing before /menu
            phase = Phase.HUB_SEND;
            return;
        }
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "Mini HUD snapshot not visible within 300 ticks (snapshot="
                            + snap.map(v -> "hudVisible=" + v.hudVisible() + " completed=" + v.completed()
                                    + " hidden=" + v.hidden() + " traders=" + v.tradersAvailable()
                                    + " combat=" + v.combatAvailable() + " stepsMask=" + v.stepsMask())
                                    .orElse("absent")
                            + ")");
        }
    }

    private void tickHubWaitShot(Minecraft client, long now) {
        String screen = screenName(client);
        if ("HubMenuScreen".equals(screen)) {
            hubShown = true;
            captureScreenshot(client, "03-hub-menu-step1.png");
            recordPass(
                    "step_menu_hub_shown",
                    "screen=HubMenuScreen via /menu command (display success = HUB_SHOWN ack path)",
                    now);
            closeCurrentScreen(client);
            subTicks = 0;
            // ~25s wait before the first mining toast: about 27s after join the second
            // resource pack (FuguSoundboardPack) times out, triggering a ResourceManager
            // reload + FuguCore unified-pack resend. Mining during that reload freezes
            // the main thread inside the toast's 6s window (active never observed).
            // Waiting here puts the first break at ~52s after join, after the reload.
            tickWait = 500;
            phase = Phase.TOAST_PREP_CLEAR;
            return;
        }
        subTicks++;
        if (subTicks == 60 || subTicks == 160) {
            sendCommand(client, "menu");
        }
        if (subTicks > 300) {
            // Strict (patrol): hub not shown is a FAIL.
            throw new IllegalStateException(
                    "HubMenuScreen not seen via /menu within 300 ticks (screen=" + screen + ")");
        }
    }

    // ------------------------------------------------------------------ mining toast

    private void tickToastPrepSetblock(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        // Prep verification: the wooden pickaxe from /give must be in the inventory.
        boolean hasPickaxe = false;
        for (int i = 0; i < 36; i++) {
            ItemStack it = player.getInventory().getItem(i);
            if (it != null && it.is(Items.WOODEN_PICKAXE)) {
                hasPickaxe = true;
                break;
            }
        }
        if (!hasPickaxe) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException(
                        "Toast prep failed: wooden_pickaxe not in inventory within 100 ticks after /give");
            }
            return;
        }
        BlockPos base = player.blockPosition();
        // +Z (south), NOT +X: the peer stands 2m east (+X) of the host spawn point, so a
        // +X toast block would spawn inside the peer's position.
        toastBlockPos = base.offset(0, 0, 2);
        aimAt(player, toastBlockPos.getX() + 0.5, toastBlockPos.getY() + 0.5, toastBlockPos.getZ() + 0.5);
        sendCommand(
                client,
                "setblock " + toastBlockPos.getX() + " " + toastBlockPos.getY() + " " + toastBlockPos.getZ()
                        + " minecraft:dirt");
        recordPass("toast_mining_prep", "dirt at " + toastBlockPos + " wooden_pickaxe given", now);
        subTicks = 0;
        phase = Phase.TOAST_BREAK_WAIT;
    }

    private void tickToastBreakWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || toastBlockPos == null) {
            return;
        }
        // Select the pickaxe slot if present.
        for (int i = 0; i < 9; i++) {
            ItemStack it = player.getInventory().getItem(i);
            if (it != null && it.is(Items.WOODEN_PICKAXE)) {
                player.getInventory().setSelectedSlot(i);
                break;
            }
        }
        aimAt(player, toastBlockPos.getX() + 0.5, toastBlockPos.getY() + 0.5, toastBlockPos.getZ() + 0.5);
        if (!client.level.getBlockState(toastBlockPos).isAir()) {
            toastBlockSeen = true;
        }
        client.options.keyAttack.setDown(true);
        // Reflection fallback: continuous destroy even if key state alone does not
        // drive digging in this build (no compile-time dependency on gameMode internals).
        try {
            Class<?> dirClass = Class.forName("net.minecraft.core.Direction");
            Object up = dirClass.getField("UP").get(null);
            Method startDestroy = client.gameMode.getClass().getMethod(
                    "startDestroyBlock", BlockPos.class, dirClass);
            Method continueDestroy = client.gameMode.getClass().getMethod(
                    "continueDestroyBlock", BlockPos.class, dirClass);
            if (subTicks == 0) {
                startDestroy.invoke(client.gameMode, toastBlockPos, up);
            } else {
                continueDestroy.invoke(client.gameMode, toastBlockPos, up);
            }
        } catch (Throwable ignored) {
        }
        boolean gone = toastBlockSeen && client.level.getBlockState(toastBlockPos).isAir();
        subTicks++;
        if (gone) {
            client.options.keyAttack.setDown(false);
            toastBroken = true;
            subTicks = 0;
            tickWait = 8;
            phase = Phase.TOAST_SHOT;
            return;
        }
        if (subTicks > 300) {
            client.options.keyAttack.setDown(false);
            // Strict (patrol): prep failure or unbroken block is a FAIL, not a SKIP.
            throw new IllegalStateException(
                    toastBlockSeen
                            ? "Dirt block not broken within 300 ticks of attack input (toast never triggered)"
                            : "Setblock dirt never appeared at " + toastBlockPos + " within 300 ticks (prep failed)");
        }
    }

    private void tickToastShot(Minecraft client, long now) {
        // Observation-based (final patrol): capture only a genuinely ACTIVE id=0 toast,
        // judged by wall clock — >=300ms after first id=0 activation (slide-in 240ms done)
        // and >700ms remaining (before fade-out). Other-id actives never pass; an active
        // toast that vanishes before capture is an immediate FAIL.
        long nowMs = System.currentTimeMillis();
        OnboardingClientController controller = OnboardingClientController.get();
        var active = controller.activeToast(nowMs);
        if (active.isEmpty()) {
            if (toastFirstActiveMs != 0) {
                throw new IllegalStateException(
                        "First-action toast (mining id=0) disappeared before capture "
                                + "(activeToast=empty after first active at " + toastFirstActiveMs + ")");
            }
            subTicks++;
            // Retry mining when the offer was suppressed before display (e.g. resource
            // pack reload screen open -> TOAST_SUPPRESSED clears pending server-side and
            // re-offers on the next mining event after ~3s). Re-place + re-break the dirt
            // up to 3 times; only a shown toast (hasShownToast) blocks retrying.
            if (!controller.hasShownToast(0) && toastMiningRetries < 3 && subTicks >= 70 && toastBlockPos != null) {
                toastMiningRetries++;
                toastBlockSeen = false;
                toastBroken = false;
                subTicks = 0;
                tickWait = 5;
                client.options.keyAttack.setDown(false);
                sendCommand(
                        client,
                        "setblock " + toastBlockPos.getX() + " " + toastBlockPos.getY() + " " + toastBlockPos.getZ()
                                + " minecraft:dirt");
                LOG.info(
                        "navigation-wave-d toast mining retry {}/3 (offer suppressed/not active after 70 ticks)",
                        toastMiningRetries);
                phase = Phase.TOAST_BREAK_WAIT;
                return;
            }
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "First-action toast (mining id=0) never became active within 200 ticks after break "
                                + "(activeToast=empty; offer may have been suppressed; miningRetries="
                                + toastMiningRetries + ")");
            }
            return;
        }
        var toast = active.get();
        if (toast.toastId() != 0) {
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "Active toast is id=" + toast.toastId() + " (expected id=0 mining) for >200 ticks after break");
            }
            return;
        }
        if (toastFirstActiveMs == 0) {
            toastFirstActiveMs = nowMs;
        }
        long settleMs = nowMs - toastFirstActiveMs;
        long remainingMs = toast.remainingMsAt(nowMs);
        if (settleMs < 300 || remainingMs <= 700) {
            return;
        }
        toastShown = true;
        captureScreenshot(client, "04-first-toast-mining.png");
        recordPass(
                "first_action_toast_mining",
                "observed activeToast id=" + toast.toastId() + " text=" + toast.text()
                        + " hasShownToast(0)=" + controller.hasShownToast(0)
                        + " settleMs=" + settleMs + " remainingMs=" + remainingMs
                        + " miningRetries=" + toastMiningRetries,
                now);
        subTicks = 0;
        tickWait = 60;
        phase = Phase.TRADER_UNLOCK_SEND;
    }

    // ------------------------------------------------------------------ celebrate / kasegi

    private void tickCelebrateWait(Minecraft client, long now) {
        if (hasChatLineContaining(client, "最初の一歩") || hasChatLineContaining(client, "入門報酬")) {
            celebrateChatSeen = true;
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CELEBRATE_SHOT;
            return;
        }
        subTicks++;
        if (subTicks > 600) {
            // Strict (patrol): celebrate chat is the end-to-end proof that all three
            // onboarding steps were detected server-side. Missing it is a FAIL.
            throw new IllegalStateException(
                    "Celebrate/reward chat (最初の一歩/入門報酬) not seen within 600 ticks after "
                            + "trader unlock + class/combat step (traderUnlockChatSeen=" + traderUnlockChatSeen + ")");
        }
    }

    private void tickCelebrateShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("Screen open at celebrate shot: " + screenName(client));
            }
            return;
        }
        captureScreenshot(client, "05-celebrate-hud-gone.png");
        if (!celebrateChatSeen) {
            throw new IllegalStateException("Celebrate shot reached without celebrate chat (strict gate)");
        }
        recordPass(
                "celebrate_and_hud_gone",
                "chat blessing/reward line seen; screenshot shows world view after completion",
                now);
        subTicks = 0;
        tickWait = 60;
        phase = Phase.KASEGI_SEND;
    }

    private void tickKasegiWaitShot(Minecraft client, long now) {
        Screen active = client.gui.screen();
        String screen = screenName(client);
        // Observation-based (C2): /kasegi opens the EarningGuide chest GUI; require its
        // actual title (サーバー総合ガイド（歩き方＆稼ぎ方）), not just any screen.
        String title = "";
        if (active != null) {
            try {
                title = active.getTitle().getString();
            } catch (Throwable ignored) {
            }
        }
        if (active != null && (title.contains("サーバー総合ガイド") || title.contains("稼ぎ方"))) {
            kasegiShown = true;
            captureScreenshot(client, "06-kasegi-walk-guide.png");
            recordPass(
                    "kasegi_walk_guide",
                    "screen=" + screen + " title=" + title + " opened via /kasegi (default tab must be WALK per B-239)",
                    now);
            subTicks = 0;
            tickWait = 8;
            phase = Phase.KASEGI_CLOSE;
            return;
        }
        subTicks++;
        if (subTicks == 80) {
            sendCommand(client, "kasegi");
        }
        if (subTicks > 300) {
            // Strict (patrol): /kasegi GUI (with guide title) not shown is a FAIL.
            throw new IllegalStateException(
                    "Earning guide GUI not shown via /kasegi within 300 ticks (screen=" + screen
                            + ", title=" + title + ")");
        }
    }

    // ------------------------------------------------------------------ peer / quick action

    private void tickPeerWait(Minecraft client, long now) {
        Path dir = resolveOutDir(client);
        if (Files.isRegularFile(dir.resolve("host-ready.flag"))) {
            peerReadySeen = true;
            recordPass("peer_ready_flag", "peer=" + PEER_USER + " flag=host-ready.flag", now);
            subTicks = 0;
            tickWait = 6;
            phase = Phase.FACE_PEER_AIM;
            return;
        }
        subTicks++;
        if (subTicks > 1200) {
            throw new IllegalStateException(
                    "peer host-ready.flag not seen within 1200 ticks (peer=" + PEER_USER + ")");
        }
    }

    private Player findPeerPlayer(Minecraft client) {
        if (client.level == null || client.player == null) {
            return null;
        }
        Player best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : client.level.entitiesForRendering()) {
            if (e instanceof Player p && p != client.player) {
                double d = p.distanceToSqr(client.player);
                if (d < bestDist) {
                    bestDist = d;
                    best = p;
                }
            }
        }
        return best;
    }

    private void tickFacePeerAim(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        Player peer = findPeerPlayer(client);
        if (peer == null) {
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException("Peer player entity not visible near host within 400 ticks");
            }
            return;
        }
        double dist = Math.sqrt(player.distanceToSqr(peer));
        if (dist > 5.0) {
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException(
                        "Peer too far for quick action: dist=" + dist
                                + " host=(" + String.format(Locale.ROOT, "%.2f", player.getX()) + ","
                                + String.format(Locale.ROOT, "%.2f", player.getY()) + ","
                                + String.format(Locale.ROOT, "%.2f", player.getZ()) + ")"
                                + " peer=(" + String.format(Locale.ROOT, "%.2f", peer.getX()) + ","
                                + String.format(Locale.ROOT, "%.2f", peer.getY()) + ","
                                + String.format(Locale.ROOT, "%.2f", peer.getZ()) + ")"
                                + " (peer must be teleported within <=5m by harness prep)");
            }
            return;
        }
        aimAtPlayer(player, peer);
        // Empty main hand is required by the client-side guard.
        if (!player.getMainHandItem().isEmpty()) {
            if (subTicks % 20 == 0) {
                sendCommand(client, "clear " + user);
            }
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("Main hand never became empty after /clear");
            }
            return;
        }
        // The host must lead a party or the server-side /party invite fails and the
        // quick-action RESULT comes back BLOCKED(3). A party persisted in map.db from a
        // previous run makes /party create fail ("already in a party"), so: disband once
        // (response ignored), wait a few ticks, create once, then wait up to 40 ticks for
        // the creation chat; not seeing it within 40 ticks is a hard FAIL.
        if (!partyDisbandSent) {
            sendCommand(client, "party disband");
            partyDisbandSent = true;
            partyDisbandWaitTicks = 0;
            return;
        }
        if (partyDisbandWaitTicks < 5) {
            partyDisbandWaitTicks++;
            return;
        }
        if (!partyCreateSent) {
            sendCommand(client, "party create");
            partyCreateSent = true;
            partyCreateWaitTicks = 0;
            recordPass(
                    "party_create_sent",
                    "cmd=/party disband -> /party create (once each, before QUICK_TRY so /party invite can succeed)",
                    now);
            return;
        }
        if (hasChatLineContaining(client, "探索パーティ(最大8人)を作成しました")) {
            partyCreateChatSeen = true;
        }
        partyCreateWaitTicks++;
        if (!partyCreateChatSeen) {
            if (partyCreateWaitTicks >= 40) {
                throw new IllegalStateException(
                        "/party create completion chat not seen within 40 ticks after disband+create "
                                + "(expected '探索パーティ(最大8人)を作成しました'); host may still be in a persisted party");
            }
            return;
        }
        recordPass(
                "peer_in_range",
                "peerDist=" + String.format(Locale.ROOT, "%.2f", dist) + " mainHand=empty"
                        + " partyCreateChatSeen=" + partyCreateChatSeen
                        + " partyCreateWaitTicks=" + partyCreateWaitTicks,
                now);
        subTicks = 0;
        tickWait = 25; // let rotation packets reach the server
        phase = Phase.QUICK_TRY;
    }

    private void tickQuickTry(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        quickAttempts++;
        Player peer = findPeerPlayer(client);
        if (peer != null) {
            aimAtPlayer(player, peer);
        }
        client.options.keyShift.setDown(true);
        player.setShiftKeyDown(true);
        // keyUse is deliberately NOT pressed/held: a held right-click leaks vanilla use
        // to the server from tick 2 on (guard cooldown rejects the 2nd click, then GSit
        // mounts the host on the peer). One reflection startUseItem() click is enough.
        // Reflection fallback so the real Minecraft.startUseItem() path (where the
        // quick-action guard listens) runs even if key-state alone yields no click.
        // No compile-time dependency on that method's signature beyond its name.
        try {
            Method startUse = Minecraft.class.getMethod("startUseItem");
            startUse.invoke(client);
        } catch (Throwable ignored) {
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.QUICK_SHOT;
        quickHoldTicks = 0;
    }

    private int quickHoldTicks;

    private void tickQuickShot(Minecraft client, long now) {
        // Wait up to 20 ticks for the menu, re-aiming every tick. keyUse/startUseItem are
        // never held or repeated here (see tickQuickTry): only the single click in
        // tickQuickTry may reach the server, so GSit cannot mount the host on the peer.
        LocalPlayer player = client.player;
        if (player != null) {
            Player peer = findPeerPlayer(client);
            if (peer != null) {
                aimAtPlayer(player, peer);
            }
        }
        quickHoldTicks++;
        String screen = screenName(client);
        if (isQuickActionScreen(screen)) {
            releaseKeys(client);
            quickScreenClass = screen;
            quickActionShown = true;
            captureScreenshot(client, "07-quick-action-menu.png");
            recordPass(
                    "quick_action_menu_open",
                    "screen=" + screen + " attempts=" + quickAttempts + " shift+right-click on peer",
                    now);
            subTicks = 0;
            quickAimTicks = 0;
            tickWait = 10;
            phase = Phase.QUICK_CLICK_INVITE;
            quickHoldTicks = 0;
            return;
        }
        if (quickHoldTicks >= 20) {
            releaseKeys(client);
            quickHoldTicks = 0;
            if (quickAttempts >= 3) {
                throw new IllegalStateException(
                        "Quick action menu did not open after " + quickAttempts
                                + " shift+right-click attempts (screen=" + screen + ")");
            }
            tickWait = 15; // >300ms guard cooldown before the next attempt
            phase = Phase.FACE_PEER_AIM;
            subTicks = 0;
        }
    }

    private void tickQuickClickInvite(Minecraft client, long now) {
        Screen active = client.gui.screen();
        if (active == null) {
            throw new IllegalStateException("Quick action menu closed before invite click (no RESULT observation possible)");
        }
        // Re-send aim at the peer every tick and wait 5 ticks before clicking, so the
        // server-side ACTION re-validation sees a current view direction (viewDot) —
        // aim sync from OPEN time can go stale while the menu is open (BLOCKED(3)).
        LocalPlayer player = client.player;
        Player peer = player == null ? null : findPeerPlayer(client);
        if (player == null || peer == null) {
            quickAimTicks++;
            if (quickAimTicks > 200) {
                throw new IllegalStateException(
                        "Peer/player not available to aim at before invite click after 200 ticks (player="
                                + (player != null) + " peer=" + (peer != null) + ")");
            }
            return;
        }
        aimAtPlayer(player, peer);
        quickAimTicks++;
        if (quickAimTicks < 5) {
            return;
        }
        if (active instanceof PlayerQuickActionScreen qaScreen) {
            quickSessionId = qaScreen.sessionId();
        }
        aimAtPlayer(player, peer);
        quickClickMethod = "";
        if (clickButtonContaining(client, active, "招待")) {
            quickClickMethod = "button:招待";
        } else if (clickButtonContaining(client, active, "レイド")) {
            quickClickMethod = "button:レイド";
        }
        if (!quickClickMethod.isEmpty()) {
            // NOTE: executed is NOT set here (click != execution). QUICK_CLOSE_WAIT
            // observes the server RESULT_EXECUTED in QuickActionClientState.
            recordPass(
                    "quick_action_invite_click",
                    "method=" + quickClickMethod + " screen=" + screenName(client) + " sessionId=" + quickSessionId,
                    now);
        } else {
            // Strict (patrol): menu shown but invite never clicked is a FAIL.
            throw new IllegalStateException(
                    "No invite button widget found on quick action menu (screen=" + screenName(client) + ")");
        }
        subTicks = 0;
        tickWait = 10;
        phase = Phase.QUICK_CLOSE_WAIT;
    }

    private void tickQuickCloseWait(Minecraft client, long now) {
        String screen = screenName(client);
        // Observation-based execution proof (C2): the matched server RESULT for this
        // session must be EXECUTED(0) in the client state mirror.
        QuickActionClientState qaState = QuickActionClientState.get();
        boolean observedExecuted = qaState.lastResultCode() == 0
                && quickSessionId != 0
                && qaState.lastResultSessionId() == quickSessionId;
        if (!isQuickActionScreen(screen)) {
            if (!observedExecuted) {
                throw new IllegalStateException(
                        "Quick action menu closed without observed RESULT_EXECUTED (lastResultCode="
                                + qaState.lastResultCode() + " expected 0, lastResultSessionId="
                                + qaState.lastResultSessionId() + " sessionId=" + quickSessionId + ")");
            }
            quickActionExecuted = true;
            recordPass(
                    "quick_action_close",
                    "screenAfter=" + screen + " observedResult=EXECUTED(0) sessionId=" + quickSessionId,
                    now);
            subTicks = 0;
            tickWait = 8;
            phase = Phase.CLEANUP;
            return;
        }
        subTicks++;
        if (subTicks == 100) {
            closeCurrentScreen(client);
        }
        if (subTicks > 240) {
            throw new IllegalStateException("Quick action menu did not close within 240 ticks (screen=" + screen + ")");
        }
    }

    // ------------------------------------------------------------------ finish

    private void tickCleanup(Minecraft client) {
        releaseKeys(client);
        closeCurrentScreen(client);
        writeHostStopFlagSafe(client);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.FINISH;
    }

    /** Strict required-evidence predicate (mirrored by real-client-test.ps1's gate). */
    private boolean requiredFieldsOk() {
        return welcomeShown && miniHudShown && hubShown && toastShown && celebrateChatSeen
                && kasegiShown && quickActionShown && quickActionExecuted && peerReadySeen
                && screenshots.size() >= 7;
    }

    private String missingRequiredFields() {
        List<String> missing = new ArrayList<>();
        if (!welcomeShown) missing.add("welcomeShown");
        if (!miniHudShown) missing.add("miniHudShown");
        if (!hubShown) missing.add("hubShown");
        if (!toastShown) missing.add("toastShown");
        if (!celebrateChatSeen) missing.add("celebrateChatSeen");
        if (!kasegiShown) missing.add("kasegiShown");
        if (!quickActionShown) missing.add("quickActionShown");
        if (!quickActionExecuted) missing.add("quickActionExecuted");
        if (!peerReadySeen) missing.add("peerReady");
        if (screenshots.size() < 7) missing.add("screenshotCount>=7 (actual=" + screenshots.size() + ")");
        return String.join(",", missing);
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        if (!requiredFieldsOk()) {
            // Strict (patrol): PASS requires every evidence field + >=7 screenshots.
            throw new IllegalStateException("Required evidence fields missing: " + missingRequiredFields());
        }
        recordPass(
                "cleanup",
                "screenshots=" + screenshots.size() + " peerReady=" + peerReadySeen
                        + " welcomeAuto=" + welcomeAuto + " welcomeSkipped=" + welcomeSkipped
                        + " toastBroken=" + toastBroken + " celebrateChatSeen=" + celebrateChatSeen
                        + " quickScreen=" + quickScreenClass,
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    // ------------------------------------------------------------------ helpers

    private static void releaseKeys(Minecraft client) {
        try {
            client.options.keyShift.setDown(false);
            client.options.keyUse.setDown(false);
            client.options.keyAttack.setDown(false);
        } catch (Throwable ignored) {
        }
        if (client.player != null) {
            client.player.setShiftKeyDown(false);
        }
    }

    private static void aimAt(LocalPlayer player, double tx, double ty, double tz) {
        double dx = tx - player.getX();
        double dy = ty - (player.getY() + player.getEyeHeight());
        double dz = tz - player.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yHeadRot = yaw;
        player.yHeadRotO = yaw;
        player.yBodyRot = yaw;
        player.yBodyRotO = yaw;
    }

    private static void aimAtPlayer(LocalPlayer player, Player target) {
        aimAt(
                player,
                target.getX(),
                target.getY() + target.getBbHeight() * 0.6,
                target.getZ());
    }

    private static boolean isWelcomeScreen(String screen) {
        return screen.contains("Welcome") || screen.contains("Onboarding") || screen.contains("Guide");
    }

    private static boolean isQuickActionScreen(String screen) {
        return screen.contains("QuickAction");
    }

    private static String screenName(Minecraft client) {
        if (client == null || client.gui == null || client.gui.screen() == null) {
            return "null";
        }
        return client.gui.screen().getClass().getSimpleName();
    }

    private static boolean clickButtonContaining(Minecraft client, Screen screen, String needle) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button
                    && button.getMessage().getString().contains(needle)) {
                double cx = button.getX() + button.getWidth() * 0.5;
                double cy = button.getY() + button.getHeight() * 0.5;
                moveMouseToGuiPos(client, screen, cx, cy);
                button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                return true;
            }
        }
        return false;
    }

    /** ESC through the real {@code keyPressed(KeyEvent)} path; falls back to {@code onClose()}. */
    private static String dispatchEsc(Screen screen) {
        try {
            Class<?> keyEventClass = Class.forName("net.minecraft.client.input.KeyEvent");
            Constructor<?> ctor = keyEventClass.getDeclaredConstructor(int.class, int.class, int.class);
            ctor.setAccessible(true);
            Object event = ctor.newInstance(GLFW.GLFW_KEY_ESCAPE, 1, 0);
            Method m = screen.getClass().getMethod("keyPressed", keyEventClass);
            Object result = m.invoke(screen, event);
            return "keyPressedKeyEvent=" + result;
        } catch (Throwable t) {
            screen.onClose();
            return "onCloseFallback(" + t.getClass().getSimpleName() + ")";
        }
    }

    private static boolean hasChatLineContaining(Minecraft client, String needle) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return false;
        }
        Object chatObj = client.gui.hud.getChat();
        if (!(chatObj instanceof ChatMessagesAccessor accessor)) {
            return false;
        }
        for (GuiMessage msg : accessor.fugu$allMessages()) {
            if (msg != null && msg.content() != null && msg.content().getString().contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot navigation-wave-d failed at phase={}: {}", phase, msg, t);
        releaseKeys(client);
        closeCurrentScreen(client);
        writeHostStopFlagSafe(client);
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

    private void writeHostStopFlagSafe(Minecraft client) {
        try {
            Path dir = resolveOutDir(client);
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("host-stop.flag"),
                    "user=" + user + "\nstoppedAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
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

    private void recordSkip(String name, String detail, long now) {
        stepResults.add(new StepResult(name, "SKIP", detail, Math.max(0L, now - stepStartMs)));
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
        sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.NavigationWaveDBotScenario\",\n");
        sb.append("  \"fallbackToDefault\": false,\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"passed\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"peerReady\": ").append(peerReadySeen).append(",\n");
        sb.append("  \"peerJoined\": ").append(peerReadySeen).append(",\n");
        sb.append("  \"peerUser\": \"").append(PEER_USER).append("\",\n");
        sb.append("  \"welcomeAuto\": ").append(welcomeAuto).append(",\n");
        sb.append("  \"welcomeSkipped\": ").append(welcomeSkipped).append(",\n");
        sb.append("  \"welcomeShown\": ").append(welcomeShown).append(",\n");
        sb.append("  \"miniHudShown\": ").append(miniHudShown).append(",\n");
        sb.append("  \"hubShown\": ").append(hubShown).append(",\n");
        sb.append("  \"toastBroken\": ").append(toastBroken).append(",\n");
        sb.append("  \"toastShown\": ").append(toastShown).append(",\n");
        sb.append("  \"traderUnlockChatSeen\": ").append(traderUnlockChatSeen).append(",\n");
        sb.append("  \"celebrateChatSeen\": ").append(celebrateChatSeen).append(",\n");
        sb.append("  \"kasegiShown\": ").append(kasegiShown).append(",\n");
        sb.append("  \"quickActionShown\": ").append(quickActionShown).append(",\n");
        sb.append("  \"quickActionExecuted\": ").append(quickActionExecuted).append(",\n");
        sb.append("  \"requiredFieldsOk\": ").append(requiredFieldsOk()).append(",\n");
        sb.append("  \"quickScreen\": \"").append(escapeJson(quickScreenClass)).append("\",\n");
        sb.append("  \"screenshotCount\": ").append(screenshots.size()).append(",\n");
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
