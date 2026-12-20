package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-294 real-client scenario ({@code gacha-held-ticket-reveal}): right-clicks a
 * held common then legendary gacha ticket ({@code keyUse}, 1 tick) and captures
 * the floating-item reveal on the real OpenGL client. Captures are signal-driven
 * (boss-bar stage + result chat), not fixed-tick, because a cold verify server
 * runs far below 20 TPS. PASS requires no chest screen, an {@code ItemDisplay}
 * during both reveals, result/reroll-menu chat observed, {@code /gacha accept}
 * consuming each ticket and granting an item, and 11+ non-empty screenshots.
 */
public final class GachaHeldTicketRevealBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;

    // Vanilla BossHealthOverlay private events map (same reflective read as
    // MapNavHudOverlay); cached once, failures degrade to an empty text list.
    private static final Field BOSS_EVENTS_FIELD = findBossEventsField();

    // Stage capture names indexed by (stage - 1); stage is detected from the
    // boss-bar text (see detectStage) with a small settle delay per stage.
    private static final String[] COMMON_STAGE_NAMES = {
        "01-common-item.png",
        "02-common-enchant.png",
        "03-common-level-tease.png",
        "04-common-level-reveal.png"
    };
    private static final String[] LEGENDARY_STAGE_NAMES = {
        "06-legendary-item.png",
        "07-legendary-enchant.png",
        "08-legendary-level-tease.png",
        "09-legendary-level.png"
    };

    private enum Phase {
        WAIT_JOIN,
        RECOVER,
        COMMON_GIVE,
        COMMON_CLICK_DOWN,
        COMMON_CLICK_UP,
        COMMON_REVEAL,
        COMMON_WAIT_ACCEPT,
        LEGENDARY_GIVE,
        LEGENDARY_CLICK_DOWN,
        LEGENDARY_CLICK_UP,
        LEGENDARY_REVEAL,
        REROLL_WAIT,
        REROLL_CANCEL,
        REROLL_ACCEPT_SEND,
        LEGENDARY_WAIT_ACCEPT,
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

    private Phase phase = Phase.WAIT_JOIN;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private int revealTicks;
    private int lastStage = -1;
    private int stageEnterTick;
    private boolean resultDetected;
    private int resultEnterTick = -1;
    private boolean resultShotDone;
    private int rerollEnterTick = -1;
    private boolean rerollShotDone;
    private boolean pendingCommonAccept;
    private boolean pendingReroll;
    private boolean commonGiveSent;
    private boolean legendaryGiveSent;
    private boolean recoverResumeSent;
    private boolean recoverAcceptSent;
    private boolean recoverRevealSeen;
    private int recoverWaitTicks;
    private boolean combatHudTidied;
    private boolean finished;
    private int failFlushTicks = -1;

    private final boolean[] commonStageCaptured = new boolean[5];
    private final boolean[] legendaryStageCaptured = new boolean[5];
    private final boolean[] commonStagesSeenArr = new boolean[5];
    private final boolean[] legendaryStagesSeenArr = new boolean[5];
    private final List<String> commonBarTextsSeen = new ArrayList<>();
    private final List<String> legendaryBarTextsSeen = new ArrayList<>();

    private boolean chestScreenSeen;
    private boolean commonItemDisplaySeen;
    private boolean legendaryItemDisplaySeen;
    private boolean commonAcceptOk;
    private boolean legendaryAcceptOk;
    private boolean commonResultChatSeen;
    private boolean legendaryResultChatSeen;
    private boolean rerollMenuSeen;
    private long commonClickAtMs;
    private long commonResultShotAtMs;
    private long commonAcceptAtMs;
    private long legendaryClickAtMs;
    private long legendaryResultShotAtMs;
    private long rerollMenuShotAtMs;
    private long legendaryAcceptAtMs;
    private int fuguErrors;

    public GachaHeldTicketRevealBotScenario(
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
        ensureFirstPerson(client);
        clearUpdateNotice();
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
            if (!"gacha-held-ticket-reveal".equals(scenario)) {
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
            case RECOVER -> tickRecover(client, now);
            case COMMON_GIVE -> tickCommonGive(client, now);
            case COMMON_CLICK_DOWN -> tickCommonClickDown(client, now);
            case COMMON_CLICK_UP -> tickCommonClickUp(client);
            case COMMON_REVEAL -> tickCommonReveal(client, now);
            case COMMON_WAIT_ACCEPT -> tickCommonWaitAccept(client, now);
            case LEGENDARY_GIVE -> tickLegendaryGive(client, now);
            case LEGENDARY_CLICK_DOWN -> tickLegendaryClickDown(client, now);
            case LEGENDARY_CLICK_UP -> tickLegendaryClickUp(client);
            case LEGENDARY_REVEAL -> tickLegendaryReveal(client, now);
            case REROLL_WAIT -> tickRerollWait(client, now);
            case REROLL_CANCEL -> tickRerollCancel(client);
            case REROLL_ACCEPT_SEND -> tickRerollAcceptSend(client);
            case LEGENDARY_WAIT_ACCEPT -> tickLegendaryWaitAccept(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tidyCombatHud(Minecraft client) {
        if (combatHudTidied || client == null || client.gameDirectory == null) {
            return;
        }
        try {
            CombatClientSettings settings = CombatClientSettings.get();
            settings.ensureLoaded(client.gameDirectory.toPath());
            // Shrink the combat skill bar into the top-left corner so it does
            // not cover the bottom chat lines in the reroll-menu screenshot.
            settings.setHudLayout(HudPart.SKILL_BAR, new HudPartConfig(0.60f, 0.85f, 0.01f, 0.015f));
            combatHudTidied = true;
        } catch (Throwable ignored) {
            // HUD layout is cosmetic; retry next join tick.
        }
    }

    private void tickWaitJoin(Minecraft client, long now) {
        tidyCombatHud(client);
        if (client.level == null || client.player == null || client.gui.screen() != null) {
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException("Timed out waiting to join the world");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "clear " + user);
        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "effect clear " + user);
        sendCommand(client, "time set noon");
        sendCommand(client, "weather clear");
        // Stay in the harness-prepared forceloaded arena (9990..10010, stone
        // floor y=149, air y=150..155); no fill/tp elsewhere.
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 0 0");
        recordPass("join", "user=" + user + " arena=10000.5,150,10000.5 (harness forceloaded)", now);
        subTicks = 0;
        // ~10s warm-up: a cold verify server runs ~3x slow at join and its TPS
        // recovers over the first seconds; reveals are signal-driven regardless.
        tickWait = 200;
        phase = Phase.RECOVER;
    }

    /**
     * Recovers a durable unfinished gacha session left by a previous aborted
     * run (its presence makes new ticket right-clicks refuse with a
     * {@code /gacha resume} hint) before any new reveal starts. This interval
     * is not part of the verified reveal, so observeReveal is intentionally
     * not called here (no chest/ItemDisplay flags are polluted).
     */
    private void tickRecover(Minecraft client, long now) {
        if (!recoverResumeSent) {
            clearClientChat(client);
            sendCommand(client, "gacha resume");
            recoverResumeSent = true;
            subTicks = 0;
            recoverWaitTicks = 0;
            return;
        }
        subTicks++;
        recoverWaitTicks++;
        if (chatContains(client, "再開できるガチャはありません")) {
            recordPass("recover_none", "no unfinished gacha session", now);
            clearClientChat(client);
            subTicks = 0;
            recoverWaitTicks = 0;
            tickWait = 1;
            // commonGiveSent stays false; COMMON_GIVE sends the ticket give.
            phase = Phase.COMMON_GIVE;
            return;
        }
        if (chatContains(client, "要復旧") || chatContains(client, "運営に確認")) {
            throw new IllegalStateException(
                    "Unfinished gacha session requires operator recovery: " + chatStrings(client));
        }
        if (!bossBarTexts(client).isEmpty() || chatContains(client, "開封")) {
            recoverRevealSeen = true;
        }
        if (chatContains(client, "受け取る")) {
            if (!recoverAcceptSent) {
                sendCommand(client, "gacha accept");
                recoverAcceptSent = true;
                subTicks = 0;
                recoverWaitTicks = 0;
                return;
            }
            LocalPlayer player = client.player;
            if (player != null && countAllItems(player) >= 1) {
                recordPass(
                        "recover_pending",
                        "resumed unfinished session and accepted (items=" + countAllItems(player) + ")",
                        now);
                clearClientChat(client);
                sendCommand(client, "clear " + user);
                subTicks = 0;
                recoverWaitTicks = 0;
                tickWait = 4;
                // commonGiveSent stays false; COMMON_GIVE sends the ticket give.
                phase = Phase.COMMON_GIVE;
                return;
            }
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "Recover /gacha accept did not grant an item within 200 ticks (chat="
                                + chatStrings(client) + ")");
            }
            return;
        }
        if (subTicks > 700) {
            throw new IllegalStateException(
                    "Recover phase timed out (revealSeen=" + recoverRevealSeen
                            + ", chat=" + chatStrings(client)
                            + ", bossBars=" + bossBarTexts(client) + ")");
        }
    }

    private void tickCommonGive(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null) {
            return;
        }
        if (!commonGiveSent) {
            clearClientChat(client);
            sendCommand(client, "gacha ticket give common 1 " + user);
            commonGiveSent = true;
            subTicks = 0;
            return;
        }
        int slot = findTicketSlot(player);
        if (slot < 0) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Common gacha ticket not received in hotbar");
            }
            return;
        }
        player.getInventory().setSelectedSlot(slot);
        recordPass("common_ticket_selected", "slot=" + slot, now);
        // Clear grant chatter so only the reveal result chat remains observable.
        clearClientChat(client);
        subTicks = 0;
        phase = Phase.COMMON_CLICK_DOWN;
    }

    private void tickCommonClickDown(Minecraft client, long now) {
        commonClickAtMs = now;
        client.options.keyUse.setDown(true);
        phase = Phase.COMMON_CLICK_UP;
    }

    private void tickCommonClickUp(Minecraft client) {
        client.options.keyUse.setDown(false);
        resetRevealState();
        Arrays.fill(commonStageCaptured, false);
        pendingCommonAccept = false;
        phase = Phase.COMMON_REVEAL;
    }

    private void tickCommonReveal(Minecraft client, long now) {
        if (pendingCommonAccept) {
            sendCommand(client, "gacha accept");
            subTicks = 0;
            phase = Phase.COMMON_WAIT_ACCEPT;
            return;
        }
        observeReveal(client, true);
        revealTicks++;
        if (tryCaptureStage(client, true)) {
            return;
        }
        if (!resultDetected && (chatContains(client, "受け取る") || chatContains(client, "操作:"))) {
            resultDetected = true;
            commonResultChatSeen = true;
            resultEnterTick = revealTicks;
        }
        if (resultDetected && !resultShotDone && revealTicks >= resultEnterTick + 8) {
            captureScreenshot(client, "05-common-result.png");
            commonResultShotAtMs = now;
            resultShotDone = true;
            pendingCommonAccept = true;
            return;
        }
        if (revealTicks > 600) {
            throw new IllegalStateException(
                    "Common reveal timed out (revealTicks=" + revealTicks
                            + ", stage=" + lastStage
                            + ", resultDetected=" + resultDetected
                            + ", bossBars=[" + String.join("|", bossBarTexts(client)) + "]"
                            + ", chat=[" + recentChatSummary(client) + "])");
        }
    }

    private void tickCommonWaitAccept(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        observeReveal(client, true);
        if (countTicketItems(player) == 0 && countAllItems(player) >= 1) {
            commonAcceptOk = true;
            commonAcceptAtMs = now;
            recordPass(
                    "common_accept",
                    "ticket=0 items>=" + countAllItems(player) + " clickToAcceptMs=" + (now - commonClickAtMs),
                    now);
            clearClientChat(client);
            sendCommand(client, "clear " + user);
            subTicks = 0;
            tickWait = 3;
            phase = Phase.LEGENDARY_GIVE;
            return;
        }
        subTicks++;
        if (subTicks > 200) {
            throw new IllegalStateException(
                    "Common /gacha accept did not consume the ticket and grant an item within 200 ticks"
                            + " (ticket=" + countTicketItems(player) + ", items=" + countAllItems(player) + ")"
                            + ", chat=[" + recentChatSummary(client) + "]");
        }
    }

    private void tickLegendaryGive(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null) {
            return;
        }
        if (!legendaryGiveSent) {
            clearClientChat(client);
            sendCommand(client, "clear " + user);
            sendCommand(client, "gacha ticket give legendary 1 " + user);
            legendaryGiveSent = true;
            subTicks = 0;
            return;
        }
        int slot = findTicketSlot(player);
        if (slot < 0) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Legendary gacha ticket not received in hotbar");
            }
            return;
        }
        player.getInventory().setSelectedSlot(slot);
        recordPass("legendary_ticket_selected", "slot=" + slot, now);
        clearClientChat(client);
        subTicks = 0;
        phase = Phase.LEGENDARY_CLICK_DOWN;
    }

    private void tickLegendaryClickDown(Minecraft client, long now) {
        legendaryClickAtMs = now;
        client.options.keyUse.setDown(true);
        phase = Phase.LEGENDARY_CLICK_UP;
    }

    private void tickLegendaryClickUp(Minecraft client) {
        client.options.keyUse.setDown(false);
        resetRevealState();
        Arrays.fill(legendaryStageCaptured, false);
        pendingReroll = false;
        phase = Phase.LEGENDARY_REVEAL;
    }

    private void tickLegendaryReveal(Minecraft client, long now) {
        if (pendingReroll) {
            // Hold the result screen until the result title / action-bar
            // summary fade (~3.4s after result detection) before opening the
            // reroll menu, so the summary cannot overlap the menu chat.
            observeReveal(client, false);
            revealTicks++;
            if (revealTicks > 700) {
                throw new IllegalStateException(
                        "Legendary reveal timed out (revealTicks=" + revealTicks
                                + ", stage=" + lastStage
                                + ", resultDetected=" + resultDetected
                                + ", bossBars=[" + String.join("|", bossBarTexts(client)) + "]"
                                + ", chat=[" + recentChatSummary(client) + "])");
            }
            if (revealTicks < resultEnterTick + 68) {
                return;
            }
            sendCommand(client, "gacha reroll");
            subTicks = 0;
            rerollMenuSeen = false;
            rerollEnterTick = -1;
            rerollShotDone = false;
            phase = Phase.REROLL_WAIT;
            return;
        }
        observeReveal(client, false);
        revealTicks++;
        if (tryCaptureStage(client, false)) {
            return;
        }
        if (!resultDetected && (chatContains(client, "受け取る") || chatContains(client, "操作:"))) {
            resultDetected = true;
            legendaryResultChatSeen = true;
            resultEnterTick = revealTicks;
        }
        if (resultDetected && !resultShotDone && revealTicks >= resultEnterTick + 8) {
            captureScreenshot(client, "10-legendary-result.png");
            legendaryResultShotAtMs = now;
            resultShotDone = true;
            pendingReroll = true;
            return;
        }
        if (revealTicks > 700) {
            throw new IllegalStateException(
                    "Legendary reveal timed out (revealTicks=" + revealTicks
                            + ", stage=" + lastStage
                            + ", resultDetected=" + resultDetected
                            + ", bossBars=[" + String.join("|", bossBarTexts(client)) + "]"
                            + ", chat=[" + recentChatSummary(client) + "])");
        }
    }

    private void tickRerollWait(Minecraft client, long now) {
        observeReveal(client, false);
        subTicks++;
        if (!rerollMenuSeen) {
            if (chatContains(client, "やめる") || chatContains(client, "費用:")) {
                rerollMenuSeen = true;
                rerollEnterTick = subTicks;
            } else {
                if (subTicks > 130) {
                    throw new IllegalStateException(
                            "Reroll menu chat not seen within 130 ticks"
                                    + ", chat=[" + recentChatSummary(client) + "]");
                }
                return;
            }
        }
        if (!rerollShotDone && subTicks >= rerollEnterTick + 3) {
            clearVanillaToasts(client);
            captureScreenshot(client, "11-reroll-menu.png");
            rerollMenuShotAtMs = now;
            rerollShotDone = true;
            recordPass("reroll_menu", "screenshot=11-reroll-menu.png after /gacha reroll", now);
            subTicks = 0;
            phase = Phase.REROLL_CANCEL;
        }
    }

    private void tickRerollCancel(Minecraft client) {
        sendCommand(client, "gacha reroll cancel");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.REROLL_ACCEPT_SEND;
    }

    private void tickRerollAcceptSend(Minecraft client) {
        sendCommand(client, "gacha accept");
        subTicks = 0;
        phase = Phase.LEGENDARY_WAIT_ACCEPT;
    }

    private void tickLegendaryWaitAccept(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        observeReveal(client, false);
        if (countTicketItems(player) == 0 && countAllItems(player) >= 1) {
            legendaryAcceptOk = true;
            legendaryAcceptAtMs = now;
            recordPass(
                    "legendary_accept",
                    "ticket=0 items>=" + countAllItems(player) + " clickToAcceptMs=" + (now - legendaryClickAtMs),
                    now);
            subTicks = 0;
            tickWait = 3;
            phase = Phase.CLEANUP;
            return;
        }
        subTicks++;
        if (subTicks > 200) {
            throw new IllegalStateException(
                    "Legendary /gacha accept did not consume the ticket and grant an item within 200 ticks"
                            + " (ticket=" + countTicketItems(player) + ", items=" + countAllItems(player) + ")"
                            + ", chat=[" + recentChatSummary(client) + "]");
        }
    }

    private void tickCleanup(Minecraft client) {
        try {
            client.options.keyUse.setDown(false);
        } catch (Throwable ignored) {
            // best-effort key release
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "clear " + user);
        sendCommand(client, "effect clear " + user);
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        try {
            client.options.keyUse.setDown(false);
        } catch (Throwable ignored) {
            // best-effort key release
        }
        boolean allScreenshotsNonEmpty = screenshots.size() >= 11;
        for (ScreenshotRecord shot : screenshots) {
            if (shot.bytes() <= 0) {
                allScreenshotsNonEmpty = false;
            }
        }
        boolean pass =
                !chestScreenSeen
                        && commonItemDisplaySeen
                        && legendaryItemDisplaySeen
                        && commonAcceptOk
                        && legendaryAcceptOk
                        && commonResultChatSeen
                        && legendaryResultChatSeen
                        && rerollMenuSeen
                        && screenshots.size() >= 11
                        && allScreenshotsNonEmpty;
        String error = pass ? null : "gacha held-ticket reveal checks incomplete (see metrics)";
        stepResults.add(
                new StepResult(
                        "finish",
                        pass ? "PASS" : "FAIL",
                        "chestScreenSeen=" + chestScreenSeen
                                + " commonItemDisplaySeen=" + commonItemDisplaySeen
                                + " legendaryItemDisplaySeen=" + legendaryItemDisplaySeen
                                + " commonAcceptOk=" + commonAcceptOk
                                + " legendaryAcceptOk=" + legendaryAcceptOk
                                + " commonResultChatSeen=" + commonResultChatSeen
                                + " legendaryResultChatSeen=" + legendaryResultChatSeen
                                + " rerollMenuSeen=" + rerollMenuSeen
                                + " screenshots=" + screenshots.size(),
                        Math.max(0L, now - stepStartMs)));
        finished = true;
        phase = Phase.DONE;
        writeReport(pass ? "PASS" : "FAIL", error, now);
        writeDoneFlag(client, pass ? "PASS" : "FAIL");
        shutdownClient(client);
    }

    // --- Signal-driven reveal helpers ---

    private void resetRevealState() {
        revealTicks = 0;
        lastStage = -1;
        stageEnterTick = 0;
        resultDetected = false;
        resultEnterTick = -1;
        resultShotDone = false;
    }

    private static int stageDelay(int stage) {
        return switch (stage) {
            case 1 -> 3;
            case 2 -> 3;
            case 3 -> 4;
            case 4 -> 3;
            default -> 0;
        };
    }

    /**
     * Advances the monotonic boss-bar stage and captures the current stage's
     * cut once its settle delay has elapsed. Returns true when a capture was
     * started this tick (the caller then returns; the in-flight guard pauses
     * the state machine until the screenshot lands).
     */
    private boolean tryCaptureStage(Minecraft client, boolean common) {
        int stage = detectStage(client, common);
        boolean[] seenArr = common ? commonStagesSeenArr : legendaryStagesSeenArr;
        if (stage >= 0) {
            seenArr[stage] = true;
        }
        if (stage == 0 && lastStage < 1) {
            // Spinning stage (barContains "ガチャ抽選中", no step confirmed yet):
            // clear chat every tick so immediate post-click notices (e.g. the
            // auto-accepted previous result line) stay out of the result
            // screenshots. Stage 1+ and result detection are never cleared.
            clearClientChat(client);
        }
        if (stage > lastStage) {
            lastStage = stage;
            stageEnterTick = revealTicks;
        }
        boolean[] capturedArr = common ? commonStageCaptured : legendaryStageCaptured;
        String[] names = common ? COMMON_STAGE_NAMES : LEGENDARY_STAGE_NAMES;
        if (lastStage >= 1
                && lastStage <= 4
                && !capturedArr[lastStage]
                && revealTicks >= stageEnterTick + stageDelay(lastStage)) {
            captureScreenshot(client, names[lastStage - 1]);
            capturedArr[lastStage] = true;
            return true;
        }
        return false;
    }

    /**
     * Boss-bar stage from the visible bars, highest priority first:
     * 4 = {@code ③ レベル確定}, 3 = {@code ③ レベル抽選中…} (tease),
     * 2 = {@code ② エンチャント確定}, 1 = {@code ① アイテム確定},
     * 0 = generic {@code ガチャ抽選中}, -1 = no gacha bar visible.
     * Observed bar texts are recorded (deduped) for the report metrics.
     */
    private int detectStage(Minecraft client, boolean common) {
        List<String> bars = bossBarTexts(client);
        List<String> seenTexts = common ? commonBarTextsSeen : legendaryBarTextsSeen;
        for (String text : bars) {
            if (!seenTexts.contains(text)) {
                seenTexts.add(text);
            }
        }
        if (containsText(bars, "③ レベル確定")) {
            return 4;
        }
        if (containsText(bars, "③ レベル抽選中…")) {
            return 3;
        }
        if (containsText(bars, "② エンチャント確定")) {
            return 2;
        }
        if (containsText(bars, "① アイテム確定")) {
            return 1;
        }
        if (containsText(bars, "ガチャ抽選中")) {
            return 0;
        }
        return -1;
    }

    private static boolean containsText(List<String> texts, String needle) {
        for (String text : texts) {
            if (text.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> bossBarTexts(Minecraft client) {
        List<String> out = new ArrayList<>();
        if (client == null || client.gui == null || client.gui.hud == null || BOSS_EVENTS_FIELD == null) {
            return out;
        }
        try {
            BossHealthOverlay overlay = client.gui.hud.getBossOverlay();
            if (overlay == null) {
                return out;
            }
            Object events = BOSS_EVENTS_FIELD.get(overlay);
            if (!(events instanceof Map<?, ?> eventsMap)) {
                return out;
            }
            for (Object eventObj : eventsMap.values()) {
                if (eventObj == null) {
                    continue;
                }
                Object nameObj = invokeBossEventGetName(eventObj);
                if (nameObj instanceof Component component) {
                    out.add(component.getString());
                }
            }
        } catch (Throwable ignored) {
            // degrade to no bars = stage -1
        }
        return out;
    }

    private static Object invokeBossEventGetName(Object event) {
        Class<?> clazz = event.getClass();
        while (clazz != null) {
            try {
                Method method = clazz.getDeclaredMethod("getName");
                method.setAccessible(true);
                return method.invoke(event);
            } catch (NoSuchMethodException e) {
                clazz = clazz.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static Field findBossEventsField() {
        try {
            Field field = BossHealthOverlay.class.getDeclaredField("events");
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean barContains(Minecraft client, String needle) {
        return containsText(bossBarTexts(client), needle);
    }

    private static List<String> chatStrings(Minecraft client) {
        List<String> out = new ArrayList<>();
        if (client == null || client.gui == null || client.gui.hud == null) {
            return out;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (chat == null) {
            return out;
        }
        List<GuiMessage> messages = ((ChatMessagesAccessor) (Object) chat).fugu$allMessages();
        if (messages == null) {
            return out;
        }
        for (GuiMessage message : messages) {
            if (message != null && message.content() != null) {
                out.add(message.content().getString());
            }
        }
        return out;
    }

    private static boolean chatContains(Minecraft client, String needle) {
        return containsText(chatStrings(client), needle);
    }

    /** Newest (head-first) chat lines joined for error diagnostics. */
    private static String recentChatSummary(Minecraft client) {
        List<String> lines = chatStrings(client);
        int count = Math.min(5, lines.size());
        if (count == 0) {
            return "";
        }
        return String.join(" | ", lines.subList(0, count));
    }

    private static void ensureFirstPerson(Minecraft client) {
        try {
            if (client != null
                    && client.options != null
                    && client.options.getCameraType() != CameraType.FIRST_PERSON) {
                client.options.setCameraType(CameraType.FIRST_PERSON);
            }
        } catch (Throwable ignored) {
            // best-effort: retried on the next tick
        }
    }

    private static void clearUpdateNotice() {
        try {
            CompanionHudState.get().setClientUpdateNotice("");
        } catch (Throwable ignored) {
            // best-effort: the probe may re-set it, the next tick clears again
        }
    }

    private static String stageSeenString(boolean[] seenArr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < seenArr.length; i++) {
            if (seenArr[i]) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(i);
            }
        }
        return sb.toString();
    }

    // --- Reveal observation / inventory helpers ---

    private void observeReveal(Minecraft client, boolean common) {
        if (client == null || client.level == null || client.player == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null && !active.getClass().getName().contains("PackConfirm")) {
            chestScreenSeen = true;
        }
        double maxDistSq = 100.0;
        for (Entity e : client.level.entitiesForRendering()) {
            if (e instanceof Display.ItemDisplay
                    && e.position().distanceToSqr(client.player.position()) <= maxDistSq) {
                if (common) {
                    commonItemDisplaySeen = true;
                } else {
                    legendaryItemDisplaySeen = true;
                }
                break;
            }
        }
    }

    private static int findTicketSlot(LocalPlayer player) {
        int fallback = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack.isEmpty() || !stack.is(Items.PAPER)) {
                continue;
            }
            if (fallback < 0) {
                fallback = i;
            }
            if (stack.getHoverName().getString().contains("ガチャチケット")) {
                return i;
            }
        }
        return fallback;
    }

    private static int countTicketItems(LocalPlayer player) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty()
                    && stack.is(Items.PAPER)
                    && stack.getHoverName().getString().contains("ガチャチケット")) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static int countAllItems(LocalPlayer player) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty()) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }

    // --- Helpers ---

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        try {
            if (client != null && client.options != null) {
                client.options.keyUse.setDown(false);
            }
        } catch (Throwable ignored) {
            // best-effort key release
        }
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT),
                        "FAIL",
                        msg,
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
                                new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), size));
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
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"fuguErrors\": ").append(fuguErrors).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"chestScreenSeen\": ").append(chestScreenSeen).append(",\n");
        sb.append("    \"commonItemDisplaySeen\": ").append(commonItemDisplaySeen).append(",\n");
        sb.append("    \"legendaryItemDisplaySeen\": ").append(legendaryItemDisplaySeen).append(",\n");
        sb.append("    \"commonAcceptOk\": ").append(commonAcceptOk).append(",\n");
        sb.append("    \"legendaryAcceptOk\": ").append(legendaryAcceptOk).append(",\n");
        sb.append("    \"commonResultChatSeen\": ").append(commonResultChatSeen).append(",\n");
        sb.append("    \"legendaryResultChatSeen\": ").append(legendaryResultChatSeen).append(",\n");
        sb.append("    \"rerollMenuSeen\": ").append(rerollMenuSeen).append(",\n");
        sb.append("    \"commonStagesSeen\": \"").append(escapeJson(stageSeenString(commonStagesSeenArr))).append("\",\n");
        sb.append("    \"legendaryStagesSeen\": \"").append(escapeJson(stageSeenString(legendaryStagesSeenArr))).append("\",\n");
        sb.append("    \"commonBarTexts\": \"").append(escapeJson(String.join("|", commonBarTextsSeen))).append("\",\n");
        sb.append("    \"legendaryBarTexts\": \"").append(escapeJson(String.join("|", legendaryBarTextsSeen))).append("\",\n");
        sb.append("    \"commonClickAtMs\": ").append(commonClickAtMs).append(",\n");
        sb.append("    \"commonResultShotAtMs\": ").append(commonResultShotAtMs).append(",\n");
        sb.append("    \"commonAcceptAtMs\": ").append(commonAcceptAtMs).append(",\n");
        sb.append("    \"legendaryClickAtMs\": ").append(legendaryClickAtMs).append(",\n");
        sb.append("    \"legendaryResultShotAtMs\": ").append(legendaryResultShotAtMs).append(",\n");
        sb.append("    \"rerollMenuShotAtMs\": ").append(rerollMenuShotAtMs).append(",\n");
        sb.append("    \"legendaryAcceptAtMs\": ").append(legendaryAcceptAtMs).append(",\n");
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("    \"fuguErrors\": ").append(fuguErrors).append("\n");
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
        String json = sb.toString();
        Files.writeString(dir.resolve("report.json"), json, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("summary.json"), json, StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report & summary to {} (status={})", dir, status);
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
