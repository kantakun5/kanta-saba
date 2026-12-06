package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetBackAccessoryState;
import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.pet.PetHudSnapshot;
import dev.fugu.companion.client.pet.PetHudSnapshot.HudPetEntry;
import dev.fugu.companion.client.pet.PetSnapshot;
import dev.fugu.companion.client.pet.PetSnapshot.PetEntry;
import dev.fugu.companion.fabric.client.PetNetworking;
import dev.fugu.companion.fabric.client.PetTerminalScreen;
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
import java.util.UUID;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Items;
import net.minecraft.world.scores.PlayerTeam;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated real-client OpenGL showcase scenario for B-183 Fortnite-style Pet Back Accessories
 * (Bonesy Wolf Crate, Shoulder Straps, Sneak Tilt, Portable Aquarium Axolotl & Tropical Fish,
 * and Pet Terminal aquatic overview).
 */
public final class PetBackpacksBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final int POSE_SETTLE_TICKS = 12;
    private static final int CLEAN_FRAME_TICKS = 8;

    private enum Phase {
        JOIN_AND_PREPARE,
        DEMO_WAIT,
        TERMINAL_INIT_WAIT,
        BONESY_MOUNT_WAIT,
        BONESY_BACK_POSE,
        BONESY_BACK_SETTLE,
        BONESY_BACK_SHOT,
        BONESY_FRONT_POSE,
        BONESY_FRONT_SETTLE,
        BONESY_FRONT_SHOT,
        BONESY_SNEAK_POSE,
        BONESY_SNEAK_SETTLE,
        BONESY_SNEAK_SHOT,
        BONESY_DISMOUNT_OPEN,
        AXOLOTL_SWITCH_WAIT,
        AXOLOTL_POSE,
        AXOLOTL_SETTLE,
        AXOLOTL_SHOT,
        FISH_OPEN,
        FISH_SWITCH_WAIT,
        FISH_POSE,
        FISH_SETTLE,
        FISH_SHOT,
        TERMINAL_AQUATIC_OPEN,
        TERMINAL_AQUATIC_WAIT,
        TERMINAL_AQUATIC_SHOT,
        CLEAN_FRAME_WAIT,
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
    private Phase afterCleanPhase = Phase.DONE;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int cleanTicks;
    private int subTicks;
    private boolean finished;
    private boolean lifeModeSent;
    private boolean stageBuilt;
    private boolean demoSent;
    private boolean dismountSent;
    private boolean equipSent;
    private int prepWaitTicks;
    private int failFlushTicks = -1;

    private String pochiPetId = "";
    private String upaPetId = "";
    private String nimoPetId = "";

    private boolean bonesySynced;
    private boolean axolotlAquariumSynced;
    private boolean fishAquariumSynced;
    private int suppressedFallbackCount;
    private int petsObserved;
    private int hudEntriesObserved;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public PetBackpacksBotScenario(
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
            if (!"pet-backpacks".equals(scenario)) {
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
            case DEMO_WAIT -> tickDemoWait(client);
            case TERMINAL_INIT_WAIT -> tickTerminalInitWait(client);
            case BONESY_MOUNT_WAIT -> tickBonesyMountWait(client);
            case BONESY_BACK_POSE -> tickBonesyBackPose(client);
            case BONESY_BACK_SETTLE -> startCleanWait(client, Phase.BONESY_BACK_SHOT);
            case BONESY_BACK_SHOT -> tickBonesyBackShot(client, now);
            case BONESY_FRONT_POSE -> tickBonesyFrontPose(client);
            case BONESY_FRONT_SETTLE -> startCleanWait(client, Phase.BONESY_FRONT_SHOT);
            case BONESY_FRONT_SHOT -> tickBonesyFrontShot(client, now);
            case BONESY_SNEAK_POSE -> tickBonesySneakPose(client);
            case BONESY_SNEAK_SETTLE -> startCleanWait(client, Phase.BONESY_SNEAK_SHOT);
            case BONESY_SNEAK_SHOT -> tickBonesySneakShot(client, now);
            case BONESY_DISMOUNT_OPEN -> tickBonesyDismountOpen(client);
            case AXOLOTL_SWITCH_WAIT -> tickAxolotlSwitchWait(client);
            case AXOLOTL_POSE -> tickAxolotlPose(client);
            case AXOLOTL_SETTLE -> startCleanWait(client, Phase.AXOLOTL_SHOT);
            case AXOLOTL_SHOT -> tickAxolotlShot(client, now);
            case FISH_OPEN -> tickFishOpen(client);
            case FISH_SWITCH_WAIT -> tickFishSwitchWait(client);
            case FISH_POSE -> tickFishPose(client);
            case FISH_SETTLE -> startCleanWait(client, Phase.FISH_SHOT);
            case FISH_SHOT -> tickFishShot(client, now);
            case TERMINAL_AQUATIC_OPEN -> tickTerminalAquaticOpen(client);
            case TERMINAL_AQUATIC_WAIT -> tickTerminalAquaticWait(client);
            case TERMINAL_AQUATIC_SHOT -> tickTerminalAquaticShot(client, now);
            case CLEAN_FRAME_WAIT -> tickCleanFrameWait(client);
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
        prepWaitTicks++;
        if (!player.getInventory().getItem(0).is(Items.DIAMOND_SWORD) || prepWaitTicks < 30) {
            if (prepWaitTicks > 140) {
                throw new IllegalStateException("RCON join-prep (DIAMOND_SWORD) did not complete");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
            PetClientState.get().ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        CompanionHudState.get().setPerformanceDisplayEnabled(false);
        CompanionHudState.get().setClientUpdateNotice("");
        PetClientState.get().setHudLocallyEnabled(true);
        client.options.keyShift.setDown(false);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        selectEmptyHotbarSlot(player);
        if (!stageBuilt) {
            sendCommand(client, "effect clear @s");
            sendCommand(client, "team leave @s");
            buildGardenStage(client);
            sendCommand(client, "tp @s 10000.5 150 10000.8 0 10");
            stageBuilt = true;
            tickWait = 6;
            return;
        }
        if (!demoSent) {
            sendCommand(client, "effect clear @s");
            sendCommand(client, "team leave @s");
            sendCommand(client, "pet hud on");
            sendCommand(client, "pet admin demo-backpacks");
            demoSent = true;
            subTicks = 0;
            tickWait = 20;
            phase = Phase.DEMO_WAIT;
        }
    }

    private void tickDemoWait(Minecraft client) {
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        if (!PetClientState.get().shouldRenderHud() || hud.entries().size() < 3) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException(
                        "PetStatusHudOverlay did not receive 3 active demo-backpacks entries (actual="
                                + hud.entries().size()
                                + ")");
            }
            return;
        }
        hudEntriesObserved = hud.entries().size();
        sendCommand(client, "pet");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.TERMINAL_INIT_WAIT;
    }

    private void tickTerminalInitWait(Minecraft client) {
        if (!(client.gui.screen() instanceof PetTerminalScreen screen)
                || !PetClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "pet");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("PetTerminalScreen did not open via /pet");
            }
            return;
        }
        PetSnapshot snap = PetClientState.get().snapshot();
        petsObserved = snap.pets().size();
        if (petsObserved < 5) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Expected 5 demo-backpacks pets in PetTerminalScreen, actual=" + petsObserved);
            }
            return;
        }
        PetEntry pochi = findPet(snap, "ポチ", PetBackAccessorySnapshot.SPECIES_WOLF);
        PetEntry upa = findPet(snap, "ウパ", PetBackAccessorySnapshot.SPECIES_AXOLOTL);
        PetEntry nimo = findPet(snap, "ニモ", PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH);
        if (pochi == null || upa == null || nimo == null) {
            throw new IllegalStateException(
                    "Missing expected demo-backpacks pet entries (pochi="
                            + (pochi != null)
                            + ", upa="
                            + (upa != null)
                            + ", nimo="
                            + (nimo != null)
                            + ")");
        }
        pochiPetId = pochi.id();
        upaPetId = upa.id();
        nimoPetId = nimo.id();

        boolean selectedOk =
                snap.selectedPet() != null && pochiPetId.equalsIgnoreCase(snap.selectedPet().id());
        boolean tabOk = PetSnapshot.TAB_OVERVIEW.equals(snap.tab());
        if (!selectedOk || !tabOk) {
            if (subTicks == 0 || subTicks == 15 || subTicks == 30) {
                if (!selectedOk) {
                    screen.selectPetForTest(pochiPetId);
                }
                if (!tabOk) {
                    screen.switchTabForTest(PetSnapshot.TAB_OVERVIEW);
                }
            }
            subTicks++;
            if (subTicks > 50) {
                throw new IllegalStateException("Failed to select ポチ on OVERVIEW");
            }
            return;
        }
        PetNetworking.backpack(pochiPetId, snap.generation());
        subTicks = 0;
        tickWait = 2;
        phase = Phase.BONESY_MOUNT_WAIT;
    }

    private void tickBonesyMountWait(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        Optional<BackEntry> backOpt = PetBackAccessoryState.get().entryForPlayer(player.getUUID());
        boolean hudMounted = isPetInStatus(hud, pochiPetId, PetSnapshot.STATUS_BACKPACK);
        boolean snapMounted =
                snap.selectedPet() != null
                        && pochiPetId.equalsIgnoreCase(snap.selectedPet().id())
                        && PetSnapshot.STATUS_BACKPACK.equals(snap.selectedPet().status());
        boolean backSynced =
                backOpt.isPresent()
                        && PetBackAccessorySnapshot.STYLE_BONESY_CRATE.equals(backOpt.get().carrierStyle())
                        && PetBackAccessorySnapshot.SPECIES_WOLF.equals(backOpt.get().species());
        if (!hudMounted || !snapMounted || !backSynced) {
            subTicks++;
            if (subTicks == 20) {
                PetNetworking.backpack(pochiPetId, snap.generation());
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Bonesy Wolf backpack did not sync (hudMounted="
                                + hudMounted
                                + ", snapMounted="
                                + snapMounted
                                + ", backSynced="
                                + backSynced
                                + ")");
            }
            return;
        }
        bonesySynced = true;
        recordSuppressedObservation(client, backOpt.get());
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.BONESY_BACK_POSE;
    }

    private void tickBonesyBackPose(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException("Screen remained open before 01-bonesy-wolf-back");
            }
            return;
        }
        LocalPlayer player = requirePlayer(client);
        selectEmptyHotbarSlot(player);
        client.options.keyShift.setDown(false);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        sendCommand(client, "effect clear @s");
        sendCommand(client, "team leave @s");
        sendCommand(client, "tp @s 10000.5 150 10002.0 8 14");
        poseAllayNearby(client);
        tuckUnmountedAquaticPetsBehindCamera(client);
        subTicks = 0;
        tickWait = POSE_SETTLE_TICKS;
        phase = Phase.BONESY_BACK_SETTLE;
    }

    private void tickBonesyBackShot(Minecraft client, long now) {
        assertNoScreenOpen(client, "01-bonesy-wolf-back.png");
        BackEntry entry =
                requireBackAccessory(
                        client,
                        PetBackAccessorySnapshot.STYLE_BONESY_CRATE,
                        PetBackAccessorySnapshot.SPECIES_WOLF);
        assertHudBackpack(pochiPetId, "ポチ");
        recordSuppressedObservation(client, entry);
        prepareCleanFrame(client);
        captureScreenshot(client, "01-bonesy-wolf-back.png");
        recordPass(
                "bonesy_wolf_back",
                "style=" + entry.carrierStyle() + " species=" + entry.species() + " camera=THIRD_PERSON_BACK",
                now);
        phase = Phase.BONESY_FRONT_POSE;
    }

    private void tickBonesyFrontPose(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        selectEmptyHotbarSlot(player);
        client.options.keyShift.setDown(false);
        client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        // Torso faces 180 (-Z); during clean settle we rotate head/camera to 136 (44 deg front-left 3/4)
        sendCommand(client, "tp @s 10000.5 150 10002.0 180 6");
        poseAllayNearby(client);
        subTicks = 0;
        tickWait = POSE_SETTLE_TICKS;
        phase = Phase.BONESY_FRONT_SETTLE;
    }

    private static void applyFrontThreeQuarterAngle(Minecraft client) {
        if (client == null || client.player == null) {
            return;
        }
        LocalPlayer p = client.player;
        p.yBodyRot = 180.0f;
        p.yBodyRotO = 180.0f;
        p.setYRot(136.0f);
        p.yRotO = 136.0f;
        p.yHeadRot = 136.0f;
        p.yHeadRotO = 136.0f;
        p.setXRot(8.0f);
        p.xRotO = 8.0f;
    }

    private void tickBonesyFrontShot(Minecraft client, long now) {
        assertNoScreenOpen(client, "02-bonesy-wolf-front-straps.png");
        BackEntry entry =
                requireBackAccessory(
                        client,
                        PetBackAccessorySnapshot.STYLE_BONESY_CRATE,
                        PetBackAccessorySnapshot.SPECIES_WOLF);
        if (client.options.getCameraType() != CameraType.THIRD_PERSON_FRONT) {
            throw new IllegalStateException("Expected THIRD_PERSON_FRONT for 02-bonesy-wolf-front-straps.png");
        }
        recordSuppressedObservation(client, entry);
        prepareCleanFrame(client);
        captureScreenshot(client, "02-bonesy-wolf-front-straps.png");
        recordPass(
                "bonesy_wolf_front_straps",
                "style=" + entry.carrierStyle() + " camera=THIRD_PERSON_FRONT yaw=164 pitch=8",
                now);
        phase = Phase.BONESY_SNEAK_POSE;
    }

    private void tickBonesySneakPose(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        selectEmptyHotbarSlot(player);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        sendCommand(client, "tp @s 10000.5 150 10002.0 8 14");
        client.options.keyShift.setDown(true);
        subTicks = 0;
        tickWait = POSE_SETTLE_TICKS;
        phase = Phase.BONESY_SNEAK_SETTLE;
    }

    private void tickBonesySneakShot(Minecraft client, long now) {
        assertNoScreenOpen(client, "03-bonesy-wolf-sneak.png");
        LocalPlayer player = requirePlayer(client);
        if (!player.isCrouching()) {
            throw new IllegalStateException("Expected player to be crouching during 03-bonesy-wolf-sneak.png");
        }
        BackEntry entry =
                requireBackAccessory(
                        client,
                        PetBackAccessorySnapshot.STYLE_BONESY_CRATE,
                        PetBackAccessorySnapshot.SPECIES_WOLF);
        recordSuppressedObservation(client, entry);
        prepareCleanFrame(client);
        captureScreenshot(client, "03-bonesy-wolf-sneak.png");
        recordPass(
                "bonesy_wolf_sneak",
                "crouching=true style=" + entry.carrierStyle(),
                now);
        phase = Phase.BONESY_DISMOUNT_OPEN;
    }

    private void tickBonesyDismountOpen(Minecraft client) {
        client.options.keyShift.setDown(false);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "pet");
        dismountSent = false;
        equipSent = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.AXOLOTL_SWITCH_WAIT;
    }

    private void tickAxolotlSwitchWait(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (!(client.gui.screen() instanceof PetTerminalScreen screen)
                || !PetClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "pet");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("PetTerminalScreen did not reopen to switch to ウパ");
            }
            return;
        }
        PetSnapshot snap = PetClientState.get().snapshot();
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        if (!equipSent) {
            if (!dismountSent) {
                PetNetworking.dismount(snap.generation());
                dismountSent = true;
                subTicks = 0;
                return;
            }
            boolean stillWolfBack =
                    isPetInStatus(hud, pochiPetId, PetSnapshot.STATUS_BACKPACK)
                            || PetBackAccessoryState.get().hasEntry(player.getUUID());
            if (stillWolfBack) {
                subTicks++;
                if (subTicks == 20) {
                    PetNetworking.dismount(snap.generation());
                }
                if (subTicks > 60) {
                    throw new IllegalStateException("Failed to dismount Wolf ポチ before equipping Axolotl ウパ");
                }
                return;
            }
            boolean selectedUpa =
                    snap.selectedPet() != null && upaPetId.equalsIgnoreCase(snap.selectedPet().id());
            if (!selectedUpa) {
                if (subTicks == 0 || subTicks == 15 || subTicks == 30) {
                    screen.selectPetForTest(upaPetId);
                }
                subTicks++;
                if (subTicks > 50) {
                    throw new IllegalStateException("Failed to select Axolotl ウパ in PetTerminalScreen");
                }
                return;
            }
            PetNetworking.backpack(upaPetId, snap.generation());
            equipSent = true;
            subTicks = 0;
            return;
        }

        Optional<BackEntry> backOpt = PetBackAccessoryState.get().entryForPlayer(player.getUUID());
        boolean hudMounted = isPetInStatus(hud, upaPetId, PetSnapshot.STATUS_BACKPACK);
        boolean snapMounted =
                snap.selectedPet() != null
                        && upaPetId.equalsIgnoreCase(snap.selectedPet().id())
                        && PetSnapshot.STATUS_BACKPACK.equals(snap.selectedPet().status());
        boolean backSynced =
                backOpt.isPresent()
                        && PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK.equals(backOpt.get().carrierStyle())
                        && PetBackAccessorySnapshot.SPECIES_AXOLOTL.equals(backOpt.get().species());
        if (!hudMounted || !snapMounted || !backSynced) {
            subTicks++;
            if (subTicks == 20) {
                PetNetworking.backpack(upaPetId, snap.generation());
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Aquarium Axolotl backpack did not sync (hudMounted="
                                + hudMounted
                                + ", snapMounted="
                                + snapMounted
                                + ", backSynced="
                                + backSynced
                                + ")");
            }
            return;
        }
        axolotlAquariumSynced = true;
        recordSuppressedObservation(client, backOpt.get());
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.AXOLOTL_POSE;
    }

    private void tickAxolotlPose(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException("Screen remained open before 04-aquarium-axolotl-back");
            }
            return;
        }
        LocalPlayer player = requirePlayer(client);
        selectEmptyHotbarSlot(player);
        client.options.keyShift.setDown(false);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        tuckWorldPetsBehindCamera(client);
        sendCommand(client, "tp @s 10000.5 150 10002.0 8 12");
        subTicks = 0;
        tickWait = POSE_SETTLE_TICKS;
        phase = Phase.AXOLOTL_SETTLE;
    }

    private void tickAxolotlShot(Minecraft client, long now) {
        assertNoScreenOpen(client, "04-aquarium-axolotl-back.png");
        BackEntry entry =
                requireBackAccessory(
                        client,
                        PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK,
                        PetBackAccessorySnapshot.SPECIES_AXOLOTL);
        assertHudBackpack(upaPetId, "ウパ");
        recordSuppressedObservation(client, entry);
        prepareCleanFrame(client);
        captureScreenshot(client, "04-aquarium-axolotl-back.png");
        recordPass(
                "aquarium_axolotl_back",
                "style=" + entry.carrierStyle() + " species=" + entry.species() + " variant=" + entry.variantKey(),
                now);
        phase = Phase.FISH_OPEN;
    }

    private void tickFishOpen(Minecraft client) {
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "pet");
        dismountSent = false;
        equipSent = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.FISH_SWITCH_WAIT;
    }

    private void tickFishSwitchWait(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (!(client.gui.screen() instanceof PetTerminalScreen screen)
                || !PetClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "pet");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("PetTerminalScreen did not reopen to switch to ニモ");
            }
            return;
        }
        PetSnapshot snap = PetClientState.get().snapshot();
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        if (!equipSent) {
            if (!dismountSent) {
                PetNetworking.dismount(snap.generation());
                dismountSent = true;
                subTicks = 0;
                return;
            }
            boolean stillAxoBack =
                    isPetInStatus(hud, upaPetId, PetSnapshot.STATUS_BACKPACK)
                            || PetBackAccessoryState.get().hasEntry(player.getUUID());
            if (stillAxoBack) {
                subTicks++;
                if (subTicks == 20) {
                    PetNetworking.dismount(snap.generation());
                }
                if (subTicks > 60) {
                    throw new IllegalStateException("Failed to dismount Axolotl ウパ before equipping Tropical Fish ニモ");
                }
                return;
            }
            boolean selectedNimo =
                    snap.selectedPet() != null && nimoPetId.equalsIgnoreCase(snap.selectedPet().id());
            if (!selectedNimo) {
                if (subTicks == 0 || subTicks == 15 || subTicks == 30) {
                    screen.selectPetForTest(nimoPetId);
                }
                subTicks++;
                if (subTicks > 50) {
                    throw new IllegalStateException("Failed to select Tropical Fish ニモ in PetTerminalScreen");
                }
                return;
            }
            PetNetworking.backpack(nimoPetId, snap.generation());
            equipSent = true;
            subTicks = 0;
            return;
        }

        Optional<BackEntry> backOpt = PetBackAccessoryState.get().entryForPlayer(player.getUUID());
        boolean hudMounted = isPetInStatus(hud, nimoPetId, PetSnapshot.STATUS_BACKPACK);
        boolean snapMounted =
                snap.selectedPet() != null
                        && nimoPetId.equalsIgnoreCase(snap.selectedPet().id())
                        && PetSnapshot.STATUS_BACKPACK.equals(snap.selectedPet().status());
        boolean backSynced =
                backOpt.isPresent()
                        && PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK.equals(backOpt.get().carrierStyle())
                        && PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH.equals(backOpt.get().species());
        if (!hudMounted || !snapMounted || !backSynced) {
            subTicks++;
            if (subTicks == 20) {
                PetNetworking.backpack(nimoPetId, snap.generation());
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Aquarium Tropical Fish backpack did not sync (hudMounted="
                                + hudMounted
                                + ", snapMounted="
                                + snapMounted
                                + ", backSynced="
                                + backSynced
                                + ")");
            }
            return;
        }
        fishAquariumSynced = true;
        recordSuppressedObservation(client, backOpt.get());
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.FISH_POSE;
    }

    private void tickFishPose(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException("Screen remained open before 05-aquarium-fish-back");
            }
            return;
        }
        LocalPlayer player = requirePlayer(client);
        selectEmptyHotbarSlot(player);
        client.options.keyShift.setDown(false);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        tuckWorldPetsBehindCamera(client);
        sendCommand(client, "tp @s 10000.5 150 10002.0 8 12");
        subTicks = 0;
        tickWait = POSE_SETTLE_TICKS;
        phase = Phase.FISH_SETTLE;
    }

    private void tickFishShot(Minecraft client, long now) {
        assertNoScreenOpen(client, "05-aquarium-fish-back.png");
        BackEntry entry =
                requireBackAccessory(
                        client,
                        PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK,
                        PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH);
        assertHudBackpack(nimoPetId, "ニモ");
        recordSuppressedObservation(client, entry);
        prepareCleanFrame(client);
        captureScreenshot(client, "05-aquarium-fish-back.png");
        recordPass(
                "aquarium_fish_back",
                "style=" + entry.carrierStyle() + " species=" + entry.species() + " variant=" + entry.variantKey(),
                now);
        phase = Phase.TERMINAL_AQUATIC_OPEN;
    }

    private void tickTerminalAquaticOpen(Minecraft client) {
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "pet");
        dismountSent = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.TERMINAL_AQUATIC_WAIT;
    }

    private void tickTerminalAquaticWait(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (!(client.gui.screen() instanceof PetTerminalScreen screen)
                || !PetClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "pet");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("PetTerminalScreen did not reopen for 06-pet-terminal-aquatic");
            }
            return;
        }
        PetSnapshot snap = PetClientState.get().snapshot();
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        if (!dismountSent) {
            PetNetworking.dismount(snap.generation());
            dismountSent = true;
            subTicks = 0;
            return;
        }
        boolean snapStillBackpack =
                snap.selectedPet() != null
                        && nimoPetId.equalsIgnoreCase(snap.selectedPet().id())
                        && PetSnapshot.STATUS_BACKPACK.equals(snap.selectedPet().status());
        boolean stillMounted =
                isPetInStatus(hud, nimoPetId, PetSnapshot.STATUS_BACKPACK)
                        || snapStillBackpack
                        || PetBackAccessoryState.get().hasEntry(player.getUUID());
        if (stillMounted) {
            subTicks++;
            if (subTicks == 20) {
                PetNetworking.dismount(snap.generation());
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Failed to dismount ニモ before 06-pet-terminal-aquatic");
            }
            return;
        }
        boolean selectedOk =
                snap.selectedPet() != null && nimoPetId.equalsIgnoreCase(snap.selectedPet().id());
        boolean tabOk = PetSnapshot.TAB_OVERVIEW.equals(snap.tab());
        if (!selectedOk || !tabOk) {
            if (subTicks == 0 || subTicks == 15 || subTicks == 30) {
                if (!selectedOk) {
                    screen.selectPetForTest(nimoPetId);
                }
                if (!tabOk) {
                    screen.switchTabForTest(PetSnapshot.TAB_OVERVIEW);
                }
            }
            subTicks++;
            if (subTicks > 50) {
                throw new IllegalStateException("Failed to select ニモ on OVERVIEW for 06-pet-terminal-aquatic");
            }
            return;
        }
        PetEntry sel = snap.selectedPet();
        if (snap.pets().size() < 5) {
            throw new IllegalStateException("Expected 5 pets in ペット一覧, actual=" + snap.pets().size());
        }
        if (sel == null || !sel.backpackEligible() || !sel.passiveName().contains("アクア")) {
            throw new IllegalStateException(
                    "Selected aquatic pet ニモ missing expected fields (speciesLabel="
                            + (sel == null ? "null" : sel.speciesLabel())
                            + ", passive="
                            + (sel == null ? "null" : sel.passiveName())
                            + ")");
        }
        if (!hasVisibleButton(screen, "リュック")) {
            throw new IllegalStateException("Expected visible リュック button on PetTerminalScreen OVERVIEW for ニモ");
        }
        subTicks = 0;
        startCleanWait(client, Phase.TERMINAL_AQUATIC_SHOT);
    }

    private void tickTerminalAquaticShot(Minecraft client, long now) {
        requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        if (!bonesySynced || !axolotlAquariumSynced || !fishAquariumSynced || suppressedFallbackCount < 1) {
            throw new IllegalStateException(
                    "Required B-183 verification flags not satisfied (bonesy="
                            + bonesySynced
                            + ", axolotl="
                            + axolotlAquariumSynced
                            + ", fish="
                            + fishAquariumSynced
                            + ", suppressed="
                            + suppressedFallbackCount
                            + ")");
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "06-pet-terminal-aquatic.png");
        recordPass(
                "pet_terminal_aquatic",
                "pets="
                        + snap.pets().size()
                        + " selected="
                        + (snap.selectedPet() == null ? "none" : snap.selectedPet().name())
                        + " suppressed="
                        + suppressedFallbackCount,
                now);
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void startCleanWait(Minecraft client, Phase nextShotPhase) {
        prepareCleanFrame(client);
        cleanTicks = CLEAN_FRAME_TICKS;
        afterCleanPhase = nextShotPhase;
        phase = Phase.CLEAN_FRAME_WAIT;
    }

    private void tickCleanFrameWait(Minecraft client) {
        prepareCleanFrame(client);
        if (afterCleanPhase == Phase.BONESY_FRONT_SHOT) {
            applyFrontThreeQuarterAngle(client);
        }
        if (cleanTicks > 0) {
            cleanTicks--;
            return;
        }
        phase = afterCleanPhase;
    }

    private void tickCleanup(Minecraft client) {
        if (client.options != null) {
            client.options.keyShift.setDown(false);
            client.options.setCameraType(CameraType.FIRST_PERSON);
        }
        closeCurrentScreen(client);
        if (client.gui != null && client.gui.screen() != null) {
            client.gui.setScreen(null);
        }
        sendCommand(client, "pet admin clear-demo");
        cleanupGardenStage(client);
        tickWait = 8;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "dismounted, cleared demo-backpacks, and restored stage cleanly", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private void recordSuppressedObservation(Minecraft client, BackEntry entry) {
        int count = 0;
        if (client != null && client.level != null) {
            for (Entity entity : client.level.entitiesForRendering()) {
                if (PetBackAccessoryState.get().shouldSuppressWorldEntity(entity.getUUID())) {
                    count++;
                }
            }
        }
        if (entry != null) {
            count = Math.max(count, entry.fallbackDisplayUuids().size());
        }
        suppressedFallbackCount = Math.max(suppressedFallbackCount, count);
    }

    private static void poseAllayNearby(Minecraft client) {
        sendCommand(client, "data merge entity @e[type=minecraft:allay,distance=..25,limit=1] {NoAI:1b,CustomName:\"ルナ\",CustomNameVisible:1b}");
        sendCommand(client, "tp @e[type=minecraft:allay,distance=..25,limit=1] 9998.9 151.35 10003.8 -145 0");
    }

    private static void tuckUnmountedAquaticPetsBehindCamera(Minecraft client) {
        sendCommand(client, "data merge entity @e[type=minecraft:axolotl,distance=..25,limit=1] {NoAI:1b,CustomName:\"ウパ\",CustomNameVisible:1b}");
        sendCommand(client, "tp @e[type=minecraft:axolotl,distance=..25,limit=1] 9995.0 150 9993.0 0 0");
        sendCommand(client, "data merge entity @e[type=minecraft:tropical_fish,distance=..25,limit=1] {NoAI:1b,CustomName:\"ニモ\",CustomNameVisible:1b}");
        sendCommand(client, "tp @e[type=minecraft:tropical_fish,distance=..25,limit=1] 9996.0 150 9993.0 0 0");
    }

    private static void tuckWorldPetsBehindCamera(Minecraft client) {
        sendCommand(client, "data merge entity @e[type=minecraft:wolf,distance=..25,limit=1] {NoAI:1b,CustomName:\"ポチ\",CustomNameVisible:1b}");
        sendCommand(client, "tp @e[type=minecraft:wolf,distance=..25,limit=1] 9994.0 150 9993.0 0 0");
        sendCommand(client, "data merge entity @e[type=minecraft:allay,distance=..25,limit=1] {NoAI:1b,CustomName:\"ルナ\",CustomNameVisible:1b}");
        sendCommand(client, "tp @e[type=minecraft:allay,distance=..25,limit=1] 9995.0 151 9993.0 0 0");
        tuckUnmountedAquaticPetsBehindCamera(client);
    }

    private static void buildGardenStage(Minecraft client) {
        sendCommand(client, "time set 4500");
        sendCommand(client, "weather clear");
        sendCommand(client, "fill 9982 149 9982 10019 149 10022 minecraft:grass_block");
        sendCommand(client, "fill 9997 149 9999 10004 149 10005 minecraft:oak_planks");
        sendCommand(client, "fill 9993 150 10009 10008 150 10009 minecraft:oak_fence");
        sendCommand(client, "fill 9988 150 10013 10013 151 10013 minecraft:oak_leaves[persistent=true]");
        sendCommand(client, "fill 9988 150 10000 9988 151 10013 minecraft:oak_leaves[persistent=true]");
        sendCommand(client, "fill 10013 150 10000 10013 151 10013 minecraft:oak_leaves[persistent=true]");
        sendCommand(client, "setblock 9995 151 10009 minecraft:lantern");
        sendCommand(client, "setblock 10000 151 10009 minecraft:lantern");
        sendCommand(client, "setblock 10006 151 10009 minecraft:lantern");
        sendCommand(client, "setblock 9997 150 10006 minecraft:flowering_azalea");
        sendCommand(client, "setblock 10004 150 10006 minecraft:flowering_azalea");
        sendCommand(client, "setblock 9995 150 10004 minecraft:poppy");
        sendCommand(client, "setblock 9996 150 10005 minecraft:dandelion");
        sendCommand(client, "setblock 10005 150 10004 minecraft:cornflower");
        sendCommand(client, "setblock 10005 150 10005 minecraft:oxeye_daisy");
        sendCommand(client, "setblock 9998 150 10008 minecraft:poppy");
        sendCommand(client, "setblock 10002 150 10008 minecraft:dandelion");
        sendCommand(client, "setblock 9993 150 10007 minecraft:cornflower");
        sendCommand(client, "setblock 10007 150 10007 minecraft:oxeye_daisy");
    }

    private static void cleanupGardenStage(Minecraft client) {
        sendCommand(client, "fill 9982 150 9982 10019 154 10022 minecraft:air");
        sendCommand(client, "fill 9982 149 9982 10019 149 10022 minecraft:air");
        sendCommand(client, "fill 9990 149 9990 10010 149 10010 minecraft:stone");
    }

    private static void prepareCleanFrame(Minecraft client) {
        clearClientChat(client);
        clearVanillaToasts(client);
        CompanionHudState.get().setClientUpdateNotice("");
        CompanionHudState.get().setPerformanceDisplayEnabled(false);
        sanitizePetNametags(client);
        if (client != null && client.gui != null && client.gui.screen() != null) {
            parkCursorTopLeft(client);
        }
    }

    private static void sanitizePetNametags(Minecraft client) {
        if (client == null || client.level == null) {
            return;
        }
        var scoreboard = client.level.getScoreboard();
        if (scoreboard != null) {
            if (client.player != null) {
                clearTeamDecoration(scoreboard.getPlayersTeam(client.player.getScoreboardName()));
            }
            for (PlayerTeam team : scoreboard.getPlayerTeams()) {
                if (team.getPlayerPrefix().getString().contains("unknown")) {
                    clearTeamDecoration(team);
                }
            }
        }
        for (Entity entity : client.level.entitiesForRendering()) {
            String typeKey = entity.getType().toShortString();
            Component custom = entity.getCustomName();
            String raw = custom == null ? "" : custom.getString();
            if ("wolf".equals(typeKey) || raw.contains("ポチ")) {
                entity.setCustomName(Component.literal("ポチ"));
                entity.setCustomNameVisible(true);
                if (scoreboard != null) {
                    clearTeamDecoration(scoreboard.getPlayersTeam(entity.getScoreboardName()));
                }
            } else if ("allay".equals(typeKey) || raw.contains("ルナ")) {
                entity.setCustomName(Component.literal("ルナ"));
                entity.setCustomNameVisible(true);
                if (scoreboard != null) {
                    clearTeamDecoration(scoreboard.getPlayersTeam(entity.getScoreboardName()));
                }
            } else if ("axolotl".equals(typeKey) || raw.contains("ウパ")) {
                entity.setCustomName(Component.literal("ウパ"));
                entity.setCustomNameVisible(true);
                if (scoreboard != null) {
                    clearTeamDecoration(scoreboard.getPlayersTeam(entity.getScoreboardName()));
                }
            } else if ("tropical_fish".equals(typeKey) || raw.contains("ニモ")) {
                entity.setCustomName(Component.literal("ニモ"));
                entity.setCustomNameVisible(true);
                if (scoreboard != null) {
                    clearTeamDecoration(scoreboard.getPlayersTeam(entity.getScoreboardName()));
                }
            } else if (raw.contains("unknown") && scoreboard != null) {
                clearTeamDecoration(scoreboard.getPlayersTeam(entity.getScoreboardName()));
            }
        }
    }

    private static void clearTeamDecoration(PlayerTeam team) {
        if (team == null) {
            return;
        }
        team.setPlayerPrefix(Component.empty());
        team.setPlayerSuffix(Component.empty());
        team.setColor(Optional.empty());
    }

    private static void selectEmptyHotbarSlot(LocalPlayer player) {
        if (player == null) {
            return;
        }
        for (int slot = 1; slot < 9; slot++) {
            if (player.getInventory().getItem(slot).isEmpty()) {
                player.getInventory().setSelectedSlot(slot);
                return;
            }
        }
        player.getInventory().setSelectedSlot(1);
    }

    private static PetEntry findPet(PetSnapshot snap, String name, String species) {
        if (snap == null) {
            return null;
        }
        for (PetEntry entry : snap.pets()) {
            if (name.equals(entry.name())) {
                return entry;
            }
        }
        for (PetEntry entry : snap.pets()) {
            if (species.equalsIgnoreCase(entry.species())) {
                return entry;
            }
        }
        return null;
    }

    private static boolean isPetInStatus(PetHudSnapshot hud, String petId, String expectedStatus) {
        if (hud == null || petId == null || petId.isBlank()) {
            return false;
        }
        for (HudPetEntry entry : hud.entries()) {
            if (petId.equalsIgnoreCase(entry.id()) && expectedStatus.equals(entry.status())) {
                return true;
            }
        }
        return false;
    }

    private static void assertHudBackpack(String petId, String label) {
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        if (!PetClientState.get().shouldRenderHud()
                || !isPetInStatus(hud, petId, PetSnapshot.STATUS_BACKPACK)) {
            throw new IllegalStateException("Expected " + label + " in BACKPACK status in Pet Mini HUD");
        }
    }

    private static BackEntry requireBackAccessory(
            Minecraft client, String expectedStyle, String expectedSpecies) {
        LocalPlayer player = requirePlayer(client);
        Optional<BackEntry> opt = PetBackAccessoryState.get().entryForPlayer(player.getUUID());
        if (opt.isEmpty()) {
            throw new IllegalStateException(
                    "Missing PetBackAccessoryState entry for player " + player.getUUID());
        }
        BackEntry entry = opt.get();
        if (!expectedStyle.equals(entry.carrierStyle())
                || !expectedSpecies.equals(entry.species())) {
            throw new IllegalStateException(
                    "Unexpected PetBackAccessoryState entry (expected "
                            + expectedStyle
                            + "/"
                            + expectedSpecies
                            + ", actual "
                            + entry.carrierStyle()
                            + "/"
                            + entry.species()
                            + ")");
        }
        return entry;
    }

    private static void assertNoScreenOpen(Minecraft client, String shotName) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "Unexpected screen open during "
                            + shotName
                            + ": "
                            + client.gui.screen().getClass().getSimpleName());
        }
    }

    private static LocalPlayer requirePlayer(Minecraft client) {
        if (client == null || client.player == null) {
            throw new IllegalStateException("Missing LocalPlayer");
        }
        return client.player;
    }

    private PetTerminalScreen requireTerminalScreen(Minecraft client) {
        if (client.gui.screen() instanceof PetTerminalScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected PetTerminalScreen at phase="
                        + phase
                        + ", actual="
                        + (client.gui.screen() == null
                                ? "null"
                                : client.gui.screen().getClass().getSimpleName()));
    }

    private static boolean hasVisibleButton(PetTerminalScreen screen, String label) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button btn
                    && btn.visible
                    && label.equals(btn.getMessage().getString().trim())) {
                return true;
            }
        }
        return false;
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
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot pet-backpacks failed at phase={}: {}", phase, msg, t);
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
        if (client == null) {
            return;
        }
        try {
            if (client.options != null) {
                client.options.keyShift.setDown(false);
                client.options.setCameraType(CameraType.FIRST_PERSON);
            }
            if (client.getConnection() == null || !client.getConnection().getConnection().isConnected()) {
                return;
            }
            closeCurrentScreen(client);
            if (client.gui != null && client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
            client.getConnection().sendCommand("pet admin clear-demo");
            cleanupGardenStage(client);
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
        sb.append("    \"bonesySynced\": ").append(bonesySynced).append(",\n");
        sb.append("    \"axolotlAquariumSynced\": ").append(axolotlAquariumSynced).append(",\n");
        sb.append("    \"fishAquariumSynced\": ").append(fishAquariumSynced).append(",\n");
        sb.append("    \"suppressedFallbackCount\": ").append(suppressedFallbackCount).append(",\n");
        sb.append("    \"hudEntriesObserved\": ").append(hudEntriesObserved).append(",\n");
        sb.append("    \"petsObserved\": ").append(petsObserved).append("\n");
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
