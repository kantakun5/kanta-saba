package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.media.ClipboardImageReader;
import dev.fugu.companion.fabric.client.ChatMultilineText;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.ClipboardOwner;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-288 real-client OpenGL scenario ({@code chat-input-ui}): verifies the multiline chat
 * input (Shift+Enter inserts a line break without sending, plain Enter sends one message
 * with the break normalized to a single space), Up/Down cursor movement between lines,
 * the text Ctrl+V regression, and image Ctrl+V routed into the existing one-shot upload
 * path (the draft text stays untouched). No mock server or gateway is involved: the
 * upload-start client-chat notice is asserted even when MediaGateway is absent, and the
 * original OS clipboard contents are snapshotted before any clipboard manipulation and
 * restored in a finally-style path (finish and fail).
 */
public final class ChatInputUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final String LINE1 = "B288LINE1";
    private static final String LINE2 = "B288LINE2";
    private static final String MULTILINE_VALUE = LINE1 + "\n" + LINE2;
    private static final String SENT_TEXT = LINE1 + " " + LINE2;
    private static final String CLIP_TEXT = "B288CLIP";
    private static final String DRAFT_TEXT = "B288DRAFT";
    // Scenario-owned exact cursor expectations for MULTILINE_VALUE (both lines are 9 chars,
    // joined by one '\n' at offset 9): end of line 2 = 19, end of line 1 = 9. The mid-column
    // check uses line 2 col 5 (offset 15) -> line 1 col 5 (offset 5) to prove column keeping.
    // These are cross-checked against ChatMultilineText.verticalCursorOffset before use.
    private static final int EXPECTED_END_CURSOR = MULTILINE_VALUE.length();
    private static final int EXPECTED_LINE1_END_CURSOR = LINE1.length();
    private static final int MID_CURSOR_LINE2 = LINE1.length() + 1 + 5;
    private static final int EXPECTED_MID_UP_CURSOR = 5;
    private static final int EXPECTED_SCREENSHOTS = 3;
    private static final long SENT_WAIT_MS = 25_000L;
    private static final long IMAGE_WAIT_MS = 20_000L;
    private static final ClipboardOwner NOOP_OWNER = (clipboard, contents) -> {};

    private enum Phase {
        WAIT_JOIN,
        OPEN_MULTILINE,
        INPUT_LINE1,
        INPUT_SHIFT_ENTER,
        INPUT_LINE2,
        VERIFY_MULTILINE,
        SHOT_MULTILINE,
        CURSOR_UP_PRESS,
        CURSOR_UP_VERIFY,
        CURSOR_DOWN_PRESS,
        CURSOR_DOWN_VERIFY,
        CURSOR_MID_SETUP,
        CURSOR_MID_UP_PRESS,
        CURSOR_MID_UP_VERIFY,
        CURSOR_MID_DOWN_PRESS,
        CURSOR_MID_DOWN_VERIFY,
        CURSOR_RESTORE_END,
        SEND_ENTER,
        WAIT_SENT,
        SHOT_SENT,
        OPEN_TEXT_CHAT,
        TEXT_PASTE,
        VERIFY_TEXT_PASTE,
        IMAGE_SETUP,
        IMAGE_PRESS,
        WAIT_IMAGE,
        SHOT_IMAGE,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    /**
     * Multi-flavor transferable used for the synthetic image and for clipboard restore.
     * Holds materialized snapshot data per flavor so every restorable flavor the original
     * clipboard offered (image / string / file list) is put back, not just one of them.
     */
    private static final class SnapshotTransferable implements Transferable {
        private final Map<DataFlavor, Object> dataByFlavor;

        SnapshotTransferable(Map<DataFlavor, Object> dataByFlavor) {
            this.dataByFlavor = new LinkedHashMap<>(dataByFlavor);
        }

        static SnapshotTransferable single(DataFlavor flavor, Object data) {
            Map<DataFlavor, Object> map = new LinkedHashMap<>();
            map.put(flavor, data);
            return new SnapshotTransferable(map);
        }

        @Override
        public DataFlavor[] getTransferDataFlavors() {
            return dataByFlavor.keySet().toArray(new DataFlavor[0]);
        }

        @Override
        public boolean isDataFlavorSupported(DataFlavor flavor) {
            return dataByFlavor.containsKey(flavor);
        }

        @Override
        public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
            if (!isDataFlavorSupported(flavor)) {
                throw new UnsupportedFlavorException(flavor);
            }
            return dataByFlavor.get(flavor);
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

    private Phase phase = Phase.WAIT_JOIN;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private int failFlushTicks = -1;
    private int fuguErrors;

    private long phaseDeadlineMs;
    private GuiMessage sentBaseline;
    private GuiMessage imageBaseline;
    private int cursorBeforeUp = -1;
    private int cursorAfterUp = -1;
    private int cursorAfterDown = -1;
    private int cursorMidBeforeUp = -1;
    private int cursorMidAfterUp = -1;
    private int cursorMidAfterDown = -1;
    private int singleLineHeight = -1;
    private int singleLineY = -1;
    private int multilineHeight = -1;
    private int multilineY = -1;
    private int expectedMultilineHeight = -1;
    private int expectedMultilineY = -1;
    private boolean multilineOk;
    private boolean layoutOk;
    private boolean cursorUpOk;
    private boolean cursorDownOk;
    private boolean cursorEndUpOk;
    private boolean cursorEndDownOk;
    private boolean cursorMidUpOk;
    private boolean cursorMidDownOk;
    private boolean sentOk;
    private boolean textPasteOk;
    private boolean imagePasteOk;
    private boolean draftPreserved;
    private boolean uploadNoticeSeen;
    private String sentLine = "";
    private String uploadNoticeLine = "";
    private String multilineValueSeen = "";

    private boolean clipboardBackupAttempted;
    private boolean clipboardSnapshotUsable;
    private boolean clipboardBackupFailed;
    private boolean clipboardEmptyOriginal;
    private boolean clipboardRestored;
    private boolean clipboardRestoreOk;
    private final Map<DataFlavor, Object> savedSnapshot = new LinkedHashMap<>();

    public ChatInputUiBotScenario(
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
            if (!"chat-input-ui".equals(scenario)) {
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
            case OPEN_MULTILINE -> tickOpenMultiline(client);
            case INPUT_LINE1 -> tickInputLine1(client);
            case INPUT_SHIFT_ENTER -> tickInputShiftEnter(client);
            case INPUT_LINE2 -> tickInputLine2(client);
            case VERIFY_MULTILINE -> tickVerifyMultiline(client, now);
            case SHOT_MULTILINE -> tickShotMultiline(client, now);
            case CURSOR_UP_PRESS -> tickCursorUpPress(client);
            case CURSOR_UP_VERIFY -> tickCursorUpVerify(client, now);
            case CURSOR_DOWN_PRESS -> tickCursorDownPress(client);
            case CURSOR_DOWN_VERIFY -> tickCursorDownVerify(client, now);
            case CURSOR_MID_SETUP -> tickCursorMidSetup(client, now);
            case CURSOR_MID_UP_PRESS -> tickCursorMidUpPress(client);
            case CURSOR_MID_UP_VERIFY -> tickCursorMidUpVerify(client, now);
            case CURSOR_MID_DOWN_PRESS -> tickCursorMidDownPress(client);
            case CURSOR_MID_DOWN_VERIFY -> tickCursorMidDownVerify(client, now);
            case CURSOR_RESTORE_END -> tickCursorRestoreEnd(client, now);
            case SEND_ENTER -> tickSendEnter(client, now);
            case WAIT_SENT -> tickWaitSent(client, now);
            case SHOT_SENT -> tickShotSent(client, now);
            case OPEN_TEXT_CHAT -> tickOpenTextChat(client);
            case TEXT_PASTE -> tickTextPaste(client);
            case VERIFY_TEXT_PASTE -> tickVerifyTextPaste(client, now);
            case IMAGE_SETUP -> tickImageSetup(client);
            case IMAGE_PRESS -> tickImagePress(client, now);
            case WAIT_IMAGE -> tickWaitImage(client, now);
            case SHOT_IMAGE -> tickShotImage(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // --- Phases ---------------------------------------------------------------

    private void tickWaitJoin(Minecraft client, long now) {
        if (client.level == null || client.player == null || client.gui.screen() != null) {
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException("Timed out waiting to join the world");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        recordPass("join", "user=" + user, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.OPEN_MULTILINE;
    }

    private void tickOpenMultiline(Minecraft client) {
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 2;
            return;
        }
        subTicks = 0;
        tickWait = 1;
        phase = Phase.INPUT_LINE1;
    }

    private void tickInputLine1(Minecraft client) {
        ChatScreen chatScreen = requireChatScreen(client);
        chatScreen.insertText(LINE1, false);
        // Single-line layout baseline: with one line the widget must sit at the vanilla
        // 12px-high base row. The multiline layout check compares against this.
        EditBox input = inputOf(chatScreen);
        singleLineHeight = input.getHeight();
        singleLineY = input.getY();
        if (singleLineHeight != ChatMultilineText.BASE_WIDGET_HEIGHT_PX) {
            throw new IllegalStateException(
                    "Single-line baseline height mismatch: expected "
                            + ChatMultilineText.BASE_WIDGET_HEIGHT_PX
                            + " actual="
                            + singleLineHeight);
        }
        tickWait = 1;
        phase = Phase.INPUT_SHIFT_ENTER;
    }

    private void tickInputShiftEnter(Minecraft client) {
        ChatScreen chatScreen = requireChatScreen(client);
        chatScreen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, GLFW.GLFW_MOD_SHIFT));
        tickWait = 1;
        phase = Phase.INPUT_LINE2;
    }

    private void tickInputLine2(Minecraft client) {
        ChatScreen chatScreen = requireChatScreen(client);
        chatScreen.insertText(LINE2, false);
        tickWait = 2;
        phase = Phase.VERIFY_MULTILINE;
    }

    private void tickVerifyMultiline(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        EditBox input = inputOf(chatScreen);
        multilineValueSeen = input.getValue();
        if (!MULTILINE_VALUE.equals(multilineValueSeen)) {
            throw new IllegalStateException(
                    "Multiline value mismatch: expected ["
                            + MULTILINE_VALUE.replace("\n", "\\n")
                            + "] actual=["
                            + multilineValueSeen.replace("\n", "\\n")
                            + "]");
        }
        // Programmatic layout proof (not screenshot-only): with two lines the widget must
        // expand upward by exactly one line height from the single-line baseline, to the
        // Y/height the pure visibility calculation predicts for this screen height.
        int lineHeight = lineHeightOf(chatScreen);
        int visibleRows =
                ChatMultilineText.visibleRows(
                        ChatMultilineText.lineCount(multilineValueSeen), chatScreen.height, lineHeight);
        if (visibleRows != 2) {
            throw new IllegalStateException(
                    "Screen too small to verify 2-row expansion: visibleRows at height="
                            + chatScreen.height
                            + " lineHeight="
                            + lineHeight
                            + " is "
                            + visibleRows);
        }
        expectedMultilineHeight = ChatMultilineText.widgetHeight(visibleRows, lineHeight);
        expectedMultilineY = ChatMultilineText.widgetY(chatScreen.height, visibleRows, lineHeight);
        multilineHeight = input.getHeight();
        multilineY = input.getY();
        if (multilineHeight != expectedMultilineHeight || multilineY != expectedMultilineY) {
            throw new IllegalStateException(
                    "Multiline layout mismatch: expected height="
                            + expectedMultilineHeight
                            + " y="
                            + expectedMultilineY
                            + " actual height="
                            + multilineHeight
                            + " y="
                            + multilineY
                            + " (singleLineHeight="
                            + singleLineHeight
                            + " singleLineY="
                            + singleLineY
                            + ")");
        }
        if (!(multilineHeight > singleLineHeight && multilineY < singleLineY)) {
            throw new IllegalStateException(
                    "Multiline layout did not expand upward: single height="
                            + singleLineHeight
                            + " y="
                            + singleLineY
                            + " multiline height="
                            + multilineHeight
                            + " y="
                            + multilineY);
        }
        layoutOk = true;
        multilineOk = true;
        recordPass(
                "multiline_input",
                "value=B288LINE1\\nB288LINE2 screen=ChatScreen (not sent) layout height="
                        + multilineHeight
                        + " y="
                        + multilineY
                        + " singleHeight="
                        + singleLineHeight,
                now);
        tickWait = 3;
        phase = Phase.SHOT_MULTILINE;
    }

    private void tickShotMultiline(Minecraft client, long now) {
        requireChatScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-multiline-input.png");
        recordPass("multiline_shot", "screenshot=01-multiline-input.png", now);
        tickWait = 2;
        phase = Phase.CURSOR_UP_PRESS;
    }

    /**
     * Scenario-owned exact expectations, cross-checked against the pure vertical-movement
     * logic. The scenario (not the implementation) fixes the numbers: both lines are 9
     * chars, so line-2-end (19, col 9) must go to line-1-end (9, col 9) and back, and
     * line-2 col 5 (15) must go to line-1 col 5 (5) and back. A column-dropping fallback
     * (Up to line start / Down to line end) cannot satisfy the mid-column checks.
     */
    private static void assertPureVerticalExpectations() {
        int fromEndUp = ChatMultilineText.verticalCursorOffset(MULTILINE_VALUE, EXPECTED_END_CURSOR, -1);
        int fromLine1EndDown =
                ChatMultilineText.verticalCursorOffset(MULTILINE_VALUE, EXPECTED_LINE1_END_CURSOR, 1);
        int fromMidUp = ChatMultilineText.verticalCursorOffset(MULTILINE_VALUE, MID_CURSOR_LINE2, -1);
        int fromMidLine1Down =
                ChatMultilineText.verticalCursorOffset(MULTILINE_VALUE, EXPECTED_MID_UP_CURSOR, 1);
        if (fromEndUp != EXPECTED_LINE1_END_CURSOR
                || fromLine1EndDown != EXPECTED_END_CURSOR
                || fromMidUp != EXPECTED_MID_UP_CURSOR
                || fromMidLine1Down != MID_CURSOR_LINE2) {
            throw new IllegalStateException(
                    "Pure-logic vertical expectations disagree with scenario expectations: endUp="
                            + fromEndUp
                            + " line1EndDown="
                            + fromLine1EndDown
                            + " midUp="
                            + fromMidUp
                            + " midLine1Down="
                            + fromMidLine1Down);
        }
    }

    private void tickCursorUpPress(Minecraft client) {
        ChatScreen chatScreen = requireChatScreen(client);
        assertPureVerticalExpectations();
        cursorBeforeUp = inputOf(chatScreen).getCursorPosition();
        if (cursorBeforeUp != EXPECTED_END_CURSOR) {
            throw new IllegalStateException(
                    "Precondition cursor mismatch: expected line-2 end at "
                            + EXPECTED_END_CURSOR
                            + " actual="
                            + cursorBeforeUp);
        }
        chatScreen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_UP, 0, 0));
        tickWait = 2;
        phase = Phase.CURSOR_UP_VERIFY;
    }

    private void tickCursorUpVerify(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        EditBox input = inputOf(chatScreen);
        cursorAfterUp = input.getCursorPosition();
        if (!MULTILINE_VALUE.equals(input.getValue())) {
            throw new IllegalStateException(
                    "Value changed on Up: [" + input.getValue().replace("\n", "\\n") + "]");
        }
        if (cursorAfterUp != EXPECTED_LINE1_END_CURSOR) {
            throw new IllegalStateException(
                    "Up from line-2 end (col 9) must land exactly on line-1 end: expected "
                            + EXPECTED_LINE1_END_CURSOR
                            + " before="
                            + cursorBeforeUp
                            + " afterUp="
                            + cursorAfterUp);
        }
        cursorEndUpOk = true;
        recordPass(
                "cursor_up",
                "before=" + cursorBeforeUp + " afterUp=" + cursorAfterUp + " expected=" + EXPECTED_LINE1_END_CURSOR,
                now);
        tickWait = 1;
        phase = Phase.CURSOR_DOWN_PRESS;
    }

    private void tickCursorDownPress(Minecraft client) {
        ChatScreen chatScreen = requireChatScreen(client);
        chatScreen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_DOWN, 0, 0));
        tickWait = 2;
        phase = Phase.CURSOR_DOWN_VERIFY;
    }

    private void tickCursorDownVerify(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        cursorAfterDown = inputOf(chatScreen).getCursorPosition();
        if (cursorAfterDown != EXPECTED_END_CURSOR) {
            throw new IllegalStateException(
                    "Down from line-1 end (col 9) must return exactly to line-2 end: expected "
                            + EXPECTED_END_CURSOR
                            + " afterDown="
                            + cursorAfterDown);
        }
        cursorEndDownOk = true;
        recordPass(
                "cursor_down",
                "afterDown=" + cursorAfterDown + " expected=" + EXPECTED_END_CURSOR,
                now);
        tickWait = 1;
        phase = Phase.CURSOR_MID_SETUP;
    }

    private void tickCursorMidSetup(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        EditBox input = inputOf(chatScreen);
        assertPureVerticalExpectations();
        input.setCursorPosition(MID_CURSOR_LINE2);
        cursorMidBeforeUp = input.getCursorPosition();
        if (cursorMidBeforeUp != MID_CURSOR_LINE2) {
            throw new IllegalStateException(
                    "Mid-column setup failed: expected cursor "
                            + MID_CURSOR_LINE2
                            + " actual="
                            + cursorMidBeforeUp);
        }
        recordPass(
                "cursor_mid_setup",
                "cursor at line-2 col 5 offset=" + cursorMidBeforeUp + " expectedUp=" + EXPECTED_MID_UP_CURSOR,
                now);
        tickWait = 1;
        phase = Phase.CURSOR_MID_UP_PRESS;
    }

    private void tickCursorMidUpPress(Minecraft client) {
        ChatScreen chatScreen = requireChatScreen(client);
        chatScreen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_UP, 0, 0));
        tickWait = 2;
        phase = Phase.CURSOR_MID_UP_VERIFY;
    }

    private void tickCursorMidUpVerify(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        EditBox input = inputOf(chatScreen);
        cursorMidAfterUp = input.getCursorPosition();
        if (!MULTILINE_VALUE.equals(input.getValue())) {
            throw new IllegalStateException(
                    "Value changed on mid-column Up: [" + input.getValue().replace("\n", "\\n") + "]");
        }
        if (cursorMidAfterUp != EXPECTED_MID_UP_CURSOR) {
            throw new IllegalStateException(
                    "Up from line-2 col 5 must keep the column exactly: expected "
                            + EXPECTED_MID_UP_CURSOR
                            + " before="
                            + cursorMidBeforeUp
                            + " afterUp="
                            + cursorMidAfterUp);
        }
        cursorMidUpOk = true;
        cursorUpOk = true;
        recordPass(
                "cursor_mid_up",
                "before=" + cursorMidBeforeUp + " afterUp=" + cursorMidAfterUp + " expected=" + EXPECTED_MID_UP_CURSOR,
                now);
        tickWait = 1;
        phase = Phase.CURSOR_MID_DOWN_PRESS;
    }

    private void tickCursorMidDownPress(Minecraft client) {
        ChatScreen chatScreen = requireChatScreen(client);
        chatScreen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_DOWN, 0, 0));
        tickWait = 2;
        phase = Phase.CURSOR_MID_DOWN_VERIFY;
    }

    private void tickCursorMidDownVerify(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        cursorMidAfterDown = inputOf(chatScreen).getCursorPosition();
        if (cursorMidAfterDown != MID_CURSOR_LINE2) {
            throw new IllegalStateException(
                    "Down from line-1 col 5 must return exactly to line-2 col 5: expected "
                            + MID_CURSOR_LINE2
                            + " afterDown="
                            + cursorMidAfterDown);
        }
        cursorMidDownOk = true;
        cursorDownOk = true;
        recordPass(
                "cursor_mid_down",
                "afterDown=" + cursorMidAfterDown + " expected=" + MID_CURSOR_LINE2,
                now);
        tickWait = 1;
        phase = Phase.CURSOR_RESTORE_END;
    }

    private void tickCursorRestoreEnd(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        EditBox input = inputOf(chatScreen);
        input.setCursorPosition(EXPECTED_END_CURSOR);
        int cursor = input.getCursorPosition();
        if (cursor != EXPECTED_END_CURSOR) {
            throw new IllegalStateException(
                    "Cursor restore to line-2 end failed: expected "
                            + EXPECTED_END_CURSOR
                            + " actual="
                            + cursor);
        }
        recordPass("cursor_restore_end", "cursor=" + cursor, now);
        tickWait = 1;
        phase = Phase.SEND_ENTER;
    }

    private void tickSendEnter(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        sentBaseline = newestMessage(client);
        chatScreen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
        recordPass("enter_sent", "sent multiline draft via plain Enter", now);
        phaseDeadlineMs = now + SENT_WAIT_MS;
        tickWait = 1;
        phase = Phase.WAIT_SENT;
    }

    private void tickWaitSent(Minecraft client, long now) {
        List<String> lines = chatStringsNewerThan(client, sentBaseline);
        for (String line : lines) {
            if (line.contains(MULTILINE_VALUE)) {
                throw new IllegalStateException(
                        "Sent message still contains a raw newline (not normalized): " + line);
            }
            if (line.contains(SENT_TEXT)) {
                sentOk = true;
                sentLine = line;
            }
        }
        if (sentOk) {
            recordPass("sent_single_line", "chatLine=" + sentLine, now);
            tickWait = 2;
            phase = Phase.SHOT_SENT;
            return;
        }
        if (now > phaseDeadlineMs) {
            throw new IllegalStateException(
                    "Normalized sent line [" + SENT_TEXT + "] not seen within 25s; newerLines=" + lines);
        }
    }

    private void tickShotSent(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "02-sent-single-line.png");
        recordPass("sent_shot", "screenshot=02-sent-single-line.png", now);
        tickWait = 2;
        phase = Phase.OPEN_TEXT_CHAT;
    }

    private void tickOpenTextChat(Minecraft client) {
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 2;
            return;
        }
        tickWait = 1;
        phase = Phase.TEXT_PASTE;
    }

    private void tickTextPaste(Minecraft client) {
        ChatScreen chatScreen = requireChatScreen(client);
        EditBox input = inputOf(chatScreen);
        // Snapshot the operator's clipboard once, before any clipboard write below.
        backupClipboardOnce();
        // Text clipboard via both the vanilla GLFW path (EditBox paste source) and AWT
        // (so the image-clipboard check reliably sees "no image" and falls through).
        client.keyboardHandler.setClipboard(CLIP_TEXT);
        Toolkit.getDefaultToolkit()
                .getSystemClipboard()
                .setContents(new StringSelection(CLIP_TEXT), NOOP_OWNER);
        input.setValue("");
        input.setCursorPosition(0);
        chatScreen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_V, 0, GLFW.GLFW_MOD_CONTROL));
        tickWait = 2;
        phase = Phase.VERIFY_TEXT_PASTE;
    }

    private void tickVerifyTextPaste(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        EditBox input = inputOf(chatScreen);
        String value = input.getValue();
        if (!CLIP_TEXT.equals(value)) {
            throw new IllegalStateException(
                    "Text Ctrl+V did not paste [" + CLIP_TEXT + "]; actual=[" + value + "]");
        }
        textPasteOk = true;
        recordPass("text_paste", "Ctrl+V pasted text clipboard B288CLIP", now);
        input.setValue("");
        tickWait = 1;
        phase = Phase.IMAGE_SETUP;
    }

    private void tickImageSetup(Minecraft client) {
        ChatScreen chatScreen = requireChatScreen(client);
        EditBox input = inputOf(chatScreen);
        ClipboardImageReader.ensureAwtClipboardAllowed();
        backupClipboardOnce();
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(0xFF28536B, true));
            graphics.fillRect(0, 0, 32, 32);
        } finally {
            graphics.dispose();
        }
        Toolkit.getDefaultToolkit()
                .getSystemClipboard()
                .setContents(SnapshotTransferable.single(DataFlavor.imageFlavor, image), NOOP_OWNER);
        input.setValue(DRAFT_TEXT);
        input.setCursorPosition(DRAFT_TEXT.length());
        tickWait = 2;
        phase = Phase.IMAGE_PRESS;
    }

    private void tickImagePress(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        imageBaseline = newestMessage(client);
        uploadNoticeSeen = false;
        chatScreen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_V, 0, GLFW.GLFW_MOD_CONTROL));
        recordPass("image_paste_sent", "Ctrl+V with synthetic image clipboard; draft=B288DRAFT", now);
        phaseDeadlineMs = now + IMAGE_WAIT_MS;
        tickWait = 1;
        phase = Phase.WAIT_IMAGE;
    }

    private void tickWaitImage(Minecraft client, long now) {
        ChatScreen chatScreen = requireChatScreen(client);
        List<String> lines = chatStringsNewerThan(client, imageBaseline);
        for (String line : lines) {
            // Existing uploadNow start notice is "[fugu] 一撃 upload… (N bytes)"; accept the
            // "一括 upload" wording too in case L1 rewords it.
            if (line.contains("一撃 upload") || line.contains("一括 upload") || line.contains("upload… (")) {
                uploadNoticeSeen = true;
                uploadNoticeLine = line;
            }
        }
        if (uploadNoticeSeen) {
            String draft = inputOf(chatScreen).getValue();
            if (!DRAFT_TEXT.equals(draft)) {
                throw new IllegalStateException(
                        "Draft changed on image Ctrl+V: expected ["
                                + DRAFT_TEXT
                                + "] actual=["
                                + draft
                                + "] notice="
                                + uploadNoticeLine);
            }
            draftPreserved = true;
            imagePasteOk = true;
            recordPass("image_paste", "notice=" + uploadNoticeLine + " draft preserved", now);
            tickWait = 2;
            phase = Phase.SHOT_IMAGE;
            return;
        }
        if (now > phaseDeadlineMs) {
            throw new IllegalStateException(
                    "Upload-start notice not seen within 20s after image Ctrl+V; newerLines=" + lines);
        }
    }

    private void tickShotImage(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "03-image-paste.png");
        recordPass("image_shot", "screenshot=03-image-paste.png", now);
        tickWait = 2;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        restoreClipboardQuietly();
        boolean pass = multilineOk
                && layoutOk
                && cursorUpOk
                && cursorDownOk
                && cursorEndUpOk
                && cursorEndDownOk
                && cursorMidUpOk
                && cursorMidDownOk
                && sentOk
                && textPasteOk
                && imagePasteOk
                && draftPreserved
                && uploadNoticeSeen
                && clipboardRestoreOk
                && fuguErrors == 0
                && screenshots.size() == EXPECTED_SCREENSHOTS
                && hasScreenshot("01-multiline-input.png")
                && hasScreenshot("02-sent-single-line.png")
                && hasScreenshot("03-image-paste.png");
        String error = null;
        if (!pass) {
            error = "chat-input-ui incomplete: multiline=" + multilineOk
                    + " layout=" + layoutOk
                    + " cursorUp=" + cursorUpOk
                    + " cursorDown=" + cursorDownOk
                    + " cursorEndUp=" + cursorEndUpOk
                    + " cursorEndDown=" + cursorEndDownOk
                    + " cursorMidUp=" + cursorMidUpOk
                    + " cursorMidDown=" + cursorMidDownOk
                    + " sent=" + sentOk
                    + " textPaste=" + textPasteOk
                    + " imagePaste=" + imagePasteOk
                    + " draftPreserved=" + draftPreserved
                    + " uploadNotice=" + uploadNoticeSeen
                    + " clipboardRestoreOk=" + clipboardRestoreOk
                    + " clipboardBackupFailed=" + clipboardBackupFailed
                    + " fuguErrors=" + fuguErrors
                    + " screenshots=" + screenshots.size();
        }
        closeCurrentScreen(client);
        finished = true;
        phase = Phase.DONE;
        writeReport(pass ? "PASS" : "FAIL", error, now);
        writeDoneFlag(client, pass ? "PASS" : "FAIL");
        shutdownClient(client);
    }

    // --- Chat input / clipboard inspection ------------------------------------

    private static ChatScreen requireChatScreen(Minecraft client) {
        if (client.gui.screen() instanceof ChatScreen chatScreen) {
            return chatScreen;
        }
        throw new IllegalStateException("ChatScreen is not open (screen=" + client.gui.screen() + ")");
    }

    private static EditBox inputOf(ChatScreen chatScreen) {
        try {
            Field field = ChatScreen.class.getDeclaredField("input");
            field.setAccessible(true);
            Object value = field.get(chatScreen);
            if (value instanceof EditBox editBox) {
                return editBox;
            }
            throw new IllegalStateException("ChatScreen.input is not an EditBox: " + value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to read ChatScreen.input", e);
        }
    }

    private static int lineHeightOf(ChatScreen screen) {
        Font font = screen.getFont();
        return font != null && font.lineHeight > 0
                ? font.lineHeight
                : ChatMultilineText.DEFAULT_LINE_HEIGHT_PX;
    }

    /**
     * Materializes every restorable flavor of the current OS clipboard contents exactly
     * once (image / string / file list), before any clipboard write, so the original
     * contents can be restored even though AWT native transferables may read the clipboard
     * lazily. Clipboard contents themselves are never logged. Any snapshot failure aborts
     * the scenario BEFORE the clipboard is touched: the operator's contents stay intact
     * and the restore path never overwrites them with an empty placeholder.
     */
    private void backupClipboardOnce() {
        if (clipboardBackupAttempted) {
            return;
        }
        clipboardBackupAttempted = true;
        ClipboardImageReader.ensureAwtClipboardAllowed();
        Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
        Transferable contents;
        try {
            contents = clipboard.getContents(null);
        } catch (Throwable t) {
            clipboardBackupFailed = true;
            throw new IllegalStateException(
                    "Clipboard snapshot failed (getContents); aborting before any clipboard write", t);
        }
        if (contents == null) {
            clipboardEmptyOriginal = true;
            clipboardSnapshotUsable = true;
            return;
        }
        try {
            if (contents.isDataFlavorSupported(DataFlavor.imageFlavor)) {
                Object data = contents.getTransferData(DataFlavor.imageFlavor);
                if (!(data instanceof Image image)) {
                    throw new IllegalStateException("Clipboard image flavor is not an Image");
                }
                savedSnapshot.put(DataFlavor.imageFlavor, copyImage(image));
            }
            if (contents.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                Object data = contents.getTransferData(DataFlavor.stringFlavor);
                if (!(data instanceof String text)) {
                    throw new IllegalStateException("Clipboard string flavor is not a String");
                }
                savedSnapshot.put(DataFlavor.stringFlavor, text);
            }
            if (contents.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                Object data = contents.getTransferData(DataFlavor.javaFileListFlavor);
                if (!(data instanceof List<?> list)) {
                    throw new IllegalStateException("Clipboard file-list flavor is not a List");
                }
                savedSnapshot.put(DataFlavor.javaFileListFlavor, new ArrayList<>(list));
            }
        } catch (IllegalStateException t) {
            clipboardBackupFailed = true;
            throw t;
        } catch (Throwable t) {
            clipboardBackupFailed = true;
            throw new IllegalStateException(
                    "Clipboard snapshot failed for a supported flavor; aborting before any clipboard write", t);
        }
        if (savedSnapshot.isEmpty()) {
            clipboardBackupFailed = true;
            throw new IllegalStateException(
                    "Clipboard has no materializable flavor (image/string/file-list); "
                            + "aborting before any clipboard write");
        }
        clipboardSnapshotUsable = true;
    }

    /**
     * Restores the snapshotted clipboard contents (all flavors) and verifies by re-reading
     * that they match. Runs on both the finish and fail paths. When no usable snapshot
     * exists (snapshot itself failed before any write, or the clipboard was never touched)
     * the clipboard is left alone rather than overwritten with a placeholder.
     */
    private void restoreClipboardQuietly() {
        if (!clipboardBackupAttempted || clipboardRestored) {
            return;
        }
        clipboardRestored = true;
        if (!clipboardSnapshotUsable) {
            LOG.warn("clientBot clipboard restore skipped: no usable snapshot (backupFailed={})",
                    clipboardBackupFailed);
            clipboardRestoreOk = false;
            return;
        }
        try {
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            if (clipboardEmptyOriginal || savedSnapshot.isEmpty()) {
                clipboard.setContents(new StringSelection(""), NOOP_OWNER);
            } else {
                clipboard.setContents(new SnapshotTransferable(savedSnapshot), NOOP_OWNER);
            }
            clipboardRestoreOk = verifyClipboardRestored(clipboard);
            if (!clipboardRestoreOk) {
                LOG.warn("clientBot clipboard restore verification mismatch");
            }
        } catch (Throwable t) {
            clipboardRestoreOk = false;
            LOG.warn("clientBot clipboard restore failed: {}", t.getClass().getSimpleName());
        }
    }

    /** Best-effort post-restore check: every snapshotted flavor must read back equal. */
    private boolean verifyClipboardRestored(Clipboard clipboard) {
        Transferable now;
        try {
            now = clipboard.getContents(null);
        } catch (Throwable t) {
            return false;
        }
        if (clipboardEmptyOriginal || savedSnapshot.isEmpty()) {
            if (now == null) {
                return true;
            }
            try {
                return now.isDataFlavorSupported(DataFlavor.stringFlavor)
                        && "".equals(now.getTransferData(DataFlavor.stringFlavor));
            } catch (Throwable t) {
                return false;
            }
        }
        if (now == null) {
            return false;
        }
        try {
            for (Map.Entry<DataFlavor, Object> entry : savedSnapshot.entrySet()) {
                DataFlavor flavor = entry.getKey();
                if (!now.isDataFlavorSupported(flavor)) {
                    return false;
                }
                Object restored = now.getTransferData(flavor);
                Object expected = entry.getValue();
                if (flavor.equals(DataFlavor.imageFlavor)) {
                    if (!(restored instanceof Image restoredImage) || !(expected instanceof Image expectedImage)) {
                        return false;
                    }
                    if (!sameImageRgb(expectedImage, restoredImage)) {
                        return false;
                    }
                } else if (!expected.equals(restored)) {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Dimensions plus an alpha-masked RGB pixel hash (OS clipboard round-trips may drop alpha). */
    private static boolean sameImageRgb(Image first, Image second) {
        if (Math.max(1, first.getWidth(null)) != Math.max(1, second.getWidth(null))
                || Math.max(1, first.getHeight(null)) != Math.max(1, second.getHeight(null))) {
            return false;
        }
        return rgbHash(first) == rgbHash(second);
    }

    private static long rgbHash(Image image) {
        int width = Math.max(1, image.getWidth(null));
        int height = Math.max(1, image.getHeight(null));
        BufferedImage buffered = copyImage(image);
        long hash = 1469598103934665603L;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgb = buffered.getRGB(x, y) & 0xFFFFFF;
                hash ^= rgb + 0x9E3779B97F4A7C15L;
                hash *= 1099511628211L;
            }
        }
        return hash;
    }

    private static BufferedImage copyImage(Image image) {
        int width = Math.max(1, image.getWidth(null));
        int height = Math.max(1, image.getHeight(null));
        BufferedImage copy = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = copy.createGraphics();
        try {
            graphics.drawImage(image, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return copy;
    }

    /** Newest chat message (index 0; history is newest-first), or {@code null} when empty. */
    private static GuiMessage newestMessage(Minecraft client) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return null;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (chat == null) {
            return null;
        }
        List<GuiMessage> messages = ((ChatMessagesAccessor) (Object) chat).fugu$allMessages();
        if (messages == null || messages.isEmpty()) {
            return null;
        }
        return messages.get(0);
    }

    /**
     * Plain texts of messages newer than {@code baseline}: scans from index 0 and stops
     * (exclusive) at the baseline reference. A {@code null} baseline collects everything.
     */
    private static List<String> chatStringsNewerThan(Minecraft client, GuiMessage baseline) {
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
            if (baseline != null && message == baseline) {
                break;
            }
            if (message != null && message.content() != null) {
                out.add(message.content().getString());
            }
        }
        return out;
    }

    private boolean hasScreenshot(String name) {
        for (ScreenshotRecord shot : screenshots) {
            if (shot.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    // --- Shared harness helpers (ChatButtonsUiBotScenario style) ---------------

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        restoreClipboardQuietly();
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
        sb.append("    \"multilineOk\": ").append(multilineOk).append(",\n");
        sb.append("    \"multilineValue\": \"").append(escapeJson(multilineValueSeen)).append("\",\n");
        sb.append("    \"cursorBeforeUp\": ").append(cursorBeforeUp).append(",\n");
        sb.append("    \"cursorAfterUp\": ").append(cursorAfterUp).append(",\n");
        sb.append("    \"cursorAfterDown\": ").append(cursorAfterDown).append(",\n");
        sb.append("    \"cursorUpOk\": ").append(cursorUpOk).append(",\n");
        sb.append("    \"cursorDownOk\": ").append(cursorDownOk).append(",\n");
        sb.append("    \"cursorEndUpOk\": ").append(cursorEndUpOk).append(",\n");
        sb.append("    \"cursorEndDownOk\": ").append(cursorEndDownOk).append(",\n");
        sb.append("    \"cursorMidBeforeUp\": ").append(cursorMidBeforeUp).append(",\n");
        sb.append("    \"cursorMidAfterUp\": ").append(cursorMidAfterUp).append(",\n");
        sb.append("    \"cursorMidAfterDown\": ").append(cursorMidAfterDown).append(",\n");
        sb.append("    \"cursorMidUpOk\": ").append(cursorMidUpOk).append(",\n");
        sb.append("    \"cursorMidDownOk\": ").append(cursorMidDownOk).append(",\n");
        sb.append("    \"layoutOk\": ").append(layoutOk).append(",\n");
        sb.append("    \"singleLineHeight\": ").append(singleLineHeight).append(",\n");
        sb.append("    \"singleLineY\": ").append(singleLineY).append(",\n");
        sb.append("    \"multilineHeight\": ").append(multilineHeight).append(",\n");
        sb.append("    \"multilineY\": ").append(multilineY).append(",\n");
        sb.append("    \"expectedMultilineHeight\": ").append(expectedMultilineHeight).append(",\n");
        sb.append("    \"expectedMultilineY\": ").append(expectedMultilineY).append(",\n");
        sb.append("    \"sentOk\": ").append(sentOk).append(",\n");
        sb.append("    \"sentLine\": \"").append(escapeJson(sentLine)).append("\",\n");
        sb.append("    \"textPasteOk\": ").append(textPasteOk).append(",\n");
        sb.append("    \"imagePasteOk\": ").append(imagePasteOk).append(",\n");
        sb.append("    \"draftPreserved\": ").append(draftPreserved).append(",\n");
        sb.append("    \"uploadNoticeSeen\": ").append(uploadNoticeSeen).append(",\n");
        sb.append("    \"uploadNoticeLine\": \"").append(escapeJson(uploadNoticeLine)).append("\",\n");
        sb.append("    \"clipboardBackupFailed\": ").append(clipboardBackupFailed).append(",\n");
        sb.append("    \"clipboardSnapshotFlavorCount\": ").append(savedSnapshot.size()).append(",\n");
        sb.append("    \"clipboardEmptyOriginal\": ").append(clipboardEmptyOriginal).append(",\n");
        sb.append("    \"clipboardRestoreOk\": ").append(clipboardRestoreOk).append(",\n");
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
