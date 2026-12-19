package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.pet.PetEmoteCodec;
import dev.fugu.companion.fabric.client.PetNetworking;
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
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-272 real-client scenario ({@code b272-actionbar}): on a dedicated Companion client,
 * trigger A ({@code /combat mode life} -&gt; {@code ActionBarOutbox.show("FuguCombat", ...)}
 * "生活モード") then trigger B (bare-hand petting of a NoAI cow -&gt;
 * {@code ActionBarOutbox.show("FuguPlayerUx", ...)} "ウシを優しくなでた！ ♥") so the screen
 * shows A overwritten by B inside the default 2s lease, followed by the natural vanilla
 * fade after the lease expires (no empty actionbar is ever sent).
 *
 * <p>Trigger B note: the vanilla double-tap fallback in {@code PetRpgService} is gated on
 * {@code !hasEmoteChannel} (the Companion client registers {@code fugu:pet_emote_s2c}), so a
 * plain double-tap interact alone cannot fire on a real Companion client. This scenario
 * therefore layers the spec double-tap taps with the real Companion hold-pet gesture
 * (bare-hand use held 800ms, released -&gt; START_SOFT/STOP reward) and a direct
 * {@code PetNetworking} QUICK_PET send; all three reach the same server-side
 * {@code performWildOrMountPetting} + {@code ActionBarOutbox.show("FuguPlayerUx", ...)}.
 */
