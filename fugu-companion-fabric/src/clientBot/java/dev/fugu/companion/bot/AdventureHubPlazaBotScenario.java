package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.fabric.client.guide.AdventureGuideScreen;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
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
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Real-client scenario for B-304 "冒険者広場" (adventure hub plaza).
 *
 * <p>Flow: join in the survival arena, cast {@code /hub} into {@code fugu_hub}, then capture
 * the seven district viewpoints from fixed {@code PlazaBlueprint} viewpoints (central lobby,
 * north traders, east kitchen/fishing/alchemy, west dojo, south pet ranch, south lounge
 * tables, south stage/gacha/cointoss), return via
 * {@code /hub back} (with an OP teleport fallback recorded as a NOTE), then shoot the
 * {@code /guide} chest top (slot 50 plaza entry), the Companion {@code /guide ui} screen
 * (hub button visible; pressing it must not force-close the screen), and {@code /menu}
 * on the adventure tab. PASS requires every screenshot plus the slot-50 / hub-button /
 * screen-stays-open evidence and {@code fuguErrors == 0}.
 */
public final class AdventureHubPlazaBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 540_000L;
    private static final int SCREEN_WAIT_TICKS = 300;
    private static final int HUB_ARRIVAL_WAIT_TICKS = 600;
    /** GuideChestGui TOP_PLAZA_SLOT (fugu-player-ux): the plaza entry on the chest top. */
    private static final int GUIDE_CHEST_PLAZA_SLOT = 50;
    private static final String GUIDE_CHEST_PLAZA_TEXT = "冒険者広場へ行く";
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Y = 150.0;
    private static final double ARENA_Z = 10000.5;

    /** One district viewpoint. Yaw uses Minecraft convention (0=south, 90=west, 180=north, 270=east). */
    private record ShotPlan(String file, double x, double y, double z, float yaw, float pitch, int fov) {}

    private static final List<ShotPlan> DISTRICT_PLANS = List.of(
            // 01 central lobby: off-axis east-south-east viewpoint so menu_guide
            // (135.9 deg), earning_guide (157.8 deg), survival_spawn_gate (164.1 deg),
            // trial_kit (170.4 deg) and rtp_info (180.9 deg) never overlap on the X=0 axis.
            new ShotPlan("01-central-lobby.png", 6.2, 65.0, 6.5, 164.0f, 2.0f, 92),
            // 02 north traders: close viewpoint (herbalist ~7.7m, ore merchant ~12.2m,
            // food merchant ~13.0m) so the 3D merchant models and stall sign text are legible.
            new ShotPlan("02-north-traders.png", -9.5, 65.0, -35.2, 172.0f, -7.0f, 85),
            // 03 east: west-northwest viewpoint, wide FOV so the pond (ahead), alchemy
            // furnace (left) and cooking row + workshop row (right) share one frame.
            new ShotPlan("03-east-kitchen-fishing-alchemy.png", 18.5, 65.0, -14.5, 292.0f, 3.0f, 100),
            // 04 west dojo: faces west-southwest; combat_class dojo board is a 6.3m
            // close-up on the right against the clean west wall (no north-trader stall
            // signs behind it), with all 3 dummies separated at 54.5/68.2/77.5 deg left-center.
            new ShotPlan("04-west-training-dojo.png", -21.5, 65.0, -21.5, 81.0f, 2.0f, 86),
            // 05 south-east: centers all 3 enclosures so the 【熱帯魚水槽】 sign on the
            // left is never clipped at the screen edge.
            new ShotPlan("05-south-lounge-pet-ranch.png", 47.5, 65.0, 24.5, 12.0f, 4.0f, 92),
            // 05b south-east of the lounge grid (z=48.5) looking west-northwest:
            // z=48.5 gives a clear 64.7-deg frontal view of the south-facing
            // DARTS board at 21.0m on the left plus all 6 floor tables separated
            // by >= 5.1 deg across 142.0..192.3 deg and >= 5.7 deg clear of the street lamp.
            new ShotPlan("05b-south-lounge-tables.png", -28.5, 65.0, 48.5, 154.0f, 6.0f, 92),
            // 05c south: music stage (x=8, z=42 at -36.2 deg left, 24.4m), gacha altar
            // (x=-12, z=36 at +18.2 deg center-right, 20.8m) and cointoss table
            // (x=-12, z=28 at +36.1 deg right, 15.0m, 17.9 deg from gacha) in one frame.
            new ShotPlan("05c-south-stage-gacha-cointoss.png", 0.5, 65.0, 19.5, 17.0f, 3.0f, 88));

    private enum Phase {
        WAIT_JOIN,
        HUB_SEND,
        HUB_WAIT,
        TP_SEND,
        TP_WAIT,
        DISTRICT_SHOT,
        HUB_BACK_SEND,
        HUB_BACK_WAIT,
        ARENA_FALLBACK_WAIT,
        GUIDE_CHEST_SEND,
        GUIDE_CHEST_WAIT,
        GUIDE_CHEST_SHOT,
        CLOSE1,
        GUIDE_UI_SEND,
        GUIDE_UI_WAIT,
        GUIDE_UI_SHOT,
        GUIDE_UI_HUB_PRESS,
        GUIDE_UI_HUB_WAIT,
        CLOSE2,
        MENU_SEND,
        MENU_WAIT,
        MENU_SHOT,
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

    private Phase phase = Phase.WAIT_JOIN;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private int failFlushTicks = -1;

    private int planIndex;
    private boolean hubArrivalOk;
    private final boolean[] districtOk = new boolean[DISTRICT_PLANS.size()];
    private boolean hubBackOk;
    private boolean hubBackFallbackUsed;
    private boolean guideChestOk;
    private boolean guideSlot50Ok;
    private String guideSlot50Name = "";
    private boolean guideUiOk;
    private boolean hubButtonVisibleOk;
    private boolean hubScreenStayedOpenOk;
    private boolean menuOk;
    private String menuTab = "";
    private int fuguErrors;
    private boolean packLoaded;
    private boolean packAccepted;
    private int packWaitTicks;
    private int overlayClearTicks;
    /** Set once the cursor has been parked for the pending shot in {@link #tickShot}. */
    private boolean cursorParkedForShot;

    public AdventureHubPlazaBotScenario(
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
            // Same gate as FishingUiBotScenario: only once the pack has been confirmed
            // loaded (packLoaded is set in tickWaitJoin), hold every phase while a
            // loading overlay is active or the pack is (re)loading, then settle 40 ticks
            // after the overlay clears before any screenshot phase proceeds. Before
            // packLoaded this gate stays inactive, so tickWaitJoin can still run and
            // acceptPackConfirmIfOpen above can fire before the server pack is even sent.
            if (packLoaded && phase != Phase.FINISH && phase != Phase.DONE) {
                if (client.gui.overlay() != null || !isUnifiedResourcePackLoaded(client)) {
                    overlayClearTicks = 0;
                    return;
                }
                if (overlayClearTicks < 40) {
                    overlayClearTicks++;
                    return;
                }
            }
            if (!"adventure-hub-plaza".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            fuguErrors++;
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (finished) {
            return;
        }
        fuguErrors++;
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case WAIT_JOIN -> tickWaitJoin(client, now);
            case HUB_SEND -> {
                sendCommand(client, "hub");
                recordPass("hub_cast_send", "command=hub (3s still cast)", now);
                subTicks = 0;
                tickWait = 3;
                phase = Phase.HUB_WAIT;
            }
            case HUB_WAIT -> tickHubWait(client, now);
            case TP_SEND -> tickTpSend(client, now);
            case TP_WAIT -> tickTpWait(client, now);
            case DISTRICT_SHOT -> tickDistrictShot(client, now);
            case HUB_BACK_SEND -> {
                restoreFov(client);
                sendCommand(client, "hub back");
                recordPass("hub_back_send", "command=hub back", now);
                subTicks = 0;
                tickWait = 3;
                phase = Phase.HUB_BACK_WAIT;
            }
            case HUB_BACK_WAIT -> tickHubBackWait(client, now);
            case ARENA_FALLBACK_WAIT -> tickArenaFallbackWait(client, now);
            case GUIDE_CHEST_SEND -> tickSend(client, "guide", Phase.GUIDE_CHEST_WAIT);
            case GUIDE_CHEST_WAIT -> tickWaitContainer(client, now,
                    () -> {
                        guideChestOk = true;
                        if (client.gui.screen() instanceof AbstractContainerScreen<?> chest) {
                            guideSlot50Name = slotDisplayName(chest, GUIDE_CHEST_PLAZA_SLOT);
                            guideSlot50Ok = guideSlot50Name.contains(GUIDE_CHEST_PLAZA_TEXT);
                        }
                        recordPass("guide_chest_open",
                                "screen=container slot50=" + guideSlot50Name, now);
                        phase = Phase.GUIDE_CHEST_SHOT;
                    },
                    "guide chest GUI");
            case GUIDE_CHEST_SHOT -> tickShot(client, now, "06-guide-chest-slot50.png",
                    () -> guideChestOk = true, "guide_chest_slot50", Phase.CLOSE1);
            case CLOSE1 -> tickClose(client, Phase.GUIDE_UI_SEND);
            case GUIDE_UI_SEND -> tickSend(client, "guide ui", Phase.GUIDE_UI_WAIT);
            case GUIDE_UI_WAIT -> tickWaitGuideScreen(client, now);
            case GUIDE_UI_SHOT -> tickShot(client, now, "07-companion-guide-hub-button.png",
                    () -> guideUiOk = true, "guide_ui_hub_button", Phase.GUIDE_UI_HUB_PRESS);
            case GUIDE_UI_HUB_PRESS -> tickHubPress(client, now);
            case GUIDE_UI_HUB_WAIT -> tickHubPressWait(client, now);
            case CLOSE2 -> tickClose(client, Phase.MENU_SEND);
            case MENU_SEND -> tickMenuSend(client);
            case MENU_WAIT -> tickWaitMenu(client, now);
            case MENU_SHOT -> tickShot(client, now, "08-menu-adventure-hub-entry.png",
                    () -> menuOk = true, "menu_adventure_tab", Phase.FINISH);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // ------------------------------------------------------------------ phases

    private void tickWaitJoin(Minecraft client, long now) {
        if (client.level == null || client.player == null) {
            subTicks++;
            if (subTicks > 600) {
                throw new IllegalStateException("Timed out waiting to join the world");
            }
            return;
        }
        if (client.gui.screen() != null) {
            // Auto welcome (or another first-join screen) — dismiss and keep waiting for a
            // clean game view before sending commands.
            if (++subTicks > 20) {
                closeCurrentScreen(client);
                subTicks = 0;
            }
            return;
        }
        // Wait for the server resource pack (accepted in acceptPackConfirmIfOpen) to finish
        // reloading before any screenshot: without it every custom model/texture is the
        // purple-black checker. acceptPackConfirmIfOpen runs before runTick in onEndTick,
        // so a PackConfirm screen is accepted even while this guard holds the tick.
        if (!isUnifiedResourcePackLoaded(client)) {
            packWaitTicks++;
            if (packWaitTicks % 100 == 0) {
                LOG.info(
                        "Waiting for FuguUnifiedPack.zip resource reload (ticks={}, packAccepted={})",
                        packWaitTicks,
                        packAccepted);
            }
            if (packWaitTicks > 1200) {
                throw new IllegalStateException(
                        "FuguUnifiedPack.zip resource pack did not load within 1200 ticks (missing fugu_fishing:textures/item/fish_funa.png or overlay active, packAccepted="
                                + packAccepted
                                + ", overlay="
                                + (client.gui.overlay() == null
                                        ? "null"
                                        : client.gui.overlay().getClass().getSimpleName())
                                + ")");
            }
            return;
        }
        if (!packLoaded) {
            packLoaded = true;
            LOG.info("FuguUnifiedPack.zip resource pack loaded in {} ticks", packWaitTicks);
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        recordPass("join", "user=" + user, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.HUB_SEND;
    }

    private void tickHubWait(Minecraft client, long now) {
        if (nearPlazaSpawn(client)) {
            hubArrivalOk = true;
            recordPass("hub_arrival",
                    "pos=" + posText(client) + " (spawn 0.5,65,0.5)", now);
            subTicks = 0;
            tickWait = 40;
            phase = Phase.TP_SEND;
            return;
        }
        if (++subTicks > HUB_ARRIVAL_WAIT_TICKS) {
            throw new IllegalStateException(
                    "Timed out waiting for /hub arrival at plaza spawn (pos=" + posText(client) + ")");
        }
    }

    private void tickTpSend(Minecraft client, long now) {
        ShotPlan plan = DISTRICT_PLANS.get(planIndex);
        applyFov(client, plan.fov());
        sendCommand(client, "tp " + user + " " + plan.x() + " " + plan.y() + " "
                + plan.z() + " " + plan.yaw() + " " + plan.pitch());
        subTicks = 0;
        tickWait = 3;
        phase = Phase.TP_WAIT;
    }

    private void tickTpWait(Minecraft client, long now) {
        ShotPlan plan = DISTRICT_PLANS.get(planIndex);
        if (nearPosition(client, plan.x(), plan.y(), plan.z(), 1.8)) {
            if (client.player != null) {
                client.player.setYRot(plan.yaw());
                client.player.setXRot(plan.pitch());
            }
            recordPass("tp_shotpoint_" + (planIndex + 1),
                    "file=" + plan.file() + " pos=" + posText(client), now);
            subTicks = 0;
            // >=35 ticks of post-teleport settling so chunks and TextDisplay entities
            // (kiosk signs etc.) have rendered before the shot.
            tickWait = 35;
            phase = Phase.DISTRICT_SHOT;
            return;
        }
        if (++subTicks > SCREEN_WAIT_TICKS) {
            throw new IllegalStateException("Timed out teleporting to shot point "
                    + plan.file() + " target=" + plan.x() + "," + plan.y() + "," + plan.z()
                    + " pos=" + posText(client));
        }
    }

    private void tickDistrictShot(Minecraft client, long now) {
        ShotPlan plan = DISTRICT_PLANS.get(planIndex);
        if (!cursorParkedForShot) {
            parkCursorTopLeft(client);
            cursorParkedForShot = true;
            tickWait = 5;
            return;
        }
        cursorParkedForShot = false;
        clearVanillaToasts(client);
        captureScreenshot(client, plan.file());
        districtOk[planIndex] = true;
        recordPass("shot_" + plan.file(),
                "screenshot=" + plan.file() + " pos=" + posText(client)
                        + " yaw=" + (client.player == null ? "?" : client.player.getYRot()), now);
        subTicks = 0;
        tickWait = 2;
        planIndex++;
        phase = planIndex < DISTRICT_PLANS.size() ? Phase.TP_SEND : Phase.HUB_BACK_SEND;
    }

    private void tickHubBackWait(Minecraft client, long now) {
        if (nearPosition(client, ARENA_X, ARENA_Y, ARENA_Z, 3.5)) {
            hubBackOk = true;
            recordPass("hub_back_arrival", "pos=" + posText(client), now);
            subTicks = 0;
            tickWait = 5;
            phase = Phase.GUIDE_CHEST_SEND;
            return;
        }
        if (++subTicks > 400) {
            // Fallback only: the public return path failed, so reposition with an OP
            // teleport. Recorded as a NOTE step; hubBackOk stays false in metrics.
            hubBackFallbackUsed = true;
            recordStep("hub_back_fallback", "NOTE",
                    "/hub back did not arrive within 20s (pos=" + posText(client)
                            + "); falling back to OP tp for the remaining GUI shots", now);
            sendCommand(client, "tp " + user + " " + ARENA_X + " " + ARENA_Y + " " + ARENA_Z + " 0 0");
            subTicks = 0;
            tickWait = 3;
            phase = Phase.ARENA_FALLBACK_WAIT;
        }
    }

    private void tickArenaFallbackWait(Minecraft client, long now) {
        if (nearPosition(client, ARENA_X, ARENA_Y, ARENA_Z, 3.5)) {
            subTicks = 0;
            tickWait = 5;
            phase = Phase.GUIDE_CHEST_SEND;
            return;
        }
        if (++subTicks > SCREEN_WAIT_TICKS) {
            throw new IllegalStateException(
                    "Timed out teleporting back to arena (pos=" + posText(client) + ")");
        }
    }

    private void tickSend(Minecraft client, String command, Phase next) {
        sendCommand(client, command);
        subTicks = 0;
        tickWait = 3;
        phase = next;
    }

    private void tickWaitContainer(Minecraft client, long now, Runnable onOpen, String label) {
        if (client.gui.screen() instanceof AbstractContainerScreen<?>) {
            onOpen.run();
            subTicks = 0;
            tickWait = 2;
            return;
        }
        awaitMore(client, label);
    }

    private void tickWaitGuideScreen(Minecraft client, long now) {
        if (client.gui.screen() instanceof AdventureGuideScreen screen) {
            guideUiOk = true;
            hubButtonVisibleOk = screen.isHubButtonVisible();
            int chapters = screen.guideSnapshot().chapters().size();
            recordPass("guide_ui_open",
                    "chapters=" + chapters + " hubButtonVisible=" + hubButtonVisibleOk, now);
            if (chapters != 7) {
                throw new IllegalStateException("Guide snapshot chapters != 7: " + chapters);
            }
            subTicks = 0;
            tickWait = 5;
            phase = Phase.GUIDE_UI_SHOT;
            return;
        }
        awaitMore(client, "guide screen (/guide ui)");
    }

    private void tickHubPress(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof AdventureGuideScreen screen)) {
            throw new IllegalStateException("Guide screen closed before hub button press");
        }
        boolean sent = screen.triggerHubMove();
        recordPass("guide_ui_hub_press",
                "triggerHubMove=" + sent + " hubButtonVisible=" + hubButtonVisibleOk, now);
        subTicks = 0;
        tickWait = 25;
        phase = Phase.GUIDE_UI_HUB_WAIT;
    }

    private void tickHubPressWait(Minecraft client, long now) {
        // The press sends /hub (3s cast); the screen must NOT be force-closed by the
        // button itself. Checked 1.25s after the press, mid-cast.
        hubScreenStayedOpenOk = client.gui.screen() instanceof AdventureGuideScreen;
        recordPass("guide_ui_hub_press_screen_open",
                "screen=" + screenClass(client) + " stayedOpen=" + hubScreenStayedOpenOk, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLOSE2;
    }

    private void tickMenuSend(Minecraft client) {
        // By the time CLOSE2's wait expires, the 3s /hub cast and the
        // overworld -> fugu_hub dimension switch have settled. Do not close the
        // current screen here; only send /menu once level/player are present.
        if (client.level == null || client.player == null) {
            if (++subTicks > SCREEN_WAIT_TICKS) {
                throw new IllegalStateException(
                        "Timed out waiting for level/player before /menu (screen="
                                + screenClass(client) + ")");
            }
            tickWait = 2;
            return;
        }
        sendCommand(client, "menu");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.MENU_WAIT;
    }

    private void tickWaitMenu(Minecraft client, long now) {
        Screen screen = client.gui.screen();
        if (screen instanceof HubMenuScreen) {
            menuTab = ensureMenuAdventureTab(client);
            menuOk = true;
            recordPass("menu_open",
                    "screen=HubMenuScreen tab=" + menuTab + " command=menu", now);
            subTicks = 0;
            tickWait = 10;
            phase = Phase.MENU_SHOT;
            return;
        }
        if (screen instanceof AbstractContainerScreen<?>) {
            // Non-Companion fallback chest (should not happen on the real client, but the
            // shot is still valid evidence of the /menu entry surface).
            menuOk = true;
            menuTab = "chest-fallback";
            recordPass("menu_open",
                    "screen=container (chest fallback) command=menu", now);
            subTicks = 0;
            tickWait = 5;
            phase = Phase.MENU_SHOT;
            return;
        }
        if (screen == null && subTicks == 120) {
            // 6s elapsed with no screen (e.g. /menu raced the dimension switch):
            // resend /menu exactly once, then keep waiting up to SCREEN_WAIT_TICKS.
            subTicks++;
            sendCommand(client, "menu");
            return;
        }
        awaitMore(client, "menu GUI (/menu)");
    }

    private void tickShot(
            Minecraft client, long now, String fileName, Runnable mark, String stepName, Phase next) {
        if (!cursorParkedForShot) {
            // Park the cursor in a corner first and let a few frames render with no hover,
            // so no tooltip covers the capture. All clicks in this scenario are
            // packet/method based, so parking cannot break them.
            parkCursorTopLeft(client);
            cursorParkedForShot = true;
            tickWait = 5;
            return;
        }
        cursorParkedForShot = false;
        clearVanillaToasts(client);
        captureScreenshot(client, fileName);
        mark.run();
        recordPass(stepName, "screenshot=" + fileName + " screen=" + screenClass(client), now);
        subTicks = 0;
        tickWait = 2;
        phase = next;
    }

    private void tickClose(Minecraft client, Phase next) {
        closeCurrentScreen(client);
        subTicks = 0;
        // CLOSE2 follows the /hub press: 25 ticks before it plus 75 ticks here
        // (5.0s total) outlast the 3s cast and the overworld -> fugu_hub respawn,
        // so MENU_SEND no longer races the dimension switch that would instantly
        // close the freshly opened HubMenuScreen.
        tickWait = phase == Phase.CLOSE2 ? 75 : 3;
        phase = next;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        restoreFov(client);
        boolean allDistricts = true;
        for (int i = 0; i < DISTRICT_PLANS.size(); i++) {
            districtOk[i] &= hasScreenshot(DISTRICT_PLANS.get(i).file());
            allDistricts &= districtOk[i];
        }
        guideChestOk &= hasScreenshot("06-guide-chest-slot50.png");
        guideUiOk &= hasScreenshot("07-companion-guide-hub-button.png");
        menuOk &= hasScreenshot("08-menu-adventure-hub-entry.png");
        boolean pass = packLoaded && hubArrivalOk && allDistricts && guideChestOk && guideSlot50Ok
                && guideUiOk && hubButtonVisibleOk && hubScreenStayedOpenOk
                && menuOk && fuguErrors == 0;
        String error = pass ? null
                : "required captures/evidence incomplete (packLoaded=" + packLoaded
                        + " hubArrival=" + hubArrivalOk
                        + " districts=" + allDistricts + " guideChest=" + guideChestOk
                        + " slot50=" + guideSlot50Ok + " guideUi=" + guideUiOk
                        + " hubButton=" + hubButtonVisibleOk
                        + " screenStayedOpen=" + hubScreenStayedOpenOk
                        + " menu=" + menuOk + " fuguErrors=" + fuguErrors + ")";
        closeCurrentScreen(client);
        finished = true;
        phase = Phase.DONE;
        writeReport(pass ? "PASS" : "FAIL", error, now);
        writeDoneFlag(client, pass ? "PASS" : "FAIL");
        shutdownClient(client);
    }

    private void awaitMore(Minecraft client, String label) {
        if (++subTicks > SCREEN_WAIT_TICKS) {
            throw new IllegalStateException(
                    "Timed out waiting for " + label + " (screen=" + screenClass(client) + ")");
        }
    }

    private static String screenClass(Minecraft client) {
        Screen screen = client == null || client.gui == null ? null : client.gui.screen();
        return screen == null ? "none" : screen.getClass().getSimpleName();
    }

    private boolean hasScreenshot(String name) {
        for (ScreenshotRecord shot : screenshots) {
            if (shot.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean nearPlazaSpawn(Minecraft client) {
        return nearPosition(client, 0.5, 65.0, 0.5, 2.5);
    }

    private static boolean nearPosition(Minecraft client, double x, double y, double z, double tol) {
        if (client == null || client.player == null) {
            return false;
        }
        double dx = client.player.getX() - x;
        double dz = client.player.getZ() - z;
        return Math.hypot(dx, dz) <= tol && Math.abs(client.player.getY() - y) <= 2.0;
    }

    private static String posText(Minecraft client) {
        if (client == null || client.player == null) {
            return "(no player)";
        }
        return String.format(Locale.ROOT, "%.1f,%.1f,%.1f",
                client.player.getX(), client.player.getY(), client.player.getZ());
    }

    private static void applyFov(Minecraft client, int fov) {
        try {
            if (client != null && client.options != null && client.options.fov() != null) {
                client.options.fov().set(fov);
            }
        } catch (Throwable ignored) {
            // FOV is a framing aid only; failure must not fail the scenario.
        }
    }

    private static void restoreFov(Minecraft client) {
        applyFov(client, 70);
    }

    private static String slotDisplayName(AbstractContainerScreen<?> chest, int slotIndex) {
        try {
            if (slotIndex < 0 || slotIndex >= chest.getMenu().slots.size()) {
                return "";
            }
            ItemStack stack = chest.getMenu().getSlot(slotIndex).getItem();
            if (stack == null || stack.isEmpty()) {
                return "";
            }
            return stack.getHoverName().getString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * Ensures the hub menu is on the {@code adventure} tab (where the {@code adventure_hub}
     * entry lives) and returns the active tab id for the step detail.
     */
    private static String ensureMenuAdventureTab(Minecraft client) {
        try {
            if (client.gui.screen() instanceof HubMenuScreen screen
                    && !"adventure".equals(HubClientMod.state().activeTab())) {
                screen.selectTabForTest("adventure");
            }
            String tab = HubClientMod.state().activeTab();
            return tab == null || tab.isBlank() ? "unknown" : tab;
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    // ------------------------------------------------------------------ helpers

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        stepResults.add(new StepResult(
                phase.name().toLowerCase(Locale.ROOT), "FAIL", msg,
                Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
            writeDoneFlag(client, "FAIL");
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
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection().disconnect(Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
            // best-effort disconnect
        }
        client.stop();
    }

    private void recordPass(String name, String detail, long now) {
        recordStep(name, "PASS", detail, now);
    }

    private void recordStep(String name, String status, String detail, long now) {
        stepResults.add(new StepResult(
                name, status, detail == null ? "" : detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    /**
     * Parks the cursor at the top-left corner (raw 4,4) so no tooltip is rendered over the
     * shot. Mirrors the cursor helpers in the other clientBot scenarios
     * ({@code AdventureGuideUiBotScenario}): sets the GLFW cursor, syncs {@code MouseHandler}
     * positions, and notifies the active screen of the new (corner) hover position.
     */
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
                Method m =
                        MouseHandler.class.getDeclaredMethod("onMove", long.class, double.class, double.class);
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
                        screenshots.add(new ScreenshotRecord(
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
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(3072);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"reportPass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ")
                .append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"fuguErrors\": ").append(fuguErrors).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"hubArrivalOk\": ").append(hubArrivalOk).append(",\n");
        sb.append("    \"centralLobbyOk\": ").append(districtOk[0]).append(",\n");
        sb.append("    \"northTradersOk\": ").append(districtOk[1]).append(",\n");
        sb.append("    \"eastDistrictOk\": ").append(districtOk[2]).append(",\n");
        sb.append("    \"westDojoOk\": ").append(districtOk[3]).append(",\n");
        sb.append("    \"southDistrictOk\": ").append(districtOk[4]).append(",\n");
        sb.append("    \"southLoungeOk\": ").append(districtOk[5]).append(",\n");
        sb.append("    \"southStageGachaOk\": ").append(districtOk[6]).append(",\n");
        sb.append("    \"hubBackOk\": ").append(hubBackOk).append(",\n");
        sb.append("    \"hubBackFallbackUsed\": ").append(hubBackFallbackUsed).append(",\n");
        sb.append("    \"guideChestOk\": ").append(guideChestOk).append(",\n");
        sb.append("    \"guideSlot50Ok\": ").append(guideSlot50Ok).append(",\n");
        sb.append("    \"guideSlot50Name\": \"").append(escapeJson(guideSlot50Name)).append("\",\n");
        sb.append("    \"guideUiOk\": ").append(guideUiOk).append(",\n");
        sb.append("    \"hubButtonVisibleOk\": ").append(hubButtonVisibleOk).append(",\n");
        sb.append("    \"hubScreenStayedOpenOk\": ").append(hubScreenStayedOpenOk).append(",\n");
        sb.append("    \"menuOk\": ").append(menuOk).append(",\n");
        sb.append("    \"menuTab\": \"").append(escapeJson(menuTab)).append("\",\n");
        sb.append("    \"resourcePackLoaded\": ").append(packLoaded).append(",\n");
        sb.append("    \"fuguErrors\": ").append(fuguErrors).append("\n");
        sb.append("  },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(step.name()))
                    .append("\", \"status\": \"").append(escapeJson(step.status()))
                    .append("\", \"detail\": \"").append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ").append(step.durationMs()).append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(shot.name()))
                    .append("\", \"path\": \"").append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ").append(shot.bytes()).append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        String json = sb.toString();
        Files.writeString(dir.resolve("report.json"), json, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("summary.json"), json, StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report & summary to {} (status={})", dir, status);
    }

    /**
     * True only when no loading overlay is active and a unified-pack-only texture is
     * present in the resource manager. Mirrors FishingUiBotScenario.
     */
    private static boolean isUnifiedResourcePackLoaded(Minecraft client) {
        return client != null
                && client.gui != null
                && client.gui.overlay() == null
                && client.getResourceManager() != null
                && client.getResourceManager()
                        .getResource(
                                Identifier.fromNamespaceAndPath(
                                        "fugu_fishing", "textures/item/fish_funa.png"))
                        .isPresent();
    }

    /**
     * Accepts (never declines) the server resource-pack prompt: prefer yes/proceed/accept/
     * download/承諾/同意 buttons, avoid いいえ/拒否/no/decline/cancel, and record {@code
     * packAccepted}. Declining here leaves every unified-pack model/texture (stalls, the
     * 2x2 alchemy cauldron, cooking table, 3D lounge tables) as the purple-black checker.
     */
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
                        || label.contains("download")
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
            LOG.info(
                    "Accepting PackConfirmScreen resource pack via button: {}",
                    chosen.getMessage().getString());
            chosen.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            packAccepted = true;
            tickWait = Math.max(tickWait, 40);
            return true;
        }
        return false;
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

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            try {
                active.onClose();
            } catch (Throwable ignored) {
                // fall through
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
