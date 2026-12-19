package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.boss.HuntLobbySnapshot;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.raid.RaidUiSnapshot;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
import dev.fugu.companion.fabric.client.boss.HuntLobbyNetworking;
import dev.fugu.companion.fabric.client.boss.HuntLobbyScreen;
import dev.fugu.companion.fabric.client.raid.FuguRaidScreen;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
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
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated B-275 Wave B real-client OpenGL verification scenario ({@code boss-wave-b}):
 * hunt lobby weakness lore, TARGET_BAR weakness/stance states (normal, staggered, locked)
 * on Nikillum, raid companion weakness fields, and the classic raid chest GUI.
 *
 * <p>TARGET_BAR only renders in COMBAT mode, so unlike AshvaldBossBotScenario this
 * scenario deliberately enters (never leaves) combat mode. Stance progression is driven
 * with {@code /damage ... minecraft:player_attack by <user>} hits (+2 each on Nikillum);
 * one hit is sent every {@value #DAMAGE_INTERVAL_TICKS} ticks (0.8s, safely past the
 * 10-tick damage immunity window) because TARGET_BAR expires 6s after the last hit.
 */
public final class BossWaveBBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 10;
    private static final int DAMAGE_INTERVAL_TICKS = 16;
    private static final int LOCK_SETTLE_TICKS = 70;
    private static final int TARGET_BAR_HOLD_TICKS = 4;
    private static final List<String> EXTRA_LOBBY_BOSSES =
            List.of("chogath", "ignis_rex", "glacies_mech", "ashvald");

    // Tier id -> expected (bossWeakness, bossWeaknessDisplay) per B-275 §2.1/§2.6.
    private static final Map<String, String[]> EXPECTED_TIER_WEAKNESS =
            Map.of(
                    "TIER_1", new String[] {"LIGHTNING", "雷"},
                    "TIER_2", new String[] {"LIGHT", "光"},
                    "TIER_3", new String[] {"ICE", "氷"},
                    "TIER_4", new String[] {"LIGHT", "光"});

    private enum Phase {
        JOIN_AND_PREPARE,
        COLOSSEUM_ARRIVE_WAIT,
        HUNT_LOBBY_WAIT,
        HUNT_LOBBY_SHOT,
        HUNT_LOBBY_EXTRA_WAIT,
        HUNT_LOBBY_RETURN_WAIT,
        BOSS_SPAWN_WAIT,
        TARGET_NORMAL_WAIT,
        TARGET_BROKEN_WAIT,
        TARGET_LOCKED_WAIT,
        RAID_UI_TRIGGER,
        RAID_UI_WAIT,
        RAID_UI_SHOT,
        RAID_CHEST_TRIGGER,
        RAID_CHEST_WAIT,
        RAID_CHEST_SHOT,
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

    private boolean combatModeSent;
    private boolean prepSent;
    private int spawnPrepTicks;
    private int modeWaitTicks;
    private int arenaRetries;
    private boolean nikillumSelectedSent;
    private int lobbyExtraIndex = -1;
    private int normalHoldTicks;
    private int hitsSent;
    private boolean lockedHitSent;
    private int lockedHitTick;
    private String lastTargetText = "unavailable";

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public BossWaveBBotScenario(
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
                        "Hard timeout (" + HARD_TIMEOUT_MS + " ms) at phase=" + phase);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException(
                        "Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get() || dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"boss-wave-b".equals(scenario)) {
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
        if (!finished) {
            failAndStop(
                    client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
        }
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client);
            case COLOSSEUM_ARRIVE_WAIT -> tickColosseumArriveWait(client);
            case HUNT_LOBBY_WAIT -> tickHuntLobbyWait(client);
            case HUNT_LOBBY_SHOT -> tickHuntLobbyShot(client, now);
            case HUNT_LOBBY_EXTRA_WAIT -> tickHuntLobbyExtraWait(client, now);
            case HUNT_LOBBY_RETURN_WAIT -> tickHuntLobbyReturnWait(client);
            case BOSS_SPAWN_WAIT -> tickBossSpawnWait(client);
            case TARGET_NORMAL_WAIT -> tickTargetNormalWait(client, now);
            case TARGET_BROKEN_WAIT -> tickTargetBrokenWait(client, now);
            case TARGET_LOCKED_WAIT -> tickTargetLockedWait(client, now);
            case RAID_UI_TRIGGER -> tickRaidUiTrigger(client);
            case RAID_UI_WAIT -> tickRaidUiWait(client);
            case RAID_UI_SHOT -> tickRaidUiShot(client, now);
            case RAID_CHEST_TRIGGER -> tickRaidChestTrigger(client);
            case RAID_CHEST_WAIT -> tickRaidChestWait(client);
            case RAID_CHEST_SHOT -> tickRaidChestShot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // --- Hunt lobby (AshvaldBossBotScenario 流儀) ---

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        clearUpdateNotice();
        // real-client-test.ps1 asynchronously gives the initial kit and teleports
        // the bot. Joining before that teleport can move it out of the arena again.
        if (!player.getInventory().getItem(0).is(Items.DIAMOND_SWORD)
                || Math.abs(player.getX() - 10000.5) > 2 || Math.abs(player.getZ() - 10000.5) > 2) {
            if (++spawnPrepTicks > 400) {
                throw new IllegalStateException("RCON survival kit / spawn preparation missing");
            }
            return;
        }
        if (CombatHudState.get().snapshot().isEmpty()) {
            if (++modeWaitTicks > 200) {
                throw new IllegalStateException("Combat state snapshot never arrived");
            }
            return;
        }
        // TARGET_BAR (shots 02-04) only renders in COMBAT mode: enter it and stay.
        if (!CombatHudState.get().isCombatMode()) {
            if (!combatModeSent) {
                sendCommand(client, "combat mode combat");
                combatModeSent = true;
                subTicks = 0;
            }
            if (subTicks == 25) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (++subTicks > 60) {
                throw new IllegalStateException(
                        "Failed to enter COMBAT mode (TARGET_BAR requires it)");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (!prepSent) {
            sendCommand(client, "hunt stop");
            sendCommand(client, "hunt arena colosseum");
            sendCommand(client, "hunt join");
            prepSent = true;
            advance(Phase.COLOSSEUM_ARRIVE_WAIT, 16);
        }
    }

    private void tickColosseumArriveWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        boolean inColosseum = Math.abs(player.getX()) < 40.0 && Math.abs(player.getZ()) < 40.0;
        if (!inColosseum) {
            if (++subTicks == 25) {
                sendCommand(client, "hunt join");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Did not arrive in Hunt Colosseum (pos=" + player.getX() + "," + player.getZ() + ")");
            }
            return;
        }
        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "effect give " + user + " minecraft:resistance 300 4 true");
        sendCommand(client, "effect give " + user + " minecraft:fire_resistance 300 0 true");
        sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:netherite_sword");
        sendCommand(client, "tp " + user + " 0.5 64.0 13.5 180 0");
        player.getInventory().setSelectedSlot(0);
        clearHudForShot(client, true, true);
        sendCommand(client, "hunt");
        advance(Phase.HUNT_LOBBY_WAIT, 6);
    }

    private void tickHuntLobbyWait(Minecraft client) {
        if (!(client.gui.screen() instanceof HuntLobbyScreen lobby)) {
            if (++subTicks == 20) {
                sendCommand(client, "hunt");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("/hunt Companion HuntLobbyScreen did not open");
            }
            return;
        }
        HuntLobbySnapshot snap = lobby.currentSnapshot();
        if (!snap.inArena()) {
            if (++arenaRetries > 2) {
                throw new IllegalStateException("Hunt lobby did not confirm arena entry");
            }
            closeCurrentScreen(client);
            sendCommand(client, "hunt join");
            nikillumSelectedSent = false;
            advance(Phase.COLOSSEUM_ARRIVE_WAIT, 16);
            return;
        }
        if (snap.bosses().size() != 5) {
            if (++subTicks > 60) {
                throw new IllegalStateException(
                        "HuntLobbyScreen expected 5 bosses, got: " + snap.bosses().size());
            }
            return;
        }
        String loreError = verifyWeaknessLore(snap);
        if (loreError != null) {
            if (++subTicks > 60) {
                throw new IllegalStateException(loreError);
            }
            return;
        }
        if (!"nikillum".equalsIgnoreCase(snap.selectedBossId())) {
            if (!nikillumSelectedSent) {
                HuntLobbyNetworking.sendAction("select:nikillum");
                nikillumSelectedSent = true;
                tickWait = 4;
                return;
            }
            if (++subTicks > 60) {
                throw new IllegalStateException(
                        "Timed out selecting nikillum in HuntLobbyScreen (selected="
                                + snap.selectedBossId()
                                + ")");
            }
            return;
        }
        clearHudForShot(client, true, false);
        advance(Phase.HUNT_LOBBY_SHOT, 4);
    }

    private void tickHuntLobbyShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof HuntLobbyScreen lobby)) {
            throw new IllegalStateException("HuntLobbyScreen closed before screenshot");
        }
        HuntLobbySnapshot snap = lobby.currentSnapshot();
        String loreError = verifyWeaknessLore(snap);
        if (!snap.inArena()
                || snap.bosses().size() != 5
                || !"nikillum".equalsIgnoreCase(snap.selectedBossId())
                || loreError != null) {
            throw new IllegalStateException(
                    "HuntLobbyScreen state invalid before screenshot (bosses="
                            + snap.bosses().size()
                            + ", selected="
                            + snap.selectedBossId()
                            + ", loreError="
                            + loreError
                            + ")");
        }
        if (subTicks < 5) {
            clearHudForShot(client, true, false);
            subTicks++;
            return;
        }
        captureScreenshot(client, "01-hunt-lobby-weakness.png");
        recordPass(
                "01_hunt_lobby_weakness",
                "HuntLobbyScreen weakness lore verified for 5 bosses, nikillum selected: "
                        + summarizeLore(snap),
                now);
        // Capture the remaining 4 bosses too so every boss weakness line is visually
        // evidenced (cards only show name/difficulty/HP; weakness lives in the selected
        // boss's detail lore panel).
        lobbyExtraIndex = 0;
        HuntLobbyNetworking.sendAction("select:" + EXTRA_LOBBY_BOSSES.get(lobbyExtraIndex));
        advance(Phase.HUNT_LOBBY_EXTRA_WAIT, 2);
    }

    private void tickHuntLobbyExtraWait(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof HuntLobbyScreen lobby)) {
            throw new IllegalStateException("HuntLobbyScreen closed during extra boss shots");
        }
        if (lobbyExtraIndex < 0 || lobbyExtraIndex >= EXTRA_LOBBY_BOSSES.size()) {
            throw new IllegalStateException("Invalid lobby extra index: " + lobbyExtraIndex);
        }
        String id = EXTRA_LOBBY_BOSSES.get(lobbyExtraIndex);
        HuntLobbySnapshot snap = lobby.currentSnapshot();
        String loreError = verifyWeaknessLore(snap);
        if (!id.equalsIgnoreCase(snap.selectedBossId())) {
            if (++subTicks > 100) {
                throw new IllegalStateException(
                        "Timed out selecting boss " + id + " (selected=" + snap.selectedBossId() + ")");
            }
            return;
        }
        if (loreError != null) {
            throw new IllegalStateException(loreError);
        }
        if (subTicks < 5) {
            clearHudForShot(client, true, false);
            subTicks++;
            return;
        }
        char suffix = (char) ('b' + lobbyExtraIndex);
        String fileName = "01" + suffix + "-hunt-lobby-" + id + ".png";
        captureScreenshot(client, fileName);
        recordPass(
                "01" + suffix + "_hunt_lobby_" + id,
                "HuntLobbyScreen selected=" + id + " firstLore=" + selectedWeaknessLine(snap),
                now);
        lobbyExtraIndex++;
        if (lobbyExtraIndex < EXTRA_LOBBY_BOSSES.size()) {
            HuntLobbyNetworking.sendAction("select:" + EXTRA_LOBBY_BOSSES.get(lobbyExtraIndex));
            advance(Phase.HUNT_LOBBY_EXTRA_WAIT, 2);
        } else {
            HuntLobbyNetworking.sendAction("select:nikillum");
            advance(Phase.HUNT_LOBBY_RETURN_WAIT, 2);
        }
    }

    private void tickHuntLobbyReturnWait(Minecraft client) {
        if (!(client.gui.screen() instanceof HuntLobbyScreen lobby)) {
            throw new IllegalStateException("HuntLobbyScreen closed before starting hunt");
        }
        HuntLobbySnapshot snap = lobby.currentSnapshot();
        if (!"nikillum".equalsIgnoreCase(snap.selectedBossId())) {
            if (++subTicks > 100) {
                throw new IllegalStateException(
                        "Timed out re-selecting nikillum (selected=" + snap.selectedBossId() + ")");
            }
            return;
        }
        if (subTicks < 3) {
            subTicks++;
            return;
        }
        sendCommand(client, "tp " + user + " 0.5 64.0 12.5 facing 0.5 66.2 0.5");
        HuntLobbyNetworking.sendAction("start");
        closeCurrentScreen(client);
        hitsSent = 0;
        advance(Phase.BOSS_SPAWN_WAIT, 12);
    }

    // --- TARGET_BAR on Nikillum ---

    private void tickBossSpawnWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        Entity boss = findBoss(client, player);
        if (boss == null) {
            if (++subTicks > 300) {
                throw new IllegalStateException(
                        "Timed out waiting for Nikillum boss entity (customName=ニッキルム), lastTarget="
                                + lastTargetText + " nearby=" + describeNearbyEntities(client, player));
            }
            return;
        }
        positionNearBoss(client, player, boss);
        advance(Phase.TARGET_NORMAL_WAIT, 6);
    }

    private void tickTargetNormalWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        Entity boss = findBoss(client, player);
        if (boss != null) {
            aimAtBoss(player, boss);
            repositionIfFar(client, player, boss);
        }
        if (subTicks % DAMAGE_INTERVAL_TICKS == 0) {
            sendDamageHit(client);
        }
        subTicks++;
        Optional<CombatStateSnapshot.TargetSnapshot> opt = currentTarget();
        boolean normalMatch = false;
        if (opt.isPresent()) {
            CombatStateSnapshot.TargetSnapshot t = opt.get();
            lastTargetText = describeTarget(t);
            if (t.active()
                    && t.boss()
                    && "LIGHTNING".equals(t.weakness())
                    && near(t.stanceMax(), 100.0)
                    && t.stance() > 0.0
                    && !t.stanceBroken()) {
                normalMatch = true;
                // Hold a few ticks so at least one rendered frame shows TARGET_BAR
                // before the framebuffer screenshot is taken.
                normalHoldTicks++;
                if (normalHoldTicks >= TARGET_BAR_HOLD_TICKS) {
                    suppressFire(player);
                    clearHudForShot(client, true, true);
                    captureScreenshot(client, "02-target-bar-weakness-stance.png");
                    recordPass(
                            "02_target_bar_weakness_stance",
                            "target=" + describeTarget(t) + " hitsSent=" + hitsSent,
                            now);
                    advance(Phase.TARGET_BROKEN_WAIT, 6);
                    return;
                }
            }
        }
        if (!normalMatch) {
            normalHoldTicks = 0;
        }
        if (subTicks > 400) {
            throw new IllegalStateException(
                    "Timed out waiting for TARGET_BAR normal stance (boss, LIGHTNING, max=100, stance>0): lastTarget="
                            + lastTargetText
                            + " hitsSent="
                            + hitsSent);
        }
    }

    private void tickTargetBrokenWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        Entity boss = findBoss(client, player);
        if (boss != null) {
            aimAtBoss(player, boss);
            repositionIfFar(client, player, boss);
        }
        if (subTicks % DAMAGE_INTERVAL_TICKS == 0) {
            sendDamageHit(client);
        }
        subTicks++;
        Optional<CombatStateSnapshot.TargetSnapshot> opt = currentTarget();
        if (opt.isPresent()) {
            CombatStateSnapshot.TargetSnapshot t = opt.get();
            lastTargetText = describeTarget(t);
            if (t.active()
                    && t.boss()
                    && t.stanceBroken()
                    && t.staggerRemainMs() > 0L
                    && t.stance() >= 99.9) {
                suppressFire(player);
                clearHudForShot(client, true, true);
                captureScreenshot(client, "03-target-bar-staggered.png");
                recordPass(
                        "03_target_bar_staggered",
                        "target=" + describeTarget(t) + " hitsSent=" + hitsSent,
                        now);
                lockedHitSent = false;
                advance(Phase.TARGET_LOCKED_WAIT, 0);
                return;
            }
        }
        if (subTicks > 1200) {
            throw new IllegalStateException(
                    "Timed out waiting for TARGET_BAR staggered state (broken, staggerRemainMs>0, stance>=99.9): lastTarget="
                            + lastTargetText
                            + " hitsSent="
                            + hitsSent);
        }
    }

    private void tickTargetLockedWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        Entity boss = findBoss(client, player);
        if (boss != null) {
            aimAtBoss(player, boss);
            repositionIfFar(client, player, boss);
        }
        subTicks++;
        if (!lockedHitSent) {
            // Let the 3.0s break fully expire first; the locked hit then refreshes
            // the TARGET_BAR TTL (6s) while the server-side gain stays blocked.
            if (subTicks >= LOCK_SETTLE_TICKS) {
                sendDamageHit(client);
                lockedHitSent = true;
                lockedHitTick = subTicks;
            }
            return;
        }
        Optional<CombatStateSnapshot.TargetSnapshot> opt = currentTarget();
        if (opt.isPresent()) {
            CombatStateSnapshot.TargetSnapshot t = opt.get();
            lastTargetText = describeTarget(t);
            if (t.active()
                    && t.boss()
                    && !t.stanceBroken()
                    && t.stanceLockedMs() > 0L
                    && near(t.stance(), 0.0)) {
                suppressFire(player);
                clearHudForShot(client, true, true);
                captureScreenshot(client, "04-target-bar-locked.png");
                recordPass(
                        "04_target_bar_locked",
                        "target=" + describeTarget(t) + " hitsSent=" + hitsSent,
                        now);
                sendCommand(client, "hunt stop");
                advance(Phase.RAID_UI_TRIGGER, 20);
                return;
            }
        }
        if (subTicks - lockedHitTick > 200) {
            throw new IllegalStateException(
                    "Timed out waiting for TARGET_BAR locked state (not broken, stanceLockedMs>0, stance=0): lastTarget="
                            + lastTargetText
                            + " hitsSent="
                            + hitsSent);
        }
    }

    // --- Raid companion screen + classic chest GUI (RaidMenuUiBotScenario 流儀) ---

    private void tickRaidUiTrigger(Minecraft client) {
        sendCommand(client, "raid ui sortie");
        advance(Phase.RAID_UI_WAIT, 4);
    }

    private void tickRaidUiWait(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguRaidScreen raidScreen)) {
            if (++subTicks == 25) {
                sendCommand(client, "raid ui sortie");
            }
            if (subTicks > 100) {
                throw new IllegalStateException(
                        "FuguRaidScreen did not open from /raid ui sortie (lastTarget="
                                + lastTargetText
                                + ")");
            }
            return;
        }
        RaidUiSnapshot snap = raidScreen.snapshot();
        if (!snap.open() || snap.tiers().size() < 4) {
            if (++subTicks > 80) {
                throw new IllegalStateException(
                        "FuguRaidScreen snapshot incomplete (open="
                                + snap.open()
                                + ", tiers="
                                + snap.tiers().size()
                                + ")");
            }
            return;
        }
        String weaknessError = verifyRaidWeakness(snap.tiers());
        if (weaknessError != null) {
            if (++subTicks > 80) {
                throw new IllegalStateException(weaknessError);
            }
            return;
        }
        if (raidScreen.activeTab() != 0) {
            raidScreen.selectTab(0);
        }
        moveCursorTo(client, raidScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        advance(Phase.RAID_UI_SHOT, 4);
    }

    private void tickRaidUiShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof FuguRaidScreen raidScreen)) {
            throw new IllegalStateException("FuguRaidScreen closed before screenshot");
        }
        RaidUiSnapshot snap = raidScreen.snapshot();
        String weaknessError = verifyRaidWeakness(snap.tiers());
        if (!snap.open() || snap.tiers().size() < 4 || weaknessError != null) {
            throw new IllegalStateException(
                    "FuguRaidScreen state invalid before screenshot: " + weaknessError);
        }
        captureScreenshot(client, "05-raid-companion-weakness.png");
        recordPass(
                "05_raid_companion_weakness",
                "FuguRaidScreen Tab 0 Sortie tiers weakness=" + summarizeTiers(snap.tiers()),
                now);
        closeCurrentScreen(client);
        advance(Phase.RAID_CHEST_TRIGGER, 4);
    }

    private void tickRaidChestTrigger(Minecraft client) {
        sendCommand(client, "raid");
        advance(Phase.RAID_CHEST_WAIT, 4);
    }

    private void tickRaidChestWait(Minecraft client) {
        Screen active = client.gui.screen();
        if (!(active instanceof AbstractContainerScreen<?> chest)
                || !chest.getTitle().getString().contains("ふぐレイド ロビー")) {
            if (++subTicks == 25) {
                sendCommand(client, "raid");
            }
            if (subTicks > 80) {
                String actualTitle =
                        active instanceof AbstractContainerScreen<?> c
                                ? c.getTitle().getString()
                                : String.valueOf(active);
                throw new IllegalStateException(
                        "Classic /raid chest GUI did not open (actual=" + actualTitle + ")");
            }
            return;
        }
        // Hover the Tier 1 (IRON_SWORD) slot so its item lore tooltip
        // (weakness + stance explanation) is rendered in the screenshot.
        hoverContainerSlot(client, chest, 10);
        clearClientChat(client);
        clearVanillaToasts(client);
        advance(Phase.RAID_CHEST_SHOT, 6);
    }

    private void tickRaidChestShot(Minecraft client, long now) {
        Screen active = client.gui.screen();
        if (!(active instanceof AbstractContainerScreen<?> chest)
                || !chest.getTitle().getString().contains("ふぐレイド ロビー")) {
            throw new IllegalStateException("Classic /raid chest closed unexpectedly before screenshot");
        }
        captureScreenshot(client, "06-raid-chest-weakness.png");
        recordPass(
                "06_raid_chest_weakness",
                "Classic /raid chest GUI (" + chest.getTitle().getString() + ")",
                now);
        closeCurrentScreen(client);
        advance(Phase.CLEANUP, 2);
    }

    private void tickCleanup(Minecraft client) {
        bestEffortCleanup(client);
        advance(Phase.FINISH, 4);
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
        recordPass("cleanup_and_verify", "All " + EXPECTED_SHOTS + " screenshots verified (>=10KB) and cleanup sent", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    // --- Verification helpers ---

    private void advance(Phase next, int waitTicks) {
        phase = next;
        subTicks = 0;
        tickWait = waitTicks;
    }

    private static String verifyWeaknessLore(HuntLobbySnapshot snap) {
        boolean sawNikillum = false;
        boolean sawAshvald = false;
        for (HuntLobbySnapshot.BossEntry boss : snap.bosses()) {
            List<String> lore = boss.moveLoreLines();
            if (lore.isEmpty()) {
                return "Boss " + boss.id() + " has no moveLoreLines";
            }
            String first = lore.get(0);
            if (!first.contains("弱点:")) {
                return "Boss " + boss.id() + " first lore lacks 弱点: : " + first;
            }
            if ("nikillum".equalsIgnoreCase(boss.id())) {
                sawNikillum = true;
                if (!first.contains("雷")) {
                    return "nikillum first lore lacks 雷: " + first;
                }
            }
            if ("ashvald".equalsIgnoreCase(boss.id())) {
                sawAshvald = true;
                if (!first.contains("自然")) {
                    return "ashvald first lore lacks 自然: " + first;
                }
            }
        }
        if (!sawNikillum) {
            return "HuntLobbyScreen missing nikillum boss entry";
        }
        if (!sawAshvald) {
            return "HuntLobbyScreen missing ashvald boss entry";
        }
        return null;
    }

    private static String selectedWeaknessLine(HuntLobbySnapshot snap) {
        for (HuntLobbySnapshot.BossEntry boss : snap.bosses()) {
            if (boss.id().equalsIgnoreCase(snap.selectedBossId())) {
                return boss.moveLoreLines().isEmpty() ? "" : boss.moveLoreLines().get(0);
            }
        }
        return "";
    }

    private static String summarizeLore(HuntLobbySnapshot snap) {
        StringBuilder sb = new StringBuilder();
        for (HuntLobbySnapshot.BossEntry boss : snap.bosses()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            String first = boss.moveLoreLines().isEmpty() ? "" : boss.moveLoreLines().get(0);
            sb.append(boss.id()).append('=').append(first);
        }
        return sb.toString();
    }

    private static String verifyRaidWeakness(List<RaidUiSnapshot.TierInfo> tiers) {
        if (tiers.size() != 4) {
            return "Expected 4 raid tiers, got " + tiers.size() + ": " + summarizeTiers(tiers);
        }
        for (RaidUiSnapshot.TierInfo tier : tiers) {
            String[] expected = EXPECTED_TIER_WEAKNESS.get(tier.id().toUpperCase(Locale.ROOT));
            if (expected == null) {
                return "Unknown raid tier id " + tier.id() + ": " + summarizeTiers(tiers);
            }
            if (!expected[0].equals(tier.bossWeakness())
                    || !expected[1].equals(tier.bossWeaknessDisplay())) {
                return "Tier "
                        + tier.id()
                        + " weakness mismatch expected="
                        + expected[0]
                        + "/"
                        + expected[1]
                        + " actual="
                        + tier.bossWeakness()
                        + "/"
                        + tier.bossWeaknessDisplay();
            }
        }
        return null;
    }

    private static String summarizeTiers(List<RaidUiSnapshot.TierInfo> tiers) {
        StringBuilder sb = new StringBuilder();
        for (RaidUiSnapshot.TierInfo tier : tiers) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(tier.id())
                    .append('=')
                    .append(tier.bossWeakness())
                    .append('/')
                    .append(tier.bossWeaknessDisplay());
        }
        return sb.toString();
    }

    private static Optional<CombatStateSnapshot.TargetSnapshot> currentTarget() {
        return CombatHudState.get().snapshot().map(s -> s.target());
    }

    private static String describeTarget(CombatStateSnapshot.TargetSnapshot t) {
        return String.format(
                Locale.ROOT,
                "active=%s boss=%s weakness=%s stance=%.1f/%.1f broken=%s staggerMs=%d lockedMs=%d name=%s hp=%.0f/%.0f",
                t.active(),
                t.boss(),
                t.weakness(),
                t.stance(),
                t.stanceMax(),
                t.stanceBroken(),
                t.staggerRemainMs(),
                t.stanceLockedMs(),
                t.name(),
                t.hp(),
                t.maxHp());
    }

    private static boolean near(double actual, double expected) {
        return Double.isFinite(actual) && Math.abs(actual - expected) <= 0.01;
    }

    // The client Entity API exposes no scoreboard tags, so the boss is matched by
    // its spawn custom name (HuntSpawner sets "ニッキルム" on the boss zombie).
    private static Entity findBoss(Minecraft client, LocalPlayer player) {
        if (client.level == null || player == null) {
            return null;
        }
        Entity best = null;
        double bestDistSq = Double.MAX_VALUE;
        // Fallback: the boss is the largest living entity in the arena
        // (bossScale 5.0 vs adds at 1.0) if the custom-name sync differs.
        Entity fallback = null;
        double bestWidth = 0.0;
        for (Entity e : client.level.entitiesForRendering()) {
            if (e == null || e == player) {
                continue;
            }
            double d = e.distanceToSqr(player);
            Component customName = e.getCustomName();
            String name = customName == null ? "" : customName.getString();
            if (name.contains("ニッキルム")) {
                if (d < bestDistSq) {
                    bestDistSq = d;
                    best = e;
                }
                continue;
            }
            if (e instanceof LivingEntity living
                    && d <= 2500.0
                    && living.getBbWidth() > bestWidth
                    && living.getBbWidth() >= 1.5) {
                bestWidth = living.getBbWidth();
                fallback = e;
            }
        }
        return best != null ? best : fallback;
    }

    private static String describeNearbyEntities(Minecraft client, LocalPlayer player) {
        if (client.level == null || player == null) {
            return "level=null";
        }
        StringBuilder sb = new StringBuilder("player=").append(String.format(Locale.ROOT, "%.1f,%.1f,%.1f", player.getX(), player.getY(), player.getZ()));
        int shown = 0;
        for (Entity e : client.level.entitiesForRendering()) {
            if (e == null || e == player) {
                continue;
            }
            if (e.distanceToSqr(player) > 2500.0) {
                continue;
            }
            String name = e.getCustomName() == null ? "" : e.getCustomName().getString();
            sb.append(" [").append(e.getType().toShortString()).append(" name=").append(name)
                    .append(" w=").append(String.format(Locale.ROOT, "%.2f", e.getBbWidth()))
                    .append(" d=").append(String.format(Locale.ROOT, "%.1f", Math.sqrt(e.distanceToSqr(player)))).append("]");
            if (++shown >= 12) {
                break;
            }
        }
        return sb.toString();
    }

    private void positionNearBoss(Minecraft client, LocalPlayer player, Entity boss) {
        double distSq = boss.distanceToSqr(player);
        if (distSq > 64.0) {
            sendCommand(
                    client,
                    "execute at @e[tag=fugu_hunt_boss,limit=1] run tp " + user + " ~3 ~ ~3");
        }
        aimAtBoss(player, boss);
    }

    private void repositionIfFar(Minecraft client, LocalPlayer player, Entity boss) {
        if (boss.distanceToSqr(player) > 144.0 && subTicks % 40 == 0) {
            sendCommand(
                    client,
                    "execute at @e[tag=fugu_hunt_boss,limit=1] run tp " + user + " ~3 ~ ~3");
        }
    }

    private static void aimAtBoss(LocalPlayer player, Entity boss) {
        double dx = boss.getX() - player.getX();
        double dy =
                (boss.getY() + boss.getBbHeight() * 0.6)
                        - (player.getY() + player.getEyeHeight());
        double dz = boss.getZ() - player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horiz));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
    }

    private void sendDamageHit(Minecraft client) {
        sendCommand(
                client,
                "damage @e[tag=fugu_hunt_boss,limit=1] 0.5 minecraft:player_attack by " + user);
        hitsSent++;
    }

    // --- Screenshot / report (RaidMenuUiBotScenario 流儀) ---

    private void captureScreenshot(Minecraft client, String fileName) {
        if (client.gui != null && client.gui.overlay() != null) {
            throw new IllegalStateException("Overlay active during screenshot " + fileName);
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        Path outPath = resolveOutDir(client).resolve(fileName);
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
        sb.append("    \"expectedScreenshots\": ").append(EXPECTED_SHOTS).append(",\n");
        sb.append("    \"hitsSent\": ").append(hitsSent).append("\n");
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

    private void recordPass(String name, String detail, long now) {
        stepResults.add(new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    // --- Cleanup / failure ---

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot boss-wave-b failed at phase={}: {}", phase, msg, t);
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
            if (client.options != null) {
                client.options.setCameraType(CameraType.FIRST_PERSON);
                client.options.keyPlayerList.setDown(false);
            }
            closeCurrentScreen(client);
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().sendCommand("hunt stop");
                client.getConnection().sendCommand("raid end");
                client.getConnection().sendCommand("raid party leave");
                client.getConnection().sendCommand("raid resetcd " + user);
                client.getConnection().sendCommand("effect clear " + user);
            }
        } catch (Throwable ignored) {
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

    private static void clickKey(KeyMapping mapping) {
        KeyMapping.click(mapping.getDefaultKey());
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

    // --- HUD / screen helpers (AshvaldBossBotScenario 流儀) ---

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ") || label.contains("拒否") || label.contains("no")
                        || label.contains("decline") || label.contains("キャンセル") || label.contains("cancel")) {
                    button.onPress(
                            new MouseButtonEvent(
                                    button.getX() + button.getWidth() * 0.5,
                                    button.getY() + button.getHeight() * 0.5,
                                    new MouseButtonInfo(0, 0)));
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

    private static void clearUpdateNotice() {
        CompanionHudState.get().setClientUpdateNotice("");
    }

    private static void clearHudForShot(Minecraft client, boolean clearOverlay, boolean clearCenterTitle) {
        clearUpdateNotice();
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
        if (client != null && client.options != null) {
            client.options.chatVisibility().set(ChatVisiblity.HIDDEN);
        }
        if (client != null && client.gui != null && client.gui.hud != null) {
            if (client.gui.hud.getChat() != null) {
                client.gui.hud.getChat().clearMessages(false);
            }
            if (clearOverlay) {
                client.gui.hud.setOverlayMessage(Component.empty(), false);
            }
            if (clearCenterTitle) {
                client.gui.hud.clearTitles();
                client.gui.hud.setTitle(Component.empty());
                client.gui.hud.setSubtitle(Component.empty());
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

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    /** Clears the local bot's fire flag so vanilla first-person flames never obscure capture frames. */
    private static void suppressFire(LocalPlayer player) {
        if (player != null) {
            player.clearFire();
            player.setSharedFlagOnFire(false);
        }
    }

    /** Hovers a container slot using the generic 9-column chest layout (3px border). */
    private static void hoverContainerSlot(
            Minecraft client, AbstractContainerScreen<?> screen, int slotIndex) {
        if (client == null || screen == null || slotIndex < 0) {
            return;
        }
        int left = readIntField(screen, "leftPos");
        int top = readIntField(screen, "topPos");
        if (left == Integer.MIN_VALUE || top == Integer.MIN_VALUE) {
            Window window = client.getWindow();
            int sw = window != null ? window.getGuiScaledWidth() : 427;
            int sh = window != null ? window.getGuiScaledHeight() : 240;
            left = (sw - 176) / 2;
            top = (sh - 222) / 2;
        }
        int col = slotIndex % 9;
        int row = slotIndex / 9;
        double cx = left + 8 + col * 18 + 8;
        double cy = top + 18 + row * 18 + 8;
        moveCursorTo(client, screen, cx, cy);
    }

    private static int readIntField(Object target, String name) {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.getInt(target);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            } catch (Throwable ignored) {
                return Integer.MIN_VALUE;
            }
        }
        return Integer.MIN_VALUE;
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
                org.lwjgl.glfw.GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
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
}
