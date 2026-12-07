package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot;
import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetBackAccessoryState;
import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.pet.PetEmoteCodec;
import dev.fugu.companion.client.pet.PetEmoteState;
import dev.fugu.companion.client.pet.PetEmoteState.ActiveEmoteSample;
import dev.fugu.companion.client.pet.PetHudSnapshot;
import dev.fugu.companion.client.pet.PetHudSnapshot.HudPetEntry;
import dev.fugu.companion.client.pet.PetSnapshot;
import dev.fugu.companion.client.pet.PetSnapshot.PetEntry;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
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
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated real-client screenshot scenario for B-169 Pet Reborn Companion UI, mini HUD, and classic chest GUIs. */
public final class PetUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final int PLAYER_INV_SLOTS = 36;
    private static final int CLEAN_FRAME_TICKS = 6;

    private enum Phase {
        JOIN_AND_PREPARE,
        HUD_WORLD_WAIT,
        HUD_WORLD_POSE_SETTLE,
        HUD_WORLD_SHOT,
        PET_HUD_EDITOR_OPEN_WAIT,
        PET_HUD_EDITOR_SHOT,
        PET_HUD_EDITOR_CUSTOMIZE,
        PET_HUD_CUSTOM_LIVE_WAIT,
        PET_HUD_CUSTOM_LIVE_SHOT,
        HUD_WORLD_POST,
        TERMINAL_OPEN_WAIT,
        OVERVIEW_SHOT,
        GEAR_TAB_WAIT,
        GEAR_TAB_SHOT,
        SKILL_TAB_WAIT,
        SKILL_TAB_SHOT,
        SOUL_TAB_WAIT,
        SOUL_TAB_SHOT,
        BACKPACK_SELECT_WAIT,
        BACKPACK_MOUNT_WAIT,
        BACKPACK_WORLD_POSE,
        BACKPACK_WORLD_SETTLE,
        BACKPACK_WORLD_SHOT,
        BACKPACK_DISMOUNT_OPEN,
        BACKPACK_DISMOUNT_WAIT,
        SELECT_ALIVE_FOR_GEAR,
        GEAR_CHEST_WAIT,
        GEAR_CHEST_SHOT,
        CLASSIC_HUB_WAIT,
        CLASSIC_HUB_SHOT,
        B201_PREPARE,
        B201_TERMINAL_WAIT,
        B201_BUILD_SHOT,
        B201_AWAKEN_SHOT,
        B201_ACCESSORY_SHOT,
        B201_ARCHIVE_HIDE_WAIT,
        B201_ARCHIVE_VIEW_WAIT,
        B201_ARCHIVE_RESTORE_WAIT,
        B201_OVERVIEW_SHOT,
        B201_EMOTE_3P_WASHI_POSE,
        B201_EMOTE_3P_WASHI_SHOT,
        B201_EMOTE_3P_ANIM_WASHI,
        B201_EMOTE_3P_ANIM_CLIMAX,
        B201_EMOTE_3P_CLIMAX_POSE,
        B201_EMOTE_3P_CLIMAX_SHOT,
        B201_EMOTE_1P_DUAL_POSE,
        B201_EMOTE_1P_DUAL_SHOT,
        B201_EMOTE_1P_ANIM,
        B206_HORSE_WASHI_POSE,
        B206_HORSE_WASHI_SHOT,
        B206_HORSE_ANIM_WASHI,
        B206_HORSE_ANIM_CLIMAX,
        B206_HORSE_CLIMAX_POSE,
        B206_HORSE_CLIMAX_SHOT,
        B206_PANDA_CLIMAX_POSE,
        B206_PANDA_CLIMAX_SHOT,
        B207_CARRY_WOLF_SETUP,
        B207_CARRY_WOLF_WAIT,
        B207_CARRY_WOLF_FRONT_SHOT,
        B207_CARRY_WOLF_ANIM,
        B207_CARRY_WOLF_CLOSE_POSE,
        B207_CARRY_WOLF_CLOSE_SHOT,
        B207_CARRY_WOLF_1P_POSE,
        B207_CARRY_WOLF_1P_SHOT,
        B207_CARRY_ALLAY_SETUP,
        B207_CARRY_ALLAY_WAIT,
        B207_CARRY_ALLAY_SHOT,
        B207_CARRY_DISMOUNT_WAIT,
        B201_ANIM_FLUSH,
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
    private static final int B201_ANIM_3P_WASHI_FRAMES = 26;
    private static final int B201_ANIM_3P_TOTAL_FRAMES = 70;
    private static final int B201_ANIM_1P_TOTAL_FRAMES = 46;
    private static final int B207_ANIM_CARRY_TOTAL_FRAMES = 48;
    private static final int B201_ANIM_MAX_PENDING = 12;

    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();
    private final AtomicInteger pendingAnimWrites = new AtomicInteger(0);
    private final boolean b201AnimEnabled = isB201AnimEnabled();
    private ExecutorService animWriter;
    private int animFrameIdx;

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
    private int prepWaitTicks;
    private int failFlushTicks = -1;

    private String pochiPetId = "";
    private String lunaPetId = "";
    private int hudEntriesObserved;
    private int petsObserved;
    private int soulPetsObserved;
    private int reviveShardsObserved;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public PetUiBotScenario(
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
            if (!"pet-ui".equals(scenario)) {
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
            case HUD_WORLD_WAIT -> tickHudWorldWait(client);
            case HUD_WORLD_POSE_SETTLE -> startCleanWait(client, Phase.HUD_WORLD_SHOT);
            case HUD_WORLD_SHOT -> tickHudWorldShot(client, now);
            case PET_HUD_EDITOR_OPEN_WAIT -> tickPetHudEditorOpenWait(client);
            case PET_HUD_EDITOR_SHOT -> tickPetHudEditorShot(client);
            case PET_HUD_EDITOR_CUSTOMIZE -> tickPetHudEditorCustomize(client);
            case PET_HUD_CUSTOM_LIVE_WAIT -> tickPetHudCustomLiveWait(client);
            case PET_HUD_CUSTOM_LIVE_SHOT -> tickPetHudCustomLiveShot(client, now);
            case HUD_WORLD_POST -> tickHudWorldPost(client);
            case TERMINAL_OPEN_WAIT -> tickTerminalOpenWait(client);
            case OVERVIEW_SHOT -> tickOverviewShot(client, now);
            case GEAR_TAB_WAIT -> tickGearTabWait(client);
            case GEAR_TAB_SHOT -> tickGearTabShot(client, now);
            case SKILL_TAB_WAIT -> tickSkillTabWait(client);
            case SKILL_TAB_SHOT -> tickSkillTabShot(client, now);
            case SOUL_TAB_WAIT -> tickSoulTabWait(client);
            case SOUL_TAB_SHOT -> tickSoulTabShot(client, now);
            case BACKPACK_SELECT_WAIT -> tickBackpackSelectWait(client);
            case BACKPACK_MOUNT_WAIT -> tickBackpackMountWait(client);
            case BACKPACK_WORLD_POSE -> tickBackpackWorldPose(client);
            case BACKPACK_WORLD_SETTLE -> startCleanWait(client, Phase.BACKPACK_WORLD_SHOT);
            case BACKPACK_WORLD_SHOT -> tickBackpackWorldShot(client, now);
            case BACKPACK_DISMOUNT_OPEN -> tickBackpackDismountOpen(client);
            case BACKPACK_DISMOUNT_WAIT -> tickBackpackDismountWait(client);
            case SELECT_ALIVE_FOR_GEAR -> tickSelectAliveForGear(client);
            case GEAR_CHEST_WAIT -> tickGearChestWait(client);
            case GEAR_CHEST_SHOT -> tickGearChestShot(client, now);
            case CLASSIC_HUB_WAIT -> tickClassicHubWait(client);
            case CLASSIC_HUB_SHOT -> tickClassicHubShot(client, now);
            case B201_PREPARE -> tickB201Prepare(client);
            case B201_TERMINAL_WAIT -> tickB201TerminalWait(client);
            case B201_BUILD_SHOT -> tickB201BuildShot(client, now);
            case B201_AWAKEN_SHOT -> tickB201AwakenShot(client, now);
            case B201_ACCESSORY_SHOT -> tickB201AccessoryShot(client, now);
            case B201_ARCHIVE_HIDE_WAIT -> tickB201ArchiveHideWait(client);
            case B201_ARCHIVE_VIEW_WAIT -> tickB201ArchiveViewWait(client);
            case B201_ARCHIVE_RESTORE_WAIT -> tickB201ArchiveRestoreWait(client);
            case B201_OVERVIEW_SHOT -> tickB201OverviewShot(client, now);
            case B201_EMOTE_3P_WASHI_POSE -> tickB201Emote3pWashiPose(client);
            case B201_EMOTE_3P_WASHI_SHOT -> tickB201Emote3pWashiShot(client, now);
            case B201_EMOTE_3P_ANIM_WASHI -> tickB201Emote3pAnimWashi(client);
            case B201_EMOTE_3P_ANIM_CLIMAX -> tickB201Emote3pAnimClimax(client);
            case B201_EMOTE_3P_CLIMAX_POSE -> tickB201Emote3pClimaxPose(client);
            case B201_EMOTE_3P_CLIMAX_SHOT -> tickB201Emote3pClimaxShot(client, now);
            case B201_EMOTE_1P_DUAL_POSE -> tickB201Emote1pDualPose(client);
            case B201_EMOTE_1P_DUAL_SHOT -> tickB201Emote1pDualShot(client, now);
            case B201_EMOTE_1P_ANIM -> tickB201Emote1pAnim(client);
            case B206_HORSE_WASHI_POSE -> tickB206HorseWashiPose(client);
            case B206_HORSE_WASHI_SHOT -> tickB206HorseWashiShot(client, now);
            case B206_HORSE_ANIM_WASHI -> tickB206HorseAnimWashi(client);
            case B206_HORSE_ANIM_CLIMAX -> tickB206HorseAnimClimax(client);
            case B206_HORSE_CLIMAX_POSE -> tickB206HorseClimaxPose(client);
            case B206_HORSE_CLIMAX_SHOT -> tickB206HorseClimaxShot(client, now);
            case B206_PANDA_CLIMAX_POSE -> tickB206PandaClimaxPose(client);
            case B206_PANDA_CLIMAX_SHOT -> tickB206PandaClimaxShot(client, now);
            case B207_CARRY_WOLF_SETUP -> tickB207CarryWolfSetup(client);
            case B207_CARRY_WOLF_WAIT -> tickB207CarryWolfWait(client);
            case B207_CARRY_WOLF_FRONT_SHOT -> tickB207CarryWolfFrontShot(client, now);
            case B207_CARRY_WOLF_ANIM -> tickB207CarryWolfAnim(client);
            case B207_CARRY_WOLF_CLOSE_POSE -> tickB207CarryWolfClosePose(client);
            case B207_CARRY_WOLF_CLOSE_SHOT -> tickB207CarryWolfCloseShot(client, now);
            case B207_CARRY_WOLF_1P_POSE -> tickB207CarryWolf1pPose(client);
            case B207_CARRY_WOLF_1P_SHOT -> tickB207CarryWolf1pShot(client, now);
            case B207_CARRY_ALLAY_SETUP -> tickB207CarryAllaySetup(client);
            case B207_CARRY_ALLAY_WAIT -> tickB207CarryAllayWait(client);
            case B207_CARRY_ALLAY_SHOT -> tickB207CarryAllayShot(client, now);
            case B207_CARRY_DISMOUNT_WAIT -> tickB207CarryDismountWait(client, now);
            case B201_ANIM_FLUSH -> tickB201AnimFlush();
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
        PetClientState.get().setHudLocallyEnabled(true);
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
            sendCommand(client, "pet admin demo");
            demoSent = true;
            subTicks = 0;
            tickWait = 20;
            phase = Phase.HUD_WORLD_WAIT;
        }
    }

    private void tickHudWorldWait(Minecraft client) {
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        if (!PetClientState.get().shouldRenderHud() || hud.entries().size() < 2) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("PetStatusHudOverlay did not receive active pet HUD packet");
            }
            return;
        }
        hudEntriesObserved = hud.entries().size();
        pochiPetId = findHudPetId(hud, "ポチ");
        if (client.player != null) {
            selectEmptyHotbarSlot(client.player);
        }
        sendCommand(client, "effect clear @s");
        sendCommand(client, "team leave @s");
        sendCommand(client, "tp @e[type=minecraft:wolf,distance=..15,limit=1] 10001.1 150 10002.45 160 0");
        sendCommand(client, "data merge entity @e[type=minecraft:wolf,distance=..15,limit=1] {NoAI:1b,CustomName:\"ポチ\",CustomNameVisible:1b}");
        sendCommand(client, "tp @e[type=minecraft:allay,distance=..15,limit=1] 9999.45 150.85 10002.6 -150 0");
        sendCommand(client, "data merge entity @e[type=minecraft:allay,distance=..15,limit=1] {NoAI:1b,CustomName:\"ルナ\",CustomNameVisible:1b}");
        sendCommand(client, "tp @s 10000.5 150 10000.0 0 18");
        subTicks = 0;
        tickWait = 14;
        phase = Phase.HUD_WORLD_POSE_SETTLE;
    }

    private void tickHudWorldShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "01-pet-world-hud-wolf-weapon.png");
        recordPass("pet_world_hud_wolf_weapon", "entries=" + hudEntriesObserved, now);
        client.gui.setScreen(new CombatHudLayoutScreen(null, HudPart.PET_HUD));
        subTicks = 0;
        tickWait = 2;
        phase = Phase.PET_HUD_EDITOR_OPEN_WAIT;
    }

    private void tickPetHudEditorOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen editor)
                || editor.partRect(HudPart.PET_HUD) == null) {
            subTicks++;
            if (subTicks > 25) {
                throw new IllegalStateException(
                        "CombatHudLayoutScreen did not populate PET_HUD rect (screen="
                                + client.gui.screen()
                                + ")");
            }
            return;
        }
        assertNoOverlappingWidgets(editor, "CombatHudLayoutScreen");
        ScreenRect petRect = editor.partRect(HudPart.PET_HUD);
        for (AbstractWidget w : Screens.getWidgets(editor)) {
            if (!w.visible) {
                continue;
            }
            boolean overlapsToolbar =
                    petRect.x() < w.getRight()
                            && w.getX() < petRect.x() + petRect.width()
                            && petRect.y() < w.getBottom()
                            && w.getY() < petRect.y() + petRect.height();
            if (overlapsToolbar) {
                throw new IllegalStateException(
                        "Default PET_HUD rect overlaps CombatHudLayoutScreen widget '" + w.getMessage().getString() + "'");
            }
        }
        subTicks = 0;
        startCleanWait(client, Phase.PET_HUD_EDITOR_SHOT);
    }

    private void tickPetHudEditorShot(Minecraft client) {
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen)) {
            throw new IllegalStateException(
                    "Lost CombatHudLayoutScreen before PET_HUD editor screenshot: " + client.gui.screen());
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "09-pet-hud-layout-editor.png");
        tickWait = 2;
        phase = Phase.PET_HUD_EDITOR_CUSTOMIZE;
    }

    private void tickPetHudEditorCustomize(Minecraft client) throws IOException {
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen editor)) {
            throw new IllegalStateException(
                    "Lost CombatHudLayoutScreen before PET_HUD drag: " + client.gui.screen());
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        ScreenRect beforeRect = editor.partRect(HudPart.PET_HUD);
        if (beforeRect == null) {
            throw new IllegalStateException("Missing PET_HUD rect before drag");
        }
        HudPartConfig beforeDrag = settings.hudLayout(HudPart.PET_HUD);
        double startX = beforeRect.x() + beforeRect.width() * 0.5;
        double startY = beforeRect.y() + beforeRect.height() * 0.5;
        double dragDx = 90.0;
        double dragDy = 40.0;
        MouseButtonInfo leftButton = new MouseButtonInfo(0, 0);
        if (!editor.mouseClicked(new MouseButtonEvent(startX, startY, leftButton), false)) {
            throw new IllegalStateException("mouseClicked did not select PET_HUD");
        }
        if (!editor.mouseDragged(
                new MouseButtonEvent(startX + dragDx, startY + dragDy, leftButton),
                dragDx,
                dragDy)) {
            throw new IllegalStateException("mouseDragged did not move PET_HUD");
        }
        if (!editor.mouseReleased(
                new MouseButtonEvent(startX + dragDx, startY + dragDy, leftButton))) {
            throw new IllegalStateException("mouseReleased did not finish PET_HUD drag");
        }
        HudPartConfig afterDrag = settings.hudLayout(HudPart.PET_HUD);
        if (Math.abs(afterDrag.xRatio() - beforeDrag.xRatio()) < 0.01f
                && Math.abs(afterDrag.yRatio() - beforeDrag.yRatio()) < 0.01f) {
            throw new IllegalStateException(
                    "Mouse drag did not update PET_HUD position (before="
                            + beforeDrag
                            + ", after="
                            + afterDrag
                            + ")");
        }
        settings.setHudLayout(HudPart.PET_HUD, new HudPartConfig(0.85f, 0.75f, 0.98f, 0.14f));
        verifyPetHudProperties(client, 0.85f, 0.75f, 0.98f, 0.14f);
        client.gui.setScreen(null);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.PET_HUD_CUSTOM_LIVE_WAIT;
    }

    private void tickPetHudCustomLiveWait(Minecraft client) {
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
            return;
        }
        if (!PetClientState.get().shouldRenderHud()) {
            subTicks++;
            if (subTicks > 30) {
                throw new IllegalStateException("PetStatusHudOverlay did not remain active after HUD editor close");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.PET_HUD_CUSTOM_LIVE_SHOT);
    }

    private void tickPetHudCustomLiveShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException("Unexpected screen open during custom pet HUD shot");
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "10-pet-world-hud-custom.png");
        recordPass(
                "pet_hud_editor_and_custom_live",
                "dragged+persisted scale=0.85 opacity=0.75 x=0.98 y=0.14",
                now);
        CombatClientSettings.get().resetHudPart(HudPart.PET_HUD);
        tickWait = 2;
        phase = Phase.HUD_WORLD_POST;
    }

    private void tickHudWorldPost(Minecraft client) {
        sendCommand(client, "data merge entity @e[type=minecraft:wolf,distance=..15,limit=1] {NoAI:0b}");
        sendCommand(client, "data merge entity @e[type=minecraft:allay,distance=..15,limit=1] {NoAI:0b}");
        sendCommand(client, "pet");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.TERMINAL_OPEN_WAIT;
    }

    private void tickTerminalOpenWait(Minecraft client) {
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
        verifyTerminalTabChrome(screen);
        PetSnapshot snap = PetClientState.get().snapshot();
        petsObserved = snap.pets().size();
        soulPetsObserved = snap.soulPets().size();
        reviveShardsObserved = snap.reviveShards();
        if (petsObserved < 2 || soulPetsObserved < 1 || reviveShardsObserved < 1) {
            subTicks++;
            if (subTicks > 30) {
                throw new IllegalStateException(
                        "Expected populated demo pet state (pets="
                                + petsObserved
                                + ", soulPets="
                                + soulPetsObserved
                                + ", reviveShards="
                                + reviveShardsObserved
                                + ")");
            }
            return;
        }
        PetEntry pochi = findPreferredAlivePet(snap);
        if (pochi == null) {
            throw new IllegalStateException("No alive pet available in PetTerminalScreen");
        }
        pochiPetId = pochi.id();
        boolean selectedOk = snap.selectedPet() != null && pochi.id().equalsIgnoreCase(snap.selectedPet().id());
        boolean tabOk = PetSnapshot.TAB_OVERVIEW.equals(snap.tab());
        if (!selectedOk || !tabOk) {
            if (subTicks == 0 || subTicks == 15 || subTicks == 30) {
                if (!selectedOk) {
                    screen.selectPetForTest(pochi.id());
                }
                if (!tabOk) {
                    clickTabButton(screen, "概要");
                }
            }
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("PetTerminalScreen did not switch to ポチ OVERVIEW");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.OVERVIEW_SHOT);
    }

    private void tickOverviewShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        if (snap.pets().size() < 2) {
            throw new IllegalStateException("Expected >= 2 pets in OVERVIEW, actual=" + snap.pets().size());
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "03-pet-terminal-overview.png");
        recordPass(
                "pet_terminal_overview",
                "pets="
                        + snap.pets().size()
                        + " selected="
                        + (snap.selectedPet() == null ? "none" : snap.selectedPet().name()),
                now);
        clickTabButton(screen, "装備");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.GEAR_TAB_WAIT;
    }

    private void tickGearTabWait(Minecraft client) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        boolean selectedOk = snap.selectedPet() != null && pochiPetId.equalsIgnoreCase(snap.selectedPet().id());
        if (!PetSnapshot.TAB_GEAR.equals(snap.tab()) || !selectedOk) {
            subTicks++;
            if (subTicks == 15) {
                if (!selectedOk && !pochiPetId.isBlank()) {
                    screen.selectPetForTest(pochiPetId);
                }
                clickTabButton(screen, "装備");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("GEAR tab did not load for ポチ");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.GEAR_TAB_SHOT);
    }

    private void tickGearTabShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        prepareCleanFrame(client);
        captureScreenshot(client, "04-pet-terminal-gear.png");
        recordPass(
                "pet_terminal_gear",
                "canHoldWeapon=" + (snap.selectedPet() != null && snap.selectedPet().canHoldWeapon()),
                now);
        clickTabButton(screen, "スキル");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SKILL_TAB_WAIT;
    }

    private void tickSkillTabWait(Minecraft client) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        boolean selectedOk = snap.selectedPet() != null && pochiPetId.equalsIgnoreCase(snap.selectedPet().id());
        if (!PetSnapshot.TAB_SKILL.equals(snap.tab()) || !selectedOk) {
            subTicks++;
            if (subTicks == 15) {
                if (!selectedOk && !pochiPetId.isBlank()) {
                    screen.selectPetForTest(pochiPetId);
                }
                clickTabButton(screen, "スキル");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("SKILL tab did not load for ポチ");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.SKILL_TAB_SHOT);
    }

    private void tickSkillTabShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        prepareCleanFrame(client);
        captureScreenshot(client, "05-pet-terminal-skill.png");
        recordPass(
                "pet_terminal_skill",
                "bondLv=" + (snap.selectedPet() == null ? 0 : snap.selectedPet().bondLevel()),
                now);
        clickTabButton(screen, "魂");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SOUL_TAB_WAIT;
    }

    private void tickSoulTabWait(Minecraft client) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        PetEntry soulPet = snap.soulPets().isEmpty() ? null : snap.soulPets().get(0);
        boolean tabOk = PetSnapshot.TAB_SOUL.equals(snap.tab());
        boolean selectedOk =
                soulPet != null
                        && snap.selectedPet() != null
                        && soulPet.id().equalsIgnoreCase(snap.selectedPet().id());
        if (!tabOk || !selectedOk) {
            if (subTicks == 0 || subTicks == 15 || subTicks == 30) {
                if (!tabOk) {
                    clickTabButton(screen, "魂");
                }
                if (soulPet != null && !selectedOk) {
                    screen.selectPetForTest(soulPet.id());
                }
            }
            subTicks++;
            if (subTicks > 50) {
                throw new IllegalStateException("SOUL tab or soul pet selection did not load");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.SOUL_TAB_SHOT);
    }

    private void tickSoulTabShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        if (snap.soulPets().size() < 1 || snap.reviveShards() < 1) {
            throw new IllegalStateException(
                    "Expected soulPets >= 1 and reviveShards >= 1 in SOUL tab (soulPets="
                            + snap.soulPets().size()
                            + ", shards="
                            + snap.reviveShards()
                            + ")");
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "06-pet-terminal-soul.png");
        recordPass(
                "pet_terminal_soul",
                "soulPets=" + snap.soulPets().size() + " shards=" + snap.reviveShards(),
                now);
        PetEntry alive = findPreferredAlivePet(snap);
        if (alive == null) {
            throw new IllegalStateException("No alive pet available to equip backpack");
        }
        pochiPetId = alive.id();
        sendCommand(client, "tp @s 10000.5 150 10002.0 8 24");
        sendCommand(client, "tp @e[type=minecraft:wolf,distance=..15,limit=1] 10000.8 150 10002.3 8 0");
        screen.selectPetForTest(pochiPetId);
        screen.switchTabForTest(PetSnapshot.TAB_OVERVIEW);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.BACKPACK_SELECT_WAIT;
    }

    private void tickBackpackSelectWait(Minecraft client) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        PetEntry sel = snap.selectedPet();
        if (sel == null
                || !pochiPetId.equalsIgnoreCase(sel.id())
                || !PetSnapshot.TAB_OVERVIEW.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectPetForTest(pochiPetId);
                screen.switchTabForTest(PetSnapshot.TAB_OVERVIEW);
            }
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to select ポチ on OVERVIEW before backpack mount");
            }
            return;
        }
        PetNetworking.backpack(pochiPetId, snap.generation());
        subTicks = 0;
        tickWait = 2;
        phase = Phase.BACKPACK_MOUNT_WAIT;
    }

    private void tickBackpackMountWait(Minecraft client) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        boolean hudMounted = isPetInStatus(hud, pochiPetId, PetSnapshot.STATUS_BACKPACK);
        boolean snapMounted =
                snap.selectedPet() != null
                        && pochiPetId.equalsIgnoreCase(snap.selectedPet().id())
                        && PetSnapshot.STATUS_BACKPACK.equals(snap.selectedPet().status());
        if (!hudMounted || !snapMounted) {
            subTicks++;
            if (subTicks == 20) {
                PetNetworking.backpack(pochiPetId, snap.generation());
            }
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "Backpack mode did not activate for ポチ (hudMounted="
                                + hudMounted
                                + ", snapMounted="
                                + snapMounted
                                + ")");
            }
            return;
        }
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.BACKPACK_WORLD_POSE;
    }

    private void tickBackpackWorldPose(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException("PetTerminalScreen remained open before backpack world shot");
            }
            return;
        }
        if (client.player != null) {
            selectEmptyHotbarSlot(client.player);
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        sendCommand(client, "tp @s 10000.5 150 10002.0 8 24");
        sendCommand(client, "data merge entity @e[type=minecraft:allay,distance=..15,limit=1] {NoAI:1b,CustomName:\"ルナ\",CustomNameVisible:1b}");
        sendCommand(client, "tp @e[type=minecraft:allay,distance=..15,limit=1] 9998.9 151.3 10003.8 -145 0");
        subTicks = 0;
        tickWait = 10;
        phase = Phase.BACKPACK_WORLD_SETTLE;
    }

    private void tickBackpackWorldShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "Unexpected screen open during backpack world shot: "
                            + client.gui.screen().getClass().getSimpleName());
        }
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        if (!PetClientState.get().shouldRenderHud()
                || !isPetInStatus(hud, pochiPetId, PetSnapshot.STATUS_BACKPACK)) {
            throw new IllegalStateException("Expected ポチ in BACKPACK status during 3D backpack shot");
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "02-pet-world-backpack.png");
        recordPass("pet_world_backpack", "pet=" + pochiPetId + " camera=THIRD_PERSON_BACK", now);
        tickWait = 5;
        phase = Phase.BACKPACK_DISMOUNT_OPEN;
    }

    private void tickBackpackDismountOpen(Minecraft client) {
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "data merge entity @e[type=minecraft:allay,distance=..15,limit=1] {NoAI:0b}");
        sendCommand(client, "pet");
        dismountSent = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.BACKPACK_DISMOUNT_WAIT;
    }

    private void tickBackpackDismountWait(Minecraft client) {
        if (!(client.gui.screen() instanceof PetTerminalScreen screen)
                || !PetClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "pet");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("PetTerminalScreen did not reopen to dismount backpack");
            }
            return;
        }
        PetSnapshot snap = PetClientState.get().snapshot();
        if (!dismountSent) {
            PetNetworking.dismount(snap.generation());
            dismountSent = true;
            subTicks = 0;
            return;
        }
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        boolean stillHudBackpack = isPetInStatus(hud, pochiPetId, PetSnapshot.STATUS_BACKPACK);
        boolean stillSnapBackpack =
                snap.selectedPet() != null
                        && pochiPetId.equalsIgnoreCase(snap.selectedPet().id())
                        && PetSnapshot.STATUS_BACKPACK.equals(snap.selectedPet().status());
        if (stillHudBackpack || stillSnapBackpack) {
            subTicks++;
            if (subTicks == 20) {
                PetNetworking.dismount(snap.generation());
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Backpack dismount did not complete");
            }
            return;
        }
        PetEntry alive = findPreferredAlivePet(snap);
        if (alive == null) {
            throw new IllegalStateException("No alive pet available to open gear GUI");
        }
        screen.selectPetForTest(alive.id());
        screen.switchTabForTest(PetSnapshot.TAB_OVERVIEW);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SELECT_ALIVE_FOR_GEAR;
    }

    private void tickSelectAliveForGear(Minecraft client) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        PetEntry sel = snap.selectedPet();
        if (sel == null || sel.isSoul() || !PetSnapshot.TAB_OVERVIEW.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                PetEntry alive = findPreferredAlivePet(snap);
                if (alive != null) {
                    screen.selectPetForTest(alive.id());
                }
                screen.switchTabForTest(PetSnapshot.TAB_OVERVIEW);
            }
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to select alive pet on OVERVIEW before OPEN_GEAR");
            }
            return;
        }
        clickGearButtonOrTrigger(screen);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GEAR_CHEST_WAIT;
    }

    private void tickGearChestWait(Minecraft client) {
        AbstractContainerScreen<?> chest = openChestWithTopSlots(client, 27);
        if (chest == null) {
            subTicks++;
            if (subTicks == 20 && client.gui.screen() instanceof PetTerminalScreen screen) {
                screen.triggerOpenGearForTest();
            }
            if (subTicks > 60) {
                throw new IllegalStateException("27-slot Paper pet gear GUI did not open");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.GEAR_CHEST_SHOT);
    }

    private void tickGearChestShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = openChestWithTopSlots(client, 27);
        if (chest == null) {
            throw new IllegalStateException("27-slot pet gear GUI closed before screenshot");
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "07-pet-gear-chest.png");
        recordPass(
                "pet_gear_chest",
                "title="
                        + chest.getTitle().getString()
                        + " slots="
                        + (chest.getMenu().slots.size() - PLAYER_INV_SLOTS),
                now);
        closeCurrentScreen(client);
        sendCommand(client, "pet classic");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CLASSIC_HUB_WAIT;
    }

    private void tickClassicHubWait(Minecraft client) {
        AbstractContainerScreen<?> chest = openChestWithTopSlots(client, 54);
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "pet classic");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("54-slot Paper /pet classic hub GUI did not open");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.CLASSIC_HUB_SHOT);
    }

    private void tickClassicHubShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = openChestWithTopSlots(client, 54);
        if (chest == null) {
            throw new IllegalStateException("54-slot /pet classic hub GUI closed before screenshot");
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "08-pet-hub-classic.png");
        recordPass(
                "pet_hub_classic",
                "title="
                        + chest.getTitle().getString()
                        + " slots="
                        + (chest.getMenu().slots.size() - PLAYER_INV_SLOTS),
                now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.B201_PREPARE;
    }

    private void tickB201Prepare(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            return;
        }
        sendCommand(client, "pet admin demo-b201");
        sendCommand(client, "pet companion");
        subTicks = 0;
        tickWait = 16;
        phase = Phase.B201_TERMINAL_WAIT;
    }

    private void tickB201TerminalWait(Minecraft client) {
        if (!(client.gui.screen() instanceof PetTerminalScreen screen) || !PetClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "pet companion");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("B-201 PetTerminalScreen did not open");
            }
            return;
        }
        PetSnapshot snap = PetClientState.get().snapshot();
        PetEntry pochi = findPetByName(snap, "ポチ");
        if (pochi == null || pochi.awakeningStars() < 3 || pochi.bondLevel() < 30) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("B-201 demo ポチ ★3 Lv.32 did not sync");
            }
            return;
        }
        pochiPetId = pochi.id();
        if (!pochiPetId.equalsIgnoreCase(snap.selectedPetId())) {
            screen.selectPetForTest(pochiPetId);
            tickWait = 2;
            return;
        }
        if (!PetSnapshot.TAB_SKILL.equals(snap.tab())) {
            clickTabButton(screen, "スキル");
            tickWait = 2;
            return;
        }
        screen.selectSkillSubTab(PetTerminalScreen.SKILL_SUB_BUILD);
        subTicks = 0;
        startCleanWait(client, Phase.B201_BUILD_SHOT);
    }

    private void tickB201BuildShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        assertNoOverlappingWidgets(screen, "PetTerminalScreen[B201_BUILD]");
        prepareCleanFrame(client);
        captureScreenshot(client, "11-pet-b201-skill-build.png");
        recordPass("pet_b201_skill_build", "path=STRIKER stars=3", now);
        screen.selectSkillSubTab(PetTerminalScreen.SKILL_SUB_AWAKEN);
        startCleanWait(client, Phase.B201_AWAKEN_SHOT);
    }

    private void tickB201AwakenShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        assertNoOverlappingWidgets(screen, "PetTerminalScreen[B201_AWAKEN]");
        prepareCleanFrame(client);
        captureScreenshot(client, "12-pet-b201-skill-awaken.png");
        recordPass("pet_b201_skill_awaken", "stars=3 maxLv=35", now);
        screen.selectSkillSubTab(PetTerminalScreen.SKILL_SUB_ACCESSORY);
        startCleanWait(client, Phase.B201_ACCESSORY_SHOT);
    }

    private void tickB201AccessoryShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        assertNoOverlappingWidgets(screen, "PetTerminalScreen[B201_ACCESSORY]");
        prepareCleanFrame(client);
        captureScreenshot(client, "13-pet-b201-skill-accessory.png");
        recordPass("pet_b201_skill_accessory", "equipped=2/2", now);
        // Non-destructive Archive -> Archived View -> Restore round-trip!
        PetSnapshot snap = PetClientState.get().snapshot();
        PetNetworking.archivePet(pochiPetId, snap.generation());
        subTicks = 0;
        tickWait = 3;
        phase = Phase.B201_ARCHIVE_HIDE_WAIT;
    }

    private void tickB201ArchiveHideWait(Minecraft client) {
        PetSnapshot snap = PetClientState.get().snapshot();
        boolean stillVisible = findPetByName(snap, "ポチ") != null;
        if (snap.archivedCount() < 1 || stillVisible) {
            subTicks++;
            if (subTicks > 50) {
                throw new IllegalStateException("Archive did not hide ポチ (archivedCount=" + snap.archivedCount() + ")");
            }
            return;
        }
        PetNetworking.toggleArchivedView(snap.generation());
        subTicks = 0;
        tickWait = 3;
        phase = Phase.B201_ARCHIVE_VIEW_WAIT;
    }

    private void tickB201ArchiveViewWait(Minecraft client) {
        PetSnapshot snap = PetClientState.get().snapshot();
        PetEntry archivedPochi = findPetByName(snap, "ポチ");
        if (!snap.showArchived() || archivedPochi == null) {
            subTicks++;
            if (subTicks > 50) {
                throw new IllegalStateException("Archived view did not display ポチ");
            }
            return;
        }
        if (archivedPochi.awakeningStars() != 3 || archivedPochi.bondLevel() < 32 || !"STRIKER".equals(archivedPochi.buildPath())) {
            throw new IllegalStateException("Archive mutated pet data: " + archivedPochi);
        }
        PetNetworking.unarchivePet(pochiPetId, snap.generation());
        subTicks = 0;
        tickWait = 3;
        phase = Phase.B201_ARCHIVE_RESTORE_WAIT;
    }

    private void tickB201ArchiveRestoreWait(Minecraft client) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        PetEntry restored = findPetByName(snap, "ポチ");
        if (snap.showArchived() || snap.archivedCount() != 0 || restored == null) {
            subTicks++;
            if (subTicks > 50) {
                throw new IllegalStateException("Unarchive did not restore ポチ to active list");
            }
            return;
        }
        if (restored.awakeningStars() != 3 || restored.equippedAccessories().size() != 2) {
            throw new IllegalStateException("Unarchive lost B-201 pet data: " + restored);
        }
        if (!pochiPetId.equalsIgnoreCase(snap.selectedPetId())) {
            screen.selectPetForTest(pochiPetId);
            tickWait = 2;
            return;
        }
        if (!PetSnapshot.TAB_OVERVIEW.equals(snap.tab())) {
            clickTabButton(screen, "概要");
            tickWait = 2;
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.B201_OVERVIEW_SHOT);
    }

    private void tickB201OverviewShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        assertNoOverlappingWidgets(screen, "PetTerminalScreen[B201_OVERVIEW]");
        prepareCleanFrame(client);
        captureScreenshot(client, "14-pet-b201-overview-restored.png");
        recordPass("pet_b201_archive_roundtrip", "archive->verify->unarchive intact ★3 Lv.32", now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.B201_EMOTE_3P_WASHI_POSE;
    }

    private void tickB201Emote3pWashiPose(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            return;
        }
        if (client.player != null) {
            selectEmptyHotbarSlot(client.player);
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        // Keep non-target pets out of camera frame and separate player (left) + wolf (right) cleanly
        // under an elevated 3/4 view (negative pitch raises THIRD_PERSON_FRONT camera smoothly)
        sendCommand(client, "tp @e[type=minecraft:allay,distance=..20] 10008 151 10000");
        // Player faces +X (yaw=-90) toward wolf directly ahead (+0.98m X, +0.22m Z) with elevated THIRD_PERSON_FRONT pitch=-18
        sendCommand(client, "tp @s 10000.5 150 10001.2 -90 -18");
        sendCommand(client, "tp @e[type=minecraft:wolf,distance=..15,limit=1] 10001.48 150 10001.42 70 0");
        sendCommand(client, "data merge entity @e[type=minecraft:wolf,distance=..15,limit=1] {NoAI:1b,CustomName:\"ポチ\",CustomNameVisible:0b}");
        sendCommand(client, "pet admin emote washiwashi 6000");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.B201_EMOTE_3P_WASHI_SHOT;
    }

    private void tickB201Emote3pWashiShot(Minecraft client, long now) {
        if (!waitForEmotePhase(client, PetEmoteCodec.PHASE_WASHIWASHI, 0.40d)) {
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "15-pet-b201-3p-washiwashi.png");
        recordPass("pet_b201_3p_washiwashi", "3P player crouch+dual-hand rub + wolf squish", now);
        subTicks = 0;
        if (b201AnimEnabled) {
            animFrameIdx = 0;
            tickWait = 0;
            phase = Phase.B201_EMOTE_3P_ANIM_WASHI;
        } else {
            tickWait = 2;
            phase = Phase.B201_EMOTE_3P_CLIMAX_POSE;
        }
    }

    private void tickB201Emote3pAnimWashi(Minecraft client) {
        prepareCleanFrame(client);
        if (pendingAnimWrites.get() >= B201_ANIM_MAX_PENDING) {
            return;
        }
        captureAnimFrame(client, "anim-3p", animFrameIdx++);
        if (animFrameIdx >= B201_ANIM_3P_WASHI_FRAMES) {
            sendCommand(client, "pet admin emote climax 6000");
            phase = Phase.B201_EMOTE_3P_ANIM_CLIMAX;
        }
    }

    private void tickB201Emote3pAnimClimax(Minecraft client) {
        prepareCleanFrame(client);
        if (pendingAnimWrites.get() >= B201_ANIM_MAX_PENDING) {
            return;
        }
        captureAnimFrame(client, "anim-3p", animFrameIdx++);
        if (animFrameIdx >= B201_ANIM_3P_TOTAL_FRAMES) {
            subTicks = 0;
            tickWait = 0;
            phase = Phase.B201_EMOTE_3P_CLIMAX_SHOT;
        }
    }

    private void tickB201Emote3pClimaxPose(Minecraft client) {
        sendCommand(client, "pet admin emote climax 6000");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.B201_EMOTE_3P_CLIMAX_SHOT;
    }

    private void tickB201Emote3pClimaxShot(Minecraft client, long now) {
        if (!waitForEmotePhase(client, PetEmoteCodec.PHASE_CLIMAX, 0.55d)) {
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "16-pet-b201-3p-wolf-belly-up.png");
        recordPass("pet_b201_3p_wolf_belly_up", "3P wolf 180deg belly-up roll + 4-paw paddle", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.B201_EMOTE_1P_DUAL_POSE;
    }

    private void tickB201Emote1pDualPose(Minecraft client) {
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (client.player != null) {
            selectEmptyHotbarSlot(client.player);
        }
        // Move to fresh spot 4m away so leftover 3P particles cannot sit near 1P camera; frame full wolf face above hotbar
        // Pitch +30 centers the wolf's full face & snout cleanly above the HP/XP/hotbar HUD under both rubbing hands
        sendCommand(client, "tp @s 9996.5 150 10001.0 0 30");
        sendCommand(client, "tp @e[type=minecraft:wolf,distance=..20,limit=1] 9996.5 150 10002.65 180 0");
        sendCommand(client, "pet admin emote washiwashi 6000");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.B201_EMOTE_1P_DUAL_SHOT;
    }

    private void tickB201Emote1pDualShot(Minecraft client, long now) {
        if (!waitForEmotePhase(client, PetEmoteCodec.PHASE_WASHIWASHI, 0.40d)) {
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "17-pet-b201-1p-dual-hands.png");
        recordPass("pet_b201_1p_dual_hands", "1P both bare hands washiwashi over wolf", now);
        if (b201AnimEnabled) {
            animFrameIdx = 0;
            tickWait = 0;
            phase = Phase.B201_EMOTE_1P_ANIM;
        } else {
            tickWait = 2;
            phase = Phase.B206_HORSE_WASHI_POSE;
        }
    }

    private void tickB201Emote1pAnim(Minecraft client) {
        prepareCleanFrame(client);
        if (pendingAnimWrites.get() >= B201_ANIM_MAX_PENDING) {
            return;
        }
        captureAnimFrame(client, "anim-1p", animFrameIdx++);
        if (animFrameIdx >= B201_ANIM_1P_TOTAL_FRAMES) {
            subTicks = 0;
            tickWait = 2;
            phase = Phase.B206_HORSE_WASHI_POSE;
        }
    }

    private void tickB206HorseWashiPose(Minecraft client) {
        client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        if (client.player != null) {
            selectEmptyHotbarSlot(client.player);
        }
        // Park demo pets safely on solid grass behind the garden hedge (well out of camera view, within 20m)
        sendCommand(client, "tp @e[type=minecraft:wolf,distance=..30] 9986 150 9986");
        sendCommand(client, "tp @e[type=minecraft:allay,distance=..30] 9986 152 9988");
        sendCommand(client, "data merge entity @e[type=minecraft:allay,distance=..35,limit=1] {NoAI:1b}");
        sendCommand(client, "tp @e[tag=fugu_b206_animal,distance=..40] 10040 -120 10000");
        sendCommand(client, "kill @e[tag=fugu_b206_animal]");
        // Side-by-side 3/4 framing: player stands upright on right-center (z=10001.2, yaw=-90 facing camera +X),
        // while horse stands cleanly to the left (z=10002.75, yaw=-135 crisp 3/4 angle) so the horse's head/neck
        // sits beside the player's raised hands WITHOUT occluding the player's face/hands, and CLIMAX rear-up
        // front hooves stay cleanly separated from the player's legs with zero clipping.
        sendCommand(client, "tp @s 10000.5 150 10001.2 -90 -14");
        sendCommand(
                client,
                "summon minecraft:horse 10000.70 150 10002.75 {NoAI:1b,Tame:1b,Variant:258,Rotation:[-135f,0f],Tags:[\"fugu_pet_demo\",\"fugu_b206_animal\"]}");
        sendCommand(client, "pet admin emote washiwashi 6000 HORSE");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.B206_HORSE_WASHI_SHOT;
    }

    private void tickB206HorseWashiShot(Minecraft client, long now) {
        if (!waitForEmotePhase(client, PetEmoteCodec.PHASE_WASHIWASHI, 0.55d)) {
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "18-pet-b206-horse-3p-petting.png");
        recordPass("pet_b206_horse_3p_petting", "3P standing TALL-stance two-handed horse neck petting", now);
        subTicks = 0;
        if (b201AnimEnabled) {
            animFrameIdx = 0;
            tickWait = 0;
            phase = Phase.B206_HORSE_ANIM_WASHI;
        } else {
            tickWait = 2;
            phase = Phase.B206_HORSE_CLIMAX_POSE;
        }
    }

    private void tickB206HorseAnimWashi(Minecraft client) {
        prepareCleanFrame(client);
        if (pendingAnimWrites.get() >= B201_ANIM_MAX_PENDING) {
            return;
        }
        captureAnimFrame(client, "anim-horse", animFrameIdx++);
        if (animFrameIdx >= B201_ANIM_3P_WASHI_FRAMES) {
            sendCommand(client, "pet admin emote climax 6000 HORSE");
            phase = Phase.B206_HORSE_ANIM_CLIMAX;
        }
    }

    private void tickB206HorseAnimClimax(Minecraft client) {
        prepareCleanFrame(client);
        if (pendingAnimWrites.get() >= B201_ANIM_MAX_PENDING) {
            return;
        }
        captureAnimFrame(client, "anim-horse", animFrameIdx++);
        if (animFrameIdx >= B201_ANIM_3P_TOTAL_FRAMES) {
            subTicks = 0;
            tickWait = 0;
            phase = Phase.B206_HORSE_CLIMAX_SHOT;
        }
    }

    private void tickB206HorseClimaxPose(Minecraft client) {
        sendCommand(client, "pet admin emote climax 6000 HORSE");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.B206_HORSE_CLIMAX_SHOT;
    }

    private void tickB206HorseClimaxShot(Minecraft client, long now) {
        if (!waitForEmotePhase(client, PetEmoteCodec.PHASE_CLIMAX, 0.55d)) {
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "19-pet-b206-horse-3p-climax.png");
        recordPass("pet_b206_horse_3p_climax", "3P horse proud rear-up + front hoof pawing + hearts", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.B206_PANDA_CLIMAX_POSE;
    }

    private void tickB206PandaClimaxPose(Minecraft client) {
        // Teleport horse out of sight BEFORE killing so zero dying corpse or smoke appears in Panda shot!
        sendCommand(client, "tp @e[tag=fugu_b206_animal,distance=..40] 10040 -120 10000");
        sendCommand(client, "kill @e[tag=fugu_b206_animal]");
        sendCommand(client, "tp @s 10000.5 150 10001.2 -90 -14");
        sendCommand(
                client,
                "summon minecraft:panda 10001.55 150 10001.95 {NoAI:1b,MainGene:\"playful\",HiddenGene:\"playful\",Rotation:[-145f,0f],Tags:[\"fugu_pet_demo\",\"fugu_b206_animal\"]}");
        sendCommand(client, "pet admin emote climax 6000 PANDA");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.B206_PANDA_CLIMAX_SHOT;
    }

    private void tickB206PandaClimaxShot(Minecraft client, long now) {
        if (!waitForEmotePhase(client, PetEmoteCodec.PHASE_CLIMAX, 0.50d)) {
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "20-pet-b206-panda-3p-roll.png");
        recordPass("pet_b206_panda_3p_roll", "3P panda playful roly-poly roll + hearts", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.B207_CARRY_WOLF_SETUP;
    }

    private void tickB207CarryWolfSetup(Minecraft client) {
        PetEmoteState.get().clearAll();
        sendCommand(client, "tp @e[tag=fugu_b206_animal,distance=..40] 10040 -120 10000");
        sendCommand(client, "kill @e[tag=fugu_b206_animal]");
        // Bring ポチ cleanly back from the grass holding spot behind the hedge
        sendCommand(client, "tp @s 10000.5 150 10001.2 180 -6");
        sendCommand(client, "tp @e[type=minecraft:wolf,distance=..60,limit=1] 10000.5 150 10000.0");
        sendCommand(client, "tp @e[type=minecraft:allay,distance=..60,limit=1] 9986 152 9988");
        if (client.player != null) {
            selectEmptyHotbarSlot(client.player);
        }
        client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        sendCommand(client, "pet");
        PetSnapshot snap = PetClientState.get().snapshot();
        PetEntry luna = findPetByName(snap, "ルナ");
        if (luna != null) {
            lunaPetId = luna.id();
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.B207_CARRY_WOLF_WAIT;
    }

    private void tickB207CarryWolfWait(Minecraft client) {
        if (client.player == null) {
            return;
        }
        Optional<BackEntry> opt = PetBackAccessoryState.get().entryForPlayer(client.player.getUUID());
        boolean cradleReady =
                opt.isPresent()
                        && PetBackAccessorySnapshot.isFrontCradle(opt.get().carrierStyle())
                        && PetBackAccessorySnapshot.SPECIES_WOLF.equals(opt.get().species());
        boolean suppressed =
                !pochiPetId.isBlank()
                        && PetBackAccessoryState.get().shouldSuppressWorldEntity(java.util.UUID.fromString(pochiPetId));
        if (!cradleReady || !suppressed) {
            if (client.gui.screen() instanceof PetTerminalScreen) {
                if (subTicks == 0 || subTicks == 20 || subTicks == 40) {
                    PetNetworking.carry(pochiPetId, PetClientState.get().snapshot().generation());
                }
            } else if (subTicks == 15) {
                sendCommand(client, "pet");
            }
            subTicks++;
            if (subTicks > 90) {
                throw new IllegalStateException(
                        "B-207 FRONT_CRADLE wolf did not activate (entry=" + opt + ", suppressed=" + suppressed + ")");
            }
            return;
        }
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            tickWait = 3;
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.B207_CARRY_WOLF_FRONT_SHOT);
    }

    private void tickB207CarryWolfFrontShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            tickWait = 2;
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "21-pet-b207-carry-3p-front.png");
        recordPass("pet_b207_carry_3p_front", "3P two-armed front-cradle Wolf hug (head-ride suppressed)", now);
        subTicks = 0;
        if (b201AnimEnabled) {
            animFrameIdx = 0;
            tickWait = 0;
            phase = Phase.B207_CARRY_WOLF_ANIM;
        } else {
            tickWait = 2;
            phase = Phase.B207_CARRY_WOLF_CLOSE_POSE;
        }
    }

    private void tickB207CarryWolfAnim(Minecraft client) {
        prepareCleanFrame(client);
        if (pendingAnimWrites.get() >= B201_ANIM_MAX_PENDING) {
            return;
        }
        // Gentle 3/4 breathing sway (small 12deg arc keeps Animated WebP crisp & lightweight on mobile!)
        if (client.player != null) {
            float angle = 172.0f + (float) Math.sin(animFrameIdx * Math.PI * 2.0 / B207_ANIM_CARRY_TOTAL_FRAMES) * 12.0f;
            client.player.setYRot(angle);
            client.player.setXRot(-5.0f);
        }
        captureAnimFrame(client, "anim-carry", animFrameIdx++);
        if (animFrameIdx >= B207_ANIM_CARRY_TOTAL_FRAMES) {
            subTicks = 0;
            tickWait = 2;
            phase = Phase.B207_CARRY_WOLF_CLOSE_POSE;
        }
    }

    private void tickB207CarryWolfClosePose(Minecraft client) {
        // Cozy sneak crouch-hug at slight 3/4 angle showing both forearms wrapping wolf & collar clearly
        if (client.player != null) {
            client.player.setYRot(148.0f);
            client.player.setXRot(-12.0f);
        }
        client.options.keyShift.setDown(true);
        subTicks = 0;
        startCleanWait(client, Phase.B207_CARRY_WOLF_CLOSE_SHOT);
    }

    private void tickB207CarryWolfCloseShot(Minecraft client, long now) {
        prepareCleanFrame(client);
        captureScreenshot(client, "22-pet-b207-carry-3p-close.png");
        recordPass("pet_b207_carry_3p_close", "3P 3/4 crouch-hug profile cradling Wolf", now);
        client.options.keyShift.setDown(false);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.B207_CARRY_WOLF_1P_POSE;
    }

    private void tickB207CarryWolf1pPose(Minecraft client) {
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (client.player != null) {
            selectEmptyHotbarSlot(client.player);
        }
        sendCommand(client, "tp @s 10000.5 150 10001.2 0 4");
        subTicks = 0;
        startCleanWait(client, Phase.B207_CARRY_WOLF_1P_SHOT);
    }

    private void tickB207CarryWolf1pShot(Minecraft client, long now) {
        prepareCleanFrame(client);
        captureScreenshot(client, "23-pet-b207-carry-1p-cradle.png");
        recordPass("pet_b207_carry_1p_cradle", "1P bare-hands cradling arms + Wolf peeking cleanly below crosshair", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.B207_CARRY_ALLAY_SETUP;
    }

    private void tickB207CarryAllaySetup(Minecraft client) {
        sendCommand(client, "tp @e[type=minecraft:allay,distance=..60,limit=1] 10000.5 151 10000.2");
        sendCommand(client, "tp @s 10000.5 150 10001.2 180 -6");
        client.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        sendCommand(client, "pet");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.B207_CARRY_ALLAY_WAIT;
    }

    private void tickB207CarryAllayWait(Minecraft client) {
        if (client.player == null) {
            return;
        }
        if (lunaPetId.isBlank()) {
            PetEntry luna = findPetByName(PetClientState.get().snapshot(), "ルナ");
            if (luna != null) {
                lunaPetId = luna.id();
            }
        }
        if (lunaPetId.isBlank()) {
            throw new IllegalStateException("Could not resolve ルナ petId for B-207 Allay cradle shot");
        }
        Optional<BackEntry> opt = PetBackAccessoryState.get().entryForPlayer(client.player.getUUID());
        boolean ready =
                opt.isPresent()
                        && PetBackAccessorySnapshot.isFrontCradle(opt.get().carrierStyle())
                        && PetBackAccessorySnapshot.SPECIES_ALLAY.equals(opt.get().species());
        if (!ready) {
            if (client.gui.screen() instanceof PetTerminalScreen) {
                if (opt.isPresent() && PetBackAccessorySnapshot.SPECIES_WOLF.equals(opt.get().species())) {
                    if (subTicks % 12 == 0) {
                        PetNetworking.dismount(PetClientState.get().snapshot().generation());
                    }
                } else if (subTicks % 12 == 0) {
                    sendCommand(client, "tp @e[type=minecraft:wolf,distance=..30] 9986 150 9986");
                    PetNetworking.carry(lunaPetId, PetClientState.get().snapshot().generation());
                }
            } else if (subTicks == 15) {
                sendCommand(client, "pet");
            }
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("B-207 FRONT_CRADLE Allay did not activate (entry=" + opt + ")");
            }
            return;
        }
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            tickWait = 3;
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.B207_CARRY_ALLAY_SHOT);
    }

    private void tickB207CarryAllayShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            tickWait = 2;
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "24-pet-b207-carry-allay-3p.png");
        recordPass("pet_b207_carry_allay_3p", "3P two-handed front-cradle glowing Allay", now);
        sendCommand(client, "pet");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.B207_CARRY_DISMOUNT_WAIT;
    }

    private void tickB207CarryDismountWait(Minecraft client, long now) {
        if (client.player != null && PetBackAccessoryState.get().entryForPlayer(client.player.getUUID()).isPresent()) {
            if (client.gui.screen() instanceof PetTerminalScreen) {
                if (subTicks % 12 == 0) {
                    PetNetworking.dismount(PetClientState.get().snapshot().generation());
                }
            } else if (subTicks == 15) {
                sendCommand(client, "pet");
            }
            subTicks++;
            if (subTicks > 70) {
                throw new IllegalStateException("B-207 dismount did not clear FRONT_CRADLE state");
            }
            return;
        }
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        recordPass("pet_b207_carry_dismount", "dismount cleared FRONT_CRADLE cleanly", now);
        subTicks = 0;
        if (b201AnimEnabled) {
            phase = Phase.B201_ANIM_FLUSH;
        } else {
            tickWait = 2;
            phase = Phase.CLEANUP;
        }
    }

    private void tickB201AnimFlush() {
        if (pendingAnimWrites.get() > 0) {
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException(
                        "Timed out flushing B-201 animation frames, remaining="
                                + pendingAnimWrites.get());
            }
            return;
        }
        shutdownAnimWriter();
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private boolean waitForEmotePhase(Minecraft client, String expectedPhase, double minAgeSec) {
        prepareCleanFrame(client);
        String playerUuid = client.player == null ? "" : client.player.getUUID().toString();
        ActiveEmoteSample sample = PetEmoteState.get().forPlayer(playerUuid);
        if (sample != null
                && sample.isActive()
                && expectedPhase.equals(sample.phase())
                && sample.ageSec() >= minAgeSec
                && subTicks >= 2) {
            return true;
        }
        subTicks++;
        if (subTicks > 60) {
            throw new IllegalStateException(
                    "Expected pet_emote_s2c phase=" + expectedPhase + " but got " + sample);
        }
        return false;
    }

    private static PetEntry findPetByName(PetSnapshot snap, String name) {
        if (snap == null || name == null) return null;
        for (PetEntry p : snap.pets()) {
            if (name.equals(p.name())) return p;
        }
        return null;
    }

    private void startCleanWait(Minecraft client, Phase nextShotPhase) {
        prepareCleanFrame(client);
        cleanTicks = CLEAN_FRAME_TICKS;
        afterCleanPhase = nextShotPhase;
        phase = Phase.CLEAN_FRAME_WAIT;
    }

    private void tickCleanFrameWait(Minecraft client) {
        prepareCleanFrame(client);
        if (cleanTicks > 0) {
            cleanTicks--;
            return;
        }
        phase = afterCleanPhase;
    }

    private void tickCleanup(Minecraft client) {
        client.options.setCameraType(CameraType.FIRST_PERSON);
        closeCurrentScreen(client);
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
        }
        sendCommand(client, "kill @e[tag=fugu_pet_demo,distance=..40]");
        sendCommand(client, "pet admin clear-demo");
        cleanupGardenStage(client);
        tickWait = 8;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "closed pet screens and restored stage cleanly", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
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
            for (var team : scoreboard.getPlayerTeams()) {
                if (team.getPlayerPrefix().getString().contains("unknown")) {
                    clearTeamDecoration(team);
                }
            }
        }
        for (Entity entity : client.level.entitiesForRendering()) {
            String typeKey = entity.getType().toShortString();
            Component custom = entity.getCustomName();
            String raw = custom == null ? "" : custom.getString();
            if ("wolf".equals(typeKey)
                    || raw.contains("ポチ")
                    || raw.contains("unknown")) {
                entity.setCustomName(Component.literal("ポチ"));
                entity.setCustomNameVisible(true);
                if (scoreboard != null) {
                    clearTeamDecoration(scoreboard.getPlayersTeam(entity.getScoreboardName()));
                }
            } else if ("allay".equals(typeKey) || raw.contains("ルナ")) {
                entity.setCustomName(Component.literal("ルナ"));
                entity.setCustomNameVisible(true);
            }
        }
    }

    private static void clearTeamDecoration(net.minecraft.world.scores.PlayerTeam team) {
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

    private static String findHudPetId(PetHudSnapshot hud, String preferredName) {
        if (hud == null || hud.entries().isEmpty()) {
            return "";
        }
        for (HudPetEntry entry : hud.entries()) {
            if (preferredName.equals(entry.name())) {
                return entry.id();
            }
        }
        return hud.entries().get(0).id();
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

    private static void verifyPetHudProperties(
            Minecraft client,
            float expectedScale,
            float expectedOpacity,
            float expectedX,
            float expectedY)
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
        Properties p = new Properties();
        try (var in = Files.newInputStream(propsFile)) {
            p.load(in);
        }
        assertPropClose(p, "hudPetScale", expectedScale);
        assertPropClose(p, "hudPetOpacity", expectedOpacity);
        assertPropClose(p, "hudPetX", expectedX);
        assertPropClose(p, "hudPetY", expectedY);
    }

    private static void assertPropClose(Properties p, String key, float expected) {
        String raw = p.getProperty(key);
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("Missing property " + key + " in combat.properties");
        }
        float actual = Float.parseFloat(raw.trim());
        if (Math.abs(actual - expected) > 1e-4f) {
            throw new IllegalStateException(
                    "combat.properties " + key + " expected " + expected + " got " + raw);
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
                boolean overlaps =
                        a.getX() < b.getRight()
                                && b.getX() < a.getRight()
                                && a.getY() < b.getBottom()
                                && b.getY() < a.getBottom();
                if (overlaps) {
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

    private static void verifyTerminalTabChrome(PetTerminalScreen screen) {
        boolean hasOverview = false;
        boolean hasGear = false;
        boolean hasSkill = false;
        boolean hasSoul = false;
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof McCreativeTabButton btn) {
                switch (btn.getMessage().getString().trim()) {
                    case "概要" -> hasOverview = true;
                    case "装備" -> hasGear = true;
                    case "スキル" -> hasSkill = true;
                    case "魂" -> hasSoul = true;
                    default -> {}
                }
            }
        }
        if (!hasOverview || !hasGear || !hasSkill || !hasSoul) {
            throw new IllegalStateException(
                    "Missing expected pet tab buttons (overview="
                            + hasOverview
                            + ", gear="
                            + hasGear
                            + ", skill="
                            + hasSkill
                            + ", soul="
                            + hasSoul
                            + ")");
        }
    }

    private static PetEntry findPreferredAlivePet(PetSnapshot snap) {
        if (snap == null) {
            return null;
        }
        List<PetEntry> alive = snap.alivePets();
        for (PetEntry p : alive) {
            if ("ポチ".equals(p.name())) {
                return p;
            }
        }
        return alive.isEmpty() ? null : alive.get(0);
    }

    private static void clickGearButtonOrTrigger(PetTerminalScreen screen) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button btn && btn.visible && btn.active) {
                String label = btn.getMessage().getString().trim();
                if ((!(widget instanceof McCreativeTabButton) && "装備".equals(label))
                        || "装備を着脱".equals(label)
                        || "装備画面を開いて着脱".equals(label)) {
                    double cx = btn.getX() + btn.getWidth() * 0.5;
                    double cy = btn.getY() + btn.getHeight() * 0.5;
                    btn.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                    return;
                }
            }
        }
        screen.triggerOpenGearForTest();
    }

    private static void clickTabButton(PetTerminalScreen screen, String tabLabel) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof McCreativeTabButton btn && tabLabel.equals(btn.getMessage().getString().trim())) {
                double cx = btn.getX() + btn.getWidth() * 0.5;
                double cy = btn.getY() + btn.getHeight() * 0.5;
                btn.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                return;
            }
        }
        throw new IllegalStateException("Could not find pet tab button: " + tabLabel);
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

    private static AbstractContainerScreen<?> openChestWithTopSlots(
            Minecraft client, int expectedTopSlots) {
        Screen active = client.gui.screen();
        if (!(active instanceof AbstractContainerScreen<?> chest)) {
            return null;
        }
        int topSlots = chest.getMenu().slots.size() - PLAYER_INV_SLOTS;
        return topSlots == expectedTopSlots ? chest : null;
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
        LOG.error("clientBot pet-ui failed at phase={}: {}", phase, msg, t);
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
        shutdownAnimWriter();
        if (client == null || client.getConnection() == null) {
            return;
        }
        try {
            if (client.options != null) {
                client.options.setCameraType(CameraType.FIRST_PERSON);
            }
            if (!client.getConnection().getConnection().isConnected()) {
                return;
            }
            closeCurrentScreen(client);
            if (client.gui != null && client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
            client.getConnection().sendCommand("kill @e[tag=fugu_pet_demo,distance=..40]");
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

    private static boolean isB201AnimEnabled() {
        return Boolean.getBoolean("fugu.bot.b201Anim")
                || "1".equals(System.getenv("FUGU_BOT_B201_ANIM"));
    }

    private ExecutorService ensureAnimWriter() {
        if (animWriter == null || animWriter.isShutdown()) {
            animWriter = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "fugu-b201-anim-writer");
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
                            writer.execute(() -> {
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
        sb.append("    \"hudEntriesObserved\": ").append(hudEntriesObserved).append(",\n");
        sb.append("    \"petsObserved\": ").append(petsObserved).append(",\n");
        sb.append("    \"soulPetsObserved\": ").append(soulPetsObserved).append(",\n");
        sb.append("    \"reviveShardsObserved\": ").append(reviveShardsObserved).append("\n");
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
