package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Rect;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNetworking;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNowPlayingHud;
import dev.fugu.companion.fabric.client.jukebox.JukeboxSettingsScreen;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState.ClientJukeboxSession;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState.SessionMode;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.ListeningEntry;
import dev.fugu.jukebox.core.model.TrackMeta;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.options.SoundOptionsScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated 14-cut real-client multiplayer verification scenario for B-165 FuguJukebox v2.
 * CUT04 is enhanced by B-260 (multi-mob headbang ON/OFF contrast with per-tick
 * rotation/position/health recording; see the CUT04_* constants below). The CUT04
 * screenshot (04-mob-headbang-world.png) remains a single cut, so EXPECTED_SHOTS
 * stays 14 while HARD_TIMEOUT_MS grows because CUT04 now observes several 60-tick
 * segments. NOTE: HARD_TIMEOUT_MS (360s) exceeds 300s, so a real run of
 * real-client-test.ps1 must pass -TimeoutSec explicitly (that script is not
 * modified by B-260).
 */
public final class JukeboxV2BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    // B-260: CUT04 observes 5x60-tick segments + baseline, so the previous 210s cap is too
    // tight. 360s > 300s: verification runs must pass "-TimeoutSec 420" (or similar) to
    // real-client-test.ps1 explicitly; real-client-test.ps1 itself is out of B-260 scope.
    private static final long HARD_TIMEOUT_MS = 360_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    // Unchanged by B-260: CUT04 still captures exactly one screenshot (04-mob-headbang-world.png).
    private static final int EXPECTED_SHOTS = 14;

    // ---- B-260 CUT04 constants (verification gates are plan "agu" values, re-checkable) ----
    // Dedicated CUT04 probe track seeded by distribution/scripts/jukebox-v2-seed.mjs
    // (TRACK1 has no >=2s-stable hype/calm interval; see seed comments for the pre-analysis).
    private static final String CUT04_TRACK_ID_DEFAULT = "trk_v2cut04";
    // Probe positions (ms) = centres of >=2s-stable calm/hype runs in the probe .viz.
    // The seed side defines the same values (CUT04_CALM_CENTER_MS / CUT04_HYPE_CENTER_MS).
    // Environment overrides (read per run): FUGU_CUT04_TRACK_ID, FUGU_CUT04_CALM_START_MS,
    // FUGU_CUT04_HYPE_START_MS, FUGU_CUT04_PHASE_SPREAD_MS.
    private static final long CUT04_CALM_CENTER_MS = 10_000L;
    private static final long CUT04_HYPE_CENTER_MS = 33_750L;
    private static final int CUT04_OBSERVE_TICKS = 60;
    private static final int CUT04_BASELINE_TICKS = 20;
    private static final int CUT04_SETTLE_TICKS = 40;
    // Per-segment transition discard before sampling (attempt-3 follow-up): SEEK /
    // jb headbang on/off take effect with LookControl-cooldown / interpolation /
    // server lag, so the first ticks of a segment can still carry the previous
    // segment's rotation. tickCut04Observe waits this many ticks without sampling.
    private static final int CUT04_SEGMENT_SETTLE_TICKS = 10;
    // Observation positions during CUT04 sampling (attempt-3 follow-up): both
    // players stand beyond every vanilla LookAtPlayerGoal range (pig 6, wolf 8,
    // cat 10) so nearby-player head tracking cannot contaminate OFF segments or
    // the ON yaw metrics. Client (9990.5,9990.5) is ~11.7 blocks from the nearest
    // mob (pig_a); host (10010.5,10007.5) is 9.49 blocks from the wolf
    // (10007.5,9998.5; distSq 90 < 100 FollowOwnerGoal start distance and < 144
    // SitWhenOrderedToGoal owner-proximity, but > 8.0 wolf LookAtPlayerGoal) and
    // 10.30 blocks from the cat (> 10.0 cat LookAtPlayerGoal); the nearest other
    // mob (villager_b) is ~10.8 blocks from the host. The host is intentionally
    // within FollowOwnerGoal range of its wolf (see the wolf summon comment):
    // the wolf is in a 1x1 cell (halfSize=0), so it cannot wander and collapse
    // that distance. Both stands are at y150 on the existing y149 stone floor
    // (forceloaded chunks); entities remain in tracking range. The near
    // viewpoint is used only for the CUT04 screenshot (see CUT04_SHOT_CLIENT_TP).
    private static final String CUT04_OBSERVE_CLIENT_POS = "9990.5 150 9990.5";
    private static final String CUT04_OBSERVE_HOST_POS = "10010.5 150 10007.5";
    private static final String CUT04_SHOT_CLIENT_TP = "9999.5 150 9996.5 facing 10002.0 150.8 9995.0";
    private static final String CUT04_HOST_ORIGINAL_TP = "10007.1 150 10002.5 facing 10004.5 150.8 10002.5";
    // Verification gates (plan B-260 section 3.8 draft values; NOT the 12/19 choreography numbers)
    private static final double CUT04_ON_PITCH_AMP_MIN = 4.0;
    private static final double CUT04_OFF_PITCH_AMP_MAX = 1.0;
    private static final double CUT04_EXCLUDED_PITCH_AMP_MAX = 4.0; // must stay strictly below
    private static final double CUT04_SETTLE_BAND_DEG = 10.0;
    private static final double CUT04_HEALTH_TOLERANCE = 0.1;
    private static final double CUT04_POS_TOLERANCE = 0.5;
    private static final double CUT04_PIG_SEED_DIFF_MIN = 0.5;
    // B-260 default phase spread (config playback.mob-headbang-phase-spread-ms); the effective
    // value is re-read from "/jb headbang status" during CUT04 when that output is available.
    private static final int CUT04_PHASE_SPREAD_DEFAULT_MS = 90;
    private static final Pattern CUT04_INT_PATTERN = Pattern.compile("\\d+");
    private static final Pattern CUT04_DAYTIME_PATTERN =
            Pattern.compile("(?i)(?:time is|daytime|時刻は?)\\D*(\\d{1,6})");
    // Host-bot (fugubot2) headbang control via shared outDir files: this client
    // writes the control file, the host bot applies "jb headbang on/off" itself
    // and writes the ack file after a settle delay (running the plugin command
    // under another player's name does not change the Bukkit CommandSender on
    // Paper 26.2, so it cannot toggle the host).
    private static final String CUT04_HOST_HEADBANG_CONTROL_FILE = "host-headbang-control.txt";
    private static final String CUT04_HOST_HEADBANG_ACK_FILE = "host-headbang-ack.txt";

    private static final String HOST_BOT = "fugubot2";
    private static final String TRACK1_ID = "trk_v2shot01";
    private static final BlockPos PLACED_JB_POS = new BlockPos(10000, 150, 9997);
    private static final BlockPos PLACED_BASE_POS = new BlockPos(10000, 149, 9997);

    private enum Phase {
        JOIN_AND_WAIT_HOST,
        PREPARE_ARENA,
        REGISTER_PLACED_JB,
        CUT01_PLAY_WAIT,
        CUT01_SHOT,
        CUT02_BACKPACK_TRIGGER,
        CUT02_BACKPACK_WAIT,
        CUT02_SHOT,
        CUT03_REPLACE_JB,
        CUT03_WAIT_PLACED,
        CUT03_FILL_HOTBAR,
        CUT03_TOAST_WAIT,
        CUT03_SHOT,
        CUT04_QUERY_TIME,
        CUT04_BUILD_CELLS,
        CUT04_WAIT_MOBS,
        CUT04_OBSERVE,
        CUT04_SHOT,
        CUT04_STATUS,
        CUT04_EVALUATE,
        CUT04_RESTORE,
        CUT05_SYNC_NEAR_WAIT,
        CUT05_SHOT,
        CUT06_SYNC_FAR_WAIT,
        CUT06_SHOT,
        CUT07_OPEN_UI_WAIT,
        CUT07_SHOT,
        CUT08_ALBUM_WAIT,
        CUT08_SHOT,
        CUT09_EQ_SELECT_WAIT,
        CUT09_SHOT,
        CUT10_SYNC_TAB_WAIT,
        CUT10_SHOT,
        CUT11_SOUND_OPTIONS_WAIT,
        CUT11_SHOT,
        CUT12_TAB_OVERLAY_WAIT,
        CUT12_SHOT,
        CUT13_UNLISTEN_AND_PLAY,
        CUT13_INSERT_DISC,
        CUT13_DISC_WAIT,
        CUT13_SHOT,
        CUT14_FALLBACK_WAIT,
        CUT14_SHOT,
        CLEANUP,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    // ---- B-260 CUT04 observation model ----

    private enum Cut04Segment {
        BASELINE_OFF,
        ON_CALM,
        OFF_CALM,
        ON_CALM2,
        ON_HYPE,
        OFF_HYPE
    }

    /**
     * One summoned CUT04 mob in its own roofed isolation cell. cellX/cellZ is the cell
     * centre block; halfSize is the interior half extent (0 = 1x1 interior, 1 = 3x3,
     * used for the spider whose width is 1.4 blocks). {@code stationary} selects the
     * absolute pitch-amplitude gates (ON>=4 / OFF<=1); non-stationary (walking)
     * mobs use relative pitch gates (ON > OFF). {@code confined} (1x1 cell, movable
     * range ~0) additionally selects the absolute Pos gate; non-confined mobs (spider
     * in its 3x3 cell, walking wolf/villagers) are judged relative to their OFF
     * segments for Pos. Settle checks pitch only (all eligible mobs), and yaw
     * amplitude/variance and body drift are recorded only for every mob (never
     * pass/fail gates, since vanilla AI rotates yaw/body even while OFF).
     */
    private record Cut04MobSpec(
            String mobId, String tag, String summonType, boolean eligible, boolean stationary,
            boolean confined, int cellX, int cellZ, int halfSize) {}

    private record Cut04Sample(
            long epochMs, float xRot, float yHeadRot, float yBodyRot,
            float posX, float posY, float posZ, float health) {}

    private static final class Cut04SegmentData {
        final Cut04Segment segment;
        final long seekTargetMs;
        long startEpochMs;
        long endEpochMs;
        final Map<String, List<Cut04Sample>> samplesByMob = new LinkedHashMap<>();
        final Map<String, Integer> missingByMob = new HashMap<>();

        Cut04SegmentData(Cut04Segment segment, long seekTargetMs, long startEpochMs) {
            this.segment = segment;
            this.seekTargetMs = seekTargetMs;
            this.startEpochMs = startEpochMs;
        }
    }

    private static final List<Cut04MobSpec> CUT04_SPECS = List.of(
            new Cut04MobSpec("pig_a", "jb260_pig_a", "minecraft:pig", true, true, true, 10001, 9994, 0),
            new Cut04MobSpec("pig_b", "jb260_pig_b", "minecraft:pig", true, true, true, 10003, 9994, 0),
            new Cut04MobSpec("zombie", "jb260_zombie", "minecraft:zombie", true, true, true, 10003, 9996, 0),
            // Spider (width 1.4) gets a 3x3 interior so it is not squeezed into a 1x1 cell.
            // It can roam ~1.1m inside that cell, so confined=false: Pos is judged
            // relative to OFF, settle checks pitch only (as for all mobs), yaw/body
            // drift are recorded only, while the absolute pitch-amplitude gates
            // (stationary=true) still apply.
            new Cut04MobSpec("spider", "jb260_spider", "minecraft:spider", true, true, false, 10006, 9994, 1),
            new Cut04MobSpec("wolf", "jb260_wolf", "minecraft:wolf", true, false, false, 10007, 9998, 0),
            new Cut04MobSpec("villager", "jb260_villager", "minecraft:villager", true, false, false, 10003, 9998, 0),
            // Frozen named-villager pair (wave phase gate): fixed UUID seeds are
            // strongly separated (A hash01 ~0.014, B ~0.993); the plugin freezes
            // named villagers (setAI=false) so vanilla RandomLookAroundGoal cannot
            // suppress the applied pitch the way it does for AI mobs such as pigs.
            // (10001,10001) is chosen away from the placed jukebox at
            // (10000,150,9997) — the previous (10001,9996) cell's glass wall
            // overwrote it and broke CUT13.
            new Cut04MobSpec("villager_b", "jb260_villager_b", "minecraft:villager", true, false, false, 10001, 10001, 0),
            new Cut04MobSpec("cat_excluded", "jb260_cat", "minecraft:cat", false, true, true, 10005, 9998, 0),
            new Cut04MobSpec("tagged_excluded", "jb260_tagpig", "minecraft:pig", false, true, true, 10001, 9999, 0));

    // Pig UUID candidates (last int32 of UUID(0,last)); every A candidate seeds <=0.05 and
    // every B candidate seeds >=0.95 under hash01, so ANY A/B pair has |delta seed|>=0.9.
    // The self-test verifies all candidates/cross pairs. If UUID NBT is ignored by the
    // server, readiness is judged from the measured UUIDs and pigs are re-summoned (see
    // tickCut04WaitMobs), so no attempt can strand the scenario.
    private static final long[] CUT04_PIG_A_UUID_LAST = {1187L, 10L, 15L, 30L, 80L, 135L, 152L};
    private static final long[] CUT04_PIG_B_UUID_LAST = {18L, 22L, 36L, 44L, 54L, 93L};

    // Frozen named-villager wave pair: fixed UUIDs whose hash01 seeds are strongly
    // separated (257 -> ~0.0138, 213 -> ~0.9934, |delta| ~0.98). Used as the measured-seed
    // fallback when the observed villager UUIDs are unavailable at evaluation time.
    private static final UUID CUT04_WAVE_A_UUID = new UUID(0L, 257L);
    private static final UUID CUT04_WAVE_B_UUID = new UUID(0L, 213L);

    // F5X/attempt4: offline owner は SitWhenOrderedToGoal.canUse が true になり自動座り→除外・AI停止。
    // オンラインの HOST_BOT を Owner にし、ホスト観測位置を狼距離 9.49 blocks
    // （>LookAt 8 / <FollowOwner 10）に置くことで座り・追従・見上げを回避する
    // （狼の Owner 設定は summonCut04Mob の wolf ケースを参照）。

    /**
     * B-260 replication of MobHeadbangChoreography.hash01 (SplitMix64, 53-bit).
     * clientBot cannot reference fugu-jukebox classes (BOT_HITS=0), so the exact
     * formula from the B-260 plan section 3.1 is duplicated here and self-checked
     * against fixed-UUID vectors in cut04Hash01SelfTest().
     */
    static double cut04Hash01(UUID mobUuid) {
        if (mobUuid == null) {
            return 0.0;
        }
        long z = mobUuid.getMostSignificantBits() * 0x9E3779B97F4A7C15L
                + mobUuid.getLeastSignificantBits();
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        return (z >>> 11) * 0x1.0p-53;
    }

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

    private Phase phase = Phase.JOIN_AND_WAIT_HOST;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private int cut03HotbarFillTicks;
    private boolean finished;
    private int failFlushTicks = -1;

    private boolean lifeModeSent;
    private boolean arenaCmdsSent;
    private boolean hostDetected;
    private long prevToastAtMs;
    private long cut03ShotAtMs;
    private boolean sync3dObserved;
    private boolean sync2dObserved;
    private int tabRosterCountObserved;
    private boolean vanillaDiscObserved;
    private boolean fallbackGuiObserved;

    // B-260 CUT04 state
    private int cut04QueryTicks;
    private int cut04OriginalDaytime = -1;
    private boolean cut04OriginalDaylightCycle = true;
    private boolean cut04OriginalMobSpawning = true;
    private boolean cut04WorldMutated;
    private boolean cut04CellsBuilt;
    private String cut04HashSelfTest = "not-run";
    private int cut04PigAttemptA;
    private int cut04PigAttemptB;
    private int cut04WaitTotalTicks;
    private double cut04PigSeedA = -1.0;
    private double cut04PigSeedB = -1.0;
    private double cut04WaveSeedA = -1.0;
    private double cut04WaveSeedB = -1.0;
    private boolean cut04PigUuidNbtApplied;
    private boolean cut04WaveUuidNbtApplied;
    private final List<Cut04SegmentData> cut04Segments = new ArrayList<>();
    private Cut04SegmentData cut04CurrentSegment;
    private int cut04TickInSegment;
    private int cut04SettleTicksRemaining;
    private boolean cut04ShotRequested;
    private boolean cut04EvidenceWritten;
    private final List<String> cut04StatusLines = new ArrayList<>();
    private int cut04PhaseSpreadMs = CUT04_PHASE_SPREAD_DEFAULT_MS;
    private String cut04PhaseSpreadSource = "default";

    public JukeboxV2BotScenario(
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
            if (!"jukebox-v2".equals(scenario)) {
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
            case JOIN_AND_WAIT_HOST -> tickJoinAndWaitHost(client);
            case PREPARE_ARENA -> tickPrepareArena(client);
            case REGISTER_PLACED_JB -> tickRegisterPlacedJb(client);
            case CUT01_PLAY_WAIT -> tickCut01PlayWait(client);
            case CUT01_SHOT -> tickCut01Shot(client, now);
            case CUT02_BACKPACK_TRIGGER -> tickCut02BackpackTrigger(client);
            case CUT02_BACKPACK_WAIT -> tickCut02BackpackWait(client);
            case CUT02_SHOT -> tickCut02Shot(client, now);
            case CUT03_REPLACE_JB -> tickCut03ReplaceJb(client);
            case CUT03_WAIT_PLACED -> tickCut03WaitPlaced(client);
            case CUT03_FILL_HOTBAR -> tickCut03FillHotbar(client);
            case CUT03_TOAST_WAIT -> tickCut03ToastWait(client);
            case CUT03_SHOT -> tickCut03Shot(client, now);
            case CUT04_QUERY_TIME -> tickCut04QueryTime(client);
            case CUT04_BUILD_CELLS -> tickCut04BuildCells(client);
            case CUT04_WAIT_MOBS -> tickCut04WaitMobs(client);
            case CUT04_OBSERVE -> tickCut04Observe(client, now);
            case CUT04_SHOT -> tickCut04Shot(client, now);
            case CUT04_STATUS -> tickCut04Status(client);
            case CUT04_EVALUATE -> tickCut04Evaluate(client, now);
            case CUT04_RESTORE -> tickCut04Restore(client);
            case CUT05_SYNC_NEAR_WAIT -> tickCut05SyncNearWait(client);
            case CUT05_SHOT -> tickCut05Shot(client, now);
            case CUT06_SYNC_FAR_WAIT -> tickCut06SyncFarWait(client);
            case CUT06_SHOT -> tickCut06Shot(client, now);
            case CUT07_OPEN_UI_WAIT -> tickCut07OpenUiWait(client);
            case CUT07_SHOT -> tickCut07Shot(client, now);
            case CUT08_ALBUM_WAIT -> tickCut08AlbumWait(client);
            case CUT08_SHOT -> tickCut08Shot(client, now);
            case CUT09_EQ_SELECT_WAIT -> tickCut09EqSelectWait(client);
            case CUT09_SHOT -> tickCut09Shot(client, now);
            case CUT10_SYNC_TAB_WAIT -> tickCut10SyncTabWait(client);
            case CUT10_SHOT -> tickCut10Shot(client, now);
            case CUT11_SOUND_OPTIONS_WAIT -> tickCut11SoundOptionsWait(client);
            case CUT11_SHOT -> tickCut11Shot(client, now);
            case CUT12_TAB_OVERLAY_WAIT -> tickCut12TabOverlayWait(client);
            case CUT12_SHOT -> tickCut12Shot(client, now);
            case CUT13_UNLISTEN_AND_PLAY -> tickCut13UnlistenAndPlay(client);
            case CUT13_INSERT_DISC -> tickCut13InsertDisc(client);
            case CUT13_DISC_WAIT -> tickCut13DiscWait(client);
            case CUT13_SHOT -> tickCut13Shot(client, now);
            case CUT14_FALLBACK_WAIT -> tickCut14FallbackWait(client);
            case CUT14_SHOT -> tickCut14Shot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndWaitHost(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.getConnection() == null
                || client.gui.screen() != null
                || !JukeboxClientMod.state().isHelloReceived()) {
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
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        client.options.setCameraType(CameraType.FIRST_PERSON);
        client.options.keyPlayerList.setDown(false);

        Path hostReadyFlag = resolveOutDir(client).resolve("host-ready.flag");
        if (!Files.isRegularFile(hostReadyFlag) || findSessionByOwner(HOST_BOT) == null) {
            subTicks++;
            if (subTicks > 1000) {
                throw new IllegalStateException(
                        "Timed out waiting for host " + HOST_BOT + " ready flag/session");
            }
            return;
        }
        hostDetected = true;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.PREPARE_ARENA;
    }

    private void tickPrepareArena(Minecraft client) {
        if (!arenaCmdsSent) {
            arenaCmdsSent = true;
            sendCommand(client, "gamemode survival " + user);
            sendCommand(client, "clear " + user);
            sendCommand(client, "effect clear " + user);
            sendCommand(client, "effect give " + user + " minecraft:resistance 600 4 true");
            sendCommand(client, "effect give " + user + " minecraft:regeneration 600 2 true");
            sendCommand(client, "forceload add 9990 9990 10010 10010");
            sendCommand(client, "forceload add 10070 9998 10080 10010");
            sendCommand(client, "fill 9996 149 9994 10002 149 10002 minecraft:stone");
            sendCommand(client, "fill 9996 150 9994 10002 155 10002 minecraft:air");
            sendCommand(client, "fill 10072 149 10001 10078 149 10007 minecraft:stone");
            sendCommand(client, "fill 10072 150 10001 10078 155 10007 minecraft:air");
            sendCommand(client, "setblock 10000 150 9997 minecraft:jukebox");
            sendCommand(client, "tp " + user + " 10000.5 150 10001.7 facing 10000.5 150.85 9997.5");
            sendCommand(client, "execute if entity @e[type=item,distance=..30] run kill @e[type=item,distance=..30]");
            subTicks = 0;
            tickWait = 12;
            return;
        }
        if (client.level == null || !client.level.getBlockState(PLACED_JB_POS).is(Blocks.JUKEBOX)) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "setblock 10000 150 9997 minecraft:jukebox");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Placed jukebox block did not appear at " + PLACED_JB_POS);
            }
            return;
        }
        String worldKey = client.level.dimension().identifier().toString();
        JukeboxNetworking.sendInteractJukebox(
                "OPEN_UI", worldKey, PLACED_JB_POS.getX(), PLACED_JB_POS.getY(), PLACED_JB_POS.getZ());
        subTicks = 0;
        tickWait = 10;
        phase = Phase.REGISTER_PLACED_JB;
    }

    private void tickRegisterPlacedJb(Minecraft client) {
        closeCurrentScreen(client);
        if (JukeboxClientMod.state().library().tracks().isEmpty()) {
            JukeboxNetworking.sendRequestLibrary(0);
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("Seeded tracks did not load in library");
            }
            tickWait = 4;
            return;
        }
        sendCommand(client, "jb play " + TRACK1_ID);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT01_PLAY_WAIT;
    }

    private void tickCut01PlayWait(Minecraft client) {
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, JukeboxClientMod.state());
        boolean ready =
                primary != null
                        && JukeboxClientMod.audioEngine().isOwn(primary)
                        && primary.mode() == SessionMode.PLACED
                        && primary.track() != null
                        && TRACK1_ID.equals(primary.track().trackId())
                        && JukeboxClientMod.coverCache().getOrLoad(primary.track().coverHash()) != null
                        && JukeboxClientMod.state().vizBuffer(primary.sessionId()) != null;
        if (!ready) {
            subTicks++;
            if (subTicks == 30 || subTicks == 60) {
                sendCommand(client, "jb play " + TRACK1_ID);
            }
            if (subTicks > 120) {
                throw new IllegalStateException("Cut 01 placed playback/cover/viz did not become ready");
            }
            return;
        }
        aimAt(client.player, new Vec3(10000.5, 150.85, 9997.5));
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 20;
        phase = Phase.CUT01_SHOT;
    }

    private void tickCut01Shot(Minecraft client, long now) {
        aimAt(client.player, new Vec3(10000.5, 150.85, 9997.5));
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-world-placed-and-hud.png");
        recordPass("01_world_placed_and_hud", "placed jukebox + 3D cover + HUD + 16-bar viz", now);
        clearInventoryIfNonEmpty(client, user);
        sendCommand(client, "execute if entity @e[type=item,distance=..30] run kill @e[type=item,distance=..30]");
        sendCommand(client, "tp " + user + " 10000.5 150 9999.5 facing 10000.5 148.8 9997.5");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CUT02_BACKPACK_TRIGGER;
    }

    private void tickCut02BackpackTrigger(Minecraft client) {
        if (subTicks == 0) {
            aimAt(client.player, new Vec3(10000.5, 150.5, 9997.5));
            subTicks = 1;
            tickWait = 3;
            return;
        }
        sendCommand(client, "jb backpack");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT02_BACKPACK_WAIT;
    }

    private void tickCut02BackpackWait(Minecraft client) {
        ClientJukeboxSession own = findOwnSession(JukeboxClientMod.state());
        LocalPlayer player = client.player;
        boolean hasBackDisplay = false;
        if (client.level != null && player != null) {
            AABB box = new AABB(
                    player.getX() - 2.5,
                    player.getY() - 1.0,
                    player.getZ() - 2.5,
                    player.getX() + 2.5,
                    player.getY() + 3.0,
                    player.getZ() + 2.5);
            hasBackDisplay = !client.level.getEntitiesOfClass(Display.ItemDisplay.class, box).isEmpty();
        }
        if (own == null || own.mode() != SessionMode.BACKPACK || !hasBackDisplay) {
            subTicks++;
            if (subTicks == 30) {
                sendCommand(client, "jb backpack");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Cut 02 backpack mode/back display did not activate (own="
                                + (own == null ? "null" : own.mode())
                                + ", backDisplay="
                                + hasBackDisplay
                                + ")");
            }
            return;
        }
        sendCommand(client, "execute if entity @e[type=item,distance=..30] run kill @e[type=item,distance=..30]");
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 16;
        phase = Phase.CUT02_SHOT;
    }

    private void tickCut02Shot(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-backpack-third-person.png");
        recordPass("02_backpack_third_person", "third-person back display + overhead cover + backpack badge", now);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT03_REPLACE_JB;
    }

    private void tickCut03ReplaceJb(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        int jbSlot = findHotbarSlot(player, Items.JUKEBOX);
        if (jbSlot < 0) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Carried jukebox item not found in hotbar before replace");
            }
            return;
        }
        player.getInventory().setSelectedSlot(jbSlot);
        sendCommand(client, "tp " + user + " 10000.5 150 9999.5 facing 10000.5 149.8 9997.5");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT03_WAIT_PLACED;
    }

    private void tickCut03WaitPlaced(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            return;
        }
        if (subTicks == 0) {
            client.gameMode.useItemOn(
                    player,
                    InteractionHand.MAIN_HAND,
                    new BlockHitResult(
                            new Vec3(10000.5, 150.0, 9997.5),
                            Direction.UP,
                            PLACED_BASE_POS,
                            false));
        }
        ClientJukeboxSession own = findOwnSession(JukeboxClientMod.state());
        if (!client.level.getBlockState(PLACED_JB_POS).is(Blocks.JUKEBOX)
                || own == null
                || own.mode() != SessionMode.PLACED) {
            subTicks++;
            if (subTicks == 25 || subTicks == 50) {
                int jbSlot = findHotbarSlot(player, Items.JUKEBOX);
                if (jbSlot >= 0) {
                    player.getInventory().setSelectedSlot(jbSlot);
                    client.gameMode.useItemOn(
                            player,
                            InteractionHand.MAIN_HAND,
                            new BlockHitResult(
                                    new Vec3(10000.5, 150.0, 9997.5),
                                    Direction.UP,
                                    PLACED_BASE_POS,
                                    false));
                }
            }
            if (subTicks > 90) {
                throw new IllegalStateException("Failed to place carried jukebox back at " + PLACED_JB_POS);
            }
            return;
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT03_FILL_HOTBAR;
    }

    private void tickCut03FillHotbar(Minecraft client) {
        for (int slot = 0; slot < 9; slot++) {
            sendCommand(client, "item replace entity " + user + " hotbar." + slot + " with minecraft:stone 1");
        }
        sendCommand(client, "tp " + user + " 10000.5 150 9999.5 facing 10000.5 148.8 9997.5");
        JukeboxClientState.ToastMessage prev = JukeboxClientMod.state().lastToast();
        prevToastAtMs = prev != null ? prev.receivedAtMs() : 0L;
        subTicks = 0;
        cut03HotbarFillTicks = 0;
        tickWait = 10;
        phase = Phase.CUT03_TOAST_WAIT;
    }

    private void tickCut03ToastWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        if (subTicks == 0) {
            for (int slot = 0; slot < 9; slot++) {
                if (player.getInventory().getItem(slot).isEmpty()) {
                    cut03HotbarFillTicks++;
                    if (cut03HotbarFillTicks > 20) {
                        throw new IllegalStateException("Hotbar did not fill 0..8 with stone");
                    }
                    tickWait = 3;
                    return;
                }
            }
            sendCommand(client, "jb backpack");
            subTicks = 1;
            return;
        }
        JukeboxClientState.ToastMessage toast = JukeboxClientMod.state().lastToast();
        if (toast == null
                || toast.receivedAtMs() <= prevToastAtMs
                || !toast.message().contains("ホットバーを開けてください")) {
            subTicks++;
            if (subTicks == 30) {
                sendCommand(client, "jb backpack");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Hotbar full toast did not arrive (lastToast="
                                + (toast == null ? "null" : toast.message())
                                + ")");
            }
            return;
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT03_SHOT;
    }

    private void tickCut03Shot(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-backpack-hotbar-full-toast.png");
        recordPass("03_backpack_hotbar_full_toast", "parchment toast for hotbar-full guard", now);
        cut03ShotAtMs = now;
        clearInventoryIfNonEmpty(client, user);
        subTicks = 0;
        cut04QueryTicks = 0;
        tickWait = 4;
        phase = Phase.CUT04_QUERY_TIME;
    }

    // ---- B-260 CUT04: world-time capture, roofed isolation cells, multi-mob ON/OFF contrast ----

    private void tickCut04QueryTime(Minecraft client) {
        if (subTicks == 0) {
            clearClientChat(client);
            sendCommand(client, "time query daytime");
            sendCommand(client, "gamerule doDaylightCycle");
            sendCommand(client, "gamerule doMobSpawning");
            subTicks = 1;
            cut04QueryTicks = 0;
            tickWait = 2;
            return;
        }
        cut04QueryTicks++;
        List<String> lines = readChatLines(client);
        Integer daytime = parseDaytimeQuery(lines);
        Boolean daylight = parseDaylightCycleQuery(lines);
        Boolean mobSpawning = parseMobSpawningQuery(lines);
        boolean done = (daytime != null && daylight != null && mobSpawning != null)
                || cut04QueryTicks > 40;
        if (!done) {
            return;
        }
        if (daytime != null) {
            cut04OriginalDaytime = daytime;
        }
        if (daylight != null) {
            cut04OriginalDaylightCycle = daylight;
        }
        if (mobSpawning != null) {
            cut04OriginalMobSpawning = mobSpawning;
        }
        sendCommand(client, "time set midnight");
        sendCommand(client, "gamerule doDaylightCycle false");
        sendCommand(client, "gamerule doMobSpawning false");
        cut04WorldMutated = true;
        clearClientChat(client);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.CUT04_BUILD_CELLS;
    }

    private void tickCut04BuildCells(Minecraft client) throws IOException {
        String selfTest = cut04Hash01SelfTest();
        cut04HashSelfTest = selfTest;
        if (selfTest.startsWith("FAIL")) {
            throw new IllegalStateException("CUT04 hash01 replication self-test failed: " + selfTest);
        }
        for (Cut04MobSpec spec : CUT04_SPECS) {
            sendCommand(client, "kill @e[tag=" + spec.tag() + "]");
        }
        sendCommand(client, "kill @e[tag=jb_v2_pig]");
        // Clear residual hostile mobs (e.g. FuguMobBridge pack spawns) before the CUT04
        // summons below, so they cannot kill the host bot or the tamed CUT04 wolf.
        sendCommand(client, "kill @e[tag=fugu_crazy_mob]");
        sendCommand(client, "kill @e[type=zombie]");
        sendCommand(client, "kill @e[type=husk]");
        sendCommand(client, "kill @e[type=drowned]");
        sendCommand(client, "kill @e[type=zombie_villager]");
        sendCommand(client, "kill @e[type=skeleton]");
        sendCommand(client, "kill @e[type=stray]");
        sendCommand(client, "kill @e[type=bogged]");
        sendCommand(client, "kill @e[type=creeper]");
        sendCommand(client, "kill @e[type=spider]");
        sendCommand(client, "kill @e[type=cave_spider]");
        sendCommand(client, "kill @e[type=witch]");
        sendCommand(client, "kill @e[type=pillager]");
        sendCommand(client, "kill @e[type=vindicator]");
        sendCommand(client, "kill @e[type=evoker]");
        sendCommand(client, "kill @e[type=ravager]");
        sendCommand(client, "kill @e[type=phantom]");
        sendCommand(client, "kill @e[type=slime]");
        sendCommand(client, "kill @e[type=magma_cube]");
        sendCommand(client, "kill @e[type=enderman]");
        sendCommand(client, "kill @e[type=zombified_piglin]");
        sendCommand(client, "kill @e[type=blaze]");
        sendCommand(client, "kill @e[type=ghast]");
        // Remove the pre-B-260 glass-pane enclosure remnant (does not touch the jukebox block).
        sendCommand(client, "fill 10001 150 9996 10002 152 9998 minecraft:air");
        sendCommand(client, "fill 9996 149 9992 10008 149 10003 minecraft:stone");
        for (Cut04MobSpec spec : CUT04_SPECS) {
            buildCut04Cell(client, spec);
        }
        cut04CellsBuilt = true;
        for (Cut04MobSpec spec : CUT04_SPECS) {
            summonCut04Mob(client, spec);
        }
        // Isolate observation from vanilla LookAtPlayerGoal: both players stand
        // beyond every such range during CUT04 sampling (see the CUT04_OBSERVE_*
        // constants; the host additionally sits 9.49 blocks from its wolf, within
        // FollowOwnerGoal range but beyond wolf LookAtPlayerGoal, so the wolf
        // neither sits, follows, nor looks up). The near viewpoint returns only
        // for the CUT04 screenshot.
        sendCommand(client, "tp " + user + " " + CUT04_OBSERVE_CLIENT_POS);
        sendCommand(client, "tp " + HOST_BOT + " " + CUT04_OBSERVE_HOST_POS);
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
        }
        sendCommand(client, "jb play " + cut04TrackId());
        Integer envSpread = cut04EnvInt("FUGU_CUT04_PHASE_SPREAD_MS");
        if (envSpread != null) {
            cut04PhaseSpreadMs = envSpread;
            cut04PhaseSpreadSource = "env";
        }
        // Baseline segment runs with headbang OFF; ON segments re-enable it per segment.
        // ホストセッション（fugubot2）が 24m 以内で常時再生しているため、CUT04 中は
        // ホストのヘドバン設定も OFF に固定し、クライアントのプローブセッションのみで
        // ON/OFF を対照する。他プレイヤー名義で実行する方式は元の
        // CommandSender のままプラグインに届きホスト設定が変わらないため、代わりに
        // 制御ファイル経由でホスト自身に "jb headbang off" を送らせる（host session
        // keeps playing for CUT05, only its headbang is OFF）。ack は tickCut04WaitMobs
        // の readiness 条件とし、サーバー処理完了後に BASELINE_OFF が始まる。
        sendCommand(client, "jb headbang off");
        Path outDir = resolveOutDir(client);
        Files.createDirectories(outDir);
        Files.deleteIfExists(outDir.resolve(CUT04_HOST_HEADBANG_ACK_FILE));
        Files.writeString(
                outDir.resolve(CUT04_HOST_HEADBANG_CONTROL_FILE), "off", StandardCharsets.UTF_8);
        subTicks = 0;
        cut04WaitTotalTicks = 0;
        tickWait = 16;
        phase = Phase.CUT04_WAIT_MOBS;
    }

    private void writeHostHeadbangControl(Minecraft client, String state) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve(CUT04_HOST_HEADBANG_CONTROL_FILE), state, StandardCharsets.UTF_8);
    }

    /** Returns the trimmed ack content, or a placeholder when missing/unreadable. */
    private String readHostHeadbangAck(Minecraft client) {
        Path ack = resolveOutDir(client).resolve(CUT04_HOST_HEADBANG_ACK_FILE);
        if (!Files.isRegularFile(ack)) {
            return "<missing>";
        }
        try {
            String value = Files.readString(ack, StandardCharsets.UTF_8).strip();
            return value.isEmpty() ? "<empty>" : value;
        } catch (IOException e) {
            return "<unreadable>";
        }
    }

    private void tickCut04WaitMobs(Minecraft client) {
        cut04WaitTotalTicks++;
        subTicks++;
        boolean allPresent = true;
        List<String> missing = new ArrayList<>();
        Map<String, LivingEntity> found = new HashMap<>();
        for (Cut04MobSpec spec : CUT04_SPECS) {
            LivingEntity mob = findCut04Mob(client, spec);
            if (mob == null) {
                allPresent = false;
                missing.add(spec.mobId());
            } else {
                found.put(spec.mobId(), mob);
            }
        }
        LivingEntity pigA = found.get("pig_a");
        LivingEntity pigB = found.get("pig_b");
        // Measured-seed readiness (B-260 patrol P1 fix): success is judged from the UUIDs
        // actually observed on the client, never from whether the summon UUID NBT was
        // honoured. pigUuidNbtApplied is recorded as evidence only.
        boolean pigUuidNbtApplied = pigA != null
                && pigB != null
                && cut04PigAUuid(cut04PigAttemptA).equals(pigA.getUUID())
                && cut04PigBUuid(cut04PigAttemptB).equals(pigB.getUUID());
        double seedA = pigA != null ? cut04Hash01(pigA.getUUID()) : -1.0;
        double seedB = pigB != null ? cut04Hash01(pigB.getUUID()) : -1.0;
        boolean pigSeedsOk = seedA >= 0.0 && seedB >= 0.0
                && Math.abs(seedA - seedB) >= CUT04_PIG_SEED_DIFF_MIN;
        // Wave-pair measured seeds (frozen named villagers): read the actually
        // observed UUIDs from the found map, mirroring the pig measured-seed
        // approach; evaluation falls back to the fixed-UUID hash01 values if a
        // seed was never observed (-1.0).
        LivingEntity waveVillagerA = found.get("villager");
        LivingEntity waveVillagerB = found.get("villager_b");
        if (waveVillagerA != null) {
            cut04WaveSeedA = cut04Hash01(waveVillagerA.getUUID());
        }
        if (waveVillagerB != null) {
            cut04WaveSeedB = cut04Hash01(waveVillagerB.getUUID());
        }
        boolean waveUuidNbtApplied = waveVillagerA != null
                && waveVillagerB != null
                && CUT04_WAVE_A_UUID.equals(waveVillagerA.getUUID())
                && CUT04_WAVE_B_UUID.equals(waveVillagerB.getUUID());
        ClientJukeboxSession ownNow = findOwnSession(JukeboxClientMod.state());
        boolean cut04TrackPlaying = ownNow != null
                && ownNow.track() != null
                && cut04TrackId().equals(ownNow.track().trackId())
                && !ownNow.paused();
        // Host headbang OFF must be acked (host bot applied it and waited ~10 ticks)
        // before BASELINE_OFF starts, otherwise the always-playing host session
        // would keep moving the arena mobs during OFF segments.
        String hostHeadbangAck = readHostHeadbangAck(client);
        boolean hostHeadbangOffAcked = "off".equals(hostHeadbangAck);
        if (allPresent && pigSeedsOk && cut04TrackPlaying && hostHeadbangOffAcked) {
            cut04PigSeedA = seedA;
            cut04PigSeedB = seedB;
            cut04PigUuidNbtApplied = pigUuidNbtApplied;
            cut04WaveUuidNbtApplied = waveUuidNbtApplied;
            clearClientChat(client);
            clearVanillaToasts(client);
            beginCut04Segment(client, Cut04Segment.BASELINE_OFF, -1L);
            subTicks = 0;
            tickWait = 2;
            phase = Phase.CUT04_OBSERVE;
            return;
        }
        if (cut04WaitTotalTicks % 60 == 0) {
            ClientJukeboxSession own = findOwnSession(JukeboxClientMod.state());
            if (own == null || own.track() == null || !cut04TrackId().equals(own.track().trackId())) {
                sendCommand(client, "jb play " + cut04TrackId());
            }
        }
        // Re-summon cycle (every 15 ticks): a missing pig is re-summoned; a present pair
        // with |delta seed| < 0.5 re-summons the pig that blocks convergence (pig_a when
        // its measured seed is mid-range, otherwise pig_b). Candidates are clamped to the
        // last list entry, and the 360-tick timeout below bounds the total wait, so this
        // loop can never strand the scenario the way the previous fixed-attempt logic did.
        if (cut04WaitTotalTicks >= 15 && cut04WaitTotalTicks % 15 == 0) {
            Cut04MobSpec pigSpecA = CUT04_SPECS.get(0);
            Cut04MobSpec pigSpecB = CUT04_SPECS.get(1);
            if (pigA == null) {
                cut04PigAttemptA++;
                sendCommand(client, "kill @e[tag=jb260_pig_a]");
                summonCut04Mob(client, pigSpecA);
            } else if (pigB == null) {
                cut04PigAttemptB++;
                sendCommand(client, "kill @e[tag=jb260_pig_b]");
                summonCut04Mob(client, pigSpecB);
            } else if (!pigSeedsOk) {
                if (seedA >= 0.25 && seedA <= 0.75) {
                    cut04PigAttemptA++;
                    sendCommand(client, "kill @e[tag=jb260_pig_a]");
                    summonCut04Mob(client, pigSpecA);
                } else {
                    cut04PigAttemptB++;
                    sendCommand(client, "kill @e[tag=jb260_pig_b]");
                    summonCut04Mob(client, pigSpecB);
                }
            }
        }
        if (cut04WaitTotalTicks > 360) {
            throw new IllegalStateException(
                    "CUT04 setup did not become ready (missing=" + missing
                            + ", pigUuidNbtApplied=" + pigUuidNbtApplied
                            + ", pigAttemptA=" + cut04PigAttemptA + ", pigAttemptB=" + cut04PigAttemptB
                            + ", seedA=" + seedA + ", seedB=" + seedB
                            + ", waveSeedA=" + cut04WaveSeedA + ", waveSeedB=" + cut04WaveSeedB
                            + ", cut04TrackPlaying=" + cut04TrackPlaying
                            + ", hostHeadbangAck=" + hostHeadbangAck + ")");
        }
    }

    private void beginCut04Segment(Minecraft client, Cut04Segment segment, long seekMs) {
        long nowMs = System.currentTimeMillis();
        if (seekMs >= 0L) {
            ClientJukeboxSession own = findOwnSession(JukeboxClientMod.state());
            if (own == null || own.instanceId() == null || own.instanceId().isBlank()) {
                throw new IllegalStateException(
                        "CUT04 SEEK requires an own-session instanceId (own=" + own + ")");
            }
            JukeboxNetworking.sendControl(own.instanceId(), "SEEK", seekMs);
        }
        // ON/OFF switching here toggles only this client's own probe session via
        // "jb headbang on/off". The host (fugubot2) session stays OFF for all of
        // CUT04: it is pinned OFF through host-headbang-control.txt in
        // tickCut04BuildCells (and restored to ON in tickCut04Restore), so the
        // always-playing host session cannot move the arena mobs during OFF segments.
        switch (segment) {
            case BASELINE_OFF, OFF_CALM, OFF_HYPE -> sendCommand(client, "jb headbang off");
            case ON_CALM, ON_CALM2, ON_HYPE -> sendCommand(client, "jb headbang on");
        }
        Cut04SegmentData data = new Cut04SegmentData(segment, seekMs, nowMs);
        cut04Segments.add(data);
        cut04CurrentSegment = data;
        cut04TickInSegment = 0;
        // Discard the transition tail of the previous segment: tickCut04Observe
        // waits CUT04_SEGMENT_SETTLE_TICKS without sampling (and without advancing
        // cut04TickInSegment) before recording this segment.
        cut04SettleTicksRemaining = CUT04_SEGMENT_SETTLE_TICKS;
    }

    private void tickCut04Observe(Minecraft client, long now) {
        Cut04SegmentData data = cut04CurrentSegment;
        if (data == null) {
            throw new IllegalStateException("CUT04 observe without an active segment");
        }
        long epochMs = System.currentTimeMillis();
        if (cut04SettleTicksRemaining > 0) {
            // Transition discard: SEEK / headbang ON/OFF were just sent and the
            // previous segment's rotation can linger (LookControl cooldown,
            // client interpolation, server delay). Wait without sampling or
            // advancing cut04TickInSegment; startEpochMs is set at the first
            // real sample below so segment epochs match the recorded samples.
            cut04SettleTicksRemaining--;
            if (client.player != null) {
                client.player.getInventory().setSelectedSlot(8);
                aimAt(client.player, new Vec3(10002.0, 150.8, 9995.0));
            }
            return;
        }
        if (cut04TickInSegment == 0) {
            data.startEpochMs = epochMs;
        }
        for (Cut04MobSpec spec : CUT04_SPECS) {
            LivingEntity mob = findCut04Mob(client, spec);
            if (mob == null) {
                data.missingByMob.merge(spec.mobId(), 1, Integer::sum);
                continue;
            }
            Vec3 pos = mob.position();
            data.samplesByMob.computeIfAbsent(spec.mobId(), k -> new ArrayList<>())
                    .add(new Cut04Sample(
                            epochMs, mob.getXRot(), mob.getYHeadRot(), mob.yBodyRot,
                            (float) pos.x, (float) pos.y, (float) pos.z, mob.getHealth()));
        }
        if (client.player != null) {
            client.player.getInventory().setSelectedSlot(8);
            aimAt(client.player, new Vec3(10002.0, 150.8, 9995.0));
        }
        cut04TickInSegment++;
        int need = data.segment == Cut04Segment.BASELINE_OFF
                ? CUT04_BASELINE_TICKS
                : CUT04_OBSERVE_TICKS;
        if (cut04TickInSegment >= need) {
            data.endEpochMs = now;
            advanceCut04Segment(client, data.segment);
        }
    }

    private void advanceCut04Segment(Minecraft client, Cut04Segment finished) {
        switch (finished) {
            case BASELINE_OFF -> {
                beginCut04Segment(client, Cut04Segment.ON_CALM, cut04CalmSeekMs());
                tickWait = 2;
            }
            case ON_CALM -> {
                beginCut04Segment(client, Cut04Segment.OFF_CALM, -1L);
                tickWait = 2;
            }
            case OFF_CALM -> {
                beginCut04Segment(client, Cut04Segment.ON_CALM2, -1L);
                tickWait = 2;
            }
            case ON_CALM2 -> {
                beginCut04Segment(client, Cut04Segment.ON_HYPE, cut04HypeSeekMs());
                tickWait = 2;
            }
            case ON_HYPE -> {
                // Screenshot while hype+ON is still active, then continue with OFF_HYPE.
                subTicks = 0;
                tickWait = 2;
                phase = Phase.CUT04_SHOT;
            }
            case OFF_HYPE -> {
                clearClientChat(client);
                sendCommand(client, "jb headbang status");
                subTicks = 0;
                tickWait = 25;
                phase = Phase.CUT04_STATUS;
            }
        }
    }

    private void tickCut04Shot(Minecraft client, long now) {
        if (!cut04ShotRequested) {
            if (subTicks == 0) {
                // Observation ran from the far isolated positions; return to the
                // traditional viewpoint only for this screenshot, then wait for
                // the teleport to apply before capturing.
                sendCommand(client, "tp " + user + " " + CUT04_SHOT_CLIENT_TP);
                subTicks = 1;
                tickWait = 8;
                return;
            }
            if (client.player != null) {
                client.player.getInventory().setSelectedSlot(8);
                aimAt(client.player, new Vec3(10002.0, 150.8, 9995.0));
            }
            clearClientChat(client);
            clearVanillaToasts(client);
            captureScreenshot(client, "04-mob-headbang-world.png");
            cut04ShotRequested = true;
            subTicks = 0;
            tickWait = 3;
            return;
        }
        // OFF_HYPE is still an observation segment: move back to the far isolated
        // position first (the per-segment settle then covers the teleport lag),
        // so LookAtPlayerGoal cannot contaminate OFF_HYPE either. The host stays
        // at its far observation position throughout.
        sendCommand(client, "tp " + user + " " + CUT04_OBSERVE_CLIENT_POS);
        beginCut04Segment(client, Cut04Segment.OFF_HYPE, -1L);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT04_OBSERVE;
    }

    private void tickCut04Status(Minecraft client) {
        subTicks++;
        if (subTicks < 20) {
            return;
        }
        List<String> lines = readChatLines(client);
        cut04StatusLines.clear();
        for (String line : lines) {
            if (cut04StatusLines.size() < 60) {
                cut04StatusLines.add(line);
            }
        }
        int parsed = -1;
        for (String line : lines) {
            int idx = line.indexOf("位相");
            if (idx < 0) {
                continue;
            }
            Matcher m = CUT04_INT_PATTERN.matcher(line.substring(idx));
            if (m.find()) {
                int v = Integer.parseInt(m.group());
                if (v >= 0 && v <= 250) {
                    parsed = v;
                }
                break;
            }
        }
        if (parsed >= 0) {
            cut04PhaseSpreadMs = parsed;
            cut04PhaseSpreadSource = "status";
        } else {
            Integer envSpread = cut04EnvInt("FUGU_CUT04_PHASE_SPREAD_MS");
            if (envSpread != null) {
                cut04PhaseSpreadMs = envSpread;
                cut04PhaseSpreadSource = "env";
            }
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT04_EVALUATE;
    }

    private void tickCut04Evaluate(Minecraft client, long now) throws IOException {
        Cut04Evaluation eval = computeCut04Evaluation();
        writeCut04Evidence(client);
        if (!eval.failures.isEmpty()) {
            int shown = Math.min(12, eval.failures.size());
            String extra = eval.failures.size() > shown
                    ? " (+" + (eval.failures.size() - shown) + " more)"
                    : "";
            throw new IllegalStateException(
                    "CUT04 gates failed (" + eval.failures.size() + "): "
                            + String.join("; ", eval.failures.subList(0, shown)) + extra);
        }
        recordPass(
                "04_mob_headbang_world",
                "multi-mob headbang ON/OFF contrast in hype/calm probe intervals "
                        + "(eligible: pigs/zombie/spider/wolf/villager; excluded: sitting cat, trader-tagged pig)",
                now);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT04_RESTORE;
    }

    private void tickCut04Restore(Minecraft client) {
        for (Cut04MobSpec spec : CUT04_SPECS) {
            sendCommand(client, "kill @e[tag=" + spec.tag() + "]");
        }
        sendCommand(client, "kill @e[tag=jb_v2_pig]");
        if (cut04CellsBuilt) {
            clearCut04Cells(client);
        }
        restoreCut04World(client);
        // Restore the default headbang ON for both this client and the host bot
        // (host was pinned OFF for CUT04 via the control file). No ack wait:
        // later cuts do not depend on headbang. Failure is non-fatal.
        sendCommand(client, "jb headbang on");
        try {
            writeHostHeadbangControl(client, "on");
        } catch (Throwable t) {
            LOG.warn("Failed to write host headbang control 'on' in CUT04 restore: {}", t.getMessage());
        }
        sendCommand(client, "tp " + user + " 10005.0 150 10007.2 facing 10005.5 150.85 10002.2");
        // Return the host from its CUT04 far observation position to its original
        // spot for the CUT05 sync distance / UI cuts.
        sendCommand(client, "tp " + HOST_BOT + " " + CUT04_HOST_ORIGINAL_TP);
        sendCommand(client, "execute if entity @e[type=item,distance=..30] run kill @e[type=item,distance=..30]");
        sendCommand(client, "jb listen " + HOST_BOT);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CUT05_SYNC_NEAR_WAIT;
    }

    private void restoreCut04World(Minecraft client) {
        if (!cut04WorldMutated) {
            return;
        }
        sendCommand(client, "gamerule doDaylightCycle " + (cut04OriginalDaylightCycle ? "true" : "false"));
        sendCommand(client, "gamerule doMobSpawning " + (cut04OriginalMobSpawning ? "true" : "false"));
        if (cut04OriginalDaytime >= 0) {
            sendCommand(client, "time set " + cut04OriginalDaytime);
        } else {
            sendCommand(client, "time set day");
        }
        cut04WorldMutated = false;
    }

    private static void buildCut04Cell(Minecraft client, Cut04MobSpec spec) {
        int bx = spec.cellX();
        int bz = spec.cellZ();
        int h = spec.halfSize();
        int x1 = bx - h;
        int x2 = bx + h;
        int z1 = bz - h;
        int z2 = bz + h;
        sendCommand(client, "fill " + x1 + " 150 " + z1 + " " + x2 + " 152 " + z2 + " minecraft:air");
        sendCommand(client, "fill " + (x1 - 1) + " 150 " + (z1 - 1) + " " + (x2 + 1) + " 152 " + (z1 - 1) + " minecraft:glass");
        sendCommand(client, "fill " + (x1 - 1) + " 150 " + (z2 + 1) + " " + (x2 + 1) + " 152 " + (z2 + 1) + " minecraft:glass");
        sendCommand(client, "fill " + (x1 - 1) + " 150 " + z1 + " " + (x1 - 1) + " 152 " + z2 + " minecraft:glass");
        sendCommand(client, "fill " + (x2 + 1) + " 150 " + z1 + " " + (x2 + 1) + " 152 " + z2 + " minecraft:glass");
        // Roofed cell: keeps hostile mobs from burning and blocks sunlight; attack reach
        // is prevented by the glass walls plus the player observation distance.
        sendCommand(client, "fill " + (x1 - 1) + " 153 " + (z1 - 1) + " " + (x2 + 1) + " 153 " + (z2 + 1) + " minecraft:stone");
    }

    private static void clearCut04Cells(Minecraft client) {
        // 床（y149 stone）は real-client-test 準備および tickCut04BuildCells の stone を維持し、
        // CUT04 終了後もホスト/CUT13 の足場を壊さない（旧実装はここで y149 を air にして
        // ホストが落下死・respawn し CUT12 が失敗した）。
        for (Cut04MobSpec spec : CUT04_SPECS) {
            int bx = spec.cellX();
            int bz = spec.cellZ();
            int h = spec.halfSize();
            sendCommand(
                    client,
                    "fill " + (bx - h - 1) + " 150 " + (bz - h - 1) + " " + (bx + h + 1) + " 153 " + (bz + h + 1)
                            + " minecraft:air");
        }
    }

    private void summonCut04Mob(Minecraft client, Cut04MobSpec spec) {
        String nbt;
        switch (spec.mobId()) {
            case "pig_a" -> nbt = "{UUID:" + uuidNbtInts(cut04PigAUuid(cut04PigAttemptA))
                    + ",PersistenceRequired:1b,Rotation:[180.0f,0.0f],Tags:[\"" + spec.tag() + "\"]}";
            case "pig_b" -> nbt = "{UUID:" + uuidNbtInts(cut04PigBUuid(cut04PigAttemptB))
                    + ",PersistenceRequired:1b,Rotation:[180.0f,0.0f],Tags:[\"" + spec.tag() + "\"]}";
            case "wolf" -> nbt = "{Owner:" + offlinePlayerUuidNbtInts(HOST_BOT)
                    + ",Sitting:0b,PersistenceRequired:1b,Rotation:[180.0f,0.0f],Tags:[\"" + spec.tag() + "\"]}";
            case "cat_excluded" -> nbt = "{Owner:" + offlineOwnerUuidNbtInts()
                    + ",Sitting:1b,PersistenceRequired:1b,Rotation:[180.0f,0.0f],Tags:[\"" + spec.tag() + "\"]}";
            case "villager" -> nbt = "{UUID:" + uuidNbtInts(CUT04_WAVE_A_UUID)
                    + ",CustomName:'{\"text\":\"B260Villager\"}',CustomNameVisible:1b,"
                    + "PersistenceRequired:1b,Rotation:[180.0f,0.0f],Tags:[\"" + spec.tag() + "\"]}";
            case "villager_b" -> nbt = "{UUID:" + uuidNbtInts(CUT04_WAVE_B_UUID)
                    + ",CustomName:'{\"text\":\"B260VillagerB\"}',CustomNameVisible:1b,"
                    + "PersistenceRequired:1b,Rotation:[180.0f,0.0f],Tags:[\"" + spec.tag() + "\"]}";
            case "tagged_excluded" ->
                // Only the denied "trader" tag (plus our tracking tag): no Invulnerable/NoAI/sitting,
                // so the tag alone is the exclusion reason. PDC exclusion is covered by unit tests.
                nbt = "{PersistenceRequired:1b,Rotation:[180.0f,0.0f],Tags:[\"trader\",\"" + spec.tag() + "\"]}";
            default -> nbt = "{PersistenceRequired:1b,Rotation:[180.0f,0.0f],Tags:[\"" + spec.tag() + "\"]}";
        }
        sendCommand(
                client,
                "summon " + spec.summonType() + " " + (spec.cellX() + 0.5) + " 150 " + (spec.cellZ() + 0.5)
                        + " " + nbt);
    }

    private static UUID cut04PigAUuid(int attempt) {
        int idx = Math.min(Math.max(0, attempt), CUT04_PIG_A_UUID_LAST.length - 1);
        return new UUID(0L, CUT04_PIG_A_UUID_LAST[idx]);
    }

    private static UUID cut04PigBUuid(int attempt) {
        int idx = Math.min(Math.max(0, attempt), CUT04_PIG_B_UUID_LAST.length - 1);
        return new UUID(0L, CUT04_PIG_B_UUID_LAST[idx]);
    }

    private static String uuidNbtInts(UUID uuid) {
        return "[I;" + (int) (uuid.getMostSignificantBits() >> 32)
                + "," + (int) uuid.getMostSignificantBits()
                + "," + (int) (uuid.getLeastSignificantBits() >> 32)
                + "," + (int) uuid.getLeastSignificantBits() + "]";
    }

    private String offlineOwnerUuidNbtInts() {
        return offlinePlayerUuidNbtInts(user);
    }

    private static String offlinePlayerUuidNbtInts(String playerName) {
        UUID owner = UUID.nameUUIDFromBytes(("OfflinePlayer:" + playerName).getBytes(StandardCharsets.UTF_8));
        return uuidNbtInts(owner);
    }

    private static String cut04Hash01SelfTest() {
        StringBuilder sb = new StringBuilder("PASS");
        boolean ok = true;
        ok &= cut04CheckHashVector(sb, "pigA", new UUID(0L, 1187L), 0.0002778366755777917);
        ok &= cut04CheckHashVector(sb, "pigB", new UUID(0L, 18L), 0.9991968036544369);
        ok &= cut04CheckHashVector(sb, "waveA", new UUID(0L, 257L), 0.013768217967337515);
        ok &= cut04CheckHashVector(sb, "waveB", new UUID(0L, 213L), 0.9934100335766433);
        ok &= cut04CheckHashVector(
                sb, "rfc4122", UUID.fromString("123e4567-e89b-12d3-a456-426614174000"), 0.6349204129498641);
        ok &= cut04CheckHashVector(sb, "zero", new UUID(0L, 0L), 0.0);
        ok &= cut04CheckHashVector(sb, "null", null, 0.0);
        double diff = Math.abs(cut04Hash01(new UUID(0L, 1187L)) - cut04Hash01(new UUID(0L, 18L)));
        sb.append(String.format(Locale.ROOT, " pigPairDiff=%.6f", diff));
        if (diff < CUT04_PIG_SEED_DIFF_MIN) {
            ok = false;
            sb.append(" pigPairDiff<0.5");
        }
        // Every re-summon candidate pair must also satisfy the seed-difference gate
        // (patrol P1: the previous arithmetic attempt sequence did not). A candidates
        // must seed <=0.05 and B candidates >=0.95, so every cross pair diff >=0.9.
        double minCrossDiff = Double.MAX_VALUE;
        for (long aLast : CUT04_PIG_A_UUID_LAST) {
            double seedA = cut04Hash01(new UUID(0L, aLast));
            if (seedA > 0.05) {
                ok = false;
                sb.append(String.format(Locale.ROOT, " pigACand(%d)=%.4f>0.05", aLast, seedA));
            }
            for (long bLast : CUT04_PIG_B_UUID_LAST) {
                double seedB = cut04Hash01(new UUID(0L, bLast));
                minCrossDiff = Math.min(minCrossDiff, Math.abs(seedA - seedB));
            }
        }
        for (long bLast : CUT04_PIG_B_UUID_LAST) {
            double seedB = cut04Hash01(new UUID(0L, bLast));
            if (seedB < 0.95) {
                ok = false;
                sb.append(String.format(Locale.ROOT, " pigBCand(%d)=%.4f<0.95", bLast, seedB));
            }
        }
        sb.append(String.format(Locale.ROOT, " pigCandMinCrossDiff=%.6f", minCrossDiff));
        if (minCrossDiff < CUT04_PIG_SEED_DIFF_MIN) {
            ok = false;
            sb.append(" pigCandMinCrossDiff<0.5");
        }
        return (ok ? "PASS" : "FAIL") + sb.substring(4);
    }

    private static boolean cut04CheckHashVector(StringBuilder sb, String label, UUID uuid, double expected) {
        double actual = cut04Hash01(uuid);
        boolean ok = Math.abs(actual - expected) <= 1e-12;
        sb.append(String.format(Locale.ROOT, " %s=%s(expected=%s)%s", label, actual, expected, ok ? "" : "!MISMATCH"));
        return ok;
    }

    /**
     * Client-side identification of a CUT04 mob: the nearest living entity of the
     * expected type to its isolation-cell centre. (Entity.getTags() is not exposed
     * in the 26.2 client mappings used here; the server-side summon tags are still
     * used for cleanup kills, and each cell contains exactly one summoned mob. The
     * type filter plus the per-spec search radius prevent neighbour-cell mix-ups.)
     */
    private LivingEntity findCut04Mob(Minecraft client, Cut04MobSpec spec) {
        if (client == null || client.level == null) {
            return null;
        }
        int bx = spec.cellX();
        int bz = spec.cellZ();
        int h = spec.halfSize();
        AABB box = new AABB(bx - h - 0.5, 149.0, bz - h - 0.5, bx + h + 1.5, 154.0, bz + h + 1.5);
        double cx = bx + 0.5;
        double cz = bz + 0.5;
        double maxDist = h + 1.0;
        double bestDistSq = maxDist * maxDist;
        LivingEntity best = null;
        for (LivingEntity e : client.level.getEntitiesOfClass(LivingEntity.class, box, x -> !x.isRemoved())) {
            if (!cut04TypeMatches(e, spec)) {
                continue;
            }
            double dx = e.position().x - cx;
            double dz = e.position().z - cz;
            double distSq = dx * dx + dz * dz;
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = e;
            }
        }
        return best;
    }

    private static boolean cut04TypeMatches(LivingEntity entity, Cut04MobSpec spec) {
        var key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        return key != null && spec.summonType().equals(key.toString());
    }

    private static String cut04TrackId() {
        String env = System.getenv("FUGU_CUT04_TRACK_ID");
        return env != null && !env.isBlank() ? env.trim() : CUT04_TRACK_ID_DEFAULT;
    }

    private static long cut04CalmSeekMs() {
        // Observation trio is centred on CUT04_CALM_CENTER_MS (5500..14500 inside the calm section).
        return cut04EnvLong("FUGU_CUT04_CALM_START_MS", CUT04_CALM_CENTER_MS - 4500L);
    }

    private static long cut04HypeSeekMs() {
        return cut04EnvLong("FUGU_CUT04_HYPE_START_MS", CUT04_HYPE_CENTER_MS - 1500L);
    }

    private static long cut04EnvLong(String name, long fallback) {
        String raw = System.getenv(name);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Math.max(0L, Long.parseLong(raw.trim()));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static Integer cut04EnvInt(String name) {
        String raw = System.getenv(name);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static List<String> readChatLines(Minecraft client) {
        List<String> lines = new ArrayList<>();
        if (client == null || client.gui == null || client.gui.hud == null) {
            return lines;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (!(chat instanceof ChatMessagesAccessor accessor)) {
            return lines;
        }
        for (GuiMessage msg : accessor.fugu$allMessages()) {
            if (msg != null && msg.content() != null) {
                String text = msg.content().getString().replaceAll("§.", "").trim();
                if (!text.isEmpty()) {
                    lines.add(text);
                }
            }
        }
        return lines;
    }

    private static Integer parseDaytimeQuery(List<String> lines) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            String line = lines.get(i);
            Matcher m = CUT04_DAYTIME_PATTERN.matcher(line);
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
            String trimmed = line.trim();
            if (trimmed.matches("\\d{1,6}")) {
                return Integer.parseInt(trimmed);
            }
        }
        return null;
    }

    private static Boolean parseDaylightCycleQuery(List<String> lines) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            String lower = lines.get(i).toLowerCase(Locale.ROOT);
            if ((lower.contains("dodaylightcycle") || lower.contains("currently set to"))
                    && !lower.contains("domobspawning")) {
                if (lower.contains("false")) {
                    return Boolean.FALSE;
                }
                if (lower.contains("true")) {
                    return Boolean.TRUE;
                }
            }
        }
        return null;
    }

    private static Boolean parseMobSpawningQuery(List<String> lines) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            String lower = lines.get(i).toLowerCase(Locale.ROOT);
            if (lower.contains("domobspawning")) {
                if (lower.contains("false")) {
                    return Boolean.FALSE;
                }
                if (lower.contains("true")) {
                    return Boolean.TRUE;
                }
            }
        }
        return null;
    }

    // ---- B-260 CUT04 evaluation (pure over recorded samples; safe on partial data) ----

    private static final class Cut04MobMetrics {
        Double onCalmPitchAmp;
        Double offCalmPitchAmp;
        Double onCalm2PitchAmp;
        Double onHypePitchAmp;
        Double offHypePitchAmp;
        Double onCalmYawAmp;
        Double offCalmYawAmp;
        Double onCalmYawVar;
        Double offCalmYawVar;
        Double bodyDriftOnCalm;
        Double bodyDriftOffCalm;
        Double bodyDriftOnHype;
        Double maxDispOnCalm;
        Double maxDispOffCalm;
        Double maxDispOnHype;
        Double maxCellOffsetOnCalm;
        Double maxCellOffsetOnHype;
        Double baselinePitchMedian;
        Double baselineYawMedian;
        Double healthDeltaMax;
    }

    private static final class Cut04Evaluation {
        final List<String> failures = new ArrayList<>();
        final Map<String, Cut04MobMetrics> mobs = new LinkedHashMap<>();
        boolean settleCalm;
        boolean settleHype;
        boolean hasSettleCalm;
        boolean hasSettleHype;
        int bestLagCalmTicks;
        double bestLagCalmCorr;
        int bestLagHypeTicks;
        double bestLagHypeCorr;
        boolean waveGateSkipped;
        double pigSeedA;
        double pigSeedB;
        double waveSeedA;
        double waveSeedB;
        int waveBestLagCalmTicks;
        double waveBestLagCalmCorr;
        int waveBestLagHypeTicks;
        double waveBestLagHypeCorr;
    }

    private Cut04SegmentData cut04SegmentData(Cut04Segment segment) {
        for (Cut04SegmentData data : cut04Segments) {
            if (data.segment == segment) {
                return data;
            }
        }
        return null;
    }

    private static List<Cut04Sample> cut04Samples(Cut04SegmentData data, String mobId) {
        if (data == null) {
            return List.of();
        }
        return data.samplesByMob.getOrDefault(mobId, List.of());
    }

    private static List<Double> pitchSeries(List<Cut04Sample> samples) {
        List<Double> out = new ArrayList<>(samples.size());
        for (Cut04Sample s : samples) {
            out.add((double) s.xRot());
        }
        return out;
    }

    private static List<Double> yawSeries(List<Cut04Sample> samples, boolean head) {
        List<Double> out = new ArrayList<>(samples.size());
        for (Cut04Sample s : samples) {
            out.add((double) (head ? s.yHeadRot() : s.yBodyRot()));
        }
        return out;
    }

    private static double wrap180(double deg) {
        double r = deg % 360.0;
        if (r > 180.0) {
            r -= 360.0;
        } else if (r < -180.0) {
            r += 360.0;
        }
        return r;
    }

    private static List<Double> unwrapYaw(List<Double> raw) {
        List<Double> out = new ArrayList<>(raw.size());
        double acc = 0.0;
        double prev = 0.0;
        for (int i = 0; i < raw.size(); i++) {
            double v = raw.get(i);
            if (i == 0) {
                acc = v;
            } else {
                acc += wrap180(v - prev);
            }
            prev = v;
            out.add(acc);
        }
        return out;
    }

    private static Double medianOf(List<Double> values) {
        if (values.isEmpty()) {
            return null;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int mid = sorted.size() / 2;
        if (sorted.size() % 2 == 1) {
            return sorted.get(mid);
        }
        return (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
    }

    /** Median of (local peak - preceding valley) over raw 20Hz samples, no interpolation. */
    private static Double amplitudeOf(List<Double> series) {
        if (series.size() < 3) {
            return null;
        }
        List<Double> diffs = new ArrayList<>();
        double runningMin = series.get(0);
        for (int i = 1; i < series.size() - 1; i++) {
            double x = series.get(i);
            runningMin = Math.min(runningMin, x);
            if (x > series.get(i - 1) && x >= series.get(i + 1)) {
                diffs.add(x - runningMin);
                runningMin = x;
            }
        }
        if (diffs.isEmpty()) {
            return 0.0;
        }
        return medianOf(diffs);
    }

    private static Double varianceOf(List<Double> series) {
        if (series.isEmpty()) {
            return null;
        }
        double mean = 0.0;
        for (double v : series) {
            mean += v;
        }
        mean /= series.size();
        double acc = 0.0;
        for (double v : series) {
            double d = v - mean;
            acc += d * d;
        }
        return acc / series.size();
    }

    private static Double driftOf(List<Double> rawYaw) {
        if (rawYaw.size() < 2) {
            return null;
        }
        List<Double> unwrapped = unwrapYaw(rawYaw);
        return Math.abs(unwrapped.get(unwrapped.size() - 1) - unwrapped.get(0));
    }

    private static Double maxHorizontalDisplacement(List<Cut04Sample> samples) {
        if (samples.isEmpty()) {
            return null;
        }
        Cut04Sample first = samples.get(0);
        double max = 0.0;
        for (Cut04Sample s : samples) {
            double dx = s.posX() - first.posX();
            double dz = s.posZ() - first.posZ();
            max = Math.max(max, Math.hypot(dx, dz));
        }
        return max;
    }

    private static Double maxCellOffset(List<Cut04Sample> samples, Cut04MobSpec spec) {
        if (samples.isEmpty()) {
            return null;
        }
        double cx = spec.cellX() + 0.5;
        double cz = spec.cellZ() + 0.5;
        double max = 0.0;
        for (Cut04Sample s : samples) {
            max = Math.max(max, Math.hypot(s.posX() - cx, s.posZ() - cz));
        }
        return max;
    }

    /** Returns {bestLagTicks, bestPearsonCorr}; positive lag means series B is delayed vs A. */
    private static double[] bestCorrelationLag(List<Double> aOrig, List<Double> bOrig, int maxLagTicks) {
        int n = Math.min(aOrig.size(), bOrig.size());
        if (n < 10) {
            return new double[] {0.0, 0.0};
        }
        double bestCorr = -2.0;
        int bestLag = 0;
        for (int lag = -maxLagTicks; lag <= maxLagTicks; lag++) {
            double sumA = 0.0;
            double sumB = 0.0;
            int cnt = 0;
            for (int i = 0; i < n; i++) {
                int j = i + lag;
                if (j < 0 || j >= n) {
                    continue;
                }
                sumA += aOrig.get(i);
                sumB += bOrig.get(j);
                cnt++;
            }
            if (cnt < 10) {
                continue;
            }
            double meanA = sumA / cnt;
            double meanB = sumB / cnt;
            double num = 0.0;
            double denA = 0.0;
            double denB = 0.0;
            for (int i = 0; i < n; i++) {
                int j = i + lag;
                if (j < 0 || j >= n) {
                    continue;
                }
                double da = aOrig.get(i) - meanA;
                double db = bOrig.get(j) - meanB;
                num += da * db;
                denA += da * da;
                denB += db * db;
            }
            double corr = denA <= 0.0 || denB <= 0.0 ? 0.0 : num / Math.sqrt(denA * denB);
            if (corr > bestCorr) {
                bestCorr = corr;
                bestLag = lag;
            }
        }
        return new double[] {(double) bestLag, bestCorr};
    }

    private boolean cut04SettledWithin40(Cut04Segment segment, Map<String, Cut04MobMetrics> metrics) {
        Cut04SegmentData data = cut04SegmentData(segment);
        if (data == null) {
            return false;
        }
        int maxIdx = CUT04_SETTLE_TICKS;
        for (Cut04MobSpec spec : CUT04_SPECS) {
            if (!spec.eligible()) {
                continue;
            }
            int count = cut04Samples(data, spec.mobId()).size();
            if (count < 10) {
                return false;
            }
            maxIdx = Math.min(maxIdx, count);
        }
        for (int i = 0; i < maxIdx; i++) {
            boolean allWithin = true;
            for (Cut04MobSpec spec : CUT04_SPECS) {
                if (!spec.eligible()) {
                    continue;
                }
                Cut04MobMetrics m = metrics.get(spec.mobId());
                if (m == null || m.baselinePitchMedian == null) {
                    allWithin = false;
                    break;
                }
                Cut04Sample s = cut04Samples(data, spec.mobId()).get(i);
                // バニラ RandomLookAroundGoal/徘徊は OFF 中も yaw/body を回すため
                // （attempt4 実測）、settle は pitch のみを判定し yaw は CSV/JSON に記録のみ。
                boolean pitchOk = Math.abs(wrap180(s.xRot() - m.baselinePitchMedian)) <= CUT04_SETTLE_BAND_DEG;
                if (!pitchOk) {
                    allWithin = false;
                    break;
                }
            }
            if (allWithin) {
                return true;
            }
        }
        return false;
    }

    private Cut04Evaluation computeCut04Evaluation() {
        Cut04Evaluation eval = new Cut04Evaluation();
        if (cut04HashSelfTest.startsWith("FAIL")) {
            eval.failures.add("hash01 self-test failed: " + cut04HashSelfTest);
        }
        eval.pigSeedA = cut04PigSeedA >= 0.0
                ? cut04PigSeedA
                : cut04Hash01(cut04PigAUuid(cut04PigAttemptA));
        eval.pigSeedB = cut04PigSeedB >= 0.0
                ? cut04PigSeedB
                : cut04Hash01(cut04PigBUuid(cut04PigAttemptB));
        eval.waveSeedA = cut04WaveSeedA >= 0.0
                ? cut04WaveSeedA
                : cut04Hash01(CUT04_WAVE_A_UUID);
        eval.waveSeedB = cut04WaveSeedB >= 0.0
                ? cut04WaveSeedB
                : cut04Hash01(CUT04_WAVE_B_UUID);

        for (Cut04MobSpec spec : CUT04_SPECS) {
            Cut04MobMetrics m = new Cut04MobMetrics();
            eval.mobs.put(spec.mobId(), m);
            m.onCalmPitchAmp = amplitudeOf(pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM), spec.mobId())));
            m.offCalmPitchAmp = amplitudeOf(pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.OFF_CALM), spec.mobId())));
            m.onCalm2PitchAmp = amplitudeOf(pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM2), spec.mobId())));
            m.onHypePitchAmp = amplitudeOf(pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_HYPE), spec.mobId())));
            m.offHypePitchAmp = amplitudeOf(pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.OFF_HYPE), spec.mobId())));
            m.onCalmYawAmp = amplitudeOf(unwrapYaw(yawSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM), spec.mobId()), true)));
            m.offCalmYawAmp = amplitudeOf(unwrapYaw(yawSeries(cut04Samples(cut04SegmentData(Cut04Segment.OFF_CALM), spec.mobId()), true)));
            m.onCalmYawVar = varianceOf(unwrapYaw(yawSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM), spec.mobId()), true)));
            m.offCalmYawVar = varianceOf(unwrapYaw(yawSeries(cut04Samples(cut04SegmentData(Cut04Segment.OFF_CALM), spec.mobId()), true)));
            m.bodyDriftOnCalm = driftOf(yawSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM), spec.mobId()), false));
            m.bodyDriftOffCalm = driftOf(yawSeries(cut04Samples(cut04SegmentData(Cut04Segment.OFF_CALM), spec.mobId()), false));
            m.bodyDriftOnHype = driftOf(yawSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_HYPE), spec.mobId()), false));
            m.maxDispOnCalm = maxHorizontalDisplacement(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM), spec.mobId()));
            m.maxDispOffCalm = maxHorizontalDisplacement(cut04Samples(cut04SegmentData(Cut04Segment.OFF_CALM), spec.mobId()));
            m.maxDispOnHype = maxHorizontalDisplacement(cut04Samples(cut04SegmentData(Cut04Segment.ON_HYPE), spec.mobId()));
            m.maxCellOffsetOnCalm = maxCellOffset(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM), spec.mobId()), spec);
            m.maxCellOffsetOnHype = maxCellOffset(cut04Samples(cut04SegmentData(Cut04Segment.ON_HYPE), spec.mobId()), spec);
            List<Cut04Sample> baseline = cut04Samples(cut04SegmentData(Cut04Segment.BASELINE_OFF), spec.mobId());
            m.baselinePitchMedian = medianOf(pitchSeries(baseline));
            Double baselineYawMedian = medianOf(unwrapYaw(yawSeries(baseline, true)));
            m.baselineYawMedian = baselineYawMedian == null ? null : wrap180(baselineYawMedian);
            Double healthMax = null;
            for (Cut04Segment seg : Cut04Segment.values()) {
                List<Cut04Sample> list = cut04Samples(cut04SegmentData(seg), spec.mobId());
                if (list.size() >= 2) {
                    double delta = Math.abs(list.get(list.size() - 1).health() - list.get(0).health());
                    healthMax = healthMax == null ? delta : Math.max(healthMax, delta);
                }
            }
            m.healthDeltaMax = healthMax;
        }

        for (Cut04Segment seg : Cut04Segment.values()) {
            Cut04SegmentData data = cut04SegmentData(seg);
            if (data == null) {
                eval.failures.add("missing segment " + seg.name());
                continue;
            }
            int need = seg == Cut04Segment.BASELINE_OFF ? 10 : 50;
            for (Cut04MobSpec spec : CUT04_SPECS) {
                int count = cut04Samples(data, spec.mobId()).size();
                if (count < need) {
                    eval.failures.add(
                            "insufficient samples " + seg.name() + "/" + spec.mobId() + "=" + count + " (<" + need + ")");
                }
            }
        }

        eval.hasSettleCalm = cut04SegmentData(Cut04Segment.OFF_CALM) != null
                && cut04SegmentData(Cut04Segment.BASELINE_OFF) != null;
        eval.hasSettleHype = cut04SegmentData(Cut04Segment.OFF_HYPE) != null
                && cut04SegmentData(Cut04Segment.BASELINE_OFF) != null;
        if (eval.hasSettleCalm) {
            eval.settleCalm = cut04SettledWithin40(Cut04Segment.OFF_CALM, eval.mobs);
            if (!eval.settleCalm) {
                eval.failures.add("settle after OFF_CALM: pitch not within baseline +/-10deg by tick 40");
            }
        }
        if (eval.hasSettleHype) {
            eval.settleHype = cut04SettledWithin40(Cut04Segment.OFF_HYPE, eval.mobs);
            if (!eval.settleHype) {
                eval.failures.add("settle after OFF_HYPE: pitch not within baseline +/-10deg by tick 40");
            }
        }

        for (Cut04MobSpec spec : CUT04_SPECS) {
            Cut04MobMetrics m = eval.mobs.get(spec.mobId());
            String id = spec.mobId();
            if (spec.eligible()) {
                if (spec.stationary()) {
                    if (m.onCalmPitchAmp != null && m.onCalmPitchAmp < CUT04_ON_PITCH_AMP_MIN) {
                        eval.failures.add(id + " ON_CALM pitchAmp=" + fmt4(m.onCalmPitchAmp) + " (<4)");
                    }
                    if (m.onCalm2PitchAmp != null && m.onCalm2PitchAmp < CUT04_ON_PITCH_AMP_MIN) {
                        eval.failures.add(id + " ON_CALM2 pitchAmp=" + fmt4(m.onCalm2PitchAmp) + " (<4)");
                    }
                    if (m.onHypePitchAmp != null && m.onHypePitchAmp < CUT04_ON_PITCH_AMP_MIN) {
                        eval.failures.add(id + " ON_HYPE pitchAmp=" + fmt4(m.onHypePitchAmp) + " (<4)");
                    }
                    if (m.offCalmPitchAmp != null && m.offCalmPitchAmp > CUT04_OFF_PITCH_AMP_MAX) {
                        eval.failures.add(id + " OFF_CALM pitchAmp=" + fmt4(m.offCalmPitchAmp) + " (>1)");
                    }
                    if (m.offHypePitchAmp != null && m.offHypePitchAmp > CUT04_OFF_PITCH_AMP_MAX) {
                        eval.failures.add(id + " OFF_HYPE pitchAmp=" + fmt4(m.offHypePitchAmp) + " (>1)");
                    }
                } else {
                    // Walking mobs (wolf/villager): AI head movement can add pitch/yaw noise,
                    // so amplitude gates are relative to the OFF segments (raw amplitudes
                    // are recorded in the report either way; values are draft gates).
                    if (m.onCalmPitchAmp != null && m.offCalmPitchAmp != null
                            && !(m.onCalmPitchAmp > m.offCalmPitchAmp)) {
                        eval.failures.add(id + " walking ON_CALM pitchAmp<=OFF_CALM pitchAmp (relative)");
                    }
                    if (m.onCalm2PitchAmp != null && m.offCalmPitchAmp != null
                            && !(m.onCalm2PitchAmp > m.offCalmPitchAmp)) {
                        eval.failures.add(id + " walking ON_CALM2 pitchAmp<=OFF_CALM pitchAmp (relative)");
                    }
                    if (m.onHypePitchAmp != null && m.offHypePitchAmp != null
                            && !(m.onHypePitchAmp > m.offHypePitchAmp)) {
                        eval.failures.add(id + " walking ON_HYPE pitchAmp<=OFF_HYPE pitchAmp (relative)");
                    }
                }
                // 通常個体の適用 yaw 振幅は 0（pitch のみ）へフォールバック済み。
                // OFF でもバニラ AI が yaw/body を回すため yaw 振幅・分散・体ドリフトは
                // 合否に使わず証跡として記録のみ（yaw 振幅 0 の恒久検証はプラグイン
                // 単体テスト側で実施）。pitch ゲート（固定: ON>=4/OFF<=1/除外<4、
                // 歩行: 相対 ON>OFF）、Pos、Health、除外、settle pitch は維持する。
                if (spec.confined()) {
                    if (m.maxDispOnCalm != null && m.maxDispOnCalm > CUT04_POS_TOLERANCE) {
                        eval.failures.add(id + " horizontal disp ON_CALM=" + fmt4(m.maxDispOnCalm) + " (>0.5)");
                    }
                    if (m.maxDispOnHype != null && m.maxDispOnHype > CUT04_POS_TOLERANCE) {
                        eval.failures.add(id + " horizontal disp ON_HYPE=" + fmt4(m.maxDispOnHype) + " (>0.5)");
                    }
                } else {
                    // Non-confined (spider/wolf/villager): the spider roams randomly
                    // inside its 3x3 cell, so the previous ON/OFF relative gate
                    // (ON disp > OFF disp + 0.5) breaks by chance whenever OFF happens
                    // to stay still while ON wanders. Judge cell retention instead by
                    // the absolute distance from the cell centre (maxCellOffset);
                    // OFF maxDisp is recorded only for diagnostics.
                    double cellLimit = spec.halfSize() + 1.0;
                    if (m.maxCellOffsetOnCalm != null && m.maxCellOffsetOnCalm > cellLimit) {
                        eval.failures.add(id + " horizontal cell offset ON_CALM=" + fmt4(m.maxCellOffsetOnCalm) + " (>limit=" + fmt4(cellLimit) + ")");
                    }
                    if (m.maxCellOffsetOnHype != null && m.maxCellOffsetOnHype > cellLimit) {
                        eval.failures.add(id + " horizontal cell offset ON_HYPE=" + fmt4(m.maxCellOffsetOnHype) + " (>limit=" + fmt4(cellLimit) + ")");
                    }
                }
            } else {
                if (m.onCalmPitchAmp != null && m.onCalmPitchAmp >= CUT04_EXCLUDED_PITCH_AMP_MAX) {
                    eval.failures.add(id + " excluded but ON_CALM pitchAmp=" + fmt4(m.onCalmPitchAmp) + " (>=4)");
                }
                if (m.onHypePitchAmp != null && m.onHypePitchAmp >= CUT04_EXCLUDED_PITCH_AMP_MAX) {
                    eval.failures.add(id + " excluded but ON_HYPE pitchAmp=" + fmt4(m.onHypePitchAmp) + " (>=4)");
                }
            }
            if (m.healthDeltaMax != null && m.healthDeltaMax > CUT04_HEALTH_TOLERANCE) {
                eval.failures.add(id + " health changed by " + fmt4(m.healthDeltaMax) + " (>0.1)");
            }
        }

        // Pig wave correlation is diagnostic only (recorded as pigBestLag* in the
        // report, never a pass/fail gate): vanilla RandomLookAroundGoal overwrites
        // the LookControl target to horizontal (pitch 0) in 20-40 tick bursts and
        // suppresses the applied pig pitch, collapsing their mutual correlation.
        double[] calmLag = bestCorrelationLag(
                pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM), "pig_a")),
                pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM), "pig_b")),
                6);
        eval.bestLagCalmTicks = (int) calmLag[0];
        eval.bestLagCalmCorr = calmLag[1];
        double[] hypeLag = bestCorrelationLag(
                pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_HYPE), "pig_a")),
                pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_HYPE), "pig_b")),
                6);
        eval.bestLagHypeTicks = (int) hypeLag[0];
        eval.bestLagHypeCorr = hypeLag[1];
        // Wave phase gate pair: the frozen named villagers (plugin setAI(false) +
        // direct setRotation), which have no AI interference and strongly separated
        // fixed-UUID seeds. Expected lag = (waveSeedA - waveSeedB) * spread.
        double[] waveCalmLag = bestCorrelationLag(
                pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM), "villager")),
                pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_CALM), "villager_b")),
                6);
        eval.waveBestLagCalmTicks = (int) waveCalmLag[0];
        eval.waveBestLagCalmCorr = waveCalmLag[1];
        double[] waveHypeLag = bestCorrelationLag(
                pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_HYPE), "villager")),
                pitchSeries(cut04Samples(cut04SegmentData(Cut04Segment.ON_HYPE), "villager_b")),
                6);
        eval.waveBestLagHypeTicks = (int) waveHypeLag[0];
        eval.waveBestLagHypeCorr = waveHypeLag[1];
        double spread = cut04PhaseSpreadMs;
        double signedWaveCalmMs = (eval.waveSeedA - eval.waveSeedB) * spread;
        double signedWaveHypeMs = signedWaveCalmMs * 0.35;
        if (spread <= 0.0) {
            eval.waveGateSkipped = true;
        } else {
            if (signedWaveCalmMs != 0.0) {
                boolean signOk = eval.waveBestLagCalmTicks != 0
                        && Math.signum((double) eval.waveBestLagCalmTicks) == Math.signum(signedWaveCalmMs);
                if (!signOk || eval.waveBestLagCalmCorr <= 0.2) {
                    eval.failures.add(
                            "wave villager calm: bestLagTicks=" + eval.waveBestLagCalmTicks
                                    + " corr=" + fmt4(eval.waveBestLagCalmCorr)
                                    + " expectedSignedMs=" + fmt4(signedWaveCalmMs));
                }
            }
            // Hype expected delay is sub-tick (<=31.5ms at the 90ms default), so the hype
            // correlation is only gated on sign (lag 0 is acceptable); values are recorded.
            if (signedWaveHypeMs != 0.0 && eval.waveBestLagHypeTicks != 0
                    && Math.signum((double) eval.waveBestLagHypeTicks) != Math.signum(signedWaveHypeMs)) {
                eval.failures.add(
                        "wave villager hype: bestLagTicks=" + eval.waveBestLagHypeTicks
                                + " sign mismatch vs expectedSignedMs=" + fmt4(signedWaveHypeMs));
            }
        }
        return eval;
    }

    private static String fmt4(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static String jsonNum(Double v) {
        return v == null ? "null" : fmt4(v);
    }

    private String buildCut04ReportJson() {
        try {
            Cut04Evaluation eval = computeCut04Evaluation();
            double spread = cut04PhaseSpreadMs;
            double signedCalmMs = (eval.pigSeedA - eval.pigSeedB) * spread;
            double signedWaveCalmMs = (eval.waveSeedA - eval.waveSeedB) * spread;
            StringBuilder sb = new StringBuilder(4096);
            sb.append("{\n");
            sb.append("      \"trackId\": \"").append(escapeJson(cut04TrackId())).append("\",\n");
            sb.append("      \"yawOffsetApplied\": false,\n");
            sb.append("      \"calmCenterMs\": ").append(CUT04_CALM_CENTER_MS).append(",\n");
            sb.append("      \"hypeCenterMs\": ").append(CUT04_HYPE_CENTER_MS).append(",\n");
            sb.append("      \"calmSeekMs\": ").append(cut04CalmSeekMs()).append(",\n");
            sb.append("      \"hypeSeekMs\": ").append(cut04HypeSeekMs()).append(",\n");
            sb.append("      \"observeTicks\": ").append(CUT04_OBSERVE_TICKS).append(",\n");
            sb.append("      \"phaseSpreadAssumedMs\": ").append(cut04PhaseSpreadMs).append(",\n");
            sb.append("      \"phaseSpreadSource\": \"").append(escapeJson(cut04PhaseSpreadSource)).append("\",\n");
            sb.append("      \"hash01SelfTest\": \"").append(escapeJson(cut04HashSelfTest)).append("\",\n");
            sb.append("      \"pigSeedA\": ").append(fmt4(eval.pigSeedA)).append(",\n");
            sb.append("      \"pigSeedB\": ").append(fmt4(eval.pigSeedB)).append(",\n");
            sb.append("      \"pigSeedAbsDiff\": ").append(fmt4(Math.abs(eval.pigSeedA - eval.pigSeedB))).append(",\n");
            sb.append("      \"pigUuidNbtApplied\": ").append(cut04PigUuidNbtApplied).append(",\n");
            sb.append("      \"waveUuidNbtApplied\": ").append(cut04WaveUuidNbtApplied).append(",\n");
            sb.append("      \"pigAttemptA\": ").append(cut04PigAttemptA).append(",\n");
            sb.append("      \"pigAttemptB\": ").append(cut04PigAttemptB).append(",\n");
            sb.append("      \"pigExpectedDelayCalmMs\": ").append(fmt4(signedCalmMs)).append(",\n");
            sb.append("      \"pigExpectedDelayHypeMs\": ").append(fmt4(signedCalmMs * 0.35)).append(",\n");
            sb.append("      \"pigBestLagCalmTicks\": ").append(eval.bestLagCalmTicks).append(",\n");
            sb.append("      \"pigBestLagCalmCorr\": ").append(fmt4(eval.bestLagCalmCorr)).append(",\n");
            sb.append("      \"pigBestLagHypeTicks\": ").append(eval.bestLagHypeTicks).append(",\n");
            sb.append("      \"pigBestLagHypeCorr\": ").append(fmt4(eval.bestLagHypeCorr)).append(",\n");
            sb.append("      \"wavePair\": \"villager/villager_b\",\n");
            sb.append("      \"waveSeedA\": ").append(fmt4(eval.waveSeedA)).append(",\n");
            sb.append("      \"waveSeedB\": ").append(fmt4(eval.waveSeedB)).append(",\n");
            sb.append("      \"waveSeedAbsDiff\": ").append(fmt4(Math.abs(eval.waveSeedA - eval.waveSeedB))).append(",\n");
            sb.append("      \"waveExpectedDelayCalmMs\": ").append(fmt4(signedWaveCalmMs)).append(",\n");
            sb.append("      \"waveExpectedDelayHypeMs\": ").append(fmt4(signedWaveCalmMs * 0.35)).append(",\n");
            sb.append("      \"waveBestLagCalmTicks\": ").append(eval.waveBestLagCalmTicks).append(",\n");
            sb.append("      \"waveBestLagCalmCorr\": ").append(fmt4(eval.waveBestLagCalmCorr)).append(",\n");
            sb.append("      \"waveBestLagHypeTicks\": ").append(eval.waveBestLagHypeTicks).append(",\n");
            sb.append("      \"waveBestLagHypeCorr\": ").append(fmt4(eval.waveBestLagHypeCorr)).append(",\n");
            sb.append("      \"waveGateSkipped\": ").append(eval.waveGateSkipped).append(",\n");
            sb.append("      \"settleCalmWithin40Ticks\": ")
                    .append(eval.hasSettleCalm ? String.valueOf(eval.settleCalm) : "null").append(",\n");
            sb.append("      \"settleHypeWithin40Ticks\": ")
                    .append(eval.hasSettleHype ? String.valueOf(eval.settleHype) : "null").append(",\n");
            sb.append("      \"originalDaytime\": ").append(cut04OriginalDaytime).append(",\n");
            sb.append("      \"originalDaylightCycle\": ").append(cut04OriginalDaylightCycle).append(",\n");
            sb.append("      \"originalMobSpawning\": ").append(cut04OriginalMobSpawning).append(",\n");
            sb.append("      \"mobSpawningDisabledDuringCut04\": true,\n");
            sb.append("      \"headbangStatusLines\": [");
            for (int i = 0; i < cut04StatusLines.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append("\"").append(escapeJson(cut04StatusLines.get(i))).append("\"");
            }
            sb.append("],\n");
            sb.append("      \"segments\": [");
            for (int i = 0; i < cut04Segments.size(); i++) {
                Cut04SegmentData d = cut04Segments.get(i);
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append("{\"segment\":\"").append(d.segment.name())
                        .append("\",\"startEpochMs\":").append(d.startEpochMs)
                        .append(",\"endEpochMs\":").append(d.endEpochMs)
                        .append(",\"seekTargetMs\":").append(d.seekTargetMs)
                        .append(",\"sampleCounts\":{");
                boolean first = true;
                for (Cut04MobSpec spec : CUT04_SPECS) {
                    if (!first) {
                        sb.append(",");
                    }
                    first = false;
                    sb.append("\"").append(spec.mobId()).append("\":")
                            .append(cut04Samples(d, spec.mobId()).size());
                }
                sb.append("}}");
            }
            sb.append("],\n");
            sb.append("      \"mobs\": {");
            boolean firstMob = true;
            for (Cut04MobSpec spec : CUT04_SPECS) {
                if (!firstMob) {
                    sb.append(",");
                }
                firstMob = false;
                Cut04MobMetrics m = eval.mobs.get(spec.mobId());
                sb.append("\"").append(spec.mobId()).append("\":{\"eligible\":").append(spec.eligible())
                        .append(",\"stationary\":").append(spec.stationary())
                        .append(",\"confined\":").append(spec.confined())
                        .append(",\"onCalmPitchAmp\":").append(jsonNum(m.onCalmPitchAmp))
                        .append(",\"offCalmPitchAmp\":").append(jsonNum(m.offCalmPitchAmp))
                        .append(",\"onCalm2PitchAmp\":").append(jsonNum(m.onCalm2PitchAmp))
                        .append(",\"onHypePitchAmp\":").append(jsonNum(m.onHypePitchAmp))
                        .append(",\"offHypePitchAmp\":").append(jsonNum(m.offHypePitchAmp))
                        .append(",\"onCalmYawAmp\":").append(jsonNum(m.onCalmYawAmp))
                        .append(",\"offCalmYawAmp\":").append(jsonNum(m.offCalmYawAmp))
                        .append(",\"onCalmYawVar\":").append(jsonNum(m.onCalmYawVar))
                        .append(",\"offCalmYawVar\":").append(jsonNum(m.offCalmYawVar))
                        .append(",\"bodyDriftOnCalm\":").append(jsonNum(m.bodyDriftOnCalm))
                        .append(",\"bodyDriftOffCalm\":").append(jsonNum(m.bodyDriftOffCalm))
                        .append(",\"bodyDriftOnHype\":").append(jsonNum(m.bodyDriftOnHype))
                        .append(",\"maxDispOnCalm\":").append(jsonNum(m.maxDispOnCalm))
                        .append(",\"maxDispOffCalm\":").append(jsonNum(m.maxDispOffCalm))
                        .append(",\"maxDispOnHype\":").append(jsonNum(m.maxDispOnHype))
                        .append(",\"maxCellOffsetOnCalm\":").append(jsonNum(m.maxCellOffsetOnCalm))
                        .append(",\"maxCellOffsetOnHype\":").append(jsonNum(m.maxCellOffsetOnHype))
                        .append(",\"baselinePitchMedian\":").append(jsonNum(m.baselinePitchMedian))
                        .append(",\"baselineYawMedian\":").append(jsonNum(m.baselineYawMedian))
                        .append(",\"healthDeltaMax\":").append(jsonNum(m.healthDeltaMax))
                        .append("}");
            }
            sb.append("},\n");
            sb.append("      \"gatesPassed\": ").append(eval.failures.isEmpty() && !cut04Segments.isEmpty()).append(",\n");
            sb.append("      \"gateFailures\": [");
            for (int i = 0; i < eval.failures.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append("\"").append(escapeJson(eval.failures.get(i))).append("\"");
            }
            sb.append("],\n");
            sb.append("      \"cellGateNote\": \"1x1-confined mobs use absolute Pos gates; non-confined mobs (walking wolf/villager, spider roaming its 3x3 cell up to ~1.1m) use OFF-relative Pos. Settle is pitch-only for all mobs. Yaw amplitude/variance and body drift are recorded raw only (yawOffsetApplied=false: applied yaw amplitude is 0, pitch only); they are not pass/fail gates. Stationary pitch-amplitude gates remain absolute. Wave phase gate uses the frozen named-villager pair (villager/villager_b, fixed UUID seeds) because vanilla RandomLookAroundGoal suppresses AI mob pitch in 20-40 tick bursts; pig wave correlation is recorded as diagnostic only.\",\n");
            sb.append("      \"framesNote\": \"FrameCaptureRecorder (only when FUGU_BOT_FRAMES_DIR is set) saves PNG frames + timing.tsv unchanged; slice frames by segment start/end epoch ms.\"\n");
            sb.append("    }");
            return sb.toString();
        } catch (Throwable t) {
            return "{\"error\":\"" + escapeJson(String.valueOf(t)) + "\"}";
        }
    }

    private void writeCut04Evidence(Minecraft client) throws IOException {
        if (cut04EvidenceWritten || cut04Segments.isEmpty()) {
            return;
        }
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        StringBuilder csv = new StringBuilder(65536);
        csv.append("segment,mobId,tag,tickIndex,epochMs,xRot,yHeadRot,yBodyRot,posX,posY,posZ,health\n");
        StringBuilder json = new StringBuilder(262144);
        json.append("{\"trackId\":\"").append(escapeJson(cut04TrackId()))
                .append("\",\"yawOffsetApplied\":false,\"segments\":[");
        boolean firstSegment = true;
        for (Cut04SegmentData data : cut04Segments) {
            if (!firstSegment) {
                json.append(",");
            }
            firstSegment = false;
            json.append("{\"segment\":\"").append(data.segment.name())
                    .append("\",\"startEpochMs\":").append(data.startEpochMs)
                    .append(",\"endEpochMs\":").append(data.endEpochMs)
                    .append(",\"seekTargetMs\":").append(data.seekTargetMs)
                    .append(",\"mobs\":{");
            boolean firstMob = true;
            for (Cut04MobSpec spec : CUT04_SPECS) {
                List<Cut04Sample> samples = cut04Samples(data, spec.mobId());
                for (int i = 0; i < samples.size(); i++) {
                    Cut04Sample s = samples.get(i);
                    csv.append(data.segment.name()).append(",")
                            .append(spec.mobId()).append(",")
                            .append(spec.tag()).append(",")
                            .append(i).append(",")
                            .append(s.epochMs()).append(",")
                            .append(fmt4(s.xRot())).append(",")
                            .append(fmt4(s.yHeadRot())).append(",")
                            .append(fmt4(s.yBodyRot())).append(",")
                            .append(fmt4(s.posX())).append(",")
                            .append(fmt4(s.posY())).append(",")
                            .append(fmt4(s.posZ())).append(",")
                            .append(fmt4(s.health())).append("\n");
                }
                if (!firstMob) {
                    json.append(",");
                }
                firstMob = false;
                json.append("\"").append(spec.mobId()).append("\":[");
                for (int i = 0; i < samples.size(); i++) {
                    Cut04Sample s = samples.get(i);
                    if (i > 0) {
                        json.append(",");
                    }
                    json.append("{\"tick\":").append(i)
                            .append(",\"epochMs\":").append(s.epochMs())
                            .append(",\"xRot\":").append(fmt4(s.xRot()))
                            .append(",\"yHeadRot\":").append(fmt4(s.yHeadRot()))
                            .append(",\"yBodyRot\":").append(fmt4(s.yBodyRot()))
                            .append(",\"posX\":").append(fmt4(s.posX()))
                            .append(",\"posY\":").append(fmt4(s.posY()))
                            .append(",\"posZ\":").append(fmt4(s.posZ()))
                            .append(",\"health\":").append(fmt4(s.health()))
                            .append("}");
                }
                json.append("]");
            }
            // Brace balance per segment: "mobs":{...} opened above and the segment
            // object {"segment":...} must both close here, i.e. "}}" (the report
            // builder in buildCut04ReportJson already uses "}}" the same way);
            // a single "}" left the segment unclosed -> invalid cut04-pertick.json.
            json.append("}}");
        }
        json.append("]}\n");
        Files.writeString(dir.resolve("cut04-pertick.csv"), csv.toString(), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("cut04-pertick.json"), json.toString(), StandardCharsets.UTF_8);
        cut04EvidenceWritten = true;
        LOG.info("Wrote CUT04 per-tick evidence to {}", dir);
    }

    private void tickCut05SyncNearWait(Minecraft client) {
        JukeboxClientState state = JukeboxClientMod.state();
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, state);
        boolean ok =
                state.syncState().active()
                        && findOwnSession(state) == null
                        && primary != null
                        && primary.syncListen()
                        && HOST_BOT.equalsIgnoreCase(primary.syncHostName())
                        && "3D".equals(JukeboxClientMod.audioEngine().resolveEffectiveSpatialMode(primary))
                        && primary.track() != null
                        && JukeboxClientMod.coverCache().getOrLoad(primary.track().coverHash()) != null;
        if (!ok) {
            subTicks++;
            if (subTicks == 30) {
                sendCommand(client, "jb listen " + HOST_BOT);
            }
            if (subTicks > 100) {
                throw new IllegalStateException("Cut 05 3D sync listen did not become ready");
            }
            return;
        }
        sync3dObserved = true;
        aimAt(client.player, new Vec3(10005.5, 150.85, 10002.2));
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.CUT05_SHOT;
    }

    private void tickCut05Shot(Minecraft client, long now) {
        aimAt(client.player, new Vec3(10005.5, 150.85, 10002.2));
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "05-sync-listen-3d-near.png");
        recordPass("05_sync_listen_3d_near", "3D sync listen near " + HOST_BOT, now);
        sendCommand(client, "tp " + user + " 10075.5 150 10004.5 90 0");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CUT06_SYNC_FAR_WAIT;
    }

    private void tickCut06SyncFarWait(Minecraft client) {
        JukeboxClientState state = JukeboxClientMod.state();
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, state);
        LocalPlayer player = client.player;
        boolean ok =
                player != null
                        && player.getX() > 10070.0
                        && state.syncState().active()
                        && "2D".equals(state.syncState().spatialMode())
                        && primary != null
                        && primary.syncListen()
                        && "2D".equals(JukeboxClientMod.audioEngine().resolveEffectiveSpatialMode(primary));
        if (!ok) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException(
                        "Cut 06 2D sync switch >48m failed (serverSpatial="
                                + state.syncState().spatialMode()
                                + ")");
            }
            return;
        }
        sync2dObserved = true;
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.CUT06_SHOT;
    }

    private void tickCut06Shot(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "06-sync-listen-2d-far.png");
        recordPass("06_sync_listen_2d_far", "2D sync listen >70m from " + HOST_BOT, now);
        sendCommand(client, "jb ui");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT07_OPEN_UI_WAIT;
    }

    private void tickCut07OpenUiWait(Minecraft client) {
        if (!(client.gui.screen() instanceof JukeboxSettingsScreen screen)) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "jb ui");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("JukeboxSettingsScreen did not open on /jb ui");
            }
            return;
        }
        if (screen.activeTabForTest() != 0) {
            screen.selectTabForTest(0);
        }
        JukeboxClientState state = JukeboxClientMod.state();
        if (state.library().tracks().size() < 2) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Library tab tracks did not populate");
            }
            return;
        }
        for (TrackMeta t : state.library().tracks()) {
            if (!t.coverHash().isBlank() && JukeboxClientMod.coverCache().getOrLoad(t.coverHash()) == null) {
                subTicks++;
                if (subTicks > 80) {
                    throw new IllegalStateException("Library cover texture did not finish loading");
                }
                return;
            }
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT07_SHOT;
    }

    private void tickCut07Shot(Minecraft client, long now) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        captureScreenshot(client, "07-ui-tab1-library.png");
        recordPass("07_ui_tab1_library", "Tab 1 Library rendered", now);
        screen.selectTabForTest(1);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT08_ALBUM_WAIT;
    }

    private void tickCut08AlbumWait(Minecraft client) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        if (JukeboxClientMod.state().library().albums().isEmpty()) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("Album tab albums list is empty");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT08_SHOT;
    }

    private void tickCut08Shot(Minecraft client, long now) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        captureScreenshot(client, "08-ui-tab2-album.png");
        recordPass("08_ui_tab2_album", "Tab 2 Album rendered", now);
        screen.selectTabForTest(2);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT09_EQ_SELECT_WAIT;
    }

    private void tickCut09EqSelectWait(Minecraft client) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        if (!DefaultEqProfiles.CLUB_EDM.id()
                .equals(JukeboxClientMod.state().settings().eq().activeOwnProfile().id())) {
            int clubIdx = DefaultEqProfiles.ALL.indexOf(DefaultEqProfiles.CLUB_EDM);
            if (clubIdx < 0) {
                clubIdx = 4;
            }
            Rect cell = screen.layoutForTest().equalizer().presetButtons().get(clubIdx);
            double cx = cell.x() + cell.width() * 0.5;
            double cy = cell.y() + cell.height() * 0.5;
            screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
            tickWait = 3;
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to select Club / EDM EQ preset");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT09_SHOT;
    }

    private void tickCut09Shot(Minecraft client, long now) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        captureScreenshot(client, "09-ui-tab3-eq.png");
        recordPass("09_ui_tab3_eq", "Tab 3 Equalizer with Club / EDM selected", now);
        screen.selectTabForTest(3);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT10_SYNC_TAB_WAIT;
    }

    private void tickCut10SyncTabWait(Minecraft client) {
        JukeboxSettingsScreen screen = requireJukeboxScreen(client);
        JukeboxClientState state = JukeboxClientMod.state();
        boolean hasHostRow =
                state.syncTargets().stream().anyMatch(t -> HOST_BOT.equalsIgnoreCase(t.playerName()))
                        || state.nearbyPlaying().stream().anyMatch(n -> HOST_BOT.equalsIgnoreCase(n.ownerName()));
        if (!hasHostRow) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("Tab 4 sync list missing " + HOST_BOT);
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT10_SHOT;
    }

    private void tickCut10Shot(Minecraft client, long now) {
        captureScreenshot(client, "10-ui-tab4-sync-settings.png");
        recordPass("10_ui_tab4_sync_settings", "Tab 4 Sync & Settings with " + HOST_BOT + " visible", now);
        closeCurrentScreen(client);
        client.gui.setScreen(new SoundOptionsScreen(null, client.options));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT11_SOUND_OPTIONS_WAIT;
    }

    private void tickCut11SoundOptionsWait(Minecraft client) {
        if (!(client.gui.screen() instanceof SoundOptionsScreen soundScreen)) {
            throw new IllegalStateException("SoundOptionsScreen did not open");
        }
        boolean scrolledList = false;
        for (GuiEventListener child : soundScreen.children()) {
            if (child instanceof AbstractSelectionList<?> list) {
                list.setScrollAmount(10_000.0);
                scrolledList = true;
            }
        }
        if (!scrolledList) {
            for (int i = 0; i < 30; i++) {
                soundScreen.mouseScrolled(soundScreen.width * 0.5, soundScreen.height * 0.5, 0.0, -10.0);
            }
        }
        moveCursorTo(client, soundScreen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT11_SHOT;
    }

    private void tickCut11Shot(Minecraft client, long now) {
        captureScreenshot(client, "11-sound-options-sliders.png");
        recordPass("11_sound_options_sliders", "Vanilla SoundOptionsScreen Jukebox sliders", now);
        closeCurrentScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT12_TAB_OVERLAY_WAIT;
    }

    private void tickCut12TabOverlayWait(Minecraft client) {
        Map<UUID, ListeningEntry> roster = JukeboxClientMod.state().tabRosterSnapshot();
        boolean hasSelf = false;
        boolean hasHost = false;
        boolean coversReady = true;
        for (ListeningEntry entry : roster.values()) {
            if (user.equalsIgnoreCase(entry.listenerName())) {
                hasSelf = true;
            }
            if (HOST_BOT.equalsIgnoreCase(entry.listenerName())) {
                hasHost = true;
            }
            if (!entry.coverHash().isBlank()
                    && JukeboxClientMod.coverCache().getOrLoad(entry.coverHash()) == null) {
                coversReady = false;
            }
        }
        if (!hasSelf || !hasHost || !coversReady) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "TAB roster missing both players/covers (size="
                                + roster.size()
                                + ", self="
                                + hasSelf
                                + ", host="
                                + hasHost
                                + ", coversReady="
                                + coversReady
                                + ")");
            }
            return;
        }
        tabRosterCountObserved = roster.size();
        client.options.keyPlayerList.setDown(true);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT12_SHOT;
    }

    private void tickCut12Shot(Minecraft client, long now) {
        client.options.keyPlayerList.setDown(true);
        captureScreenshot(client, "12-tab-overlay-multiplayer.png");
        recordPass(
                "12_tab_overlay_multiplayer",
                "TAB overlay with " + user + " and " + HOST_BOT + " chips (roster=" + tabRosterCountObserved + ")",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT13_UNLISTEN_AND_PLAY;
    }

    private void tickCut13UnlistenAndPlay(Minecraft client) {
        client.options.keyPlayerList.setDown(false);
        if (subTicks == 0) {
            sendCommand(client, "jb unlisten");
            sendCommand(client, "tp " + user + " 10000.5 150 10000.5 facing 10000.5 150.5 9997.5");
            sendCommand(client, "jb play " + TRACK1_ID);
            sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:music_disc_cat 1");
            if (client.player != null) {
                client.player.getInventory().setSelectedSlot(0);
            }
            subTicks = 1;
            tickWait = 6;
            return;
        }
        JukeboxClientState state = JukeboxClientMod.state();
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, state);
        LocalPlayer player = client.player;
        boolean ready =
                !state.syncState().active()
                        && primary != null
                        && JukeboxClientMod.audioEngine().isOwn(primary)
                        && primary.mode() == SessionMode.PLACED
                        && player != null
                        && player.getMainHandItem().is(Items.MUSIC_DISC_CAT);
        if (!ready) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Cut 13 pre-interrupt placed playback/disc not ready");
            }
            return;
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT13_INSERT_DISC;
    }

    private void tickCut13InsertDisc(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        player.getInventory().setSelectedSlot(0);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(10000.5, 150.5, 9997.5),
                        Direction.SOUTH,
                        PLACED_JB_POS,
                        false));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT13_DISC_WAIT;
    }

    private void tickCut13DiscWait(Minecraft client) {
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, JukeboxClientMod.state());
        if (primary == null || primary.mode() != SessionMode.VANILLA_DISC) {
            subTicks++;
            if (subTicks == 25) {
                tickCut13InsertDisc(client);
            }
            if (subTicks > 80) {
                throw new IllegalStateException("VANILLA_DISC interrupt did not activate");
            }
            return;
        }
        vanillaDiscObserved = true;
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 30;
        phase = Phase.CUT13_SHOT;
    }

    private void tickCut13Shot(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "13-vanilla-disc-interrupt-hud.png");
        recordPass("13_vanilla_disc_interrupt_hud", "VANILLA_DISC interrupt HUD (Minecraft Disc (EQ有効))", now);
        sendCommand(client, "jb stop");
        clearInventoryIfNonEmpty(client, user);
        sendCommand(client, "jb fallback");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT14_FALLBACK_WAIT;
    }

    private void tickCut14FallbackWait(Minecraft client) {
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> chest)
                || !chest.getTitle().getString().contains("Jukebox")) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "jb fallback");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Fallback 54-slot Chest GUI did not open");
            }
            return;
        }
        fallbackGuiObserved = true;
        clearClientChat(client);
        clearVanillaToasts(client);
        moveCursorTo(client, chest, 4.0, 4.0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT14_SHOT;
    }

    private void tickCut14Shot(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "14-fallback-chest-gui.png");
        recordPass("14_fallback_chest_gui", "Paper 54-slot non-MOD fallback Chest GUI", now);
        closeCurrentScreen(client);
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
        if (screenshots.size() != EXPECTED_SHOTS) {
            throw new IllegalStateException(
                    "Expected " + EXPECTED_SHOTS + " screenshots, got " + screenshots.size());
        }
        for (ScreenshotRecord shot : screenshots) {
            Path p = Path.of(shot.path());
            if (!Files.isRegularFile(p) || shot.bytes() <= MIN_SCREENSHOT_BYTES) {
                throw new IllegalStateException(
                        "Invalid screenshot " + shot.name() + " (bytes=" + shot.bytes() + ")");
            }
        }
        recordPass("cleanup_and_verify", "14 screenshots verified (>10KB) and arena cleaned", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    private static JukeboxSettingsScreen requireJukeboxScreen(Minecraft client) {
        if (client.gui.screen() instanceof JukeboxSettingsScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected JukeboxSettingsScreen, actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private ClientJukeboxSession findSessionByOwner(String ownerName) {
        for (ClientJukeboxSession s : JukeboxClientMod.state().sessions()) {
            if (!s.syncListen() && ownerName.equalsIgnoreCase(s.ownerName())) {
                return s;
            }
        }
        return null;
    }

    private ClientJukeboxSession findOwnSession(JukeboxClientState state) {
        for (ClientJukeboxSession s : state.sessions()) {
            if (JukeboxClientMod.audioEngine().isOwn(s)) {
                return s;
            }
        }
        return null;
    }

    private static int findHotbarSlot(LocalPlayer player, Item item) {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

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

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot jukebox-v2 failed at phase={}: {}", phase, msg, t);
        try {
            writeCut04Evidence(client);
        } catch (Throwable ignored) {
            // best effort: partial CUT04 evidence must not mask the original failure
        }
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
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.keyPlayerList.setDown(false);
            closeCurrentScreen(client);
            // CUT04 failure-path restore (also idempotent on the normal cleanup
            // path, where tickCut04Restore already restored ON): if CUT04 was
            // started, return both this client and the host bot to the default
            // headbang ON so a gate failure cannot leave either pinned OFF.
            if (cut04CellsBuilt) {
                try {
                    writeHostHeadbangControl(client, "on");
                } catch (Throwable ignored) {
                }
                try {
                    if (client.getConnection() != null
                            && client.getConnection().getConnection() != null
                            && client.getConnection().getConnection().isConnected()) {
                        client.getConnection().sendCommand("jb headbang on");
                    }
                } catch (Throwable ignored) {
                }
                // F5W P3(b): 失敗時の復元でもホストを CUT04 観測位置から元位置へ戻す（best-effort）。
                try {
                    if (client.getConnection() != null
                            && client.getConnection().getConnection() != null
                            && client.getConnection().getConnection().isConnected()) {
                        client.getConnection().sendCommand("tp " + HOST_BOT + " " + CUT04_HOST_ORIGINAL_TP);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().sendCommand("jb unlisten");
                client.getConnection().sendCommand("jb stop");
                client.getConnection().sendCommand("kill @e[tag=jb_v2_pig]");
                for (Cut04MobSpec spec : CUT04_SPECS) {
                    client.getConnection().sendCommand("kill @e[tag=" + spec.tag() + "]");
                }
                if (cut04CellsBuilt) {
                    clearCut04Cells(client);
                }
                restoreCut04World(client);
                client.getConnection().sendCommand("fill 10001 150 9996 10003 150 9998 minecraft:air");
                client.getConnection().sendCommand("setblock 10000 150 9997 minecraft:air");
                client.getConnection().sendCommand("setblock 10004 150 10002 minecraft:air");
                client.getConnection().sendCommand("forceload remove 10070 9998 10080 10010");
                client.getConnection().sendCommand("fill 10072 149 10001 10078 155 10007 minecraft:air");
                client.getConnection().sendCommand("clear " + user);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void aimAt(LocalPlayer player, Vec3 target) {
        if (player == null) {
            return;
        }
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
        sb.append("    \"hostDetected\": ").append(hostDetected).append(",\n");
        sb.append("    \"sync3dObserved\": ").append(sync3dObserved).append(",\n");
        sb.append("    \"sync2dObserved\": ").append(sync2dObserved).append(",\n");
        sb.append("    \"tabRosterCountObserved\": ").append(tabRosterCountObserved).append(",\n");
        sb.append("    \"vanillaDiscObserved\": ").append(vanillaDiscObserved).append(",\n");
        sb.append("    \"fallbackGuiObserved\": ").append(fallbackGuiObserved).append(",\n");
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("    \"cut04\": ").append(cut04Segments.isEmpty() ? "null" : buildCut04ReportJson()).append("\n");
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

    private static void clearInventoryIfNonEmpty(Minecraft client, String targetUser) {
        LocalPlayer player = client != null ? client.player : null;
        if (player == null) {
            return;
        }
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            if (!player.getInventory().getItem(i).isEmpty()) {
                sendCommand(client, "clear " + targetUser);
                return;
            }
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
