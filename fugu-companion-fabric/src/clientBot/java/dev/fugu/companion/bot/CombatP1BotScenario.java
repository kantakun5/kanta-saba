package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.HintMode;
import dev.fugu.companion.client.combat.CombatClientSettings.Perspective;
import dev.fugu.companion.client.combat.CombatClientSettings.ShoulderSide;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.DummySnapshot;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
import dev.fugu.companion.fabric.client.CombatMenuScreen;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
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
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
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
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated 7-step combat-p1 verification runner executed inside real MC 26.2 client. */
public final class CombatP1BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 120_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final BlockPos DUMMY_BASE_POS = new BlockPos(10000, 149, 10003);

    private enum Phase {
        JOIN_AND_SYNC,
        SELECT_HUNTER_AND_SETUP,
        INVENTORY_OPEN_WAIT,
        INVENTORY_CLICK_WAIT,
        COMBAT_MENU_INTERACT,
        COMBAT_MENU_WAIT_DUMMY_ITEM,
        COMBAT_MENU_RETURN_WAIT,
        MODE_WAIT_LIFE_FOV,
        MODE_WAIT_COMBAT_ENTER,
        MODE_TOGGLE_K_L,
        MODE_WAIT_COMBAT_FOV,
        MODE_WAIT_LIFE_RESTORE,
        MODE_WAIT_COMBAT_RESTORE,
        DIRECT_MENU_WAIT,
        SUPPRESS_PREP_WAIT,
        SUPPRESS_Q_WAIT,
        SUPPRESS_E_WAIT,
        SUPPRESS_F_WAIT,
        DUMMY_EXIT_COMBAT_WAIT,
        DUMMY_SWAP_WAIT,
        DUMMY_APPROACH_PLACE,
        DUMMY_WAIT_SPAWN,
        DUMMY_ENTER_COMBAT_WAIT,
        DUMMY_APPROACH_AIM,
        DUMMY_AIM_WAIT,
        DUMMY_WAIT_BEFORE_HEAVY,
        DUMMY_WAIT_HEAVY_HIT,
        DUMMY_WAIT_BEFORE_SKILL3,
        DUMMY_WAIT_METRICS,
        DUMMY_FINAL_SCREENSHOT_WAIT,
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

    private Phase phase = Phase.JOIN_AND_SYNC;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean fovWaitStarted;
    private boolean finished;
    private boolean sentHunterCommand;
    private boolean sentReturnToLife;
    private boolean sentEnterCombat;
    private boolean combatMenuToastsCleared;
    private int combatKPresses;
    private int beforeDummyItems;
    private int targetDummyHotbarSlot = -1;
    private ArmorStand targetDummy;

    // Recorded metrics
    private int btnX = -1;
    private int btnY = -1;
    private int btnW = -1;
    private int btnH = -1;
    private boolean btnTopPlaced;
    private float lifeFovMeasured = Float.NaN;
    private float combatFovMeasured = Float.NaN;
    private int hitsBeforeHeavy;
    private double dummyDps;
    private double dummyTotal;
    private double dummyMaxHit;
    private int dummyHits;

    public CombatP1BotScenario(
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
                throw new IllegalStateException("Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"combat-p1".equals(scenario)) {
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
            case JOIN_AND_SYNC -> tickJoinAndSync(client, now);
            case SELECT_HUNTER_AND_SETUP -> tickSelectHunterAndSetup(client, now);
            case INVENTORY_OPEN_WAIT -> tickInventoryOpenWait(client);
            case INVENTORY_CLICK_WAIT -> tickInventoryClickWait(client);
            case COMBAT_MENU_INTERACT -> tickCombatMenuInteract(client, now);
            case COMBAT_MENU_WAIT_DUMMY_ITEM -> tickCombatMenuWaitDummyItem(client);
            case COMBAT_MENU_RETURN_WAIT -> tickCombatMenuReturnWait(client, now);
            case MODE_WAIT_LIFE_FOV -> tickModeWaitLifeFov(client);
            case MODE_WAIT_COMBAT_ENTER -> tickModeWaitCombatEnter(client);
            case MODE_TOGGLE_K_L -> tickModeToggleKL(client);
            case MODE_WAIT_COMBAT_FOV -> tickModeWaitCombatFov(client);
            case MODE_WAIT_LIFE_RESTORE -> tickModeWaitLifeRestore(client);
            case MODE_WAIT_COMBAT_RESTORE -> tickModeWaitCombatRestore(client, now);
            case DIRECT_MENU_WAIT -> tickDirectMenuWait(client, now);
            case SUPPRESS_PREP_WAIT -> tickSuppressPrepWait(client);
            case SUPPRESS_Q_WAIT -> tickSuppressQWait(client, now);
            case SUPPRESS_E_WAIT -> tickSuppressEWait(client);
            case SUPPRESS_F_WAIT -> tickSuppressFWait(client, now);
            case DUMMY_EXIT_COMBAT_WAIT -> tickDummyExitCombatWait(client);
            case DUMMY_SWAP_WAIT -> tickDummySwapWait(client);
            case DUMMY_APPROACH_PLACE -> tickDummyApproachPlace(client);
            case DUMMY_WAIT_SPAWN -> tickDummyWaitSpawn(client);
            case DUMMY_ENTER_COMBAT_WAIT -> tickDummyEnterCombatWait(client);
            case DUMMY_APPROACH_AIM -> tickDummyApproachAim(client);
            case DUMMY_AIM_WAIT -> tickDummyAimWait(client);
            case DUMMY_WAIT_BEFORE_HEAVY -> tickDummyWaitBeforeHeavy(client);
            case DUMMY_WAIT_HEAVY_HIT -> tickDummyWaitHeavyHit(client);
            case DUMMY_WAIT_BEFORE_SKILL3 -> tickDummyWaitBeforeSkill3(client);
            case DUMMY_WAIT_METRICS -> tickDummyWaitMetrics(client);
            case DUMMY_FINAL_SCREENSHOT_WAIT -> completeAndStop(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndSync(Minecraft client, long now) {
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
        if (!inArena || !player.getMainHandItem().is(Items.DIAMOND_SWORD)) {
            return;
        }
        recordPass(
                "join_and_sync",
                String.format(
                        Locale.ROOT,
                        "pos=(%.2f,%.2f,%.2f)",
                        player.getX(),
                        player.getY(),
                        player.getZ()),
                now);
        subTicks = 0;
        phase = Phase.SELECT_HUNTER_AND_SETUP;
    }

    private void tickSelectHunterAndSetup(Minecraft client, long now) {
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        if (!"hunter".equalsIgnoreCase(snap.job())) {
            if (!sentHunterCommand) {
                if (client.getConnection() == null) {
                    throw new IllegalStateException("No connection to send /class hunter");
                }
                client.getConnection().sendCommand("class hunter");
                sentHunterCommand = true;
            }
            return;
        }
        long equipped = snap.slots().stream().filter(s -> !s.id().isEmpty()).count();
        if (equipped < 1) {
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
        settings.setHintMode(HintMode.FULL);

        if (CombatHudState.get().isCombatMode()) {
            if (!sentReturnToLife) {
                clickKey(CombatKeyBindings.combatModeKey());
                sentReturnToLife = true;
            }
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        recordPass("select_hunter_and_setup", "job=hunter equippedSlots=" + equipped, now);

        // Step 3 starts: open InventoryScreen
        client.gui.setScreen(new InventoryScreen(client.player));
        tickWait = 6;
        phase = Phase.INVENTORY_OPEN_WAIT;
    }

    private void tickInventoryOpenWait(Minecraft client) {
        Screen screen = client.gui.screen();
        if (!(screen instanceof InventoryScreen)) {
            throw new IllegalStateException("Expected InventoryScreen, got: " + screen);
        }
        Button combatTabBtn = assertButtonVisibleAndInBounds(screen, "戦闘画面");
        btnX = combatTabBtn.getX();
        btnY = combatTabBtn.getY();
        btnW = combatTabBtn.getWidth();
        btnH = combatTabBtn.getHeight();
        int topEdgeLimit = screen.height / 2 - 80;
        btnTopPlaced = btnY < topEdgeLimit;
        if (!btnTopPlaced) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                            "戦闘画面 button expected above inventory top edge (y<%d), got (%d,%d,%dx%d) screen=(%dx%d)",
                            topEdgeLimit,
                            btnX,
                            btnY,
                            btnW,
                            btnH,
                            screen.width,
                            screen.height));
        }

        clearVanillaToasts(client);
        captureScreenshot(client, "01-inventory-combat-tab.png");
        pressButton(combatTabBtn);
        combatMenuToastsCleared = false;
        tickWait = 6;
        phase = Phase.INVENTORY_CLICK_WAIT;
    }

    private void tickInventoryClickWait(Minecraft client) {
        if (!(client.gui.screen() instanceof CombatMenuScreen menu)) {
            throw new IllegalStateException(
                    "Expected CombatMenuScreen after click, got: " + client.gui.screen());
        }
        clearVanillaToasts(client);
        if (!combatMenuToastsCleared) {
            combatMenuToastsCleared = true;
            tickWait = 2;
            return;
        }
        Button autoEquipBtn = assertButtonVisibleAndInBounds(menu, "最強自動装備");
        Button comboMacroBtn = assertButtonVisibleAndInBounds(menu, "コンボマクロ");
        if (buttonsOverlap(autoEquipBtn, comboMacroBtn)) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                            "最強自動装備 (%d,%d,%dx%d) overlaps コンボマクロ (%d,%d,%dx%d)",
                            autoEquipBtn.getX(),
                            autoEquipBtn.getY(),
                            autoEquipBtn.getWidth(),
                            autoEquipBtn.getHeight(),
                            comboMacroBtn.getX(),
                            comboMacroBtn.getY(),
                            comboMacroBtn.getWidth(),
                            comboMacroBtn.getHeight()));
        }
        captureScreenshot(client, "02-combat-menu-3d-pose.png");
        phase = Phase.COMBAT_MENU_INTERACT;
    }

    private void tickCombatMenuInteract(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof CombatMenuScreen menu)) {
            throw new IllegalStateException("Lost CombatMenuScreen: " + client.gui.screen());
        }
        int leftW = Math.min(130, Math.max(102, menu.width / 4));
        int py2 = Math.min(menu.height - 40, 34 + Math.max(104, (menu.height - 74) * 2 / 3));
        double px = 8.0 + leftW * 0.5;
        double py = 34.0 + (py2 - 34.0) * 0.5;
        MouseButtonInfo leftBtn = new MouseButtonInfo(0, 0);
        menu.mouseClicked(new MouseButtonEvent(px, py, leftBtn), false);
        menu.mouseDragged(new MouseButtonEvent(px + 14.0, py + 4.0, leftBtn), 14.0, 4.0);
        menu.mouseReleased(new MouseButtonEvent(px + 14.0, py + 4.0, leftBtn));

        // B-238: the dummy button is now a paid v2 purchase bound to a durable quote
        // (label varies with price/eligibility). Verify it exists, then obtain the test
        // dummy via the admin grant path instead of pressing the purchase button.
        Button giveDummyBtn = findButtonContaining(menu, "訓練かかし");
        if (giveDummyBtn == null) {
            throw new IllegalStateException("CombatMenuScreen missing 訓練かかし button");
        }
        beforeDummyItems = countDummyItems(client.player);
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /combat admin dummy");
        }
        client.getConnection().sendCommand("combat admin dummy " + user);
        subTicks = 0;
        phase = Phase.COMBAT_MENU_WAIT_DUMMY_ITEM;
    }

    private void tickCombatMenuWaitDummyItem(Minecraft client) throws IOException {
        int nowCount = countDummyItems(client.player);
        if (nowCount <= beforeDummyItems) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Dummy item did not increase within 40 ticks (count=" + nowCount + ")");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setLifeFov(70);
        settings.setCombatFov(100);
        verifyCombatProperties(client, 70, 100);

        Screen screen = client.gui.screen();
        Button backBtn = findButtonContaining(screen, "通常インベントリへ戻る");
        if (backBtn == null) {
            throw new IllegalStateException("CombatMenuScreen missing 通常インベントリへ戻る button");
        }
        pressButton(backBtn);
        tickWait = 3;
        phase = Phase.COMBAT_MENU_RETURN_WAIT;
    }

    private void tickCombatMenuReturnWait(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof InventoryScreen)) {
            throw new IllegalStateException(
                    "Expected InventoryScreen after back click, got: " + client.gui.screen());
        }
        client.gui.setScreen(null);
        recordPass(
                "inventory_and_combat_menu",
                String.format(
                        Locale.ROOT,
                        "btn=(%d,%d,%dx%d) topEdge=%s dummyItems=%d",
                        btnX,
                        btnY,
                        btnW,
                        btnH,
                        btnTopPlaced,
                        countDummyItems(client.player)),
                now);

        // Step 4 starts: LIFE + FIRST_PERSON
        client.options.setCameraType(CameraType.FIRST_PERSON);
        tickWait = 12;
        phase = Phase.MODE_WAIT_LIFE_FOV;
    }

    private void tickModeWaitLifeFov(Minecraft client) {
        if (CombatHudState.get().isCombatMode()) {
            throw new IllegalStateException("Expected LIFE mode in step 4");
        }
        if (client.options.getCameraType() != CameraType.FIRST_PERSON) {
            throw new IllegalStateException(
                    "Expected FIRST_PERSON in LIFE, got: " + client.options.getCameraType());
        }
        lifeFovMeasured = client.gameRenderer.mainCamera().getFov();
        if (lifeFovMeasured < 65f || lifeFovMeasured > 75f) {
            throw new IllegalStateException(
                    "LIFE FOV out of [65, 75]: " + lifeFovMeasured);
        }
        captureScreenshot(client, "03-life-mode-hud.png");
        clickKey(CombatKeyBindings.combatModeKey());
        subTicks = 0;
        phase = Phase.MODE_WAIT_COMBAT_ENTER;
    }

    private void tickModeWaitCombatEnter(Minecraft client) {
        if (!CombatHudState.get().isCombatMode()) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to enter COMBAT mode via G key");
            }
            return;
        }
        combatKPresses = 0;
        if (client.options.getCameraType() == CameraType.THIRD_PERSON_BACK) {
            // Ensure K is genuinely exercised even if default lastCombatPerspective was THIRD_PERSON_BACK.
            clickKey(CombatKeyBindings.combatPerspectiveKey());
            combatKPresses = 1;
            tickWait = 2;
        } else {
            clickKey(CombatKeyBindings.combatPerspectiveKey());
            combatKPresses = 1;
            tickWait = 2;
        }
        phase = Phase.MODE_TOGGLE_K_L;
    }

    private void tickModeToggleKL(Minecraft client) {
        if (combatKPresses == 1 && client.options.getCameraType() != CameraType.THIRD_PERSON_BACK) {
            clickKey(CombatKeyBindings.combatPerspectiveKey());
            combatKPresses = 2;
            tickWait = 2;
            return;
        }
        if (client.options.getCameraType() != CameraType.THIRD_PERSON_BACK) {
            throw new IllegalStateException(
                    "Expected THIRD_PERSON_BACK after K, got: " + client.options.getCameraType());
        }
        if (CombatClientSettings.get().lastCombatPerspective() != Perspective.THIRD_PERSON_BACK) {
            throw new IllegalStateException(
                    "Expected lastCombatPerspective=THIRD_PERSON_BACK, got: "
                            + CombatClientSettings.get().lastCombatPerspective());
        }
        clickKey(CombatKeyBindings.combatShoulderKey());
        tickWait = 12;
        phase = Phase.MODE_WAIT_COMBAT_FOV;
    }

    private void tickModeWaitCombatFov(Minecraft client) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "L opened unexpected screen in COMBAT: " + client.gui.screen());
        }
        if (CombatClientSettings.get().shoulderSide() != ShoulderSide.LEFT) {
            throw new IllegalStateException(
                    "Expected shoulderSide=LEFT after L, got: "
                            + CombatClientSettings.get().shoulderSide());
        }
        combatFovMeasured = client.gameRenderer.mainCamera().getFov();
        if (combatFovMeasured < 94f || combatFovMeasured > 106f) {
            throw new IllegalStateException(
                    "COMBAT FOV out of [94, 106]: " + combatFovMeasured);
        }
        if (combatFovMeasured - lifeFovMeasured < 20f) {
            throw new IllegalStateException(
                    "Expected combatFov - lifeFov >= 20, got life="
                            + lifeFovMeasured
                            + " combat="
                            + combatFovMeasured);
        }
        captureScreenshot(client, "04-combat-mode-3rdperson-hud.png");
        clickKey(CombatKeyBindings.combatModeKey());
        subTicks = 0;
        fovWaitStarted = false;
        phase = Phase.MODE_WAIT_LIFE_RESTORE;
    }

    private void tickModeWaitLifeRestore(Minecraft client) {
        if (CombatHudState.get().isCombatMode()) {
            subTicks++;
            if (subTicks == 35 || subTicks == 65) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 95) {
                throw new IllegalStateException("Failed to return to LIFE mode via G");
            }
            return;
        }
        if (!fovWaitStarted) {
            fovWaitStarted = true;
            tickWait = 12;
            return;
        }
        if (client.options.getCameraType() != CameraType.FIRST_PERSON) {
            throw new IllegalStateException(
                    "Expected FIRST_PERSON restored in LIFE, got: " + client.options.getCameraType());
        }
        float restoredLifeFov = client.gameRenderer.mainCamera().getFov();
        if (restoredLifeFov < 65f || restoredLifeFov > 75f) {
            throw new IllegalStateException(
                    "Restored LIFE FOV out of [65, 75]: " + restoredLifeFov);
        }
        clickKey(CombatKeyBindings.combatModeKey());
        subTicks = 0;
        fovWaitStarted = false;
        phase = Phase.MODE_WAIT_COMBAT_RESTORE;
    }

    private void tickModeWaitCombatRestore(Minecraft client, long now) {
        if (!CombatHudState.get().isCombatMode()) {
            subTicks++;
            if (subTicks == 35 || subTicks == 65) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 95) {
                throw new IllegalStateException("Failed to re-enter COMBAT mode via G");
            }
            return;
        }
        if (!fovWaitStarted) {
            fovWaitStarted = true;
            tickWait = 12;
            return;
        }
        if (client.options.getCameraType() != CameraType.THIRD_PERSON_BACK) {
            throw new IllegalStateException(
                    "Expected THIRD_PERSON_BACK auto-restored in COMBAT, got: "
                            + client.options.getCameraType());
        }
        float restoredCombatFov = client.gameRenderer.mainCamera().getFov();
        if (restoredCombatFov < 94f || restoredCombatFov > 106f) {
            throw new IllegalStateException(
                    "Restored COMBAT FOV out of [94, 106]: " + restoredCombatFov);
        }
        recordPass(
                "mode_perspective_fov_memory",
                String.format(
                        Locale.ROOT,
                        "lifeFov=%.2f combatFov=%.2f shoulder=LEFT",
                        lifeFovMeasured,
                        combatFovMeasured),
                now);

        // Step 5 starts: press I in COMBAT mode
        clickKey(CombatKeyBindings.combatMenuKey());
        subTicks = 0;
        tickWait = 3;
        phase = Phase.DIRECT_MENU_WAIT;
    }

    private void tickDirectMenuWait(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof CombatMenuScreen)) {
            subTicks++;
            if ((subTicks == 5 || subTicks == 12) && client.gui.screen() == null) {
                clickKey(CombatKeyBindings.combatMenuKey());
            }
            if (subTicks > 20) {
                throw new IllegalStateException(
                        "Expected CombatMenuScreen via I in COMBAT, got: " + client.gui.screen());
            }
            return;
        }
        if (!CombatHudState.get().isCombatMode()) {
            throw new IllegalStateException("Combat mode dropped when pressing I");
        }
        client.gui.setScreen(null);
        recordPass("direct_menu_keeps_combat_mode", "menu=CombatMenuScreen mode=COMBAT", now);

        // Step 6 starts: vanilla suppression in COMBAT
        LocalPlayer player = client.player;
        player.getInventory().setSelectedSlot(0);
        if (!player.getMainHandItem().is(Items.DIAMOND_SWORD)) {
            throw new IllegalStateException("Slot 0 must hold diamond_sword, got: " + player.getMainHandItem());
        }
        if (!player.getOffhandItem().isEmpty()) {
            throw new IllegalStateException("Offhand must be empty before Q/E/F check, got: " + player.getOffhandItem());
        }
        player.setXRot(-15f);
        player.setYRot(0f);
        player.setYHeadRot(0f);
        tickWait = 2;
        phase = Phase.SUPPRESS_PREP_WAIT;
    }

    private void tickSuppressPrepWait(Minecraft client) {
        clickRawKey(GLFW.GLFW_KEY_Q);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SUPPRESS_Q_WAIT;
    }

    private void tickSuppressQWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (!player.getMainHandItem().is(Items.DIAMOND_SWORD)) {
            throw new IllegalStateException("Q dropped or changed diamond_sword in COMBAT mode");
        }
        if (CombatHudState.get().remainingCdMs(0, now) <= 0L) {
            subTicks++;
            if (subTicks <= 8) {
                return;
            }
            throw new IllegalStateException("Skill 0 cooldown did not activate after Q");
        }
        clickRawKey(GLFW.GLFW_KEY_E);
        tickWait = 4;
        phase = Phase.SUPPRESS_E_WAIT;
    }

    private void tickSuppressEWait(Minecraft client) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "E opened screen during COMBAT mode: " + client.gui.screen());
        }
        clickRawKey(GLFW.GLFW_KEY_F);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SUPPRESS_F_WAIT;
    }

    private void tickSuppressFWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (!player.getMainHandItem().is(Items.DIAMOND_SWORD) || !player.getOffhandItem().isEmpty()) {
            throw new IllegalStateException(
                    "F swapped mainhand/offhand during COMBAT mode: main="
                            + player.getMainHandItem()
                            + " off="
                            + player.getOffhandItem());
        }
        if (CombatHudState.get().dodgeRemainMs(now) <= 0L) {
            subTicks++;
            if (subTicks <= 8) {
                return;
            }
            throw new IllegalStateException("Dodge cooldown did not activate after F");
        }
        recordPass("vanilla_suppression_in_combat", "Q/E/F suppressed vanilla & triggered skills", now);

        // Step 7 starts: switch to LIFE to place training dummy
        clickKey(CombatKeyBindings.combatModeKey());
        subTicks = 0;
        phase = Phase.DUMMY_EXIT_COMBAT_WAIT;
    }

    private void tickDummyExitCombatWait(Minecraft client) {
        if (CombatHudState.get().isCombatMode()) {
            subTicks++;
            if (subTicks == 35 || subTicks == 65) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 95) {
                throw new IllegalStateException("Failed to return to LIFE mode for dummy placement");
            }
            return;
        }
        LocalPlayer player = client.player;
        int dummySlot = findDummyItemSlot(player);
        if (dummySlot < 0) {
            throw new IllegalStateException("No 訓練かかし item found in inventory");
        }
        if (dummySlot <= 8) {
            player.getInventory().setSelectedSlot(dummySlot);
            targetDummyHotbarSlot = dummySlot;
            tickWait = 2;
            subTicks = 0;
            phase = Phase.DUMMY_APPROACH_PLACE;
            return;
        }
        int hotbarTarget = findEmptyHotbarSlot(player);
        int menuSlotIdx = findMenuSlotForInventoryIndex(player, dummySlot);
        client.gameMode.handleContainerInput(
                player.inventoryMenu.containerId,
                menuSlotIdx,
                hotbarTarget,
                ContainerInput.SWAP,
                player);
        targetDummyHotbarSlot = hotbarTarget;
        tickWait = 3;
        phase = Phase.DUMMY_SWAP_WAIT;
    }

    private void tickDummySwapWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (!isDummyItemStack(player.getInventory().getItem(targetDummyHotbarSlot))) {
            throw new IllegalStateException(
                    "Failed to move dummy item to hotbar slot " + targetDummyHotbarSlot);
        }
        player.getInventory().setSelectedSlot(targetDummyHotbarSlot);
        tickWait = 2;
        subTicks = 0;
        phase = Phase.DUMMY_APPROACH_PLACE;
    }

    private void tickDummyApproachPlace(Minecraft client) {
        LocalPlayer player = client.player;
        Vec3 placePos = new Vec3(10000.5, 150.0, 10003.5);
        double dist = player.getEyePosition().distanceTo(placePos);
        if (dist > 3.6 && subTicks < 40) {
            aimAt(player, placePos);
            client.options.keyUp.setDown(true);
            subTicks++;
            return;
        }
        client.options.keyUp.setDown(false);
        aimAt(player, placePos);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(placePos, Direction.UP, DUMMY_BASE_POS, false));
        subTicks = 0;
        phase = Phase.DUMMY_WAIT_SPAWN;
    }

    private void tickDummyWaitSpawn(Minecraft client) {
        LocalPlayer player = client.player;
        ArmorStand found = findNearestDummyEntity(client, player);
        if (found == null) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Training dummy ArmorStand did not spawn within 40 ticks");
            }
            return;
        }
        targetDummy = found;
        player.getInventory().setSelectedSlot(0);
        sentEnterCombat = false;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.DUMMY_ENTER_COMBAT_WAIT;
    }

    private void tickDummyEnterCombatWait(Minecraft client) {
        if (!sentEnterCombat) {
            clickKey(CombatKeyBindings.combatModeKey());
            sentEnterCombat = true;
            subTicks = 0;
            return;
        }
        if (!CombatHudState.get().isCombatMode()) {
            subTicks++;
            // CombatModeService enforces 3s switch CD while inCombat is active after dodge.
            if (subTicks == 65) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 95) {
                throw new IllegalStateException("Failed to enter COMBAT mode before attacking dummy");
            }
            return;
        }
        subTicks = 0;
        phase = Phase.DUMMY_APPROACH_AIM;
    }

    private void tickDummyApproachAim(Minecraft client) {
        LocalPlayer player = client.player;
        if (targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Training dummy disappeared before attack");
        }
        Vec3 center = new Vec3(targetDummy.getX(), targetDummy.getY() + 1.0, targetDummy.getZ());
        double eyeDist = player.getEyePosition().distanceTo(center);
        if (eyeDist > 2.6 && subTicks < 40) {
            aimAt(player, center);
            client.options.keyUp.setDown(true);
            client.options.keyDown.setDown(false);
            subTicks++;
            return;
        }
        if (eyeDist < 1.1 && subTicks < 40) {
            aimAt(player, center);
            client.options.keyUp.setDown(false);
            client.options.keyDown.setDown(true);
            subTicks++;
            return;
        }
        client.options.keyUp.setDown(false);
        client.options.keyDown.setDown(false);
        aimAt(player, center);
        tickWait = 3;
        phase = Phase.DUMMY_AIM_WAIT;
    }

    private void tickDummyAimWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Training dummy removed before melee");
        }
        Vec3 center = new Vec3(targetDummy.getX(), targetDummy.getY() + 1.0, targetDummy.getZ());
        aimAt(player, center);
        if (!(client.hitResult instanceof EntityHitResult entityHit)
                || entityHit.getEntity() != targetDummy) {
            LOG.warn("hitResult before attack is {}, expected dummy", client.hitResult);
        }
        client.gameMode.attack(player, targetDummy);
        player.swing(InteractionHand.MAIN_HAND);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.DUMMY_WAIT_BEFORE_HEAVY;
    }

    private void tickDummyWaitBeforeHeavy(Minecraft client) {
        if (targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Training dummy removed before HEAVY");
        }
        LocalPlayer player = client.player;
        Vec3 center = new Vec3(targetDummy.getX(), targetDummy.getY() + 1.0, targetDummy.getZ());
        aimAt(player, center);
        DummySnapshot dummy =
                CombatHudState.get().snapshot().map(CombatStateSnapshot::dummy).orElse(DummySnapshot.EMPTY);
        if (dummy.hits() < 1) {
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException(
                        "Initial melee hit did not register within 20 ticks (hits=" + dummy.hits() + ")");
            }
            return;
        }
        hitsBeforeHeavy = dummy.hits();
        KeyMapping.click(InputConstants.Type.MOUSE.getOrCreate(GLFW.GLFW_MOUSE_BUTTON_RIGHT));
        subTicks = 0;
        tickWait = 2;
        phase = Phase.DUMMY_WAIT_HEAVY_HIT;
    }

    private void tickDummyWaitHeavyHit(Minecraft client) {
        if (targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Training dummy removed during HEAVY verification");
        }
        LocalPlayer player = client.player;
        Vec3 center = new Vec3(targetDummy.getX(), targetDummy.getY() + 1.0, targetDummy.getZ());
        aimAt(player, center);
        DummySnapshot dummy =
                CombatHudState.get().snapshot().map(CombatStateSnapshot::dummy).orElse(DummySnapshot.EMPTY);
        if (dummy.hits() <= hitsBeforeHeavy) {
            subTicks++;
            if (subTicks > 25) {
                throw new IllegalStateException(
                        "HEAVY right-click did not increase dummy hits within 25 ticks (before="
                                + hitsBeforeHeavy
                                + ", now="
                                + dummy.hits()
                                + ")");
            }
            return;
        }
        tickWait = 2;
        phase = Phase.DUMMY_WAIT_BEFORE_SKILL3;
    }

    private void tickDummyWaitBeforeSkill3(Minecraft client) {
        LocalPlayer player = client.player;
        Vec3 center = new Vec3(targetDummy.getX(), targetDummy.getY() + 1.0, targetDummy.getZ());
        aimAt(player, center);
        clickKey(CombatKeyBindings.combatSkill3Key());
        client.gameMode.attack(player, targetDummy);
        player.swing(InteractionHand.MAIN_HAND);
        subTicks = 0;
        phase = Phase.DUMMY_WAIT_METRICS;
    }

    private void tickDummyWaitMetrics(Minecraft client) {
        if (targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Training dummy was removed (possible recovery bug)");
        }
        DummySnapshot dummy = CombatHudState.get().snapshot().map(CombatStateSnapshot::dummy).orElse(DummySnapshot.EMPTY);
        if (!dummy.active() || dummy.dps5s() <= 0.0 || dummy.total() <= 0.0 || dummy.hits() < 3) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        String.format(
                                Locale.ROOT,
                                "Dummy metrics not satisfied within 40 ticks (need hits>=3): active=%s dps=%.2f total=%.2f hits=%d",
                                dummy.active(),
                                dummy.dps5s(),
                                dummy.total(),
                                dummy.hits()));
            }
            return;
        }
        dummyDps = dummy.dps5s();
        dummyTotal = dummy.total();
        dummyMaxHit = dummy.maxHit();
        dummyHits = dummy.hits();
        tickWait = 4;
        phase = Phase.DUMMY_FINAL_SCREENSHOT_WAIT;
    }

    private void completeAndStop(Minecraft client, long now) throws IOException {
        if (targetDummy == null || targetDummy.isRemoved()) {
            throw new IllegalStateException("Training dummy removed before final screenshot");
        }
        // Capture screenshot then wait one more tick on screenshotInFlight before writing report.
        if (screenshots.stream().noneMatch(s -> "05-combat-dummy-dps-hud.png".equals(s.name()))) {
            captureScreenshot(client, "05-combat-dummy-dps-hud.png");
            return;
        }
        recordPass(
                "dummy_place_combat_dps_hud",
                String.format(
                        Locale.ROOT,
                        "dps=%.2f total=%.2f maxHit=%.2f hits=%d",
                        dummyDps,
                        dummyTotal,
                        dummyMaxHit,
                        dummyHits),
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        releaseMovementKeys(client);
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        stepResults.add(new StepResult(phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        shutdownClient(client);
    }

    private static void shutdownClient(Minecraft client) {
        releaseMovementKeys(client);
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

    private static void releaseMovementKeys(Minecraft client) {
        if (client != null && client.options != null) {
            client.options.keyUp.setDown(false);
            client.options.keyDown.setDown(false);
        }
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
        sb.append("    \"lifeFov\": ").append(formatFloatOrNull(lifeFovMeasured)).append(",\n");
        sb.append("    \"combatFov\": ").append(formatFloatOrNull(combatFovMeasured)).append(",\n");
        sb.append("    \"buttonBounds\": { \"x\": ")
                .append(btnX)
                .append(", \"y\": ")
                .append(btnY)
                .append(", \"width\": ")
                .append(btnW)
                .append(", \"height\": ")
                .append(btnH)
                .append(" },\n");
        sb.append("    \"dummyDps\": ").append(String.format(Locale.ROOT, "%.3f", dummyDps)).append(",\n");
        sb.append("    \"dummyTotal\": ").append(String.format(Locale.ROOT, "%.3f", dummyTotal)).append(",\n");
        sb.append("    \"dummyMaxHit\": ").append(String.format(Locale.ROOT, "%.3f", dummyMaxHit)).append(",\n");
        sb.append("    \"dummyHits\": ").append(dummyHits).append("\n");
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

    private static void verifyCombatProperties(Minecraft client, int expectedLife, int expectedCombat)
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
        if (!String.valueOf(expectedLife).equals(p.getProperty("lifeFov"))) {
            throw new IllegalStateException(
                    "combat.properties lifeFov expected " + expectedLife + " got " + p.getProperty("lifeFov"));
        }
        if (!String.valueOf(expectedCombat).equals(p.getProperty("combatFov"))) {
            throw new IllegalStateException(
                    "combat.properties combatFov expected " + expectedCombat + " got " + p.getProperty("combatFov"));
        }
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        Button declineBtn = findPackDeclineButton(active);
        if (declineBtn != null) {
            pressButton(declineBtn);
        } else {
            active.onClose();
            if (client.gui.screen() == active) {
                client.gui.setScreen(null);
            }
        }
        LOG.info("Dismissed PackConfirmScreen at phase={}", phase);
        tickWait = Math.max(tickWait, 2);
        return true;
    }

    private static Button findPackDeclineButton(Screen screen) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ")
                        || label.contains("拒否")
                        || label.contains("no")
                        || label.contains("decline")
                        || label.contains("キャンセル")
                        || label.contains("cancel")) {
                    return button;
                }
            }
        }
        return null;
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static Button assertButtonVisibleAndInBounds(Screen screen, String needle) {
        Button button = findButtonContaining(screen, needle);
        if (button == null) {
            throw new IllegalStateException(
                    screen.getClass().getSimpleName() + " missing " + needle + " button");
        }
        if (!button.visible || !button.active) {
            throw new IllegalStateException(
                    needle
                            + " button not visible/active: visible="
                            + button.visible
                            + " active="
                            + button.active);
        }
        if (button.getWidth() <= 0
                || button.getHeight() <= 0
                || button.getX() < 0
                || button.getY() < 0
                || button.getRight() > screen.width
                || button.getBottom() > screen.height) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                            "%s button out of screen bounds: (%d,%d,%dx%d) screen=(%dx%d)",
                            needle,
                            button.getX(),
                            button.getY(),
                            button.getWidth(),
                            button.getHeight(),
                            screen.width,
                            screen.height));
        }
        return button;
    }

    private static boolean buttonsOverlap(Button a, Button b) {
        return a.getX() < b.getRight()
                && a.getRight() > b.getX()
                && a.getY() < b.getBottom()
                && a.getBottom() > b.getY();
    }

    private static Button findButtonContaining(Screen screen, String needle) {
        if (screen == null) {
            return null;
        }
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button
                    && button.getMessage().getString().contains(needle)) {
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

    private static void clickKey(KeyMapping mapping) {
        KeyMapping.click(mapping.getDefaultKey());
    }

    private static void clickRawKey(int glfwKey) {
        KeyMapping.click(InputConstants.Type.KEYSYM.getOrCreate(glfwKey));
    }

    private static int countDummyItems(LocalPlayer player) {
        if (player == null) {
            return 0;
        }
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

    private static int findEmptyHotbarSlot(LocalPlayer player) {
        for (int i = 1; i <= 8; i++) {
            if (player.getInventory().getItem(i).isEmpty()) {
                return i;
            }
        }
        return 8;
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

    private static String formatFloatOrNull(float val) {
        return Float.isFinite(val) ? String.format(Locale.ROOT, "%.3f", val) : "null";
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
