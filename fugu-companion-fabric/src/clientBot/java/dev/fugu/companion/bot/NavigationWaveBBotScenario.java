package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.forge.ForgeClientState;
import dev.fugu.companion.client.forge.ForgeSnapshot;
import dev.fugu.companion.client.lounge.LifeGameAction;
import dev.fugu.companion.client.lounge.LifeGameClientState;
import dev.fugu.companion.client.lounge.LifeGameLayoutMath;
import dev.fugu.companion.client.lounge.LifeGameSnapshot;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.SeatView;
import dev.fugu.companion.client.lounge.LoungeClientState;
import dev.fugu.companion.client.lounge.LoungeSnapshot;
import dev.fugu.companion.client.navigation.VanillaStationChipLayout;
import dev.fugu.companion.client.navigation.VanillaStationChipState;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.TraderShopScreen;
import dev.fugu.companion.fabric.client.alchemy.FuguAlchemyScreen;
import dev.fugu.companion.fabric.client.casino.FuguCasinoScreen;
import dev.fugu.companion.fabric.client.cooking.FuguCookingScreen;
import dev.fugu.companion.fabric.client.forge.EnchantForgeScreen;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.companion.fabric.client.lounge.FuguCardTableScreen;
import dev.fugu.companion.fabric.client.lounge.FuguLifeGameScreen;
import dev.fugu.companion.fabric.client.lounge.LoungeNetworking;
import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
import dev.fugu.companion.fabric.client.mixin.AbstractRecipeBookScreenAccessor;
import java.io.IOException;
import java.lang.reflect.Constructor;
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
import net.minecraft.client.gui.components.ImageButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.client.gui.screens.inventory.BlastFurnaceScreen;
import net.minecraft.client.gui.screens.inventory.BrewingStandScreen;
import net.minecraft.client.gui.screens.inventory.FurnaceScreen;
import net.minecraft.client.gui.screens.inventory.SmokerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-237 Lane B3 real-client OpenGL evidence scenario ({@code navigation-wave-b}, host
 * {@code fugubot1}): vanilla station side chips (anvil / brewing stand / furnace+smoker,
 * blast furnace hidden), forge/alchemy/cooking direct jumps with {@code ← メニュー} return,
 * representative {@code ← メニュー} roundtrips (trader shop / casino / HUD editor), and the
 * 2-player (host + peer {@code fugubot2}) confirmed-match lock proof on LifeGame plus the
 * card-table match lock guard. Peer is driven by {@link NavigationWaveBPeerBotScenario}.
 * 12 screenshots ({@code 01_*}..{@code 12_*}) are captured on the real client.
 */
