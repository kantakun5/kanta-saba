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
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated real-client OpenGL scenario for B-199 2x2 Dedicated 3D Forbidden Alchemy Furnace
 * ({@code FuguPotions3D.zip}) &amp; {@link FuguAlchemyScreen}.
 * Exercises resource-pack acceptance, physical 2x2 furnace placement via {@code /fugupotion givecauldron},
 * dynamic liquid tinting, 3D floating ingredients + 4-line shrunk hologram, 3D rotating ladle stir,
 * all 4 Companion UI tabs, and clean Shift+Left removal.
 */
public final class AlchemyUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 210_000L;
    private static final int EXPECTED_SCREENSHOTS = 7;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final BlockPos FURNACE_ORIGIN = new BlockPos(10000, 150, 10001);
    private static final BlockPos FURNACE_SUPPORT_POS = new BlockPos(10000, 149, 10001);
    private static final Vec3 FURNACE_CENTER = new Vec3(10001.0, 150.0, 10002.0);
    private static final BlockPos[] FURNACE_FOOTPRINT = {
        new BlockPos(10000, 150, 10001),
        new BlockPos(10001, 150, 10001),
        new BlockPos(10000, 150, 10002),
        new BlockPos(10001, 150, 10002),
    };
    private static final String[] DISCOVER_BREWS = {
        "magnet", "moon_leap", "dash_wind", "titan_reach"
    };

    private enum Phase {
        JOIN_AND_PREPARE,
        PLACE_FURNACE_SEND,
        PLACE_FURNACE_WAIT,
        SEED_WORLD_AND_INSERT,
        DRINK_RAINBOW_START,
        DRINK_RAINBOW_WAIT,
        OPEN_ALCHEMY_WAIT,
        ENSURE_MINIGAME_ON,
        DISCOVER_BATCH_STEP,
        DISCOVER_BATCH_WAIT,
        DEX_PREP_CURSOR,
        DEX_SHOT,
        BOSS_DEX_PREP,
        BOSS_DEX_SHOT,
        VANILLA_WAIT,
        VANILLA_SHOT,
        ACTIVE_WAIT,
        ACTIVE_SHOT,
        CAULDRON_WAIT,
        CAULDRON_SHOT,
        WORLD_FURNACE_WAIT,
        WORLD_FURNACE_SHOT,
        WORLD_FURNACE_STIR_START,
        WORLD_FURNACE_STIR_WAIT,
        WORLD_FURNACE_STIR_CLEAR_CHAT,
        WORLD_FURNACE_STIR_SHOT,
        DRINK_RAINBOW_FOR_EFFECTS_START,
        DRINK_RAINBOW_FOR_EFFECTS_WAIT,
        DRINK_DECOY_START,
        DRINK_DECOY_WAIT,
        WORLD_EFFECTS_WALK,
        WORLD_EFFECTS_CLEAR_CHAT,
        WORLD_EFFECTS_SHOT,
        CLEANUP,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    private record FurnaceEntityCounts(int itemDisplays, int textDisplays, int interactions) {
        int totalDisplays() {
            return itemDisplays + textDisplays;
        }

        int totalAll() {
            return itemDisplays + textDisplays + interactions;
        }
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

    private Phase phase = Phase.JOIN_AND_PREPARE;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private int packWaitTicks;
    private boolean packAccepted;
    private boolean packLoaded;
    private int seedIndex;
    private int discoverIndex;
    private int cleanupStep;
    private boolean finished;
    private boolean lifeModeSent;
    private boolean furnacePlaced;
    private int failFlushTicks = -1;
    private int activeDrinkSlot = -1;
    private long tabSwitchSentSeq;
    private int fuguEntriesObserved;
    private int vanillaEntriesObserved;
    private int activeEffectsObserved;
    private int cauldronIngredientsObserved;
    private int baseFurnaceItemDisplays;
    private int worldDisplaysObserved;
    private int stirItemDisplaysObserved;
    private int discoveredObserved;
    private boolean bossDexEvidence;
    private int bossDexPlannedShots;
    private int bossDexShotIndex;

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
            if (acceptPackConfirmIfOpen(client)) {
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
            case PLACE_FURNACE_SEND -> tickPlaceFurnaceSend(client);
            case PLACE_FURNACE_WAIT -> tickPlaceFurnaceWait(client, now);
            case SEED_WORLD_AND_INSERT -> tickSeedWorldAndInsert(client, now);
            case DRINK_RAINBOW_START -> startPotionDrink(client, "rainbow_aura", Phase.DRINK_RAINBOW_WAIT);
            case DRINK_RAINBOW_WAIT -> tickDrinkRainbowWait(client);
            case OPEN_ALCHEMY_WAIT -> tickOpenAlchemyWait(client);
            case ENSURE_MINIGAME_ON -> tickEnsureMinigameOn();
            case DISCOVER_BATCH_STEP -> tickDiscoverBatchStep(client);
            case DISCOVER_BATCH_WAIT -> tickDiscoverBatchWait(client);
            case DEX_PREP_CURSOR -> tickDexPrepCursor(client);
            case DEX_SHOT -> tickDexShot(client, now);
            case BOSS_DEX_PREP -> tickBossDexPrep(client);
            case BOSS_DEX_SHOT -> tickBossDexShot(client, now);
            case VANILLA_WAIT -> tickVanillaWait(client);
            case VANILLA_SHOT -> tickVanillaShot(client, now);
            case ACTIVE_WAIT -> tickActiveWait(client);
            case ACTIVE_SHOT -> tickActiveShot(client, now);
            case CAULDRON_WAIT -> tickCauldronWait(client);
            case CAULDRON_SHOT -> tickCauldronShot(client, now);
            case WORLD_FURNACE_WAIT -> tickWorldFurnaceWait(client);
            case WORLD_FURNACE_SHOT -> tickWorldFurnaceShot(client, now);
            case WORLD_FURNACE_STIR_START -> tickWorldFurnaceStirStart(client);
            case WORLD_FURNACE_STIR_WAIT -> tickWorldFurnaceStirWait(client);
            case WORLD_FURNACE_STIR_CLEAR_CHAT -> tickWorldFurnaceStirClearChat(client);
            case WORLD_FURNACE_STIR_SHOT -> tickWorldFurnaceStirShot(client, now);
            case DRINK_RAINBOW_FOR_EFFECTS_START ->
                    startPotionDrink(client, "rainbow_aura", Phase.DRINK_RAINBOW_FOR_EFFECTS_WAIT);
            case DRINK_RAINBOW_FOR_EFFECTS_WAIT -> tickDrinkRainbowForEffectsWait(client);
            case DRINK_DECOY_START -> startPotionDrink(client, "decoy_clone", Phase.DRINK_DECOY_WAIT);
            case DRINK_DECOY_WAIT -> tickDrinkDecoyWait(client);
            case WORLD_EFFECTS_WALK -> tickWorldEffectsWalk(client);
            case WORLD_EFFECTS_CLEAR_CHAT -> tickWorldEffectsClearChat(client);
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
        if (!isPotionResourcePackLoaded(client) || client.gui.overlay() != null) {
            packWaitTicks++;
            if (packWaitTicks % 100 == 0) {
                LOG.info(
                        "Waiting for FuguPotions3D.zip resource reload (ticks={}, packAccepted={})",
                        packWaitTicks,
                        packAccepted);
            }
            if (packWaitTicks > 1400) {
                throw new IllegalStateException(
                        "FuguPotions3D.zip resource pack did not load within 1400 ticks (missing fugu_potions:items/alchemy_furnace_body.json or overlay active, packAccepted="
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
            LOG.info("FuguPotions3D.zip resource pack loaded in {} ticks", packWaitTicks);
        }

        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "clear " + user);
        sendCommand(client, "fugupotion clear " + user);
        sendCommand(client, "fill 10000 149 10001 10001 149 10002 minecraft:stone");
        sendCommand(client, "fill 10000 150 10001 10001 152 10002 minecraft:air");
        sendCommand(client, "tp " + user + " 10000.5 150 10004.5 180 35");
        sendCommand(client, "fugupotion givecauldron " + user + " 1");
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 12;
        phase = Phase.PLACE_FURNACE_SEND;
    }

    private void tickPlaceFurnaceSend(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        int slot = findHotbarItemSlot(player, Items.CAULDRON);
        if (slot < 0) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("2x2 alchemy furnace item not received after /fugupotion givecauldron");
            }
            return;
        }
        player.getInventory().setSelectedSlot(slot);
        client.gameMode.useItemOn(
                player,
                InteractionHand.MAIN_HAND,
                new BlockHitResult(
                        new Vec3(10000.5, 150.0, 10001.5),
                        Direction.UP,
                        FURNACE_SUPPORT_POS,
                        false));
        subTicks = 0;
        tickWait = 6;
        phase = Phase.PLACE_FURNACE_WAIT;
    }

    private void tickPlaceFurnaceWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null) {
            return;
        }
        int remaining = findHotbarItemSlot(player, Items.CAULDRON);
        FurnaceEntityCounts counts = countFurnaceEntities(client);
        boolean barrierPlaced = client.level.getBlockState(FURNACE_ORIGIN).is(Blocks.BARRIER);
        if (remaining >= 0 || !barrierPlaced || counts.itemDisplays() < 3 || counts.interactions() < 1) {
            subTicks++;
            if (subTicks == 40 && remaining >= 0 && client.gameMode != null) {
                player.getInventory().setSelectedSlot(remaining);
                client.gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(
                                new Vec3(10000.5, 150.0, 10001.5),
                                Direction.UP,
                                FURNACE_SUPPORT_POS,
                                false));
            }
            if (subTicks > 120) {
                throw new IllegalStateException(
                        "2x2 3D alchemy furnace placement failed (itemSlot="
                                + remaining
                                + ", barrier="
                                + barrierPlaced
                                + ", itemDisplays="
                                + counts.itemDisplays()
                                + ", interactions="
                                + counts.interactions()
                                + ")");
            }
            return;
        }
        furnacePlaced = true;
        baseFurnaceItemDisplays = counts.itemDisplays();
        recordPass(
                "place_3d_furnace",
                "packAccepted=" + packAccepted + " itemDisplays=" + counts.itemDisplays() + " interactions=" + counts.interactions(),
                now);
        sendCommand(client, "tp " + user + " 10000.5 150 10004.0 180 22");
        sendCommand(client, "give " + user + " minecraft:redstone_block 1");
        sendCommand(client, "give " + user + " minecraft:iron_ingot 1");
        seedIndex = 0;
        subTicks = 0;
        tickWait = 10;
        phase = Phase.SEED_WORLD_AND_INSERT;
    }

    private void tickSeedWorldAndInsert(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        switch (seedIndex) {
            case 0 -> {
                int slot = findHotbarItemSlot(player, Items.REDSTONE_BLOCK);
                if (slot < 0) {
                    subTicks++;
                    if (subTicks > 60) {
                        throw new IllegalStateException("redstone_block missing from hotbar before furnace insert");
                    }
                    return;
                }
                player.getInventory().setSelectedSlot(slot);
                interactWithFurnace(client, player);
                subTicks = 0;
                tickWait = 8;
                seedIndex = 1;
            }
            case 1 -> {
                int remRedstone = findHotbarItemSlot(player, Items.REDSTONE_BLOCK);
                if (remRedstone >= 0) {
                    subTicks++;
                    if (subTicks == 20) {
                        player.getInventory().setSelectedSlot(remRedstone);
                        useItemOnFurnaceBarrier(client, player);
                    }
                    if (subTicks > 60) {
                        throw new IllegalStateException("redstone_block was not absorbed by 3D furnace");
                    }
                    return;
                }
                int ironSlot = findHotbarItemSlot(player, Items.IRON_INGOT);
                if (ironSlot < 0) {
                    subTicks++;
                    if (subTicks > 60) {
                        throw new IllegalStateException("iron_ingot missing from hotbar before furnace insert");
                    }
                    return;
                }
                player.getInventory().setSelectedSlot(ironSlot);
                interactWithFurnace(client, player);
                subTicks = 0;
                tickWait = 8;
                seedIndex = 2;
            }
            default -> {
                int remIron = findHotbarItemSlot(player, Items.IRON_INGOT);
                FurnaceEntityCounts counts = countFurnaceEntities(client);
                if (remIron >= 0 || counts.itemDisplays() < baseFurnaceItemDisplays + 2 || counts.textDisplays() < 1) {
                    subTicks++;
                    if (subTicks == 20 && remIron >= 0) {
                        player.getInventory().setSelectedSlot(remIron);
                        useItemOnFurnaceBarrier(client, player);
                    }
                    if (subTicks > 80) {
                        throw new IllegalStateException(
                                "2x2 furnace displays did not update after inserting 2 ingredients (remIron="
                                        + remIron
                                        + ", itemDisplays="
                                        + counts.itemDisplays()
                                        + ", base="
                                        + baseFurnaceItemDisplays
                                        + ", textDisplays="
                                        + counts.textDisplays()
                                        + ")");
                    }
                    return;
                }
                worldDisplaysObserved = counts.totalDisplays();
                recordPass(
                        "seed_3d_furnace_ingredients",
                        "itemDisplays=" + counts.itemDisplays() + " textDisplays=" + counts.textDisplays(),
                        now);
                sendCommand(client, "clear " + user);
                sendCommand(client, "tp " + user + " 10000.5 150 10004.5 180 -45");
                sendCommand(client, "fugupotion give " + user + " rainbow_aura 1");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.DRINK_RAINBOW_START;
            }
        }
    }

    private void startPotionDrink(Minecraft client, String potionName, Phase waitPhase) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        int slot = findHotbarItemSlot(player, Items.POTION);
        if (slot < 0) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(potionName + " potion not received in hotbar");
            }
            return;
        }
        activeDrinkSlot = slot;
        player.getInventory().setSelectedSlot(slot);
        client.options.keyUse.setDown(true);
        subTicks = 0;
        tickWait = 0;
        phase = waitPhase;
    }

    private boolean finishPotionDrinkWait(Minecraft client, String potionName) {
        LocalPlayer player = client.player;
        if (player == null) {
            return false;
        }
        subTicks++;
        boolean stillPotion = player.getInventory().getItem(activeDrinkSlot).is(Items.POTION);
        if (stillPotion) {
            if (subTicks > 70) {
                client.options.keyUse.setDown(false);
                throw new IllegalStateException(potionName + " potion was not consumed");
            }
            return false;
        }
        client.options.keyUse.setDown(false);
        return true;
    }

    private void tickDrinkRainbowWait(Minecraft client) {
        if (!finishPotionDrinkWait(client, "rainbow_aura")) {
            return;
        }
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
        sendCommand(client, "tp " + user + " 10000.5 150 10004.0 180 20");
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
        if (!snap.minigameEnabled()) {
            AlchemyNetworking.toggleMinigame();
            subTicks = 0;
            tickWait = 4;
            phase = Phase.ENSURE_MINIGAME_ON;
            return;
        }
        discoverIndex = 0;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.DISCOVER_BATCH_STEP;
    }

    private void tickEnsureMinigameOn() {
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        if (snap != null && snap.minigameEnabled()) {
            discoverIndex = 0;
            subTicks = 0;
            tickWait = 4;
            phase = Phase.DISCOVER_BATCH_STEP;
            return;
        }
        subTicks++;
        if (subTicks == 20) {
            AlchemyNetworking.toggleMinigame();
        }
        if (subTicks > 60) {
            throw new IllegalStateException("Failed to enable timing stir minigame before 3D ladle test");
        }
    }

    private void tickDiscoverBatchStep(Minecraft client) {
        requireAlchemyScreen(client);
        if (discoverIndex < DISCOVER_BREWS.length) {
            String id = DISCOVER_BREWS[discoverIndex++];
            AlchemyNetworking.brewFugu(id);
            tickWait = 10;
            return;
        }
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
        clearVanillaToasts(client);
        clearClientChat(client);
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
        int bossEntries = snap == null ? 0 : countBossDexEntries(snap);
        if (bossEntries > 0) {
            // B-268: gate ON exposes the four boss-slayer potions; capture each detail view
            // (including page 2) so Visual QA can verify names, descriptions, and icons.
            bossDexEvidence = true;
            bossDexPlannedShots = bossEntries;
            bossDexShotIndex = 0;
            subTicks = 0;
            tickWait = 3;
            phase = Phase.BOSS_DEX_PREP;
            return;
        }
        tabSwitchSentSeq = snap.seq();
        screen.selectTabForTest(AlchemySnapshot.TAB_VANILLA);
        moveCursorToCorner(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.VANILLA_WAIT;
    }

    private static boolean isBossDexEntry(AlchemySnapshot.FuguEntry entry) {
        if (entry == null || entry.id() == null) {
            return false;
        }
        String id = entry.id();
        return id.startsWith("boss_slayer_") || "abyss_elixir".equals(id);
    }

    private static int countBossDexEntries(AlchemySnapshot snap) {
        if (snap == null) {
            return 0;
        }
        int count = 0;
        for (AlchemySnapshot.FuguEntry entry : snap.fuguEntries()) {
            if (isBossDexEntry(entry)) {
                count++;
            }
        }
        return count;
    }

    private void tickBossDexPrep(Minecraft client) {
        FuguAlchemyScreen screen = requireAlchemyScreen(client);
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        if (snap == null) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("Alchemy snapshot missing before boss dex screenshots");
            }
            return;
        }
        List<AlchemySnapshot.FuguEntry> entries = snap.fuguEntries();
        List<Integer> bossIndices = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            if (isBossDexEntry(entries.get(i))) {
                bossIndices.add(i);
            }
        }
        if (bossDexShotIndex >= bossIndices.size()) {
            tabSwitchSentSeq = snap.seq();
            screen.selectTabForTest(AlchemySnapshot.TAB_VANILLA);
            moveCursorToCorner(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.VANILLA_WAIT;
            return;
        }
        int entryIndex = bossIndices.get(bossDexShotIndex);
        AlchemySnapshot.FuguEntry target = entries.get(entryIndex);
        screen.selectPageForTest(entryIndex / FuguAlchemyScreen.GRID_CELLS_PER_PAGE);
        AlchemyClientState.get().setLocalSelectedFuguId(target.id());
        AlchemyNetworking.select(target.id());
        moveCursorToCorner(client);
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.BOSS_DEX_SHOT;
    }

    private void tickBossDexShot(Minecraft client, long now) {
        FuguAlchemyScreen screen = requireAlchemyScreen(client);
        AlchemySnapshot snap = AlchemyClientState.get().snapshot();
        if (snap == null) {
            throw new IllegalStateException("Alchemy snapshot missing during boss dex shot");
        }
        List<AlchemySnapshot.FuguEntry> entries = snap.fuguEntries();
        List<AlchemySnapshot.FuguEntry> bosses = new ArrayList<>();
        for (AlchemySnapshot.FuguEntry entry : entries) {
            if (isBossDexEntry(entry)) {
                bosses.add(entry);
            }
        }
        if (bossDexShotIndex >= bosses.size()) {
            tabSwitchSentSeq = snap.seq();
            screen.selectTabForTest(AlchemySnapshot.TAB_VANILLA);
            moveCursorToCorner(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.VANILLA_WAIT;
            return;
        }
        AlchemySnapshot.FuguEntry target = bosses.get(bossDexShotIndex);
        clearVanillaToasts(client);
        captureScreenshot(client, bossDexShotFileName(target.id()));
        recordPass(
                "alchemy_boss_" + target.id(),
                "discovered=" + target.discovered() + " name=" + target.nameJa(),
                now);
        bossDexShotIndex++;
        if (bossDexShotIndex >= bosses.size()) {
            tabSwitchSentSeq = snap.seq();
            screen.selectTabForTest(AlchemySnapshot.TAB_VANILLA);
            moveCursorToCorner(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.VANILLA_WAIT;
        } else {
            subTicks = 0;
            tickWait = 3;
            phase = Phase.BOSS_DEX_PREP;
        }
    }

    private static String bossDexShotFileName(String id) {
        return switch (id) {
            case "boss_slayer_guard" -> "01b-boss-slayer-guard.png";
            case "boss_slayer_focus" -> "01c-boss-slayer-focus.png";
            case "boss_slayer_purge" -> "01d-boss-slayer-purge.png";
            case "abyss_elixir" -> "01e-abyss-elixir.png";
            default -> "01b-boss-" + id + ".png";
        };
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
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 4;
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
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 4;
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
        if (!snap.hasNearbyCauldron()
                || snap.cauldronIngredients().size() < 2
                || snap.cauldronPreviewName().isEmpty()) {
            throw new IllegalStateException(
                    "Cauldron tab missing nearby 2x2 furnace or ingredients (hasNearby="
                            + snap.hasNearbyCauldron()
                            + ", ingredients="
                            + snap.cauldronIngredients().size()
                            + ", preview="
                            + snap.cauldronPreviewName()
                            + ")");
        }
        cauldronIngredientsObserved = snap.cauldronIngredients().size();
        moveCursorToCorner(client);
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 4;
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
        sendCommand(client, "clear " + user);
        // Clear rainbow_aura from 03-active and wait 32+ ticks so existing dust particles vanish before 05/05b
        sendCommand(client, "fugupotion clear " + user);
        if (client.player != null) {
            int emptySlot = findEmptyHotbarSlot(client.player);
            client.player.getInventory().setSelectedSlot(emptySlot >= 0 ? emptySlot : 0);
        }
        // Elevated 3/4 front-right vantage with explicit yaw=172, pitch=25 on temporary 2x2 barrier platform
        // so beast feet/flames clear the bottom HUD and hologram top fits cleanly below the upper edge
        sendCommand(client, "fill 10001 150 10005 10002 150 10006 minecraft:barrier");
        sendCommand(client, "tp " + user + " 10001.6 151.0 10006.2 172 25");
        subTicks = 0;
        tickWait = 32;
        phase = Phase.WORLD_FURNACE_WAIT;
    }

    private void tickWorldFurnaceWait(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException("Screen failed to stay closed before 3D furnace shot");
            }
            return;
        }
        FurnaceEntityCounts counts = countFurnaceEntities(client);
        if (counts.itemDisplays() < baseFurnaceItemDisplays + 2
                || counts.textDisplays() < 1
                || counts.interactions() < 1) {
            throw new IllegalStateException(
                    "Expected 3D furnace displays & interaction in world (itemDisplays="
                            + counts.itemDisplays()
                            + ", textDisplays="
                            + counts.textDisplays()
                            + ", interactions="
                            + counts.interactions()
                            + ")");
        }
        worldDisplaysObserved = counts.totalDisplays();
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.WORLD_FURNACE_SHOT;
    }

    private void tickWorldFurnaceShot(Minecraft client, long now) {
        if (!isPotionResourcePackLoaded(client)) {
            throw new IllegalStateException(
                    "FuguPotions3D.zip resource pack is missing before world furnace screenshot");
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "05-world-furnace.png");
        recordPass("world_furnace", "displays=" + worldDisplaysObserved, now);
        sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:stick 1");
        sendCommand(client, "tp " + user + " 9999.8 150 10004.2 facing 10001.0 150.8 10002.0");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.WORLD_FURNACE_STIR_START;
    }

    private void tickWorldFurnaceStirStart(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            return;
        }
        int stickSlot = findHotbarItemSlot(player, Items.STICK);
        if (stickSlot < 0) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException("stick missing from hotbar before 3D ladle stir");
            }
            return;
        }
        player.getInventory().setSelectedSlot(stickSlot);
        interactWithFurnace(client, player);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WORLD_FURNACE_STIR_WAIT;
    }

    private void tickWorldFurnaceStirWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        FurnaceEntityCounts counts = countFurnaceEntities(client);
        int expectedMinItems = baseFurnaceItemDisplays + 3;
        if (counts.itemDisplays() < expectedMinItems) {
            subTicks++;
            if (subTicks == 20) {
                int stickSlot = findHotbarItemSlot(player, Items.STICK);
                if (stickSlot >= 0) {
                    player.getInventory().setSelectedSlot(stickSlot);
                    useItemOnFurnaceBarrier(client, player);
                }
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "3D stir ladle ItemDisplay did not spawn (itemDisplays="
                                + counts.itemDisplays()
                                + ", expected>="
                                + expectedMinItems
                                + ")");
            }
            return;
        }
        stirItemDisplaysObserved = counts.itemDisplays();
        int emptySlot = findEmptyHotbarSlot(player);
        if (emptySlot >= 0) {
            player.getInventory().setSelectedSlot(emptySlot);
        }
        sendCommand(client, "tp " + user + " 10001.6 151.0 10006.2 172 25");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WORLD_FURNACE_STIR_CLEAR_CHAT;
    }

    private void tickWorldFurnaceStirClearChat(Minecraft client) {
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WORLD_FURNACE_STIR_SHOT;
    }

    private void tickWorldFurnaceStirShot(Minecraft client, long now) {
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "05b-world-furnace-stir.png");
        recordPass("world_furnace_stir", "itemDisplays=" + stirItemDisplaysObserved, now);
        // Distant isolated platform 30m East so 06-world-effects shows decoy + rainbow trail with zero furnace in FOV
        sendCommand(client, "fill 10026 149 9998 10036 149 10020 minecraft:stone");
        sendCommand(client, "fill 10026 150 9998 10036 155 10020 minecraft:air");
        sendCommand(client, "tp " + user + " 10030.5 150 10002.5 0 -45");
        sendCommand(client, "clear " + user);
        sendCommand(client, "fugupotion give " + user + " rainbow_aura 1");
        subTicks = 0;
        tickWait = 10;
        phase = Phase.DRINK_RAINBOW_FOR_EFFECTS_START;
    }

    private void tickDrinkRainbowForEffectsWait(Minecraft client) {
        if (!finishPotionDrinkWait(client, "rainbow_aura")) {
            return;
        }
        sendCommand(client, "clear " + user);
        sendCommand(client, "fugupotion give " + user + " decoy_clone 1");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.DRINK_DECOY_START;
    }

    private void tickDrinkDecoyWait(Minecraft client) {
        if (!finishPotionDrinkWait(client, "decoy_clone")) {
            return;
        }
        sendCommand(client, "clear " + user);
        // Face South (+Z) from exact decoy spawn origin before walking 18 ticks
        sendCommand(client, "tp " + user + " 10030.5 150 10002.5 0 10");
        client.options.setCameraType(CameraType.FIRST_PERSON);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WORLD_EFFECTS_WALK;
    }

    private void tickWorldEffectsWalk(Minecraft client) {
        if (subTicks == 0) {
            client.options.keyUp.setDown(true);
        }
        subTicks++;
        if (subTicks < 18) {
            return;
        }
        client.options.keyUp.setDown(false);
        // Oblique North-East vantage from (10027.8, 150.0, 10006.4) with yaw=-135, pitch=14:
        // frames the Glowing decoy left-of-center with the 7-color rainbow ribbon stretching diagonally across foreground;
        // 2x2 furnace at (10001, 10002) sits 125.7 deg behind, completely outside FOV
        sendCommand(client, "tp " + user + " 10027.8 150.0 10006.4 -135 14");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WORLD_EFFECTS_CLEAR_CHAT;
    }

    private void tickWorldEffectsClearChat(Minecraft client) {
        clearVanillaToasts(client);
        clearClientChat(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WORLD_EFFECTS_SHOT;
    }

    private void tickWorldEffectsShot(Minecraft client, long now) {
        clearVanillaToasts(client);
        clearClientChat(client);
        captureScreenshot(client, "06-world-effects.png");
        recordPass("world_effects", "rainbow aura trail + decoy clone separated", now);
        cleanupStep = 0;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        LocalPlayer player = client.player;
        client.options.keyUse.setDown(false);
        client.options.keyUp.setDown(false);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        closeCurrentScreen(client);

        if (cleanupStep == 0) {
            client.options.keyShift.setDown(false);
            sendCommand(client, "fugupotion clear " + user);
            sendCommand(client, "fill 10001 150 10005 10002 150 10006 minecraft:air");
            sendCommand(client, "fill 10026 149 9998 10036 155 10020 minecraft:air");
            if (!furnacePlaced) {
                cleanupStep = 6;
                tickWait = 4;
                return;
            }
            sendCommand(client, "tp " + user + " 10000.5 150 10004.0 facing 10001.0 150.8 10002.0");
            cleanupStep = 1;
            tickWait = 6;
            return;
        }
        if (cleanupStep == 1) {
            client.options.keyShift.setDown(true);
            cleanupStep = 2;
            tickWait = 3;
            return;
        }
        if (cleanupStep >= 2 && cleanupStep <= 5) {
            FurnaceEntityCounts remaining = countFurnaceEntitiesWithin(client, 4.0);
            if (areAllFootprintAir(client) && remaining.totalAll() == 0) {
                cleanupStep = 6;
                tickWait = 2;
                return;
            }
            if (player != null) {
                shiftLeftClickFurnace(client, player);
            }
            cleanupStep++;
            tickWait = 8;
            return;
        }
        client.options.keyShift.setDown(false);
        if (!areAllFootprintAir(client)) {
            throw new IllegalStateException(
                    "2x2 furnace footprint was not fully restored to AIR after cleanup");
        }
        FurnaceEntityCounts leftover = countFurnaceEntitiesWithin(client, 4.0);
        if (leftover.totalAll() != 0) {
            throw new IllegalStateException(
                    "2x2 furnace entities remained within 4m after cleanup (itemDisplays="
                            + leftover.itemDisplays()
                            + ", textDisplays="
                            + leftover.textDisplays()
                            + ", interactions="
                            + leftover.interactions()
                            + ")");
        }
        furnacePlaced = false;
        sendCommand(client, "clear " + user);
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        int expectedScreenshots = EXPECTED_SCREENSHOTS + (bossDexEvidence ? bossDexPlannedShots : 0);
        if (screenshots.size() != expectedScreenshots) {
            throw new IllegalStateException(
                    "Expected " + expectedScreenshots + " screenshots, recorded " + screenshots.size());
        }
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
                        + worldDisplaysObserved
                        + " stirItems="
                        + stirItemDisplaysObserved,
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private void interactWithFurnace(Minecraft client, LocalPlayer player) {
        Entity interaction = findFurnaceInteraction(client);
        if (interaction != null && client.gameMode != null) {
            client.gameMode.interact(
                    player,
                    interaction,
                    new EntityHitResult(interaction, FURNACE_CENTER.add(0.0, 0.8, 0.0)),
                    InteractionHand.MAIN_HAND);
            return;
        }
        useItemOnFurnaceBarrier(client, player);
    }

    private void useItemOnFurnaceBarrier(Minecraft client, LocalPlayer player) {
        if (client.gameMode == null) {
            return;
        }
        BlockHitResult hit =
                new BlockHitResult(
                        Vec3.atCenterOf(FURNACE_ORIGIN).add(0.0, 0.35, 0.0),
                        Direction.UP,
                        FURNACE_ORIGIN,
                        false);
        client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
    }

    private void shiftLeftClickFurnace(Minecraft client, LocalPlayer player) {
        Entity interaction = findFurnaceInteraction(client);
        if (interaction != null && client.gameMode != null) {
            client.gameMode.attack(player, interaction);
            player.swing(InteractionHand.MAIN_HAND);
        }
    }

    private Entity findFurnaceInteraction(Minecraft client) {
        if (client.level == null) {
            return null;
        }
        Entity best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : client.level.entitiesForRendering()) {
            if ("interaction".equals(e.getType().toShortString())) {
                double d = e.position().distanceToSqr(FURNACE_CENTER);
                if (d <= 9.0 && d < bestDist) {
                    bestDist = d;
                    best = e;
                }
            }
        }
        return best;
    }

    private static boolean isPotionResourcePackLoaded(Minecraft client) {
        if (client == null || client.getResourceManager() == null) {
            return false;
        }
        return client.getResourceManager()
                .getResource(Identifier.fromNamespaceAndPath("fugu_potions", "items/alchemy_furnace_body.json"))
                .isPresent();
    }

    private static boolean areAllFootprintAir(Minecraft client) {
        if (client == null || client.level == null) {
            return false;
        }
        for (BlockPos bp : FURNACE_FOOTPRINT) {
            if (!client.level.getBlockState(bp).isAir()) {
                return false;
            }
        }
        return true;
    }

    private FurnaceEntityCounts countFurnaceEntities(Minecraft client) {
        return countFurnaceEntitiesWithin(client, 3.0);
    }

    private FurnaceEntityCounts countFurnaceEntitiesWithin(Minecraft client, double radiusMeters) {
        if (client.level == null) {
            return new FurnaceEntityCounts(0, 0, 0);
        }
        double maxDistSq = radiusMeters * radiusMeters;
        int itemDisplays = 0;
        int textDisplays = 0;
        int interactions = 0;
        for (Entity e : client.level.entitiesForRendering()) {
            if (e.position().distanceToSqr(FURNACE_CENTER) > maxDistSq) {
                continue;
            }
            if (e instanceof Display.ItemDisplay) {
                itemDisplays++;
            } else if (e instanceof Display.TextDisplay) {
                textDisplays++;
            } else if ("interaction".equals(e.getType().toShortString())) {
                interactions++;
            }
        }
        return new FurnaceEntityCounts(itemDisplays, textDisplays, interactions);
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
        client.options.keyShift.setDown(false);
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
        sb.append("    \"packAccepted\": ").append(packAccepted).append(",\n");
        sb.append("    \"packLoaded\": ").append(packLoaded).append(",\n");
        sb.append("    \"fuguEntriesObserved\": ").append(fuguEntriesObserved).append(",\n");
        sb.append("    \"discoveredObserved\": ").append(discoveredObserved).append(",\n");
        sb.append("    \"vanillaEntriesObserved\": ").append(vanillaEntriesObserved).append(",\n");
        sb.append("    \"activeEffectsObserved\": ").append(activeEffectsObserved).append(",\n");
        sb.append("    \"cauldronIngredientsObserved\": ").append(cauldronIngredientsObserved).append(",\n");
        sb.append("    \"worldDisplaysObserved\": ").append(worldDisplaysObserved).append(",\n");
        sb.append("    \"stirItemDisplaysObserved\": ").append(stirItemDisplaysObserved).append("\n");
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
