package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.HintMode;
import dev.fugu.companion.client.combat.CombatClientSettings.ShoulderSide;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated 6-job combat-p5 verification runner inside real MC 26.2 client. */
public final class CombatP5BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 140_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final BlockPos DUMMY_BASE_POS = new BlockPos(10000, 149, 10003);

    private enum Phase {
        JOIN_AND_OPEN_CLASS_GUI,
        CLASS_GUI_SHOT,
        DUMMY_EXIT_COMBAT_WAIT,
        DUMMY_REQUEST_WAIT,
        DUMMY_PLACE_WAIT,
        WARRIOR_SETUP,
        WARRIOR_CLEAVE_CAST,
        WARRIOR_CLEAVE_WAIT,
        WARRIOR_ULT_WAIT,
        MAGE_SETUP,
        MAGE_FIREBALL_WAIT,
        MAGE_FROST_NOVA_WAIT,
        MAGE_SANCTUARY_WAIT,
        MAGE_ULT_WAIT,
        ASSASSIN_SETUP,
        ASSASSIN_SHADOW_STEP_WAIT,
        ASSASSIN_FLURRY_WAIT,
        PRIEST_SETUP,
        PRIEST_SOULS_WAIT,
        PRIEST_HEAL_WAIT,
        PRIEST_SMITE_WAIT,
        PRIEST_ULT_WAIT,
        NECROMANCER_SETUP,
        NECROMANCER_SUMMON_WAIT,
        NECROMANCER_ULT_WAIT,
        CLEANUP_LIFE_DESPAWN,
        CLEANUP_HUNTER_RESTORE,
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
    private final Set<String> switchedJobs = new LinkedHashSet<>();
    private final Set<String> observedJobMotions = new LinkedHashSet<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    private Phase phase = Phase.JOIN_AND_OPEN_CLASS_GUI;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private boolean sentDummyCmd;
    private boolean cutinCleared;
    private boolean sentModeToggle;
    private boolean sentJobSwitchCmd;
    private boolean sentSkillGrantCmd;
    private boolean sentRestoreCmd;
    private boolean minionsSpawned;
    private boolean minionsDespawned;
    private int dummyItemsBefore;
    private ArmorStand targetDummy;
    private int dummyHitsBefore;
    private double dummyTotalBefore;
    private int soulsBefore;
    private long skeletalBefore;
    private long trailsBefore;
    private long particlesBefore;

    public CombatP5BotScenario(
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
            if (!"combat-p5".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            sampleCurrentMotion(client);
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

    private void sampleCurrentMotion(Minecraft client) {
        if (client == null || client.player == null) {
            return;
        }
        WorldVfxSample sample =
                CombatMotionRuntime.get()
                        .sampleWorldVfx(client.player.getUUID(), client.player.getUUID());
        if (sample != null && sample.clip() != null) {
            observedJobMotions.add(sample.clip().id());
        }
    }

    private void runTick(Minecraft client, long now) throws Exception {
        switch (phase) {
            case JOIN_AND_OPEN_CLASS_GUI -> tickJoinAndOpenClassGui(client);
            case CLASS_GUI_SHOT -> tickClassGuiShot(client, now);
            case DUMMY_EXIT_COMBAT_WAIT -> tickDummyExitCombatWait(client);
            case DUMMY_REQUEST_WAIT -> tickDummyRequestWait(client);
            case DUMMY_PLACE_WAIT -> tickDummyPlaceWait(client);
            case WARRIOR_SETUP -> tickWarriorSetup(client);
            case WARRIOR_CLEAVE_CAST -> tickWarriorCleaveCast(client);
            case WARRIOR_CLEAVE_WAIT -> tickWarriorCleaveWait(client);
            case WARRIOR_ULT_WAIT -> tickWarriorUltWait(client, now);
            case MAGE_SETUP -> tickMageSetup(client);
            case MAGE_FIREBALL_WAIT -> tickMageFireballWait(client);
            case MAGE_FROST_NOVA_WAIT -> tickMageFrostNovaWait(client);
            case MAGE_SANCTUARY_WAIT -> tickMageSanctuaryWait(client, now);
            case MAGE_ULT_WAIT -> tickMageUltWait(client, now);
            case ASSASSIN_SETUP -> tickAssassinSetup(client);
            case ASSASSIN_SHADOW_STEP_WAIT -> tickAssassinShadowStepWait(client);
            case ASSASSIN_FLURRY_WAIT -> tickAssassinFlurryWait(client, now);
            case PRIEST_SETUP -> tickPriestSetup(client);
            case PRIEST_SOULS_WAIT -> tickPriestSoulsWait(client);
            case PRIEST_HEAL_WAIT -> tickPriestHealWait(client);
            case PRIEST_SMITE_WAIT -> tickPriestSmiteWait(client);
            case PRIEST_ULT_WAIT -> tickPriestUltWait(client, now);
            case NECROMANCER_SETUP -> tickNecromancerSetup(client);
            case NECROMANCER_SUMMON_WAIT -> tickNecromancerSummonWait(client);
            case NECROMANCER_ULT_WAIT -> tickNecromancerUltWait(client, now);
            case CLEANUP_LIFE_DESPAWN -> tickCleanupLifeDespawn(client);
            case CLEANUP_HUNTER_RESTORE -> tickCleanupHunterRestore(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndOpenClassGui(Minecraft client) {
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
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        CombatMotionRuntime.get().reset();
        clearVanillaToasts(client);
        clearClientChat(client);

        sendCommand(client, "combat class");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLASS_GUI_SHOT;
    }

    private void tickClassGuiShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> chest)) {
            subTicks++;
            if (subTicks == 15) {
                sendCommand(client, "combat class");
            }
            if (subTicks > 45) {
                throw new IllegalStateException("Class Chest GUI did not open after /combat class");
            }
            return;
        }
        List<Item> expectedIcons =
                List.of(
                        Items.CROSSBOW,
                        Items.NETHERITE_AXE,
                        Items.BLAZE_ROD,
                        Items.DIAMOND_SWORD,
                        Items.MACE,
                        Items.WITHER_SKELETON_SKULL);
        List<Item> missing = new ArrayList<>();
        for (Item expected : expectedIcons) {
            boolean found = false;
            for (Slot slot : chest.getMenu().slots) {
                if (slot.index < 27 && slot.getItem().is(expected)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                missing.add(expected);
            }
        }
        if (!missing.isEmpty()) {
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException("Class GUI missing 6 job icons: " + missing);
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "01-class-gui-6jobs.png");
        recordPass("class_gui_6jobs", "verified 6 job icons in /combat class GUI", now);
        chest.onClose();
        if (client.gui.screen() == chest) {
            client.gui.setScreen(null);
        }
        sentModeToggle = false;
        sentDummyCmd = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.DUMMY_EXIT_COMBAT_WAIT;
    }

    private void tickDummyExitCombatWait(Minecraft client) {
        LocalPlayer player = client.player;
        ArmorStand existing = findNearestDummyEntity(client, player);
        if (existing != null) {
            targetDummy = existing;
            prepareJobTransition(Phase.WARRIOR_SETUP);
            return;
        }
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
        prepareJobTransition(Phase.WARRIOR_SETUP);
    }

    private void tickWarriorSetup(Minecraft client) {
        if (!ensureJobCombatAndSkills(
                client,
                "warrior",
                "minecraft:netherite_axe",
                Items.NETHERITE_AXE,
                List.of("warrior_cleave", "warrior_ult"))) {
            return;
        }
        positionFacingDummy(client);
        sendCommand(client, "elite souls 100");
        tickWait = 4;
        subTicks = 0;
        phase = Phase.WARRIOR_CLEAVE_CAST;
    }

    private void tickWarriorCleaveCast(Minecraft client) {
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        aimAtDummy(client.player);
        dummyHitsBefore = snap.dummy().hits();
        dummyTotalBefore = snap.dummy().total();
        skeletalBefore = CombatMotionRuntime.get().totalSkeletalApplies();
        int cleaveSlot = requireSkillSlot(snap, "warrior_cleave");
        CombatNetworking.triggerSkill(cleaveSlot);
        subTicks = 0;
        phase = Phase.WARRIOR_CLEAVE_WAIT;
    }

    private void tickWarriorCleaveWait(Minecraft client) {
        aimAtDummy(client.player);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        boolean cleavePlayed = observedJobMotions.contains("warrior_cleave");
        boolean dummyHit =
                snap.dummy().hits() > dummyHitsBefore || snap.dummy().total() > dummyTotalBefore;
        if (!cleavePlayed || !dummyHit || rt.totalSkeletalApplies() <= skeletalBefore) {
            subTicks++;
            if (subTicks == 20 && !cleavePlayed) {
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "warrior_cleave"));
            }
            if (subTicks > 55) {
                throw new IllegalStateException(
                        "warrior_cleave did not hit dummy/play motion (played="
                                + cleavePlayed
                                + ", dummyHit="
                                + dummyHit
                                + ")");
            }
            return;
        }
        sendCommand(client, "elite souls 100");
        trailsBefore = rt.totalTrailQuadsSubmitted();
        int ultSlot = requireSkillSlot(snap, "warrior_ult");
        CombatNetworking.triggerSkill(ultSlot);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WARRIOR_ULT_WAIT;
    }

    private void tickWarriorUltWait(Minecraft client, long now) {
        aimAtDummy(client.player);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        CutinEvent cutin = rt.localActiveCutin(client);
        WorldVfxSample sample = localVfx(client);
        boolean ready =
                cutin != null
                        && CombatStudioOverlay.isCutinHidingOtherHud()
                        && sample != null
                        && sample.clip().id().startsWith("warrior_ult")
                        && sample.currentFrame() >= 8.0
                        && !sample.frame().activeTrails().isEmpty();
        if (!ready) {
            subTicks++;
            if (subTicks == 20 && (sample == null || !sample.clip().id().startsWith("warrior_ult"))) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "warrior_ult"));
            }
            if (subTicks > 65) {
                throw new IllegalStateException(
                        "warrior_ult peak cutin+trail did not activate (cutin="
                                + (cutin == null ? "null" : cutin.title())
                                + ", clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "02-warrior-cleave-and-ult.png");
        recordPass(
                "warrior_cleave_and_ult",
                "cutin=" + cutin.title() + " frame=" + String.format(Locale.ROOT, "%.1f", sample.currentFrame()),
                now);
        prepareJobTransition(Phase.MAGE_SETUP);
    }

    private void tickMageSetup(Minecraft client) {
        if (!awaitCutinClear(client)) {
            return;
        }
        if (!ensureJobCombatAndSkills(
                client,
                "mage",
                "minecraft:blaze_rod",
                Items.BLAZE_ROD,
                List.of("mage_fireball", "mage_frost_nova", "mage_sanctuary", "mage_ult"))) {
            return;
        }
        positionFacingDummy(client);
        sendCommand(client, "elite souls 100");
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        dummyHitsBefore = snap.dummy().hits();
        dummyTotalBefore = snap.dummy().total();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_fireball"));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.MAGE_FIREBALL_WAIT;
    }

    private void tickMageFireballWait(Minecraft client) {
        aimAtDummy(client.player);
        if (!observedJobMotions.contains("mage_fireball")) {
            subTicks++;
            if (subTicks == 18) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_fireball"));
            }
            if (subTicks > 45) {
                throw new IllegalStateException("mage_fireball motion did not play");
            }
            return;
        }
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        sendCommand(client, "elite souls 100");
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_frost_nova"));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.MAGE_FROST_NOVA_WAIT;
    }

    private void tickMageFrostNovaWait(Minecraft client) {
        aimAtDummy(client.player);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        boolean novaPlayed = observedJobMotions.contains("mage_frost_nova");
        boolean damaged =
                snap.dummy().hits() > dummyHitsBefore || snap.dummy().total() > dummyTotalBefore;
        if (!novaPlayed || !damaged) {
            subTicks++;
            if (subTicks == 18 && !novaPlayed) {
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_frost_nova"));
            }
            if (subTicks > 55) {
                throw new IllegalStateException(
                        "mage fireball+frost_nova did not complete (novaPlayed="
                                + novaPlayed
                                + ", damaged="
                                + damaged
                                + ")");
            }
            return;
        }
        sendCommand(client, "elite souls 100");
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_sanctuary"));
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MAGE_SANCTUARY_WAIT;
    }

    private void tickMageSanctuaryWait(Minecraft client, long now) {
        aimAtDummy(client.player);
        WorldVfxSample sample = localVfx(client);
        boolean ready =
                sample != null
                        && "mage_sanctuary".equals(sample.clip().id())
                        && sample.currentFrame() >= 12.0
                        && !sample.frame().activeParticles().isEmpty()
                        && !CombatStudioOverlay.isCutinHidingOtherHud();
        if (!ready) {
            subTicks++;
            if (subTicks == 20 && !observedJobMotions.contains("mage_sanctuary")) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_sanctuary"));
            }
            if (subTicks > 55) {
                throw new IllegalStateException(
                        "mage_sanctuary active pose+particles did not activate (clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ", frame="
                                + (sample == null ? -1.0 : sample.currentFrame())
                                + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "03-mage-sanctuary-heal.png");
        recordPass(
                "mage_reaction_and_sanctuary",
                "dummyTotal=" + String.format(Locale.ROOT, "%.1f", CombatHudState.get().snapshot().orElseThrow().dummy().total()),
                now);
        sendCommand(client, "elite souls 100");
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_ult"));
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MAGE_ULT_WAIT;
    }

    private void tickMageUltWait(Minecraft client, long now) {
        aimAtDummy(client.player);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        CutinEvent cutin = rt.localActiveCutin(client);
        WorldVfxSample sample = localVfx(client);
        boolean ready =
                cutin != null
                        && CombatStudioOverlay.isCutinHidingOtherHud()
                        && sample != null
                        && sample.clip().id().startsWith("mage_ult")
                        && sample.currentFrame() >= 8.0
                        && !sample.frame().activeTrails().isEmpty()
                        && !sample.frame().activeParticles().isEmpty();
        if (!ready) {
            subTicks++;
            if (subTicks == 20 && (sample == null || !sample.clip().id().startsWith("mage_ult"))) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_ult"));
            }
            if (subTicks > 65) {
                throw new IllegalStateException(
                        "mage_ult cutin+meteor did not activate (cutin="
                                + (cutin == null ? "null" : cutin.title())
                                + ", clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "04-mage-ult-meteor.png");
        recordPass(
                "mage_ult_meteor",
                "cutin=" + cutin.title() + " frame=" + String.format(Locale.ROOT, "%.1f", sample.currentFrame()),
                now);
        prepareJobTransition(Phase.ASSASSIN_SETUP);
    }

    private void tickAssassinSetup(Minecraft client) {
        if (!awaitCutinClear(client)) {
            return;
        }
        if (!ensureJobCombatAndSkills(
                client,
                "assassin",
                "minecraft:diamond_sword",
                Items.DIAMOND_SWORD,
                List.of("assassin_shadow_step", "assassin_flurry"))) {
            return;
        }
        positionFacingDummy(client);
        sendCommand(client, "elite souls 100");
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "assassin_shadow_step"));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.ASSASSIN_SHADOW_STEP_WAIT;
    }

    private void tickAssassinShadowStepWait(Minecraft client) {
        aimAtDummy(client.player);
        if (!observedJobMotions.contains("assassin_shadow_step")) {
            subTicks++;
            if (subTicks == 18) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "assassin_shadow_step"));
            }
            if (subTicks > 45) {
                throw new IllegalStateException("assassin_shadow_step motion did not play");
            }
            return;
        }
        aimAtDummy(client.player);
        sendCommand(client, "elite souls 100");
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "assassin_flurry"));
        subTicks = 0;
        tickWait = 2;
        phase = Phase.ASSASSIN_FLURRY_WAIT;
    }

    private void tickAssassinFlurryWait(Minecraft client, long now) {
        aimAtDummy(client.player);
        WorldVfxSample sample = localVfx(client);
        boolean ready =
                sample != null
                        && "assassin_flurry".equals(sample.clip().id())
                        && sample.currentFrame() >= 10.0
                        && !sample.frame().activeTrails().isEmpty()
                        && !CombatStudioOverlay.isCutinHidingOtherHud();
        if (!ready) {
            subTicks++;
            if (subTicks == 20 && !observedJobMotions.contains("assassin_flurry")) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "assassin_flurry"));
            }
            if (subTicks > 55) {
                throw new IllegalStateException(
                        "assassin_flurry twin-blade trail did not activate (clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ", frame="
                                + (sample == null ? -1.0 : sample.currentFrame())
                                + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "05-assassin-shadow-flurry.png");
        recordPass(
                "assassin_shadow_flurry",
                "flurryFrame=" + String.format(Locale.ROOT, "%.1f", sample.currentFrame()),
                now);
        prepareJobTransition(Phase.PRIEST_SETUP);
    }

    private void tickPriestSetup(Minecraft client) {
        if (!awaitCutinClear(client)) {
            return;
        }
        if (!ensureJobCombatAndSkills(
                client,
                "priest",
                "minecraft:mace",
                Items.MACE,
                List.of("priest_heal", "priest_smite", "priest_ult"))) {
            return;
        }
        positionFacingDummy(client);
        sendCommand(client, "elite souls 20");
        soulsBefore = 20;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.PRIEST_SOULS_WAIT;
    }

    private void tickPriestSoulsWait(Minecraft client) {
        aimAtDummy(client.player);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElse(null);
        boolean settled =
                snap != null && "priest".equalsIgnoreCase(snap.job()) && snap.souls() == 20;
        if (!settled) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "elite souls 20");
            }
            if (subTicks > 45) {
                throw new IllegalStateException(
                        "priest souls did not settle at 20 (job="
                                + (snap == null ? "null" : snap.job())
                                + ", souls="
                                + (snap == null ? -1 : snap.souls())
                                + ")");
            }
            return;
        }
        soulsBefore = snap.souls();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "priest_heal"));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.PRIEST_HEAL_WAIT;
    }

    private void tickPriestHealWait(Minecraft client) {
        aimAtDummy(client.player);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        boolean healPlayed = observedJobMotions.contains("priest_heal");
        if (!healPlayed || snap.souls() <= soulsBefore) {
            subTicks++;
            if (subTicks == 18 && !healPlayed) {
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "priest_heal"));
            }
            if (subTicks > 50) {
                throw new IllegalStateException(
                        "priest_heal did not play or gain souls (played="
                                + healPlayed
                                + ", souls="
                                + snap.souls()
                                + ")");
            }
            return;
        }
        dummyHitsBefore = snap.dummy().hits();
        dummyTotalBefore = snap.dummy().total();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "priest_smite"));
        subTicks = 0;
        tickWait = 3;
        phase = Phase.PRIEST_SMITE_WAIT;
    }

    private void tickPriestSmiteWait(Minecraft client) {
        aimAtDummy(client.player);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        if (!observedJobMotions.contains("priest_smite")) {
            subTicks++;
            if (subTicks == 18) {
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "priest_smite"));
            }
            if (subTicks > 45) {
                throw new IllegalStateException("priest_smite motion did not play");
            }
            return;
        }
        sendCommand(client, "elite souls 100");
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "priest_ult"));
        subTicks = 0;
        tickWait = 3;
        phase = Phase.PRIEST_ULT_WAIT;
    }

    private void tickPriestUltWait(Minecraft client, long now) {
        aimAtDummy(client.player);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        CutinEvent cutin = rt.localActiveCutin(client);
        WorldVfxSample sample = localVfx(client);
        boolean ready =
                cutin != null
                        && CombatStudioOverlay.isCutinHidingOtherHud()
                        && sample != null
                        && sample.clip().id().startsWith("priest_ult")
                        && sample.currentFrame() >= 8.0
                        && !sample.frame().activeTrails().isEmpty()
                        && !sample.frame().activeParticles().isEmpty();
        if (!ready) {
            subTicks++;
            if (subTicks == 20 && (sample == null || !sample.clip().id().startsWith("priest_ult"))) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "priest_ult"));
            }
            if (subTicks > 65) {
                throw new IllegalStateException(
                        "priest_ult seraphim cutin+VFX did not activate (cutin="
                                + (cutin == null ? "null" : cutin.title())
                                + ", clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "06-priest-ult-seraphim.png");
        recordPass(
                "priest_heal_smite_and_ult",
                "cutin=" + cutin.title() + " frame=" + String.format(Locale.ROOT, "%.1f", sample.currentFrame()),
                now);
        prepareJobTransition(Phase.NECROMANCER_SETUP);
    }

    private void tickNecromancerSetup(Minecraft client) {
        if (!awaitCutinClear(client)) {
            return;
        }
        if (!ensureJobCombatAndSkills(
                client,
                "necromancer",
                "minecraft:netherite_hoe",
                Items.NETHERITE_HOE,
                List.of("necromancer_summon", "necromancer_ult"))) {
            return;
        }
        positionFacingDummy(client);
        sendCommand(client, "elite souls 100");
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "necromancer_summon"));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.NECROMANCER_SUMMON_WAIT;
    }

    private void tickNecromancerSummonWait(Minecraft client) {
        aimAtDummy(client.player);
        List<LivingEntity> minions = findNearbyMinions(client, client.player);
        boolean summonPlayed = observedJobMotions.contains("necromancer_summon");
        if (minions.isEmpty() || !summonPlayed) {
            subTicks++;
            if (subTicks == 20 && !summonPlayed) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "necromancer_summon"));
            }
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "necromancer_summon did not spawn minions (count="
                                + minions.size()
                                + ", played="
                                + summonPlayed
                                + ")");
            }
            return;
        }
        minionsSpawned = true;
        sendCommand(client, "elite souls 100");
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "necromancer_ult"));
        subTicks = 0;
        tickWait = 2;
        phase = Phase.NECROMANCER_ULT_WAIT;
    }

    private void tickNecromancerUltWait(Minecraft client, long now) {
        aimAtDummy(client.player);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        CutinEvent cutin = rt.localActiveCutin(client);
        WorldVfxSample sample = localVfx(client);
        boolean ready =
                cutin != null
                        && CombatStudioOverlay.isCutinHidingOtherHud()
                        && sample != null
                        && sample.clip().id().startsWith("necromancer_ult")
                        && sample.currentFrame() >= 8.0
                        && !sample.frame().activeTrails().isEmpty()
                        && !sample.frame().activeParticles().isEmpty();
        if (!ready) {
            subTicks++;
            if (subTicks == 20 && (sample == null || !sample.clip().id().startsWith("necromancer_ult"))) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "necromancer_ult"));
            }
            if (subTicks > 65) {
                throw new IllegalStateException(
                        "necromancer_ult cutin+scythe did not activate (cutin="
                                + (cutin == null ? "null" : cutin.title())
                                + ", clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "07-necromancer-summon-ult.png");
        recordPass(
                "necromancer_summon_and_ult",
                "minions="
                        + findNearbyMinions(client, client.player).size()
                        + " cutin="
                        + cutin.title()
                        + " frame="
                        + String.format(Locale.ROOT, "%.1f", sample.currentFrame()),
                now);
        cutinCleared = false;
        sentModeToggle = false;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CLEANUP_LIFE_DESPAWN;
    }

    private void tickCleanupLifeDespawn(Minecraft client) {
        if (!awaitCutinClear(client)) {
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!sentModeToggle) {
                sendCommand(client, "combat mode life");
                sentModeToggle = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks == 30) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 70) {
                throw new IllegalStateException("Failed to return to LIFE mode for minion despawn check");
            }
            return;
        }
        if (sentModeToggle) {
            sentModeToggle = false;
            subTicks = 0;
        }
        List<LivingEntity> remaining = findNearbyMinions(client, client.player);
        if (!remaining.isEmpty()) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "Necromancer minions did not despawn in LIFE mode (remaining="
                                + remaining.size()
                                + ")");
            }
            return;
        }
        minionsDespawned = true;
        sentRestoreCmd = false;
        subTicks = 0;
        phase = Phase.CLEANUP_HUNTER_RESTORE;
    }

    private void tickCleanupHunterRestore(Minecraft client, long now) throws IOException {
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        if (!"hunter".equalsIgnoreCase(snap.job())) {
            if (!sentRestoreCmd) {
                sendCommand(client, "combat class hunter");
                sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:diamond_sword");
                client.player.getInventory().setSelectedSlot(0);
                sentRestoreCmd = true;
            }
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to restore job back to hunter");
            }
            return;
        }
        verifyFinalCriteria();
        recordPass(
                "cleanup_and_six_job_summary",
                "switched=" + switchedJobs + " motions=" + observedJobMotions.size(),
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private void verifyFinalCriteria() {
        List<String> expectedJobs = List.of("warrior", "mage", "assassin", "priest", "necromancer");
        for (String job : expectedJobs) {
            if (!switchedJobs.contains(job)) {
                throw new IllegalStateException("Job switch not confirmed: " + job);
            }
            boolean jobMotionPlayed =
                    observedJobMotions.stream().anyMatch(id -> id.startsWith(job + "_"));
            if (!jobMotionPlayed) {
                throw new IllegalStateException("No motion played for job: " + job);
            }
        }
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        if (rt.totalSkeletalApplies() <= 0L) {
            throw new IllegalStateException("Expected totalSkeletalApplies > 0");
        }
        if (rt.totalTrailQuadsSubmitted() <= 0L) {
            throw new IllegalStateException("Expected totalTrailQuadsSubmitted > 0");
        }
        if (rt.totalParticlesSubmitted() <= 0L) {
            throw new IllegalStateException("Expected totalParticlesSubmitted > 0");
        }
        if (!CombatStudioController.get().engine().library().lastErrors().isEmpty()) {
            throw new IllegalStateException(
                    "MotionTimelineLibrary errors: "
                            + CombatStudioController.get().engine().library().lastErrors());
        }
        if (!minionsSpawned || !minionsDespawned) {
            throw new IllegalStateException(
                    "Minion lifecycle failed: spawned=" + minionsSpawned + ", despawned=" + minionsDespawned);
        }
    }

    private boolean awaitCutinClear(Minecraft client) {
        if (cutinCleared) {
            return true;
        }
        if (CombatMotionRuntime.get().localActiveCutin(client) != null) {
            subTicks++;
            if (subTicks <= 45) {
                return false;
            }
        }
        cutinCleared = true;
        subTicks = 0;
        return true;
    }

    private void prepareJobTransition(Phase nextPhase) {
        cutinCleared = false;
        sentJobSwitchCmd = false;
        sentSkillGrantCmd = false;
        sentModeToggle = false;
        subTicks = 0;
        tickWait = 2;
        phase = nextPhase;
    }

    private boolean ensureJobCombatAndSkills(
            Minecraft client,
            String jobId,
            String weaponItemId,
            Item expectedWeapon,
            List<String> requiredSkillIds) {
        LocalPlayer player = client.player;
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        if (!jobId.equalsIgnoreCase(snap.job())) {
            if (!sentJobSwitchCmd) {
                sendCommand(client, "combat class " + jobId);
                sendCommand(client, "item replace entity " + user + " hotbar.0 with " + weaponItemId);
                player.getInventory().setSelectedSlot(0);
                sentJobSwitchCmd = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("Failed to switch job to " + jobId);
            }
            return false;
        }
        if (sentJobSwitchCmd) {
            sentJobSwitchCmd = false;
            subTicks = 0;
        }
        switchedJobs.add(jobId);
        player.getInventory().setSelectedSlot(0);
        if (!player.getInventory().getItem(0).is(expectedWeapon)) {
            sendCommand(client, "item replace entity " + user + " hotbar.0 with " + weaponItemId);
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("Weapon did not equip: " + weaponItemId);
            }
            return false;
        }
        List<String> missing = new ArrayList<>();
        for (String skillId : requiredSkillIds) {
            if (findSkillSlot(snap, skillId) < 0) {
                missing.add(skillId);
            }
        }
        if (!missing.isEmpty()) {
            if (!sentSkillGrantCmd) {
                for (int i = 0; i < missing.size(); i++) {
                    String skillId = missing.get(i);
                    int targetSlot = findFreeLoadoutSlot(snap, i);
                    sendCommand(client, "elite give " + skillId + " 1 common");
                    sendCommand(client, "combat migrate");
                    sendCommand(client, "loadout set " + targetSlot + " " + skillId);
                }
                sentSkillGrantCmd = true;
                subTicks = 0;
                tickWait = 4;
                return false;
            }
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("Missing skills after grant for " + jobId + ": " + missing);
            }
            return false;
        }
        if (sentSkillGrantCmd) {
            sentSkillGrantCmd = false;
            subTicks = 0;
        }
        if (!CombatHudState.get().isCombatMode()) {
            if (!sentModeToggle) {
                sendCommand(client, "combat mode combat");
                sentModeToggle = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks == 25) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 55) {
                throw new IllegalStateException("Failed to enter COMBAT mode for " + jobId);
            }
            return false;
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        return true;
    }

    private void positionFacingDummy(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || targetDummy == null) {
            return;
        }
        double dist = player.position().distanceTo(targetDummy.position());
        if (dist > 4.2 || dist < 2.2) {
            sendCommand(client, "tp " + user + " 10000.5 150 10000.3 0 0");
        }
        aimAtDummy(player);
    }

    private static WorldVfxSample localVfx(Minecraft client) {
        if (client == null || client.player == null) {
            return null;
        }
        UUID id = client.player.getUUID();
        return CombatMotionRuntime.get().sampleWorldVfx(id, id);
    }

    private static int findSkillSlot(CombatStateSnapshot snap, String skillId) {
        for (SkillSlotState s : snap.slots()) {
            if (skillId.equalsIgnoreCase(s.id())) {
                return s.slot();
            }
        }
        return -1;
    }

    private static int requireSkillSlot(CombatStateSnapshot snap, String skillId) {
        int slot = findSkillSlot(snap, skillId);
        if (slot < 0) {
            throw new IllegalStateException("Skill not equipped in loadout: " + skillId);
        }
        return slot;
    }

    private static int findFreeLoadoutSlot(CombatStateSnapshot snap, int offset) {
        List<Integer> candidates = new ArrayList<>();
        for (int slot = 0; slot < 6; slot++) {
            int finalSlot = slot;
            boolean occupied = snap.slot(finalSlot).map(s -> !s.id().isEmpty()).orElse(false);
            if (!occupied) {
                candidates.add(slot + 1);
            }
        }
        if (offset < candidates.size()) {
            return candidates.get(offset);
        }
        return Math.min(6, Math.max(1, 6 - offset));
    }

    private static List<LivingEntity> findNearbyMinions(Minecraft client, LocalPlayer player) {
        if (client.level == null || player == null) {
            return List.of();
        }
        return client.level.getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(18.0),
                e -> {
                    if (e.isRemoved() || e == player || e instanceof ArmorStand) {
                        return false;
                    }
                    Component name = e.getCustomName();
                    if (name == null) {
                        return false;
                    }
                    String text = name.getString();
                    return text.contains("死霊従者") || text.contains("冥府の守護者");
                });
    }

    private void aimAtDummy(LocalPlayer player) {
        if (player == null || targetDummy == null) {
            return;
        }
        aimAt(player, new Vec3(targetDummy.getX(), targetDummy.getY() + 1.0, targetDummy.getZ()));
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
                        player.getBoundingBox().inflate(10.0),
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
        sb.append("    \"totalTrailQuadsSubmitted\": ").append(rt.totalTrailQuadsSubmitted()).append(",\n");
        sb.append("    \"totalParticlesSubmitted\": ").append(rt.totalParticlesSubmitted()).append(",\n");
        sb.append("    \"switchedJobsCount\": ").append(switchedJobs.size()).append(",\n");
        sb.append("    \"observedJobMotionsCount\": ").append(observedJobMotions.size()).append(",\n");
        sb.append("    \"minionsSpawned\": ").append(minionsSpawned).append(",\n");
        sb.append("    \"minionsDespawned\": ").append(minionsDespawned).append(",\n");
        sb.append("    \"libraryErrorCount\": ")
                .append(CombatStudioController.get().engine().library().lastErrors().size())
                .append("\n");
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