public final class ActionBarArbiterBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 120_000L;
    private static final int EXPECTED_SCREENSHOTS = 8;
    // Proven harness arena (real-client-test.ps1 prep: stone floor y=149, air y=150..155,
    // forceload 9990..10010), same stand area as AlchemyUi/PetUi scenarios.
    private static final Vec3 STAND_POS = new Vec3(10000.5, 150.0, 10000.5);
    private static final Vec3 COW_POS = new Vec3(10003.0, 150.0, 10000.5);
    private static final String COW_TAG = "b272petcow";
    // Player-command spam guard (command-spam-threshold-seconds=10 on verify slots):
    // keep an 11.5s wall-clock gap between the bulk setup commands and trigger A.
    // (OP real-client bots send bulk setup in one tick in existing scenarios; the gap
    // is belt-and-suspenders so trigger A is never throttled by the previous command.)
    private static final long SETUP_TO_TRIGGER_A_GAP_MS = 11_500L;
    // Bare-hand hold-pet: SOFT starts at 0.25s; server STOP reward needs >=450ms between
    // START_SOFT receipt and STOP receipt, so hold 16 ticks (~800ms).
    private static final int B_HOLD_TICKS = 16;

    private enum Phase {
        JOIN_AND_SETUP,
        SETUP_WAIT,
        BEFORE_SHOT,
        TRIGGER_A,
        A_SHOT_1,
        A_SHOT_2,
        AIM_B,
        B_TAP_1,
        B_TAP_2,
        B_HOLD_START,
        B_HOLD,
        B_QUICK,
        B_SHOT_1,
        B_SHOT_2,
        B_SHOT_3,
        FADE_SHOT_1,
        FADE_SHOT_2,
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

    private Phase phase = Phase.JOIN_AND_SETUP;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private int waitTicks;
    private int cowStableTicks;
    private int cowMissingTicks;
    private int stableAimTicks;
    private int holdTicks;
    private boolean finished;
    private boolean resummoned;
    private boolean recleared;
    private boolean retped;
    private int failFlushTicks = -1;
    private long setupSentAtMs;
    private long aSentElapsedMs = -1L;
    private long bQuickElapsedMs = -1L;
    private String cowUuid = "";
    private double cowDistance = Double.NaN;
    private boolean quickPetSent;

    public ActionBarArbiterBotScenario(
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
            if (!"b272-actionbar".equals(scenario)) {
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
            case JOIN_AND_SETUP -> tickJoinAndSetup(client, now);
            case SETUP_WAIT -> tickSetupWait(client, now);
            case BEFORE_SHOT -> tickBeforeShot(client, now);
            case TRIGGER_A -> tickTriggerA(client, now);
            case A_SHOT_1 -> tickAShot1(client);
            case A_SHOT_2 -> tickAShot2(client, now);
            case AIM_B -> tickAimB(client);
            case B_TAP_1 -> tickBTap1(client);
            case B_TAP_2 -> tickBTap2(client);
            case B_HOLD_START -> tickBHoldStart(client);
            case B_HOLD -> tickBHold(client);
            case B_QUICK -> tickBQuick(client, now);
            case B_SHOT_1 -> tickBShot1(client);
            case B_SHOT_2 -> tickBShot2(client);
            case B_SHOT_3 -> tickBShot3(client, now);
            case FADE_SHOT_1 -> tickFadeShot1(client);
            case FADE_SHOT_2 -> tickFadeShot2(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndSetup(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        subTicks++;
        if (subTicks < 20) {
            return;
        }
        // Bulk setup (OP bot; same-tick burst is the proven pattern in AlchemyUi/PetUi).
        // Arena floor/air are idempotent re-fills of the harness-prepared 10000 arena.
        sendCommand(client, "fill 10000 149 10000 10008 149 10008 minecraft:stone");
        sendCommand(client, "fill 10000 150 10000 10008 154 10008 minecraft:air");
        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "effect clear " + user);
        sendCommand(client, "clear " + user);
        sendCommand(client, "kill @e[tag=" + COW_TAG + "]");
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 -90 20");
        sendCommand(
                client,
                "summon minecraft:cow 10003 150 10000.5 "
                        + "{NoAI:1b,NoGravity:1b,PersistenceRequired:1b,Tags:[\""
                        + COW_TAG
                        + "\"]}");
        setupSentAtMs = now;
        LOG.info("clientBot b272-actionbar bulk setup sent (fill/gamemode/effect clear/clear/kill/tp/summon cow)");
        subTicks = 0;
        waitTicks = 0;
        tickWait = 10;
        phase = Phase.SETUP_WAIT;
    }

    private void tickSetupWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        Entity cow = findCow(client);
        boolean cowFound = cow != null;
        if (cowFound) {
            cowStableTicks++;
            cowMissingTicks = 0;
        } else {
            cowStableTicks = 0;
            cowMissingTicks++;
            if (cowMissingTicks == 150 && !resummoned) {
                resummoned = true;
                sendCommand(
                        client,
                        "summon minecraft:cow 10003 150 10000.5 "
                                + "{NoAI:1b,NoGravity:1b,PersistenceRequired:1b,Tags:[\""
                                + COW_TAG
                                + "\"]}");
                LOG.info("clientBot b272-actionbar cow not seen after 150 ticks; re-summoned");
            }
        }
        boolean invReady = isHotbarAndOffhandEmpty(player);
        if (!invReady && waitTicks == 60 && !recleared) {
            recleared = true;
            sendCommand(client, "clear " + user);
        }
        double standDistSq =
                (player.getX() - STAND_POS.x) * (player.getX() - STAND_POS.x)
                        + (player.getY() - STAND_POS.y) * (player.getY() - STAND_POS.y)
                        + (player.getZ() - STAND_POS.z) * (player.getZ() - STAND_POS.z);
        boolean atStand = standDistSq < 4.0;
        if (!atStand && waitTicks == 100 && !retped) {
            retped = true;
            sendCommand(client, "tp " + user + " 10000.5 150 10000.5 -90 20");
        }
        boolean wallReady = now - setupSentAtMs >= SETUP_TO_TRIGGER_A_GAP_MS;
        if (!cowFound || cowStableTicks < 5 || !invReady || !atStand || !wallReady) {
            waitTicks++;
            if (waitTicks > 1600) {
                throw new IllegalStateException(
                        "Setup not ready (cowFound="
                                + cowFound
                                + ", cowStableTicks="
                                + cowStableTicks
                                + ", invReady="
                                + invReady
                                + ", atStand="
                                + atStand
                                + ", wallReady="
                                + wallReady
                                + ", waitTicks="
                                + waitTicks
                                + ")");
            }
            return;
        }
        player.getInventory().setSelectedSlot(0);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        aimAtCow(player, cow);
        cowUuid = cow.getUUID().toString();
        cowDistance = Math.sqrt(player.position().distanceToSqr(cow.position()));
        recordPass(
                "setup",
                "cow="
                        + cowUuid
                        + " dist="
                        + String.format(Locale.ROOT, "%.2f", cowDistance)
                        + "m invEmpty=true stand=10000.5,150,10000.5 cowPos=10003,150,10000.5"
                        + " setupToTriggerGapMs>="
                        + SETUP_TO_TRIGGER_A_GAP_MS,
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.BEFORE_SHOT;
    }

    private void tickBeforeShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        prepareShot(client);
        captureScreenshot(client, "01_before.png");
        recordPass("before_shot", "01_before.png captured before trigger A (no actionbar expected)", now);
        tickWait = 3;
        phase = Phase.TRIGGER_A;
    }

    private void tickTriggerA(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        sendCommand(client, "combat mode life");
        aSentElapsedMs = now - startedAtMs;
        recordPass(
                "trigger_a",
                "sent /combat mode life -> ActionBarOutbox.show(FuguCombat, 生活モード)"
                        + " (same-mode AQUA / switch GREEN), default lease 2000ms",
                now);
        tickWait = 2;
        phase = Phase.A_SHOT_1;
    }

    private void tickAShot1(Minecraft client) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        prepareShot(client);
        captureScreenshot(client, "02_a_100ms.png");
        tickWait = 10;
        phase = Phase.A_SHOT_2;
    }

    private void tickAShot2(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        prepareShot(client);
        captureScreenshot(client, "03_a_600ms.png");
        recordPass(
                "a_shots",
                "02_a_100ms.png + 03_a_600ms.png (trigger A 生活モード visible)",
                now);
        subTicks = 0;
        stableAimTicks = 0;
        tickWait = 2;
        phase = Phase.AIM_B;
    }

    private void tickAimB(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        Entity cow = findCow(client);
        if (cow == null) {
            stableAimTicks = 0;
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("Target cow lost during AIM_B");
            }
            return;
        }
        if (!isHotbarAndOffhandEmpty(player)) {
            stableAimTicks = 0;
            subTicks++;
            if (subTicks == 40 && !recleared) {
                recleared = true;
                sendCommand(client, "clear " + user);
            }
            if (subTicks > 200) {
                throw new IllegalStateException("Hands not empty during AIM_B (bare-hand petting requires empty hand)");
            }
            return;
        }
        aimAtCow(player, cow);
        stableAimTicks++;
        if (stableAimTicks < 6) {
            return;
        }
        cowUuid = cow.getUUID().toString();
        cowDistance = Math.sqrt(player.position().distanceToSqr(cow.position()));
        subTicks = 0;
        phase = Phase.B_TAP_1;
    }

    private void tickBTap1(Minecraft client) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        interactTap(client, player, cow);
        tickWait = 5;
        phase = Phase.B_TAP_2;
    }

    private void tickBTap2(Minecraft client) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        interactTap(client, player, cow);
        tickWait = 2;
        phase = Phase.B_HOLD_START;
    }

    private void tickBHoldStart(Minecraft client) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        client.options.keyUse.setDown(true);
        holdTicks = 0;
        phase = Phase.B_HOLD;
    }

    private void tickBHold(Minecraft client) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        holdTicks++;
        if (holdTicks >= B_HOLD_TICKS) {
            client.options.keyUse.setDown(false);
            tickWait = 2;
            phase = Phase.B_QUICK;
        }
    }

    private void tickBQuick(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        quickPetSent =
                PetNetworking.sendEmoteAction(
                        PetEmoteCodec.ACTION_QUICK_PET, cow.getUUID().toString(), 0.0d);
        bQuickElapsedMs = now - startedAtMs;
        long aToBms = (aSentElapsedMs >= 0L) ? (bQuickElapsedMs - aSentElapsedMs) : -1L;
        recordPass(
                "trigger_b",
                "double-tap interact x2 (5t apart) + bare-hand hold-pet "
                        + B_HOLD_TICKS
                        + "t release + PetNetworking QUICK_PET sent="
                        + quickPetSent
                        + " cow="
                        + cow.getUUID()
                        + " aToQuickMs="
                        + aToBms
                        + " -> ActionBarOutbox.show(FuguPlayerUx, ウシを優しくなでた！ ♥)"
                        + " overwrites A within 2s lease",
                now);
        tickWait = 3;
        phase = Phase.B_SHOT_1;
    }

    private void tickBShot1(Minecraft client) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        prepareShot(client);
        captureScreenshot(client, "04_b_150ms.png");
        tickWait = 7;
        phase = Phase.B_SHOT_2;
    }

    private void tickBShot2(Minecraft client) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        prepareShot(client);
        captureScreenshot(client, "05_b_500ms.png");
        tickWait = 8;
        phase = Phase.B_SHOT_3;
    }

    private void tickBShot3(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        prepareShot(client);
        captureScreenshot(client, "06_b_900ms.png");
        recordPass(
                "b_shots",
                "04_b_150ms.png + 05_b_500ms.png + 06_b_900ms.png (trigger B ウシを優しくなでた！ visible)",
                now);
        tickWait = 38;
        phase = Phase.FADE_SHOT_1;
    }

    private void tickFadeShot1(Minecraft client) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        prepareShot(client);
        captureScreenshot(client, "07_after_fade.png");
        tickWait = 20;
        phase = Phase.FADE_SHOT_2;
    }

    private void tickFadeShot2(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Entity cow = requireCow(client);
        aimAtCow(player, cow);
        prepareShot(client);
        captureScreenshot(client, "08_stable_after_fade.png");
        recordPass(
                "fade_shots",
                "07_after_fade.png (B+~2.8s, lease expired) + 08_stable_after_fade.png (B+~3.8s)"
                        + " (vanilla natural fade, no empty actionbar expected)",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        client.options.keyUse.setDown(false);
        client.options.keyUp.setDown(false);
        client.options.keyShift.setDown(false);
        closeCurrentScreen(client);
        sendCommand(client, "kill @e[tag=" + COW_TAG + "]");
        sendCommand(client, "clear " + user);
        sendCommand(client, "effect clear " + user);
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        if (screenshots.size() != EXPECTED_SCREENSHOTS) {
            throw new IllegalStateException(
                    "Expected " + EXPECTED_SCREENSHOTS + " screenshots, recorded " + screenshots.size());
        }
        recordPass(
                "cleanup",
                "kill @e[tag=" + COW_TAG + "] + clear + effect clear sent; screenshots=" + screenshots.size(),
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private void interactTap(Minecraft client, LocalPlayer player, Entity cow) {
        if (client.gameMode == null) {
            return;
        }
        Vec3 hitPos = cow.position().add(0.0, cow.getBbHeight() * 0.5, 0.0);
        client.gameMode.interact(
                player, cow, new EntityHitResult(cow, hitPos), InteractionHand.MAIN_HAND);
        player.swing(InteractionHand.MAIN_HAND);
    }

    private static void aimAtCow(LocalPlayer player, Entity cow) {
        Vec3 eye = player.getEyePosition(1.0f);
        Vec3 target = cow.position().add(0.0, cow.getBbHeight() * 0.5, 0.0);
        Vec3 d = target.subtract(eye);
        double horiz = Math.sqrt(d.x * d.x + d.z * d.z);
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) Math.toDegrees(Math.atan2(-d.y, horiz));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
    }

    private Entity requireCow(Minecraft client) {
        Entity cow = findCow(client);
        if (cow == null) {
            throw new IllegalStateException(
                    "Target cow (tag=" + COW_TAG + ") not found near " + COW_POS + " at phase=" + phase);
        }
        return cow;
    }

    private Entity findCow(Minecraft client) {
        if (client == null || client.level == null) {
            return null;
        }
        Entity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Entity e : client.level.entitiesForRendering()) {
            if ("cow".equals(e.getType().toShortString()) && e.isAlive()) {
                double d = e.position().distanceToSqr(COW_POS);
                if (d <= 9.0 && d < bestDistSq) {
                    bestDistSq = d;
                    best = e;
                }
            }
        }
        return best;
    }

    private static boolean isHotbarAndOffhandEmpty(LocalPlayer player) {
        for (int i = 0; i < 9; i++) {
            if (!player.getInventory().getItem(i).isEmpty()) {
                return false;
            }
        }
        return player.getOffhandItem().isEmpty();
    }

    private static void prepareShot(Minecraft client) {
        clearVanillaToasts(client);
        clearClientChat(client);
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
        try {
            client.options.keyUse.setDown(false);
            client.options.keyUp.setDown(false);
            client.options.keyShift.setDown(false);
        } catch (Throwable ignored) {
            // best-effort key release
        }
        long now = System.currentTimeMillis();
        String msg =
                t.getClass().getSimpleName()
                        + ": "
                        + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot b272-actionbar failed at phase={}: {}", phase, msg, t);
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
        sb.append("    \"cowUuid\": \"").append(escapeJson(cowUuid)).append("\",\n");
        sb.append("    \"cowDistance\": ").append(formatDoubleOrNull(cowDistance)).append(",\n");
        sb.append("    \"quickPetSent\": ").append(quickPetSent).append(",\n");
        sb.append("    \"holdTicks\": ").append(holdTicks).append(",\n");
        sb.append("    \"aSentElapsedMs\": ").append(aSentElapsedMs).append(",\n");
        sb.append("    \"bQuickElapsedMs\": ").append(bQuickElapsedMs).append(",\n");
        sb.append("    \"setupToTriggerGapMs\": ").append(SETUP_TO_TRIGGER_A_GAP_MS).append("\n");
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

    private static String formatDoubleOrNull(double val) {
        return Double.isFinite(val) ? String.format(Locale.ROOT, "%.4f", val) : "null";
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
