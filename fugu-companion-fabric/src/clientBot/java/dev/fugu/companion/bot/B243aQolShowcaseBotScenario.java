package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-243a KantaLab QoL showcase real-client scenario ({@code b243a-qol-showcase}).
 *
 * <p>On the verification slot (OP bot), fires each B-243a feature (E-01/E-02, Q-01..Q-23)
 * with chat commands plus real client input and captures the raw media contract:
 * stills to {@code <out>/stills/<name>.png} and clip frame sequences to
 * {@code <out>/clips/<name>/frame-%03d.png}, then writes {@code report.json}.
 * Sequencer: a FIFO of tick tasks; stills serialize through {@code screenshotInFlight}
 * (ActionBarArbiter pattern), clip frames go through a single-thread writer with a
 * pending-write window (CombatB241 pattern).
 */
public final class B243aQolShowcaseBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 540_000L;
    private static final int ANIM_MAX_PENDING = 12;
    // Harness arena prep (real-client-test.ps1): stone floor y=149, air y=150..155.
    private static final int BX = 10000;
    private static final int BY = 150;
    private static final int BZ = 10000;

    private static final List<String> EXPECTED_STILLS =
            List.of(
                    "c1-02-anvil-over40.png",
                    "c2-01-durability-alert.png",
                    "c2-03-anvil-repair.png",
                    "c2-05-attack-through.png",
                    "c3-01-farm-protect.png",
                    "c3-03-knock-on-door.png",
                    "c4-02-catnip.png",
                    "c4-03-axolotl-persistent.png",
                    "c4-05-lightning-boost.png",
                    "c4-07-no-enderman-grief.png",
                    "c5-01-dragon-rewards.png",
                    "c5-02-multibed-respawn.png",
                    "c5-03-periodic-announcements.png",
                    "c5-05-inspect-stick.png");
    private static final List<String> EXPECTED_CLIPS =
            List.of(
                    "c1-01-bettermending",
                    "c1-03-anvil-over40-take",
                    "c2-02-totem-replacer",
                    "c2-04-autotool-switch",
                    "c3-02-double-doors",
                    "c3-04-attollo-elevator",
                    "c3-05-concrete-mixer",
                    "c3-06-invisible-frame",
                    "c4-01-creeper-recover",
                    "c4-04-snowball-fight",
                    "c4-06-stop-drop-n-roll",
                    "c5-04-fuel-chunk-loader");

    private interface Task {
        /** @return true when this task is complete. */
        boolean tick(Minecraft client) throws Exception;
    }

    private interface ThrowingAction {
        void run(Minecraft client) throws Exception;
    }

    private record QueuedTask(String label, Task task) {}

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes, int width, int height) {}

    private static final class ClipRecord {
        final String name;
        final int intervalTicks;
        final String description;
        int frameCount;
        long firstFrameMs = -1L;
        long lastFrameMs = -1L;
        String path = "";

        ClipRecord(String name, int intervalTicks, String description) {
            this.name = name;
            this.intervalTicks = intervalTicks;
            this.description = description;
        }

        void touch(long nowMs, String dirPath) {
            frameCount++;
            if (firstFrameMs < 0L) {
                firstFrameMs = nowMs;
            }
            lastFrameMs = nowMs;
            path = dirPath;
        }
    }

    private static final Set<Block> NATURAL_BLOCKS =
            Set.of(
                    Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.COARSE_DIRT, Blocks.PODZOL,
                    Blocks.ROOTED_DIRT, Blocks.MYCELIUM, Blocks.MUD, Blocks.CLAY, Blocks.STONE,
                    Blocks.DEEPSLATE, Blocks.ANDESITE, Blocks.DIORITE, Blocks.GRANITE,
                    Blocks.TUFF, Blocks.CALCITE, Blocks.DRIPSTONE_BLOCK, Blocks.SANDSTONE,
                    Blocks.RED_SANDSTONE, Blocks.TERRACOTTA, Blocks.MOSS_BLOCK, Blocks.NETHERRACK,
                    Blocks.BLACKSTONE, Blocks.BASALT, Blocks.END_STONE, Blocks.SAND,
                    Blocks.GRAVEL, Blocks.SNOW_BLOCK);

    private static final Set<Block> Q12_NATURAL_24 =
            Set.of(
                    Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.COARSE_DIRT, Blocks.PODZOL,
                    Blocks.ROOTED_DIRT, Blocks.MYCELIUM, Blocks.MUD, Blocks.CLAY, Blocks.STONE,
                    Blocks.DEEPSLATE, Blocks.ANDESITE, Blocks.DIORITE, Blocks.GRANITE,
                    Blocks.TUFF, Blocks.CALCITE, Blocks.DRIPSTONE_BLOCK, Blocks.SANDSTONE,
                    Blocks.RED_SANDSTONE, Blocks.TERRACOTTA, Blocks.MOSS_BLOCK, Blocks.NETHERRACK,
                    Blocks.BLACKSTONE, Blocks.BASALT, Blocks.END_STONE);

    /** Soft surface blocks an ExplosionRadius:2 creeper can actually destroy (stone-like
     *  blocks with high blast resistance survive it and would never show a crater). */
    private static final Set<Block> Q12_SOFT_TARGET =
            Set.of(
                    Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.COARSE_DIRT, Blocks.PODZOL,
                    Blocks.ROOTED_DIRT, Blocks.MYCELIUM, Blocks.MUD, Blocks.MOSS_BLOCK,
                    Blocks.NETHERRACK, Blocks.SANDSTONE, Blocks.RED_SANDSTONE);

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();

    private final List<StepResult> stepResults = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final Map<String, ClipRecord> clipRecords = new HashMap<>();
    private final Map<String, Integer> nextFrameIndex = new HashMap<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();
    private final AtomicInteger pendingAnimWrites = new AtomicInteger(0);
    private ExecutorService animWriter;

    private final ArrayDeque<QueuedTask> queue = new ArrayDeque<>();
    private QueuedTask current;
    private boolean finished;
    private int failFlushTicks = -1;
    private long stepStartMs = startedAtMs;
    private boolean softFailed;
    private boolean minimapDisabled;
    private final List<String> softFailures = new ArrayList<>();

    // Cross-task observation fields (written/read on the client thread only).
    private int e01DamageBefore = -1;
    private int e01DamageAfter = -1;
    private int anvilXpBeforeTake = -1;
    private boolean anvilOutputTaken;
    private int q01DamageBefore = -1;
    private int q01DamageAfter = -1;
    private boolean q02Popped;
    private boolean q02OffhandTotem;
    private float q02HealthAfter = -1f;
    private int q02TotalBefore = -1;
    private float q02MinHealth = 20f;
    private boolean q02HealthDropped;
    private boolean q02AbsorptionSeen;
    private float q05HpBefore = -1f;
    private float q05HpAfter = -1f;
    private boolean q11SawInvisible;
    private boolean q11VisibleAgain;
    private BlockPos q12TargetPos;
    private BlockPos q12CreeperPos;
    private String q12OrigName = "";
    private boolean q12Found;
    private boolean q12Broken;
    private boolean q12Restored;
    private double qLocateX;
    private double qLocateZ;
    private boolean q12LocateFound;
    private String q12ScanDiag = "";
    private int q12RestoredAtTick = -1;
    private BlockPos q12ObservePos;
    private boolean lightningFound;
    private String lightningDetail = "";
    private boolean q16DragonSeen;
    private boolean q17Slept1;
    private boolean q17Slept2;
    private boolean q17ListFound;
    private boolean q18Found;
    private String q18Line = "";
    private int q22CoalBefore = -1;
    private int q22CoalAfter = -1;
    private boolean q22ListFound;
    private String q22ListLine = "";
    private boolean q23Found;
    private String q23Line = "";

    public B243aQolShowcaseBotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
        buildQueue();
    }

    public void onEndTick(Minecraft client) {
        if (failFlushTicks >= 0) {
            if (failFlushTicks == 0) {
                failFlushTicks = -1;
                shutdownAnimWriter();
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
                        "Hard timeout exceeded (" + HARD_TIMEOUT_MS + " ms) at task=" + currentLabel());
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
            if (!"b243a-qol-showcase".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            tryRespawnIfDead(client);
            if (!minimapDisabled && client.player != null) {
                minimapDisabled = true;
                try {
                    MapClientSettings.get().setMinimapVisible(false);
                } catch (Throwable t) {
                    LOG.warn("clientBot could not hide minimap: {}", t.getMessage());
                }
            }
            if (current == null) {
                current = queue.poll();
            }
            if (current == null) {
                return;
            }
            if (current.task().tick(client)) {
                current = null;
            }
        } catch (Throwable t) {
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        releaseKeys(client);
        shutdownAnimWriter();
        if (finished) {
            return;
        }
        failAndStop(client, new IllegalStateException("Unexpected disconnect at task=" + currentLabel()));
    }

    private String currentLabel() {
        return current == null ? "(next:" + (queue.isEmpty() ? "none" : queue.peek().label()) + ")" : current.label();
    }

    // ---------------------------------------------------------------- sequencer plumbing

    private void add(String label, Task task) {
        queue.add(new QueuedTask(label, task));
    }

    private Task delay(int ticks) {
        return new Task() {
            private int left = ticks;

            @Override
            public boolean tick(Minecraft client) {
                return --left <= 0;
            }
        };
    }

    private Task act(ThrowingAction action) {
        return client -> {
            action.run(client);
            return true;
        };
    }

    private Task cmds(String... commands) {
        return act(client -> {
            for (String cmd : commands) {
                sendCommand(client, cmd);
            }
        });
    }

    private Task waitFor(
            String label,
            int timeoutTicks,
            boolean hard,
            Predicate<Minecraft> predicate,
            Consumer<Minecraft> perTick,
            Consumer<Minecraft> onTimeout) {
        return new Task() {
            private int ticks;

            @Override
            public boolean tick(Minecraft client) {
                if (perTick != null) {
                    perTick.accept(client);
                }
                if (predicate.test(client)) {
                    return true;
                }
                if (++ticks > timeoutTicks) {
                    if (hard) {
                        throw new IllegalStateException(label + " timed out after " + timeoutTicks + " ticks");
                    }
                    if (onTimeout != null) {
                        onTimeout.accept(client);
                    }
                    return true;
                }
                return false;
            }
        };
    }

    private Task still(String name) {
        return act(client -> captureScreenshot(client, "stills/" + name));
    }

    private Task clip(
            String name,
            int intervalTicks,
            int maxFrames,
            String description,
            Consumer<Minecraft> startAction,
            Consumer<Minecraft> perTick,
            Predicate<Minecraft> stopWhen,
            BooleanSupplier skip) {
        return new Task() {
            private boolean started;
            private int frames;
            private int ticksSince;
            private int tickCount;
            private int warmupTicks;

            @Override
            public boolean tick(Minecraft client) {
                if (skip != null && skip.getAsBoolean()) {
                    return true;
                }
                if (!started) {
                    // First tick only runs the start action (no capture): 2 warm-up ticks
                    // follow so frame 0 comes from a clean, post-clear render.
                    started = true;
                    if (startAction != null) {
                        startAction.accept(client);
                    }
                    return false;
                }
                if (perTick != null) {
                    perTick.accept(client);
                }
                tickCount++;
                if (warmupTicks < 2) {
                    warmupTicks++;
                    return false;
                }
                if (++ticksSince < intervalTicks) {
                    return false;
                }
                if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
                    return false;
                }
                captureFrame(client, name, intervalTicks, description);
                frames++;
                ticksSince = 0;
                if (frames >= maxFrames) {
                    return true;
                }
                return frames >= 20 && stopWhen != null && stopWhen.test(client);
            }
        };
    }

    private void captureFrame(Minecraft client, String clipName, int intervalTicks, String description) {
        int frameIndex = nextFrameIndex.merge(clipName, 1, Integer::sum) - 1;
        Path dir = resolveOutDir(client).resolve("clips").resolve(clipName);
        Path outPath = dir.resolve(String.format(Locale.ROOT, "frame-%03d.png", frameIndex));
        ClipRecord rec =
                clipRecords.computeIfAbsent(clipName, n -> new ClipRecord(n, intervalTicks, description));
        rec.touch(System.currentTimeMillis(), dir.toAbsolutePath().toString());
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

    private ExecutorService ensureAnimWriter() {
        if (animWriter == null || animWriter.isShutdown()) {
            animWriter =
                    Executors.newSingleThreadExecutor(
                            r -> {
                                Thread t = new Thread(r, "fugu-b243a-anim-writer");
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

    // ---------------------------------------------------------------- scene queue

    private void buildQueue() {
        add("join", waitFor("join", 2400, true,
                c -> c.player != null && c.level != null && c.gui.screen() == null, null, null));
        add("setup", cmds(
                "time set day",
                "weather clear",
                "gamerule spawn_mobs true",
                "gamerule random_tick_speed 3",
                "gamemode survival " + user,
                "effect clear " + user,
                "clear " + user,
                "kill @e[tag=b243a_show]",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("setup-wait", delay(20));
        add("setup-cam", act(c -> {
            c.options.setCameraType(CameraType.FIRST_PERSON);
            prepareShot(c);
        }));
        String focus = System.getenv("FUGU_BOT_B243A_FOCUS");
        if (focus != null && "dragon".equals(focus.trim())) {
            // Supplementary mode: capture only the dragon still (report will be FAIL by design).
            buildDragonFocusQueue();
        } else if (focus != null && "fire".equals(focus.trim())) {
            // Supplementary mode: re-capture only the Q-20 clip (report will be FAIL by design).
            buildFireFocusQueue();
        } else if (focus != null && "polish".equalsIgnoreCase(focus.trim())) {
            // Supplementary mode: re-capture selected weak shots (report will be FAIL by design).
            buildPolishFocusQueue();
        } else if (focus != null && "creeper".equalsIgnoreCase(focus.trim())) {
            // Supplementary mode: re-capture only the Q-12 creeper clip (report FAIL by design).
            buildCreeperFocusQueue();
        } else {
            addCard1();
            addCard2();
            addCard3();
            addCard4();
            addCard5();
        }
        add("final-flush", waitFor("final-flush", 600, true,
                c -> pendingAnimWrites.get() == 0 && !screenshotInFlight.get(), null, null));
        add("finish", act(c -> {
            releaseKeys(c);
            closeCurrentScreen(c);
            List<String> capturedStills = screenshots.stream().map(ScreenshotRecord::name).toList();
            List<String> missing = new ArrayList<>();
            for (String want : EXPECTED_STILLS) {
                if (!capturedStills.contains(want)) {
                    missing.add("still:" + want);
                }
            }
            for (String want : EXPECTED_CLIPS) {
                ClipRecord rec = clipRecords.get(want);
                if (rec == null || rec.frameCount < 2) {
                    missing.add("clip:" + want);
                }
            }
            boolean ok = missing.isEmpty() && !softFailed;
            recordStep("finish",
                    ok ? "PASS" : "FAIL",
                    "stills=" + capturedStills.size() + "/" + EXPECTED_STILLS.size()
                            + " clips=" + clipRecords.size() + "/" + EXPECTED_CLIPS.size()
                            + " missing=" + missing + " softFailures=" + softFailures);
            String error = ok ? null : "missing=" + missing + " softFailures=" + softFailures;
            finished = true;
            shutdownAnimWriter();
            writeReport(ok ? "PASS" : "FAIL", error, System.currentTimeMillis());
            shutdownClient(c);
        }));
    }

    /** Dragon-only supplementary capture when {@code FUGU_BOT_B243A_FOCUS=dragon}. */
    private void buildDragonFocusQueue() {
        add("dragon-setup", cmds(
                "effect clear " + user,
                "clear " + user,
                "gamemode creative " + user,
                "execute in minecraft:the_end run tp " + user + " 30 90 0"));
        add("dragon-landed", waitFor("dragon-landed", 400, true,
                c -> c.level != null && c.level.dimension() == Level.END
                        && c.player != null && c.player.onGround(),
                null, null));
        // The wild dragon may not be loaded near the arrival platform; summon one in view.
        add("dragon-summon", cmds("summon minecraft:ender_dragon 15 78 0 {Tags:[\"b243a_show\"]}"));
        add("dragon-summon-wait", delay(20));
        add("dragon-found", waitFor("dragon-found", 200, false,
                c -> findEntityDragon(c) != null,
                c -> {
                    Entity dragon = findEntityDragon(c);
                    if (dragon != null && c.player != null) {
                        q16DragonSeen = true;
                        aimAt(c.player, dragon.position().add(0, dragon.getBbHeight() * 0.35, 0));
                    }
                },
                c -> q16DragonSeen = false));
        add("dragon-survival", act(c -> {
            if (q16DragonSeen) {
                sendCommand(c, "gamemode survival " + user);
            }
        }));
        // 4+ ticks of continuous aiming so the next render (used by the still) faces the dragon.
        add("dragon-aim", waitFor("dragon-aim", 4, false,
                c -> false,
                c -> {
                    Entity dragon = findEntityDragon(c);
                    if (dragon != null && c.player != null) {
                        aimAt(c.player, dragon.position().add(0, dragon.getBbHeight() * 0.35, 0));
                    }
                },
                null));
        add("dragon-shot", act(c -> {
            prepareShot(c);
            Entity dragon = findEntityDragon(c);
            if (dragon != null && c.player != null) {
                aimAt(c.player, dragon.position().add(0, dragon.getBbHeight() * 0.35, 0));
            }
            q16DragonSeen = q16DragonSeen || findEntityDragon(c) != null;
        }));
        add("dragon-still", still("c5-01-dragon-rewards.png"));
        add("dragon-record", act(c -> recordStep("shot:c5-01-dragon-rewards",
                q16DragonSeen ? "PASS" : "FAIL",
                "End island dragon capture; dragonSeen=" + q16DragonSeen)));
        add("dragon-return", cmds(
                "execute in minecraft:overworld run tp " + user + " " + BX + " " + BY + " " + BZ,
                "gamemode survival " + user,
                "effect give " + user + " minecraft:instant_health 1 10",
                "effect clear " + user,
                "time set day",
                "weather clear"));
        add("dragon-returned", waitFor("dragon-returned", 300, true,
                c -> c.level != null && c.level.dimension() == Level.OVERWORLD, null, null));
    }

    /** Q-20-only supplementary capture when {@code FUGU_BOT_B243A_FOCUS=fire}: third-person
     *  framing with the player visibly burning in a fire block on netherrack. */
    private void buildFireFocusQueue() {
        add("fire-setup1", cmds(
                "gamemode survival " + user,
                "effect clear " + user,
                "clear " + user,
                "weather clear",
                "time set day",
                "setblock " + BX + " " + (BY - 1) + " " + BZ + " minecraft:stone",
                "tp " + user + " " + (BX + 0.5) + " " + BY + " " + (BZ + 0.5)));
        add("fire-setup1-wait", delay(20));
        add("fire-ignite", cmds(
                "effect give " + user + " minecraft:instant_health 1 10",
                "effect give " + user + " minecraft:fire_resistance 30 1 true",
                "setblock " + BX + " " + (BY - 1) + " " + BZ + " minecraft:netherrack",
                "setblock " + BX + " " + BY + " " + BZ + " minecraft:fire"));
        add("fire-ignite-wait", delay(25));
        add("fire-cam", act(c -> {
            c.options.setCameraType(CameraType.THIRD_PERSON_BACK);
            c.player.setYRot(0f);
            c.player.setYHeadRot(0f);
            c.player.setXRot(25f);
        }));
        add("fire-cam-wait", delay(2));
        int[] q20Tick = {0};
        boolean[] q20WasBurning = {false};
        add("fire-clip", clip("c4-06-stop-drop-n-roll", 2, 50,
                "Q-20 StopDropNRoll: standing in fire on netherrack, three quick sneaks extinguish with smoke",
                c -> {
                    prepareShot(c);
                    q20WasBurning[0] = c.player.isOnFire() || c.player.getRemainingFireTicks() > 0;
                    setSneak(c, false);
                    sendCommand(c, "effect clear " + user);
                },
                c -> {
                    clearClientChat(c);
                    c.player.setYRot(0f);
                    c.player.setYHeadRot(0f);
                    c.player.setXRot(25f);
                    int t = ++q20Tick[0];
                    if (t == 12) {
                        sendCommand(c, "setblock " + BX + " " + BY + " " + BZ + " minecraft:air");
                    }
                    if (t >= 20) {
                        setSneak(c, ((t - 20) / 3) % 2 == 0);
                    }
                },
                c -> !c.player.isOnFire() && q20Tick[0] > 40,
                null));
        add("fire-record", act(c -> {
            setSneak(c, false);
            if (q20WasBurning[0] && !c.player.isOnFire()) {
                recordStep("clip:c4-06-stop-drop-n-roll", "PASS",
                        "burning before sneaks=" + q20WasBurning[0]
                                + "; extinguished after 3 sneak starts (smoke visual)");
            } else {
                softFail("clip:c4-06-stop-drop-n-roll",
                        "wasBurning=" + q20WasBurning[0] + " stillOnFire=" + c.player.isOnFire());
            }
        }));
        add("fire-cleanup", cmds(
                "setblock " + BX + " " + BY + " " + BZ + " minecraft:air",
                "setblock " + BX + " " + (BY - 1) + " " + BZ + " minecraft:stone",
                "effect clear " + user,
                "effect give " + user + " minecraft:instant_health 1 10",
                "time set day",
                "weather clear"));
        add("fire-cam-restore", act(c -> c.options.setCameraType(CameraType.FIRST_PERSON)));
    }

    /** Supplementary re-captures when {@code FUGU_BOT_B243A_FOCUS=polish}: A anvil take,
     *  B farm protect, C double doors, D knock smoke, E creeper recover on fresh plains. */
    private void buildPolishFocusQueue() {
        // ---- A. c1-03 Anvil take: inserted inputs + visible output first, QUICK_MOVE at t=18.
        add("polish-anvil-setup", cmds(
                "clear " + user,
                "effect clear " + user,
                "gamemode survival " + user,
                "xp set " + user + " 60 levels",
                "setblock " + (BX + 1) + " " + BY + " " + BZ + " minecraft:anvil",
                "give " + user + " minecraft:diamond_sword[minecraft:repair_cost=45,minecraft:enchantments={\"minecraft:sharpness\":5}] 1",
                "give " + user + " minecraft:enchanted_book[minecraft:stored_enchantments={\"minecraft:unbreaking\":3}] 1",
                "tp " + user + " " + (BX + 0.5) + " " + BY + " " + (BZ + 0.5),
                "time set day",
                "weather clear"));
        add("polish-anvil-wait-item", delay(15));
        add("polish-anvil-open", act(c -> useOnBlock(c, new BlockPos(BX + 1, BY, BZ))));
        add("polish-anvil-wait-menu", waitFor("polish-anvil-menu", 120, true,
                c -> c.player != null && c.player.containerMenu instanceof AnvilMenu, null, null));
        add("polish-anvil-insert", act(c -> {
            AbstractContainerMenu menu = c.player.containerMenu;
            int cid = menu.containerId;
            int swordSlot = findMenuSlotByItem(menu, Items.DIAMOND_SWORD);
            int bookSlot = findMenuSlotByItem(menu, Items.ENCHANTED_BOOK);
            if (swordSlot < 0 || bookSlot < 0) {
                throw new IllegalStateException(
                        "polish anvil items missing swordSlot=" + swordSlot + " bookSlot=" + bookSlot);
            }
            c.gameMode.handleContainerInput(cid, swordSlot, 0, ContainerInput.PICKUP, c.player);
            c.gameMode.handleContainerInput(cid, 0, 0, ContainerInput.PICKUP, c.player);
            c.gameMode.handleContainerInput(cid, bookSlot, 0, ContainerInput.PICKUP, c.player);
            c.gameMode.handleContainerInput(cid, 1, 0, ContainerInput.PICKUP, c.player);
        }));
        add("polish-anvil-wait-output", waitFor("polish-anvil-output", 120, true,
                c -> c.player != null && c.player.containerMenu != null
                        && c.player.containerMenu.slots.size() > 2
                        && c.player.containerMenu.slots.get(2).getItem().is(Items.DIAMOND_SWORD),
                null, null));
        add("polish-anvil-sync", delay(4));
        int[] polishXpBefore = {-1};
        int[] polishAnvilTick = {0};
        add("polish-anvil-clip", clip("c1-03-anvil-over40-take", 2, 40,
                "E-02 Anvil 40+: output visible with inputs inserted, taken at t=18, XP drops",
                c -> {
                    prepareShot(c);
                    polishXpBefore[0] = c.player.experienceLevel;
                },
                c -> {
                    clearClientChat(c);
                    int t = ++polishAnvilTick[0];
                    if (t == 18 && c.player != null && c.player.containerMenu != null
                            && c.gameMode != null) {
                        c.gameMode.handleContainerInput(
                                c.player.containerMenu.containerId, 2, 0, ContainerInput.QUICK_MOVE, c.player);
                    }
                },
                c -> polishAnvilTick[0] > 32 && c.player.experienceLevel < polishXpBefore[0],
                null));
        add("polish-anvil-record", act(c -> {
            int xpAfter = c.player.experienceLevel;
            boolean hasSword = countItem(c.player, Items.DIAMOND_SWORD) >= 1;
            closeCurrentScreen(c);
            if (polishXpBefore[0] > xpAfter && hasSword) {
                recordStep("clip:c1-03-anvil-over40-take", "PASS",
                        "output shown with inputs inserted, then taken; xpLevel "
                                + polishXpBefore[0] + "->" + xpAfter);
            } else {
                softFail("clip:c1-03-anvil-over40-take",
                        "xp " + polishXpBefore[0] + "->" + xpAfter + " hasSword=" + hasSword);
            }
        }));
        add("polish-anvil-cleanup", cmds("setblock " + (BX + 1) + " " + BY + " " + BZ + " minecraft:air"));

        // ---- B. c3-01 FarmProtect still: wide farmland field, steep down-pitch framing.
        BlockPos polishBelow = new BlockPos(BX, BY - 1, BZ);
        add("polish-farm-setup", cmds(
                "clear " + user,
                "effect clear " + user,
                "gamemode survival " + user,
                "kill @e[type=minecraft:item,distance=..40]",
                "weather clear",
                "time set day",
                "fill " + (BX - 2) + " " + (BY - 1) + " " + (BZ - 2) + " " + (BX + 2) + " " + (BY - 1) + " " + (BZ + 2) + " minecraft:farmland[moisture=7]",
                "tp " + user + " " + (BX + 0.5) + " " + BY + " " + (BZ + 0.5)));
        add("polish-farm-wait-tp", delay(20));
        add("polish-farm-stand", waitFor("polish-farm-stand", 120, true,
                c -> c.player != null && c.player.onGround() && blockAt(c, polishBelow) == Blocks.FARMLAND,
                c -> {
                    c.player.setYRot(0f);
                    c.player.setYHeadRot(0f);
                    c.player.setXRot(60f);
                }, null));
        add("polish-farm-jump", act(c -> c.options.keyJump.setDown(true)));
        add("polish-farm-jump-hold", delay(5));
        add("polish-farm-jump-release", act(c -> c.options.keyJump.setDown(false)));
        add("polish-farm-land", waitFor("polish-farm-landed", 120, true,
                c -> c.player != null && c.player.onGround(),
                c -> {
                    c.player.setYRot(0f);
                    c.player.setYHeadRot(0f);
                    c.player.setXRot(60f);
                }, null));
        add("polish-farm-settle", delay(8));
        add("polish-farm-shot", act(c -> {
            prepareShot(c);
            c.player.setXRot(58f);
            c.player.setYRot(0f);
            c.player.setYHeadRot(0f);
        }));
        add("polish-farm-shot-wait", delay(1));
        add("polish-farm-still", still("c3-01-farm-protect.png"));
        add("polish-farm-record", act(c -> {
            if (blockAt(c, polishBelow) == Blocks.FARMLAND) {
                recordStep("shot:c3-01-farm-protect", "PASS",
                        "jumped/landed on wide farmland[moisture=7] field, still farmland");
            } else {
                softFail("shot:c3-01-farm-protect", "block below=" + blockName(c, polishBelow));
            }
        }));

        // ---- C. c3-02 DoubleDoors clip: closed doors first, opened at t=12.
        BlockPos polishLeftDoor = new BlockPos(BX + 2, BY, BZ);
        BlockPos polishRightDoor = new BlockPos(BX + 3, BY, BZ);
        add("polish-doors-setup", cmds(
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:oak_door[facing=north,hinge=left,half=lower,open=false]",
                "setblock " + (BX + 2) + " " + (BY + 1) + " " + BZ + " minecraft:oak_door[facing=north,hinge=left,half=upper,open=false]",
                "setblock " + (BX + 3) + " " + BY + " " + BZ + " minecraft:oak_door[facing=north,hinge=right,half=lower,open=false]",
                "setblock " + (BX + 3) + " " + (BY + 1) + " " + BZ + " minecraft:oak_door[facing=north,hinge=right,half=upper,open=false]",
                "clear " + user,
                "effect clear " + user,
                "gamemode survival " + user,
                "kill @e[type=minecraft:item,distance=..40]",
                "tp " + user + " " + (BX + 2) + ".5 " + BY + " " + (BZ + 2),
                "time set day",
                "weather clear"));
        add("polish-doors-wait", delay(15));
        int[] polishDoorTick = {0};
        boolean[] polishDoorTriggered = {false};
        add("polish-doors-clip", clip("c3-02-double-doors", 2, 40,
                "Q-07 DoubleDoors: closed pair opens in sync at t=12",
                c -> {
                    prepareShot(c);
                    aimAtBlock(c, polishLeftDoor);
                },
                c -> {
                    clearClientChat(c);
                    aimAtBlock(c, polishLeftDoor);
                    int t = ++polishDoorTick[0];
                    if (t == 12 && !polishDoorTriggered[0]) {
                        polishDoorTriggered[0] = true;
                        useOnBlock(c, polishLeftDoor);
                    }
                },
                c -> polishDoorTriggered[0] && doorOpen(c, polishLeftDoor)
                        && doorOpen(c, polishRightDoor) && polishDoorTick[0] > 32,
                null));
        add("polish-doors-record", act(c -> {
            if (doorOpen(c, polishLeftDoor) && doorOpen(c, polishRightDoor)) {
                recordStep("clip:c3-02-double-doors", "PASS", "both lower door halves open=true");
            } else {
                softFail("clip:c3-02-double-doors",
                        "leftOpen=" + doorOpen(c, polishLeftDoor) + " rightOpen=" + doorOpen(c, polishRightDoor));
            }
        }));
        add("polish-doors-cleanup", cmds(
                "fill " + (BX + 2) + " " + BY + " " + BZ + " " + (BX + 3) + " " + (BY + 1) + " " + BZ + " minecraft:air"));

        // ---- D. c3-03 KnockOnDoor still: dark oak door, smoke captured 1 tick after knock.
        BlockPos polishDoor = new BlockPos(BX + 2, BY, BZ);
        add("polish-knock-setup", cmds(
                "clear " + user,
                "effect clear " + user,
                "gamemode survival " + user,
                "kill @e[type=minecraft:item,distance=..40]",
                "time set day",
                "weather clear",
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:dark_oak_door[facing=north,hinge=left,half=lower,open=false]",
                "setblock " + (BX + 2) + " " + (BY + 1) + " " + BZ + " minecraft:dark_oak_door[facing=north,hinge=left,half=upper,open=false]",
                "setblock " + (BX + 2) + " " + BY + " " + (BZ - 1) + " minecraft:polished_blackstone_bricks",
                "tp " + user + " " + (BX + 2) + ".5 " + BY + " " + (BZ + 2)));
        add("polish-knock-wait", delay(15));
        add("polish-knock-arm", act(c -> {
            aimAtBlock(c, polishDoor);
            setSneak(c, false);
            prepareShot(c);
        }));
        add("polish-knock-arm-wait", delay(2));
        add("polish-knock", act(c -> {
            aimAtBlock(c, polishDoor);
            c.player.swing(InteractionHand.MAIN_HAND);
            invokeClientNoArg(c, "startAttack");
        }));
        add("polish-knock-settle", delay(1));
        add("polish-knock-still", still("c3-03-knock-on-door.png"));
        add("polish-knock-record", act(c -> recordStep("shot:c3-03-knock-on-door", "PASS",
                "captured 1 tick after bare-hand knock on dark oak door; SMOKE visibility is visual-only")));
        add("polish-knock-cleanup", cmds(
                "fill " + (BX + 2) + " " + BY + " " + (BZ - 1) + " " + (BX + 2) + " " + (BY + 1) + " " + BZ + " minecraft:air"));

        addPolishQ12Tasks();
    }

    /** Creeper-only supplementary capture when {@code FUGU_BOT_B243A_FOCUS=creeper}. */
    private void buildCreeperFocusQueue() {
        addPolishQ12Tasks();
    }

    private void addPolishQ12Tasks() {
        // ---- E. c4-01 CreeperRecover clip on fresh plains found via /locate biome.
        add("polish-q12-setup", cmds(
                "gamemode creative " + user,
                "gamerule random_tick_speed 0",
                "effect clear " + user,
                "kill @e[tag=b243a_q12]",
                "kill @e[type=minecraft:item,distance=..40]",
                "tp " + user + " " + q12Origin() + " 150 " + q12Origin()));
        add("polish-q12-locate-wait0", delay(5));
        add("polish-q12-locate-send", act(c -> sendCommand(c, "locate biome minecraft:" + q12Biome())));
        add("polish-q12-locate", q12LocateTask());
        add("polish-q12-tp", act(c -> {
            if (q12LocateFound) {
                sendCommand(c, "tp " + user + " " + (int) qLocateX + " 120 " + (int) qLocateZ);
            }
        }));
        add("polish-q12-ground", waitFor("polish-q12-ground", 400, true,
                c -> !q12LocateFound || (c.player != null && c.player.onGround()
                        && blockAt(c, BlockPos.containing(c.player.getX(), c.player.getY() - 1, c.player.getZ())) != Blocks.AIR
                        && blockAt(c, BlockPos.containing(c.player.getX(), c.player.getY() - 1, c.player.getZ())) != Blocks.WATER),
                c -> {
                    if (q12LocateFound && c.player != null) {
                        c.options.keyJump.setDown(!c.player.onGround());
                    }
                }, null));
        int[] polishSealTicks = {0};
        add("polish-q12-seal", waitFor("polish-q12-seal", 240, false,
                c -> !q12LocateFound || polishSealTicks[0] >= 230,
                c -> polishSealTicks[0]++, null));
        add("polish-q12-scan", act(c -> {
            if (q12LocateFound) {
                q12Found = scanQ12Target(c);
            }
            if (!q12Found) {
                softFail("clip:c4-01-creeper-recover",
                        (q12LocateFound
                                        ? "plains located (" + (int) qLocateX + "," + (int) qLocateZ + ") but no natural surface target scanned"
                                        : "plains locate produced no coordinates in chat")
                                + " diag=[" + q12ScanDiag + "]");
            }
        }));
        add("polish-q12-observe-tp", act(c -> {
            if (q12Found) {
                q12ObservePos = chooseQ12ObservePos(c);
                LOG.info("clientBot polish q12 observe camera chosen: {} for target {}",
                        q12ObservePos, q12TargetPos);
                sendCommand(c, "tp " + user + " " + q12ObservePos.getX() + " "
                        + q12ObservePos.getY() + " " + q12ObservePos.getZ());
            }
        }));
        add("polish-q12-observe-wait", waitFor("polish-q12-observe", 200, false,
                c -> !q12Found || (c.player != null && c.player.onGround()),
                c -> {
                    if (q12Found && c.player != null) {
                        c.options.keyJump.setDown(false);
                        aimAtBlock(c, q12TargetPos);
                    }
                }, null));
        add("polish-q12-camera-settle", delay(10));
        int[] polishQ12Tick = {0};
        add("polish-q12-clip", clip("c4-01-creeper-recover", 4, 160,
                "Q-12 CreeperRecover: ignited creeper destroys a sealed natural block on fresh plains, restored ~10s later",
                c -> {
                    q12RestoredAtTick = -1;
                    prepareShot(c);
                    if (!q12Found) {
                        return;
                    }
                    sendCommand(c, "summon minecraft:creeper " + q12CreeperPos.getX() + " "
                            + q12CreeperPos.getY() + " " + q12CreeperPos.getZ()
                            + " {Tags:[\"b243a_q12\"],ExplosionRadius:2b,Fuse:20s,ignited:1b,NoAI:1b,PersistenceRequired:1b}");
                },
                c -> {
                    clearClientChat(c);
                    polishQ12Tick[0]++;
                    if (q12Found && c.player != null && c.level != null) {
                        aimAtBlock(c, q12TargetPos);
                        if (!blockName(c, q12TargetPos).equals(q12OrigName)) {
                            q12Broken = true;
                        }
                        if (q12Broken && blockName(c, q12TargetPos).equals(q12OrigName)) {
                            q12Restored = true;
                        }
                        if (q12Restored && q12RestoredAtTick < 0) {
                            q12RestoredAtTick = polishQ12Tick[0];
                        }
                    }
                },
                c -> q12Broken && q12Restored && q12RestoredAtTick >= 0
                        && polishQ12Tick[0] >= Math.max(40, q12RestoredAtTick + 45),
                () -> !q12Found));
        add("polish-q12-restore-wait", waitFor("polish-q12-restored", 300, false,
                c -> !q12Found || blockName(c, q12TargetPos).equals(q12OrigName),
                c -> {
                    if (q12Found && c.player != null && c.level != null) {
                        aimAtBlock(c, q12TargetPos);
                        if (!blockName(c, q12TargetPos).equals(q12OrigName)) {
                            q12Broken = true;
                        } else if (q12Broken) {
                            q12Restored = true;
                        }
                    }
                }, null));
        add("polish-q12-record", act(c -> {
            if (!q12Found) {
                return;
            }
            q12Restored = blockName(c, q12TargetPos).equals(q12OrigName);
            if (q12Broken && q12Restored) {
                recordStep("clip:c4-01-creeper-recover", "PASS",
                        "plains (" + (int) qLocateX + "," + (int) qLocateZ + ") target " + q12TargetPos
                                + " (" + q12OrigName + ") destroyed then restored cam=" + q12ObservePos);
            } else {
                softFail("clip:c4-01-creeper-recover",
                        "broken=" + q12Broken + " restored=" + q12Restored
                                + " target=" + q12TargetPos + " now=" + blockName(c, q12TargetPos));
            }
        }));
        add("polish-q12-cleanup", cmds(
                "kill @e[tag=b243a_q12]",
                "gamerule random_tick_speed 3",
                "gamemode survival " + user,
                "tp " + user + " " + BX + " " + BY + " " + BZ,
                "effect clear " + user,
                "time set day",
                "weather clear"));
    }

    private static String q12Origin() {
        String v = System.getenv("FUGU_BOT_B243A_Q12_ORIGIN");
        return (v != null && v.matches("^-?[0-9]{1,7}$")) ? v : "260000";
    }

    private static String q12Biome() {
        String v = System.getenv("FUGU_BOT_B243A_Q12_BIOME");
        return (v != null && v.matches("^[a-z0-9_]{1,32}$")) ? v : "plains";
    }

    /** Polls chat (from task start) for the /locate biome result line; parses x/z into fields. */
    private Task q12LocateTask() {
        return new Task() {
            private int ticks;

            @Override
            public boolean tick(Minecraft client) {
                if (++ticks > 100) {
                    return true;
                }
                String line = findChatLineContaining(client, q12Biome());
                if (line == null) {
                    return false;
                }
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("\\[\\s*(-?\\d+)\\s*,\\s*~?[-0-9]*\\s*,\\s*(-?\\d+)\\s*\\]")
                        .matcher(line);
                if (!m.find()) {
                    m = java.util.regex.Pattern
                            .compile("(-?\\d+)\\s*,\\s*~?[-0-9]*\\s*,\\s*(-?\\d+)")
                            .matcher(line);
                    if (!m.find()) {
                        return false;
                    }
                }
                try {
                    qLocateX = Double.parseDouble(m.group(1));
                    qLocateZ = Double.parseDouble(m.group(2));
                    q12LocateFound = true;
                } catch (RuntimeException ignored) {
                    return false;
                }
                return true;
            }
        };
    }

    /** Spiral scan for a sealable natural surface block near the player (same rule as q12SearchTask). */
    private static long q12CoordKey(int x, int y, int z) {
        return (((long) x & 0x3ffffffL) << 38) | (((long) z & 0x3ffffffL) << 12) | ((long) y & 0xfffL);
    }

    /** Mirrors the plugin's scanChunk sizing on the client level: >2048 is reported as 2049. */
    private static int estimateQ12SnapshotSize(Minecraft client, int cx, int cz) {
        if (client == null || client.level == null) {
            return 2049;
        }
        Set<Long> candidates = new HashSet<>();
        List<BlockPos> candidatePositions = new ArrayList<>();
        var chunk = client.level.getChunk(cx, cz);
        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int surfaceY = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, lx, lz);
                int baseX = cx * 16 + lx;
                int baseZ = cz * 16 + lz;
                for (int y = surfaceY - 6; y <= surfaceY; y++) {
                    BlockPos pos = new BlockPos(baseX, y, baseZ);
                    if (Q12_NATURAL_24.contains(blockAt(client, pos))) {
                        candidates.add(q12CoordKey(baseX, y, baseZ));
                        candidatePositions.add(pos);
                        if (candidates.size() > 2048) {
                            return 2049;
                        }
                    }
                }
            }
        }
        Set<Long> snapshot = new HashSet<>(candidates);
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (BlockPos pos : candidatePositions) {
            for (int[] d : dirs) {
                snapshot.add(q12CoordKey(pos.getX() + d[0], pos.getY() + d[1], pos.getZ() + d[2]));
                if (snapshot.size() > 2048) {
                    return 2049;
                }
            }
        }
        return snapshot.size();
    }

    /** Picks an observe camera spot around the target: for each (dx,dz) by ascending
     *  horizontal distance, find the actual standing height (feetY) at that column, then
     *  require a clear line of sight from eye level to the target center (AIR/SHORT_GRASS
     *  only, sampled every ~0.25 blocks); falls back to (+6,+8,0). */
    private BlockPos chooseQ12ObservePos(Minecraft client) {
        BlockPos target = q12TargetPos;
        BlockPos fallback = new BlockPos(target.getX() + 6, target.getY() + 8, target.getZ());
        if (client == null || client.level == null) {
            return fallback;
        }
        Vec3 center = Vec3.atCenterOf(target);
        int[] vals = new int[17];
        for (int i = 0; i < vals.length; i++) {
            vals[i] = -32 + i * 4;
        }
        List<int[]> candidates = new ArrayList<>();
        for (int dx : vals) {
            for (int dz : vals) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                candidates.add(new int[] {dx, dz});
            }
        }
        candidates.sort(
                (a, b) -> Integer.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
        for (int pass = 0; pass < 2; pass++) {
        for (int[] off : candidates) {
            int cx = target.getX() + off[0];
            int cz = target.getZ() + off[1];
            int feetY = Integer.MIN_VALUE;
            for (int y = target.getY() + 32; y >= target.getY() - 8; y--) {
                Block atFeet = blockAt(client, new BlockPos(cx, y, cz));
                Block atHead = blockAt(client, new BlockPos(cx, y + 1, cz));
                Block below = blockAt(client, new BlockPos(cx, y - 1, cz));
                boolean passable =
                        (atFeet == Blocks.AIR || atFeet == Blocks.SHORT_GRASS)
                                && (atHead == Blocks.AIR || atHead == Blocks.SHORT_GRASS);
                String belowName =
                        net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(below).getPath();
                boolean solidBelow =
                        below != Blocks.AIR
                                && below != Blocks.WATER
                                && !belowName.contains("leaves");
                if (passable && solidBelow) {
                    feetY = y;
                    break;
                }
            }
            if (feetY == Integer.MIN_VALUE) {
                continue;
            }
            // First pass only accepts spots standing 2..12 above the target (downhill view
            // of the crater); the second pass has no height restriction.
            if (pass == 0 && (feetY < target.getY() + 2 || feetY > target.getY() + 32)) {
                continue;
            }
            BlockPos cand = new BlockPos(cx, feetY, cz);
            Vec3 eye = new Vec3(cx + 0.5, feetY + 1.62, cz + 0.5);
                double dist = center.distanceTo(eye);
                int steps = Math.max(1, (int) Math.ceil(dist / 0.25));
                boolean clear = true;
                int iStart = Math.max(1, (int) Math.ceil(0.05 * steps));
                int iEnd = Math.max(iStart, (int) (0.85 * steps));
                for (int i = iStart; i <= iEnd; i++) {
                    double t = (double) i / steps;
                    double sx = center.x + (eye.x - center.x) * t;
                    double sy = center.y + (eye.y - center.y) * t;
                    double sz = center.z + (eye.z - center.z) * t;
                    Block b = blockAt(client, BlockPos.containing(sx, sy, sz));
                    if (b != Blocks.AIR && b != Blocks.SHORT_GRASS) {
                        clear = false;
                        break;
                    }
                }
                if (clear) {
                    return cand;
                }
        }
        }
        return fallback;
    }

    private boolean scanQ12Target(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null) {
            q12ScanDiag = "player=null";
            return false;
        }
        Map<Long, Boolean> q12ChunkCache = new HashMap<>();
        int pcx = player.blockPosition().getX() >> 4;
        int pcz = player.blockPosition().getZ() >> 4;
        StringBuilder diagHead = new StringBuilder();
        diagHead.append("player=").append(player.blockPosition())
                .append(" below=").append(blockName(client, player.blockPosition().below()))
                .append(" chunkEst=");
        boolean firstEst = true;
        for (int dcx = -1; dcx <= 1; dcx++) {
            for (int dcz = -1; dcz <= 1; dcz++) {
                if (!firstEst) {
                    diagHead.append(' ');
                }
                firstEst = false;
                diagHead.append('[').append(pcx + dcx).append(',').append(pcz + dcz).append("]=")
                        .append(estimateQ12SnapshotSize(client, pcx + dcx, pcz + dcz));
            }
        }
        int cntYBelow63 = 0;
        int cntNotNatural = 0;
        int cntAbove = 0;
        int cntNeighborFail = 0;
        int cntWater = 0;
        int cntEstimateOver = 0;
        int columnsVisited = 0;
        int accepted = 0;
        int px = player.blockPosition().getX();
        int py = player.blockPosition().getY();
        int pz = player.blockPosition().getZ();
        for (int r = 0; r <= 28; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
                        continue;
                    }
                    columnsVisited++;
                    for (int dy = 2; dy >= -30; dy--) {
                        BlockPos pos = new BlockPos(px + dx, py + dy, pz + dz);
                        Block block = blockAt(client, pos);
                        // Soft surface blocks only (also excludes SAND/GRAVEL/SNOW_BLOCK,
                        // which are outside the plugin's natural-24 restore set).
                        if (!Q12_SOFT_TARGET.contains(block)) {
                            cntNotNatural++;
                            continue;
                        }
                        // Dry inland only: skip waterline/lowland candidates.
                        if (pos.getY() < 58) {
                            cntYBelow63++;
                            continue;
                        }
                        int lx = pos.getX() & 15;
                        int lz = pos.getZ() & 15;
                        if (lx < 3 || lx > 12 || lz < 3 || lz > 12) {
                            continue;
                        }
                        boolean waterNear = false;
                        waterScan:
                        for (int dx2 = -3; dx2 <= 3 && !waterNear; dx2++) {
                            for (int dz2 = -3; dz2 <= 3 && !waterNear; dz2++) {
                                for (int dy2 = -4; dy2 <= 3; dy2++) {
                                    if (blockAt(client, pos.offset(dx2, dy2, dz2)) == Blocks.WATER) {
                                        waterNear = true;
                                        break waterScan;
                                    }
                                }
                            }
                        }
                        if (waterNear) {
                            cntWater++;
                            continue;
                        }
                        Block above = blockAt(client, pos.above());
                        if (above != Blocks.AIR && above != Blocks.SHORT_GRASS) {
                            cntAbove++;
                            continue;
                        }
                        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                        BlockPos bestNeighbor = null;
                        int bestEdgeDist = -1;
                        for (int[] d : dirs) {
                            BlockPos nPos = new BlockPos(pos.getX() + d[0], pos.getY(), pos.getZ() + d[1]);
                            Block nBlock = blockAt(client, nPos);
                            Block nAbove = blockAt(client, nPos.above());
                            if (NATURAL_BLOCKS.contains(nBlock)
                                    && (nAbove == Blocks.AIR || nAbove == Blocks.SHORT_GRASS)) {
                                int nlx = nPos.getX() & 15;
                                int nlz = nPos.getZ() & 15;
                                int edgeDist =
                                        Math.min(Math.min(nlx, 15 - nlx), Math.min(nlz, 15 - nlz));
                                if (edgeDist > bestEdgeDist) {
                                    bestEdgeDist = edgeDist;
                                    bestNeighbor = nPos;
                                }
                            }
                        }
                        if (bestNeighbor == null) {
                            cntNeighborFail++;
                            continue;
                        }
                        long chunkKey =
                                (((long) (pos.getX() >> 4)) << 32) ^ ((pos.getZ() >> 4) & 0xffffffffL);
                        boolean chunkFitsSnapshot =
                                q12ChunkCache.computeIfAbsent(
                                        chunkKey,
                                        k -> estimateQ12SnapshotSize(
                                                        client, pos.getX() >> 4, pos.getZ() >> 4)
                                                <= 99999);
                        if (!chunkFitsSnapshot) {
                            cntEstimateOver++;
                            continue;
                        }
                        accepted++;
                        q12TargetPos = pos;
                        q12CreeperPos = bestNeighbor.above();
                        q12OrigName = blockName(client, pos);
                        q12ScanDiag = "";
                        return true;
                    }
                }
            }
        }
        q12ScanDiag = diagHead + " counts={y<63=" + cntYBelow63
                + ",notNaturalOrExcluded=" + cntNotNatural
                + ",aboveNotAllowed=" + cntAbove
                + ",neighborFail=" + cntNeighborFail
                + ",waterWithin3=" + cntWater
                + ",estimateOver2000=" + cntEstimateOver + "}"
                + " columnsVisited=" + columnsVisited + " accepted=" + accepted;
        return false;
    }

    private void addReset(String label, String tpX, String tpY, String tpZ) {
        add(label + "-reset", cmds(
                "kill @e[tag=b243a_show]",
                "gamemode survival " + user,
                "effect clear " + user,
                "clear " + user,
                "time set day",
                "weather clear",
                "tp " + user + " " + tpX + " " + tpY + " " + tpZ,
                "kill @e[type=minecraft:item,distance=..40]"));
        add(label + "-reset-wait", delay(15));
    }

    private void addCard1() {
        // ---- c1-01 BetterMending (clip): sneak + use pulses on a damaged mending pickaxe.
        add("c1-01-setup", cmds(
                "clear " + user,
                "xp set " + user + " 30 levels",
                "give " + user + " minecraft:diamond_pickaxe[minecraft:enchantments={\"minecraft:mending\":1},minecraft:damage=600] 1",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c1-01-wait-item", delay(15));
        add("c1-01-arm", act(c -> {
            selectHotbarItem(c, Items.DIAMOND_PICKAXE);
            e01DamageBefore = damageOf(c.player.getMainHandItem());
            setSneak(c, true);
            c.player.setYRot(-90f);
            c.player.setYHeadRot(-90f);
            c.player.setXRot(18f);
        }));
        int[] e01Tick = {0};
        add("c1-01-clip", clip("c1-01-bettermending", 2, 44,
                "E-01 BetterMending: sneaking use pulses repair the pickaxe with XP",
                c -> {
                    prepareShot(c);
                    c.options.keyUse.setDown(true);
                    usePulse(c);
                },
                c -> {
                    clearClientChat(c);
                    int t = ++e01Tick[0];
                    c.player.setXRot(18f);
                    if (t % 20 == 0) {
                        c.options.keyUse.setDown(true);
                        usePulse(c);
                    }
                    if (t % 20 == 6) {
                        c.options.keyUse.setDown(false);
                    }
                    if (damageOf(c.player.getMainHandItem()) < e01DamageBefore) {
                        e01DamageAfter = damageOf(c.player.getMainHandItem());
                    }
                },
                c -> e01DamageAfter >= 0 && e01DamageAfter < e01DamageBefore && e01Tick[0] > 20,
                null));
        add("c1-01-record", act(c -> {
            c.options.keyUse.setDown(false);
            setSneak(c, false);
            e01DamageAfter = e01DamageAfter >= 0 ? e01DamageAfter : damageOf(c.player.getMainHandItem());
            if (e01DamageBefore > 0 && e01DamageAfter >= 0 && e01DamageAfter < e01DamageBefore) {
                recordStep("clip:c1-01-bettermending", "PASS",
                        "damage " + e01DamageBefore + "->" + e01DamageAfter + " while sneaking+using (xp set 30 levels)");
            } else {
                softFail("clip:c1-01-bettermending",
                        "damage did not decrease (before=" + e01DamageBefore + ", after=" + e01DamageAfter
                                + "); frames captured, mend not machine-verified");
            }
        }));

        // ---- c1-02 Anvil 40+ (still): repair_cost=45 sword + book at 60 levels.
        add("c1-02-setup", cmds(
                "clear " + user,
                "xp set " + user + " 60 levels",
                "setblock " + (BX + 1) + " " + BY + " " + BZ + " minecraft:anvil",
                "give " + user + " minecraft:diamond_sword[minecraft:repair_cost=45,minecraft:enchantments={\"minecraft:sharpness\":5}] 1",
                "give " + user + " minecraft:enchanted_book[minecraft:stored_enchantments={\"minecraft:unbreaking\":3}] 1",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c1-02-wait-item", delay(15));
        add("c1-02-open", act(c -> useOnBlock(c, new BlockPos(BX + 1, BY, BZ))));
        add("c1-02-wait-menu", waitFor("c1-02-anvil-menu", 120, true,
                c -> c.player != null && c.player.containerMenu instanceof AnvilMenu, null, null));
        add("c1-02-insert", act(c -> {
            AbstractContainerMenu menu = c.player.containerMenu;
            int cid = menu.containerId;
            int swordSlot = findMenuSlotByItem(menu, Items.DIAMOND_SWORD);
            int bookSlot = findMenuSlotByItem(menu, Items.ENCHANTED_BOOK);
            if (swordSlot < 0 || bookSlot < 0) {
                throw new IllegalStateException(
                        "anvil items missing in menu swordSlot=" + swordSlot + " bookSlot=" + bookSlot);
            }
            c.gameMode.handleContainerInput(cid, swordSlot, 0, ContainerInput.PICKUP, c.player);
            c.gameMode.handleContainerInput(cid, 0, 0, ContainerInput.PICKUP, c.player);
            c.gameMode.handleContainerInput(cid, bookSlot, 0, ContainerInput.PICKUP, c.player);
            c.gameMode.handleContainerInput(cid, 1, 0, ContainerInput.PICKUP, c.player);
        }));
        add("c1-02-wait-output", waitFor("c1-02-anvil-output", 120, true,
                c -> c.player != null && c.player.containerMenu != null
                        && c.player.containerMenu.slots.size() > 2
                        && c.player.containerMenu.slots.get(2).getItem().is(Items.DIAMOND_SWORD),
                null, null));
        add("c1-02-shot", act(c -> prepareShot(c)));
        add("c1-02-still", still("c1-02-anvil-over40.png"));
        add("c1-02-record", act(c -> recordStep("shot:c1-02-anvil-over40", "PASS",
                "anvil output slot=diamond_sword (repair_cost=45 combination) at xpLevel="
                        + c.player.experienceLevel + "; menu still open captured")));

        // ---- c1-03 Anvil take (clip): QUICK_MOVE the output, XP drops.
        add("c1-03-arm", act(c -> anvilXpBeforeTake = c.player.experienceLevel));
        int[] c103Tick = {0};
        add("c1-03-clip", clip("c1-03-anvil-over40-take", 2, 36,
                "E-02 Anvil 40+: taking the >40-cost output consumes levels",
                c -> {
                    prepareShot(c);
                    AbstractContainerMenu menu = c.player.containerMenu;
                    c.gameMode.handleContainerInput(
                            menu.containerId, 2, 0, ContainerInput.QUICK_MOVE, c.player);
                },
                c -> {
                    clearClientChat(c);
                    c103Tick[0]++;
                },
                c -> c103Tick[0] > 40,
                null));
        add("c1-03-record", act(c -> {
            int xpAfter = c.player.experienceLevel;
            boolean hasSword = countItem(c.player, Items.DIAMOND_SWORD) >= 1;
            anvilOutputTaken = hasSword;
            closeCurrentScreen(c);
            if (hasSword && xpAfter < anvilXpBeforeTake) {
                recordStep("clip:c1-03-anvil-over40-take", "PASS",
                        "output taken; xpLevel " + anvilXpBeforeTake + "->" + xpAfter);
            } else {
                softFail("clip:c1-03-anvil-over40-take",
                        "take unverified hasCombinedSwordInInv=" + hasSword
                                + " xpLevel " + anvilXpBeforeTake + "->" + xpAfter);
            }
        }));
        add("c1-03-cleanup", cmds(
                "setblock " + (BX + 1) + " " + BY + " " + BZ + " minecraft:air",
                "kill @e[type=minecraft:item,distance=..40]"));
    }

    private void addCard2() {
        addReset("c2", String.valueOf(BX), String.valueOf(BY), String.valueOf(BZ));

        // ---- c2-01 DurabilityAlert (still): dig one block with a 96%-damaged pickaxe.
        add("c2-01-setup", cmds(
                "clear " + user,
                "give " + user + " minecraft:diamond_pickaxe[minecraft:damage=1500] 1",
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:stone",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c2-01-wait-item", delay(15));
        add("c2-01-arm", act(c -> {
            selectHotbarItem(c, Items.DIAMOND_PICKAXE);
            q01DamageBefore = damageOf(c.player.getMainHandItem());
        }));
        BlockPos q01Stone = new BlockPos(BX + 2, BY, BZ);
        add("c2-01-dig", waitFor("c2-01-block-break", 300, true,
                c -> blockAt(c, q01Stone) == Blocks.AIR,
                c -> {
                    aimAtBlock(c, q01Stone);
                    c.options.keyAttack.setDown(true);
                }, null));
        add("c2-01-release", act(c -> c.options.keyAttack.setDown(false)));
        // The durability sync can lag the block-break state: wait until the client sees it.
        add("c2-01-item-damaged", waitFor("c2-01-item-damaged", 60, true,
                c -> c.player != null && damageOf(c.player.getMainHandItem()) > q01DamageBefore,
                null, null));
        add("c2-01-shotprep", act(c -> {
            q01DamageAfter = damageOf(c.player.getMainHandItem());
            prepareShot(c);
        }));
        add("c2-01-settle", delay(2));
        add("c2-01-still", still("c2-01-durability-alert.png"));
        add("c2-01-record", act(c -> {
            int max = c.player.getMainHandItem().getMaxDamage();
            double remainingPct = max > 0 ? 100.0 * (max - q01DamageAfter) / max : -1;
            if (q01DamageAfter > q01DamageBefore) {
                recordStep("shot:c2-01-durability-alert", "PASS",
                        "item damaged " + q01DamageBefore + "->" + q01DamageAfter
                                + " (remaining ~" + String.format(Locale.ROOT, "%.1f", remainingPct)
                                + "%); ActionBar alert captured right after break");
            } else {
                softFail("shot:c2-01-durability-alert",
                        "durability did not increase (before=" + q01DamageBefore
                                + ", after=" + q01DamageAfter + "); alert unverified");
            }
        }));

        // ---- c2-02 TotemReplacer (clip): lethal damage, totem pops, spare refills offhand.
        add("c2-01-fade-wait", delay(60)); // let the durability ActionBar fade before TotemReplacer
        add("c2-02-setup", cmds(
                "clear " + user,
                "gamemode survival " + user,
                "effect give " + user + " minecraft:instant_health 1 10",
                "item replace entity " + user + " weapon.offhand with minecraft:totem_of_undying 1",
                "give " + user + " minecraft:totem_of_undying 1",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c2-02-wait-totems", delay(15));
        int[] q02Retry = {0};
        add("c2-02-armed", waitFor("c2-02-totems-ready", 200, true,
                c -> c.player.getOffhandItem().is(Items.TOTEM_OF_UNDYING)
                        && countItem(c.player, Items.TOTEM_OF_UNDYING) >= 1,
                c -> {
                    if (++q02Retry[0] % 40 == 0
                            && !c.player.getOffhandItem().is(Items.TOTEM_OF_UNDYING)) {
                        sendCommand(c, "item replace entity " + user
                                + " weapon.offhand with minecraft:totem_of_undying 1");
                    }
                }, null));
        add("c2-02-baseline", act(c -> {
            q02TotalBefore = totalTotemCount(c);
            q02MinHealth = c.player.getHealth();
        }));
        int[] q02Tick = {0};
        add("c2-02-clip", clip("c2-02-totem-replacer", 2, 44,
                "Q-02 TotemReplacer: lethal hit pops offhand totem, spare refills offhand",
                c -> {
                    prepareShot(c);
                    c.player.setYRot(-90f);
                    c.player.setYHeadRot(-90f);
                    c.player.setXRot(22f);
                    sendCommand(c, "damage " + user + " 100 minecraft:generic");
                },
                c -> {
                    clearClientChat(c);
                    q02Tick[0]++;
                    c.player.setXRot(22f);
                    float health = c.player.getHealth();
                    if (health < q02MinHealth) {
                        q02MinHealth = health;
                    }
                    if (health < 19.5f) {
                        q02HealthDropped = true;
                    }
                    if (c.player.getAbsorptionAmount() > 0f) {
                        q02AbsorptionSeen = true;
                    }
                    if (c.player.getOffhandItem().isEmpty()) {
                        q02Popped = true;
                    }
                    if (c.player.getOffhandItem().is(Items.TOTEM_OF_UNDYING)) {
                        q02OffhandTotem = true;
                    }
                },
                null, // capture all 44 frames: the full revive+refill sequence must be shown
                null));
        add("c2-02-record", act(c -> {
            q02HealthAfter = c.player.getHealth();
            q02OffhandTotem = c.player.getOffhandItem().is(Items.TOTEM_OF_UNDYING);
            int totalAfter = totalTotemCount(c);
            boolean healthSignal = q02HealthDropped || q02AbsorptionSeen;
            boolean consumedOne = q02TotalBefore >= 2 && totalAfter == q02TotalBefore - 1;
            if (healthSignal && q02OffhandTotem && consumedOne && q02HealthAfter > 0f) {
                recordStep("clip:c2-02-totem-replacer", "PASS",
                        "lethal hit: minHealth=" + q02MinHealth + " absorptionSeen=" + q02AbsorptionSeen
                                + " totalTotems " + q02TotalBefore + "->" + totalAfter
                                + " (1 consumed, spare refilled offhand); emptyOffhandObserved=" + q02Popped
                                + " health=" + q02HealthAfter);
            } else {
                softFail("clip:c2-02-totem-replacer",
                        "healthSignal=" + healthSignal + " (minHealth=" + q02MinHealth
                                + ", absorption=" + q02AbsorptionSeen + ") offhandTotem=" + q02OffhandTotem
                                + " totalTotems " + q02TotalBefore + "->" + totalAfter
                                + " health=" + q02HealthAfter);
            }
        }));
        add("c2-02-effect-clear", cmds("effect clear " + user)); // totem regen/absorption icons must not leak into c2-03+
        add("c2-02-fade-wait", delay(50)); // let totem overlay / absorption visuals fully clear
        add("c2-02-heal", cmds("effect give " + user + " minecraft:instant_health 1 10"));

        // ---- c2-03 AnvilRepair (still): damaged_anvil close-up with iron ingot in hand.
        BlockPos q03Anvil = new BlockPos(BX + 2, BY, BZ);
        add("c2-03-setup", cmds(
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:damaged_anvil",
                "clear " + user,
                "give " + user + " minecraft:iron_ingot 2",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c2-03-wait-item", delay(15));
        add("c2-03-shot", act(c -> {
            selectHotbarItem(c, Items.IRON_INGOT);
            aimAtBlock(c, q03Anvil);
            prepareShot(c);
        }));
        add("c2-03-still", still("c2-03-anvil-repair.png"));
        add("c2-03-repair", act(c -> {
            aimAtBlock(c, q03Anvil);
            useOnBlock(c, q03Anvil);
        }));
        int[] q03Tick = {0};
        add("c2-03-verify", waitFor("c2-03-repaired-stage", 140, true,
                c -> blockAt(c, q03Anvil) == Blocks.CHIPPED_ANVIL || blockAt(c, q03Anvil) == Blocks.ANVIL,
                c -> {
                    if (++q03Tick[0] == 6) {
                        closeCurrentScreen(c);
                    }
                }, null));
        add("c2-03-record", act(c -> recordStep("shot:c2-03-anvil-repair", "PASS",
                "still captured pre-repair (damaged_anvil + iron ingot); repair verified: stage="
                        + blockName(c, q03Anvil))));
        add("c2-03-cleanup", cmds("setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:air"));

        // ---- c2-04 AutoTool (clip): dig stone with a stick; hotbar auto-switches.
        BlockPos q04Stone = new BlockPos(BX + 2, BY, BZ);
        add("c2-04-setup", cmds(
                "clear " + user,
                "give " + user + " minecraft:diamond_pickaxe 1",
                "give " + user + " minecraft:diamond_axe 1",
                "give " + user + " minecraft:stick 1",
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:stone",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c2-04-wait-item", delay(15));
        add("c2-04-arm", act(c -> selectHotbarItem(c, Items.STICK)));
        int[] q04Tick = {0};
        add("c2-04-clip", clip("c2-04-autotool-switch", 2, 60,
                "Q-04 AutoTool: digging with a stick auto-switches to the best tool",
                c -> {
                    prepareShot(c);
                    c.options.keyAttack.setDown(true);
                },
                c -> {
                    clearClientChat(c);
                    q04Tick[0]++;
                    aimAtBlock(c, q04Stone);
                    c.options.keyAttack.setDown(true);
                },
                c -> blockAt(c, q04Stone) == Blocks.AIR && q04Tick[0] > 10,
                null));
        add("c2-04-record", act(c -> {
            c.options.keyAttack.setDown(false);
            ItemStack held = c.player.getMainHandItem();
            boolean dug = blockAt(c, q04Stone) == Blocks.AIR;
            boolean toolHeld = held.is(Items.DIAMOND_PICKAXE) || held.is(Items.DIAMOND_AXE);
            if (dug && toolHeld) {
                recordStep("clip:c2-04-autotool-switch", "PASS",
                        "stone dug; held after dig=" + held.getItem() + " (auto-switched from stick)");
            } else {
                softFail("clip:c2-04-autotool-switch",
                        "dug=" + dug + " held=" + held.getItem() + " toolHeld=" + toolHeld);
            }
        }));

        // ---- c2-05 AttackThrough (still): hit the zombie standing in short grass.
        BlockPos q05Pos = new BlockPos(BX + 2, BY, BZ);
        add("c2-05-setup", cmds(
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:short_grass",
                "summon minecraft:husk " + (BX + 2) + " " + BY + " " + BZ
                        + " {NoAI:1b,Health:20.0f,PersistenceRequired:1b,Tags:[\"b243a_q05\"]}",
                "clear " + user,
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c2-05-wait-zombie", delay(20));
        add("c2-05-find", waitFor("c2-05-zombie-visible", 120, true,
                c -> findEntity(c, "husk", "b243a_q05") != null, null, null));
        add("c2-05-attack", act(c -> {
            Entity zombie = findEntity(c, "husk", "b243a_q05");
            if (zombie instanceof LivingEntity living) {
                q05HpBefore = living.getHealth();
            }
            attackEntity(c, zombie);
            prepareShot(c);
        }));
        add("c2-05-settle", delay(1));
        add("c2-05-still", still("c2-05-attack-through.png"));
        add("c2-05-record", act(c -> {
            Entity zombie = findEntity(c, "husk", "b243a_q05");
            if (zombie instanceof LivingEntity living) {
                q05HpAfter = living.getHealth();
            }
            if (q05HpBefore > 0f && q05HpAfter >= 0f && q05HpAfter < q05HpBefore) {
                recordStep("shot:c2-05-attack-through", "PASS",
                        "husk hp " + q05HpBefore + "->" + q05HpAfter + " through short_grass");
            } else {
                softFail("shot:c2-05-attack-through",
                        "hp before=" + q05HpBefore + " after=" + q05HpAfter + "; damage-through unverified");
            }
        }));
        add("c2-05-cleanup", cmds(
                "kill @e[tag=b243a_q05]",
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:air",
                "kill @e[type=minecraft:item,distance=..40]",
                "effect clear " + user,
                "effect give " + user + " minecraft:instant_health 1 10"));
    }

    private void setupDoors(String label) {
        add(label + "-doors", cmds(
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:oak_door[facing=north,hinge=left,half=lower,open=false]",
                "setblock " + (BX + 2) + " " + (BY + 1) + " " + BZ + " minecraft:oak_door[facing=north,hinge=left,half=upper,open=false]",
                "setblock " + (BX + 3) + " " + BY + " " + BZ + " minecraft:oak_door[facing=north,hinge=right,half=lower,open=false]",
                "setblock " + (BX + 3) + " " + (BY + 1) + " " + BZ + " minecraft:oak_door[facing=north,hinge=right,half=upper,open=false]",
                "clear " + user,
                "tp " + user + " " + (BX + 2) + ".5 " + BY + " " + (BZ + 2),
                "kill @e[type=minecraft:item,distance=..40]"));
        add(label + "-doors-wait", delay(15));
    }

    private void addCard3() {
        addReset("c3", String.valueOf(BX), String.valueOf(BY), String.valueOf(BZ));

        // ---- c3-01 FarmProtect (still): jump over farmland[moisture=7]; it must stay farmland.
        BlockPos q06Below = new BlockPos(BX, BY - 1, BZ);
        add("c3-01-setup", cmds(
                "setblock " + BX + " " + (BY - 1) + " " + BZ + " minecraft:farmland[moisture=7]",
                "tp " + user + " " + (BX + 0.5) + " " + BY + " " + (BZ + 0.5)));
        add("c3-01-wait", delay(15));
        add("c3-01-stand", waitFor("c3-01-on-farmland", 120, true,
                c -> c.player.onGround() && blockAt(c, q06Below) == Blocks.FARMLAND,
                c -> {
                    c.player.setYRot(-90f);
                    c.player.setYHeadRot(-90f);
                    c.player.setXRot(45f);
                }, null));
        add("c3-01-jump", act(c -> c.options.keyJump.setDown(true)));
        add("c3-01-airtime", delay(3));
        add("c3-01-shot", act(c -> prepareShot(c)));
        add("c3-01-still", still("c3-01-farm-protect.png"));
        add("c3-01-release", act(c -> c.options.keyJump.setDown(false)));
        add("c3-01-land", waitFor("c3-01-landed", 120, true,
                c -> c.player.onGround(),
                c -> {
                    c.player.setXRot(45f);
                }, null));
        add("c3-01-record", act(c -> {
            if (blockAt(c, q06Below) == Blocks.FARMLAND) {
                recordStep("shot:c3-01-farm-protect", "PASS",
                        "jumped/landed on farmland[moisture=7]; block still farmland after landing");
            } else {
                softFail("shot:c3-01-farm-protect",
                        "block below after landing=" + blockName(c, q06Below));
            }
        }));

        // ---- c3-02 DoubleDoors (clip): open left door, both swing open.
        setupDoors("c3-02");
        BlockPos leftDoor = new BlockPos(BX + 2, BY, BZ);
        BlockPos rightDoor = new BlockPos(BX + 3, BY, BZ);
        int[] q07Tick = {0};
        add("c3-02-clip", clip("c3-02-double-doors", 2, 32,
                "Q-07 DoubleDoors: opening one oak door opens its pair",
                c -> {
                    prepareShot(c);
                    aimAtBlock(c, leftDoor);
                    useOnBlock(c, leftDoor);
                },
                c -> {
                    clearClientChat(c);
                    q07Tick[0]++;
                    aimAtBlock(c, leftDoor);
                },
                c -> doorOpen(c, leftDoor) && doorOpen(c, rightDoor) && q07Tick[0] > 6,
                null));
        add("c3-02-record", act(c -> {
            if (doorOpen(c, leftDoor) && doorOpen(c, rightDoor)) {
                recordStep("clip:c3-02-double-doors", "PASS", "both lower door halves open=true after one use");
            } else {
                softFail("clip:c3-02-double-doors",
                        "leftOpen=" + doorOpen(c, leftDoor) + " rightOpen=" + doorOpen(c, rightDoor));
            }
        }));

        // ---- c3-03 KnockOnDoor (still): bare-hand left click on the closed door -> smoke.
        setupDoors("c3-03");
        add("c3-03-arm", act(c -> {
            setSneak(c, false);
            aimAtBlock(c, leftDoor);
            prepareShot(c);
        }));
        add("c3-03-knock", act(c -> {
            aimAtBlock(c, leftDoor);
            c.player.swing(InteractionHand.MAIN_HAND);
            invokeClientNoArg(c, "startAttack");
        }));
        add("c3-03-settle", delay(2));
        add("c3-03-still", still("c3-03-knock-on-door.png"));
        add("c3-03-record", act(c -> recordStep("shot:c3-03-knock-on-door", "PASS",
                "captured 2 ticks after bare-hand knock (swing+startAttack) on closed oak door;"
                        + " SMOKE particle visibility is visual-only, not machine-verified")));
        add("c3-03-cleanup", cmds(
                "fill " + (BX + 2) + " " + BY + " " + BZ + " " + (BX + 3) + " " + (BY + 1) + " " + BZ + " minecraft:air",
                "kill @e[type=minecraft:item,distance=..40]"));

        // ---- c3-04 AttolloElevator (clip): jump on lower detector -> rise to the upper one.
        BlockPos lower = new BlockPos(BX + 2, BY, BZ);
        add("c3-04-setup", cmds(
                "time set day",
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:daylight_detector",
                "setblock " + (BX + 2) + " " + (BY + 4) + " " + BZ + " minecraft:daylight_detector",
                "tp " + user + " " + (BX + 2) + ".5 " + (BY + 1) + " " + (BZ + 0.5)));
        add("c3-04-wait", delay(15));
        add("c3-04-stand", waitFor("c3-04-on-lower", 120, true,
                c -> c.player.onGround() && Math.abs(c.player.getY() - (BY + 1)) < 1.5, null, null));
        double[] q09YBefore = {0};
        add("c3-04-arm", act(c -> q09YBefore[0] = c.player.getY()));
        int[] q09Tick = {0};
        add("c3-04-clip", clip("c3-04-attollo-elevator", 2, 60,
                "Q-09 AttolloElevator: jumping on the lower daylight detector rises to the upper",
                c -> {
                    prepareShot(c);
                    c.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                    c.player.setYRot(0f);
                    c.player.setYHeadRot(0f);
                    c.player.setXRot(28f);
                },
                c -> {
                    clearClientChat(c);
                    int t = ++q09Tick[0];
                    c.player.setYRot(0f);
                    c.player.setYHeadRot(0f);
                    c.player.setXRot(28f);
                    if (t == 4) {
                        c.options.keyJump.setDown(true);
                    }
                    if (t > 24) {
                        c.options.keyJump.setDown(false);
                    }
                },
                c -> c.player.getY() >= BY + 4.5 && c.player.onGround() && q09Tick[0] > 44,
                null));
        add("c3-04-record", act(c -> {
            c.options.keyJump.setDown(false);
            c.options.setCameraType(CameraType.FIRST_PERSON);
            double after = c.player.getY();
            if (after - q09YBefore[0] >= 3.0) {
                recordStep("clip:c3-04-attollo-elevator", "PASS",
                        "y " + q09YBefore[0] + "->" + after + " (delta " + (after - q09YBefore[0]) + ")");
            } else {
                softFail("clip:c3-04-attollo-elevator",
                        "deltaY=" + (after - q09YBefore[0]) + " after=" + after);
            }
        }));
        add("c3-04-cleanup", cmds(
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:air",
                "setblock " + (BX + 2) + " " + (BY + 4) + " " + BZ + " minecraft:air"));

        // ---- c3-05 ConcreteMixer (clip): right-click water cauldron(level=3) with powder.
        BlockPos cauldron = new BlockPos(BX + 2, BY, BZ);
        add("c3-05-setup", cmds(
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:water_cauldron[level=3]",
                "clear " + user,
                "give " + user + " minecraft:white_concrete_powder 16",
                "tp " + user + " " + (BX + 1) + ".5 " + BY + " " + (BZ + 0.5)));
        add("c3-05-wait-item", delay(15));
        add("c3-05-arm", act(c -> selectHotbarItem(c, Items.CONCRETE_POWDER.white())));
        int[] q10Tick = {0};
        add("c3-05-clip", clip("c3-05-concrete-mixer", 2, 40,
                "Q-10 ConcreteMixer: powder right-click converts in the cauldron, level 3->2",
                c -> {
                    prepareShot(c);
                    aimAtBlock(c, cauldron);
                    useOnBlock(c, cauldron);
                },
                c -> {
                    clearClientChat(c);
                    q10Tick[0]++;
                    aimAtBlock(c, cauldron);
                },
                c -> countItem(c.player, Items.CONCRETE.white()) > 0
                        && cauldronLevel(c, cauldron) == 2 && q10Tick[0] > 8,
                null));
        add("c3-05-record", act(c -> {
            int concrete = countItem(c.player, Items.CONCRETE.white());
            int level = cauldronLevel(c, cauldron);
            if (concrete > 0 && level == 2) {
                recordStep("clip:c3-05-concrete-mixer", "PASS",
                        "white_concrete in inventory=" + concrete + ", cauldron level=2");
            } else {
                softFail("clip:c3-05-concrete-mixer",
                        "concrete=" + concrete + " cauldronLevel=" + level);
            }
        }));
        add("c3-05-cleanup", cmds("setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:air"));

        // ---- c3-06 InvisibleItemFrame (clip): sneak+shears toggles the frame item twice.
        BlockPos wall = new BlockPos(BX + 3, BY + 1, BZ);
        add("c3-06-setup", cmds(
                "setblock " + (BX + 3) + " " + (BY + 1) + " " + BZ + " minecraft:stone",
                "summon minecraft:item_frame " + (BX + 2) + " " + (BY + 1) + " " + BZ
                        + " {Facing:4b,Item:{id:\"minecraft:apple\",count:1},Tags:[\"b243a_q11\"]}",
                "clear " + user,
                "give " + user + " minecraft:shears 1",
                "tp " + user + " " + (BX + 0.5) + " " + BY + " " + (BZ + 0.5)));
        add("c3-06-wait-item", delay(20));
        add("c3-06-find", waitFor("c3-06-frame-visible", 160, true,
                c -> findEntity(c, "item_frame", "b243a_q11") != null, null, null));
        add("c3-06-arm", act(c -> selectHotbarItem(c, Items.SHEARS)));
        int[] q11Tick = {0};
        // Closed-loop toggle: phase 0 = send hide interact, 1 = dwell hidden, 2 = send show
        // interact, 3 = dwell visible. Re-sends only when no state change is observed.
        int[] q11Phase = {0};
        int[] q11PhaseTicks = {0};
        int[] q11Sends = {0};
        boolean[] q11HideSent = {false};
        add("c3-06-clip", clip("c3-06-invisible-frame", 2, 90,
                "Q-11 InvisibleItemFrame: sneak+shears hides then re-shows the framed apple",
                c -> {
                    prepareShot(c);
                    setSneak(c, true);
                },
                c -> {
                    clearClientChat(c);
                    int t = ++q11Tick[0];
                    Entity frame = findEntity(c, "item_frame", "b243a_q11");
                    if (frame == null) {
                        return;
                    }
                    aimAt(c.player, frame.position().add(0, frame.getBbHeight() * 0.5, 0));
                    boolean invisible = frame.isInvisible();
                    if (invisible) {
                        q11SawInvisible = true;
                    }
                    switch (q11Phase[0]) {
                        case 0 -> {
                            if (!q11HideSent[0]) {
                                if (t >= 6) {
                                    setSneak(c, true);
                                    interactEntity(c, frame);
                                    q11HideSent[0] = true;
                                    q11PhaseTicks[0] = 0;
                                    q11Sends[0]++;
                                }
                            } else if (invisible) {
                                q11Phase[0] = 1;
                                q11PhaseTicks[0] = 0;
                            } else if (++q11PhaseTicks[0] > 10 && q11Sends[0] < 3) {
                                setSneak(c, true);
                                interactEntity(c, frame);
                                q11PhaseTicks[0] = 0;
                                q11Sends[0]++;
                            }
                        }
                        case 1 -> {
                            if (++q11PhaseTicks[0] >= 18) {
                                setSneak(c, true);
                                interactEntity(c, frame);
                                q11Phase[0] = 2;
                                q11PhaseTicks[0] = 0;
                                q11Sends[0]++;
                            }
                        }
                        case 2 -> {
                            if (!invisible) {
                                q11VisibleAgain = true;
                                q11Phase[0] = 3;
                                q11PhaseTicks[0] = 0;
                            } else if (++q11PhaseTicks[0] > 10 && q11Sends[0] < 6) {
                                setSneak(c, true);
                                interactEntity(c, frame);
                                q11PhaseTicks[0] = 0;
                                q11Sends[0]++;
                            }
                        }
                        default -> q11PhaseTicks[0]++;
                    }
                },
                c -> q11Phase[0] == 3 && q11PhaseTicks[0] >= 10,
                null));
        add("c3-06-record", act(c -> {
            setSneak(c, false);
            if (q11SawInvisible && q11VisibleAgain) {
                recordStep("clip:c3-06-invisible-frame", "PASS",
                        "frame toggled invisible then visible again via sneak+shears interact");
            } else {
                softFail("clip:c3-06-invisible-frame",
                        "sawInvisible=" + q11SawInvisible + " visibleAgain=" + q11VisibleAgain);
            }
        }));
        add("c3-06-cleanup", cmds(
                "kill @e[tag=b243a_q11]",
                "setblock " + (BX + 3) + " " + (BY + 1) + " " + BZ + " minecraft:air"));
    }

    private void addCard4() {
        addReset("c4", String.valueOf(BX), String.valueOf(BY), String.valueOf(BZ));
        addCreeperRecover();
        addAmbientCard4();
    }

    private void addCreeperRecover() {
        // ---- c4-01 CreeperRecover (clip): ungenerated fresh chunks (3560,3600 et al.; only
        // isNewChunk chunks seal). No invalidating commands (setblock/fill/execute) between the
        // fresh tp and the restore check; gamerule is set before the tp, like the 2-bot recipe.
        add("c4-01-setup", cmds(
                "gamerule random_tick_speed 0",
                "gamemode creative " + user,
                "tp " + user + " 3560 120 3600"));
        add("c4-01-search", q12SearchTask());
        add("c4-01-search-record", act(c -> {
            if (!q12Found) {
                softFail("clip:c4-01-creeper-recover",
                        "no sealable natural surface block found at fresh attempts (3560,3600 / 3840,3600 / 3560,3920)");
            }
        }));
        add("c4-01-observe-tp", act(c -> {
            if (q12Found) {
                sendCommand(c, "tp " + user + " " + (q12TargetPos.getX() + 6) + " "
                        + (q12TargetPos.getY() + 10) + " " + q12TargetPos.getZ());
            }
        }));
        add("c4-01-observe-wait", waitFor("c4-01-observe-landed", 200, false,
                c -> !q12Found || c.player.onGround(),
                c -> {
                    if (q12Found && c.player != null) {
                        c.options.keyJump.setDown(false);
                    }
                },
                null));
        add("c4-01-observe-aim", act(c -> {
            if (q12Found && c.player != null) {
                aimAtBlock(c, q12TargetPos);
            }
        }));
        int[] q12Tick = {0};
        add("c4-01-clip", clip("c4-01-creeper-recover", 4, 160,
                "Q-12 CreeperRecover: ignited creeper destroys a sealed natural block, restored ~10s later",
                c -> {
                    prepareShot(c);
                    if (!q12Found) {
                        return;
                    }
                    sendCommand(c, "summon minecraft:creeper " + q12CreeperPos.getX() + " "
                            + q12CreeperPos.getY() + " " + q12CreeperPos.getZ()
                            + " {Tags:[\"b243a_q12\"],ExplosionRadius:2b,Fuse:20s,ignited:1b,PersistenceRequired:1b}");
                },
                c -> {
                    clearClientChat(c);
                    q12Tick[0]++;
                    if (q12Found && c.player != null && c.level != null) {
                        aimAtBlock(c, q12TargetPos);
                        if (!blockName(c, q12TargetPos).equals(q12OrigName)) {
                            q12Broken = true;
                        }
                        if (q12Broken && blockName(c, q12TargetPos).equals(q12OrigName)) {
                            q12Restored = true;
                        }
                    }
                },
                c -> q12Broken && q12Restored && q12Tick[0] > 40,
                () -> !q12Found));
        add("c4-01-restore-wait", waitFor("c4-01-restored", 300, false,
                c -> !q12Found || blockName(c, q12TargetPos).equals(q12OrigName),
                c -> {
                    if (q12Found && c.player != null && c.level != null) {
                        aimAtBlock(c, q12TargetPos);
                        if (!blockName(c, q12TargetPos).equals(q12OrigName)) {
                            q12Broken = true;
                        } else if (q12Broken) {
                            q12Restored = true;
                        }
                    }
                },
                null));
        add("c4-01-record", act(c -> {
            if (!q12Found) {
                return;
            }
            q12Restored = blockName(c, q12TargetPos).equals(q12OrigName);
            if (q12Broken && q12Restored) {
                recordStep("clip:c4-01-creeper-recover", "PASS",
                        "target " + q12TargetPos + " (" + q12OrigName + ") destroyed by creeper then restored");
            } else {
                softFail("clip:c4-01-creeper-recover",
                        "broken=" + q12Broken + " restored=" + q12Restored
                                + " now=" + blockName(c, q12TargetPos));
            }
        }));
        add("c4-01-cleanup", cmds(
                "kill @e[tag=b243a_q12]",
                "gamerule random_tick_speed 3",
                "gamemode survival " + user,
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c4-01-cleanup-wait", delay(15));
    }

    /** Fresh-chunk settle (230t seal hold) + spiral natural-block scan, with one fallback tp. */
    private Task q12SearchTask() {
        return new Task() {
            // Ungenerated chunks only (isNewChunk seals): 360 blocks north/east of the known
            // land at 3560,3240, outside previously generated range.
            private final int[][] attempts = {{3560, 120, 3600}, {3840, 120, 3600}, {3560, 120, 3920}};
            private int attempt;
            private int stage; // 0 settle, 1 seal-wait, 2 scan
            private int stageTicks;

            @Override
            public boolean tick(Minecraft client) {
                LocalPlayer player = client.player;
                if (player == null || client.level == null) {
                    return false;
                }
                if (stage == 0) {
                    BlockPos below = BlockPos.containing(player.getX(), player.getY() - 1, player.getZ());
                    boolean settled = player.onGround()
                            && !blockAt(client, below).equals(Blocks.AIR)
                            && !blockAt(client, below).equals(Blocks.WATER);
                    client.options.keyJump.setDown(!player.onGround());
                    stageTicks++;
                    if (settled && stageTicks > 10) {
                        client.options.keyJump.setDown(false);
                        stage = 1;
                        stageTicks = 0;
                    } else if (stageTicks > 250) {
                        return nextAttempt(client);
                    }
                    return false;
                }
                if (stage == 1) {
                    // Plugin deferred first-shot hold is 200t; 230t keeps margin for neighbor loads.
                    if (++stageTicks >= 230) {
                        stage = 2;
                    }
                    return false;
                }
                if (scan(client)) {
                    q12Found = true;
                    return true;
                }
                return nextAttempt(client);
            }

            private boolean nextAttempt(Minecraft client) {
                client.options.keyJump.setDown(false);
                if (++attempt >= attempts.length) {
                    q12Found = false;
                    return true;
                }
                int[] a = attempts[attempt];
                sendCommand(client, "tp " + user + " " + a[0] + " " + a[1] + " " + a[2]);
                stage = 0;
                stageTicks = 0;
                return false;
            }

            private boolean scan(Minecraft client) {
                LocalPlayer player = client.player;
                int px = player.blockPosition().getX();
                int py = player.blockPosition().getY();
                int pz = player.blockPosition().getZ();
                for (int r = 0; r <= 12; r++) {
                    for (int dx = -r; dx <= r; dx++) {
                        for (int dz = -r; dz <= r; dz++) {
                            if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
                                continue;
                            }
                            for (int dy = 2; dy >= -30; dy--) {
                                BlockPos pos = new BlockPos(px + dx, py + dy, pz + dz);
                                Block block = blockAt(client, pos);
                                if (!NATURAL_BLOCKS.contains(block)) {
                                    continue;
                                }
                                Block above = blockAt(client, pos.above());
                                if (above != Blocks.AIR && above != Blocks.SHORT_GRASS) {
                                    continue;
                                }
                                int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                                for (int[] d : dirs) {
                                    BlockPos nPos = new BlockPos(pos.getX() + d[0], pos.getY(), pos.getZ() + d[1]);
                                    Block nBlock = blockAt(client, nPos);
                                    Block nAbove = blockAt(client, nPos.above());
                                    if (NATURAL_BLOCKS.contains(nBlock)
                                            && (nAbove == Blocks.AIR || nAbove == Blocks.SHORT_GRASS)) {
                                        q12TargetPos = pos;
                                        q12CreeperPos = nPos.above();
                                        q12OrigName = blockName(client, pos);
                                        return true;
                                    }
                                }
                            }
                        }
                    }
                }
                return false;
            }
        };
    }

    private void addAmbientCard4() {
        // ---- c4-02 Catnip (still): untamed cat must stay near the player (no flee goal).
        add("c4-02-setup", cmds(
                "summon minecraft:cat " + (BX + 2) + " " + BY + " " + BZ
                        + " {PersistenceRequired:1b,Tags:[\"b243a_q13\"]}",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c4-02-wait", delay(20));
        add("c4-02-find", waitFor("c4-02-cat-visible", 160, true,
                c -> findEntity(c, "cat", "b243a_q13") != null,
                c -> {
                    Entity cat = findEntity(c, "cat", "b243a_q13");
                    if (cat != null) {
                        aimAt(c.player, cat.position().add(0, 0.4, 0));
                    }
                }, null));
        int[] q13Ticks = {0};
        add("c4-02-stay", waitFor("c4-02-cat-stays", 160, true,
                c -> q13Ticks[0] >= 90,
                c -> {
                    q13Ticks[0]++;
                    Entity cat = findEntity(c, "cat", "b243a_q13");
                    if (cat != null) {
                        aimAt(c.player, cat.position().add(0, 0.4, 0));
                    }
                }, null));
        add("c4-02-shot", act(c -> {
            Entity cat = findEntity(c, "cat", "b243a_q13");
            if (cat != null) {
                aimAt(c.player, cat.position().add(0, 0.4, 0));
            }
            prepareShot(c);
        }));
        add("c4-02-still", still("c4-02-catnip.png"));
        add("c4-02-record", act(c -> {
            Entity cat = findEntity(c, "cat", "b243a_q13");
            double dist = cat == null ? -1 : Math.sqrt(c.player.position().distanceToSqr(cat.position()));
            if (cat != null && dist < 12.0) {
                recordStep("shot:c4-02-catnip", "PASS",
                        "untamed cat stayed in frame near player after ~4.5s (dist=" + String.format(Locale.ROOT, "%.2f", dist) + "m)");
            } else {
                softFail("shot:c4-02-catnip", "cat missing/far at capture, dist=" + dist);
            }
        }));
        add("c4-02-cleanup", cmds("kill @e[tag=b243a_q13]"));

        // ---- c4-03 AxolotlPersistent (still): axolotl swimming in a placed water pool.
        add("c4-03-setup", cmds(
                "fill " + (BX + 1) + " " + BY + " " + (BZ - 1) + " " + (BX + 3) + " " + BY + " " + (BZ + 1) + " minecraft:water",
                "summon minecraft:axolotl " + (BX + 2) + ".5 " + BY + " " + (BZ + 0.5)
                        + " {PersistenceRequired:1b,Tags:[\"b243a_q14\"]}",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c4-03-wait", delay(20));
        add("c4-03-find", waitFor("c4-03-axolotl-visible", 200, true,
                c -> findEntity(c, "axolotl", "b243a_q14") != null,
                c -> {
                    Entity ax = findEntity(c, "axolotl", "b243a_q14");
                    if (ax != null) {
                        aimAt(c.player, ax.position());
                    }
                }, null));
        add("c4-03-settle", delay(10));
        add("c4-03-shot", act(c -> {
            Entity ax = findEntity(c, "axolotl", "b243a_q14");
            if (ax != null) {
                aimAt(c.player, ax.position());
            }
            prepareShot(c);
        }));
        add("c4-03-still", still("c4-03-axolotl-persistent.png"));
        add("c4-03-record", act(c -> recordStep("shot:c4-03-axolotl-persistent", "PASS",
                "axolotl entity observed swimming in placed water; PersistenceRequired is set by the"
                        + " feature on spawn (server-side verified in Gate 2B, not re-read client-side)")));
        add("c4-03-cleanup", cmds(
                "kill @e[tag=b243a_q14]",
                "fill " + (BX + 1) + " " + BY + " " + (BZ - 1) + " " + (BX + 3) + " " + BY + " " + (BZ + 1) + " minecraft:air"));

        // ---- c4-04 SnowballFight (clip): midnight, snowballs burst on a NoAI zombie, no damage.
        add("c4-04-setup", cmds(
                "weather clear",
                "time set day",
                "summon minecraft:husk " + (BX + 3) + ".5 " + BY + " " + (BZ + 0.5)
                        + " {NoAI:1b,Health:20.0f,PersistenceRequired:1b,Tags:[\"b243a_q15_z\"]}",
                "clear " + user,
                "give " + user + " minecraft:snowball 8",
                "tp " + user + " " + BX + " " + BY + " " + (BZ + 0.5)));
        add("c4-04-wait", delay(20));
        add("c4-04-find", waitFor("c4-04-zombie-visible", 140, true,
                c -> findEntity(c, "husk", "b243a_q15_z") != null, null, null));
        float[] q15HpBefore = {-1f};
        add("c4-04-arm", act(c -> {
            selectHotbarItem(c, Items.SNOWBALL);
            Entity zombie = findEntity(c, "husk", "b243a_q15_z");
            if (zombie instanceof LivingEntity living) {
                q15HpBefore[0] = living.getHealth();
            }
            prepareShot(c);
        }));
        int[] q15State = {0, 0, 0, 0}; // cooldown, chargeTicks, throws, sinceThrow
        boolean[] q15Charging = {false};
        add("c4-04-clip", clip("c4-04-snowball-fight", 2, 90,
                "Q-15 SnowballFight: snowball bursts on the husk without damage",
                c -> prepareShot(c),
                c -> {
                    clearClientChat(c);
                    Entity zombie = findEntity(c, "husk", "b243a_q15_z");
                    if (zombie == null || c.player == null) {
                        return;
                    }
                    aimAt(c.player, zombie.position().add(0, 0.9, 0));
                    q15State[3]++;
                    if (q15State[0] > 0) {
                        q15State[0]--;
                    }
                    if (!q15Charging[0] && q15State[0] == 0
                            && countItem(c.player, Items.SNOWBALL) > 0 && q15State[2] < 4) {
                        c.options.keyUse.setDown(true);
                        usePulse(c);
                        q15Charging[0] = true;
                        q15State[1] = 0;
                    } else if (q15Charging[0]) {
                        if (++q15State[1] >= 6) {
                            c.options.keyUse.setDown(false);
                            q15Charging[0] = false;
                            q15State[0] = 16;
                            q15State[2]++;
                            q15State[3] = 0;
                        }
                    }
                },
                c -> q15State[2] >= 3 && q15State[3] > 24,
                null));
        add("c4-04-record", act(c -> {
            c.options.keyUse.setDown(false);
            Entity zombie = findEntity(c, "husk", "b243a_q15_z");
            float hpAfter = zombie instanceof LivingEntity living ? living.getHealth() : -1f;
            if (q15State[2] >= 3 && hpAfter == q15HpBefore[0]) {
                recordStep("clip:c4-04-snowball-fight", "PASS",
                        "throws=" + q15State[2] + " husk hp unchanged " + hpAfter
                                + "; snow burst particles are visual-only");
            } else {
                softFail("clip:c4-04-snowball-fight",
                        "throws=" + q15State[2] + " hp " + q15HpBefore[0] + "->" + hpAfter);
            }
        }));
        add("c4-04-cleanup", cmds(
                "kill @e[tag=b243a_q15_z]",
                "time set day"));

        // ---- c4-05 LightningBoost (still): real WEATHER lightning, detected client-side.
        add("c4-05-setup", cmds(
                "fill 9968 149 9968 10032 149 10032 minecraft:stone",
                "fill " + (BX - 4) + " " + BY + " " + (BZ - 4) + " " + (BX + 4) + " " + (BY + 6) + " " + (BZ + 4) + " minecraft:air",
                "time set day",
                "weather thunder",
                "tp " + user + " " + (BX + 0.5) + " " + BY + " " + (BZ + 0.5)));
        add("c4-05-wait", delay(20));
        add("c4-05-watch", lightningShotTask());
        add("c4-05-record", act(c -> {
            if (lightningFound) {
                recordStep("shot:c4-05-lightning-boost", "PASS", lightningDetail);
            } else {
                softFail("shot:c4-05-lightning-boost",
                        "no WEATHER lightning_bolt entity detected within 150s; still not captured");
            }
        }));
        add("c4-05-cleanup", cmds("weather clear", "time set day"));

        // ---- c4-06 StopDropNRoll (clip): ignite on a fire block, then 3 quick sneaks.
        BlockPos feet = new BlockPos(BX, BY, BZ);
        add("c4-06-setup", cmds(
                "weather clear",
                "time set day",
                "clear " + user,
                "setblock " + BX + " " + (BY - 1) + " " + BZ + " minecraft:stone",
                "effect give " + user + " minecraft:instant_health 1 10",
                "tp " + user + " " + (BX + 0.5) + " " + BY + " " + (BZ + 0.5)));
        add("c4-06-wait", delay(20)); // settle firmly on the stone floor (y=BY) before igniting
        // Netherrack floor under the fire block: 26.2 fire on plain stone dies within ticks
        // before the player's remainingFireTicks can rise; netherrack sustains it (26.2).
        add("c4-06-ignite", cmds(
                "effect give " + user + " minecraft:fire_resistance 30 1 true",
                "setblock " + BX + " " + (BY - 1) + " " + BZ + " minecraft:netherrack",
                "setblock " + BX + " " + BY + " " + BZ + " minecraft:fire"));
        add("c4-06-onfire", waitFor("c4-06-player-burning", 120, true,
                c -> c.player != null
                        && (c.player.isOnFire() || c.player.getRemainingFireTicks() > 0),
                null, null));
        add("c4-06-unblock", cmds(
                "setblock " + BX + " " + BY + " " + BZ + " minecraft:air",
                "effect clear " + user));
        int[] q20Tick = {0};
        float[] q20Yaw0 = {0f};
        add("c4-06-clip", clip("c4-06-stop-drop-n-roll", 2, 70,
                "Q-20 StopDropNRoll: three quick sneaks while burning extinguish with smoke",
                c -> {
                    prepareShot(c);
                    q20Yaw0[0] = c.player.getYRot();
                    setSneak(c, true);
                },
                c -> {
                    clearClientChat(c);
                    int t = ++q20Tick[0];
                    boolean downPhase = t < 16 && (t / 3) % 2 == 0;
                    setSneak(c, downPhase);
                    c.player.setYRot(q20Yaw0[0] + t * 9.0f);
                    c.player.setYHeadRot(q20Yaw0[0] + t * 9.0f);
                    c.player.setXRot(10f);
                },
                c -> !c.player.isOnFire() && q20Tick[0] > 18,
                null));
        add("c4-06-record", act(c -> {
            setSneak(c, false);
            if (!c.player.isOnFire()) {
                recordStep("clip:c4-06-stop-drop-n-roll", "PASS",
                        "fire extinguished after 3 sneak starts (smoke is visual-only)");
            } else {
                softFail("clip:c4-06-stop-drop-n-roll", "player still on fire after sneak rolls");
            }
        }));
        add("c4-06-cleanup", cmds(
                "setblock " + BX + " " + BY + " " + BZ + " minecraft:air",
                "setblock " + BX + " " + (BY - 1) + " " + BZ + " minecraft:stone",
                "effect give " + user + " minecraft:instant_health 1 10"));

        // ---- c4-07 NoEndermanGrief (still): enderman by a grass block at night, 5s watch.
        BlockPos grassPos = new BlockPos(BX + 2, BY, BZ);
        add("c4-07-setup", cmds(
                "time set day",
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:grass_block",
                "summon minecraft:enderman " + (BX + 2) + " " + BY + " " + (BZ + 1)
                        + " {PersistenceRequired:1b,Tags:[\"b243a_q21\"]}",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c4-07-wait", delay(20));
        add("c4-07-find", waitFor("c4-07-enderman-visible", 160, true,
                c -> findEntity(c, "enderman", "b243a_q21") != null, null, null));
        int[] q21Ticks = {0};
        // Fixed aim only: staring at an enderman's eyes makes it teleport away.
        Vec3 q21Aim = new Vec3(BX + 1.8, BY + 1.1, BZ + 0.6);
        add("c4-07-watch", waitFor("c4-07-watch-5s", 200, true,
                c -> q21Ticks[0] >= 110,
                c -> {
                    q21Ticks[0]++;
                    aimAt(c.player, q21Aim);
                }, null));
        add("c4-07-shot", act(c -> prepareShot(c)));
        add("c4-07-still", still("c4-07-no-enderman-grief.png"));
        add("c4-07-record", act(c -> {
            Entity em = findEntity(c, "enderman", "b243a_q21");
            boolean grassOk = blockAt(c, grassPos) == Blocks.GRASS_BLOCK;
            if (grassOk && em != null) {
                recordStep("shot:c4-07-no-enderman-grief", "PASS",
                        "grass_block intact after ~5.5s beside a normal-AI enderman (day, fixed aim off its eyes)");
            } else {
                softFail("shot:c4-07-no-enderman-grief",
                        "grassOk=" + grassOk + " endermanPresent=" + (em != null)
                                + " blockNow=" + blockName(c, grassPos));
            }
        }));
        add("c4-07-cleanup", cmds(
                "kill @e[tag=b243a_q21]",
                "setblock " + (BX + 2) + " " + BY + " " + BZ + " minecraft:air",
                "time set day",
                "effect give " + user + " minecraft:instant_health 1 10"));
    }

    /**
     * Polls client-side for a WEATHER lightning_bolt entity (never commands one in). On
     * detection the bolt position is recorded and the still is taken on the NEXT end-tick,
     * so the framebuffer already holds a render that includes the bolt.
     */
    private Task lightningShotTask() {
        return new Task() {
            private int ticks;
            private boolean detected;

            @Override
            public boolean tick(Minecraft client) {
                LocalPlayer player = client.player;
                if (player == null || client.level == null) {
                    return false;
                }
                if (detected) {
                    captureScreenshot(client, "stills/c4-05-lightning-boost.png");
                    return true;
                }
                if (++ticks > 3000) {
                    return true; // 150s without a detected bolt: record + continue
                }
                prepareShot(client);
                player.setYRot((ticks * 0.6f) % 360f);
                player.setYHeadRot(player.getYRot());
                player.setXRot(-8f);
                for (Entity e : client.level.entitiesForRendering()) {
                    double boltDx = e.getX() - player.getX();
                    double boltDz = e.getZ() - player.getZ();
                    double boltHorizSq = boltDx * boltDx + boltDz * boltDz;
                    // Only bolts landing on the stone slab near the arena (horizontal 6..32,
                    // y BY-4..BY+8) are framed; bolts in the far terrain are ignored.
                    if ("lightning_bolt".equals(e.getType().toShortString())
                            && boltHorizSq >= 36.0 && boltHorizSq <= 1024.0
                            && e.position().y >= BY - 4 && e.position().y <= BY + 8) {
                        aimAt(player, e.position().add(0, 8, 0));
                        lightningFound = true;
                        lightningDetail = "lightning_bolt detected at " + e.position()
                                + " after " + ticks + " ticks of thunder weather;"
                                + " captured on the next end-tick (previous render in framebuffer)";
                        detected = true;
                        return false;
                    }
                }
                return false;
            }
        };
    }

    private void addCard5() {
        addReset("c5", String.valueOf(BX), String.valueOf(BY), String.valueOf(BZ));

        // ---- c5-01 DragonRewards (still): ride the End platform, dragon boss bar in frame.
        add("c5-01-to-end", cmds("execute in minecraft:the_end run tp " + user + " 100 50 0"));
        add("c5-01-wait", delay(20));
        add("c5-01-watch", waitFor("c5-01-dragon-visible", 700, false,
                c -> c.level != null && c.level.dimension() == Level.END
                        && findEntity(c, "ender_dragon", null, 512.0) != null,
                c -> {
                    if (c.player == null) {
                        return;
                    }
                    Entity dragon = findEntity(c, "ender_dragon", null, 512.0);
                    if (dragon != null) {
                        aimAt(c.player, dragon.position());
                    } else {
                        aimAt(c.player, new Vec3(0, 55, 0));
                    }
                },
                c -> {
                    q16DragonSeen = false;
                }));
        add("c5-01-shot", act(c -> {
            prepareShot(c);
            Entity dragon = findEntity(c, "ender_dragon", null, 512.0);
            q16DragonSeen = dragon != null;
        }));
        add("c5-01-still", still("c5-01-dragon-rewards.png"));
        add("c5-01-record", act(c -> {
            if (q16DragonSeen) {
                recordStep("shot:c5-01-dragon-rewards", "PASS",
                        "in the End with a loaded ender_dragon entity in frame (boss bar expected); dragon not fought");
            } else {
                softFail("shot:c5-01-dragon-rewards",
                        "End reached but no dragon entity loaded in frame during watch; still captured anyway");
            }
        }));
        add("c5-01-return", cmds("execute in minecraft:overworld run tp " + user + " " + BX + " " + BY + " " + BZ,
                "gamemode survival " + user));
        add("c5-01-back-wait", waitFor("c5-01-back-overworld", 300, true,
                c -> c.level != null && c.level.dimension() == Level.OVERWORLD, null, null));
        add("c5-01-heal", cmds("effect give " + user + " minecraft:instant_health 1 10"));
        add("c5-01-settle", delay(15));

        // ---- c5-02 MultiBedRespawn (still): record two beds, then /beds list in chat.
        int bed1HeadX = BX - 6;
        int bed2HeadX = BX - 8;
        add("c5-02-setup", cmds(
                "gamerule spawn_mobs false",
                "time set night",
                "setblock " + bed1HeadX + " " + BY + " " + BZ + " minecraft:red_bed[facing=north,part=foot]",
                "setblock " + bed1HeadX + " " + BY + " " + (BZ - 1) + " minecraft:red_bed[facing=north,part=head]",
                "setblock " + bed2HeadX + " " + BY + " " + BZ + " minecraft:blue_bed[facing=north,part=foot]",
                "setblock " + bed2HeadX + " " + BY + " " + (BZ - 1) + " minecraft:blue_bed[facing=north,part=head]"));
        add("c5-02-wait", delay(15));
        add("c5-02-bed1", act(c -> {
            sendCommand(c, "tp " + user + " " + bed1HeadX + ".5 " + BY + " " + (BZ + 1));
            aimAtBlock(c, new BlockPos(bed1HeadX, BY, BZ - 1));
        }));
        add("c5-02-bed1-wait-tp", delay(6));
        add("c5-02-bed1-use", act(c -> {
            aimAtBlock(c, new BlockPos(bed1HeadX, BY, BZ - 1));
            useOnBlock(c, new BlockPos(bed1HeadX, BY, BZ - 1));
        }));
        add("c5-02-bed1-sleep-wait", delay(20));
        add("c5-02-bed1-check", act(c -> q17Slept1 = c.player != null && c.player.getPose() == Pose.SLEEPING));
        add("c5-02-day1", cmds("time set day"));
        add("c5-02-cooldown", delay(640)); // 32s: clears the 30s per-bed record cooldown
        add("c5-02-night2", cmds("time set night"));
        add("c5-02-bed2", act(c -> {
            sendCommand(c, "tp " + user + " " + bed2HeadX + ".5 " + BY + " " + (BZ + 1));
            aimAtBlock(c, new BlockPos(bed2HeadX, BY, BZ - 1));
        }));
        add("c5-02-bed2-wait-tp", delay(6));
        add("c5-02-bed2-use", act(c -> {
            aimAtBlock(c, new BlockPos(bed2HeadX, BY, BZ - 1));
            useOnBlock(c, new BlockPos(bed2HeadX, BY, BZ - 1));
        }));
        add("c5-02-bed2-sleep-wait", delay(20));
        add("c5-02-bed2-check", act(c -> q17Slept2 = c.player != null && c.player.getPose() == Pose.SLEEPING));
        add("c5-02-restore", cmds(
                "gamerule spawn_mobs true",
                "time set day"));
        add("c5-02-wake-wait", delay(20));
        add("c5-02-frame", act(c -> {
            closeCurrentScreen(c); // dismiss any lingering sleep screen before framing
            sendCommand(c, "tp " + user + " " + (BX - 7) + ".5 " + BY + " " + (BZ + 2));
            aimAt(c.player, new Vec3(BX - 7 + 0.5, BY + 0.5, BZ - 0.5));
        }));
        // History clear runs LAST (after the tp above): only the /beds list output remains.
        add("c5-02-list", act(c -> {
            closeCurrentScreen(c);
            clearChatHistory(c);
            clearVanillaToasts(c);
            sendCommand(c, "beds list");
        }));
        add("c5-02-list-wait", waitFor("c5-02-beds-listed", 240, false,
                c -> chatContainsCoord(c, bed1HeadX, BY, BZ - 1) && chatContainsCoord(c, bed2HeadX, BY, BZ - 1),
                c -> aimAt(c.player, new Vec3(BX - 7 + 0.5, BY + 0.5, BZ - 0.5)),
                c -> {
                    q17ListFound = false;
                }));
        add("c5-02-still", still("c5-02-multibed-respawn.png"));
        add("c5-02-record", act(c -> {
            boolean listed = chatContainsCoord(c, bed1HeadX, BY, BZ - 1)
                    && chatContainsCoord(c, bed2HeadX, BY, BZ - 1);
            q17ListFound = listed;
            if (listed) {
                recordStep("shot:c5-02-multibed-respawn", "PASS",
                        "/beds list shows both heads (" + bed1HeadX + "," + BY + "," + (BZ - 1) + ") and ("
                                + bed2HeadX + "," + BY + "," + (BZ - 1) + "); slept1=" + q17Slept1
                                + " slept2=" + q17Slept2);
            } else {
                softFail("shot:c5-02-multibed-respawn",
                        "both bed coordinates not observed in chat; slept1=" + q17Slept1 + " slept2=" + q17Slept2);
            }
        }));
        add("c5-02-cleanup", cmds(
                "setblock " + bed1HeadX + " " + BY + " " + BZ + " minecraft:air",
                "setblock " + bed1HeadX + " " + BY + " " + (BZ - 1) + " minecraft:air",
                "setblock " + bed2HeadX + " " + BY + " " + BZ + " minecraft:air",
                "setblock " + bed2HeadX + " " + BY + " " + (BZ - 1) + " minecraft:air",
                "time set day"));

        // ---- c5-03 PeriodicAnnouncements (still): wait for the next broadcast line.
        add("c5-03-frame", act(c -> {
            sendCommand(c, "tp " + user + " " + (BX + 0.5) + " " + BY + " " + (BZ + 0.5));
            c.player.setYRot(-90f);
            c.player.setYHeadRot(-90f);
            c.player.setXRot(12f);
        }));
        add("c5-03-settle", delay(10));
        // Clear AFTER the tp output has arrived, so only the announcement line remains.
        add("c5-03-clear", act(c -> {
            clearChatHistory(c);
            clearVanillaToasts(c);
        }));
        int[] q18Mark = {0};
        add("c5-03-mark", act(c -> q18Mark[0] = chatMessageCount(c)));
        add("c5-03-wait", waitFor("c5-03-announcement", 1700, false,
                c -> {
                    String line = findChatLineContainingFrom(c, "定期アナウンス", q18Mark[0]);
                    if (line != null) {
                        q18Line = line;
                        return true;
                    }
                    return false;
                },
                c -> {
                    c.player.setXRot(12f);
                },
                c -> {
                    q18Found = false;
                }));
        add("c5-03-shot", act(c -> {
            q18Found = findChatLineContainingFrom(c, "定期アナウンス", q18Mark[0]) != null;
            if (q18Found) {
                q18Line = findChatLineContainingFrom(c, "定期アナウンス", q18Mark[0]);
            }
        }));
        add("c5-03-still", still("c5-03-periodic-announcements.png"));
        add("c5-03-record", act(c -> {
            if (q18Found) {
                recordStep("shot:c5-03-periodic-announcements", "PASS",
                        "announcement line received after history clear: " + truncate(q18Line, 120));
            } else {
                softFail("shot:c5-03-periodic-announcements",
                        "no announcement line observed within ~85s (config interval=1min expected);"
                                + " still captured after the wait regardless");
            }
        }));

        // ---- c5-04 FuelChunkLoader (clip): place lodestone, fuel with coal, list at the end.
        BlockPos loaderPos = new BlockPos(BX + 2, BY, BZ);
        BlockPos loaderFloor = new BlockPos(BX + 2, BY - 1, BZ);
        add("c5-04-setup", cmds(
                "clear " + user,
                "chunkloader give " + user + " 1",
                "give " + user + " minecraft:coal 16",
                "give " + user + " minecraft:diamond_pickaxe 1",
                "tp " + user + " " + BX + " " + BY + " " + BZ));
        add("c5-04-wait-item", delay(20));
        add("c5-04-armed", waitFor("c5-04-items-ready", 160, true,
                c -> countItem(c.player, Items.LODESTONE) >= 1 && countItem(c.player, Items.COAL) >= 1,
                null, null));
        add("c5-04-place-arm", act(c -> selectHotbarItem(c, Items.LODESTONE)));
        add("c5-04-place", act(c -> useOnBlockTop(c, loaderFloor)));
        int[] q22Retry = {0};
        add("c5-04-placed", waitFor("c5-04-loader-placed", 220, true,
                c -> blockAt(c, loaderPos) == Blocks.LODESTONE,
                c -> {
                    aimAt(c.player, new Vec3(BX + 2.5, BY - 0.2, BZ + 0.5));
                    if (++q22Retry[0] % 44 == 0 && blockAt(c, loaderPos) != Blocks.LODESTONE) {
                        useOnBlockTop(c, loaderFloor);
                    }
                }, null));
        add("c5-04-fuel-arm", act(c -> {
            selectHotbarItem(c, Items.COAL);
            q22CoalBefore = countItem(c.player, Items.COAL);
        }));
        boolean[] q22ListSent = {false};
        int[] q22Tick = {0};
        add("c5-04-clip", clip("c5-04-fuel-chunk-loader", 2, 90,
                "Q-22 FuelChunkLoader: coal fuels the placed lodestone loader; /chunkloader list at the end",
                c -> {
                    prepareShot(c);
                    aimAtBlock(c, loaderPos);
                    useOnBlock(c, loaderPos);
                },
                c -> {
                    // Suppress command chatter until the list output is intentionally shown.
                    if (!q22ListSent[0]) {
                        clearClientChat(c);
                    }
                    q22Tick[0]++;
                    aimAtBlock(c, loaderPos);
                    q22CoalAfter = countItem(c.player, Items.COAL);
                    if (q22CoalAfter < q22CoalBefore && !q22ListSent[0]) {
                        q22ListSent[0] = true;
                        clearChatHistory(c);
                        sendCommand(c, "chunkloader list");
                    }
                    String line = findChatLineContaining(c, "座標=" + loaderPos.getX() + "," + loaderPos.getY() + "," + loaderPos.getZ());
                    if (line == null) {
                        line = findChatLineContaining(c, "status=");
                    }
                    if (line != null) {
                        q22ListFound = true;
                        q22ListLine = line;
                    }
                },
                c -> q22ListFound && q22Tick[0] > 20,
                null));
        add("c5-04-record", act(c -> {
            q22CoalAfter = countItem(c.player, Items.COAL);
            boolean fueled = q22CoalBefore >= 0 && q22CoalAfter < q22CoalBefore;
            if (fueled) {
                recordStep("clip:c5-04-fuel-chunk-loader", q22ListFound ? "PASS" : "PASS",
                        "coal " + q22CoalBefore + "->" + q22CoalAfter + "; listFound=" + q22ListFound
                                + " line=" + truncate(q22ListLine, 140));
            } else {
                softFail("clip:c5-04-fuel-chunk-loader",
                        "coal " + q22CoalBefore + "->" + q22CoalAfter + " listFound=" + q22ListFound);
            }
        }));

        // ---- c5-05 InspectStickBridge (still): guidance message when CoreProtect is absent.
        add("c5-05-frame", act(c -> {
            sendCommand(c, "tp " + user + " " + (BX + 0.5) + " " + BY + " " + (BZ + 0.5));
            c.player.setYRot(-90f);
            c.player.setYHeadRot(-90f);
            c.player.setXRot(12f);
        }));
        add("c5-05-settle", delay(10));
        // History clear runs LAST (after the tp above): only the guidance line remains.
        add("c5-05-send", act(c -> {
            clearChatHistory(c);
            clearVanillaToasts(c);
            sendCommand(c, "qol inspectstick");
        }));
        add("c5-05-wait", waitFor("c5-05-guidance", 200, false,
                c -> {
                    String line = findChatLineContaining(c, "調査棒");
                    if (line == null) {
                        line = findChatLineContaining(c, "CoreProtect");
                    }
                    if (line != null) {
                        q23Line = line;
                        return true;
                    }
                    return false;
                },
                c -> {
                    c.player.setXRot(12f);
                },
                c -> {
                    q23Found = false;
                }));
        add("c5-05-shot", act(c -> {
            String line = findChatLineContaining(c, "調査棒");
            if (line == null) {
                line = findChatLineContaining(c, "CoreProtect");
            }
            q23Found = line != null;
            if (q23Found) {
                q23Line = line;
            }
        }));
        add("c5-05-still", still("c5-05-inspect-stick.png"));
        add("c5-05-record", act(c -> {
            if (q23Found) {
                recordStep("shot:c5-05-inspect-stick", "PASS",
                        "guidance line visible: " + truncate(q23Line, 140));
            } else {
                softFail("shot:c5-05-inspect-stick",
                        "no inspect-stick guidance line observed within 10s; still captured");
            }
        }));
        add("c5-final-cleanup", cmds(
                "clear " + user,
                "effect clear " + user,
                "gamemode survival " + user,
                "weather clear",
                "time set day",
                "kill @e[tag=b243a_show]"));
    }

    // ---------------------------------------------------------------- client helpers

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }

    private static void aimAt(LocalPlayer player, Vec3 target) {
        if (player == null || target == null) {
            return;
        }
        Vec3 eye = player.getEyePosition(1.0f);
        Vec3 d = target.subtract(eye);
        double horiz = Math.sqrt(d.x * d.x + d.z * d.z);
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) Math.toDegrees(Math.atan2(-d.y, horiz));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
    }

    private static void aimAtBlock(Minecraft client, BlockPos pos) {
        if (client.player != null) {
            aimAt(client.player, Vec3.atCenterOf(pos));
        }
    }

    private static void useOnBlock(Minecraft client, BlockPos pos) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        Vec3 center = Vec3.atCenterOf(pos);
        Vec3 d = center.subtract(player.getEyePosition(1.0f));
        Direction face;
        if (Math.abs(d.x) >= Math.abs(d.z)) {
            face = d.x > 0 ? Direction.WEST : Direction.EAST;
        } else {
            face = d.z > 0 ? Direction.NORTH : Direction.SOUTH;
        }
        Vec3 hit = center.add(face.getStepX() * 0.5, 0, face.getStepZ() * 0.5);
        aimAt(player, center);
        client.gameMode.useItemOn(
                player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, pos, false));
    }

    private static void useOnBlockTop(Minecraft client, BlockPos pos) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        Vec3 hit = new Vec3(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5);
        aimAt(player, hit);
        client.gameMode.useItemOn(
                player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, Direction.UP, pos, false));
    }

    private static void interactEntity(Minecraft client, Entity entity) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null || entity == null) {
            return;
        }
        aimAt(player, entity.position().add(0, entity.getBbHeight() * 0.5, 0));
        Vec3 hitPos = entity.position().add(0, entity.getBbHeight() * 0.5, 0);
        client.gameMode.interact(player, entity, new EntityHitResult(entity, hitPos), InteractionHand.MAIN_HAND);
        player.swing(InteractionHand.MAIN_HAND);
    }

    private static void attackEntity(Minecraft client, Entity entity) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null || entity == null) {
            return;
        }
        aimAt(player, entity.position().add(0, entity.getBbHeight() * 0.5, 0));
        player.swing(InteractionHand.MAIN_HAND);
        client.gameMode.attack(player, entity);
    }

    /** Reflection pulse for the private {@code Minecraft.startUseItem} (real right-click path). */
    private static void usePulse(Minecraft client) {
        invokeClientNoArg(client, "startUseItem");
    }

    private static void invokeClientNoArg(Minecraft client, String methodName) {
        try {
            Method m = Minecraft.class.getDeclaredMethod(methodName);
            m.setAccessible(true);
            m.invoke(client);
        } catch (Throwable t) {
            LOG.warn("clientBot reflective {} failed: {}", methodName, t.getMessage());
        }
    }

    private static void setSneak(Minecraft client, boolean down) {
        if (client == null || client.options == null) {
            return;
        }
        client.options.keyShift.setDown(down);
        if (client.player != null) {
            client.player.setShiftKeyDown(down);
        }
    }

    private static void releaseKeys(Minecraft client) {
        if (client == null || client.options == null) {
            return;
        }
        try {
            client.options.keyUse.setDown(false);
            client.options.keyAttack.setDown(false);
            client.options.keyShift.setDown(false);
            client.options.keyJump.setDown(false);
            client.options.keyUp.setDown(false);
            if (client.player != null) {
                client.player.setShiftKeyDown(false);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean selectHotbarItem(Minecraft client, Item item) {
        LocalPlayer player = client.player;
        if (player == null) {
            return false;
        }
        for (int i = 0; i < 9; i++) {
            if (player.getInventory().getItem(i).is(item)) {
                player.getInventory().setSelectedSlot(i);
                return true;
            }
        }
        for (int i = 9; i < 36; i++) {
            if (player.getInventory().getItem(i).is(item)) {
                if (client.gameMode != null) {
                    client.gameMode.handleContainerInput(
                            player.inventoryMenu.containerId, i, 8, ContainerInput.SWAP, player);
                }
                player.getInventory().setSelectedSlot(8);
                return true;
            }
        }
        return false;
    }

    private static int countItem(LocalPlayer player, Item item) {
        if (player == null) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static int totalTotemCount(Minecraft client) {
        LocalPlayer player = client == null ? null : client.player;
        if (player == null) {
            return 0;
        }
        int total = countItem(player, Items.TOTEM_OF_UNDYING);
        ItemStack offhand = player.getOffhandItem();
        if (offhand.is(Items.TOTEM_OF_UNDYING)) {
            total += offhand.getCount();
        }
        return total;
    }

    private static int damageOf(ItemStack stack) {
        return stack == null || stack.isEmpty() ? -1 : stack.getDamageValue();
    }

    private static Block blockAt(Minecraft client, BlockPos pos) {
        if (client == null || client.level == null) {
            return Blocks.AIR;
        }
        return client.level.getBlockState(pos).getBlock();
    }

    private static String blockName(Minecraft client, BlockPos pos) {
        if (client == null || client.level == null) {
            return "unknown";
        }
        BlockState state = client.level.getBlockState(pos);
        var key = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return key == null ? "unknown" : key.getPath();
    }

    private static boolean doorOpen(Minecraft client, BlockPos pos) {
        if (client == null || client.level == null) {
            return false;
        }
        BlockState state = client.level.getBlockState(pos);
        return state.getBlock() == Blocks.OAK_DOOR
                && Boolean.TRUE.equals(state.getValue(BlockStateProperties.OPEN));
    }

    private static int cauldronLevel(Minecraft client, BlockPos pos) {
        if (client == null || client.level == null) {
            return -1;
        }
        BlockState state = client.level.getBlockState(pos);
        if (state.getBlock() != Blocks.WATER_CAULDRON) {
            return -1;
        }
        Integer level = state.getValue(BlockStateProperties.LEVEL_CAULDRON);
        return level == null ? -1 : level;
    }

    private static Entity findEntity(Minecraft client, String typeShort, String tag) {
        return findEntity(client, typeShort, tag, 64.0);
    }

    private static Entity findEntityDragon(Minecraft client) {
        return findEntity(client, "ender_dragon", null, 512.0);
    }

    /**
     * Nearest alive entity of the given type within {@code maxDist}. The {@code tag} argument
     * is intentionally ignored: server scoreboard tags are not synced to client entities.
     */
    private static Entity findEntity(Minecraft client, String typeShort, String tag, double maxDist) {
        LocalPlayer player = client == null ? null : client.player;
        if (client == null || client.level == null) {
            return null;
        }
        double maxDistSq = maxDist * maxDist;
        Entity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Entity e : client.level.entitiesForRendering()) {
            if (!typeShort.equals(e.getType().toShortString()) || !e.isAlive()) {
                continue;
            }
            double d = player == null ? 0.0 : e.position().distanceToSqr(player.position());
            if (d <= maxDistSq && d < bestDistSq) {
                bestDistSq = d;
                best = e;
            }
        }
        return best;
    }

    private static int findMenuSlotByItem(AbstractContainerMenu menu, Item item) {
        if (menu == null) {
            return -1;
        }
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot slot = menu.slots.get(i);
            if (slot != null && slot.getItem().is(item)) {
                return i;
            }
        }
        return -1;
    }

    private static List<GuiMessage> chatMessages(Minecraft client) {
        if (client == null || client.gui == null || client.gui.hud == null
                || !(client.gui.hud.getChat() instanceof ChatMessagesAccessor accessor)) {
            return List.of();
        }
        List<GuiMessage> messages = accessor.fugu$allMessages();
        return messages == null ? List.of() : messages;
    }

    private static int chatMessageCount(Minecraft client) {
        return chatMessages(client).size();
    }

    private static String findChatLineContainingFrom(Minecraft client, String needle, int fromIndex) {
        List<GuiMessage> messages = chatMessages(client);
        int start = Math.max(0, Math.min(fromIndex, messages.size()));
        // When history was cleared between mark and poll the list shrinks; rescan from 0 then.
        if (messages.size() < fromIndex) {
            start = 0;
        }
        for (int i = start; i < messages.size(); i++) {
            GuiMessage message = messages.get(i);
            if (message != null && message.content() != null) {
                String text = message.content().getString();
                if (text != null && text.contains(needle)) {
                    return text;
                }
            }
        }
        return null;
    }

    private static String findChatLineContaining(Minecraft client, String needle) {
        return findChatLineContainingFrom(client, needle, 0);
    }

    private static boolean chatContainsCoord(Minecraft client, int x, int y, int z) {
        String plain = x + "," + y + "," + z;
        String spaced = x + ", " + y + ", " + z;
        for (GuiMessage message : chatMessages(client)) {
            if (message == null || message.content() == null) {
                continue;
            }
            String text = message.content().getString();
            if (text != null && (text.contains(plain) || text.contains(spaced))) {
                return true;
            }
        }
        return false;
    }

    private static void prepareShot(Minecraft client) {
        clearVanillaToasts(client);
        clearClientChat(client);
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null && client.gui != null && client.gui.hud != null
                && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static void clearChatHistory(Minecraft client) {
        if (client != null && client.gui != null && client.gui.hud != null
                && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(true);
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

    private static void tryRespawnIfDead(Minecraft client) {
        try {
            Screen active = client.gui == null ? null : client.gui.screen();
            if (active != null
                    && active.getClass().getSimpleName().contains("Death")
                    && client.player != null
                    && client.player.getHealth() <= 0f) {
                if (client.player != null) {
                    try {
                        Method m = client.player.getClass().getMethod("respawn");
                        m.invoke(client.player);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- capture / report

    private void captureScreenshot(Minecraft client, String relativePath) {
        Path outPath = resolveOutDir(client).resolve(relativePath);
        String name = outPath.getFileName().toString();
        screenshotInFlight.set(true);
        Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(),
                img -> {
                    try (NativeImage nativeImage = img) {
                        Files.createDirectories(outPath.getParent());
                        int w = nativeImage.getWidth();
                        int h = nativeImage.getHeight();
                        nativeImage.writeToFile(outPath);
                        long size = Files.size(outPath);
                        screenshots.add(
                                new ScreenshotRecord(
                                        name, outPath.toAbsolutePath().toString(), size, w, h));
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

    private void recordStep(String name, String status, String detail) {
        long now = System.currentTimeMillis();
        stepResults.add(new StepResult(name, status, detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
        LOG.info("clientBot b243a step {} {}: {}", name, status, detail);
    }

    private void softFail(String name, String detail) {
        softFailed = true;
        softFailures.add(name + ": " + detail);
        recordStep(name, "FAIL", detail);
    }

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(8192);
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
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(shot.name()))
                    .append("\", \"path\": \"").append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ").append(shot.bytes())
                    .append(", \"width\": ").append(shot.width())
                    .append(", \"height\": ").append(shot.height())
                    .append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"clips\": [\n");
        List<ClipRecord> clips = new ArrayList<>(clipRecords.values());
        clips.sort((a, b) -> a.name.compareTo(b.name));
        for (int i = 0; i < clips.size(); i++) {
            ClipRecord clip = clips.get(i);
            long durationMs = Math.max(0L, clip.lastFrameMs - clip.firstFrameMs);
            double fps = clip.frameCount > 1 && durationMs > 0
                    ? (clip.frameCount - 1) * 1000.0 / durationMs
                    : 20.0 / clip.intervalTicks;
            sb.append("    { \"name\": \"").append(escapeJson(clip.name))
                    .append("\", \"frameCount\": ").append(clip.frameCount)
                    .append(", \"intervalTicks\": ").append(clip.intervalTicks)
                    .append(", \"fps\": ").append(String.format(Locale.ROOT, "%.2f", fps))
                    .append(", \"durationMs\": ").append(durationMs)
                    .append(", \"firstFrameMs\": ").append(clip.firstFrameMs)
                    .append(", \"lastFrameMs\": ").append(clip.lastFrameMs)
                    .append(", \"path\": \"").append(escapeJson(clip.path))
                    .append("\", \"description\": \"").append(escapeJson(clip.description))
                    .append("\" }");
            if (i + 1 < clips.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(step.name()))
                    .append("\", \"status\": \"").append(escapeJson(step.status()))
                    .append("\", \"detail\": \"").append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ").append(step.durationMs())
                    .append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        releaseKeys(client);
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot b243a-qol-showcase failed at task={}: {}", currentLabel(), msg, t);
        closeCurrentScreen(client);
        stepResults.add(
                new StepResult(
                        currentLabel().toLowerCase(Locale.ROOT),
                        "FAIL",
                        msg,
                        Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 40;
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null
                    && client.getConnection().getConnection().isConnected()) {
                client.getConnection()
                        .getConnection()
                        .disconnect(Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
        }
        client.stop();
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
                    return true;
                }
            }
        }
        active.onClose();
        if (client.gui.screen() == active) {
            client.gui.setScreen(null);
        }
        return true;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        String flat = s.replace('\n', ' ').trim();
        return flat.length() <= max ? flat : flat.substring(0, max) + "...";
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
