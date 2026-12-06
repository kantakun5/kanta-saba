package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.alchemy.AlchemyClientState;
import dev.fugu.companion.client.alchemy.AlchemySnapshot;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.fabric.client.alchemy.AlchemyNetworking;
import dev.fugu.companion.fabric.client.alchemy.FuguAlchemyScreen;
import java.io.IOException;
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
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated real-client OpenGL scenario for B-187 Alchemy Companion UI &amp; Forbidden Cauldron.
 * Exercises live {@code FAL1}/{@code FAK1} packets, multi-potion discovery, cursor-cleared grids,
 * physical cauldron insertion via {@code useItemOn}, angled cauldron framing, and separated decoy +
 * rainbow trail world shots.
 */
public final class AlchemyUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final String[] DISCOVER_BREWS = {
        "magnet", "moon_leap", "dash_wind", "titan_reach"
    };

    private enum Phase {
        JOIN_AND_PREPARE,
        SEED_WORLD_AND_INSERT,
        DRINK_RAINBOW_START,
        DRINK_RAINBOW_WAIT,
        OPEN_ALCHEMY_WAIT,
        DISCOVER_BATCH_STEP,
        DISCOVER_BATCH_WAIT,
        DEX_PREP_CURSOR,
        DEX_SHOT,
        VANILLA_WAIT,
        VANILLA_SHOT,
        ACTIVE_WAIT,
        ACTIVE_SHOT,
        CAULDRON_WAIT,
        CAULDRON_SHOT,
        WORLD_CAULDRON_WAIT,
        WORLD_CAULDRON_SHOT,
        DRINK_DECOY_START,
        DRINK_DECOY_WAIT,
        WORLD_EFFECTS_WALK,
        WORLD_EFFECTS_SHOT,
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
    private int seedIndex;
    private int discoverIndex;
    private boolean finished;
    private boolean lifeModeSent;
    private int failFlushTicks = -1;
    private BlockPos cauldronPos;
    private int activeDrinkSlot = -1;
    private long tabSwitchSentSeq;
    private int fuguEntriesObserved;
    private int vanillaEntriesObserved;
    private int activeEffectsObserved;
    private int cauldronIngredientsObserved;
    private int worldDisplaysObserved;
    private int discoveredObserved;

    public AlchemyUiBotScenario(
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
                throw new IllegalStateException(
                        "Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            clearVanillaToasts(client);
            if (!"alchemy-ui".equals(scenario)) {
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
            case SEED_WORLD_AND_INSERT -> tickSeedWorldAndInsert(client);
            case DRINK_RAINBOW_START -> tickDrinkRainbowStart(client);
            case DRINK_RAINBOW_WAIT -> tickDrinkRainbowWait(client);
            case OPEN_ALCHEMY_WAIT -> tickOpenAlchemyWait(client);
            case DISCOVER_BATCH_STEP -> tickDiscoverBatchStep(client);
            case DISCOVER_BATCH_WAIT -> tickDiscoverBatchWait(client);
            case DEX_PREP_CURSOR -> tickDexPrepCursor(client);
            case DEX_SHOT -> tickDexShot(client, now);
            case VANILLA_WAIT -> tickVanillaWait(client);
            case VANILLA_SHOT -> tickVanillaShot(client, now);
            case ACTIVE_WAIT -> tickActiveWait(client);
            case ACTIVE_SHOT -> tickActiveShot(client, now);
            case CAULDRON_WAIT -> tickCauldronWait(client);
            case CAULDRON_SHOT -> tickCauldronShot(client, now);
            case WORLD_CAULDRON_WAIT -> tickWorldCauldronWait(client);
            case WORLD_CAULDRON_SHOT -> tickWorldCauldronShot(client, now);
            case DRINK_DECOY_START -> tickDrinkDecoyStart(client);
            case DRINK_DECOY_WAIT -> tickDrinkDecoyWait(client);
            case WORLD_EFFECTS_WALK -> tickWorldEffectsWalk(client);
            case WORLD_EFFECTS_SHOT -> tickWorldEffectsShot(client, now);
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
        if (CombatHudState.get().snapshot().isEmpty() && subTicks < 35) {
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
                throw new IllegalStateException("Failed to ensure LIFE mode");
            }
            return;
        }

        double distSq =
                (player.getX() - ARENA_X) * (player.getX() - ARENA_X)
                        + (player.getZ() - ARENA_Z) * (player.getZ() - ARENA_Z);
        boolean atArena = distSq < 64.0;
        boolean rconKitReady = atArena && player.getInventory().getItem(0).is(Items.DIAMOND_SWORD);
        if (!rconKitReady && subTicks < 80) {
            subTicks++;
            return;
        }

        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "clear " + user);
        sendCommand(client, "fugupotion clear " + user);
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 0 22");
        cauldronPos = new BlockPos(10000, 150, 10002);
        clearVanillaToasts(client);
        clearClientChat(client);
        seedIndex = 0;
        subTicks = 0;
        tickWait = 12;
        phase = Phase.SEED_WORLD_AND_INSERT;
    }

    private void tickSeedWorldAndInsert(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        switch (seedIndex) {
            case 0 -> {
                sendCommand(client, "setblock 10000 149 10002 minecraft:magma_block");
                sendCommand(client, "setblock 10000 150 10002 minecraft:water_cauldron[level=3]");
                sendCommand(client, "setblock 10000 151 10002 minecraft:air");
                sendCommand(client, "give " + user + " minecraft:redstone_block 1");
                sendCommand(client, "give " + user + " minecraft:iron_ingot 1");
                tickWait = 10;
            }
            case 1 -> {
                int slot = findHotbarItemSlot(player, Items.REDSTONE_BLOCK);
                if (slot < 0) {
                    throw new IllegalStateException("redstone_block missing from hotbar before cauldron insert");
                }
                player.getInventory().setSelectedSlot(slot);
                BlockHitResult hit =
                        new BlockHitResult(
                                Vec3.atCenterOf(cauldronPos).add(0.0, 0.35, 0.0),
                                Direction.UP,
                                cauldronPos,
                                false);
                client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
                tickWait = 6;
            }
            case 2 -> {
                int slot = findHotbarItemSlot(player, Items.IRON_INGOT);
                if (slot < 0) {
                    throw new IllegalStateException("iron_ingot missing from hotbar before cauldron insert");
                }
                player.getInventory().setSelectedSlot(slot);
                BlockHitResult hit =
                        new BlockHitResult(
                                Vec3.atCenterOf(cauldronPos).add(0.0, 0.35, 0.0),
                                Direction.UP,
                                cauldronPos,
                                false);
                client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
                tickWait = 8;
            }
            default -> {
                int displays = countCauldronDisplays(client);
                if (displays < 2) {
                    throw new IllegalStateException(
                            "Physical cauldron displays did not spawn after useItemOn (found=" + displays + ")");
                }
                worldDisplaysObserved = displays;
                sendCommand(client, "clear " + user);
                sendCommand(client, "tp " + user + " 10000.5 150 10000.5 180 -45");
                sendCommand(client, "fugupotion give " + user + " rainbow_aura 1");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.DRINK_RAINBOW_START;
                return;
            }
        }
        seedIndex++;
    }

    private void tickDrinkRainbowStart(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        int slot = findHotbarItemSlot(player, Items.POTION);
        if (slot < 0) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("rainbow_aura potion not received in hotbar");
            }
            return;
        }
        activeDrinkSlot = slot;
        player.getInventory().setSelectedSlot(slot);
        client.options.keyUse.setDown(true);
        subTicks = 0;
        tickWait = 0;
        phase = Phase.DRINK_RAINBOW_WAIT;
    }

    private void tickDrinkRainbowWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        subTicks++;
        boolean stillPotion = player.getInventory().getItem(activeDrinkSlot).is(Items.POTION);
        if (stillPotion) {
            if (subTicks > 70) {
                client.options.keyUse.setDown(false);
                throw new IllegalStateException("rainbow_aura potion was not consumed");
            }
            return;
        }
        client.options.keyUse.setDown(false);
        sendCommand(client, "clear " + user);
        sendCommand(client, "give " + user + " minecraft:glass_bottle 16");
        sendCommand(client, "give " + user + " minecraft:redstone_block 2");
        sendCommand(client, "give " + user + " minecraft:iron_ingot 2");
        sendCommand(client, "give " + user + " minecraft:rabbit_foot 2");
        sendCommand(client, "give " + user + " minecraft:slime_ball 2");
        sendCommand(client, "give " + user + " minecraft:breeze_rod 2");
        sendCommand(client, "give " + user + " minecraft:sugar 4");
        sendCommand(client, "give " + user + " minecraft:copper_block 2");
        sendCommand(client, "give " + user + " minecraft:spyglass 2");
        sendCommand(client, "give " + user + " minecraft:nether_wart 4");
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 0 20");
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "alchemy");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.OPEN_ALCHEMY_WAIT;
    }

    private void tickOpenAlchemyWait(Minecraft client) {
        Screen active = client.gui.screen();
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        if (!(active instanceof FuguAlchemyScreen) || snap == null || !snap.open()) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "alchemy");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "FuguAlchemyScreen did not open (screen="
                                + (active == null ? "null" : active.getClass().getSimpleName())
                                + ")");
            }
            return;
        }
        fuguEntriesObserved = snap.fuguEntries().size();
        vanillaEntriesObserved = snap.vanillaEntries().size();
        activeEffectsObserved = snap.activeEffects().size();
        if (activeEffectsObserved < 1) {
            throw new IllegalStateException("Expected >=1 active Fugu effect after drinking rainbow_aura");
        }
        discoverIndex = 0;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.DISCOVER_BATCH_STEP;
    }

    private void tickDiscoverBatchStep(Minecraft client) {
        requireAlchemyScreen(client);
        if (discoverIndex < DISCOVER_BREWS.length) {
            String id = DISCOVER_BREWS[discoverIndex++];
            AlchemyNetworking.brewFugu(id);
            // Space >= 500ms apart to respect server 350ms action rate-limit
            tickWait = 10;
            return;
        }
        // Re-select magnet so left dock shows its full wrapped description & colored stage
        AlchemyClientState.get().setLocalSelectedFuguId("magnet");
        AlchemyNetworking.select("magnet");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.DISCOVER_BATCH_WAIT;
    }

    private void tickDiscoverBatchWait(Minecraft client) {
        requireAlchemyScreen(client);
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        if (snap == null || snap.discoveredCount() < DISCOVER_BREWS.length) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "Expected discoveredCount >= "
                                + DISCOVER_BREWS.length
                                + ", actual="
                                + (snap == null ? -1 : snap.discoveredCount()));
            }
            return;
        }
        discoveredObserved = snap.discoveredCount();
        subTicks = 0;
        tickWait = 2;
        phase = Phase.DEX_PREP_CURSOR;
    }

    private void tickDexPrepCursor(Minecraft client) {
        requireAlchemyScreen(client);
        moveCursorToCorner(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.DEX_SHOT;
    }

    private void tickDexShot(Minecraft client, long now) {
        FuguAlchemyScreen screen = requireAlchemyScreen(client);
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "01-dex.png");
        recordPass(
                "alchemy_dex",
                "fuguEntries=" + fuguEntriesObserved + " discovered=" + discoveredObserved,
                now);
        tabSwitchSentSeq = snap.seq();
        screen.selectTabForTest(AlchemySnapshot.TAB_VANILLA);
        moveCursorToCorner(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.VANILLA_WAIT;
    }

    private void tickVanillaWait(Minecraft client) {
        requireAlchemyScreen(client);
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        if (snap == null || snap.seq() <= tabSwitchSentSeq || !AlchemySnapshot.TAB_VANILLA.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                AlchemyNetworking.switchTab(AlchemySnapshot.TAB_VANILLA);
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Alchemy VANILLA tab S2C ack did not arrive");
            }
            return;
        }
        moveCursorToCorner(client);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.VANILLA_SHOT;
    }

    private void tickVanillaShot(Minecraft client, long now) {
        FuguAlchemyScreen screen = requireAlchemyScreen(client);
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "02-vanilla.png");
        recordPass("alchemy_vanilla", "vanillaEntries=" + vanillaEntriesObserved, now);
        tabSwitchSentSeq = snap.seq();
        screen.selectTabForTest(AlchemySnapshot.TAB_ACTIVE);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.ACTIVE_WAIT;
    }

    private void tickActiveWait(Minecraft client) {
        requireAlchemyScreen(client);
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        if (snap == null || snap.seq() <= tabSwitchSentSeq || !AlchemySnapshot.TAB_ACTIVE.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                AlchemyNetworking.switchTab(AlchemySnapshot.TAB_ACTIVE);
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Alchemy ACTIVE tab S2C ack did not arrive");
            }
            return;
        }
        activeEffectsObserved = snap.activeEffects().size();
        if (activeEffectsObserved < 1) {
            throw new IllegalStateException("Expected activeEffects >= 1 on ACTIVE tab");
        }
        moveCursorToCorner(client);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.ACTIVE_SHOT;
    }

    private void tickActiveShot(Minecraft client, long now) {
        FuguAlchemyScreen screen = requireAlchemyScreen(client);
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "03-active.png");
        recordPass("alchemy_active", "activeEffects=" + activeEffectsObserved, now);
        tabSwitchSentSeq = snap.seq();
        screen.selectTabForTest(AlchemySnapshot.TAB_CAULDRON);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CAULDRON_WAIT;
    }

    private void tickCauldronWait(Minecraft client) {
        requireAlchemyScreen(client);
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        if (snap == null || snap.seq() <= tabSwitchSentSeq || !AlchemySnapshot.TAB_CAULDRON.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                AlchemyNetworking.switchTab(AlchemySnapshot.TAB_CAULDRON);
            }
            if (subTicks > 60) {
                throw new IllegalStateException("Alchemy CAULDRON tab S2C ack did not arrive");
            }
            return;
        }
        if (!snap.hasNearbyCauldron() || snap.cauldronIngredients().size() < 2) {
            throw new IllegalStateException(
                    "Cauldron tab missing nearby cauldron or ingredients (hasNearby="
                            + snap.hasNearbyCauldron()
                            + ", ingredients="
                            + snap.cauldronIngredients().size()
                            + ")");
        }
        cauldronIngredientsObserved = snap.cauldronIngredients().size();
        moveCursorToCorner(client);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.CAULDRON_SHOT;
    }

    private void tickCauldronShot(Minecraft client, long now) {
        requireAlchemyScreen(client);
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "04-cauldron.png");
        recordPass(
                "alchemy_cauldron",
                "hasNearby=" + snap.hasNearbyCauldron() + " ing=" + cauldronIngredientsObserved,
                now);
        closeCurrentScreen(client);
        // P0-2 / P1-5: Angled framing at ~2.82m distance, pitch 18 deg so MAGMA_BLOCK + Cauldron + ItemDisplays + particles + full 4-line TextDisplay fit without HUD overlap
        sendCommand(client, "tp " + user + " 9999.7 150 9999.8 -16 18");
        if (client.player != null) {
            int emptySlot = findEmptyHotbarSlot(client.player);
            if (emptySlot >= 0) {
                client.player.getInventory().setSelectedSlot(emptySlot);
            }
        }
        subTicks = 0;
        tickWait = 16;
        phase = Phase.WORLD_CAULDRON_WAIT;
    }

    private void tickWorldCauldronWait(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException("Screen failed to stay closed before world cauldron shot");
            }
            return;
        }
        int displays = countCauldronDisplays(client);
        if (displays < 2) {
            throw new IllegalStateException("Expected >=2 cauldron Display entities in world, found=" + displays);
        }
        worldDisplaysObserved = displays;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WORLD_CAULDRON_SHOT;
    }

    private void tickWorldCauldronShot(Minecraft client, long now) {
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "05-world-cauldron.png");
        recordPass("world_cauldron", "displays=" + worldDisplaysObserved, now);
        // P0-2: Look away & up from cauldron before drinking decoy_clone
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 180 -45");
        sendCommand(client, "clear " + user);
        sendCommand(client, "fugupotion give " + user + " decoy_clone 1");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.DRINK_DECOY_START;
    }

    private void tickDrinkDecoyStart(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        int slot = findHotbarItemSlot(player, Items.POTION);
        if (slot < 0) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("decoy_clone potion not received in hotbar");
            }
            return;
        }
        activeDrinkSlot = slot;
        player.getInventory().setSelectedSlot(slot);
        client.options.keyUse.setDown(true);
        subTicks = 0;
        tickWait = 0;
        phase = Phase.DRINK_DECOY_WAIT;
    }

    private void tickDrinkDecoyWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        subTicks++;
        boolean stillPotion = player.getInventory().getItem(activeDrinkSlot).is(Items.POTION);
        if (stillPotion) {
            if (subTicks > 70) {
                client.options.keyUse.setDown(false);
                throw new IllegalStateException("decoy_clone potion was not consumed");
            }
            return;
        }
        client.options.keyUse.setDown(false);
        // P1-7 / P1-8: Move 4.5m West & face East-North-East (-84, 14) away from cauldron hologram, then walk forward in 3rd-person to leave a fresh 7-color rainbow trail
        client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        sendCommand(client, "tp " + user + " 9995.8 150 9999.2 -84 14");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.WORLD_EFFECTS_WALK;
    }

    private void tickWorldEffectsWalk(Minecraft client) {
        if (subTicks == 0) {
            client.options.keyUp.setDown(true);
        }
        subTicks++;
        if (subTicks < 14) {
            return;
        }
        client.options.keyUp.setDown(false);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.WORLD_EFFECTS_SHOT;
    }

    private void tickWorldEffectsShot(Minecraft client, long now) {
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "06-world-effects.png");
        recordPass("world_effects", "rainbow aura trail + decoy clone separated", now);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        client.options.keyUse.setDown(false);
        client.options.keyUp.setDown(false);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        closeCurrentScreen(client);
        sendCommand(client, "fugupotion clear " + user);
        sendCommand(client, "setblock 10000 150 10002 minecraft:air");
        sendCommand(client, "setblock 10000 149 10002 minecraft:grass_block");
        sendCommand(client, "clear " + user);
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass(
                "cleanup",
                "fugu="
                        + fuguEntriesObserved
                        + " discovered="
                        + discoveredObserved
                        + " vanilla="
                        + vanillaEntriesObserved
                        + " cauldronIng="
                        + cauldronIngredientsObserved
                        + " displays="
                        + worldDisplaysObserved,
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private static void moveCursorToCorner(Minecraft client) {
        if (client != null && client.getWindow() != null) {
            GLFW.glfwSetCursorPos(client.getWindow().handle(), 4.0, 4.0);
        }
    }

    private static int findHotbarItemSlot(LocalPlayer player, Item item) {
        for (int i = 0; i < 9; i++) {
            if (player.getInventory().getItem(i).is(item)) {
                return i;
            }
        }
        return -1;
    }

    private static int findEmptyHotbarSlot(LocalPlayer player) {
        for (int i = 8; i >= 0; i--) {
            if (player.getInventory().getItem(i).isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    private int countCauldronDisplays(Minecraft client) {
        if (client.level == null || cauldronPos == null) {
            return 0;
        }
        Vec3 center = Vec3.atCenterOf(cauldronPos);
        int count = 0;
        for (Entity e : client.level.entitiesForRendering()) {
            if (e instanceof Display && e.position().distanceToSqr(center) <= 16.0) {
                count++;
            }
        }
        return count;
    }

    private FuguAlchemyScreen requireAlchemyScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguAlchemyScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguAlchemyScreen at phase="
                        + phase
                        + ", actual="
                        + (client.gui.screen() == null
                                ? "null"
                                : client.gui.screen().getClass().getSimpleName()));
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
        client.options.keyUse.setDown(false);
        client.options.keyUp.setDown(false);
        long now = System.currentTimeMillis();
        String msg =
                t.getClass().getSimpleName()
                        + ": "
                        + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot alchemy-ui failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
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

    private void recordPass(String name, String detail, long now) {
        stepResults.add(
                new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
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
        sb.append("    \"fuguEntriesObserved\": ").append(fuguEntriesObserved).append(",\n");
        sb.append("    \"discoveredObserved\": ").append(discoveredObserved).append(",\n");
        sb.append("    \"vanillaEntriesObserved\": ").append(vanillaEntriesObserved).append(",\n");
        sb.append("    \"activeEffectsObserved\": ").append(activeEffectsObserved).append(",\n");
        sb.append("    \"cauldronIngredientsObserved\": ").append(cauldronIngredientsObserved).append(",\n");
        sb.append("    \"worldDisplaysObserved\": ").append(worldDisplaysObserved).append("\n");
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
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
