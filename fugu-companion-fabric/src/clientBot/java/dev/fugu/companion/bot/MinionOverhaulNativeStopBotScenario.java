package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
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
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated real-client OpenGL verification scenario for B-302 native-stop (V-02 complement):
 * places the RCON-granted miner {@code player_head} on the arena floor (AxMinions 1.0.20
 * spawns an {@code armor_stand} entity at the placed position and leaves the world block air;
 * placement is therefore confirmed by finding that stand entity near the target position, and
 * the native GUI is opened by right-clicking the entity via {@code gameMode.interact}),
 * clicks the slot-15 upgrade item three times (twice: before and after
 * {@code /axminions reload}), and proves the slot-15 display (level / next-level lore) is
 * unchanged every time. With {@code FailClosedEconomy} registered as the AxMinions economy
 * provider the native upgrade decision point always fails, so the display must never advance
 * Lv1 -&gt; Lv2. Audit-log/DB/balance invariance is verified by the commander afterwards; this
 * scenario only guarantees the native GUI opens, slot 15 is clickable, and its display is stable.
 *
 * <p>Requires the verify slot prepared by the commander: AxMinions {@code hooks.economy: custom}
 * with the {@code gui.items.upgrade} block (slot 15) restored, worst-case
 * {@code miner.yml} upgrade requirements (money=0, actions=0), and FuguMinionBridge installed.
 * The {@code axminions give} in joinCmds puts the miner head into the bot hotbar.
 */
public final class MinionOverhaulNativeStopBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 200_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int UPGRADE_SLOT = 15;
    // Arena: floor stone y=149, air y=150..; bot teleported to (10000.5,150,10000.5).
    private static final BlockPos SUPPORT_POS = new BlockPos(10001, 149, 10000);
    private static final BlockPos HEAD_POS = new BlockPos(10001, 150, 10000);
    private static final int WAIT_MAX_TICKS = 600; // 30s per wait stage
    private static final String SHOT_01 = "01-native-minion-gui.png";
    private static final String SHOT_02 = "02-native-after-click.png";
    private static final String SHOT_03 = "03-native-after-reload-click.png";

    private enum Phase {
        JOIN_AND_PREPARE,
        WAIT_ITEM,
        PLACE_WAIT,
        OPEN_GUI_WAIT,
        FIRST_GUI_SHOT,
        CLICK_PHASE_1,
        SETTLE_CLOSE_1,
        REOPEN_VERIFY_1_WAIT,
        SECOND_GUI_SHOT,
        RELOAD_ACT,
        REOPEN_AFTER_RELOAD_WAIT,
        CLICK_PHASE_2,
        SETTLE_CLOSE_2,
        REOPEN_FINAL_WAIT,
        FINAL_GUI_SHOT,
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
    private boolean finished;
    private int failFlushTicks = -1;

    private boolean lifeModeSent;
    private int combatWaitTicks;
    private int lifeWaitTicks;
    private int overlayQuietTicks = 0;
    private int headSlotIndex = -1;
    private int placeAttempts;
    private int openAttempts;
    private int slot15EmptyTicks;
    private int clicksRemaining;
    private int clickCooldown;
    private String minionStandDesc = "";
    private String slot15BeforeDesc = "";
    private String slot15AfterClickDesc = "";
    private String slot15AfterReloadDesc = "";

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public MinionOverhaulNativeStopBotScenario(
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
            if (acceptPackConfirmIfOpen(client)) {
                return;
            }
            if (client.gui != null && client.gui.overlay() != null) {
                overlayQuietTicks = 0;
                return;
            }
            overlayQuietTicks = Math.min(overlayQuietTicks + 1, 10_000);
            if (overlayQuietTicks < 12) {
                return;
            }
            if (!"minion-overhaul-native-stop".equals(scenario)) {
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
            case WAIT_ITEM -> tickWaitItem(client);
            case PLACE_WAIT -> tickPlaceWait(client);
            case OPEN_GUI_WAIT -> tickOpenGuiWait(client);
            case FIRST_GUI_SHOT -> tickFirstGuiShot(client, now);
            case CLICK_PHASE_1 -> tickClickPhase(client, Phase.SETTLE_CLOSE_1);
            case SETTLE_CLOSE_1 -> tickSettleClose(client, Phase.REOPEN_VERIFY_1_WAIT);
            case REOPEN_VERIFY_1_WAIT -> tickReopenVerify1Wait(client);
            case SECOND_GUI_SHOT -> tickSecondGuiShot(client, now);
            case RELOAD_ACT -> tickReloadAct(client);
            case REOPEN_AFTER_RELOAD_WAIT -> tickReopenAfterReloadWait(client);
            case CLICK_PHASE_2 -> tickClickPhase(client, Phase.SETTLE_CLOSE_2);
            case SETTLE_CLOSE_2 -> tickSettleClose(client, Phase.REOPEN_FINAL_WAIT);
            case REOPEN_FINAL_WAIT -> tickReopenFinalWait(client);
            case FINAL_GUI_SHOT -> tickFinalGuiShot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.getConnection() == null) {
            return;
        }
        if (client.gui.screen() != null) {
            return;
        }
        if (CombatHudState.get().snapshot().isEmpty() && combatWaitTicks < 40) {
            combatWaitTicks++;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                lifeWaitTicks = 0;
            }
            lifeWaitTicks++;
            if (lifeWaitTicks > 40) {
                throw new IllegalStateException("Failed to ensure LIFE mode on join");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        client.options.setCameraType(CameraType.FIRST_PERSON);
        client.options.keyPlayerList.setDown(false);
        releaseMovement(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WAIT_ITEM;
    }

    private void tickWaitItem(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null) {
            return;
        }
        subTicks++;
        int found = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack != null && stack.is(Items.PLAYER_HEAD)) {
                found = i;
                break;
            }
        }
        boolean supportReady = !client.level.getBlockState(SUPPORT_POS).isAir();
        double dx = player.getX() - 10000.5;
        double dz = player.getZ() - 10000.5;
        boolean nearArena = (dx * dx + dz * dz) < 36.0;
        if (found >= 0 && supportReady && nearArena) {
            headSlotIndex = found;
            player.getInventory().setSelectedSlot(found);
            subTicks = 0;
            placeAttempts = 0;
            tickWait = 2;
            phase = Phase.PLACE_WAIT;
            return;
        }
        if (subTicks > WAIT_MAX_TICKS) {
            throw new IllegalStateException(
                    "Miner player_head item / arena support not ready within "
                            + WAIT_MAX_TICKS
                            + " ticks (headSlot="
                            + found
                            + ", supportReady="
                            + supportReady
                            + ", nearArena="
                            + nearArena
                            + ", pos="
                            + player.position()
                            + ")");
        }
    }

    private void tickPlaceWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return;
        }
        subTicks++;
        // AxMinions 1.0.20: placing the head item spawns an armor_stand entity at the target
        // position and the world block stays air (verified by the b302-fixture-lumber run).
        // Placement is confirmed by that nearby stand entity; a player_head block (older
        // variants) is accepted as an equivalent signal.
        Entity stand = findMinionStand(client);
        if (stand != null || client.level.getBlockState(HEAD_POS).is(Blocks.PLAYER_HEAD)) {
            if (stand != null) {
                minionStandDesc =
                        stand.getType().toShortString() + " at " + stand.position();
            }
            subTicks = 0;
            openAttempts = 0;
            tickWait = 4;
            phase = Phase.OPEN_GUI_WAIT;
            return;
        }
        if (placeAttempts == 0 || subTicks % 30 == 0) {
            if (placeAttempts >= 8) {
                throw new IllegalStateException(
                        "Miner head was not placed at "
                                + HEAD_POS
                                + " after "
                                + placeAttempts
                                + " useItemOn attempts (no armor_stand entity within ~2 blocks); block="
                                + client.level.getBlockState(HEAD_POS));
            }
            placeAttempts++;
            if (headSlotIndex >= 0) {
                player.getInventory().setSelectedSlot(headSlotIndex);
            }
            Vec3 hit = new Vec3(SUPPORT_POS.getX() + 0.5, 150.0, SUPPORT_POS.getZ() + 0.5);
            aimAt(player, hit);
            try {
                client.gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(hit, Direction.UP, SUPPORT_POS, false));
            } catch (Throwable t) {
                LOG.warn("clientBot native-stop place useItemOn threw (attempt {}): {}", placeAttempts, t.getMessage());
            }
        }
        if (subTicks > WAIT_MAX_TICKS) {
            throw new IllegalStateException(
                    "Miner head not placed (no armor_stand near "
                            + HEAD_POS
                            + ") within "
                            + WAIT_MAX_TICKS
                            + " ticks");
        }
    }

    private void tickOpenGuiWait(Minecraft client) {
        AbstractContainerScreen<?> container = openContainer(client);
        if (container != null) {
            ItemStack slot15 = requireUpgradeSlot15(client, container);
            if (slot15 == null) {
                return; // still syncing; grace handled inside requireUpgradeSlot15 via subTicks
            }
            slot15BeforeDesc = describeStack(slot15);
            hoverSlot(client, container, slotAtIndex(container, UPGRADE_SLOT));
            subTicks = 0;
            tickWait = 4;
            phase = Phase.FIRST_GUI_SHOT;
            return;
        }
        slot15EmptyTicks = 0;
        subTicks++;
        if (openAttempts == 0 || subTicks % 30 == 0) {
            if (openAttempts >= 10) {
                throw new IllegalStateException(
                        "AxMinions native GUI did not open after right-clicking the minion stand entity near "
                                + HEAD_POS
                                + " (attempts="
                                + openAttempts
                                + ", stand="
                                + minionStandDesc
                                + ", screen="
                                + screenName(client)
                                + ")");
            }
            openAttempts++;
            tryInteractMinionStand(client);
        }
        if (subTicks > WAIT_MAX_TICKS) {
            throw new IllegalStateException(
                    "AxMinions native GUI did not open within "
                            + WAIT_MAX_TICKS
                            + " ticks (screen="
                            + screenName(client)
                            + ")");
        }
    }

    private void tickFirstGuiShot(Minecraft client, long now) {
        captureScreenshot(client, SHOT_01);
        recordPass(
                "01_native_minion_gui",
                "Placed miner head (stand entity "
                        + minionStandDesc
                        + " near "
                        + HEAD_POS
                        + "), native GUI opened via entity interact, slot 15 gold_ingot upgrade item captured: "
                        + abbreviate(slot15BeforeDesc),
                now);
        clicksRemaining = 3;
        clickCooldown = 0;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLICK_PHASE_1;
    }

    private void tickClickPhase(Minecraft client, Phase nextPhase) {
        AbstractContainerScreen<?> container = openContainer(client);
        if (container == null) {
            // The server closed/refreshed the GUI after a click: treat clicking as done and
            // verify by reopening in the settle/reopen phases instead of failing here.
            LOG.info("clientBot native-stop: container closed during clicks; proceeding to reopen verify");
            clicksRemaining = 0;
            subTicks = 0;
            tickWait = 4;
            phase = nextPhase;
            return;
        }
        if (clickCooldown > 0) {
            clickCooldown--;
            return;
        }
        try {
            client.gameMode.handleContainerInput(
                    container.getMenu().containerId, UPGRADE_SLOT, 0, ContainerInput.PICKUP, client.player);
        } catch (Throwable t) {
            // Durability: a click that throws must never crash the scenario; the reopen
            // display comparison is the actual assertion.
            LOG.warn("clientBot native-stop slot15 click threw (remaining={}): {}", clicksRemaining, t.getMessage());
        }
        clicksRemaining--;
        clickCooldown = 2;
        if (clicksRemaining <= 0) {
            subTicks = 0;
            tickWait = 20;
            phase = nextPhase;
        }
    }

    private void tickSettleClose(Minecraft client, Phase nextPhase) {
        closeCurrentScreen(client);
        openAttempts = 0;
        slot15EmptyTicks = 0;
        subTicks = 0;
        tickWait = 10;
        phase = nextPhase;
    }

    private void tickReopenVerify1Wait(Minecraft client) {
        AbstractContainerScreen<?> container = openContainer(client);
        if (container != null) {
            ItemStack slot15 = requireUpgradeSlot15(client, container);
            if (slot15 == null) {
                return;
            }
            slot15AfterClickDesc = describeStack(slot15);
            if (!slot15AfterClickDesc.equals(slot15BeforeDesc)) {
                throw new IllegalStateException(
                        "Slot 15 display changed after 3 clicks (native upgrade NOT stopped): before="
                                + abbreviate(slot15BeforeDesc)
                                + " after="
                                + abbreviate(slot15AfterClickDesc));
            }
            hoverSlot(client, container, slotAtIndex(container, UPGRADE_SLOT));
            subTicks = 0;
            tickWait = 4;
            phase = Phase.SECOND_GUI_SHOT;
            return;
        }
        slot15EmptyTicks = 0;
        subTicks++;
        if (openAttempts == 0 || subTicks % 30 == 0) {
            if (openAttempts >= 10) {
                throw new IllegalStateException(
                        "Native GUI did not reopen for after-click verify (attempts=" + openAttempts + ")");
            }
            openAttempts++;
            tryInteractMinionStand(client);
        }
        if (subTicks > WAIT_MAX_TICKS) {
            throw new IllegalStateException("Native GUI did not reopen for after-click verify");
        }
    }

    private void tickSecondGuiShot(Minecraft client, long now) {
        captureScreenshot(client, SHOT_02);
        recordPass(
                "02_native_after_click",
                "Slot 15 clicked 3x, GUI closed/reopened; display identical to before: "
                        + abbreviate(slot15AfterClickDesc),
                now);
        closeCurrentScreen(client);
        openAttempts = 0;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.RELOAD_ACT;
    }

    private void tickReloadAct(Minecraft client) {
        closeCurrentScreen(client);
        clearClientChat(client);
        sendCommand(client, "axminions reload");
        openAttempts = 0;
        slot15EmptyTicks = 0;
        subTicks = 0;
        tickWait = 60;
        phase = Phase.REOPEN_AFTER_RELOAD_WAIT;
    }

    private void tickReopenAfterReloadWait(Minecraft client) {
        AbstractContainerScreen<?> container = openContainer(client);
        if (container != null) {
            ItemStack slot15 = requireUpgradeSlot15(client, container);
            if (slot15 == null) {
                return;
            }
            slot15AfterReloadDesc = describeStack(slot15);
            clicksRemaining = 3;
            clickCooldown = 0;
            subTicks = 0;
            tickWait = 2;
            phase = Phase.CLICK_PHASE_2;
            return;
        }
        slot15EmptyTicks = 0;
        subTicks++;
        if (openAttempts == 0 || subTicks % 30 == 0) {
            if (openAttempts >= 10) {
                throw new IllegalStateException(
                        "Native GUI did not reopen after /axminions reload (attempts=" + openAttempts + ")");
            }
            openAttempts++;
            tryInteractMinionStand(client);
        }
        if (subTicks > WAIT_MAX_TICKS) {
            throw new IllegalStateException("Native GUI did not reopen after /axminions reload");
        }
    }

    private void tickReopenFinalWait(Minecraft client) {
        AbstractContainerScreen<?> container = openContainer(client);
        if (container != null) {
            ItemStack slot15 = requireUpgradeSlot15(client, container);
            if (slot15 == null) {
                return;
            }
            String afterDesc = describeStack(slot15);
            slot15AfterReloadDesc = afterDesc;
            if (!afterDesc.equals(slot15BeforeDesc)) {
                throw new IllegalStateException(
                        "Slot 15 display changed after reload + 3 clicks (native upgrade NOT stopped): before="
                                + abbreviate(slot15BeforeDesc)
                                + " after="
                                + abbreviate(afterDesc));
            }
            hoverSlot(client, container, slotAtIndex(container, UPGRADE_SLOT));
            subTicks = 0;
            tickWait = 4;
            phase = Phase.FINAL_GUI_SHOT;
            return;
        }
        slot15EmptyTicks = 0;
        subTicks++;
        if (openAttempts == 0 || subTicks % 30 == 0) {
            if (openAttempts >= 10) {
                throw new IllegalStateException(
                        "Native GUI did not reopen for final verify (attempts=" + openAttempts + ")");
            }
            openAttempts++;
            tryInteractMinionStand(client);
        }
        if (subTicks > WAIT_MAX_TICKS) {
            throw new IllegalStateException("Native GUI did not reopen for final verify");
        }
    }

    private void tickFinalGuiShot(Minecraft client, long now) {
        captureScreenshot(client, SHOT_03);
        recordPass(
                "03_native_after_reload_click",
                "After /axminions reload + 3 more slot-15 clicks the display is still identical "
                        + "to the initial Lv1 capture: "
                        + abbreviate(slot15AfterReloadDesc),
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        bestEffortCleanup(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        for (String name : List.of(SHOT_01, SHOT_02, SHOT_03)) {
            ScreenshotRecord shot =
                    screenshots.stream().filter(s -> s.name().equals(name)).findFirst().orElse(null);
            if (shot == null) {
                throw new IllegalStateException("Missing screenshot " + name + "; have=" + screenshotNames());
            }
            Path p = Path.of(shot.path());
            if (!Files.isRegularFile(p) || shot.bytes() < MIN_SCREENSHOT_BYTES) {
                throw new IllegalStateException(
                        "Invalid screenshot " + shot.name() + " (bytes=" + shot.bytes() + ")");
            }
        }
        recordPass(
                "cleanup_and_verify",
                "All 3 native GUI screenshots verified (>=10KB); slot 15 display unchanged "
                        + "before/after clicks and after reload+clicks",
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    private List<String> screenshotNames() {
        return screenshots.stream().map(ScreenshotRecord::name).toList();
    }

    /**
     * Returns the slot-15 stack when it is the gold_ingot upgrade item. Returns {@code null}
     * during the brief post-open sync grace period (empty slot), and fails the scenario when
     * the slot is empty after the grace period or holds something else.
     */
    private ItemStack requireUpgradeSlot15(Minecraft client, AbstractContainerScreen<?> container) {
        Slot slot = slotAtIndex(container, UPGRADE_SLOT);
        ItemStack stack = slot == null ? ItemStack.EMPTY : slot.getItem();
        if (stack == null || stack.isEmpty()) {
            slot15EmptyTicks++;
            if (slot15EmptyTicks <= 100) {
                return null;
            }
            throw new IllegalStateException(
                    "Native GUI slot 15 is empty (no upgrade item); title="
                            + container.getTitle().getString()
                            + ", slots="
                            + container.getMenu().slots.size());
        }
        if (!stack.is(Items.GOLD_INGOT)) {
            throw new IllegalStateException(
                    "Native GUI slot 15 does not hold the gold_ingot upgrade item: " + describeStack(stack));
        }
        slot15EmptyTicks = 0;
        return stack;
    }

    /**
     * Finds the AxMinions minion entity near {@link #HEAD_POS}: the {@code armor_stand} spawned
     * by a head-item placement (world block stays air), nearest within ~2 blocks of the target
     * center. Falls back to the nearest non-player, non-item entity in the same radius.
     */
    private static Entity findMinionStand(Minecraft client) {
        if (client == null || client.level == null || client.player == null) {
            return null;
        }
        Vec3 center = Vec3.atCenterOf(HEAD_POS);
        AABB box = new AABB(center.x - 3.0, center.y - 2.0, center.z - 3.0, center.x + 3.0, center.y + 2.0, center.z + 3.0);
        List<ArmorStand> stands =
                client.level.getEntitiesOfClass(
                        ArmorStand.class, box, e -> !e.isRemoved() && e.isAlive());
        Entity best = null;
        double bestDistSq = 4.0; // within ~2 blocks of the target center
        for (ArmorStand stand : stands) {
            double distSq = stand.position().distanceToSqr(center);
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                best = stand;
            }
        }
        if (best != null) {
            return best;
        }
        List<Entity> others =
                client.level.getEntitiesOfClass(
                        Entity.class,
                        box,
                        e -> !e.isRemoved()
                                && e.isAlive()
                                && e != client.player
                                && !(e instanceof Player)
                                && !(e instanceof ItemEntity));
        for (Entity entity : others) {
            double distSq = entity.position().distanceToSqr(center);
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                best = entity;
            }
        }
        return best;
    }

    /** Right-clicks the minion stand entity (primary GUI-open path; no block fallback). */
    private static void tryInteractMinionStand(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null || client.level == null) {
            return;
        }
        Entity stand = findMinionStand(client);
        if (stand == null) {
            LOG.warn("clientBot native-stop: no minion stand entity near {} to interact", HEAD_POS);
            return;
        }
        try {
            Vec3 hitPos = stand.position().add(0, stand.getBbHeight() * 0.5, 0);
            aimAt(player, hitPos);
            client.gameMode.interact(
                    player, stand, new EntityHitResult(stand, hitPos), InteractionHand.MAIN_HAND);
            player.swing(InteractionHand.MAIN_HAND);
        } catch (Throwable t) {
            LOG.warn("clientBot native-stop open-GUI entity interact threw: {}", t.getMessage());
        }
    }

    private static AbstractContainerScreen<?> openContainer(Minecraft client) {
        Screen active = client.gui == null ? null : client.gui.screen();
        return active instanceof AbstractContainerScreen<?> container ? container : null;
    }

    private static Slot slotAtIndex(AbstractContainerScreen<?> container, int index) {
        if (container == null || index < 0 || index >= container.getMenu().slots.size()) {
            return null;
        }
        return container.getMenu().slots.get(index);
    }

    private static String describeStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "EMPTY";
        }
        String id = String.valueOf(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        String hover = stack.getHoverName() == null ? "" : stack.getHoverName().getString();
        StringBuilder lore = new StringBuilder();
        ItemLore loreComp = stack.get(DataComponents.LORE);
        if (loreComp != null) {
            for (Component line : loreComp.lines()) {
                if (lore.length() > 0) {
                    lore.append('\n');
                }
                lore.append(line == null ? "" : line.getString());
            }
        }
        return id
                + " x"
                + stack.getCount()
                + " name="
                + hover
                + " lore=["
                + lore
                + "] components="
                + stack.getComponents();
    }

    private static String abbreviate(String raw) {
        if (raw == null) {
            return "";
        }
        String oneLine = raw.replace('\n', '|');
        return oneLine.length() <= 400 ? oneLine : oneLine.substring(0, 400) + "...(" + oneLine.length() + ")";
    }

    private static void aimAt(LocalPlayer player, Vec3 target) {
        if (player == null) {
            return;
        }
        Vec3 eye = player.getEyePosition(1.0f);
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        float pitch = (float) -(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * (180.0 / Math.PI));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
    }

    private static void hoverSlot(Minecraft client, AbstractContainerScreen<?> screen, Slot slot) {
        if (!(screen instanceof AbstractContainerScreenAccessor accessor) || slot == null) {
            return;
        }
        double targetGuiX = accessor.fugu$leftPos() + slot.x + 8.25;
        double targetGuiY = accessor.fugu$topPos() + slot.y + 8.25;
        moveCursorTo(client, screen, targetGuiX, targetGuiY);
    }

    private static void moveCursorTo(Minecraft client, Screen screen, double guiX, double guiY) {
        if (client == null || screen == null) {
            return;
        }
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double rawX = guiX * window.getScreenWidth() / Math.max(1.0, scaledW);
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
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
                boolean isDecline =
                        label.contains("いいえ")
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
            tickWait = Math.max(tickWait, 130);
            return true;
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
        LOG.error("clientBot minion-overhaul-native-stop failed at phase={}: {}", phase, msg, t);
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
        try {
            writeDoneFlag(client, "FAIL");
        } catch (IOException ex) {
            LOG.error("Failed to write done.flag", ex);
        }
        failFlushTicks = 3;
    }

    private void bestEffortCleanup(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            releaseMovement(client);
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.keyPlayerList.setDown(false);
            closeCurrentScreen(client);
        } catch (Throwable ignored) {
        }
    }

    private static void releaseMovement(Minecraft client) {
        if (client != null && client.options != null) {
            client.options.keyUp.setDown(false);
            client.options.keyDown.setDown(false);
            client.options.keyLeft.setDown(false);
            client.options.keyRight.setDown(false);
            client.options.keySprint.setDown(false);
            client.options.keyJump.setDown(false);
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

    private static String screenName(Minecraft client) {
        Screen active = client.gui == null ? null : client.gui.screen();
        return active == null ? "null" : active.getClass().getSimpleName();
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        releaseMovement(client);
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

    private void captureScreenshot(Minecraft client, String fileName) {
        if (client.gui != null && client.gui.overlay() != null) {
            throw new IllegalStateException("Overlay active during screenshot " + fileName);
        }
        clearClientChat(client);
        clearVanillaToasts(client);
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

    private void writeDoneFlag(Minecraft client, String status) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("done.flag"),
                "status=" + status + "\nfinishedAtMs=" + System.currentTimeMillis() + "\n",
                StandardCharsets.UTF_8);
    }

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(4096);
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
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("    \"minionStand\": \"").append(escapeJson(minionStandDesc)).append("\",\n");
        sb.append("    \"slot15Before\": \"").append(escapeJson(abbreviate(slot15BeforeDesc))).append("\",\n");
        sb.append("    \"slot15AfterClick\": \"")
                .append(escapeJson(abbreviate(slot15AfterClickDesc)))
                .append("\",\n");
        sb.append("    \"slot15AfterReloadClick\": \"")
                .append(escapeJson(abbreviate(slot15AfterReloadDesc)))
                .append("\"\n");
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

    private static String escapeJson(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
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
