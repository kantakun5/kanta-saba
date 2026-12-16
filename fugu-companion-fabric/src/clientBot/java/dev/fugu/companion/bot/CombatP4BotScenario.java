package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.combat.CombatActorMotionCodec;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.HintMode;
import dev.fugu.companion.client.combat.CombatClientSettings.ShoulderSide;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
import dev.fugu.companion.fabric.client.CombatMenuScreen;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.WorldVfxSample;
import dev.fugu.companion.fabric.client.CombatNetworking;
import dev.fugu.companion.fabric.client.CombatStudioController;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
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
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated 7-step combat-p4 verification runner inside real MC 26.2 client. */
public final class CombatP4BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 120_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final BlockPos DUMMY_BASE_POS = new BlockPos(10000, 149, 10003);

    private enum Phase {
        JOIN_AND_SETUP,
        DUMMY_EXIT_COMBAT_WAIT,
        DUMMY_REQUEST_WAIT,
        DUMMY_PLACE_WAIT,
        ENTER_COMBAT_WAIT,
        LIVE_COMBO_ATTACK,
        LIVE_COMBO_HEAVY_WAIT,
        LIVE_COMBO_SHOT_WAIT,
        LIVE_ULT_TRIGGER,
        LIVE_ULT_CUTIN_WAIT,
        FIRST_PERSON_SETUP,
        FIRST_PERSON_TRIGGER,
        FIRST_PERSON_WAIT,
        REMOTE_ACTOR_SYNC,
        STUDIO_PREPARE_ENTER,
        STUDIO_EVOLVED_WAIT,
        STUDIO_EVOLVED_SHOT,
        STUDIO_DODGE_WAIT,
        STUDIO_DODGE_SHOT,
        STUDIO_EXIT_WAIT,
        HUD_EDITOR_MENU_WAIT,
        HUD_EDITOR_OPEN_WAIT,
        HUD_EDITOR_CUSTOMIZE,
        HUD_CUSTOM_LIVE_SHOT,
        HUD_EDITOR_FINISH,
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
    private boolean finished;
    private boolean sentHunterCommand;
    private boolean sentUltSetup;
    private boolean sentModeToggle;
    private boolean sentDummyCmd;
    private int dummyItemsBefore;
    private ArmorStand targetDummy;
    private int comboStep;
    private long packetsBefore;
    private long skeletalBefore;
    private long trailsBefore;
    private long particlesBefore;
    private long hitstopsBefore;
    private long firstPersonBefore;
    private boolean firstShotTaken;
    private boolean remoteSyncDone;

    public CombatP4BotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
    }

    public void onEndTick(Minecraft client) {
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
            if (!"combat-p4".equals(scenario)) {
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
        failAndStop(
                client,
                new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws Exception {
        switch (phase) {
            case JOIN_AND_SETUP -> tickJoinAndSetup(client);
            case DUMMY_EXIT_COMBAT_WAIT -> tickDummyExitCombatWait(client);
            case DUMMY_REQUEST_WAIT -> tickDummyRequestWait(client);
            case DUMMY_PLACE_WAIT -> tickDummyPlaceWait(client);
            case ENTER_COMBAT_WAIT -> tickEnterCombatWait(client, now);
            case LIVE_COMBO_ATTACK -> tickLiveComboAttack(client);
            case LIVE_COMBO_HEAVY_WAIT -> tickLiveComboHeavyWait(client);
            case LIVE_COMBO_SHOT_WAIT -> tickLiveComboShotWait(client, now);
            case LIVE_ULT_TRIGGER -> tickLiveUltTrigger(client);
            case LIVE_ULT_CUTIN_WAIT -> tickLiveUltCutinWait(client, now);
            case FIRST_PERSON_SETUP -> tickFirstPersonSetup(client);
            case FIRST_PERSON_TRIGGER -> tickFirstPersonTrigger(client);
            case FIRST_PERSON_WAIT -> tickFirstPersonWait(client, now);
            case REMOTE_ACTOR_SYNC -> tickRemoteActorSync(client, now);
            case STUDIO_PREPARE_ENTER -> tickStudioPrepareEnter(client);
            case STUDIO_EVOLVED_WAIT -> tickStudioEvolvedWait(client);
            case STUDIO_EVOLVED_SHOT -> tickStudioEvolvedShot(client);
            case STUDIO_DODGE_WAIT -> tickStudioDodgeWait(client);
            case STUDIO_DODGE_SHOT -> tickStudioDodgeShot(client);
            case STUDIO_EXIT_WAIT -> tickStudioExitWait(client, now);
            case HUD_EDITOR_MENU_WAIT -> tickHudEditorMenuWait(client);
            case HUD_EDITOR_OPEN_WAIT -> tickHudEditorOpenWait(client);
            case HUD_EDITOR_CUSTOMIZE -> tickHudEditorCustomize(client);
            case HUD_CUSTOM_LIVE_SHOT -> tickHudCustomLiveShot(client);
            case HUD_EDITOR_FINISH -> tickHudEditorFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndSetup(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.gui.screen() != null
                || CombatHudState.get().snapshot().isEmpty()) {
            return;
        }
        boolean inArena =
                Math.abs(player.getX() - ARENA_X) < 15.0
                        && Math.abs(player.getZ() - ARENA_Z) < 15.0;
        if (!inArena) {
            return;
        }
        if (!player.getInventory().getItem(0).is(Items.DIAMOND_SWORD)) {
            return;
        }
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        if (!"hunter".equalsIgnoreCase(snap.job())) {
            if (!sentHunterCommand) {
                sendCommand(client, "class hunter");
                sentHunterCommand = true;
            }
            return;
        }
        if (findUltSlot(snap) < 0) {
            if (!sentUltSetup) {
                sendCommand(client, "elite give hunter_ult 1 common");
                sendCommand(client, "combat migrate");
                sendCommand(client, "loadout set 6 hunter_ult");
                sentUltSetup = true;
                subTicks = 0;
                tickWait = 4;
                return;
            }
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("hunter_ult did not appear in loadout after setup");
            }
            return;
        }
        sendCommand(client, "elite souls 100");
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.setLifeFov(0);
        settings.setCombatFov(0);
        settings.setRememberCombatPerspective(true);
        settings.setShoulderSide(ShoulderSide.RIGHT);
        settings.setShoulderDistance(CombatClientSettings.DEFAULT_SHOULDER_DISTANCE);
        settings.setHintMode(HintMode.FULL);
        settings.resetAllHudLayouts();
        clearVanillaToasts(client);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);

        ArmorStand existing = findNearestDummyEntity(client, player);
        if (existing != null) {
            targetDummy = existing;
            player.getInventory().setSelectedSlot(0);
            sentModeToggle = false;
            subTicks = 0;
            phase = Phase.ENTER_COMBAT_WAIT;
            return;
        }
        sentModeToggle = false;
        subTicks = 0;
        phase = Phase.DUMMY_EXIT_COMBAT_WAIT;
    }

    private void tickDummyExitCombatWait(Minecraft client) {
        if (CombatHudState.get().isCombatMode()) {
            if (!sentModeToggle) {
                clickKey(CombatKeyBindings.combatModeKey());
                sentModeToggle = true;
            }
            subTicks++;
            if (subTicks == 45) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 85) {
                throw new IllegalStateException("Failed to enter LIFE mode to place dummy");
            }
            return;
        }
        LocalPlayer player = client.player;
        int existingSlot = findDummyItemSlot(player);
        if (existingSlot >= 0) {
            moveDummyAndPlace(client, player, existingSlot);
            return;
        }
        if (!sentDummyCmd) {
            dummyItemsBefore = countDummyItems(player);
            // B-238: /combat dummy is a paid 2-step purchase; bots use the admin grant path.
            sendCommand(client, "combat admin dummy " + user);
            sentDummyCmd = true;
            subTicks = 0;
        }
        phase = Phase.DUMMY_REQUEST_WAIT;
    }

    private void tickDummyRequestWait(Minecraft client) {
        LocalPlayer player = client.player;
        int slot = findDummyItemSlot(player);
        if (slot < 0 && countDummyItems(player) <= dummyItemsBefore) {
            subTicks++;
            if (subTicks == 25) {
                // B-238: /combat dummy is a paid 2-step purchase; bots use the admin grant path.
            sendCommand(client, "combat admin dummy " + user);
            }
            if (subTicks > 40) {
                throw new IllegalStateException("Training dummy item was not granted by /combat admin dummy");
            }
            return;
        }
        moveDummyAndPlace(client, player, Math.max(0, slot));
    }

    private void moveDummyAndPlace(Minecraft client, LocalPlayer player, int dummySlot) {
        int hotbarTarget = dummySlot <= 8 ? dummySlot : 8;
        if (dummySlot > 8) {
            int menuSlot = findMenuSlotForInventoryIndex(player, dummySlot);
            client.gameMode.handleContainerInput(
                    player.inventoryMenu.containerId,
                    menuSlot,
                    hotbarTarget,
                    ContainerInput.SWAP,
                    player);
        }
        player.getInventory().setSelectedSlot(hotbarTarget);
        Vec3 placePos = new Vec3(10000.5, 150.0, 10003.5);
        aimAt(player, placePos);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(placePos, Direction.UP, DUMMY_BASE_POS, false));
        subTicks = 0;
        tickWait = 2;
        phase = Phase.DUMMY_PLACE_WAIT;
    }

    private void tickDummyPlaceWait(Minecraft client) {
        LocalPlayer player = client.player;
        ArmorStand found = findNearestDummyEntity(client, player);
        if (found == null) {
            subTicks++;
            if (subTicks == 15) {
                Vec3 placePos = new Vec3(10000.5, 150.0, 10003.5);
                aimAt(player, placePos);
                client.gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(placePos, Direction.UP, DUMMY_BASE_POS, false));
            }
            if (subTicks > 45) {
                throw new IllegalStateException("Training dummy ArmorStand did not spawn");
            }
            return;
        }
        targetDummy = found;
        player.getInventory().setSelectedSlot(0);
        sentModeToggle = false;
        subTicks = 0;
        phase = Phase.ENTER_COMBAT_WAIT;
    }

    private void tickEnterCombatWait(Minecraft client, long now) {
        if (!CombatHudState.get().isCombatMode()) {
            if (!sentModeToggle) {
                clickKey(CombatKeyBindings.combatModeKey());
                sentModeToggle = true;
            }
            subTicks++;
            if (subTicks == 45 || subTicks == 70) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 95) {
                throw new IllegalStateException("Failed to enter COMBAT mode");
            }
            return;
        }
        if (CombatStudioController.get().isStudioMode()) {
            throw new IllegalStateException("studioMode must be false during live combat setup");
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        clearVanillaToasts(client);
        aimAtDummy(client.player);

        CombatMotionRuntime rt = CombatMotionRuntime.get();
        rt.reset();
        packetsBefore = rt.receivedActorPacketCount();
        skeletalBefore = rt.totalSkeletalApplies();
        trailsBefore = rt.totalTrailQuadsSubmitted();
        particlesBefore = rt.totalParticlesSubmitted();
        hitstopsBefore = rt.totalHitstopTriggers();
        comboStep = 0;
        firstShotTaken = false;
        subTicks = 0;

        recordPass(
                "join_and_setup_hunter_arena",
                "job=hunter mode=COMBAT studioMode=false dummy=" + targetDummy.getStringUUID(),
                now);
        tickWait = 4;
        phase = Phase.LIVE_COMBO_ATTACK;
    }

    private void tickLiveComboAttack(Minecraft client) {
        LocalPlayer player = client.player;
        if (targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Training dummy missing before live combo");
        }
        player.getInventory().setSelectedSlot(0);
        Vec3 center = new Vec3(targetDummy.getX(), targetDummy.getY() + 1.0, targetDummy.getZ());
        double eyeDist = player.getEyePosition().distanceTo(center);
        if (comboStep == 0 && eyeDist > 2.6 && subTicks < 35) {
            aimAtDummy(player);
            client.options.keyUp.setDown(true);
            subTicks++;
            return;
        }
        client.options.keyUp.setDown(false);
        aimAtDummy(player);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        if (comboStep == 0) {
            client.gameMode.attack(player, targetDummy);
            player.swing(InteractionHand.MAIN_HAND);
            comboStep = 1;
            subTicks = 0;
            return;
        }
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        WorldVfxSample vfx = rt.sampleWorldVfx(player.getUUID(), player.getUUID());
        if (!firstShotTaken
                && rt.receivedActorPacketCount() > packetsBefore
                && rt.totalSkeletalApplies() > skeletalBefore
                && vfx != null
                && !vfx.frame().activeTrails().isEmpty()
                && !vfx.frame().activeParticles().isEmpty()
                && vfx.currentFrame() >= 5.0) {
            clearVanillaToasts(client);
            captureScreenshot(client, "01-live-combo-slash-3p.png");
            firstShotTaken = true;
            tickWait = 0;
            phase = Phase.LIVE_COMBO_HEAVY_WAIT;
            return;
        }
        subTicks++;
        if (vfx == null && (subTicks == 15 || subTicks == 28)) {
            client.gameMode.attack(player, targetDummy);
            player.swing(InteractionHand.MAIN_HAND);
        }
        if (subTicks > 45) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                            "Live combo did not reach peak trail+particle window (pkts=%d skel=%d frame=%.1f)",
                            rt.receivedActorPacketCount() - packetsBefore,
                            rt.totalSkeletalApplies() - skeletalBefore,
                            vfx == null ? -1.0 : vfx.currentFrame()));
        }
    }

    private void tickLiveComboHeavyWait(Minecraft client) {
        aimAtDummy(client.player);
        if (CombatStudioController.get().isStudioMode()) {
            throw new IllegalStateException("studioMode leaked true during live combat");
        }
        hitstopsBefore = CombatMotionRuntime.get().totalHitstopTriggers();
        CombatNetworking.sendAction("HEAVY");
        subTicks = 0;
        tickWait = 0;
        phase = Phase.LIVE_COMBO_SHOT_WAIT;
    }

    private void tickLiveComboShotWait(Minecraft client, long now) {
        aimAtDummy(client.player);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        UUID localId = client.player.getUUID();
        WorldVfxSample vfx = rt.sampleWorldVfx(localId, localId);
        boolean heavyClipActive =
                vfx != null
                        && vfx.clip() != null
                        && vfx.clip().id().startsWith("hunter_heavy");
        boolean peakReady =
                heavyClipActive
                        && rt.totalHitstopTriggers() > hitstopsBefore
                        && !vfx.frame().activeTrails().isEmpty()
                        && !vfx.frame().activeParticles().isEmpty()
                        && vfx.currentFrame() >= 8.0;
        if (!peakReady) {
            subTicks++;
            if (!heavyClipActive && subTicks == 15) {
                CombatNetworking.sendAction("HEAVY");
            }
            if (subTicks > 55) {
                throw new IllegalStateException(
                        String.format(
                                Locale.ROOT,
                                "Live HEAVY did not reach peak trail+particle window (hitstops=%d clip=%s frame=%.1f)",
                                rt.totalHitstopTriggers() - hitstopsBefore,
                                vfx != null && vfx.clip() != null ? vfx.clip().id() : "none",
                                vfx == null ? -1.0 : vfx.currentFrame()));
            }
            return;
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "02-live-heavy-impact.png");
        recordPass(
                "live_combo_skeletal_and_vfx",
                String.format(
                        Locale.ROOT,
                        "pkts=%d skel=%d trails=%d parts=%d hitstops=%d heavyFrame=%.1f",
                        rt.receivedActorPacketCount(),
                        rt.totalSkeletalApplies(),
                        rt.totalTrailQuadsSubmitted(),
                        rt.totalParticlesSubmitted(),
                        rt.totalHitstopTriggers(),
                        vfx.currentFrame()),
                now);
        sendCommand(client, "elite souls 100");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.LIVE_ULT_TRIGGER;
    }

    private void tickLiveUltTrigger(Minecraft client) {
        aimAtDummy(client.player);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        int ultSlot = findUltSlot(snap);
        if (ultSlot < 0) {
            throw new IllegalStateException("No hunter_ult slot found in loadout");
        }
        trailsBefore = CombatMotionRuntime.get().totalTrailQuadsSubmitted();
        particlesBefore = CombatMotionRuntime.get().totalParticlesSubmitted();
        CombatNetworking.triggerSkill(ultSlot);
        subTicks = 0;
        phase = Phase.LIVE_ULT_CUTIN_WAIT;
    }

    private void tickLiveUltCutinWait(Minecraft client, long now) {
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        CutinEvent cutin = rt.localActiveCutin(client);
        WorldVfxSample ultSample =
                client.player == null
                        ? null
                        : rt.sampleWorldVfx(client.player.getUUID(), client.player.getUUID());
        boolean ultClipActive =
                ultSample != null
                        && ultSample.clip() != null
                        && ultSample.clip().id().startsWith("hunter_ult");
        boolean ultVfxReady =
                cutin != null
                        && ultClipActive
                        && ultSample.currentFrame() >= 10.0
                        && !ultSample.frame().activeTrails().isEmpty()
                        && !ultSample.frame().activeParticles().isEmpty();
        if (!ultVfxReady) {
            subTicks++;
            if (!ultClipActive && subTicks == 20) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElse(null);
                int ultSlot = snap == null ? 3 : Math.max(0, findUltSlot(snap));
                CombatNetworking.triggerSkill(ultSlot);
            }
            if (subTicks > 60) {
                throw new IllegalStateException(
                        String.format(
                                Locale.ROOT,
                                "Live ult cutin+VFX did not activate (studioMode=false, cutin=%s, frame=%.1f)",
                                cutin == null ? "null" : cutin.title(),
                                ultSample == null ? -1.0 : ultSample.currentFrame()));
            }
            return;
        }
        if (CombatStudioController.get().isStudioMode()) {
            throw new IllegalStateException("studioMode must be false during live ult cutin");
        }
        if (!CombatStudioOverlay.isCutinHidingOtherHud()) {
            throw new IllegalStateException("CombatStudioOverlay.isCutinHidingOtherHud() must be true during live ult cutin");
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "03-live-ult-cutin-3p.png");
        recordPass(
                "live_ult_cutin_and_vfx",
                String.format(
                        Locale.ROOT,
                        "title=%s studioMode=false frame=%.1f trails=%d parts=%d",
                        cutin.title(),
                        ultSample.currentFrame(),
                        rt.totalTrailQuadsSubmitted(),
                        rt.totalParticlesSubmitted()),
                now);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.FIRST_PERSON_SETUP;
    }

    private void tickFirstPersonSetup(Minecraft client) {
        LocalPlayer player = client.player;
        client.options.setCameraType(CameraType.FIRST_PERSON);
        player.getInventory().setSelectedSlot(0);
        if (targetDummy != null && !targetDummy.isRemoved()) {
            double dx = targetDummy.getX() - player.getX();
            double dz = targetDummy.getZ() - player.getZ();
            double horizDist = Math.hypot(dx, dz);
            if (horizDist < 2.75 && subTicks < 18) {
                aimAtDummyForFirstPerson(player);
                client.options.keyUp.setDown(false);
                client.options.keyDown.setDown(true);
                subTicks++;
                return;
            }
            if (horizDist > 3.25 && subTicks < 18) {
                aimAtDummyForFirstPerson(player);
                client.options.keyDown.setDown(false);
                client.options.keyUp.setDown(true);
                subTicks++;
                return;
            }
        }
        client.options.keyUp.setDown(false);
        client.options.keyDown.setDown(false);
        aimAtDummyForFirstPerson(player);
        firstPersonBefore = CombatMotionRuntime.get().totalFirstPersonApplies();
        subTicks = 0;
        tickWait = 2;
        phase = Phase.FIRST_PERSON_TRIGGER;
    }

    private void tickFirstPersonTrigger(Minecraft client) {
        LocalPlayer player = client.player;
        player.getInventory().setSelectedSlot(0);
        aimAtDummyForFirstPerson(player);
        if (targetDummy != null && !targetDummy.isRemoved()) {
            client.gameMode.attack(player, targetDummy);
            player.swing(InteractionHand.MAIN_HAND);
        } else {
            CombatNetworking.triggerSkill(0);
        }
        subTicks = 0;
        phase = Phase.FIRST_PERSON_WAIT;
    }

    private void tickFirstPersonWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        aimAtDummyForFirstPerson(player);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        WorldVfxSample vfx = rt.sampleWorldVfx(player.getUUID(), player.getUUID());
        boolean ready =
                rt.totalFirstPersonApplies() > firstPersonBefore
                        && vfx != null
                        && !vfx.frame().activeTrails().isEmpty()
                        && !vfx.frame().activeParticles().isEmpty();
        if (!ready) {
            subTicks++;
            if (vfx == null && (subTicks == 15 || subTicks == 28) && targetDummy != null && !targetDummy.isRemoved()) {
                client.gameMode.attack(player, targetDummy);
                player.swing(InteractionHand.MAIN_HAND);
            }
            if (subTicks > 50) {
                throw new IllegalStateException(
                        "First-person motion+VFX did not apply (totalFirstPersonApplies="
                                + rt.totalFirstPersonApplies()
                                + ", frame="
                                + (vfx == null ? -1.0 : vfx.currentFrame())
                                + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "04-first-person-motion.png");
        recordPass(
                "first_person_motion",
                String.format(
                        Locale.ROOT,
                        "totalFirstPersonApplies=%d lastWeaponRot=%.2f frame=%.1f",
                        rt.totalFirstPersonApplies(),
                        rt.lastFirstPersonWeaponRot(),
                        vfx.currentFrame()),
                now);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        subTicks = 0;
        tickWait = 12;
        phase = Phase.REMOTE_ACTOR_SYNC;
    }

    private void tickRemoteActorSync(Minecraft client, long now) {
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        if (rt.localActiveCutin(client) != null) {
            subTicks++;
            if (subTicks <= 40) {
                return;
            }
            throw new IllegalStateException("Previous local cutin did not expire before remote sync test");
        }
        UUID remoteUuid = UUID.fromString("11111111-2222-3333-4444-555555555555");
        byte[] wire =
                CombatActorMotionCodec.encode(
                        ActorMotionPacket.play(remoteUuid, "hunter_basic_3", 1.0f, 3));
        ActorMotionPacket decoded = CombatActorMotionCodec.decode(wire);
        rt.handleActorPacket(client, decoded);
        if (rt.actors().sample(remoteUuid).isEmpty()) {
            throw new IllegalStateException("Remote actor sample missing after FCA1 decode");
        }
        if (rt.localActiveCutin(client) != null) {
            throw new IllegalStateException("Remote actor motion hijacked local cutin");
        }
        byte[] stopWire = CombatActorMotionCodec.encode(ActorMotionPacket.stop(remoteUuid));
        rt.handleActorPacket(client, CombatActorMotionCodec.decode(stopWire));
        remoteSyncDone = true;
        recordPass(
                "multiplayer_remote_actor_sync",
                "remoteUuid=" + remoteUuid + " isolated=true",
                now);

        sendCommand(client, "kill @e[tag=fugu_combat_training_dummy]");
        targetDummy = null;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.STUDIO_PREPARE_ENTER;
    }

    private void tickStudioPrepareEnter(Minecraft client) {
        sendCommand(client, "combat studio enter");
        sendCommand(client, "combat studio play hunter_ult_evolved 0.5");
        sendCommand(client, "combat studio frame 16");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.STUDIO_EVOLVED_WAIT;
    }

    private void tickStudioEvolvedWait(Minecraft client) {
        CombatStudioController ctrl = CombatStudioController.get();
        CutinEvent cutin = ctrl.activeCutin();
        if (!ctrl.isStudioMode()
                || cutin == null
                || !"百獣の王".equals(cutin.title())
                || Math.round(ctrl.currentFrame()) != 16) {
            subTicks++;
            if (subTicks == 15) {
                sendCommand(client, "combat studio frame 16");
            }
            if (subTicks > 45) {
                throw new IllegalStateException(
                        "Studio hunter_ult_evolved did not settle at F16 (studioMode="
                                + ctrl.isStudioMode()
                                + ", cutin="
                                + (cutin == null ? "null" : cutin.title())
                                + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        tickWait = 2;
        phase = Phase.STUDIO_EVOLVED_SHOT;
    }

    private void tickStudioEvolvedShot(Minecraft client) {
        if (!CombatStudioOverlay.isCutinHidingOtherHud()) {
            throw new IllegalStateException("CombatStudioOverlay.isCutinHidingOtherHud() must be true during studio ult cutin");
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "05-studio-ult-evolved.png");
        sendCommand(client, "combat studio play hunter_just_dodge 0.5");
        sendCommand(client, "combat studio frame 12");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.STUDIO_DODGE_WAIT;
    }

    private void tickStudioDodgeWait(Minecraft client) {
        CombatStudioController ctrl = CombatStudioController.get();
        if (ctrl.activeClip() == null
                || !"hunter_just_dodge".equals(ctrl.activeClip().id())
                || Math.round(ctrl.currentFrame()) != 12) {
            subTicks++;
            if (subTicks == 15) {
                sendCommand(client, "combat studio frame 12");
            }
            if (subTicks > 45) {
                throw new IllegalStateException("Studio hunter_just_dodge did not settle at F12");
            }
            return;
        }
        clearVanillaToasts(client);
        tickWait = 2;
        phase = Phase.STUDIO_DODGE_SHOT;
    }

    private void tickStudioDodgeShot(Minecraft client) {
        clearVanillaToasts(client);
        captureScreenshot(client, "06-studio-just-dodge.png");
        sendCommand(client, "combat studio exit");
        if (targetDummy != null && !targetDummy.isRemoved()) {
            sendCommand(client, "kill " + targetDummy.getStringUUID());
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.STUDIO_EXIT_WAIT;
    }

    private void tickStudioExitWait(Minecraft client, long now) throws IOException {
        if (CombatStudioController.get().isStudioMode()) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to exit studio mode");
            }
            return;
        }
        recordPass(
                "studio_new_clips_evolved_and_dodge",
                "clips=hunter_ult_evolved@16,hunter_just_dodge@12",
                now);
        clearVanillaToasts(client);
        clickKey(CombatKeyBindings.combatMenuKey());
        subTicks = 0;
        tickWait = 3;
        phase = Phase.HUD_EDITOR_MENU_WAIT;
    }

    private void tickHudEditorMenuWait(Minecraft client) {
        if (!(client.gui.screen() instanceof CombatMenuScreen menu)) {
            subTicks++;
            if ((subTicks == 5 || subTicks == 12) && client.gui.screen() == null) {
                clickKey(CombatKeyBindings.combatMenuKey());
            }
            if (subTicks > 25) {
                throw new IllegalStateException(
                        "Expected CombatMenuScreen via I for HUD editor, got: " + client.gui.screen());
            }
            return;
        }
        assertNoOverlappingWidgets(menu, "CombatMenuScreen");
        Button hudBtn = assertButtonVisibleAndInBounds(menu, "HUD配置・サイズ編集");
        pressButton(hudBtn);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.HUD_EDITOR_OPEN_WAIT;
    }

    private void tickHudEditorOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen editor)) {
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException(
                        "Expected CombatHudLayoutScreen after click, got: " + client.gui.screen());
            }
            return;
        }
        if (editor.partRect(HudPart.SKILL_BAR) == null) {
            subTicks++;
            if (subTicks > 15) {
                throw new IllegalStateException("CombatHudLayoutScreen did not populate SKILL_BAR rect");
            }
            return;
        }
        assertNoOverlappingWidgets(editor, "CombatHudLayoutScreen");
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "07-hud-layout-editor.png");
        tickWait = 2;
        phase = Phase.HUD_EDITOR_CUSTOMIZE;
    }

    private void tickHudEditorCustomize(Minecraft client) throws IOException {
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen editor)) {
            throw new IllegalStateException(
                    "Lost CombatHudLayoutScreen before customization: " + client.gui.screen());
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        ScreenRect beforeRect = editor.partRect(HudPart.SKILL_BAR);
        if (beforeRect == null) {
            throw new IllegalStateException("CombatHudLayoutScreen missing SKILL_BAR rect before drag");
        }
        HudPartConfig beforeDrag = settings.hudLayout(HudPart.SKILL_BAR);
        double startX = beforeRect.x() + beforeRect.width() * 0.5;
        double startY = beforeRect.y() + beforeRect.height() * 0.5;
        double dragDx = -60.0;
        double dragDy = -30.0;
        MouseButtonInfo leftButton = new MouseButtonInfo(0, 0);
        if (!editor.mouseClicked(new MouseButtonEvent(startX, startY, leftButton), false)) {
            throw new IllegalStateException("mouseClicked did not select SKILL_BAR");
        }
        if (!editor.mouseDragged(
                new MouseButtonEvent(startX + dragDx, startY + dragDy, leftButton),
                dragDx,
                dragDy)) {
            throw new IllegalStateException("mouseDragged did not move SKILL_BAR");
        }
        if (!editor.mouseReleased(
                new MouseButtonEvent(startX + dragDx, startY + dragDy, leftButton))) {
            throw new IllegalStateException("mouseReleased did not complete SKILL_BAR drag");
        }
        HudPartConfig afterDrag = settings.hudLayout(HudPart.SKILL_BAR);
        if (Math.abs(afterDrag.xRatio() - beforeDrag.xRatio()) < 0.01f
                && Math.abs(afterDrag.yRatio() - beforeDrag.yRatio()) < 0.01f) {
            throw new IllegalStateException(
                    "Mouse drag did not update SKILL_BAR position (before="
                            + beforeDrag
                            + ", after="
                            + afterDrag
                            + ")");
        }

        settings.setHudLayout(HudPart.SKILL_BAR, new HudPartConfig(0.70f, 0.65f, 0.50f, 0.80f));
        settings.alignHudX(HudPart.SKILL_BAR, 0.0f);
        verifyHudProperties(client, "0.7", "0.65", "0.0", "0.8");

        client.gui.setScreen(null);
        if (!CombatHudState.get().isCombatMode()) {
            clickKey(CombatKeyBindings.combatModeKey());
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        settings.setShoulderSide(ShoulderSide.RIGHT);
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.HUD_CUSTOM_LIVE_SHOT;
    }

    private void tickHudCustomLiveShot(Minecraft client) {
        if (!CombatHudState.get().isCombatMode()) {
            subTicks++;
            if (subTicks == 15) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to maintain COMBAT mode for custom HUD screenshot");
            }
            return;
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "08-custom-hud-left-70pct.png");
        phase = Phase.HUD_EDITOR_FINISH;
    }

    private void tickHudEditorFinish(Minecraft client, long now) throws IOException {
        CombatClientSettings.get().resetAllHudLayouts();
        recordPass(
                "hud_layout_editor_and_custom_hud",
                "skillBar=scale:0.7,opacity:0.65,x:0.0,y:0.8",
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private static void verifyHudProperties(
            Minecraft client,
            String expectedScale,
            String expectedOpacity,
            String expectedX,
            String expectedY)
            throws IOException {
        if (client.gameDirectory == null) {
            throw new IllegalStateException("gameDirectory is null");
        }
        Path propsFile =
                client.gameDirectory
                        .toPath()
                        .resolve("config")
                        .resolve("fugu-companion")
                        .resolve("combat.properties");
        if (!Files.isRegularFile(propsFile)) {
            throw new IllegalStateException("Missing combat.properties at " + propsFile);
        }
        String raw = Files.readString(propsFile, StandardCharsets.UTF_8);
        Properties p = new Properties();
        try (var in = Files.newInputStream(propsFile)) {
            p.load(in);
        }
        if (!expectedScale.equals(p.getProperty("hudSkillBarScale")) || !raw.contains("hudSkillBarScale=" + expectedScale)) {
            throw new IllegalStateException("combat.properties hudSkillBarScale expected " + expectedScale + " got " + p.getProperty("hudSkillBarScale"));
        }
        if (!expectedOpacity.equals(p.getProperty("hudSkillBarOpacity")) || !raw.contains("hudSkillBarOpacity=" + expectedOpacity)) {
            throw new IllegalStateException("combat.properties hudSkillBarOpacity expected " + expectedOpacity + " got " + p.getProperty("hudSkillBarOpacity"));
        }
        if (!expectedX.equals(p.getProperty("hudSkillBarX")) || !raw.contains("hudSkillBarX=" + expectedX)) {
            throw new IllegalStateException("combat.properties hudSkillBarX expected " + expectedX + " got " + p.getProperty("hudSkillBarX"));
        }
        if (!expectedY.equals(p.getProperty("hudSkillBarY")) || !raw.contains("hudSkillBarY=" + expectedY)) {
            throw new IllegalStateException("combat.properties hudSkillBarY expected " + expectedY + " got " + p.getProperty("hudSkillBarY"));
        }
    }

    private static void assertNoOverlappingWidgets(Screen screen, String label) {
        List<AbstractWidget> visible = new ArrayList<>();
        for (AbstractWidget w : Screens.getWidgets(screen)) {
            if (!w.visible) {
                continue;
            }
            if (w.getWidth() <= 0
                    || w.getHeight() <= 0
                    || w.getX() < 0
                    || w.getY() < 0
                    || w.getRight() > screen.width
                    || w.getBottom() > screen.height) {
                throw new IllegalStateException(
                        String.format(
                                Locale.ROOT,
                                "%s widget '%s' out of bounds (%d,%d,%dx%d) screen=(%dx%d)",
                                label,
                                w.getMessage().getString(),
                                w.getX(),
                                w.getY(),
                                w.getWidth(),
                                w.getHeight(),
                                screen.width,
                                screen.height));
            }
            visible.add(w);
        }
        for (int i = 0; i < visible.size(); i++) {
            AbstractWidget a = visible.get(i);
            for (int j = i + 1; j < visible.size(); j++) {
                AbstractWidget b = visible.get(j);
                if (a.getX() < b.getRight()
                        && a.getRight() > b.getX()
                        && a.getY() < b.getBottom()
                        && a.getBottom() > b.getY()) {
                    throw new IllegalStateException(
                            String.format(
                                    Locale.ROOT,
                                    "%s widgets overlap: '%s' (%d,%d,%dx%d) vs '%s' (%d,%d,%dx%d)",
                                    label,
                                    a.getMessage().getString(),
                                    a.getX(),
                                    a.getY(),
                                    a.getWidth(),
                                    a.getHeight(),
                                    b.getMessage().getString(),
                                    b.getX(),
                                    b.getY(),
                                    b.getWidth(),
                                    b.getHeight()));
                }
            }
        }
    }

    private static Button assertButtonVisibleAndInBounds(Screen screen, String needle) {
        Button found = null;
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button && button.getMessage().getString().contains(needle)) {
                found = button;
                break;
            }
        }
        if (found == null) {
            throw new IllegalStateException(screen.getClass().getSimpleName() + " missing " + needle + " button");
        }
        if (!found.visible || !found.active) {
            throw new IllegalStateException(needle + " button not visible/active");
        }
        if (found.getX() < 0 || found.getY() < 0 || found.getRight() > screen.width || found.getBottom() > screen.height) {
            throw new IllegalStateException(needle + " button out of bounds");
        }
        return found;
    }

    private static void pressButton(Button button) {
        double cx = button.getX() + button.getWidth() * 0.5;
        double cy = button.getY() + button.getHeight() * 0.5;
        button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
    }

    private static int findUltSlot(CombatStateSnapshot snap) {
        for (SkillSlotState slot : snap.slots()) {
            if ("hunter_ult".equals(slot.id()) || slot.ult()) {
                return slot.slot();
            }
        }
        return -1;
    }

    private void aimAtDummy(LocalPlayer player) {
        if (player == null || targetDummy == null) {
            return;
        }
        aimAt(player, new Vec3(targetDummy.getX(), targetDummy.getY() + 1.0, targetDummy.getZ()));
    }

    private void aimAtDummyForFirstPerson(LocalPlayer player) {
        if (player == null || targetDummy == null) {
            return;
        }
        Vec3 eye = player.getEyePosition();
        double dx = targetDummy.getX() - eye.x;
        double dz = targetDummy.getZ() - eye.z;
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        // Slight downward pitch keeps dummy hologram inside the viewport while centering the 3D slash.
        player.setXRot(5.0f);
    }

    private static void aimAt(LocalPlayer player, Vec3 target) {
        Vec3 eye = player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        float pitch = (float) -(Math.atan2(dy, horiz) * (180.0 / Math.PI));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
    }

    private static int countDummyItems(LocalPlayer player) {
        int count = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (isDummyItemStack(stack)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static int findDummyItemSlot(LocalPlayer player) {
        for (int i = 0; i < 36; i++) {
            if (isDummyItemStack(player.getInventory().getItem(i))) {
                return i;
            }
        }
        return -1;
    }

    private static int findMenuSlotForInventoryIndex(LocalPlayer player, int invSlot) {
        for (Slot slot : player.inventoryMenu.slots) {
            if (slot.container == player.getInventory() && slot.getContainerSlot() == invSlot) {
                return slot.index;
            }
        }
        return invSlot;
    }

    private static boolean isDummyItemStack(ItemStack stack) {
        return stack != null
                && !stack.isEmpty()
                && stack.is(Items.ARMOR_STAND)
                && stack.getHoverName().getString().contains("訓練かかし");
    }

    private static ArmorStand findNearestDummyEntity(Minecraft client, LocalPlayer player) {
        if (client.level == null || player == null) {
            return null;
        }
        List<ArmorStand> list =
                client.level.getEntitiesOfClass(
                        ArmorStand.class,
                        player.getBoundingBox().inflate(8.0),
                        stand ->
                                !stand.isRemoved()
                                        && stand.hasCustomName()
                                        && stand.getCustomName() != null
                                        && stand.getCustomName().getString().contains("かかし"));
        return list.stream()
                .min(Comparator.comparingDouble(player::distanceToSqr))
                .orElse(null);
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
                t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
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
        shutdownClient(client);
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
            // best-effort disconnect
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
        CombatMotionRuntime rt = CombatMotionRuntime.get();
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
        sb.append("    \"receivedActorPacketCount\": ").append(rt.receivedActorPacketCount()).append(",\n");
        sb.append("    \"totalSkeletalApplies\": ").append(rt.totalSkeletalApplies()).append(",\n");
        sb.append("    \"totalFirstPersonApplies\": ").append(rt.totalFirstPersonApplies()).append(",\n");
        sb.append("    \"totalTrailQuadsSubmitted\": ").append(rt.totalTrailQuadsSubmitted()).append(",\n");
        sb.append("    \"totalParticlesSubmitted\": ").append(rt.totalParticlesSubmitted()).append(",\n");
        sb.append("    \"totalHitstopTriggers\": ").append(rt.totalHitstopTriggers()).append(",\n");
        sb.append("    \"remoteSyncVerified\": ").append(remoteSyncDone).append("\n");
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

    private static void clickKey(KeyMapping mapping) {
        KeyMapping.click(mapping.getDefaultKey());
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