public final class NavigationWaveBBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    // ps1 TimeoutSec for navigation-wave-b is 420s; the peer starts first and waits on
    // host-ready.flag, so the host budget sits well inside it.
    private static final long HARD_TIMEOUT_MS = 360_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 12;
    private static final String PEER_USER = "fugubot2";
    private static final java.util.Set<String> BOT_USER_ALLOWLIST =
            java.util.Set.of("fugubot1", "fugubot2", "fugubot3");

    private static final BlockPos ANVIL_EAST = new BlockPos(10002, 150, 10000);
    private static final BlockPos ANVIL_NORTH = new BlockPos(10000, 150, 9998);
    private static final BlockPos BREWING_POS = new BlockPos(10000, 150, 10002);
    private static final BlockPos FURNACE_POS = new BlockPos(9998, 150, 10000);
    private static final BlockPos SMOKER_POS = new BlockPos(9998, 150, 10002);
    private static final BlockPos BLAST_POS = new BlockPos(10002, 150, 10002);
    private static final BlockPos CARD_SUPPORT_POS = new BlockPos(10003, 149, 9996);
    private static final BlockPos LIFE_SUPPORT_POS = new BlockPos(10003, 149, 10002);

    private enum Phase {
        JOIN_AND_PREPARE,
        SETUP_STATIONS,
        ANVIL_OPEN_WAIT,
        ANVIL_CHIP_SHOT,
        ANVIL_FORGE_CLICK,
        ANVIL_FORGE_WAIT,
        FORGE_SHOT,
        FORGE_BACK_CLICK,
        FORGE_BACK_WAIT,
        HUB_FROM_FORGE_SHOT,
        BREW_OPEN_WAIT,
        BREW_CHIP_SHOT,
        BREW_ALCHEMY_CLICK,
        BREW_ALCHEMY_WAIT,
        ALCHEMY_SHOT,
        ALCHEMY_BACK_CLICK,
        ALCHEMY_BACK_WAIT,
        FURNACE_OPEN_WAIT,
        FURNACE_CHIP_SHOT,
        FURNACE_RECIPE_CLICK,
        FURNACE_RECIPE_WAIT,
        FURNACE_RECIPE_SHOT,
        FURNACE_CLOSE,
        SMOKER_OPEN_WAIT,
        SMOKER_CHIP_SHOT,
        SMOKER_COOKING_CLICK,
        SMOKER_COOKING_WAIT,
        COOKING_BACK_CLICK,
        COOKING_BACK_WAIT,
        BLAST_OPEN_WAIT,
        BLAST_VERIFY,
        SHOP_SEND_WAIT,
        SHOP_SHOT,
        SHOP_BACK_CLICK,
        SHOP_BACK_WAIT,
        CASINO_SEND_WAIT,
        CASINO_SHOT,
        CASINO_BACK_CLICK,
        CASINO_BACK_WAIT,
        HUD_SEND_WAIT,
        HUD_SHOT,
        HUD_BACK_CLICK,
        HUD_BACK_WAIT,
        LIFE_GIVE_WAIT,
        LIFE_PLACE,
        LIFE_PLACE_WAIT,
        LIFE_WAIT_PEER,
        LIFE_OPEN_WAIT,
        LIFE_JOIN_SEAT,
        LIFE_CONFIGURE,
        LIFE_READY_START,
        LIFE_MATCH_WAIT,
        LIFE_LOCK_SHOT,
        LIFE_LOCK_ATTEMPT,
        LIFE_PEER_SURVIVED_WAIT,
        LIFE_LEAVE_WAIT,
        CARD_GIVE_WAIT,
        CARD_PLACE,
        CARD_PLACE_WAIT,
        CARD_LOCK_WAIT,
        CARD_LOCK_ATTEMPT,
        CARD_LEAVE_WAIT,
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
    private int packWaitTicks;
    private int overlayQuietTicks;
    private int overlayWaitTicks;
    private boolean overlayGateArmed;
    private boolean packAccepted;
    private boolean lifeModeSent;
    private boolean prepSent;
    private boolean finished;
    private int failFlushTicks = -1;
    private int actionCooldownTicks = 0;

    // Evidence flags (mirrored into report.json; FINISH gates PASS on all of them).
    private boolean anvilChipOk;
    private boolean forgeOpenedOk;
    private boolean forgeBackOk;
    private boolean brewingChipOk;
    private boolean alchemyOpenedOk;
    private boolean alchemyBackOk;
    private boolean furnaceChipOk;
    private boolean furnaceRecipeOk;
    private boolean smokerChipOk;
    private boolean cookingOpenedOk;
    private boolean cookingBackOk;
    private boolean blastNoChipOk;
    private boolean traderBackOk;
    private boolean casinoBackOk;
    private boolean hudBackOk;
    private boolean lifegameLockedOk;
    private boolean peerSurvivedOk;
    private boolean cardTableLockedOk;

    private BlockPos openedAnvilPos;
    private int furnaceLeftBefore = Integer.MIN_VALUE;
    private boolean furnaceRecipePreClosed;
    private boolean smokerRecipePreClosed;
    private String forgeAnvilDetail = "";
    private String furnaceRecipeDetail = "";
    private String lastBackMethod = "";
    private String lifeInstallId = "";
    private String cardInstallId = "";
    private Screen lockScreenInstance;
    private boolean lockDoneFlagWritten;
    private boolean shopSent;
    private boolean casinoSent;
    private boolean hudSent;
    private boolean lifeOpenSent;
    private boolean lifeGiveSent;
    private boolean cardGiveSent;
    private boolean cardPlaySent;
    private boolean lifeLeaveSent;
    private boolean lifeForfeitSent;
    private boolean botUserGuardChecked;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public NavigationWaveBBotScenario(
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
            assertBotUserAllowlisted(client);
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
            if (HubClientMod.state().isServerSupported()) {
                overlayGateArmed = true;
            }
            if (overlayGateArmed) {
                overlayWaitTicks++;
                if (hasActiveOverlay(client)) {
                    overlayQuietTicks = 0;
                } else if (overlayQuietTicks < 10_000) {
                    overlayQuietTicks++;
                }
            }
            if (hasActiveOverlay(client)) {
                return;
            }
            if (!"navigation-wave-b".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (actionCooldownTicks > 0) {
                actionCooldownTicks--;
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
        if (phase == Phase.DONE || phase == Phase.FINISH) {
            return;
        }
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client, now);
            case SETUP_STATIONS -> tickSetupStations(client, now);
            case ANVIL_OPEN_WAIT -> tickWaitStationOpen(
                    client, AnvilScreen.class, ANVIL_EAST, Phase.ANVIL_CHIP_SHOT, "anvil");
            case ANVIL_CHIP_SHOT -> tickAnvilChipShot(client, now);
            case ANVIL_FORGE_CLICK -> tickAnvilForgeClick(client);
            case ANVIL_FORGE_WAIT -> tickWaitScreen(
                    client, EnchantForgeScreen.class, Phase.FORGE_SHOT, "enchant forge from anvil chip", 240,
                    "鍛造を開く");
            case FORGE_SHOT -> tickForgeShot(client, now);
            case FORGE_BACK_CLICK -> tickBackClick(client, EnchantForgeScreen.class, Phase.FORGE_BACK_WAIT);
            case FORGE_BACK_WAIT -> tickWaitHub(client, Phase.HUB_FROM_FORGE_SHOT, false, "forge back");
            case HUB_FROM_FORGE_SHOT -> tickHubFromForgeShot(client, now);
            case BREW_OPEN_WAIT -> tickWaitStationOpen(
                    client, BrewingStandScreen.class, BREWING_POS, Phase.BREW_CHIP_SHOT, "brewing stand");
            case BREW_CHIP_SHOT -> tickBrewChipShot(client, now);
            case BREW_ALCHEMY_CLICK -> tickStationCtaClick(
                    client, BrewingStandScreen.class, "錬金図鑑を開く", Phase.BREW_ALCHEMY_WAIT);
            case BREW_ALCHEMY_WAIT -> tickWaitScreen(
                    client, FuguAlchemyScreen.class, Phase.ALCHEMY_SHOT, "alchemy from brewing chip", 240,
                    "錬金図鑑を開く");
            case ALCHEMY_SHOT -> tickAlchemyShot(client, now);
            case ALCHEMY_BACK_CLICK -> tickBackClick(client, FuguAlchemyScreen.class, Phase.ALCHEMY_BACK_WAIT);
            case ALCHEMY_BACK_WAIT -> tickWaitHub(client, Phase.FURNACE_OPEN_WAIT, true, "alchemy back");
            case FURNACE_OPEN_WAIT -> tickWaitStationOpen(
                    client, FurnaceScreen.class, FURNACE_POS, Phase.FURNACE_CHIP_SHOT, "furnace");
            case FURNACE_CHIP_SHOT -> tickFurnaceChipShot(client, now);
            case FURNACE_RECIPE_CLICK -> tickFurnaceRecipeClick(client);
            case FURNACE_RECIPE_WAIT -> tickFurnaceRecipeWait(client, now);
            case FURNACE_RECIPE_SHOT -> tickFurnaceRecipeShot(client, now);
            case FURNACE_CLOSE -> {
                closeCurrentScreen(client);
                subTicks = 0;
                tickWait = 6;
                phase = Phase.SMOKER_OPEN_WAIT;
            }
            case SMOKER_OPEN_WAIT -> tickWaitStationOpen(
                    client, SmokerScreen.class, SMOKER_POS, Phase.SMOKER_CHIP_SHOT, "smoker");
            case SMOKER_CHIP_SHOT -> tickSmokerChipShot(client, now);
            case SMOKER_COOKING_CLICK -> tickStationCtaClick(
                    client, SmokerScreen.class, "レシピ手帳を開く", Phase.SMOKER_COOKING_WAIT);
            case SMOKER_COOKING_WAIT -> tickWaitScreen(
                    client, FuguCookingScreen.class, Phase.COOKING_BACK_CLICK, "cooking from smoker chip", 240,
                    "レシピ手帳を開く");
            case COOKING_BACK_CLICK -> tickBackClick(client, FuguCookingScreen.class, Phase.COOKING_BACK_WAIT);
            case COOKING_BACK_WAIT -> tickWaitHub(client, Phase.BLAST_OPEN_WAIT, true, "cooking back");
            case BLAST_OPEN_WAIT -> tickWaitStationOpen(
                    client, BlastFurnaceScreen.class, BLAST_POS, Phase.BLAST_VERIFY, "blast furnace");
            case BLAST_VERIFY -> tickBlastVerify(client, now);
            case SHOP_SEND_WAIT -> tickShopSendWait(client);
            case SHOP_SHOT -> tickShopShot(client, now);
            case SHOP_BACK_CLICK -> tickBackClick(client, TraderShopScreen.class, Phase.SHOP_BACK_WAIT);
            case SHOP_BACK_WAIT -> tickWaitHub(client, Phase.CASINO_SEND_WAIT, true, "trader shop back");
            case CASINO_SEND_WAIT -> tickCasinoSendWait(client);
            case CASINO_SHOT -> tickCasinoShot(client, now);
            case CASINO_BACK_CLICK -> tickBackClick(client, FuguCasinoScreen.class, Phase.CASINO_BACK_WAIT);
            case CASINO_BACK_WAIT -> tickWaitHub(client, Phase.HUD_SEND_WAIT, true, "casino back");
            case HUD_SEND_WAIT -> tickHudSendWait(client);
            case HUD_SHOT -> tickHudShot(client, now);
            case HUD_BACK_CLICK -> tickBackClick(client, CombatHudLayoutScreen.class, Phase.HUD_BACK_WAIT);
            case HUD_BACK_WAIT -> tickWaitHub(client, Phase.LIFE_GIVE_WAIT, true, "hud editor back");
            case LIFE_GIVE_WAIT -> tickLifeGiveWait(client, now);
            case LIFE_PLACE -> tickLifePlace(client);
            case LIFE_PLACE_WAIT -> tickLifePlaceWait(client, now);
            case LIFE_WAIT_PEER -> tickLifeWaitPeer(client, now);
            case LIFE_OPEN_WAIT -> tickLifeOpenWait(client);
            case LIFE_JOIN_SEAT -> tickLifeJoinSeat(client);
            case LIFE_CONFIGURE -> tickLifeConfigure(client, now);
            case LIFE_READY_START -> tickLifeReadyStart(client);
            case LIFE_MATCH_WAIT -> tickLifeMatchWait(client, now);
            case LIFE_LOCK_SHOT -> tickLifeLockShot(client, now);
            case LIFE_LOCK_ATTEMPT -> tickLifeLockAttempt(client, now);
            case LIFE_PEER_SURVIVED_WAIT -> tickLifePeerSurvivedWait(client, now);
            case LIFE_LEAVE_WAIT -> tickLifeLeaveWait(client);
            case CARD_GIVE_WAIT -> tickCardGiveWait(client, now);
            case CARD_PLACE -> tickCardPlace(client);
            case CARD_PLACE_WAIT -> tickCardPlaceWait(client, now);
            case CARD_LOCK_WAIT -> tickCardLockWait(client, now);
            case CARD_LOCK_ATTEMPT -> tickCardLockAttempt(client, now);
            case CARD_LEAVE_WAIT -> tickCardLeaveWait(client);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // ------------------------------------------------------------------ join / setup

    private void tickJoinAndPrepare(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.getConnection() == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            if ("WelcomeGuideScreen".equals(active.getClass().getSimpleName())) {
                closeCurrentScreen(client);
            }
            return;
        }
        if (!packAccepted && packWaitTicks < 45) {
            packWaitTicks++;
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
            if (subTicks > 80) {
                throw new IllegalStateException("Failed to enter LIFE mode on join");
            }
            return;
        }
        if (!HubClientMod.state().isServerSupported()) {
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException("Hub hello not supported within 400 ticks on join");
            }
            return;
        }
        if (overlayQuietTicks < 50) {
            if (overlayWaitTicks > 600) {
                throw new IllegalStateException(
                        "LoadingOverlay did not stay clear for 50 consecutive ticks within 600 ticks"
                                + " (quietTicks=" + overlayQuietTicks
                                + ", waitTicks=" + overlayWaitTicks + ")");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        clearVanillaToasts(client);
        clearClientChat(client);
        if (!prepSent) {
            sendCommand(client, "fugujobs grant " + user + " 500000");
            sendCommand(client, "clear " + user);
            prepSent = true;
            subTicks = 0;
            tickWait = 12;
            return;
        }
        if (client.gameDirectory != null) {
            VanillaStationChipState.get().ensureLoaded(client.gameDirectory.toPath());
        }
        VanillaStationChipState.get().setCollapsed(VanillaStationChipLayout.StationKind.ANVIL, false);
        VanillaStationChipState.get().setCollapsed(VanillaStationChipLayout.StationKind.BREWING_STAND, false);
        VanillaStationChipState.get()
                .setCollapsed(VanillaStationChipLayout.StationKind.FURNACE_OR_SMOKER, false);
        recordPass(
                "join_and_prepare",
                "mode=life hubSupported=true overlayQuietTicks=" + overlayQuietTicks + " user=" + user,
                now);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SETUP_STATIONS;
    }

    private void tickSetupStations(Minecraft client, long now) {
        sendCommand(client, "fill 9997 149 9997 10003 149 10004 minecraft:stone");
        sendCommand(client, "setblock " + ANVIL_EAST.getX() + " " + ANVIL_EAST.getY() + " " + ANVIL_EAST.getZ()
                + " minecraft:anvil");
        sendCommand(client, "setblock " + ANVIL_NORTH.getX() + " " + ANVIL_NORTH.getY() + " "
                + ANVIL_NORTH.getZ() + " minecraft:anvil");
        sendCommand(client, "setblock " + BREWING_POS.getX() + " " + BREWING_POS.getY() + " "
                + BREWING_POS.getZ() + " minecraft:brewing_stand");
        sendCommand(client, "setblock " + FURNACE_POS.getX() + " " + FURNACE_POS.getY() + " "
                + FURNACE_POS.getZ() + " minecraft:furnace");
        sendCommand(client, "setblock " + SMOKER_POS.getX() + " " + SMOKER_POS.getY() + " " + SMOKER_POS.getZ()
                + " minecraft:smoker");
        sendCommand(client, "setblock " + BLAST_POS.getX() + " " + BLAST_POS.getY() + " " + BLAST_POS.getZ()
                + " minecraft:blast_furnace");
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 -90 10");
        recordPass(
                "setup_stations",
                "floor+anvilE" + ANVIL_EAST + " anvilN" + ANVIL_NORTH + " brewing" + BREWING_POS
                        + " furnace" + FURNACE_POS + " smoker" + SMOKER_POS + " blast" + BLAST_POS,
                now);
        subTicks = 0;
        tickWait = 20;
        phase = Phase.ANVIL_OPEN_WAIT;
    }

    // ------------------------------------------------------------------ station open helpers

    private void tickWaitStationOpen(
            Minecraft client, Class<? extends Screen> expected, BlockPos pos, Phase next, String label) {
        if (expected.isInstance(client.gui.screen())) {
            subTicks = 0;
            tickWait = 5;
            phase = next;
            return;
        }
        if (subTicks == 0 || subTicks == 25 || subTicks == 50) {
            useItemOnBlock(client, pos);
        }
        subTicks++;
        if (subTicks > 160) {
            throw new IllegalStateException(
                    label + " screen did not open within 160 ticks (actual=" + screenName(client) + ")");
        }
    }

    private void tickWaitScreen(
            Minecraft client, Class<? extends Screen> expected, Phase next, String label, int timeoutTicks, String retryLabel) {
        if (expected.isInstance(client.gui.screen())) {
            if (expected == FuguCookingScreen.class) {
                cookingOpenedOk = true;
            }
            subTicks = 0;
            tickWait = 5;
            phase = next;
            return;
        }
        subTicks++;
        if (subTicks == 80 && client.gui.screen() != null) {
            // One retry of the chip CTA click that led here (debounce-safe spacing).
            Button retry = retryLabel == null ? null : findButtonContaining(client.gui.screen(), retryLabel);
            if (retry != null && retry.visible) {
                clickWidget(client, client.gui.screen(), retry);
            }
        }
        if (subTicks > timeoutTicks) {
            throw new IllegalStateException(
                    label + ": expected " + expected.getSimpleName() + " within " + timeoutTicks
                            + " ticks (actual=" + screenName(client) + ")");
        }
    }

    private void tickStationCtaClick(Minecraft client, Class<? extends Screen> expected, String label, Phase next) {
        Screen screen = requireScreen(client, expected);
        Button chip = findButtonContaining(screen, label);
        if (chip == null || !chip.visible) {
            throw new IllegalStateException(
                    "Station CTA '" + label + "' missing/invisible on " + expected.getSimpleName()
                            + " (widgets=" + widgetLabels(screen) + ")");
        }
        clickWidget(client, screen, chip);
        subTicks = 0;
        tickWait = 4;
        phase = next;
    }

    // ------------------------------------------------------------------ anvil / forge

    private void tickAnvilChipShot(Minecraft client, long now) {
        Screen screen = requireScreen(client, AnvilScreen.class);
        Button chip = findButtonContaining(screen, "鍛造を開く");
        if (chip == null || !chip.visible) {
            throw new IllegalStateException(
                    "鍛造を開く chip missing/invisible on AnvilScreen (widgets=" + widgetLabels(screen) + ")");
        }
        String overlap = containerOverlapDetail(screen, chip);
        if (overlap != null) {
            throw new IllegalStateException("Anvil chip overlaps container: " + overlap);
        }
        assertRightOfContainer(screen, chip, "anvil");
        openedAnvilPos = ANVIL_EAST;
        anvilChipOk = true;
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "01_anvil_side_chip.png");
        recordPass(
                "01_anvil_side_chip",
                "chip=" + widgetRect(chip) + " openedAnvil=" + openedAnvilPos,
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.ANVIL_FORGE_CLICK;
    }

    private void tickAnvilForgeClick(Minecraft client) {
        Screen screen = requireScreen(client, AnvilScreen.class);
        Button chip = findButtonContaining(screen, "鍛造を開く");
        if (chip == null || !chip.visible) {
            throw new IllegalStateException("鍛造を開く chip disappeared before click");
        }
        clickWidget(client, screen, chip);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.ANVIL_FORGE_WAIT;
    }

    private void tickForgeShot(Minecraft client, long now) {
        EnchantForgeScreen screen = requireScreen(client, EnchantForgeScreen.class);
        ForgeSnapshot snap = ForgeClientState.get().latest();
        if (snap == null) {
            throw new IllegalStateException("ForgeSnapshot null while EnchantForgeScreen open");
        }
        if (openedAnvilPos == null
                || snap.anvilX() != openedAnvilPos.getX()
                || snap.anvilY() != openedAnvilPos.getY()
                || snap.anvilZ() != openedAnvilPos.getZ()) {
            throw new IllegalStateException(
                    "Forge anvil coordinate mismatch: opened=" + openedAnvilPos
                            + " snapshot=(" + snap.anvilX() + "," + snap.anvilY() + "," + snap.anvilZ() + ")");
        }
        forgeAnvilDetail =
                "anvil=(" + snap.anvilX() + "," + snap.anvilY() + "," + snap.anvilZ() + ")"
                        + " world=" + snap.anvilWorld() + " phase=" + snap.phase();
        forgeOpenedOk = true;
        Button back = findBackButton(screen);
        if (back == null) {
            throw new IllegalStateException(
                    "← メニュー back button missing on EnchantForgeScreen (widgets=" + widgetLabels(screen) + ")");
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "02_enchant_forge_with_back.png");
        recordPass("02_enchant_forge_with_back", forgeAnvilDetail + " back=" + widgetRect(back), now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.FORGE_BACK_CLICK;
    }

    private void tickHubFromForgeShot(Minecraft client, long now) {
        Screen screen = requireScreen(client, HubMenuScreen.class);
        forgeBackOk = true;
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "03_returned_hub_from_forge.png");
        recordPass("03_returned_hub_from_forge", "returned via ← メニュー method=" + lastBackMethod, now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.BREW_OPEN_WAIT;
    }

    // ------------------------------------------------------------------ brewing / alchemy

    private void tickBrewChipShot(Minecraft client, long now) {
        Screen screen = requireScreen(client, BrewingStandScreen.class);
        Button chip = findButtonContaining(screen, "錬金図鑑を開く");
        if (chip == null || !chip.visible) {
            throw new IllegalStateException(
                    "錬金図鑑を開く chip missing/invisible on BrewingStandScreen (widgets="
                            + widgetLabels(screen) + ")");
        }
        String overlap = containerOverlapDetail(screen, chip);
        if (overlap != null) {
            throw new IllegalStateException("Brewing chip overlaps container: " + overlap);
        }
        assertRightOfContainer(screen, chip, "brewing");
        brewingChipOk = true;
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "04_brewing_stand_side_chip.png");
        recordPass("04_brewing_stand_side_chip", "chip=" + widgetRect(chip), now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.BREW_ALCHEMY_CLICK;
    }

    private void tickAlchemyShot(Minecraft client, long now) {
        FuguAlchemyScreen screen = requireScreen(client, FuguAlchemyScreen.class);
        Button back = findBackButton(screen);
        if (back == null) {
            throw new IllegalStateException(
                    "← メニュー back button missing on FuguAlchemyScreen (widgets=" + widgetLabels(screen) + ")");
        }
        alchemyOpenedOk = true;
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "05_alchemy_with_back.png");
        recordPass("05_alchemy_with_back", "back=" + widgetRect(back), now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.ALCHEMY_BACK_CLICK;
    }

    // ------------------------------------------------------------------ furnace / smoker / blast

    private void tickFurnaceChipShot(Minecraft client, long now) {
        Screen screen = requireScreen(client, FurnaceScreen.class);
        if (isRecipeBookOpen(screen)) {
            if (furnaceRecipePreClosed) {
                throw new IllegalStateException(
                        "Furnace recipe book still open after pre-close click (widgets="
                                + widgetLabels(screen) + ")");
            }
            furnaceRecipePreClosed = true;
            closeRecipeBookViaToggle(client, screen);
            tickWait = 6;
            return;
        }
        Button chip = findButtonContaining(screen, "レシピ手帳を開く");
        if (chip == null || !chip.visible) {
            throw new IllegalStateException(
                    "レシピ手帳を開く chip missing/invisible on FurnaceScreen (widgets="
                            + widgetLabels(screen) + ")");
        }
        String overlap = containerOverlapDetail(screen, chip);
        if (overlap != null) {
            throw new IllegalStateException("Furnace chip overlaps container: " + overlap);
        }
        assertRightOfContainer(screen, chip, "furnace");
        furnaceChipOk = true;
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "06_furnace_side_chip.png");
        recordPass("06_furnace_side_chip", "chip=" + widgetRect(chip), now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.FURNACE_RECIPE_CLICK;
    }

    private void tickFurnaceRecipeClick(Minecraft client) {
        FurnaceScreen screen = requireScreen(client, FurnaceScreen.class);
        ImageButton recipeBtn = findRecipeBookButton(screen);
        if (recipeBtn == null) {
            throw new IllegalStateException(
                    "Vanilla recipe-book ImageButton not found on FurnaceScreen (widgets="
                            + widgetLabels(screen) + ")");
        }
        furnaceLeftBefore = screen instanceof AbstractContainerScreenAccessor acc ? acc.fugu$leftPos() : 0;
        clickWidget(client, screen, recipeBtn);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.FURNACE_RECIPE_WAIT;
    }

    private void tickFurnaceRecipeWait(Minecraft client, long now) {
        FurnaceScreen screen = requireScreen(client, FurnaceScreen.class);
        subTicks++;
        if (subTicks < 10) {
            return;
        }
        int leftAfter = screen instanceof AbstractContainerScreenAccessor acc ? acc.fugu$leftPos() : 0;
        if (furnaceLeftBefore != Integer.MIN_VALUE && leftAfter <= furnaceLeftBefore + 20) {
            throw new IllegalStateException(
                    "Recipe book did not shift FurnaceScreen leftPos (before=" + furnaceLeftBefore
                            + ", after=" + leftAfter + ", widgets=" + widgetLabels(screen) + ")");
        }
        Button chip = findButtonContaining(screen, "レシピ手帳を開く");
        String overlap = chip == null ? null : containerOverlapDetail(screen, chip);
        if (chip != null && chip.visible && overlap != null) {
            throw new IllegalStateException("Furnace chip overlaps container after recipe-book open: " + overlap);
        }
        boolean overlayButtonPresent = false;
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button && widget.visible) {
                overlayButtonPresent = true;
                break;
            }
        }
        String shiftDetail = "leftPos " + furnaceLeftBefore + "->" + leftAfter;
        if (chip != null && chip.visible) {
            furnaceRecipeDetail = "chipFollowed " + shiftDetail + " rect=" + widgetRect(chip) + " nonOverlap=true";
        } else if (overlayButtonPresent) {
            furnaceRecipeDetail = "chipAutoCollapsed " + shiftDetail + " ctaHidden=true overlayButtonPresent=true";
        } else {
            throw new IllegalStateException(
                    "Furnace chip neither followed nor auto-collapsed after recipe-book open (widgets="
                            + widgetLabels(screen) + ")");
        }
        furnaceRecipeOk = true;
        moveCursorTo(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.FURNACE_RECIPE_SHOT;
    }

    private void tickFurnaceRecipeShot(Minecraft client, long now) {
        Screen screen = requireScreen(client, FurnaceScreen.class);
        boolean recipeOpenAtShot = isRecipeBookOpen(screen);
        captureScreenshot(client, "07_furnace_recipe_book_open.png");
        recordPass(
                "07_furnace_recipe_book_open",
                furnaceRecipeDetail + " recipeBookOpenAtShot=" + recipeOpenAtShot,
                now);
        if (recipeOpenAtShot) {
            closeRecipeBookViaToggle(client, screen);
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.FURNACE_CLOSE;
    }

    private void tickSmokerChipShot(Minecraft client, long now) {
        Screen screen = requireScreen(client, SmokerScreen.class);
        if (isRecipeBookOpen(screen)) {
            if (smokerRecipePreClosed) {
                throw new IllegalStateException(
                        "Smoker recipe book still open after pre-close click (widgets="
                                + widgetLabels(screen) + ")");
            }
            smokerRecipePreClosed = true;
            closeRecipeBookViaToggle(client, screen);
            tickWait = 6;
            return;
        }
        Button chip = findButtonContaining(screen, "レシピ手帳を開く");
        if (chip == null || !chip.visible) {
            throw new IllegalStateException(
                    "レシピ手帳を開く chip missing/invisible on SmokerScreen (widgets="
                            + widgetLabels(screen) + ")");
        }
        String overlap = containerOverlapDetail(screen, chip);
        if (overlap != null) {
            throw new IllegalStateException("Smoker chip overlaps container: " + overlap);
        }
        assertRightOfContainer(screen, chip, "smoker");
        smokerChipOk = true;
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "08_smoker_side_chip.png");
        recordPass("08_smoker_side_chip", "chip=" + widgetRect(chip), now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SMOKER_COOKING_CLICK;
    }

    private void tickBlastVerify(Minecraft client, long now) {
        Screen screen = requireScreen(client, BlastFurnaceScreen.class);
        int cookingChips = countButtonsContaining(screen, "レシピ手帳を開く");
        if (cookingChips != 0) {
            throw new IllegalStateException(
                    "BlastFurnaceScreen must have 0 cooking chips, found " + cookingChips
                            + " (widgets=" + widgetLabels(screen) + ")");
        }
        blastNoChipOk = true;
        recordPass("blast_furnace_no_chip", "cookingChipCount=0 widgets=" + widgetLabels(screen), now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.SHOP_SEND_WAIT;
    }

    // ------------------------------------------------------------------ representative back roundtrips

    private void tickShopSendWait(Minecraft client) {
        if (client.gui.screen() instanceof TraderShopScreen) {
            subTicks = 0;
            tickWait = 5;
            phase = Phase.SHOP_SHOT;
            return;
        }
        if (!shopSent) {
            closeCurrentScreen(client);
            sendCommand(client, "shop");
            shopSent = true;
            subTicks = 0;
            tickWait = 4;
            return;
        }
        subTicks++;
        if (subTicks == 60 || subTicks == 120) {
            sendCommand(client, "shop");
        }
        if (subTicks > 240) {
            throw new IllegalStateException(
                    "TraderShopScreen did not open via /shop (actual=" + screenName(client) + ")");
        }
    }

    private void tickShopShot(Minecraft client, long now) {
        TraderShopScreen screen = requireScreen(client, TraderShopScreen.class);
        Button back = findBackButton(screen);
        if (back == null) {
            throw new IllegalStateException(
                    "← メニュー back button missing on TraderShopScreen (widgets=" + widgetLabels(screen) + ")");
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "09_trader_shop_back.png");
        recordPass("09_trader_shop_back", "back=" + widgetRect(back), now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SHOP_BACK_CLICK;
    }

    private void tickCasinoSendWait(Minecraft client) {
        if (client.gui.screen() instanceof FuguCasinoScreen) {
            subTicks = 0;
            tickWait = 5;
            phase = Phase.CASINO_SHOT;
            return;
        }
        if (!casinoSent) {
            closeCurrentScreen(client);
            sendCommand(client, "casino");
            casinoSent = true;
            subTicks = 0;
            tickWait = 4;
            return;
        }
        subTicks++;
        if (subTicks == 60 || subTicks == 120) {
            sendCommand(client, "casino");
        }
        if (subTicks > 240) {
            throw new IllegalStateException(
                    "FuguCasinoScreen did not open via /casino (actual=" + screenName(client) + ")");
        }
    }

    private void tickCasinoShot(Minecraft client, long now) {
        FuguCasinoScreen screen = requireScreen(client, FuguCasinoScreen.class);
        var rect = screen.backToMenuRect();
        if (rect == null || rect.isEmpty()) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "FuguCasinoScreen backToMenuRect still empty after 40 ticks (widgets="
                                + widgetLabels(screen) + ")");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "10_casino_back.png");
        recordPass(
                "10_casino_back",
                "backRect=(" + rect.x() + "," + rect.y() + "," + rect.width() + "x" + rect.height() + ")",
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CASINO_BACK_CLICK;
    }

    private void tickHudSendWait(Minecraft client) {
        if (client.gui.screen() instanceof CombatHudLayoutScreen) {
            subTicks = 0;
            tickWait = 5;
            phase = Phase.HUD_SHOT;
            return;
        }
        if (!hudSent) {
            closeCurrentScreen(client);
            sendCommand(client, "hud layout");
            hudSent = true;
            subTicks = 0;
            tickWait = 4;
            return;
        }
        subTicks++;
        if (subTicks == 60) {
            sendCommand(client, "hud layout");
        } else if (subTicks == 120) {
            sendCommand(client, "hud editor");
        } else if (subTicks == 180) {
            sendCommand(client, "hud layout");
        }
        if (subTicks > 320) {
            throw new IllegalStateException(
                    "CombatHudLayoutScreen did not open via /hud layout (actual=" + screenName(client) + ")");
        }
    }

    private void tickHudShot(Minecraft client, long now) {
        CombatHudLayoutScreen screen = requireScreen(client, CombatHudLayoutScreen.class);
        Button back = findBackButton(screen);
        if (back == null) {
            throw new IllegalStateException(
                    "← メニュー back button missing on CombatHudLayoutScreen (widgets="
                            + widgetLabels(screen) + ")");
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "11_hud_editor_back.png");
        recordPass("11_hud_editor_back", "back=" + widgetRect(back), now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.HUD_BACK_CLICK;
    }

    private void tickBackClick(Minecraft client, Class<? extends Screen> expected, Phase next) {
        Screen screen = requireScreen(client, expected);
        lastBackMethod = clickBackToMenu(client, screen);
        if ("none".equals(lastBackMethod)) {
            throw new IllegalStateException(
                    "← メニュー back control not found on " + expected.getSimpleName()
                            + " (widgets=" + widgetLabels(screen) + ")");
        }
        subTicks = 0;
        tickWait = 4;
        phase = next;
    }

    private void tickWaitHub(Minecraft client, Phase next, boolean closeOnHub, String label) {
        if (client.gui.screen() instanceof HubMenuScreen) {
            switch (phase) {
                case ALCHEMY_BACK_WAIT -> alchemyBackOk = true;
                case COOKING_BACK_WAIT -> cookingBackOk = true;
                case SHOP_BACK_WAIT -> traderBackOk = true;
                case CASINO_BACK_WAIT -> casinoBackOk = true;
                case HUD_BACK_WAIT -> hudBackOk = true;
                default -> {}
            }
            if (closeOnHub) {
                closeCurrentScreen(client);
            }
            subTicks = 0;
            tickWait = 4;
            phase = next;
            return;
        }
        Screen active = client.gui.screen();
        subTicks++;
        if (subTicks == 80) {
            if (active != null) {
                clickBackToMenu(client, active);
            } else {
                sendCommand(client, "menu");
            }
        }
        if (subTicks > 240) {
            throw new IllegalStateException(
                    label + ": HubMenuScreen did not open within 240 ticks (actual=" + screenName(client)
                            + ", lastBackMethod=" + lastBackMethod + ")");
        }
    }

    // ------------------------------------------------------------------ lifegame 2-player lock proof

    private void tickLifeGiveWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        if (!lifeGiveSent) {
            sendCommand(client, "fill 9996 150 9996 10006 153 10006 minecraft:air");
            sendCommand(client, "fill 9994 149 9993 10007 149 10007 minecraft:stone");
            sendCommand(client, "lounge admin give " + user + " lifegame");
            lifeGiveSent = true;
            subTicks = 0;
            tickWait = 4;
            return;
        }
        int slot = findHotbarSlot(player, Items.POLISHED_BLACKSTONE_SLAB);
        if (slot < 0) {
            subTicks++;
            if (subTicks == 80) {
                sendCommand(client, "lounge admin give " + user + " lifegame");
            }
            if (subTicks > 300) {
                throw new IllegalStateException(
                        "LifeGame table item (polished_blackstone_slab) not received within 300 ticks");
            }
            return;
        }
        recordPass("lifegame_give_table", "slot=" + slot, now);
        sendCommand(client, "tp " + user + " 10000.5 150 10002.5 facing 10003.5 149.5 10002.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.LIFE_PLACE;
    }

    private void tickLifePlace(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (client.gameMode == null) {
            throw new IllegalStateException("Missing gameMode for lifegame table placement");
        }
        int slot = findHotbarSlot(player, Items.POLISHED_BLACKSTONE_SLAB);
        if (slot < 0) {
            throw new IllegalStateException("LifeGame table item missing before placement");
        }
        player.getInventory().setSelectedSlot(slot);
        clearClientChat(client);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(10003.5, 150.0, 10002.5), Direction.UP, LIFE_SUPPORT_POS, false));
        subTicks = 0;
        phase = Phase.LIFE_PLACE_WAIT;
    }

    private void tickLifePlaceWait(Minecraft client, long now) throws IOException {
        LocalPlayer player = requirePlayer(client);
        int slot = findHotbarSlot(player, Items.POLISHED_BLACKSTONE_SLAB);
        if (slot >= 0) {
            subTicks++;
            if (subTicks == 40 && client.gameMode != null) {
                player.getInventory().setSelectedSlot(slot);
                client.gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(
                                new Vec3(10003.5, 150.0, 10002.5), Direction.UP, LIFE_SUPPORT_POS, false));
            }
            if (subTicks > 300) {
                throw new IllegalStateException("LifeGame table item was not consumed on placement");
            }
            return;
        }
        recordPass("lifegame_place_table", "placed at 10003,150,10002", now);
        player.getInventory().setSelectedSlot(8);
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("lifegame-table-ready.flag"),
                "user=" + user + "\nplacedAtMs=" + now + "\n",
                StandardCharsets.UTF_8);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.LIFE_WAIT_PEER;
    }

    private void tickLifeWaitPeer(Minecraft client, long now) {
        Path dir = resolveOutDir(client);
        if (Files.isRegularFile(dir.resolve("peer-joined.flag"))) {
            recordPass("peer_joined_flag", "peer=" + PEER_USER + " seated+ready at lifegame table", now);
            subTicks = 0;
            tickWait = 6;
            phase = Phase.LIFE_OPEN_WAIT;
            return;
        }
        subTicks++;
        if (subTicks > 1400) {
            throw new IllegalStateException("Timed out waiting for peer peer-joined.flag (peer=" + PEER_USER + ")");
        }
    }

    private void tickLifeOpenWait(Minecraft client) {
        if (!lifeOpenSent) {
            sendCommand(client, "lounge lifegame open");
            lifeOpenSent = true;
            subTicks = 0;
            tickWait = 4;
            return;
        }
        if (client.gui.screen() instanceof FuguLifeGameScreen screen) {
            LifeGameSnapshot snap = screen.currentSnapshot();
            if (snap.open() && !snap.installId().isEmpty()) {
                lifeInstallId = snap.installId();
                moveCursorTo(client, screen, 4.0, 4.0);
                subTicks = 0;
                tickWait = 4;
                phase = Phase.LIFE_JOIN_SEAT;
                return;
            }
        }
        subTicks++;
        if (subTicks == 60) {
            sendCommand(client, "lounge lifegame open");
        } else if (subTicks == 150) {
            sendCommand(client, "lounge menu");
        }
        if (subTicks > 320) {
            throw new IllegalStateException(
                    "FuguLifeGameScreen did not open (actual=" + screenName(client) + ")");
        }
    }

    private void tickLifeJoinSeat(Minecraft client) {
        FuguLifeGameScreen screen = requireScreen(client, FuguLifeGameScreen.class);
        LifeGameSnapshot snap = screen.currentSnapshot();
        if (snap.viewerSeatIndex() >= 0) {
            subTicks = 0;
            phase = Phase.LIFE_CONFIGURE;
            return;
        }
        if (actionCooldownTicks == 0) {
            int gen = (int) screen.closeGuard().generation();
            LoungeNetworking.sendLifeGameAction(LifeGameAction.joinSeat(
                    snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen, -1));
            actionCooldownTicks = 10;
        }
        subTicks++;
        if (subTicks > 300) {
            throw new IllegalStateException("Host failed to join LifeGame lobby seat within 300 ticks");
        }
    }

    private void tickLifeConfigure(Minecraft client, long now) {
        FuguLifeGameScreen screen = requireScreen(client, FuguLifeGameScreen.class);
        LifeGameSnapshot snap = screen.currentSnapshot();
        int gen = (int) screen.closeGuard().generation();
        int humanCount = 0;
        int botCount = 0;
        for (SeatView s : snap.seats()) {
            if (s.occupied()) {
                if (s.bot()) {
                    botCount++;
                } else {
                    humanCount++;
                }
            }
        }
        boolean allConfigured = "SHORT_36".equalsIgnoreCase(snap.course())
                && snap.rateTier() == 1
                && botCount >= 1
                && snap.fastBotMode()
                && humanCount >= 2;
        if (allConfigured) {
            recordPass(
                    "lifegame_lobby_configured",
                    "course=" + snap.course() + " rateTier=" + snap.rateTier() + " humans=" + humanCount
                            + " bots=" + botCount + " fastBot=" + snap.fastBotMode(),
                    now);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.LIFE_READY_START;
            return;
        }
        if (actionCooldownTicks == 0) {
            if (!"SHORT_36".equalsIgnoreCase(snap.course())) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.setCourse(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen, 0));
            } else if (snap.rateTier() != 1) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.setRateTier(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen, 1));
            } else if (botCount < 1) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.addBot(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen, 0));
            } else if (!snap.fastBotMode()) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.toggleFastBot(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen));
            }
            actionCooldownTicks = 10;
        }
        subTicks++;
        if (subTicks > 1200) {
            throw new IllegalStateException(
                    "LifeGame lobby configure timed out (course=" + snap.course() + " rateTier=" + snap.rateTier()
                            + " humans=" + humanCount + " bots=" + botCount + " fastBot=" + snap.fastBotMode()
                            + " canStart=" + snap.canStart() + ")");
        }
    }

    private void tickLifeReadyStart(Minecraft client) {
        FuguLifeGameScreen screen = requireScreen(client, FuguLifeGameScreen.class);
        LifeGameSnapshot snap = screen.currentSnapshot();
        if (!"LOBBY".equalsIgnoreCase(snap.phase())) {
            subTicks = 0;
            phase = Phase.LIFE_MATCH_WAIT;
            return;
        }
        int gen = (int) screen.closeGuard().generation();
        SeatView viewer = findViewerSeat(snap);
        if (viewer != null && !viewer.ready()) {
            if (actionCooldownTicks == 0) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.readyToggle(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen));
                actionCooldownTicks = 10;
            }
            subTicks++;
            if (subTicks > 600) {
                throw new IllegalStateException("Host failed to become ready in LifeGame lobby");
            }
            return;
        }
        if (!snap.canStart()) {
            subTicks++;
            if (subTicks > 600) {
                throw new IllegalStateException(
                        "LifeGame canStart remained false (peer ready/seat missing; phase=" + snap.phase()
                                + " canStart=" + snap.canStart() + ")");
            }
            return;
        }
        if (actionCooldownTicks == 0) {
            if (LoungeNetworking.sendLifeGameAction(LifeGameAction.startMatch(
                    snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen))) {
                actionCooldownTicks = 15;
                subTicks = 0;
                phase = Phase.LIFE_MATCH_WAIT;
                return;
            }
            actionCooldownTicks = 10;
        }
        subTicks++;
        if (subTicks > 600) {
            throw new IllegalStateException("LifeGame startMatch send repeatedly failed");
        }
    }

    private void tickLifeMatchWait(Minecraft client, long now) {
        FuguLifeGameScreen screen = requireScreen(client, FuguLifeGameScreen.class);
        LifeGameSnapshot snap = screen.currentSnapshot();
        String p = snap.phase().trim().toUpperCase(Locale.ROOT);
        if (!"LOBBY".equals(p) && !"LOCKING".equals(p) && snap.viewerInConfirmedMatch()
                && snap.viewerSeatIndex() >= 0) {
            recordPass(
                    "lifegame_match_active",
                    "phase=" + p + " viewerInConfirmedMatch=true seat=" + snap.viewerSeatIndex(),
                    now);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.LIFE_LOCK_SHOT;
            return;
        }
        subTicks++;
        if (subTicks > 600) {
            throw new IllegalStateException(
                    "LifeGame match did not become confirmed (phase=" + p + " canStart=" + snap.canStart()
                            + " confirmed=" + snap.viewerInConfirmedMatch() + " seat=" + snap.viewerSeatIndex()
                            + " banner=" + snap.statusBanner() + ")");
        }
        if ("LOBBY".equals(p) && subTicks % 25 == 0 && actionCooldownTicks == 0) {
            int gen = (int) screen.closeGuard().generation();
            SeatView viewer = findViewerSeat(snap);
            if (viewer != null && !viewer.ready()) {
                LoungeNetworking.sendLifeGameAction(LifeGameAction.readyToggle(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen));
                actionCooldownTicks = 12;
            } else if (snap.canStart()) {
                if (LoungeNetworking.sendLifeGameAction(LifeGameAction.startMatch(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(), snap.turnSeq(), gen))) {
                    actionCooldownTicks = 20;
                }
            }
        }
    }

    private void tickLifeLockShot(Minecraft client, long now) {
        FuguLifeGameScreen screen = requireScreen(client, FuguLifeGameScreen.class);
        LifeGameSnapshot snap = screen.currentSnapshot();
        if (!snap.viewerInConfirmedMatch() || screen.isBackToMenuEnabled()) {
            throw new IllegalStateException(
                    "LifeGame lock precondition failed (confirmed=" + snap.viewerInConfirmedMatch()
                            + " isBackToMenuEnabled=" + screen.isBackToMenuEnabled() + " phase=" + snap.phase() + ")");
        }
        boolean canLeave = HubMenuReturnGuard.canLeaveForMenu(screen);
        if (canLeave) {
            throw new IllegalStateException(
                    "HubMenuReturnGuard.canLeaveForMenu must be false during confirmed 2-player LifeGame match");
        }
        lifegameLockedOk = true;
        lockScreenInstance = screen;
        moveCursorTo(client, screen, 4.0, 4.0);
        captureScreenshot(client, "12_two_player_match_locked_back.png");
        recordPass(
                "12_two_player_match_locked_back",
                "phase=" + snap.phase() + " confirmed=true canLeaveForMenu=false isBackToMenuEnabled=false"
                        + " seat=" + snap.viewerSeatIndex(),
                now);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.LIFE_LOCK_ATTEMPT;
    }

    private void tickLifeLockAttempt(Minecraft client, long now) {
        FuguLifeGameScreen screen = requireScreen(client, FuguLifeGameScreen.class);
        lastBackMethod = clickBackToMenu(client, screen);
        boolean hubRequested = HubClientMod.requestOpenMenu(client);
        String escResult = dispatchEscapeKey(screen);
        if (client.gui.screen() != screen) {
            throw new IllegalStateException(
                    "ESC closed the locked LifeGame screen during confirmed match (actual="
                            + screenName(client) + ", esc=" + escResult + ")");
        }
        recordPass(
                "lifegame_lock_attempts_sent",
                "backMethod=" + lastBackMethod + " requestOpenMenuReturned=" + hubRequested
                        + " esc=" + escResult + " screenRetained=true",
                now);
        subTicks = 0;
        tickWait = 40;
        phase = Phase.LIFE_PEER_SURVIVED_WAIT;
    }

    private void tickLifePeerSurvivedWait(Minecraft client, long now) throws IOException {
        Screen active = client.gui.screen();
        if (active != lockScreenInstance) {
            throw new IllegalStateException(
                    "LifeGame screen changed after locked back attempts (actual=" + screenName(client)
                            + ", method=" + lastBackMethod + ")");
        }
        FuguLifeGameScreen screen = requireScreen(client, FuguLifeGameScreen.class);
        LifeGameSnapshot snap = screen.currentSnapshot();
        if (!snap.viewerInConfirmedMatch()) {
            throw new IllegalStateException(
                    "LifeGame confirmed match lost after locked back attempts (phase=" + snap.phase() + ")");
        }
        Path dir = resolveOutDir(client);
        if (!lockDoneFlagWritten) {
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("host-lock-done.flag"),
                    "user=" + user + "\nlockDoneAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
            lockDoneFlagWritten = true;
        }
        if (Files.isRegularFile(dir.resolve("peer-lock-survived.flag"))) {
            String aliveDetail = readFlagValue(dir.resolve("peer-match-alive.flag"), "aliveAtMs");
            peerSurvivedOk = true;
            recordPass(
                    "peer_unaffected_after_lock_attempts",
                    "peer-lock-survived.flag present peerAliveAtMs=" + aliveDetail
                            + " hostPhase=" + snap.phase() + " confirmed=true",
                    now);
            subTicks = 0;
            tickWait = 6;
            phase = Phase.LIFE_LEAVE_WAIT;
            return;
        }
        subTicks++;
        if (subTicks > 400) {
            throw new IllegalStateException(
                    "peer-lock-survived.flag not seen within 400 ticks after lock attempts"
                            + " (peer may have been disconnected/screen-broken by the attempts)");
        }
    }

    private void tickLifeLeaveWait(Minecraft client) {
        if (!lifeForfeitSent) {
            sendCommand(client, "lounge lifegame forfeit");
            lifeForfeitSent = true;
            subTicks = 0;
            tickWait = 6;
            return;
        }
        if (subTicks == 30 && !lifeLeaveSent) {
            sendCommand(client, "lounge lifegame leave");
            lifeLeaveSent = true;
        }
        LifeGameSnapshot cur = LifeGameClientState.get().current();
        boolean closed = cur == null || !cur.open();
        if (closed && !(client.gui.screen() instanceof FuguLifeGameScreen)) {
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CARD_GIVE_WAIT;
            return;
        }
        subTicks++;
        if (subTicks == 90) {
            closeCurrentScreen(client);
        }
        if (subTicks > 300) {
            // Best-effort exit: UI already closed above; table removal happens in CLEANUP.
            LOG.warn("navigation-wave-b lifegame leave did not fully close within 300 ticks; continuing");
            closeCurrentScreen(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CARD_GIVE_WAIT;
        }
    }

    // ------------------------------------------------------------------ card table solo lock guard

    private void tickCardGiveWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        if (!cardGiveSent) {
            sendCommand(client, "lounge admin give card");
            cardGiveSent = true;
            subTicks = 0;
            tickWait = 4;
            return;
        }
        int slot = findHotbarSlot(player, Items.SPRUCE_SLAB);
        if (slot < 0) {
            subTicks++;
            if (subTicks == 80) {
                sendCommand(client, "lounge admin give card");
            }
            if (subTicks > 300) {
                throw new IllegalStateException("Card table item (spruce_slab) not received within 300 ticks");
            }
            return;
        }
        recordPass("card_give_table", "slot=" + slot, now);
        sendCommand(client, "tp " + user + " 10000.5 150 9996.5 facing 10003.5 149.5 9996.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CARD_PLACE;
    }

    private void tickCardPlace(Minecraft client) {
        LocalPlayer player = requirePlayer(client);
        if (client.gameMode == null) {
            throw new IllegalStateException("Missing gameMode for card table placement");
        }
        int slot = findHotbarSlot(player, Items.SPRUCE_SLAB);
        if (slot < 0) {
            throw new IllegalStateException("Card table item missing before placement");
        }
        player.getInventory().setSelectedSlot(slot);
        clearClientChat(client);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(10003.5, 150.0, 9996.5), Direction.UP, CARD_SUPPORT_POS, false));
        subTicks = 0;
        phase = Phase.CARD_PLACE_WAIT;
    }

    private void tickCardPlaceWait(Minecraft client, long now) {
        LocalPlayer player = requirePlayer(client);
        int slot = findHotbarSlot(player, Items.SPRUCE_SLAB);
        if (slot >= 0) {
            subTicks++;
            if (subTicks == 40 && client.gameMode != null) {
                player.getInventory().setSelectedSlot(slot);
                client.gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(
                                new Vec3(10003.5, 150.0, 9996.5), Direction.UP, CARD_SUPPORT_POS, false));
            }
            if (subTicks > 300) {
                throw new IllegalStateException("Card table item was not consumed on placement");
            }
            return;
        }
        recordPass("card_place_table", "placed at 10003,150,9996", now);
        sendCommand(client, "tp " + user + " 10001.5 150 9996.5 facing 10003.0 150.8 9996.5");
        sendCommand(client, "lounge play uno solo");
        cardPlaySent = true;
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CARD_LOCK_WAIT;
    }

    private void tickCardLockWait(Minecraft client, long now) {
        if (client.gui.screen() instanceof FuguCardTableScreen screen) {
            LoungeSnapshot snap = screen.currentSnapshot();
            LoungeSnapshot.TableView tv = snap.table();
            if (snap.open()
                    && tv != null
                    && "UNO".equalsIgnoreCase(tv.gameType())
                    && !tv.viewerHand().isEmpty()) {
                cardInstallId = snap.installId() == null ? "" : snap.installId();
                boolean canLeave = HubMenuReturnGuard.canLeaveForMenu(screen);
                boolean canReturn = screen.fuguCanReturnToMenu();
                if (canLeave || canReturn) {
                    throw new IllegalStateException(
                            "CardTable match lock failed (canLeaveForMenu=" + canLeave
                                    + " fuguCanReturnToMenu=" + canReturn + " phase=" + tv.phase()
                                    + " viewerSeat=" + tv.viewerSeatIndex() + ")");
                }
                var rect = screen.backToMenuRect();
                if (rect == null || rect.isEmpty()) {
                    throw new IllegalStateException("CardTable backToMenuRect is empty during active match");
                }
                recordPass(
                        "card_table_match_locked",
                        "game=UNO phase=" + tv.phase() + " canLeaveForMenu=false fuguCanReturnToMenu=false"
                                + " backRect=(" + rect.x() + "," + rect.y() + "," + rect.width() + "x"
                                + rect.height() + ")",
                        now);
                lockScreenInstance = screen;
                subTicks = 0;
                tickWait = 4;
                phase = Phase.CARD_LOCK_ATTEMPT;
                return;
            }
        }
        subTicks++;
        if (subTicks == 100 && !cardPlaySent) {
            sendCommand(client, "lounge play uno solo");
            cardPlaySent = true;
        }
        if (subTicks > 400) {
            throw new IllegalStateException(
                    "FuguCardTableScreen UNO match did not become active within 400 ticks (actual="
                            + screenName(client) + ")");
        }
    }

    private void tickCardLockAttempt(Minecraft client, long now) {
        FuguCardTableScreen screen = requireScreen(client, FuguCardTableScreen.class);
        lastBackMethod = clickBackToMenu(client, screen);
        boolean hubRequested = HubClientMod.requestOpenMenu(client);
        String escResult = dispatchEscapeKey(screen);
        if (client.gui.screen() != screen) {
            throw new IllegalStateException(
                    "ESC closed the locked CardTable screen during active match (actual="
                            + screenName(client) + ", esc=" + escResult + ")");
        }
        recordPass(
                "card_table_lock_attempts_sent",
                "backMethod=" + lastBackMethod + " requestOpenMenuReturned=" + hubRequested
                        + " esc=" + escResult + " screenRetained=true",
                now);
        subTicks = 0;
        tickWait = 40;
        phase = Phase.CARD_LEAVE_WAIT;
    }

    private void tickCardLeaveWait(Minecraft client) {
        Screen active = client.gui.screen();
        if (subTicks == 0) {
            if (active != lockScreenInstance) {
                throw new IllegalStateException(
                        "CardTable screen changed after locked back attempts (actual=" + screenName(client) + ")");
            }
            cardTableLockedOk = true;
            sendCommand(client, "lounge leave");
        }
        if (!LoungeClientState.get().current().open() && client.gui.screen() == null) {
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CLEANUP;
            return;
        }
        subTicks++;
        if (subTicks == 60) {
            closeCurrentScreen(client);
            sendCommand(client, "lounge leave");
        }
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "CardTable screen did not close after lounge leave within 300 ticks (actual="
                            + screenName(client) + ")");
        }
    }

    // ------------------------------------------------------------------ cleanup / finish

    private void tickCleanup(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "lounge leave");
        sendCommand(client, "lounge lifegame leave");
        sendCommand(client, "tp " + user + " 10001.5 150 9996.5");
        sendCommand(
                client,
                "lounge remove " + (cardInstallId != null && !cardInstallId.isEmpty() ? cardInstallId : "near"));
        sendCommand(client, "tp " + user + " 10001.2 150 10002.5");
        sendCommand(
                client,
                "lounge remove " + (lifeInstallId != null && !lifeInstallId.isEmpty() ? lifeInstallId : "near"));
        setBlockAir(client, ANVIL_EAST);
        setBlockAir(client, ANVIL_NORTH);
        setBlockAir(client, BREWING_POS);
        setBlockAir(client, FURNACE_POS);
        setBlockAir(client, SMOKER_POS);
        setBlockAir(client, BLAST_POS);
        setBlockAir(client, new BlockPos(10003, 150, 9996));
        setBlockAir(client, new BlockPos(10003, 150, 10002));
        sendCommand(client, "clear " + user);
        writeStopFlagsSafe(client);
        subTicks = 0;
        tickWait = 12;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        if (screenshots.size() != EXPECTED_SHOTS) {
            throw new IllegalStateException(
                    "Expected " + EXPECTED_SHOTS + " screenshots, got " + screenshots.size());
        }
        for (ScreenshotRecord shot : screenshots) {
            Path p = Path.of(shot.path());
            if (!Files.isRegularFile(p) || shot.bytes() < MIN_SCREENSHOT_BYTES) {
                throw new IllegalStateException(
                        "Invalid screenshot " + shot.name() + " (bytes=" + shot.bytes() + ")");
            }
        }
        String missing = missingRequiredFields();
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Required evidence fields missing: " + missing);
        }
        recordPass(
                "cleanup_and_verify",
                "12 screenshots verified (>=10KB), stations+tables cleaned, peer lock-survived proven",
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private boolean requiredFieldsOk() {
        return missingRequiredFields().isEmpty();
    }

    private String missingRequiredFields() {
        List<String> missing = new ArrayList<>();
        if (!anvilChipOk) missing.add("anvilChipOk");
        if (!forgeOpenedOk) missing.add("forgeOpenedOk");
        if (!forgeBackOk) missing.add("forgeBackOk");
        if (!brewingChipOk) missing.add("brewingChipOk");
        if (!alchemyOpenedOk) missing.add("alchemyOpenedOk");
        if (!alchemyBackOk) missing.add("alchemyBackOk");
        if (!furnaceChipOk) missing.add("furnaceChipOk");
        if (!furnaceRecipeOk) missing.add("furnaceRecipeOk");
        if (!smokerChipOk) missing.add("smokerChipOk");
        if (!cookingOpenedOk) missing.add("cookingOpenedOk");
        if (!cookingBackOk) missing.add("cookingBackOk");
        if (!blastNoChipOk) missing.add("blastNoChipOk");
        if (!traderBackOk) missing.add("traderBackOk");
        if (!casinoBackOk) missing.add("casinoBackOk");
        if (!hudBackOk) missing.add("hudBackOk");
        if (!lifegameLockedOk) missing.add("lifegameLockedOk");
        if (!peerSurvivedOk) missing.add("peerSurvivedOk");
        if (!cardTableLockedOk) missing.add("cardTableLockedOk");
        if (screenshots.size() < EXPECTED_SHOTS) {
            missing.add("screenshotCount>=12 (actual=" + screenshots.size() + ")");
        }
        return String.join(",", missing);
    }

    // ------------------------------------------------------------------ helpers

    private static <T extends Screen> T requireScreen(Minecraft client, Class<T> cls) {
        Screen active = client.gui.screen();
        if (cls.isInstance(active)) {
            return cls.cast(active);
        }
        throw new IllegalStateException(
                "Expected " + cls.getSimpleName() + ", actual="
                        + (active == null ? "null" : active.getClass().getSimpleName())
                        + " at phase check");
    }

    private static LocalPlayer requirePlayer(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            throw new IllegalStateException("LocalPlayer is null");
        }
        return player;
    }

    private static SeatView findViewerSeat(LifeGameSnapshot snap) {
        if (snap == null || snap.viewerSeatIndex() < 0) {
            return null;
        }
        for (SeatView s : snap.seats()) {
            if (s.seatIndex() == snap.viewerSeatIndex() && s.occupied()) {
                return s;
            }
        }
        return null;
    }

    private static int findHotbarSlot(LocalPlayer player, Item target) {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(target)) {
                return i;
            }
        }
        return -1;
    }

    private static Button findButtonContaining(Screen screen, String needle) {
        if (screen == null) {
            return null;
        }
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button btn && widget.getMessage().getString().contains(needle)) {
                return btn;
            }
        }
        return null;
    }

    private static int countButtonsContaining(Screen screen, String needle) {
        int count = 0;
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button btn && btn.getMessage().getString().contains(needle)) {
                count++;
            }
        }
        return count;
    }

    private static Button findBackButton(Screen screen) {
        if (screen == null) {
            return null;
        }
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button btn) {
                String label = btn.getMessage().getString().trim();
                if ("← メニュー".equals(label) || "←メニュー".equals(label)) {
                    return btn;
                }
            }
        }
        return null;
    }

    private static boolean isRecipeBookOpen(Screen screen) {
        return screen instanceof AbstractRecipeBookScreenAccessor acc
                && acc.fugu$recipeBookComponent() != null
                && acc.fugu$recipeBookComponent().isVisible();
    }

    private static void closeRecipeBookViaToggle(Minecraft client, Screen screen) {
        ImageButton recipeBtn = findRecipeBookButton(screen);
        if (recipeBtn == null) {
            throw new IllegalStateException(
                    "Recipe book is open but its toggle ImageButton was not found (widgets="
                            + widgetLabels(screen) + ")");
        }
        clickWidget(client, screen, recipeBtn);
    }

    private static ImageButton findRecipeBookButton(Screen screen) {
        // Vanilla recipe-book toggle sits at the container's left edge; prefer the
        // leftmost visible ImageButton so a right-side chip toggle is never mistaken for it.
        ImageButton best = null;
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof ImageButton img && widget.visible) {
                if (best == null || img.getX() < best.getX()) {
                    best = img;
                }
            }
        }
        return best;
    }

    private static String widgetLabels(Screen screen) {
        List<String> labels = new ArrayList<>();
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            String label = widget.getMessage().getString();
            labels.add(label + (widget.visible ? "" : "[hidden]"));
            if (labels.size() >= 24) {
                labels.add("...");
                break;
            }
        }
        return String.join(" | ", labels);
    }

    private static String widgetRect(AbstractWidget widget) {
        return "(" + widget.getX() + "," + widget.getY() + "," + widget.getWidth() + "x" + widget.getHeight()
                + " visible=" + widget.visible + " active=" + widget.active + ")";
    }

    /** Returns a detail string when the widget overlaps the container body, else null. */
    private static String containerOverlapDetail(Screen screen, AbstractWidget widget) {
        if (!(screen instanceof AbstractContainerScreenAccessor acc)) {
            return null;
        }
        int cx = acc.fugu$leftPos();
        int cy = acc.fugu$topPos();
        int cw = acc.fugu$imageWidth();
        int ch = acc.fugu$imageHeight();
        int wx = widget.getX();
        int wy = widget.getY();
        int wr = wx + widget.getWidth();
        int wb = wy + widget.getHeight();
        boolean overlap = wx < cx + cw && wr > cx && wy < cy + ch && wb > cy;
        return overlap
                ? "widget=(" + wx + "," + wy + "," + widget.getWidth() + "x" + widget.getHeight()
                        + ") container=(" + cx + "," + cy + "," + cw + "x" + ch + ")"
                : null;
    }

    private static void assertRightOfContainer(Screen screen, AbstractWidget widget, String label) {
        if (!(screen instanceof AbstractContainerScreenAccessor acc)) {
            return;
        }
        int containerCenterX = acc.fugu$leftPos() + acc.fugu$imageWidth() / 2;
        int widgetCenterX = widget.getX() + widget.getWidth() / 2;
        if (widgetCenterX <= containerCenterX) {
            throw new IllegalStateException(
                    label + " chip is not right of container (widgetCenterX=" + widgetCenterX
                            + " containerCenterX=" + containerCenterX + ")");
        }
    }

    /**
     * Clicks the {@code ← メニュー} control via the real widget if present, otherwise via the
     * screen-specific canvas rect (LifeGame layout rect / CardTable backToMenuRect).
     * Returns the method used, or {@code "none"}.
     */
    private String clickBackToMenu(Minecraft client, Screen screen) {
        if (screen == null) {
            return "none";
        }
        Button back = findBackButton(screen);
        if (back != null) {
            clickWidget(client, screen, back);
            return "widget:" + back.getMessage().getString().trim();
        }
        if (screen instanceof FuguLifeGameScreen life) {
            var rect = LifeGameLayoutMath.computeFullLayout(
                    Math.max(1, life.width), Math.max(1, life.height)).backToMenuBtn();
            if (rect != null && rect.w() > 0 && rect.h() > 0) {
                clickScreenPoint(client, life, rect.x() + rect.w() * 0.5, rect.y() + rect.h() * 0.5);
                return "lifegameRect";
            }
            life.triggerBackToMenu();
            return "lifegameTrigger";
        }
        if (screen instanceof FuguCardTableScreen card) {
            var rect = card.backToMenuRect();
            if (rect != null && !rect.isEmpty()) {
                clickScreenPoint(
                        client, card, rect.x() + rect.width() * 0.5, rect.y() + rect.height() * 0.5);
                return "cardTableRect";
            }
            return "none";
        }
        if (screen instanceof FuguCasinoScreen casino) {
            var rect = casino.backToMenuRect();
            if (rect != null && !rect.isEmpty()) {
                clickScreenPoint(
                        client, casino, rect.x() + rect.width() * 0.5, rect.y() + rect.height() * 0.5);
                return "casinoRect";
            }
            return "none";
        }
        return "none";
    }

    /**
     * Fail-closed bot-name guard (Patrol-3): refuses to run under any account whose
     * client user name is not one of {@code fugubot1}..{@code fugubot3}, so a human OP
     * account can never be driven by this scenario.
     */
    private void assertBotUserAllowlisted(Minecraft client) {
        if (botUserGuardChecked) {
            return;
        }
        String name = client.getUser() == null ? null : client.getUser().getName();
        if (name == null || !BOT_USER_ALLOWLIST.contains(name)) {
            throw new IllegalStateException(
                    "Refusing to run navigation-wave-b with non-bot user '" + name
                            + "' (allowlist=fugubot1,fugubot2,fugubot3)");
        }
        botUserGuardChecked = true;
    }

    /**
     * Sends a real ESC {@code keyPressed(KeyEvent)} through the screen's own handler
     * (reflection, same pathway as NavigationWaveD) and returns its result. Unlike a
     * welcome-screen dismiss there is deliberately no {@code onClose()} fallback: if
     * dispatch itself fails, the scenario fails closed instead of silently closing the
     * locked screen under test.
     */
    private static String dispatchEscapeKey(Screen screen) {
        try {
            Class<?> keyEventClass = Class.forName("net.minecraft.client.input.KeyEvent");
            Constructor<?> ctor = keyEventClass.getDeclaredConstructor(int.class, int.class, int.class);
            ctor.setAccessible(true);
            Object event = ctor.newInstance(GLFW.GLFW_KEY_ESCAPE, 1, 0);
            Method m = screen.getClass().getMethod("keyPressed", keyEventClass);
            Object result = m.invoke(screen, event);
            return "keyPressedKeyEvent=" + result;
        } catch (Throwable t) {
            throw new IllegalStateException(
                    "ESC keyPressed dispatch failed on " + screen.getClass().getSimpleName()
                            + " (" + t.getClass().getSimpleName() + ": " + t.getMessage() + ")",
                    t);
        }
    }

    private static void clickWidget(Minecraft client, Screen screen, AbstractWidget widget) {
        double cx = widget.getX() + widget.getWidth() * 0.5;
        double cy = widget.getY() + widget.getHeight() * 0.5;
        clickScreenPoint(client, screen, cx, cy);
    }

    private static void clickScreenPoint(Minecraft client, Screen screen, double cx, double cy) {
        moveCursorTo(client, screen, cx, cy);
        screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
    }

    private static void useItemOnBlock(Minecraft client, BlockPos pos) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
    }

    private boolean acceptPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui == null ? null : client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        Button acceptBtn = null;
        Button fallbackNonDecline = null;
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().trim().toLowerCase(Locale.ROOT);
                boolean isDecline = label.contains("いいえ")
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
            packAccepted = true;
            tickWait = Math.max(tickWait, 65);
            return true;
        }
        return false;
    }

    private static void moveCursorTo(Minecraft client, Screen screen, double guiX, double guiY) {
        if (client == null || screen == null) {
            return;
        }
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = guiX * window.getScreenWidth() / scaledW;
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

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot navigation-wave-b failed at phase={}: {}", phase, msg, t);
        bestEffortCleanup(client);
        writeStopFlagsSafe(client);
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
            client.options.setCameraType(CameraType.FIRST_PERSON);
            closeCurrentScreen(client);
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                sendCommand(client, "lounge leave");
                sendCommand(client, "lounge lifegame forfeit");
                sendCommand(client, "lounge lifegame leave");
                sendCommand(client, "tp " + user + " 10001.5 150 9996.5");
                sendCommand(client, "lounge remove near");
                sendCommand(client, "tp " + user + " 10001.2 150 10002.5");
                sendCommand(client, "lounge remove near");
                setBlockAir(client, ANVIL_EAST);
                setBlockAir(client, ANVIL_NORTH);
                setBlockAir(client, BREWING_POS);
                setBlockAir(client, FURNACE_POS);
                setBlockAir(client, SMOKER_POS);
                setBlockAir(client, BLAST_POS);
                setBlockAir(client, new BlockPos(10003, 150, 9996));
                setBlockAir(client, new BlockPos(10003, 150, 10002));
                sendCommand(client, "clear " + user);
            }
        } catch (Throwable ignored) {
        }
    }

    private void writeStopFlagsSafe(Minecraft client) {
        try {
            Path dir = resolveOutDir(client);
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("host-stop.flag"),
                    "user=" + user + "\nstoppedAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
            Files.writeString(
                    dir.resolve("done.flag"),
                    "status=host-finished\nfinishedAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
        }
    }

    private static String readFlagValue(Path path, String key) {
        try {
            if (path != null && Files.isRegularFile(path)) {
                for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                    if (line.startsWith(key + "=")) {
                        return line.substring(key.length() + 1).trim();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void setBlockAir(Minecraft client, BlockPos pos) {
        sendCommand(client, "setblock " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " minecraft:air");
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

    private static String screenName(Minecraft client) {
        if (client == null || client.gui == null || client.gui.screen() == null) {
            return "null";
        }
        return client.gui.screen().getClass().getSimpleName();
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

    private static boolean hasActiveOverlay(Minecraft client) {
        return client != null && client.gui != null && client.gui.overlay() != null;
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        if (hasActiveOverlay(client)) {
            throw new IllegalStateException(
                    "Refusing screenshot while LoadingOverlay is active: " + fileName);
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

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status) && requiredFieldsOk();
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"peerUser\": \"").append(escapeJson(PEER_USER)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"hardTimeoutMs\": ").append(HARD_TIMEOUT_MS).append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"error\": ")
                .append(error == null ? "null" : "\"" + escapeJson(error) + "\"")
                .append(",\n");
        sb.append("  \"evidence\": {\n");
        appendBool(sb, "anvilChipOk", anvilChipOk, true);
        appendBool(sb, "forgeOpenedOk", forgeOpenedOk, true);
        appendBool(sb, "forgeBackOk", forgeBackOk, true);
        appendBool(sb, "brewingChipOk", brewingChipOk, true);
        appendBool(sb, "alchemyOpenedOk", alchemyOpenedOk, true);
        appendBool(sb, "alchemyBackOk", alchemyBackOk, true);
        appendBool(sb, "furnaceChipOk", furnaceChipOk, true);
        appendBool(sb, "furnaceRecipeOk", furnaceRecipeOk, true);
        appendBool(sb, "smokerChipOk", smokerChipOk, true);
        appendBool(sb, "cookingOpenedOk", cookingOpenedOk, true);
        appendBool(sb, "cookingBackOk", cookingBackOk, true);
        appendBool(sb, "blastNoChipOk", blastNoChipOk, true);
        appendBool(sb, "traderBackOk", traderBackOk, true);
        appendBool(sb, "casinoBackOk", casinoBackOk, true);
        appendBool(sb, "hudBackOk", hudBackOk, true);
        appendBool(sb, "lifegameLockedOk", lifegameLockedOk, true);
        appendBool(sb, "peerSurvivedOk", peerSurvivedOk, true);
        appendBool(sb, "cardTableLockedOk", cardTableLockedOk, true);
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("    \"forgeAnvil\": \"").append(escapeJson(forgeAnvilDetail)).append("\",\n");
        sb.append("    \"furnaceRecipe\": \"").append(escapeJson(furnaceRecipeDetail)).append("\"\n");
        sb.append("  },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult sr = stepResults.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(sr.name()))
                    .append("\", \"status\": \"").append(escapeJson(sr.status()))
                    .append("\", \"detail\": \"").append(escapeJson(sr.detail()))
                    .append("\", \"durationMs\": ").append(sr.durationMs()).append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord sc = screenshots.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(sc.name()))
                    .append("\", \"path\": \"").append(escapeJson(sc.path()))
                    .append("\", \"bytes\": ").append(sc.bytes()).append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={}, pass={})", reportPath, status, pass);
    }

    private static void appendBool(StringBuilder sb, String key, boolean value, boolean comma) {
        sb.append("    \"").append(key).append("\": ").append(value).append(comma ? ",\n" : "\n");
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> out.append(c < 0x20 ? String.format(Locale.ROOT, "\\u%04x", (int) c) : c);
            }
        }
        return out.toString();
    }
}
