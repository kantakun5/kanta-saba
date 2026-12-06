package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.pet.PetHudSnapshot;
import dev.fugu.companion.client.pet.PetSnapshot;
import dev.fugu.companion.client.pet.PetSnapshot.PetEntry;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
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
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated real-client screenshot scenario for B-169 Pet Reborn Companion UI, mini HUD, and classic chest GUIs. */
public final class PetUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final int PLAYER_INV_SLOTS = 36;

    private enum Phase {
        JOIN_AND_PREPARE,
        HUD_WORLD_WAIT,
        HUD_WORLD_SHOT,
        TERMINAL_OPEN_WAIT,
        OVERVIEW_SHOT,
        GEAR_TAB_WAIT,
        GEAR_TAB_SHOT,
        SKILL_TAB_WAIT,
        SKILL_TAB_SHOT,
        SOUL_TAB_WAIT,
        SOUL_TAB_SHOT,
        SELECT_ALIVE_FOR_GEAR,
        GEAR_CHEST_WAIT,
        GEAR_CHEST_SHOT,
        CLASSIC_HUB_WAIT,
        CLASSIC_HUB_SHOT,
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
    private boolean lifeModeSent;
    private boolean demoSent;
    private int prepWaitTicks;
    private int failFlushTicks = -1;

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
            case HUD_WORLD_SHOT -> tickHudWorldShot(client, now);
            case TERMINAL_OPEN_WAIT -> tickTerminalOpenWait(client);
            case OVERVIEW_SHOT -> tickOverviewShot(client, now);
            case GEAR_TAB_WAIT -> tickGearTabWait(client);
            case GEAR_TAB_SHOT -> tickGearTabShot(client, now);
            case SKILL_TAB_WAIT -> tickSkillTabWait(client);
            case SKILL_TAB_SHOT -> tickSkillTabShot(client, now);
            case SOUL_TAB_WAIT -> tickSoulTabWait(client);
            case SOUL_TAB_SHOT -> tickSoulTabShot(client, now);
            case SELECT_ALIVE_FOR_GEAR -> tickSelectAliveForGear(client);
            case GEAR_CHEST_WAIT -> tickGearChestWait(client);
            case GEAR_CHEST_SHOT -> tickGearChestShot(client, now);
            case CLASSIC_HUB_WAIT -> tickClassicHubWait(client);
            case CLASSIC_HUB_SHOT -> tickClassicHubShot(client, now);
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
        PetClientState.get().setHudLocallyEnabled(true);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (!demoSent) {
            sendCommand(client, "pet hud on");
            sendCommand(client, "pet admin demo");
            demoSent = true;
            subTicks = 0;
            tickWait = 20;
            phase = Phase.HUD_WORLD_WAIT;
        }
    }

    private void tickHudWorldWait(Minecraft client) {
        if (!PetClientState.get().shouldRenderHud()) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("PetStatusHudOverlay did not receive active pet HUD packet");
            }
            return;
        }
        PetHudSnapshot hud = PetClientState.get().hudSnapshot();
        hudEntriesObserved = hud.entries().size();
        subTicks = 0;
        tickWait = 4;
        phase = Phase.HUD_WORLD_SHOT;
    }

    private void tickHudWorldShot(Minecraft client, long now) {
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "01-pet-hud-world.png");
        recordPass("pet_hud_world", "entries=" + hudEntriesObserved, now);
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
        if (!PetSnapshot.TAB_OVERVIEW.equals(snap.tab())) {
            clickTabButton(screen, "概要");
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("PetTerminalScreen did not switch to OVERVIEW tab");
            }
            return;
        }
        parkCursorTopLeft(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.OVERVIEW_SHOT;
    }

    private void tickOverviewShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        if (snap.pets().size() < 2) {
            throw new IllegalStateException("Expected >= 2 pets in OVERVIEW, actual=" + snap.pets().size());
        }
        clearVanillaToasts(client);
        parkCursorTopLeft(client);
        captureScreenshot(client, "02-pet-terminal-overview.png");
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
        if (!PetSnapshot.TAB_GEAR.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                clickTabButton(screen, "装備");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("GEAR tab did not load");
            }
            return;
        }
        parkCursorTopLeft(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GEAR_TAB_SHOT;
    }

    private void tickGearTabShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        clearVanillaToasts(client);
        parkCursorTopLeft(client);
        captureScreenshot(client, "03-pet-terminal-gear.png");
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
        if (!PetSnapshot.TAB_SKILL.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                clickTabButton(screen, "スキル");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("SKILL tab did not load");
            }
            return;
        }
        parkCursorTopLeft(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SKILL_TAB_SHOT;
    }

    private void tickSkillTabShot(Minecraft client, long now) {
        PetTerminalScreen screen = requireTerminalScreen(client);
        PetSnapshot snap = PetClientState.get().snapshot();
        clearVanillaToasts(client);
        parkCursorTopLeft(client);
        captureScreenshot(client, "04-pet-terminal-skill.png");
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
        if (!PetSnapshot.TAB_SOUL.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                clickTabButton(screen, "魂");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("SOUL tab did not load");
            }
            return;
        }
        parkCursorTopLeft(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SOUL_TAB_SHOT;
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
        clearVanillaToasts(client);
        parkCursorTopLeft(client);
        captureScreenshot(client, "05-pet-terminal-soul.png");
        recordPass(
                "pet_terminal_soul",
                "soulPets=" + snap.soulPets().size() + " shards=" + snap.reviveShards(),
                now);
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
        parkCursorTopLeft(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.GEAR_CHEST_SHOT;
    }

    private void tickGearChestShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = openChestWithTopSlots(client, 27);
        if (chest == null) {
            throw new IllegalStateException("27-slot pet gear GUI closed before screenshot");
        }
        clearVanillaToasts(client);
        parkCursorTopLeft(client);
        captureScreenshot(client, "06-pet-gear-chest.png");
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
        parkCursorTopLeft(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CLASSIC_HUB_SHOT;
    }

    private void tickClassicHubShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = openChestWithTopSlots(client, 54);
        if (chest == null) {
            throw new IllegalStateException("54-slot /pet classic hub GUI closed before screenshot");
        }
        clearVanillaToasts(client);
        parkCursorTopLeft(client);
        captureScreenshot(client, "07-pet-hub-classic.png");
        recordPass(
                "pet_hub_classic",
                "title="
                        + chest.getTitle().getString()
                        + " slots="
                        + (chest.getMenu().slots.size() - PLAYER_INV_SLOTS),
                now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        closeCurrentScreen(client);
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
        }
        sendCommand(client, "pet admin clear-demo");
        tickWait = 5;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "closed pet screens cleanly", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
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
        if (client == null || client.getConnection() == null) {
            return;
        }
        try {
            if (!client.getConnection().getConnection().isConnected()) {
                return;
            }
            closeCurrentScreen(client);
            if (client.gui != null && client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
            client.getConnection().sendCommand("pet admin clear-demo");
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
