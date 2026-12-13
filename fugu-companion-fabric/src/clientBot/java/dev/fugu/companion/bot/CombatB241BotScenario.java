package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.HintMode;
import dev.fugu.companion.client.combat.CombatClientSettings.ShoulderSide;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
import dev.fugu.companion.fabric.client.CombatMenuScreen;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.JobVisualRenderState;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.WorldVfxSample;
import dev.fugu.companion.fabric.client.CombatNetworking;
import dev.fugu.companion.fabric.client.CombatStudioController;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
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
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated real-client B-241 combat job identity verification runner. */
public final class CombatB241BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 120_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final BlockPos DUMMY_BASE_POS = new BlockPos(10000, 149, 10003);

    private enum Phase {
        JOIN_AND_SETUP,
        COMBAT_MENU_OPEN,
        COMBAT_MENU_VERIFY,
        STANCE_ASSASSIN_WAIT,
        STANCE_MAGE_SETUP,
        STANCE_MAGE_WAIT,
        MAGE_SHIELD_WAIT,
        MAGE_SHIELD_CLEAR_WAIT,
        WALKING_LEGS_TEST,
        WALKING_SETTLE_WAIT,
        STANCE_NECRO_SETUP,
        STANCE_NECRO_WAIT,
        DUMMY_EXIT_COMBAT_WAIT,
        DUMMY_REQUEST_WAIT,
        DUMMY_PLACE_WAIT,
        WARRIOR_VFX_SETUP,
        WARRIOR_CLEAN_CAST,
        WARRIOR_CLEAN_WAIT,
        WARRIOR_COOLDOWN_WAIT,
        WARRIOR_FULL_CAST,
        WARRIOR_FULL_WAIT,
        CLEANUP_LIFE_AND_DUMMY,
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
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    private Phase phase = Phase.JOIN_AND_SETUP;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private boolean sentJobSwitchCmd;
    private boolean sentSkillGrantCmd;
    private boolean sentModeToggle;
    private boolean sentShieldCmd;
    private boolean sentClearOffhandCmd;
    private boolean sentDummyCmd;
    private boolean sentCleanupCmd;
    private boolean sentRestoreCmd;
    private boolean walkingKeyHeld;
    private float observedWalkSpeed;
    private float observedLegBlendWeight = 1.0f;
    private int dummyItemsBefore;
    private ArmorStand targetDummy;

    public CombatB241BotScenario(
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
            if (!"combat-b241".equals(scenario)) {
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
        releaseMovementKeys(client);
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
            case COMBAT_MENU_OPEN -> tickCombatMenuOpen(client);
            case COMBAT_MENU_VERIFY -> tickCombatMenuVerify(client, now);
            case STANCE_ASSASSIN_WAIT -> tickStanceAssassinWait(client, now);
            case STANCE_MAGE_SETUP -> tickStanceMageSetup(client);
            case STANCE_MAGE_WAIT -> tickStanceMageWait(client, now);
            case MAGE_SHIELD_WAIT -> tickMageShieldWait(client);
            case MAGE_SHIELD_CLEAR_WAIT -> tickMageShieldClearWait(client, now);
            case WALKING_LEGS_TEST -> tickWalkingLegsTest(client);
            case WALKING_SETTLE_WAIT -> tickWalkingSettleWait(client, now);
            case STANCE_NECRO_SETUP -> tickStanceNecroSetup(client);
            case STANCE_NECRO_WAIT -> tickStanceNecroWait(client, now);
            case DUMMY_EXIT_COMBAT_WAIT -> tickDummyExitCombatWait(client);
            case DUMMY_REQUEST_WAIT -> tickDummyRequestWait(client);
            case DUMMY_PLACE_WAIT -> tickDummyPlaceWait(client);
            case WARRIOR_VFX_SETUP -> tickWarriorVfxSetup(client);
            case WARRIOR_CLEAN_CAST -> tickWarriorCleanCast(client);
            case WARRIOR_CLEAN_WAIT -> tickWarriorCleanWait(client);
            case WARRIOR_COOLDOWN_WAIT -> tickWarriorCooldownWait(client);
            case WARRIOR_FULL_CAST -> tickWarriorFullCast(client);
            case WARRIOR_FULL_WAIT -> tickWarriorFullWait(client, now);
            case CLEANUP_LIFE_AND_DUMMY -> tickCleanupLifeAndDummy(client);
            case CLEANUP_HUNTER_RESTORE -> tickCleanupHunterRestore(client, now);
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
        settings.setVfxDensity(VfxDensity.CLEAN);
        settings.setShowVirtualOffhand(true);
        settings.resetAllHudLayouts();
        CombatMotionRuntime.get().reset();

        sendCommand(client, "time set 4500");
        sendCommand(client, "weather clear");
        sendCommand(client, "item replace entity " + user + " weapon.offhand with minecraft:air");
        sendCommand(client, "tp " + user + " 10000.5 150 10000.3 0 8");
        clearVanillaToasts(client);
        clearClientChat(client);

        resetTransitionFlags();
        phase = Phase.COMBAT_MENU_OPEN;
    }

    private void tickCombatMenuOpen(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client, "assassin", "minecraft:diamond_sword", Items.DIAMOND_SWORD, List.of())) {
            return;
        }
        if (!client.player.getOffhandItem().isEmpty()) {
            sendCommand(client, "item replace entity " + user + " weapon.offhand with minecraft:air");
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to clear offhand before CombatMenuScreen test");
            }
            return;
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        clickKey(CombatKeyBindings.combatMenuKey());
        subTicks = 0;
        tickWait = 3;
        phase = Phase.COMBAT_MENU_VERIFY;
    }

    private void tickCombatMenuVerify(Minecraft client, long now) throws IOException {
        if (!(client.gui.screen() instanceof CombatMenuScreen menu)) {
            subTicks++;
            if (subTicks == 8) {
                client.gui.setScreen(new CombatMenuScreen(null));
            }
            if (subTicks > 25) {
                throw new IllegalStateException(
                        "CombatMenuScreen did not open: " + client.gui.screen());
            }
            return;
        }
        Button vfxBtn = findButtonByPrefix(menu, "演出:");
        Button offhandBtn = findButtonByPrefix(menu, "左手装備:");
        if (vfxBtn == null || offhandBtn == null) {
            throw new IllegalStateException(
                    "CombatMenuScreen missing expected buttons (vfx="
                            + (vfxBtn != null)
                            + ", offhand="
                            + (offhandBtn != null)
                            + ")");
        }

        CombatClientSettings settings = CombatClientSettings.get();
        // Cycle VFX density: CLEAN -> FULL -> LOW -> CLEAN
        pressButton(vfxBtn);
        if (settings.vfxDensity() != VfxDensity.FULL) {
            throw new IllegalStateException("Expected VfxDensity.FULL after click, got: " + settings.vfxDensity());
        }
        pressButton(vfxBtn);
        if (settings.vfxDensity() != VfxDensity.LOW) {
            throw new IllegalStateException("Expected VfxDensity.LOW after click, got: " + settings.vfxDensity());
        }
        pressButton(vfxBtn);
        if (settings.vfxDensity() != VfxDensity.CLEAN) {
            throw new IllegalStateException("Expected VfxDensity.CLEAN after cycle, got: " + settings.vfxDensity());
        }
        if (!vfxBtn.getMessage().getString().contains("見やすい")) {
            throw new IllegalStateException("Unexpected vfx button label: " + vfxBtn.getMessage().getString());
        }

        // Toggle virtual offhand: ON -> OFF -> ON
        pressButton(offhandBtn);
        if (settings.showVirtualOffhand()) {
            throw new IllegalStateException("Expected showVirtualOffhand=false after first click");
        }
        pressButton(offhandBtn);
        if (!settings.showVirtualOffhand()) {
            throw new IllegalStateException("Expected showVirtualOffhand=true after second click");
        }
        if (!offhandBtn.getMessage().getString().contains("ON")) {
            throw new IllegalStateException("Unexpected offhand button label: " + offhandBtn.getMessage().getString());
        }

        // Verify persistence in combat.properties
        if (client.gameDirectory != null) {
            Path propsPath =
                    client.gameDirectory.toPath().resolve("config/fugu-companion/combat.properties");
            if (!Files.exists(propsPath)) {
                throw new IllegalStateException("combat.properties missing at " + propsPath);
            }
            String rawProps = Files.readString(propsPath, StandardCharsets.UTF_8);
            if (!rawProps.contains("vfxDensity=CLEAN") || !rawProps.contains("showVirtualOffhand=true")) {
                throw new IllegalStateException("combat.properties did not persist CLEAN + true");
            }
        }

        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "01-combat-menu-ui.png");
        recordPass("combat_menu_ui", "vfx=CLEAN offhand=ON persisted", now);

        menu.onClose();
        if (client.gui.screen() == menu) {
            client.gui.setScreen(null);
        }
        positionStanceShowcase(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.STANCE_ASSASSIN_WAIT;
    }

    private void tickStanceAssassinWait(Minecraft client, long now) {
        positionStanceShowcase(client);
        JobVisualRenderState jv = CombatMotionRuntime.get().lastLocalJobVisualState();
        ActorRenderPose pose = CombatMotionRuntime.get().lastLocalRenderPose();
        boolean ok =
                jv != null
                        && jv.combatVisualActive()
                        && jv.virtualOffhandActive()
                        && jv.idleStance()
                        && "assassin".equals(jv.jobId())
                        && pose != null
                        && pose.idleStance();
        if (!ok) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Assassin twinblades idle visual did not activate: jv=" + jv);
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "02-stance-assassin-twinblades.png");
        recordPass("stance_assassin_twinblades", "virtualOffhandActive=true idleStance=true", now);
        resetTransitionFlags();
        phase = Phase.STANCE_MAGE_SETUP;
    }

    private void tickStanceMageSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client, "mage", "minecraft:blaze_rod", Items.BLAZE_ROD, List.of())) {
            return;
        }
        positionStanceShowcase(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.STANCE_MAGE_WAIT;
    }

    private void tickStanceMageWait(Minecraft client, long now) {
        positionStanceShowcase(client);
        JobVisualRenderState jv = CombatMotionRuntime.get().lastLocalJobVisualState();
        boolean ok =
                jv != null
                        && jv.combatVisualActive()
                        && jv.virtualOffhandActive()
                        && "mage".equals(jv.jobId());
        if (!ok) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Mage floating tome did not activate: jv=" + jv);
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "03-stance-mage-floating-tome.png");
        recordPass("stance_mage_floating_tome", "virtualOffhandActive=true", now);
        sentShieldCmd = false;
        subTicks = 0;
        phase = Phase.MAGE_SHIELD_WAIT;
    }

    private void tickMageShieldWait(Minecraft client) {
        positionStanceShowcase(client);
        LocalPlayer player = client.player;
        if (!sentShieldCmd) {
            sendCommand(client, "item replace entity " + user + " weapon.offhand with minecraft:shield");
            sentShieldCmd = true;
            subTicks = 0;
            tickWait = 4;
            return;
        }
        JobVisualRenderState jv = CombatMotionRuntime.get().lastLocalJobVisualState();
        boolean hasShield = player.getOffhandItem().is(Items.SHIELD);
        boolean virtualOff = jv != null && !jv.virtualOffhandActive();
        if (!hasShield || !virtualOff) {
            subTicks++;
            if (subTicks == 20 && !hasShield) {
                sendCommand(client, "item replace entity " + user + " weapon.offhand with minecraft:shield");
            }
            if (subTicks > 45) {
                throw new IllegalStateException(
                        "Real shield priority failed (hasShield=" + hasShield + ", jv=" + jv + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "04-mage-real-offhand-shield.png");
        sentClearOffhandCmd = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MAGE_SHIELD_CLEAR_WAIT;
    }

    private void tickMageShieldClearWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (!sentClearOffhandCmd) {
            sendCommand(client, "item replace entity " + user + " weapon.offhand with minecraft:air");
            sentClearOffhandCmd = true;
            subTicks = 0;
            return;
        }
        if (!player.getOffhandItem().isEmpty()) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to clear offhand shield");
            }
            return;
        }
        recordPass("mage_real_offhand_shield", "real shield suppressed virtualOffhandActive", now);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        player.setYRot(0.0f);
        player.setYHeadRot(0.0f);
        player.setXRot(0.0f);
        walkingKeyHeld = false;
        subTicks = 0;
        phase = Phase.WALKING_LEGS_TEST;
    }

    private void tickWalkingLegsTest(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
        }
        if (!walkingKeyHeld) {
            client.options.keyUp.setDown(true);
            walkingKeyHeld = true;
            subTicks = 0;
            return;
        }
        subTicks++;
        float walkSpeed = player.walkAnimation.speed();
        ActorRenderPose pose = CombatMotionRuntime.get().lastLocalRenderPose();
        if (subTicks >= 10 && walkSpeed > 0.1f && pose != null && pose.legBlendWeight() < 0.8f) {
            observedWalkSpeed = walkSpeed;
            observedLegBlendWeight = pose.legBlendWeight();
            releaseMovementKeys(client);
            sendCommand(client, "tp " + user + " 10000.5 150 10000.3 0 8");
            subTicks = 0;
            tickWait = 8;
            phase = Phase.WALKING_SETTLE_WAIT;
            return;
        }
        if (subTicks > 35) {
            releaseMovementKeys(client);
            throw new IllegalStateException(
                    "Walking legs check failed (walkSpeed="
                            + walkSpeed
                            + ", legBlend="
                            + (pose == null ? -1f : pose.legBlendWeight())
                            + ")");
        }
    }

    private void tickWalkingSettleWait(Minecraft client, long now) {
        positionStanceShowcase(client);
        if (client.player.walkAnimation.speed() > 0.05f && subTicks < 20) {
            subTicks++;
            return;
        }
        recordPass(
                "walking_legs_animated",
                String.format(
                        Locale.ROOT,
                        "walkSpeed=%.3f legBlendWeight=%.3f",
                        observedWalkSpeed,
                        observedLegBlendWeight),
                now);
        resetTransitionFlags();
        phase = Phase.STANCE_NECRO_SETUP;
    }

    private void tickStanceNecroSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client, "necromancer", "minecraft:netherite_hoe", Items.NETHERITE_HOE, List.of())) {
            return;
        }
        positionStanceShowcase(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.STANCE_NECRO_WAIT;
    }

    private void tickStanceNecroWait(Minecraft client, long now) {
        positionStanceShowcase(client);
        JobVisualRenderState jv = CombatMotionRuntime.get().lastLocalJobVisualState();
        boolean ok =
                jv != null
                        && jv.combatVisualActive()
                        && jv.virtualOffhandActive()
                        && "necromancer".equals(jv.jobId());
        if (!ok) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Necromancer lantern did not activate: jv=" + jv);
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "05-stance-necromancer-lantern.png");
        recordPass("stance_necromancer_lantern", "virtualOffhandActive=true", now);
        resetTransitionFlags();
        sentDummyCmd = false;
        phase = Phase.DUMMY_EXIT_COMBAT_WAIT;
    }

    private void tickDummyExitCombatWait(Minecraft client) {
        LocalPlayer player = client.player;
        ArmorStand existing = findNearestDummyEntity(client, player);
        if (existing != null) {
            targetDummy = existing;
            resetTransitionFlags();
            phase = Phase.WARRIOR_VFX_SETUP;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!sentModeToggle) {
                sendCommand(client, "combat mode life");
                sentModeToggle = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks == 25) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 65) {
                throw new IllegalStateException("Failed to exit combat mode to place dummy");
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
            sendCommand(client, "combat dummy");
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
            if (subTicks == 20) {
                sendCommand(client, "combat dummy");
            }
            if (subTicks > 40) {
                throw new IllegalStateException("Training dummy item was not granted by /combat dummy");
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
        ArmorStand found = findNearestDummyEntity(client, client.player);
        if (found == null) {
            subTicks++;
            if (subTicks == 15) {
                Vec3 placePos = new Vec3(10000.5, 150.0, 10003.5);
                aimAt(client.player, placePos);
                client.gameMode.useItemOn(
                        client.player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(placePos, Direction.UP, DUMMY_BASE_POS, false));
            }
            if (subTicks > 45) {
                throw new IllegalStateException("Training dummy ArmorStand did not spawn");
            }
            return;
        }
        targetDummy = found;
        resetTransitionFlags();
        phase = Phase.WARRIOR_VFX_SETUP;
    }

    private void tickWarriorVfxSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client,
                "warrior",
                "minecraft:netherite_axe",
                Items.NETHERITE_AXE,
                List.of("warrior_cleave"))) {
            return;
        }
        positionFacingDummy(client);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        sendCommand(client, "elite souls 100");
        CombatClientSettings.get().setVfxDensity(VfxDensity.CLEAN);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WARRIOR_CLEAN_CAST;
    }

    private void tickWarriorCleanCast(Minecraft client) {
        aimAtDummy(client.player);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        int cleaveSlot = requireSkillSlot(snap, "warrior_cleave");
        CombatNetworking.triggerSkill(cleaveSlot);
        subTicks = 0;
        phase = Phase.WARRIOR_CLEAN_WAIT;
    }

    private void tickWarriorCleanWait(Minecraft client) {
        aimAtDummy(client.player);
        WorldVfxSample sample = localVfx(client);
        boolean ready =
                sample != null
                        && "warrior_cleave".equals(sample.clip().id())
                        && sample.currentFrame() >= 15.0
                        && sample.currentFrame() <= 26.0;
        if (!ready) {
            subTicks++;
            if (subTicks == 20 && (sample == null || !"warrior_cleave".equals(sample.clip().id()))) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "warrior_cleave"));
            }
            if (subTicks > 55) {
                throw new IllegalStateException(
                        "warrior_cleave CLEAN mid-swing did not trigger (clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ", frame="
                                + (sample == null ? -1.0 : sample.currentFrame())
                                + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "06-vfx-warrior-clean.png");
        subTicks = 0;
        phase = Phase.WARRIOR_COOLDOWN_WAIT;
    }

    private void tickWarriorCooldownWait(Minecraft client) {
        aimAtDummy(client.player);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        int cleaveSlot = requireSkillSlot(snap, "warrior_cleave");
        boolean clipDone = localVfx(client) == null;
        boolean slotReady = snap.slot(cleaveSlot).map(s -> s.ready() && s.cdMs() <= 0L).orElse(false);
        if (!clipDone || !slotReady) {
            subTicks++;
            if (subTicks > 120) {
                throw new IllegalStateException(
                        "warrior_cleave cooldown did not reset (clipDone="
                                + clipDone
                                + ", slotReady="
                                + slotReady
                                + ")");
            }
            return;
        }
        CombatClientSettings.get().setVfxDensity(VfxDensity.FULL);
        sendCommand(client, "elite souls 100");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WARRIOR_FULL_CAST;
    }

    private void tickWarriorFullCast(Minecraft client) {
        aimAtDummy(client.player);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "warrior_cleave"));
        subTicks = 0;
        phase = Phase.WARRIOR_FULL_WAIT;
    }

    private void tickWarriorFullWait(Minecraft client, long now) {
        aimAtDummy(client.player);
        WorldVfxSample sample = localVfx(client);
        boolean ready =
                sample != null
                        && "warrior_cleave".equals(sample.clip().id())
                        && sample.currentFrame() >= 15.0
                        && sample.currentFrame() <= 26.0;
        if (!ready) {
            subTicks++;
            if (subTicks == 20 && (sample == null || !"warrior_cleave".equals(sample.clip().id()))) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "warrior_cleave"));
            }
            if (subTicks > 55) {
                throw new IllegalStateException(
                        "warrior_cleave FULL mid-swing did not trigger (clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ", frame="
                                + (sample == null ? -1.0 : sample.currentFrame())
                                + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "07-vfx-warrior-full.png");
        CombatClientSettings.get().setVfxDensity(VfxDensity.CLEAN);
        recordPass("vfx_clean_vs_full", "captured warrior_cleave CLEAN and FULL", now);
        sentModeToggle = false;
        sentCleanupCmd = false;
        subTicks = 0;
        phase = Phase.CLEANUP_LIFE_AND_DUMMY;
    }

    private void tickCleanupLifeAndDummy(Minecraft client) {
        if (!sentCleanupCmd) {
            sendCommand(client, "kill @e[tag=fugu_combat_training_dummy]");
            if (targetDummy != null && !targetDummy.isRemoved()) {
                sendCommand(client, "kill " + targetDummy.getStringUUID());
            }
            sendCommand(client, "item replace entity " + user + " weapon.offhand with minecraft:air");
            sentCleanupCmd = true;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!sentModeToggle) {
                sendCommand(client, "combat mode life");
                sentModeToggle = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks == 25) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 65) {
                throw new IllegalStateException("Failed to exit combat mode during cleanup");
            }
            return;
        }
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
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setVfxDensity(VfxDensity.CLEAN);
        settings.setShowVirtualOffhand(true);
        releaseMovementKeys(client);
        if (!CombatStudioController.get().engine().library().lastErrors().isEmpty()) {
            throw new IllegalStateException(
                    "MotionTimelineLibrary errors: "
                            + CombatStudioController.get().engine().library().lastErrors());
        }
        recordPass("cleanup", "restored hunter, life mode, CLEAN density, virtual offhand ON", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private boolean ensureJobCombatAndWeapon(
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
        player.getInventory().setSelectedSlot(0);
        if (!player.getInventory().getItem(0).is(expectedWeapon)) {
            sendCommand(client, "item replace entity " + user + " hotbar.0 with " + weaponItemId);
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("Weapon did not equip: " + weaponItemId);
            }
            return false;
        }
        if (!requiredSkillIds.isEmpty()) {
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
                    throw new IllegalStateException(
                            "Missing skills after grant for " + jobId + ": " + missing);
                }
                return false;
            }
            if (sentSkillGrantCmd) {
                sentSkillGrantCmd = false;
                subTicks = 0;
            }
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
        return true;
    }

    private void positionStanceShowcase(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        if (Math.abs(player.getX() - ARENA_X) > 2.0 || Math.abs(player.getZ() - 10000.3) > 2.0) {
            sendCommand(client, "tp " + user + " 10000.5 150 10000.3 0 8");
        }
        player.setYRot(0.0f);
        player.setYHeadRot(0.0f);
        player.setXRot(8.0f);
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

    private void resetTransitionFlags() {
        sentJobSwitchCmd = false;
        sentSkillGrantCmd = false;
        sentModeToggle = false;
        subTicks = 0;
        tickWait = 2;
    }

    private static WorldVfxSample localVfx(Minecraft client) {
        if (client == null || client.player == null) {
            return null;
        }
        UUID id = client.player.getUUID();
        return CombatMotionRuntime.get().sampleWorldVfx(id, id);
    }

    private static Button findButtonByPrefix(Screen screen, String prefix) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button && button.getMessage().getString().startsWith(prefix)) {
                return button;
            }
        }
        return null;
    }

    private static void pressButton(Button button) {
        double cx = button.getX() + button.getWidth() * 0.5;
        double cy = button.getY() + button.getHeight() * 0.5;
        button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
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

    private static void releaseMovementKeys(Minecraft client) {
        if (client != null && client.options != null && client.options.keyUp != null) {
            client.options.keyUp.setDown(false);
        }
    }

    private void failAndStop(Minecraft client, Throwable t) {
        releaseMovementKeys(client);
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
        sb.append("    \"observedWalkSpeed\": ").append(observedWalkSpeed).append(",\n");
        sb.append("    \"observedLegBlendWeight\": ").append(observedLegBlendWeight).append(",\n");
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
                    pressButton(button);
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
