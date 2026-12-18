package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.HintMode;
import dev.fugu.companion.client.combat.CombatClientSettings.ShoulderSide;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
import dev.fugu.companion.fabric.client.CombatMenuScreen;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.JobVisualRenderState;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.WorldVfxSample;
import dev.fugu.companion.fabric.client.CombatNetworking;
import dev.fugu.companion.fabric.client.CombatStudioController;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime.CameraImpactPulse;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime.HitFlashView;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime.ReticleMarkerView;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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

/** Automated real-client B-241 Phase B combat job identity verification runner. */
public final class CombatB241BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 150_000L;
    private static final long ANIM_HARD_TIMEOUT_MS = 240_000L;
    private static final long B249_ANIM_HARD_TIMEOUT_MS = 360_000L;
    private static final int ANIM_MAX_PENDING = 12;
    private static final int ANIM_WARRIOR_TOTAL_FRAMES = 60;
    private static final int ANIM_MAGE_TOTAL_FRAMES = 56;
    private static final int ANIM_PRIEST_TOTAL_FRAMES = 48;
    private static final int ANIM_ASSASSIN_TOTAL_FRAMES = 76;
    private static final int ANIM_NECROMANCER_TOTAL_FRAMES = 84;
    private static final int ANIM_HUNTER_TOTAL_FRAMES = 76;
    private static final int B249_ANIM_WARMUP_MIN_TICKS = 45;
    private static final int B249_ANIM_WARMUP_MAX_TICKS = 120;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final BlockPos DUMMY_BASE_POS = new BlockPos(10000, 149, 10003);

    private enum Phase {
        JOIN_AND_SETUP,
        COMBAT_MENU_OPEN,
        COMBAT_MENU_VERIFY,
        HUD_LAYOUT_OPEN_WAIT,
        HUD_LAYOUT_TARGET_VERIFY,
        ASSASSIN_WALK_TEST,
        STANCE_MAGE_SETUP,
        STANCE_MAGE_WAIT,
        MAGE_SHIELD_WAIT,
        MAGE_FIRST_PERSON_CLEAR_WAIT,
        MAGE_FIRST_PERSON_PEEK_WAIT,
        DUMMY_EXIT_COMBAT_WAIT,
        DUMMY_REQUEST_WAIT,
        DUMMY_PLACE_WAIT,
        WARRIOR_VFX_SETUP,
        WARRIOR_CLEAN_CAST,
        WARRIOR_CLEAN_WAIT,
        WARRIOR_COOLDOWN_WAIT,
        WARRIOR_FULL_CAST,
        WARRIOR_FULL_WAIT,
        PHASE_C_RETICLE_SETUP,
        PHASE_C_RETICLE_HIT_WAIT,
        ANIM_WARRIOR_COMBO_SETUP,
        ANIM_WARRIOR_COMBO_CAPTURE,
        MAGE_SIGNATURE_SETUP,
        MAGE_SIGNATURE_CAST,
        MAGE_SIGNATURE_WAIT,
        ANIM_MAGE_SETUP,
        ANIM_MAGE_CAPTURE,
        PRIEST_SIGNATURE_SETUP,
        PRIEST_DAMAGE_WAIT,
        PRIEST_SIGNATURE_CAST,
        PRIEST_SIGNATURE_WAIT,
        ANIM_PRIEST_SETUP,
        ANIM_PRIEST_CAPTURE,
        ANIM_ASSASSIN_COMBO_SETUP,
        ANIM_ASSASSIN_COMBO_CAPTURE,
        ANIM_NECROMANCER_COMBO_SETUP,
        ANIM_NECROMANCER_COMBO_CAPTURE,
        ANIM_HUNTER_COMBO_SETUP,
        ANIM_HUNTER_COMBO_CAPTURE,
        ANIM_FLUSH,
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
    private final AtomicInteger pendingAnimWrites = new AtomicInteger(0);
    private final boolean b241AnimEnabled = isB241AnimEnabled();
    private final boolean b249AnimEnabled = isB249AnimEnabled();
    private ExecutorService animWriter;
    private int animFrameIdx;
    private int animWarmupTicks;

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
    private boolean sentDamageCmd;
    private boolean sentAnimSoulsCmd;
    private boolean sentAnimTpCmd;
    private boolean sentCleanupCmd;
    private boolean sentRestoreCmd;
    private boolean walkingKeyHeld;
    private boolean chatSettledForShot;
    private int assassinWalkConfirmTicks;
    private float observedWalkSpeed;
    private float observedLegBlendWeight = 1.0f;
    private boolean targetBarActiveObserved;
    private boolean reticleMarkerObserved;
    private boolean cameraImpactObserved;
    private boolean hitFlashObserved;
    private long sigBaseline;
    private long telBaseline;
    private long hitBaseline;
    private long popupBaseline;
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
            long hardTimeoutMs =
                    b249AnimEnabled
                            ? B249_ANIM_HARD_TIMEOUT_MS
                            : (b241AnimEnabled ? ANIM_HARD_TIMEOUT_MS : HARD_TIMEOUT_MS);
            if (now - startedAtMs > hardTimeoutMs) {
                throw new IllegalStateException(
                        "Hard timeout exceeded (" + hardTimeoutMs + " ms) at phase=" + phase);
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
            CombatHudState.get()
                    .snapshot()
                    .ifPresent(
                            snap -> {
                                if (snap.target().active()) {
                                    targetBarActiveObserved = true;
                                }
                            });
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
        shutdownAnimWriter();
        releaseMovementKeys(client);
        restoreShot03Camera(client);
        if (client != null && client.options != null) {
            client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        }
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
            case HUD_LAYOUT_OPEN_WAIT -> tickHudLayoutOpenWait(client);
            case HUD_LAYOUT_TARGET_VERIFY -> tickHudLayoutTargetVerify(client, now);
            case ASSASSIN_WALK_TEST -> tickAssassinWalkTest(client, now);
            case STANCE_MAGE_SETUP -> tickStanceMageSetup(client);
            case STANCE_MAGE_WAIT -> tickStanceMageWait(client, now);
            case MAGE_SHIELD_WAIT -> tickMageShieldWait(client, now);
            case MAGE_FIRST_PERSON_CLEAR_WAIT -> tickMageFirstPersonClearWait(client);
            case MAGE_FIRST_PERSON_PEEK_WAIT -> tickMageFirstPersonPeekWait(client, now);
            case DUMMY_EXIT_COMBAT_WAIT -> tickDummyExitCombatWait(client);
            case DUMMY_REQUEST_WAIT -> tickDummyRequestWait(client);
            case DUMMY_PLACE_WAIT -> tickDummyPlaceWait(client);
            case WARRIOR_VFX_SETUP -> tickWarriorVfxSetup(client);
            case WARRIOR_CLEAN_CAST -> tickWarriorCleanCast(client);
            case WARRIOR_CLEAN_WAIT -> tickWarriorCleanWait(client, now);
            case WARRIOR_COOLDOWN_WAIT -> tickWarriorCooldownWait(client);
            case WARRIOR_FULL_CAST -> tickWarriorFullCast(client);
            case WARRIOR_FULL_WAIT -> tickWarriorFullWait(client, now);
            case PHASE_C_RETICLE_SETUP -> tickPhaseCReticleSetup(client);
            case PHASE_C_RETICLE_HIT_WAIT -> tickPhaseCReticleHitWait(client, now);
            case ANIM_WARRIOR_COMBO_SETUP -> tickAnimWarriorComboSetup(client);
            case ANIM_WARRIOR_COMBO_CAPTURE -> tickAnimWarriorComboCapture(client, now);
            case MAGE_SIGNATURE_SETUP -> tickMageSignatureSetup(client);
            case MAGE_SIGNATURE_CAST -> tickMageSignatureCast(client);
            case MAGE_SIGNATURE_WAIT -> tickMageSignatureWait(client, now);
            case ANIM_MAGE_SETUP -> tickAnimMageSetup(client);
            case ANIM_MAGE_CAPTURE -> tickAnimMageCapture(client, now);
            case PRIEST_SIGNATURE_SETUP -> tickPriestSignatureSetup(client);
            case PRIEST_DAMAGE_WAIT -> tickPriestDamageWait(client);
            case PRIEST_SIGNATURE_CAST -> tickPriestSignatureCast(client);
            case PRIEST_SIGNATURE_WAIT -> tickPriestSignatureWait(client, now);
            case ANIM_PRIEST_SETUP -> tickAnimPriestSetup(client);
            case ANIM_PRIEST_CAPTURE -> tickAnimPriestCapture(client, now);
            case ANIM_ASSASSIN_COMBO_SETUP -> tickAnimAssassinComboSetup(client);
            case ANIM_ASSASSIN_COMBO_CAPTURE -> tickAnimAssassinComboCapture(client, now);
            case ANIM_NECROMANCER_COMBO_SETUP -> tickAnimNecromancerComboSetup(client);
            case ANIM_NECROMANCER_COMBO_CAPTURE -> tickAnimNecromancerComboCapture(client, now);
            case ANIM_HUNTER_COMBO_SETUP -> tickAnimHunterComboSetup(client);
            case ANIM_HUNTER_COMBO_CAPTURE -> tickAnimHunterComboCapture(client, now);
            case ANIM_FLUSH -> tickAnimFlush();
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
        settings.setShowDamagePopups(true);
        settings.setShowRangeTelegraphs(true);
        settings.setShowJobAuras(true);
        settings.setShowReticleHud(true);
        settings.setCdReadyAudio(true);
        settings.setPeerVfxDimming(true);
        settings.resetAllHudLayouts();
        CombatMotionRuntime.get().reset();
        HitFeedbackRuntime.get().clear();

        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "effect clear " + user);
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
        Button damageBtn = findButtonByPrefix(menu, "ダメージ:");
        Button telegraphBtn = findButtonByPrefix(menu, "範囲表示:");
        Button auraBtn = findButtonByPrefix(menu, "職オーラ:");
        Button reticleBtn = findButtonByPrefix(menu, "照準HUD:");
        Button hudLayoutBtn = findButtonByPrefix(menu, "HUD配置");
        if (vfxBtn == null
                || offhandBtn == null
                || damageBtn == null
                || telegraphBtn == null
                || auraBtn == null
                || reticleBtn == null
                || hudLayoutBtn == null) {
            throw new IllegalStateException(
                    "CombatMenuScreen missing B-241 buttons (vfx="
                            + (vfxBtn != null)
                            + ", offhand="
                            + (offhandBtn != null)
                            + ", damage="
                            + (damageBtn != null)
                            + ", telegraph="
                            + (telegraphBtn != null)
                            + ", aura="
                            + (auraBtn != null)
                            + ", reticle="
                            + (reticleBtn != null)
                            + ", hudLayout="
                            + (hudLayoutBtn != null)
                            + ")");
        }
        List<Button> b241Buttons = List.of(vfxBtn, offhandBtn, damageBtn, telegraphBtn, auraBtn, reticleBtn);
        assertButtonsVisibleInsideBoundsAndNonOverlapping(menu, b241Buttons);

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
        if (!vfxBtn.getMessage().getString().equals("演出: 見やすい")) {
            throw new IllegalStateException("Unexpected vfx button label: " + vfxBtn.getMessage().getString());
        }

        // Toggle virtual offhand, damage popups, range telegraphs, and job auras: ON -> OFF -> ON
        pressButton(offhandBtn);
        if (settings.showVirtualOffhand()) {
            throw new IllegalStateException("Expected showVirtualOffhand=false after first click");
        }
        pressButton(offhandBtn);
        if (!settings.showVirtualOffhand() || !"左手装備: ON".equals(offhandBtn.getMessage().getString())) {
            throw new IllegalStateException("Unexpected offhand toggle/label: " + offhandBtn.getMessage().getString());
        }

        pressButton(damageBtn);
        if (settings.showDamagePopups()) {
            throw new IllegalStateException("Expected showDamagePopups=false after first click");
        }
        pressButton(damageBtn);
        if (!settings.showDamagePopups() || !"ダメージ: ON".equals(damageBtn.getMessage().getString())) {
            throw new IllegalStateException("Unexpected damage toggle/label: " + damageBtn.getMessage().getString());
        }

        pressButton(telegraphBtn);
        if (settings.showRangeTelegraphs()) {
            throw new IllegalStateException("Expected showRangeTelegraphs=false after first click");
        }
        pressButton(telegraphBtn);
        if (!settings.showRangeTelegraphs() || !"範囲表示: ON".equals(telegraphBtn.getMessage().getString())) {
            throw new IllegalStateException("Unexpected telegraph toggle/label: " + telegraphBtn.getMessage().getString());
        }

        pressButton(auraBtn);
        if (settings.showJobAuras()) {
            throw new IllegalStateException("Expected showJobAuras=false after first click");
        }
        pressButton(auraBtn);
        if (!settings.showJobAuras() || !"職オーラ: ON".equals(auraBtn.getMessage().getString())) {
            throw new IllegalStateException("Unexpected aura toggle/label: " + auraBtn.getMessage().getString());
        }

        pressButton(reticleBtn);
        if (settings.showReticleHud()) {
            throw new IllegalStateException("Expected showReticleHud=false after first click");
        }
        pressButton(reticleBtn);
        if (!settings.showReticleHud() || !"照準HUD: ON".equals(reticleBtn.getMessage().getString())) {
            throw new IllegalStateException("Unexpected reticle HUD toggle/label: " + reticleBtn.getMessage().getString());
        }

        // Verify persistence in combat.properties
        if (client.gameDirectory != null) {
            Path propsPath =
                    client.gameDirectory.toPath().resolve("config/fugu-companion/combat.properties");
            if (!Files.exists(propsPath)) {
                throw new IllegalStateException("combat.properties missing at " + propsPath);
            }
            String rawProps = Files.readString(propsPath, StandardCharsets.UTF_8);
            if (!rawProps.contains("vfxDensity=CLEAN")
                    || !rawProps.contains("showVirtualOffhand=true")
                    || !rawProps.contains("showDamagePopups=true")
                    || !rawProps.contains("showRangeTelegraphs=true")
                    || !rawProps.contains("showJobAuras=true")
                    || !rawProps.contains("showReticleHud=true")) {
                throw new IllegalStateException("combat.properties did not persist all B-241 Phase B/C settings");
            }
        }

        if (!chatSettledForShot) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            return;
        }
        chatSettledForShot = false;
        captureScreenshot(client, "01-combat-menu-phase-b.png");
        recordPass(
                "combat_menu_phase_b",
                "verified 6 B-241 buttons bounds/non-overlap, toggling, and combat.properties persistence",
                now);

        pressButton(hudLayoutBtn);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.HUD_LAYOUT_OPEN_WAIT;
    }

    private void tickHudLayoutOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen layoutScreen)) {
            subTicks++;
            if (subTicks == 8) {
                client.gui.setScreen(new CombatHudLayoutScreen(null));
            }
            if (subTicks > 25) {
                throw new IllegalStateException(
                        "CombatHudLayoutScreen did not open: " + client.gui.screen());
            }
            return;
        }
        for (HudPart part : HudPart.values()) {
            if (findHudPartButton(layoutScreen, part) == null) {
                throw new IllegalStateException("CombatHudLayoutScreen missing button for part: " + part);
            }
        }
        Button targetBtn = findHudPartButton(layoutScreen, HudPart.TARGET_BAR);
        if (targetBtn == null) {
            throw new IllegalStateException("TARGET_BAR button not found");
        }
        pressButton(targetBtn);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.HUD_LAYOUT_TARGET_VERIFY;
    }

    private void tickHudLayoutTargetVerify(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen layoutScreen)) {
            throw new IllegalStateException("Expected CombatHudLayoutScreen to stay open");
        }
        if (layoutScreen.selectedPart() != HudPart.TARGET_BAR) {
            throw new IllegalStateException("Expected TARGET_BAR selected, got: " + layoutScreen.selectedPart());
        }
        ScreenRect targetRect = layoutScreen.partRect(HudPart.TARGET_BAR);
        if (targetRect == null || targetRect.width() <= 0 || targetRect.height() <= 0) {
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException("TARGET_BAR preview rect missing: " + targetRect);
            }
            return;
        }
        for (AbstractWidget widget : Screens.getWidgets(layoutScreen)) {
            if (!widget.visible) {
                continue;
            }
            if (rectsOverlap(
                    targetRect.x(),
                    targetRect.y(),
                    targetRect.width(),
                    targetRect.height(),
                    widget.getX(),
                    widget.getY(),
                    widget.getWidth(),
                    widget.getHeight())) {
                throw new IllegalStateException(
                        "TARGET_BAR preview overlapped toolbar widget: "
                                + widget.getMessage().getString()
                                + " targetRect="
                                + targetRect);
            }
        }
        if (!chatSettledForShot) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            return;
        }
        chatSettledForShot = false;
        captureScreenshot(client, "02-hud-layout-target-bar.png");
        recordPass(
                "hud_layout_target_bar",
                "8 parts verified; TARGET_BAR selected and unobscured by toolbar (rect=" + targetRect + ")",
                now);

        layoutScreen.onClose();
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
        }
        CombatClientSettings.get().resetAllHudLayouts();
        positionStanceShowcase(client);
        walkingKeyHeld = false;
        assassinWalkConfirmTicks = 0;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.ASSASSIN_WALK_TEST;
    }

    private void tickAssassinWalkTest(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setVfxDensity(VfxDensity.CLEAN);
        settings.setShowJobAuras(true);
        settings.setShoulderDistance(CombatClientSettings.MAX_SHOULDER_DISTANCE);
        settings.setShoulderHeight(CombatClientSettings.MIN_SHOULDER_HEIGHT);
        settings.setShoulderOffset(0.55);
        settings.setShoulderSide(CombatClientSettings.ShoulderSide.LEFT);
        client.options.fov().set(90);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        player.setYRot(0.0f);
        player.setYHeadRot(0.0f);
        player.setXRot(32.0f);
        if (!walkingKeyHeld) {
            client.options.keyUp.setDown(true);
            client.options.keyRight.setDown(true);
            walkingKeyHeld = true;
            assassinWalkConfirmTicks = 0;
            subTicks = 0;
            clearVanillaToasts(client);
            clearClientChat(client);
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks++;
        float walkSpeed = player.walkAnimation.speed();
        ActorRenderPose pose = CombatMotionRuntime.get().lastLocalRenderPose();
        JobVisualRenderState jv = CombatMotionRuntime.get().lastLocalJobVisualState();
        long ambientCount = CombatMotionRuntime.get().ambientParticlesSubmitted();
        boolean walkingReady =
                subTicks >= 16
                        && walkSpeed > 0.25f
                        && pose != null
                        && pose.legBlendWeight() < 0.85f
                        && jv != null
                        && jv.combatVisualActive()
                        && jv.virtualOffhandActive()
                        && "assassin".equals(jv.jobId())
                        && ambientCount > 0L;
        if (walkingReady) {
            assassinWalkConfirmTicks++;
            if (assassinWalkConfirmTicks >= 2) {
                observedWalkSpeed = walkSpeed;
                observedLegBlendWeight = pose.legBlendWeight();
                captureScreenshot(client, "03-stance-assassin-aura-walk.png");
                restoreShot03Camera(client);
                recordPass(
                        "stance_assassin_aura_walk",
                        String.format(
                                Locale.ROOT,
                                "walkSpeed=%.3f legBlend=%.3f ambient=%d virtualOffhandActive=true",
                                observedWalkSpeed,
                                observedLegBlendWeight,
                                ambientCount),
                        now);
                releaseMovementKeys(client);
                resetTransitionFlags();
                phase = Phase.STANCE_MAGE_SETUP;
            }
            return;
        }
        assassinWalkConfirmTicks = 0;
        if (subTicks > 45) {
            releaseMovementKeys(client);
            restoreShot03Camera(client);
            throw new IllegalStateException(
                    "Assassin walking legs/aura check failed (walkSpeed="
                            + walkSpeed
                            + ", legBlend="
                            + (pose == null ? -1f : pose.legBlendWeight())
                            + ", ambient="
                            + ambientCount
                            + ", jv="
                            + jv
                            + ")");
        }
    }

    private void tickStanceMageSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client, "mage", "minecraft:blaze_rod", Items.BLAZE_ROD, List.of())) {
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setVfxDensity(VfxDensity.CLEAN);
        settings.setShowJobAuras(true);
        positionStanceShowcase(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.STANCE_MAGE_WAIT;
    }

    private void tickStanceMageWait(Minecraft client, long now) {
        client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        LocalPlayer player = client.player;
        // Sweep yaw across a few ticks to exercise OffhandSpringState spring inertia
        if (subTicks < 10) {
            float yawSweep =
                    switch (subTicks) {
                        case 0, 1 -> 38.0f;
                        case 2, 3 -> 52.0f;
                        case 4, 5 -> -24.0f;
                        default -> 0.0f;
                    };
            player.setYRot(yawSweep);
            player.setYHeadRot(yawSweep);
            player.setXRot(8.0f);
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            subTicks++;
            return;
        }
        positionStanceShowcase(client);
        JobVisualRenderState jv = CombatMotionRuntime.get().lastLocalJobVisualState();
        boolean ok =
                jv != null
                        && jv.combatVisualActive()
                        && jv.virtualOffhandActive()
                        && "mage".equals(jv.jobId());
        if (!ok) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("Mage grimoire did not activate: jv=" + jv);
            }
            return;
        }
        if (!chatSettledForShot) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            return;
        }
        chatSettledForShot = false;
        captureScreenshot(client, "04-stance-mage-grimoire-spring.png");
        recordPass("stance_mage_grimoire_spring", "virtualOffhandActive=true with spring inertia", now);
        sentShieldCmd = false;
        subTicks = 0;
        phase = Phase.MAGE_SHIELD_WAIT;
    }

    private void tickMageShieldWait(Minecraft client, long now) {
        positionStanceShowcase(client);
        LocalPlayer player = client.player;
        if (!sentShieldCmd) {
            sendCommand(client, "item replace entity " + user + " weapon.offhand with minecraft:shield");
            sentShieldCmd = true;
            chatSettledForShot = false;
            subTicks = 0;
            tickWait = 4;
            return;
        }
        JobVisualRenderState jv = CombatMotionRuntime.get().lastLocalJobVisualState();
        boolean hasShield = player.getOffhandItem().is(Items.SHIELD);
        boolean virtualSuppressed = jv != null && !jv.virtualOffhandActive();
        if (!hasShield || !virtualSuppressed) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            subTicks++;
            if (subTicks == 20 && !hasShield) {
                sendCommand(client, "item replace entity " + user + " weapon.offhand with minecraft:shield");
                chatSettledForShot = false;
            }
            if (subTicks > 45) {
                throw new IllegalStateException(
                        "Real shield priority failed (hasShield=" + hasShield + ", jv=" + jv + ")");
            }
            return;
        }
        if (!chatSettledForShot) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            return;
        }
        chatSettledForShot = false;
        captureScreenshot(client, "05-mage-real-offhand-shield.png");
        recordPass("mage_real_offhand_shield", "real shield suppressed virtualOffhandActive", now);
        sentClearOffhandCmd = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MAGE_FIRST_PERSON_CLEAR_WAIT;
    }

    private void tickMageFirstPersonClearWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (!sentClearOffhandCmd) {
            sendCommand(client, "item replace entity " + user + " weapon.offhand with minecraft:air");
            sentClearOffhandCmd = true;
            subTicks = 0;
            return;
        }
        if (!player.getOffhandItem().isEmpty()) {
            clearVanillaToasts(client);
            clearClientChat(client);
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to clear offhand shield before 1P peek");
            }
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        player.setYRot(0.0f);
        player.setYHeadRot(0.0f);
        player.setXRot(4.0f);
        clearVanillaToasts(client);
        clearClientChat(client);
        chatSettledForShot = false;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.MAGE_FIRST_PERSON_PEEK_WAIT;
    }

    private void tickMageFirstPersonPeekWait(Minecraft client, long now) {
        client.options.setCameraType(CameraType.FIRST_PERSON);
        long peekCount = CombatMotionRuntime.get().firstPersonOffhandPeekCount();
        if (peekCount <= 0L) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "First-person grimoire peek did not render (peekCount=" + peekCount + ")");
            }
            return;
        }
        if (!chatSettledForShot) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            return;
        }
        chatSettledForShot = false;
        captureScreenshot(client, "06-first-person-mage-peek.png");
        recordPass("first_person_mage_peek", "firstPersonOffhandPeekCount=" + peekCount, now);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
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
            if (subTicks == 20) {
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
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setVfxDensity(VfxDensity.CLEAN);
        settings.setShowDamagePopups(true);
        settings.setShowRangeTelegraphs(true);
        settings.setShowJobAuras(true);
        sendCommand(client, "elite souls 100");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WARRIOR_CLEAN_CAST;
    }

    private void tickWarriorCleanCast(Minecraft client) {
        aimAtDummy(client.player, 0.45);
        clearVanillaToasts(client);
        clearClientChat(client);
        chatSettledForShot = false;
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        sigBaseline = rt.signatureQuadsSubmitted();
        telBaseline = rt.telegraphQuadsSubmitted();
        hitBaseline = HitFeedbackRuntime.get().receivedCount();
        popupBaseline = HitFeedbackRuntime.get().renderedPopupCount();
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "warrior_cleave"));
        subTicks = 0;
        phase = Phase.WARRIOR_CLEAN_WAIT;
    }

    private void tickWarriorCleanWait(Minecraft client, long now) {
        aimAtDummy(client.player, 0.45);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        WorldVfxSample sample = localVfx(client);
        boolean midSwing =
                sample != null
                        && "warrior_cleave".equals(sample.clip().id())
                        && sample.currentFrame() >= 14.0
                        && sample.currentFrame() <= 34.0;
        boolean sigOk = rt.signatureQuadsSubmitted() > sigBaseline;
        boolean telOk = rt.telegraphQuadsSubmitted() > telBaseline;
        boolean hitOk = HitFeedbackRuntime.get().receivedCount() > hitBaseline;
        boolean popupOk = HitFeedbackRuntime.get().renderedPopupCount() > popupBaseline;
        boolean targetOk = snap.target().active();
        if (!midSwing || !sigOk || !telOk || !hitOk || !popupOk || !targetOk) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            subTicks++;
            if (subTicks == 20 && (sample == null || !"warrior_cleave".equals(sample.clip().id()))) {
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "warrior_cleave"));
                chatSettledForShot = false;
            }
            if (subTicks > 65) {
                throw new IllegalStateException(
                        "warrior_cleave Phase B check failed (clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ", frame="
                                + (sample == null ? -1.0 : sample.currentFrame())
                                + ", sigOk="
                                + sigOk
                                + ", telOk="
                                + telOk
                                + ", hitOk="
                                + hitOk
                                + ", popupOk="
                                + popupOk
                                + ", targetOk="
                                + targetOk
                                + ")");
            }
            return;
        }
        if (!chatSettledForShot) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            return;
        }
        chatSettledForShot = false;
        targetBarActiveObserved = true;
        captureScreenshot(client, "07-warrior-signature-telegraph-hit-clean.png");
        recordPass(
                "warrior_signature_telegraph_hit_clean",
                "signatureQuads>0 telegraphQuads>0 hitFeedback>0 popupsRendered>0 targetBarActive=true",
                now);
        subTicks = 0;
        phase = Phase.WARRIOR_COOLDOWN_WAIT;
    }

    private void tickWarriorCooldownWait(Minecraft client) {
        aimAtDummy(client.player, 0.45);
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        int cleaveSlot = requireSkillSlot(snap, "warrior_cleave");
        boolean clipDone = localVfx(client) == null;
        boolean slotReady = snap.slot(cleaveSlot).map(s -> s.ready() && s.cdMs() <= 0L).orElse(false);
        if (!clipDone || !slotReady) {
            subTicks++;
            if (subTicks > 150) {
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
        aimAtDummy(client.player, 0.45);
        clearVanillaToasts(client);
        clearClientChat(client);
        chatSettledForShot = false;
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "warrior_cleave"));
        subTicks = 0;
        phase = Phase.WARRIOR_FULL_WAIT;
    }

    private void tickWarriorFullWait(Minecraft client, long now) {
        aimAtDummy(client.player, 0.45);
        WorldVfxSample sample = localVfx(client);
        boolean ready =
                sample != null
                        && "warrior_cleave".equals(sample.clip().id())
                        && sample.currentFrame() >= 15.0
                        && sample.currentFrame() <= 26.0;
        if (!ready) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            subTicks++;
            if (subTicks == 20 && (sample == null || !"warrior_cleave".equals(sample.clip().id()))) {
                CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "warrior_cleave"));
                chatSettledForShot = false;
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
        if (!chatSettledForShot) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            return;
        }
        chatSettledForShot = false;
        captureScreenshot(client, "08-warrior-vfx-full.png");
        CombatClientSettings.get().setVfxDensity(VfxDensity.CLEAN);
        recordPass("warrior_vfx_full", "captured warrior_cleave CLEAN vs FULL", now);
        resetTransitionFlags();
        phase = Phase.PHASE_C_RETICLE_SETUP;
    }

    private void tickPhaseCReticleSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client,
                "warrior",
                "minecraft:netherite_axe",
                Items.NETHERITE_AXE,
                List.of())) {
            return;
        }
        LocalPlayer player = client.player;
        if (targetDummy == null || targetDummy.isRemoved()) {
            targetDummy = findNearestDummyEntity(client, player);
            if (targetDummy == null) {
                throw new IllegalStateException("Training dummy missing before Phase C reticle check");
            }
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setVfxDensity(VfxDensity.CLEAN);
        settings.setShowReticleHud(true);
        settings.setShowDamagePopups(true);
        client.options.setCameraType(CameraType.FIRST_PERSON);

        double dist = player.position().distanceTo(targetDummy.position());
        if (dist > 2.5 || dist < 1.6) {
            sendCommand(
                    client,
                    String.format(
                            Locale.ROOT,
                            "tp %s %.2f %.2f %.2f 0 0",
                            user,
                            targetDummy.getX(),
                            targetDummy.getY(),
                            targetDummy.getZ() - 2.4));
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Failed to position within 2.5m of training dummy (dist=" + dist + ")");
            }
            tickWait = 2;
            return;
        }
        if (localVfx(client) != null && subTicks < 40) {
            subTicks++;
            return;
        }
        aimAtDummy(player, 1.0);
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 1;
        phase = Phase.PHASE_C_RETICLE_HIT_WAIT;
    }

    private void tickPhaseCReticleHitWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Player or training dummy missing during Phase C hit test");
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        player.getInventory().setSelectedSlot(0);
        aimAtDummy(player, 1.0);
        if (subTicks <= 8) {
            clearVanillaToasts(client);
            clearClientChat(client);
        }
        if (subTicks == 0) {
            client.gameMode.attack(player, targetDummy);
            player.swing(InteractionHand.MAIN_HAND);
            subTicks = 1;
            return;
        }
        if (subTicks < 8) {
            subTicks++;
            return;
        }
        if (subTicks == 8) {
            hitBaseline = HitFeedbackRuntime.get().receivedCount();
            client.gameMode.attack(player, targetDummy);
            player.swing(InteractionHand.MAIN_HAND);
            subTicks = 9;
            return;
        }
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        boolean hitArrived = HitFeedbackRuntime.get().receivedCount() > hitBaseline;
        long comboRemain = CombatHudState.get().comboRemainMs(now);
        boolean comboActive = snap.comboIndex() >= 1 && comboRemain > 0L;
        if (!hitArrived || !comboActive) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Phase C combo/HIT_FEEDBACK did not arrive (hitArrived="
                                + hitArrived
                                + ", comboIndex="
                                + snap.comboIndex()
                                + ", comboRemain="
                                + comboRemain
                                + ")");
            }
            return;
        }
        ReticleMarkerView marker = HitFeedbackRuntime.get().snapshotReticleMarker(now);
        CameraImpactPulse impact =
                HitFeedbackRuntime.get().sampleCameraImpact(now, false, VfxDensity.CLEAN);
        CameraImpactPulse impactReduced =
                HitFeedbackRuntime.get().sampleCameraImpact(now, true, VfxDensity.CLEAN);
        List<HitFlashView> hitFlashes =
                HitFeedbackRuntime.get().snapshotHitFlashes(now, VfxDensity.CLEAN, false);
        if (marker == null) {
            throw new IllegalStateException("Phase C ReticleMarkerView was null on HIT_FEEDBACK tick");
        }
        reticleMarkerObserved = true;
        if (impact.cameraKickMeters() >= 0.0f
                || impact.fovDeltaDeg() >= 0.0f
                || !impactReduced.equals(CameraImpactPulse.ZERO)) {
            throw new IllegalStateException(
                    "Phase C CameraImpactPulse check failed: normal="
                            + impact
                            + ", reduceMotion="
                            + impactReduced);
        }
        cameraImpactObserved = true;
        if (hitFlashes.isEmpty()) {
            throw new IllegalStateException("Phase C HitFlashView list was empty on HIT_FEEDBACK tick");
        }
        hitFlashObserved = true;
        captureScreenshot(client, "11-phase-c-reticle-combo-hit.png");
        recordPass(
                "phase_c_reticle_combo_hit",
                String.format(
                        Locale.ROOT,
                        "comboIndex=%d reticleMarker=true hitFlashes=%d kick=%.3f fovDelta=%.2f",
                        snap.comboIndex(),
                        hitFlashes.size(),
                        impact.cameraKickMeters(),
                        impact.fovDeltaDeg()),
                now);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        resetTransitionFlags();
        if (b249AnimEnabled) {
            phase = Phase.ANIM_ASSASSIN_COMBO_SETUP;
        } else if (b241AnimEnabled) {
            phase = Phase.ANIM_WARRIOR_COMBO_SETUP;
        } else {
            sendCommand(client, "tp " + user + " 10000.5 150 10000.3 0 0");
            phase = Phase.MAGE_SIGNATURE_SETUP;
        }
    }

    private void tickMageSignatureSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client,
                "mage",
                "minecraft:blaze_rod",
                Items.BLAZE_ROD,
                List.of("mage_fireball"))) {
            return;
        }
        positionFacingDummy(client);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        CombatClientSettings.get().setVfxDensity(VfxDensity.CLEAN);
        sendCommand(client, "elite souls 100");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.MAGE_SIGNATURE_CAST;
    }

    private void tickMageSignatureCast(Minecraft client) {
        aimAtDummy(client.player);
        clearClientChat(client);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        sigBaseline = rt.signatureQuadsSubmitted();
        hitBaseline = HitFeedbackRuntime.get().receivedCount();
        popupBaseline = HitFeedbackRuntime.get().renderedPopupCount();
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_fireball"));
        subTicks = 0;
        phase = Phase.MAGE_SIGNATURE_WAIT;
    }

    private void tickMageSignatureWait(Minecraft client, long now) {
        aimAtDummy(client.player);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        WorldVfxSample sample = localVfx(client);
        boolean midCast =
                sample != null
                        && "mage_fireball".equals(sample.clip().id())
                        && sample.currentFrame() >= 12.0
                        && sample.currentFrame() <= 30.0;
        boolean sigOk = rt.signatureQuadsSubmitted() > sigBaseline;
        boolean hitOk = HitFeedbackRuntime.get().receivedCount() > hitBaseline;
        boolean popupOk = HitFeedbackRuntime.get().renderedPopupCount() > popupBaseline;
        boolean targetOk = snap.target().active();
        if (!midCast || !sigOk || !hitOk || !popupOk || !targetOk) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            subTicks++;
            if (subTicks == 20 && (sample == null || !"mage_fireball".equals(sample.clip().id()))) {
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_fireball"));
                chatSettledForShot = false;
            }
            if (subTicks > 65) {
                throw new IllegalStateException(
                        "mage_fireball signature/target check failed (clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ", frame="
                                + (sample == null ? -1.0 : sample.currentFrame())
                                + ", sigOk="
                                + sigOk
                                + ", hitOk="
                                + hitOk
                                + ", popupOk="
                                + popupOk
                                + ", targetOk="
                                + targetOk
                                + ")");
            }
            return;
        }
        if (!chatSettledForShot) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            return;
        }
        chatSettledForShot = false;
        targetBarActiveObserved = true;
        captureScreenshot(client, "09-mage-signature-vfx-target.png");
        recordPass("mage_signature_vfx_target", "mage_fireball orbiting crystals + target hit popup", now);
        resetTransitionFlags();
        sentDamageCmd = false;
        if (b241AnimEnabled) {
            phase = Phase.ANIM_MAGE_SETUP;
        } else {
            phase = Phase.PRIEST_SIGNATURE_SETUP;
        }
    }

    private void tickPriestSignatureSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client,
                "priest",
                "minecraft:mace",
                Items.MACE,
                List.of("priest_heal"))) {
            return;
        }
        positionFacingDummy(client);
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        CombatClientSettings.get().setVfxDensity(VfxDensity.CLEAN);
        sendCommand(client, "elite souls 100");
        sentDamageCmd = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.PRIEST_DAMAGE_WAIT;
    }

    private void tickPriestDamageWait(Minecraft client) {
        LocalPlayer player = client.player;
        aimAtDummy(player);
        if (player.getHealth() >= player.getMaxHealth() - 0.5f) {
            if (!sentDamageCmd) {
                sendCommand(client, "gamemode survival " + user);
                sendCommand(client, "effect clear " + user);
                sendCommand(client, "damage " + user + " 6 minecraft:generic");
                sentDamageCmd = true;
                subTicks = 0;
                return;
            }
            subTicks++;
            if (subTicks == 15) {
                sendCommand(client, "effect give " + user + " minecraft:instant_damage 1 0 true");
            }
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Player health did not drop before priest_heal (hp="
                                + player.getHealth()
                                + "/"
                                + player.getMaxHealth()
                                + ")");
            }
            return;
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.PRIEST_SIGNATURE_CAST;
    }

    private void tickPriestSignatureCast(Minecraft client) {
        aimAtDummy(client.player);
        clearClientChat(client);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        sigBaseline = rt.signatureQuadsSubmitted();
        hitBaseline = HitFeedbackRuntime.get().receivedCount();
        popupBaseline = HitFeedbackRuntime.get().renderedPopupCount();
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        CombatNetworking.triggerSkill(requireSkillSlot(snap, "priest_heal"));
        subTicks = 0;
        phase = Phase.PRIEST_SIGNATURE_WAIT;
    }

    private void tickPriestSignatureWait(Minecraft client, long now) {
        aimAtDummy(client.player);
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        WorldVfxSample sample = localVfx(client);
        boolean midCast =
                sample != null
                        && "priest_heal".equals(sample.clip().id())
                        && sample.currentFrame() >= 8.0
                        && sample.currentFrame() <= 28.0;
        boolean sigOk = rt.signatureQuadsSubmitted() > sigBaseline;
        boolean hitOk = HitFeedbackRuntime.get().receivedCount() > hitBaseline;
        boolean popupOk = HitFeedbackRuntime.get().renderedPopupCount() > popupBaseline;
        if (!midCast || !sigOk || !hitOk || !popupOk) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            subTicks++;
            if (subTicks == 20 && (sample == null || !"priest_heal".equals(sample.clip().id()))) {
                sendCommand(client, "elite souls 100");
                CombatNetworking.triggerSkill(requireSkillSlot(snap, "priest_heal"));
                chatSettledForShot = false;
            }
            if (subTicks > 65) {
                throw new IllegalStateException(
                        "priest_heal signature/heal popup check failed (clip="
                                + (sample == null ? "null" : sample.clip().id())
                                + ", frame="
                                + (sample == null ? -1.0 : sample.currentFrame())
                                + ", sigOk="
                                + sigOk
                                + ", hitOk="
                                + hitOk
                                + ", popupOk="
                                + popupOk
                                + ")");
            }
            return;
        }
        if (!chatSettledForShot) {
            clearVanillaToasts(client);
            clearClientChat(client);
            chatSettledForShot = true;
            return;
        }
        chatSettledForShot = false;
        captureScreenshot(client, "10-priest-signature-heal.png");
        recordPass("priest_signature_heal", "priest_heal cathedral sunbeams + green +heal popup", now);
        if (b241AnimEnabled) {
            resetTransitionFlags();
            sentDamageCmd = false;
            phase = Phase.ANIM_PRIEST_SETUP;
        } else {
            sentModeToggle = false;
            sentCleanupCmd = false;
            subTicks = 0;
            phase = Phase.CLEANUP_LIFE_AND_DUMMY;
        }
    }

    private void tickAnimWarriorComboSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client,
                "warrior",
                "minecraft:netherite_axe",
                Items.NETHERITE_AXE,
                List.of("warrior_cleave"))) {
            return;
        }
        if (!prepareAnimPositionAndSkillReady(
                client, "anim-warrior-combo", "warrior_cleave", 2.30, 0.85)) {
            return;
        }
        animFrameIdx = 0;
        subTicks = 0;
        tickWait = 0;
        clearVanillaToasts(client);
        clearClientChat(client);
        phase = Phase.ANIM_WARRIOR_COMBO_CAPTURE;
    }

    private void tickAnimWarriorComboCapture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Player or dummy missing during anim-warrior-combo");
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        player.getInventory().setSelectedSlot(0);
        aimAtDummy(player, 0.85);
        clearVanillaToasts(client);
        clearClientChat(client);
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        int f = animFrameIdx;
        if (f == 4 || f == 13 || f == 22) {
            client.gameMode.attack(player, targetDummy);
            player.swing(InteractionHand.MAIN_HAND);
        } else if (f == 32) {
            CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
            CombatNetworking.triggerSkill(requireSkillSlot(snap, "warrior_cleave"));
        }
        captureAnimFrame(client, "anim-warrior-combo", animFrameIdx++);
        if (animFrameIdx >= ANIM_WARRIOR_TOTAL_FRAMES) {
            recordPass(
                    "anim_warrior_combo",
                    "captured " + animFrameIdx + " frames of warrior 3-hit combo + warrior_cleave",
                    now);
            sendCommand(client, "tp " + user + " 10000.5 150 10000.3 0 0");
            resetTransitionFlags();
            phase = Phase.MAGE_SIGNATURE_SETUP;
        }
    }

    private void tickAnimMageSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client,
                "mage",
                "minecraft:blaze_rod",
                Items.BLAZE_ROD,
                List.of("mage_fireball"))) {
            return;
        }
        if (!prepareAnimPositionAndSkillReady(
                client, "anim-mage-grimoire", "mage_fireball", 3.0, 1.0)) {
            return;
        }
        animFrameIdx = 0;
        subTicks = 0;
        tickWait = 0;
        clearVanillaToasts(client);
        clearClientChat(client);
        phase = Phase.ANIM_MAGE_CAPTURE;
    }

    private void tickAnimMageCapture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || targetDummy == null || targetDummy.isRemoved()) {
            releaseMovementKeys(client);
            throw new IllegalStateException("Player or dummy missing during anim-mage-grimoire");
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        player.getInventory().setSelectedSlot(0);
        aimAtDummy(player);
        clearVanillaToasts(client);
        clearClientChat(client);
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            releaseMovementKeys(client);
            return;
        }
        int f = animFrameIdx;
        if (f >= 0 && f < 9) {
            if (client.options.keyRight != null) {
                client.options.keyRight.setDown(true);
            }
            if (client.options.keyLeft != null) {
                client.options.keyLeft.setDown(false);
            }
        } else if (f >= 9 && f < 18) {
            if (client.options.keyRight != null) {
                client.options.keyRight.setDown(false);
            }
            if (client.options.keyLeft != null) {
                client.options.keyLeft.setDown(true);
            }
        } else if (f == 18) {
            releaseMovementKeys(client);
            CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
            CombatNetworking.triggerSkill(requireSkillSlot(snap, "mage_fireball"));
        }
        captureAnimFrame(client, "anim-mage-grimoire", animFrameIdx++);
        if (animFrameIdx >= ANIM_MAGE_TOTAL_FRAMES) {
            releaseMovementKeys(client);
            recordPass(
                    "anim_mage_grimoire",
                    "captured " + animFrameIdx + " frames of mage strafe grimoire spring + mage_fireball",
                    now);
            resetTransitionFlags();
            sentDamageCmd = false;
            phase = Phase.PRIEST_SIGNATURE_SETUP;
        }
    }

    private void tickAnimPriestSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client,
                "priest",
                "minecraft:mace",
                Items.MACE,
                List.of("priest_heal"))) {
            return;
        }
        positionFacingDummy(client);
        applyAnimSettings(client);
        if (!sentAnimSoulsCmd) {
            sendCommand(client, "elite souls 100");
            sentAnimSoulsCmd = true;
        }
        if (!waitForSkillReady(client, "anim-priest-heal", "priest_heal")) {
            return;
        }
        LocalPlayer player = client.player;
        if (player.getHealth() >= player.getMaxHealth() - 0.5f) {
            if (!sentDamageCmd) {
                sendCommand(client, "gamemode survival " + user);
                sendCommand(client, "effect clear " + user);
                sendCommand(client, "damage " + user + " 4 minecraft:generic");
                sentDamageCmd = true;
                subTicks = 0;
                return;
            }
            subTicks++;
            if (subTicks == 15) {
                sendCommand(client, "effect give " + user + " minecraft:instant_damage 1 0 true");
            }
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Player health did not drop before anim-priest-heal (hp="
                                + player.getHealth()
                                + "/"
                                + player.getMaxHealth()
                                + ")");
            }
            return;
        }
        animFrameIdx = 0;
        subTicks = 0;
        tickWait = 0;
        clearVanillaToasts(client);
        clearClientChat(client);
        phase = Phase.ANIM_PRIEST_CAPTURE;
    }

    private void tickAnimPriestCapture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            throw new IllegalStateException("Player missing during anim-priest-heal");
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        player.getInventory().setSelectedSlot(0);
        aimAtDummy(player);
        clearVanillaToasts(client);
        clearClientChat(client);
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        int f = animFrameIdx;
        if (f == 5) {
            CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
            CombatNetworking.triggerSkill(requireSkillSlot(snap, "priest_heal"));
        }
        captureAnimFrame(client, "anim-priest-heal", animFrameIdx++);
        if (animFrameIdx >= ANIM_PRIEST_TOTAL_FRAMES) {
            recordPass(
                    "anim_priest_heal",
                    "captured " + animFrameIdx + " frames of priest holy stance + priest_heal",
                    now);
            subTicks = 0;
            phase = Phase.ANIM_FLUSH;
        }
    }

    private void tickAnimAssassinComboSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client, "assassin", "minecraft:diamond_sword", Items.DIAMOND_SWORD, List.of())) {
            return;
        }
        if (!prepareAnimPosition(client, "anim-assassin-combo", 2.30, 0.85)) {
            return;
        }
        if (!waitForB249AnimWarmup(client, "anim-assassin-combo", 0.85)) {
            return;
        }
        animFrameIdx = 0;
        subTicks = 0;
        tickWait = 0;
        clearVanillaToasts(client);
        clearClientChat(client);
        phase = Phase.ANIM_ASSASSIN_COMBO_CAPTURE;
    }

    private void tickAnimAssassinComboCapture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Player or dummy missing during anim-assassin-combo");
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        player.getInventory().setSelectedSlot(0);
        aimAtDummy(player, 0.85);
        clearVanillaToasts(client);
        clearClientChat(client);
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        int f = animFrameIdx;
        if (f == 16 || f == 25 || f == 34) {
            client.gameMode.attack(player, targetDummy);
            player.swing(InteractionHand.MAIN_HAND);
        }
        captureAnimFrame(client, "anim-assassin-combo", animFrameIdx++);
        if (animFrameIdx >= ANIM_ASSASSIN_TOTAL_FRAMES) {
            recordPass(
                    "anim_assassin_combo",
                    "captured "
                            + animFrameIdx
                            + " frames of assassin_basic_1/2/3 3-hit combo",
                    now);
            resetTransitionFlags();
            phase = Phase.ANIM_NECROMANCER_COMBO_SETUP;
        }
    }

    private void tickAnimNecromancerComboSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client,
                "necromancer",
                "minecraft:netherite_hoe",
                Items.NETHERITE_HOE,
                List.of())) {
            return;
        }
        if (!prepareAnimPosition(client, "anim-necromancer-combo", 2.30, 0.85)) {
            return;
        }
        if (!waitForB249AnimWarmup(client, "anim-necromancer-combo", 0.85)) {
            return;
        }
        animFrameIdx = 0;
        subTicks = 0;
        tickWait = 0;
        clearVanillaToasts(client);
        clearClientChat(client);
        phase = Phase.ANIM_NECROMANCER_COMBO_CAPTURE;
    }

    private void tickAnimNecromancerComboCapture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException(
                    "Player or dummy missing during anim-necromancer-combo");
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        player.getInventory().setSelectedSlot(0);
        aimAtDummy(player, 0.85);
        clearVanillaToasts(client);
        clearClientChat(client);
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        int f = animFrameIdx;
        if (f == 18 || f == 32 || f == 46) {
            client.gameMode.attack(player, targetDummy);
            player.swing(InteractionHand.MAIN_HAND);
        }
        captureAnimFrame(client, "anim-necromancer-combo", animFrameIdx++);
        if (animFrameIdx >= ANIM_NECROMANCER_TOTAL_FRAMES) {
            recordPass(
                    "anim_necromancer_combo",
                    "captured "
                            + animFrameIdx
                            + " frames of necromancer_basic_1/2/3 3-hit combo",
                    now);
            resetTransitionFlags();
            phase = Phase.ANIM_HUNTER_COMBO_SETUP;
        }
    }

    private void tickAnimHunterComboSetup(Minecraft client) {
        if (!ensureJobCombatAndWeapon(
                client, "hunter", "minecraft:diamond_sword", Items.DIAMOND_SWORD, List.of())) {
            return;
        }
        if (!prepareAnimPosition(client, "anim-hunter-combo", 2.30, 0.85)) {
            return;
        }
        if (!waitForB249AnimWarmup(client, "anim-hunter-combo", 0.85)) {
            return;
        }
        animFrameIdx = 0;
        subTicks = 0;
        tickWait = 0;
        clearVanillaToasts(client);
        clearClientChat(client);
        phase = Phase.ANIM_HUNTER_COMBO_CAPTURE;
    }

    private void tickAnimHunterComboCapture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Player or dummy missing during anim-hunter-combo");
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        player.getInventory().setSelectedSlot(0);
        aimAtDummy(player, 0.85);
        clearVanillaToasts(client);
        clearClientChat(client);
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        int f = animFrameIdx;
        if (f == 16 || f == 25 || f == 34) {
            client.gameMode.attack(player, targetDummy);
            player.swing(InteractionHand.MAIN_HAND);
        }
        captureAnimFrame(client, "anim-hunter-combo", animFrameIdx++);
        if (animFrameIdx >= ANIM_HUNTER_TOTAL_FRAMES) {
            recordPass(
                    "anim_hunter_combo",
                    "captured "
                            + animFrameIdx
                            + " frames of hunter_basic_1/2/3 3-hit combo",
                    now);
            subTicks = 0;
            phase = Phase.ANIM_FLUSH;
        }
    }

    private boolean waitForB249AnimWarmup(
            Minecraft client, String clipName, double aimYOffset) {
        LocalPlayer player = client.player;
        if (player == null || targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException(
                    "Player or dummy missing during warmup before " + clipName);
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        player.getInventory().setSelectedSlot(0);
        aimAtDummy(player, aimYOffset);
        clearVanillaToasts(client);
        clearClientChat(client);
        animWarmupTicks++;
        long now = System.currentTimeMillis();
        boolean vfxClear = localVfx(client) == null;
        boolean flashesClear =
                HitFeedbackRuntime.get()
                        .snapshotHitFlashes(now, VfxDensity.CLEAN, false)
                        .isEmpty();
        boolean popupsClear = HitFeedbackRuntime.get().snapshotPopups(now).isEmpty();
        boolean reticleClear = HitFeedbackRuntime.get().snapshotReticleMarker(now) == null;
        if (animWarmupTicks >= B249_ANIM_WARMUP_MIN_TICKS
                && vfxClear
                && flashesClear
                && popupsClear
                && reticleClear) {
            animWarmupTicks = 0;
            client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
            player.getInventory().setSelectedSlot(0);
            aimAtDummy(player, aimYOffset);
            clearVanillaToasts(client);
            clearClientChat(client);
            return true;
        }
        if (animWarmupTicks > B249_ANIM_WARMUP_MAX_TICKS) {
            throw new IllegalStateException(
                    "B249 warmup residue remained before "
                            + clipName
                            + " (ticks="
                            + animWarmupTicks
                            + ", vfxClear="
                            + vfxClear
                            + ", flashesClear="
                            + flashesClear
                            + ", popupsClear="
                            + popupsClear
                            + ", reticleClear="
                            + reticleClear
                            + ")");
        }
        return false;
    }

    private void tickAnimFlush() {
        if (pendingAnimWrites.get() > 0) {
            subTicks++;
            if (subTicks > 500) {
                throw new IllegalStateException(
                        "Timed out flushing B-241 animation frames, remaining="
                                + pendingAnimWrites.get());
            }
            return;
        }
        shutdownAnimWriter();
        sentModeToggle = false;
        sentCleanupCmd = false;
        subTicks = 0;
        phase = Phase.CLEANUP_LIFE_AND_DUMMY;
    }

    private static void applyAnimSettings(Minecraft client) {
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setVfxDensity(VfxDensity.CLEAN);
        settings.setShowReticleHud(true);
        settings.setShowRangeTelegraphs(true);
        settings.setShowDamagePopups(true);
        settings.setShowJobAuras(true);
    }

    private boolean prepareAnimPositionAndSkillReady(
            Minecraft client,
            String clipName,
            String skillId,
            double zOffset,
            double aimYOffset) {
        if (!prepareAnimPosition(client, clipName, zOffset, aimYOffset)) {
            return false;
        }
        return waitForSkillReady(client, clipName, skillId);
    }

    private boolean prepareAnimPosition(
            Minecraft client, String clipName, double zOffset, double aimYOffset) {
        LocalPlayer player = client.player;
        if (targetDummy == null || targetDummy.isRemoved()) {
            targetDummy = findNearestDummyEntity(client, player);
            if (targetDummy == null) {
                throw new IllegalStateException("Training dummy missing before " + clipName);
            }
        }
        applyAnimSettings(client);
        if (!sentAnimSoulsCmd) {
            sendCommand(client, "elite souls 100");
            sentAnimSoulsCmd = true;
        }
        double targetX = targetDummy.getX();
        double targetY = targetDummy.getY();
        double targetZ = targetDummy.getZ() - zOffset;
        double dx = player.getX() - targetX;
        double dz = player.getZ() - targetZ;
        if (dx * dx + dz * dz > 0.04) {
            if (!sentAnimTpCmd) {
                sendCommand(
                        client,
                        String.format(
                                Locale.ROOT,
                                "tp %s %.2f %.2f %.2f 0 0",
                                user,
                                targetX,
                                targetY,
                                targetZ));
                sentAnimTpCmd = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to teleport before " + clipName);
            }
            return false;
        }
        aimAtDummy(player, aimYOffset);
        return true;
    }

    private boolean waitForSkillReady(Minecraft client, String clipName, String skillId) {
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        int skillSlot = requireSkillSlot(snap, skillId);
        boolean clipDone = localVfx(client) == null;
        boolean slotReady = snap.slot(skillSlot).map(s -> s.ready() && s.cdMs() <= 0L).orElse(false);
        if (!clipDone || !slotReady) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "elite souls 100");
            }
            if (subTicks > 150) {
                throw new IllegalStateException(
                        skillId
                                + " not ready for "
                                + clipName
                                + " (clipDone="
                                + clipDone
                                + ", slotReady="
                                + slotReady
                                + ")");
            }
            return false;
        }
        return true;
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
        settings.setShowDamagePopups(true);
        settings.setShowRangeTelegraphs(true);
        settings.setShowJobAuras(true);
        settings.setShowReticleHud(true);
        settings.setCdReadyAudio(true);
        settings.setPeerVfxDimming(true);
        settings.resetAllHudLayouts();
        releaseMovementKeys(client);
        restoreShot03Camera(client);
        if (client.options != null) {
            client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        }
        CombatMotionRuntime rt = CombatMotionRuntime.get();
        if (!CombatStudioController.get().engine().library().lastErrors().isEmpty()) {
            throw new IllegalStateException(
                    "MotionTimelineLibrary errors: "
                            + CombatStudioController.get().engine().library().lastErrors());
        }
        if (rt.signatureQuadsSubmitted() <= 0L
                || rt.telegraphQuadsSubmitted() <= 0L
                || rt.ambientParticlesSubmitted() <= 0L
                || rt.drawTransitionCount() <= 0L
                || rt.hitFeedbackCount() <= 0L
                || HitFeedbackRuntime.get().renderedPopupCount() <= 0L
                || rt.firstPersonOffhandPeekCount() <= 0L
                || !targetBarActiveObserved
                || !reticleMarkerObserved
                || !cameraImpactObserved
                || !hitFlashObserved) {
            throw new IllegalStateException(
                    "Phase B/C diagnostics incomplete: sig="
                            + rt.signatureQuadsSubmitted()
                            + ", tel="
                            + rt.telegraphQuadsSubmitted()
                            + ", ambient="
                            + rt.ambientParticlesSubmitted()
                            + ", draw="
                            + rt.drawTransitionCount()
                            + ", hitFeedback="
                            + rt.hitFeedbackCount()
                            + ", popups="
                            + HitFeedbackRuntime.get().renderedPopupCount()
                            + ", fpPeek="
                            + rt.firstPersonOffhandPeekCount()
                            + ", targetBar="
                            + targetBarActiveObserved
                            + ", reticleMarker="
                            + reticleMarkerObserved
                            + ", cameraImpact="
                            + cameraImpactObserved
                            + ", hitFlash="
                            + hitFlashObserved);
        }
        shutdownAnimWriter();
        recordPass("cleanup", "restored hunter, life mode, Phase B/C defaults, and HUD layouts", now);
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
        sentDamageCmd = false;
        sentAnimSoulsCmd = false;
        sentAnimTpCmd = false;
        chatSettledForShot = false;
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

    private static Button findHudPartButton(CombatHudLayoutScreen screen, HudPart part) {
        String full = part.displayName();
        String compact =
                switch (part) {
                    case JUKEBOX_HUD -> "再生バー";
                    case SKILL_BAR -> "スキル";
                    case HINT_PANEL -> "ガイド";
                    case DUMMY_PANEL -> "DPS";
                    case TARGET_BAR -> "標的HP";
                    case RAID_HUD -> "レイド";
                    case RAID_BANNER -> "ボス";
                    case PET_HUD -> "ペット";
                    case MINIMAP_HUD -> "ミニマップ";
                    case MAP_NAV_HUD -> "マップ案内";
                    case LIFE_HUD -> "生活HUD";
                };
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString();
                if (label.contains(full) || label.contains(compact)) {
                    return button;
                }
            }
        }
        return null;
    }

    private static void assertButtonsVisibleInsideBoundsAndNonOverlapping(
            Screen screen, List<Button> buttons) {
        for (int i = 0; i < buttons.size(); i++) {
            Button a = buttons.get(i);
            if (!a.visible || !a.active) {
                throw new IllegalStateException("Button not visible/active: " + a.getMessage().getString());
            }
            if (a.getX() < 0
                    || a.getY() < 0
                    || a.getX() + a.getWidth() > screen.width
                    || a.getY() + a.getHeight() > screen.height) {
                throw new IllegalStateException(
                        "Button out of screen bounds: "
                                + a.getMessage().getString()
                                + " bounds=["
                                + a.getX()
                                + ","
                                + a.getY()
                                + ","
                                + a.getWidth()
                                + ","
                                + a.getHeight()
                                + "] screen="
                                + screen.width
                                + "x"
                                + screen.height);
            }
            for (int j = i + 1; j < buttons.size(); j++) {
                Button b = buttons.get(j);
                if (rectsOverlap(
                        a.getX(),
                        a.getY(),
                        a.getWidth(),
                        a.getHeight(),
                        b.getX(),
                        b.getY(),
                        b.getWidth(),
                        b.getHeight())) {
                    throw new IllegalStateException(
                            "Buttons overlap: "
                                    + a.getMessage().getString()
                                    + " and "
                                    + b.getMessage().getString());
                }
            }
        }
    }

    private static boolean rectsOverlap(
            int ax, int ay, int aw, int ah, int bx, int by, int bw, int bh) {
        return ax < bx + bw && bx < ax + aw && ay < by + bh && by < ay + ah;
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
        aimAtDummy(player, 1.0);
    }

    private void aimAtDummy(LocalPlayer player, double targetYOffset) {
        if (player == null || targetDummy == null) {
            return;
        }
        aimAt(
                player,
                new Vec3(
                        targetDummy.getX(),
                        targetDummy.getY() + targetYOffset,
                        targetDummy.getZ()));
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
        if (client == null || client.options == null) {
            return;
        }
        if (client.options.keyUp != null) {
            client.options.keyUp.setDown(false);
        }
        if (client.options.keyDown != null) {
            client.options.keyDown.setDown(false);
        }
        if (client.options.keyLeft != null) {
            client.options.keyLeft.setDown(false);
        }
        if (client.options.keyRight != null) {
            client.options.keyRight.setDown(false);
        }
    }

    private static void restoreShot03Camera(Minecraft client) {
        if (client != null && client.options != null && client.options.fov() != null) {
            client.options.fov().set(70);
        }
        CombatClientSettings s = CombatClientSettings.get();
        s.setShoulderDistance(CombatClientSettings.DEFAULT_SHOULDER_DISTANCE);
        s.setShoulderHeight(CombatClientSettings.DEFAULT_SHOULDER_HEIGHT);
        s.setShoulderOffset(CombatClientSettings.DEFAULT_SHOULDER_OFFSET);
        s.setShoulderSide(CombatClientSettings.ShoulderSide.RIGHT);
    }

    private void failAndStop(Minecraft client, Throwable t) {
        shutdownAnimWriter();
        releaseMovementKeys(client);
        restoreShot03Camera(client);
        if (client != null && client.options != null) {
            client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        }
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

    private static boolean isB241AnimEnabled() {
        return Boolean.getBoolean("fugu.bot.b241Anim")
                || "1".equals(System.getenv("FUGU_BOT_B241_ANIM"));
    }

    private static boolean isB249AnimEnabled() {
        return Boolean.getBoolean("fugu.bot.b249Anim")
                || "1".equals(System.getenv("FUGU_BOT_B249_ANIM"));
    }

    private ExecutorService ensureAnimWriter() {
        if (animWriter == null || animWriter.isShutdown()) {
            animWriter =
                    Executors.newSingleThreadExecutor(
                            r -> {
                                Thread t = new Thread(r, "fugu-b241-anim-writer");
                                t.setDaemon(true);
                                return t;
                            });
        }
        return animWriter;
    }

    private void shutdownAnimWriter() {
        if (animWriter != null) {
            animWriter.shutdown();
            animWriter = null;
        }
    }

    private void captureAnimFrame(Minecraft client, String clipDir, int frameIndex) {
        Path outPath =
                resolveOutDir(client)
                        .resolve(clipDir)
                        .resolve(String.format(Locale.ROOT, "frame-%03d.png", frameIndex));
        ExecutorService writer = ensureAnimWriter();
        pendingAnimWrites.incrementAndGet();
        try {
            Screenshot.takeScreenshot(
                    client.gameRenderer.mainRenderTarget(),
                    img -> {
                        try {
                            writer.execute(
                                    () -> {
                                        try (NativeImage nativeImage = img) {
                                            Files.createDirectories(outPath.getParent());
                                            nativeImage.writeToFile(outPath);
                                        } catch (Throwable t) {
                                            screenshotError.compareAndSet(null, t);
                                        } finally {
                                            pendingAnimWrites.decrementAndGet();
                                        }
                                    });
                        } catch (Throwable submitErr) {
                            try {
                                img.close();
                            } catch (Throwable ignored) {
                            }
                            pendingAnimWrites.decrementAndGet();
                            screenshotError.compareAndSet(null, submitErr);
                        }
                    });
        } catch (Throwable takeErr) {
            pendingAnimWrites.decrementAndGet();
            screenshotError.compareAndSet(null, takeErr);
        }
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
        HitFeedbackRuntime hitRt = HitFeedbackRuntime.get();
        StringBuilder sb = new StringBuilder(3072);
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
        sb.append("    \"signatureQuadsSubmitted\": ").append(rt.signatureQuadsSubmitted()).append(",\n");
        sb.append("    \"telegraphQuadsSubmitted\": ").append(rt.telegraphQuadsSubmitted()).append(",\n");
        sb.append("    \"ambientParticlesSubmitted\": ").append(rt.ambientParticlesSubmitted()).append(",\n");
        sb.append("    \"drawTransitionCount\": ").append(rt.drawTransitionCount()).append(",\n");
        sb.append("    \"hitFeedbackCount\": ").append(rt.hitFeedbackCount()).append(",\n");
        sb.append("    \"hitPopupsRendered\": ").append(hitRt.renderedPopupCount()).append(",\n");
        sb.append("    \"firstPersonOffhandPeekCount\": ").append(rt.firstPersonOffhandPeekCount()).append(",\n");
        sb.append("    \"targetBarActiveObserved\": ").append(targetBarActiveObserved).append(",\n");
        sb.append("    \"reticleMarkerObserved\": ").append(reticleMarkerObserved).append(",\n");
        sb.append("    \"cameraImpactObserved\": ").append(cameraImpactObserved).append(",\n");
        sb.append("    \"hitFlashObserved\": ").append(hitFlashObserved).append(",\n");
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
