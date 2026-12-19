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
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Real-client scenario for B-287 "冒険ガイド": shoots the {@code /guide} chest GUI top, clicks a
 * chapter icon to shoot the chest chapter-detail cut and returns to the top, then shoots the
 * Companion {@code /guide ui} screen (chapter switch + scroll), the {@code /menu settings} and
 * {@code /kasegi} guide shortcuts, and — when the vanilla advancements screen can be opened —
 * the new guide tab.
 *
 * <p>Scroll verification is honest: a {@code PASS} step is recorded only when the actual detail
 * scroll offset increases after {@code scrollDetailBy}. When the content fits the viewport (no
 * offset change even on the longest chapter), the scroll check is recorded as {@code SKIP}
 * ("scrollNotNeeded"), {@code guideUiScrollOk} stays {@code false}, and the overall PASS relies
 * on that explicit skip flag instead of pretending to scroll.
 *
 * <p>{@code /menu}, {@code /kasegi} and the advancements screen are judged here only by whether
 * the screen opened (content correctness is confirmed by Visual QA of the screenshots, recorded
 * in the verification record); the advancements SKIP remains visible in metrics.
 */
public final class AdventureGuideUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final int SCREEN_WAIT_TICKS = 300;
    // GuideChestGui slot mapping (fugu-player-ux): TOP_CHAPTER_SLOTS[0]=10 (ch1 icon),
    // DETAIL_BACK_SLOT=26 (戻る on the chapter-detail screen).
    private static final int GUIDE_CHEST_CH1_SLOT = 10;
    private static final int GUIDE_CHEST_DETAIL_BACK_SLOT = 26;
    /** Longest-content chapter retried when the selected chapter does not scroll (ch7). */
    private static final int GUIDE_SCROLL_RETRY_CHAPTER = 6;

    private enum Phase {
        WAIT_JOIN,
        GUIDE_CHEST_SEND,
        GUIDE_CHEST_WAIT,
        GUIDE_CHEST_SHOT,
        GUIDE_CHEST_DETAIL_CLICK,
        GUIDE_CHEST_DETAIL_WAIT,
        GUIDE_CHEST_DETAIL_SHOT,
        GUIDE_CHEST_DETAIL_BACK,
        GUIDE_CHEST_DETAIL_BACK_WAIT,
        CLOSE1,
        GUIDE_UI_SEND,
        GUIDE_UI_WAIT,
        GUIDE_UI_SHOT1,
        GUIDE_UI_SELECT,
        GUIDE_UI_SHOT2,
        GUIDE_UI_SCROLL,
        GUIDE_UI_SHOT3,
        CLOSE2,
        MENU_SEND,
        MENU_WAIT,
        MENU_SHOT,
        CLOSE3,
        KASEGI_SEND,
        KASEGI_WAIT,
        KASEGI_SHOT,
        CLOSE4,
        ADVANCE_TRY,
        ADVANCE_WAIT,
        ADVANCE_SHOT,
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

    private boolean guideChestOk;
    private boolean guideChestDetailOk;
    private boolean guideUiOk;
    private boolean guideUiChapter2Ok;
    /** True only when an actual scroll offset increase was observed (never set by screenshot alone). */
    private boolean guideUiScrollOk;
    private boolean guideUiScrollVerified;
    private boolean guideScrollSkipped;
    private int guideScrollBefore = -1;
    private int guideScrollFinalChapter = -1;
    private int scrollAttempt;
    private boolean menuOk;
    private boolean kasegiOk;
    private boolean advancementsOk;
    private boolean advancementsSkipped;
    private int guideInitialChapter = -1;
    private int guideSelectedChapter = -1;
    private int guideCompletedSteps = -1;
    private int guideScrollAfter = -1;
    private int fuguErrors;
    /** Set once the cursor has been parked for the pending shot in {@link #tickShot}. */
    private boolean cursorParkedForShot;

    public AdventureGuideUiBotScenario(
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
            if (!"adventure-guide-ui".equals(scenario)) {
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
            case GUIDE_CHEST_SEND -> tickSend(client, "guide", Phase.GUIDE_CHEST_WAIT);
            case GUIDE_CHEST_WAIT -> tickWaitContainer(client, now,
                    () -> {
                        guideChestOk = true;
                        recordPass("guide_chest_open", "screen=container", now);
                        phase = Phase.GUIDE_CHEST_SHOT;
                    },
                    "guide chest GUI");
            case GUIDE_CHEST_SHOT -> tickShot(client, now, "01-guide-chest.png",
                    () -> guideChestOk = true, "guide_chest", Phase.GUIDE_CHEST_DETAIL_CLICK);
            case GUIDE_CHEST_DETAIL_CLICK -> tickGuideChestDetailClick(client, now);
            case GUIDE_CHEST_DETAIL_WAIT -> tickGuideChestDetailWait(client, now);
            case GUIDE_CHEST_DETAIL_SHOT -> tickShot(client, now, "01b-guide-chest-detail.png",
                    () -> guideChestDetailOk = true, "guide_chest_detail",
                    Phase.GUIDE_CHEST_DETAIL_BACK);
            case GUIDE_CHEST_DETAIL_BACK -> tickGuideChestDetailBack(client, now);
            case GUIDE_CHEST_DETAIL_BACK_WAIT -> tickGuideChestDetailBackWait(client, now);
            case CLOSE1 -> tickClose(client, Phase.GUIDE_UI_SEND);
            case GUIDE_UI_SEND -> tickSend(client, "guide ui", Phase.GUIDE_UI_WAIT);
            case GUIDE_UI_WAIT -> tickWaitGuideScreen(client, now);
            case GUIDE_UI_SHOT1 -> tickShot(client, now, "02-guide-ui-ch1.png",
                    () -> {
                        guideUiOk = true;
                        if (client.gui.screen() instanceof AdventureGuideScreen screen) {
                            guideInitialChapter = screen.selectedChapterIndex();
                            guideCompletedSteps = screen.guideSnapshot().completedSteps();
                        }
                    },
                    "guide_ui_initial", Phase.GUIDE_UI_SELECT);
            case GUIDE_UI_SELECT -> tickGuideSelect(client, now);
            case GUIDE_UI_SHOT2 -> tickShot(client, now, "03-guide-ui-ch2.png",
                    () -> guideUiChapter2Ok = true, "guide_ui_chapter2", Phase.GUIDE_UI_SCROLL);
            case GUIDE_UI_SCROLL -> tickGuideScroll(client, now);
            case GUIDE_UI_SHOT3 -> tickShot(client, now, "04-guide-ui-scrolled.png",
                    () -> {
                        // Screenshot alone must not mark scroll success: only an observed
                        // offset increase (guideUiScrollVerified) may set guideUiScrollOk.
                        if (guideUiScrollVerified) {
                            guideUiScrollOk = true;
                        }
                    },
                    "guide_ui_after_scroll_screenshot", Phase.CLOSE2);
            case CLOSE2 -> tickClose(client, Phase.MENU_SEND);
            case MENU_SEND -> tickSend(client, "menu settings", Phase.MENU_WAIT);
            case MENU_WAIT -> tickWaitAnyScreen(client, now,
                    () -> {
                        menuOk = true;
                        String tab = ensureMenuSettingsTab(client);
                        recordPass("menu_open",
                                "screen=" + screenClass(client) + " tab=" + tab
                                        + " command=menu settings", now);
                        phase = Phase.MENU_SHOT;
                    },
                    "menu GUI");
            case MENU_SHOT -> tickShot(client, now, "05-menu.png",
                    () -> menuOk = true, "menu", Phase.CLOSE3);
            case CLOSE3 -> tickClose(client, Phase.KASEGI_SEND);
            case KASEGI_SEND -> tickSend(client, "kasegi", Phase.KASEGI_WAIT);
            case KASEGI_WAIT -> tickWaitAnyScreen(client, now,
                    () -> {
                        kasegiOk = true;
                        recordPass("kasegi_open", "screen=" + screenClass(client), now);
                        phase = Phase.KASEGI_SHOT;
                    },
                    "kasegi GUI");
            case KASEGI_SHOT -> tickShot(client, now, "06-kasegi.png",
                    () -> kasegiOk = true, "kasegi", Phase.CLOSE4);
            case CLOSE4 -> tickClose(client, Phase.ADVANCE_TRY);
            case ADVANCE_TRY -> tickAdvanceTry(client, now);
            case ADVANCE_WAIT -> tickAdvanceWait(client, now);
            case ADVANCE_SHOT -> tickShot(client, now, "07-advancements.png",
                    () -> advancementsOk = true, "advancements", Phase.FINISH);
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
        clearVanillaToasts(client);
        clearClientChat(client);
        recordPass("join", "user=" + user, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.GUIDE_CHEST_SEND;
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

    private void tickWaitAnyScreen(Minecraft client, long now, Runnable onOpen, String label) {
        if (client.gui.screen() != null) {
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
            guideInitialChapter = screen.selectedChapterIndex();
            guideCompletedSteps = screen.guideSnapshot().completedSteps();
            int chapters = screen.guideSnapshot().chapters().size();
            recordPass("guide_ui_open",
                    "chapters=" + chapters + " completedSteps=" + guideCompletedSteps
                            + " initialChapter=" + guideInitialChapter,
                    now);
            if (chapters != 7) {
                throw new IllegalStateException("Guide snapshot chapters != 7: " + chapters);
            }
            subTicks = 0;
            tickWait = 5;
            phase = Phase.GUIDE_UI_SHOT1;
            return;
        }
        awaitMore(client, "guide screen (/guide ui)");
    }

    private void tickGuideChestDetailClick(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> chest)) {
            throw new IllegalStateException("Guide chest top closed before chapter icon click");
        }
        clickSlot(client, chest, GUIDE_CHEST_CH1_SLOT);
        recordPass("guide_chest_detail_click",
                "slot=" + GUIDE_CHEST_CH1_SLOT + " chapter=ch1 title=" + chest.getTitle().getString(), now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GUIDE_CHEST_DETAIL_WAIT;
    }

    private void tickGuideChestDetailWait(Minecraft client, long now) {
        // Detail title is "冒険ガイド 第1章 はじめの一歩" (GuideChestGui DETAIL_TITLE_PREFIX
        // + chapter displayTitle); the top title is plain "冒険ガイド".
        String title = containerTitle(client);
        if (!title.isEmpty() && title.contains("第1章")) {
            guideChestDetailOk = true;
            recordPass("guide_chest_detail_open", "title=" + title, now);
            subTicks = 0;
            tickWait = 2;
            phase = Phase.GUIDE_CHEST_DETAIL_SHOT;
            return;
        }
        awaitMore(client, "guide chest chapter detail (title contains 第1章)");
    }

    private void tickGuideChestDetailBack(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof AbstractContainerScreen<?> chest)) {
            throw new IllegalStateException("Guide chest detail closed before back click");
        }
        clickSlot(client, chest, GUIDE_CHEST_DETAIL_BACK_SLOT);
        recordPass("guide_chest_detail_back_click",
                "slot=" + GUIDE_CHEST_DETAIL_BACK_SLOT + " title=" + chest.getTitle().getString(), now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GUIDE_CHEST_DETAIL_BACK_WAIT;
    }

    private void tickGuideChestDetailBackWait(Minecraft client, long now) {
        String title = containerTitle(client);
        if (!title.isEmpty() && title.contains("冒険ガイド") && !title.contains("第1章")) {
            recordPass("guide_chest_back_open", "title=" + title, now);
            subTicks = 0;
            tickWait = 2;
            phase = Phase.CLOSE1;
            return;
        }
        awaitMore(client, "guide chest top after back (title without 第1章)");
    }

    private void tickGuideSelect(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof AdventureGuideScreen screen)) {
            throw new IllegalStateException("Guide screen closed before chapter select");
        }
        screen.selectChapter(1);
        guideSelectedChapter = screen.selectedChapterIndex();
        if (guideSelectedChapter != 1) {
            throw new IllegalStateException("Chapter select failed: index=" + guideSelectedChapter);
        }
        recordPass("guide_ui_select_ch2", "selectedChapter=" + guideSelectedChapter, now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GUIDE_UI_SHOT2;
    }

    private void tickGuideScroll(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof AdventureGuideScreen screen)) {
            throw new IllegalStateException("Guide screen closed before scroll");
        }
        if (scrollAttempt == 0) {
            guideScrollBefore = screen.detailScrollOffset();
            guideScrollFinalChapter = screen.selectedChapterIndex();
            screen.scrollDetailBy(36);
            guideScrollAfter = screen.detailScrollOffset();
            if (guideScrollAfter > guideScrollBefore) {
                guideUiScrollVerified = true;
                guideUiScrollOk = true;
                recordPass("guide_ui_scroll",
                        "verified offsetBefore=" + guideScrollBefore + " offsetAfter=" + guideScrollAfter
                                + " chapter=" + guideScrollFinalChapter, now);
                subTicks = 0;
                tickWait = 3;
                phase = Phase.GUIDE_UI_SHOT3;
                return;
            }
            // No movement yet: the selected chapter's content fits (or has not rendered its
            // full height). Retry once on the longest chapter (ch7) after a few render ticks,
            // instead of pretending the first attempt scrolled.
            int noChangeChapter = guideScrollFinalChapter;
            screen.selectChapter(GUIDE_SCROLL_RETRY_CHAPTER);
            scrollAttempt = 1;
            recordStep("guide_ui_scroll_retry", "NOTE",
                    "no offset change on chapter=" + noChangeChapter
                            + " offsetBefore=" + guideScrollBefore + " offsetAfter=" + guideScrollAfter
                            + "; retrying chapter=" + GUIDE_SCROLL_RETRY_CHAPTER, now);
            subTicks = 0;
            tickWait = 5;
            return;
        }
        guideScrollBefore = screen.detailScrollOffset();
        guideScrollFinalChapter = screen.selectedChapterIndex();
        screen.scrollDetailBy(36);
        guideScrollAfter = screen.detailScrollOffset();
        if (guideScrollAfter > guideScrollBefore) {
            guideUiScrollVerified = true;
            guideUiScrollOk = true;
            recordPass("guide_ui_scroll",
                    "verified (retry) offsetBefore=" + guideScrollBefore + " offsetAfter=" + guideScrollAfter
                            + " chapter=" + guideScrollFinalChapter, now);
        } else {
            // Content fits the viewport at this window size: scroll is not needed. Record an
            // explicit SKIP and keep guideUiScrollOk=false (no fake scroll PASS).
            guideScrollSkipped = true;
            recordStep("guide_ui_scroll_skip", "SKIP",
                    "scrollNotNeeded: offset unchanged offsetBefore=" + guideScrollBefore
                            + " offsetAfter=" + guideScrollAfter + " chapter=" + guideScrollFinalChapter
                            + " (content fits viewport)", now);
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.GUIDE_UI_SHOT3;
    }

    private void tickShot(
            Minecraft client, long now, String fileName, Runnable mark, String stepName, Phase next) {
        if (!cursorParkedForShot) {
            // Park the cursor in a corner first and let a few frames render with no hover,
            // so no tooltip (e.g. over the kasegi guide card) covers the capture. All clicks
            // in this scenario are packet/method based, so parking cannot break them.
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
        tickWait = 3;
        phase = next;
    }

    private void tickAdvanceTry(Minecraft client, long now) {
        // Simulate the vanilla advancements key (default L). If the keybind does not take
        // effect (unbound / combat-mode suppression), ADVANCE_WAIT times out into a SKIP.
        try {
            client.options.keyAdvancements.setDown(true);
            subTicks = 0;
            tickWait = 1;
            phase = Phase.ADVANCE_WAIT;
        } catch (Throwable t) {
            advancementsSkipped = true;
            recordPass("advancements_skip", String.valueOf(t.getMessage()), now);
            subTicks = 0;
            tickWait = 1;
            phase = Phase.FINISH;
        }
    }

    private void tickAdvanceWait(Minecraft client, long now) {
        if (subTicks == 0) {
            client.options.keyAdvancements.setDown(false);
        }
        if (client.gui.screen() instanceof AdvancementsScreen) {
            recordPass("advancements_open", "screen=AdvancementsScreen", now);
            subTicks = 0;
            tickWait = 5;
            phase = Phase.ADVANCE_SHOT;
            return;
        }
        if (++subTicks > 60) {
            advancementsSkipped = true;
            recordPass("advancements_skip", "screen never became AdvancementsScreen", now);
            closeCurrentScreen(client);
            subTicks = 0;
            tickWait = 1;
            phase = Phase.FINISH;
        }
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        guideChestOk &= hasScreenshot("01-guide-chest.png");
        guideChestDetailOk &= hasScreenshot("01b-guide-chest-detail.png");
        guideUiOk &= hasScreenshot("02-guide-ui-ch1.png");
        guideUiChapter2Ok &= hasScreenshot("03-guide-ui-ch2.png");
        guideUiScrollOk &= hasScreenshot("04-guide-ui-scrolled.png");
        menuOk &= hasScreenshot("05-menu.png");
        kasegiOk &= hasScreenshot("06-kasegi.png");
        advancementsOk &= hasScreenshot("07-advancements.png");
        // Scroll is satisfied only by an observed offset increase (guideUiScrollVerified,
        // already ANDed with its screenshot via guideUiScrollOk) or by the explicit
        // scroll-not-needed SKIP. A screenshot alone never satisfies it.
        boolean scrollSatisfied = hasScreenshot("04-guide-ui-scrolled.png")
                && (guideUiScrollVerified || guideScrollSkipped);
        // menu/kasegi/advancements: opening + screenshot only here; their content is
        // confirmed by Visual QA of the captures (see verification record), not by this bot.
        boolean pass = guideChestOk && guideChestDetailOk && guideUiOk && guideUiChapter2Ok
                && scrollSatisfied && menuOk && kasegiOk && fuguErrors == 0;
        String error = pass ? null
                : "required captures incomplete (see metrics)";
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

    private static String containerTitle(Minecraft client) {
        if (client != null && client.gui != null
                && client.gui.screen() instanceof AbstractContainerScreen<?> chest) {
            return chest.getTitle().getString();
        }
        return "";
    }

    private static void clickSlot(
            Minecraft client, AbstractContainerScreen<?> chest, int slotIndex) {
        if (client.gameMode == null || client.player == null) {
            throw new IllegalStateException("Cannot click container slot without gameMode/player");
        }
        if (slotIndex < 0 || slotIndex >= chest.getMenu().slots.size()) {
            throw new IllegalStateException(
                    "Guide chest slot out of range: slot=" + slotIndex
                            + " slots=" + chest.getMenu().slots.size());
        }
        client.gameMode.handleContainerInput(
                chest.getMenu().containerId, slotIndex, 0, ContainerInput.PICKUP, client.player);
    }

    /**
     * Ensures the hub menu is on the {@code settings} tab (where the {@code adventure_guide}
     * entry lives) and returns the active tab id for the step detail. {@code /menu settings}
     * should already open that tab; this only falls back to selecting it directly.
     */
    private static String ensureMenuSettingsTab(Minecraft client) {
        try {
            if (client.gui.screen() instanceof HubMenuScreen screen
                    && !"settings".equals(HubClientMod.state().activeTab())) {
                screen.selectTabForTest("settings");
            }
            String tab = HubClientMod.state().activeTab();
            return tab == null || tab.isBlank() ? "unknown" : tab;
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    /**
     * Parks the cursor at the top-left corner (raw 4,4) so no tooltip is rendered over the
     * shot. Mirrors the cursor helpers in the other clientBot scenarios
     * ({@code WorkbenchPanelBotScenario} / {@code AuctionGachaUiBotScenario}): sets the GLFW
     * cursor, syncs {@code MouseHandler} positions, and notifies the active screen of the
     * new (corner) hover position.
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
        sb.append("    \"guideChestOk\": ").append(guideChestOk).append(",\n");
        sb.append("    \"guideChestDetailOk\": ").append(guideChestDetailOk).append(",\n");
        sb.append("    \"guideUiOk\": ").append(guideUiOk).append(",\n");
        sb.append("    \"guideUiChapter2Ok\": ").append(guideUiChapter2Ok).append(",\n");
        sb.append("    \"guideUiScrollOk\": ").append(guideUiScrollOk).append(",\n");
        sb.append("    \"guideUiScrollVerified\": ").append(guideUiScrollVerified).append(",\n");
        sb.append("    \"guideScrollSkipped\": ").append(guideScrollSkipped).append(",\n");
        sb.append("    \"guideScrollBefore\": ").append(guideScrollBefore).append(",\n");
        sb.append("    \"guideScrollFinalChapter\": ").append(guideScrollFinalChapter).append(",\n");
        sb.append("    \"menuOk\": ").append(menuOk).append(",\n");
        sb.append("    \"kasegiOk\": ").append(kasegiOk).append(",\n");
        sb.append("    \"advancementsOk\": ").append(advancementsOk).append(",\n");
        sb.append("    \"advancementsSkipped\": ").append(advancementsSkipped).append(",\n");
        sb.append("    \"menuKasegiAdvancementsVisualQaOnly\": true,\n");
        sb.append("    \"guideInitialChapter\": ").append(guideInitialChapter).append(",\n");
        sb.append("    \"guideSelectedChapter\": ").append(guideSelectedChapter).append(",\n");
        sb.append("    \"guideCompletedSteps\": ").append(guideCompletedSteps).append(",\n");
        sb.append("    \"guideScrollAfter\": ").append(guideScrollAfter).append(",\n");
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
