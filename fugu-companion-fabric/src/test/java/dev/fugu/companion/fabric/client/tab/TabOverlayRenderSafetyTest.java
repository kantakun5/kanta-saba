package dev.fugu.companion.fabric.client.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Static guard for B-215 unified MC UI v2 Companion TAB overlay safety, MC 26.2 backdrop contract,
 * dedicated channel usage, and PlayerTabOverlayMixin coexistence with FuguJukebox listening chips.
 */
class TabOverlayRenderSafetyTest {
    private static final Path SCREEN =
            Path.of(
                    "src/client/java/dev/fugu/companion/fabric/client/tab/TabOverlayScreen.java");
    private static final Path CONTROLLER =
            Path.of(
                    "src/client/java/dev/fugu/companion/fabric/client/tab/TabOverlayController.java");
    private static final Path NETWORKING =
            Path.of(
                    "src/client/java/dev/fugu/companion/fabric/client/tab/TabNetworking.java");
    private static final Path MIXIN =
            Path.of(
                    "src/client/java/dev/fugu/companion/fabric/client/mixin/PlayerTabOverlayMixin.java");
    private static final Path NORMAL_TAB_RENDERER =
            Path.of(
                    "src/client/java/dev/fugu/companion/fabric/client/tab/NormalTabHudRenderer.java");

    @Test
    void renderPathHasNoNetworkFileOrThreadWorkAndUsesUnifiedMcUiV2() throws IOException {
        String source = Files.readString(SCREEN);
        String paint = methodBody(source, "private void paint(");
        for (String banned :
                List.of(
                        "sendCommand",
                        "TabNetworking.sendRequest",
                        "state.tick(",
                        "Files.",
                        "new Thread",
                        "CompletableFuture",
                        "java.net",
                        "join(",
                        "Thread.sleep")) {
            assertFalse(paint.contains(banned), "render must not use " + banned);
        }
        String render = methodBody(source, "public void extractRenderState(");
        assertFalse(render.contains("sendCommand"), "extractRenderState must not send commands");
        assertFalse(render.contains("state.tick("), "extractRenderState must not drive requests");

        // MC 26.2 backdrop contract: extractBackground draws backdrop once; paint/extractRenderState never duplicate it
        assertEquals(
                1,
                count(source, "public void extractBackground("),
                "extractBackground must be overridden once");
        String bg = methodBody(source, "public void extractBackground(");
        assertTrue(
                bg.contains("McGuiChrome.drawScreenBackdrop("),
                "extractBackground must draw McGuiChrome.drawScreenBackdrop");
        assertFalse(
                paint.contains("drawScreenBackdrop"),
                "paint must not duplicate drawScreenBackdrop");
        assertFalse(
                paint.contains("extractBackground"),
                "paint must not call extractBackground");
        assertFalse(
                render.contains("drawScreenBackdrop"),
                "extractRenderState must not duplicate drawScreenBackdrop");
        assertFalse(
                render.contains("extractBackground"),
                "extractRenderState must not call extractBackground");

        assertFalse(source.contains("setScreenAndShow"), "setScreenAndShow is forbidden");
        assertTrue(source.contains("closeRequested"), "Esc closes from tick, not render");
        assertTrue(source.contains("computeUnified"), "uses unified MC UI v2 layout");
        assertTrue(source.contains("backToList"), "narrow detail view has a back route");
        assertTrue(source.contains("MAX_SEARCH_CHARS"), "UUID-length search limit");
        assertTrue(source.contains("TabTextField"), "search field scrolls to the caret");
        assertTrue(source.contains("rowUnderCursor"), "clicks resolve the row under the cursor");
        assertFalse(source.contains("rows.get(0)"), "no fixed first-row index for clicks");
        assertTrue(source.contains("PlayerFaceExtractor.extractRenderState"), "faces use the skin");
        assertTrue(source.contains("rowFailureLogged"), "skin/row failure does not kill the list");

        // Unified MC UI v2 stone/wood/well/parchment chrome & no legacy vanilla TAB redraw or dark hardcodes
        assertTrue(source.contains("McGuiChrome.drawTexturedContainerPanel"), "MC UI v2 stone container");
        assertTrue(source.contains("McGuiChrome.drawWoodHeaderBar"), "MC UI v2 spruce wood header");
        assertTrue(source.contains("McGuiChrome.drawInsetWell"), "MC UI v2 recessed list well");
        assertTrue(source.contains("McGuiChrome.drawStoneCard"), "MC UI v2 stone player cards");
        assertTrue(source.contains("McGuiChrome.drawParchmentSpeechBox"), "MC UI v2 parchment card");
        assertTrue(source.contains("McGuiChrome.drawDividerVertical"), "MC UI v2 2-pane divider");
        assertTrue(source.contains("McUiPalette.PARCHMENT_TEXT"), "MC UI v2 dark ink on parchment");
        assertTrue(source.contains("McUiPalette.DISABLED_BTN_BG"), "light-stone disabled button");
        assertTrue(source.contains("setComponentTooltipForNextFrame"), "trade hover tooltip");
        assertFalse(source.contains("drawServerTab"), "legacy vanilla TAB redraw must be removed");
        assertFalse(source.contains("0xF01E1E1E"), "legacy dark panel background must be removed");
        assertFalse(source.contains("0xFF4A4A4A"), "legacy dark title bar must be removed");

        // Pay only starts intent flow; confirmation stays in the server GUI.
        assertFalse(source.contains("\"pay confirm"), "the client must not confirm a payment");
        assertFalse(source.contains("CompanionHudState"), "the client must not read HUD balance state");
        assertFalse(source.contains("MoneyHud"), "the client must not read the money HUD");
    }

    @Test
    void usesDedicatedChannelAndClearsHarnessPinOnClose() throws IOException {
        String controller = Files.readString(CONTROLLER);
        String screen = Files.readString(SCREEN);
        String networking = Files.readString(NETWORKING);
        assertFalse(controller.contains("ALLOW_GAME"), "chat interception hack must be removed");
        assertFalse(screen.contains("ALLOW_GAME"), "screen must not use ALLOW_GAME");
        assertTrue(controller.contains("onTabPacket"), "dedicated S2C packet entrypoint");
        assertTrue(controller.contains("TabNetworking.sendRequest"), "dedicated C2S channel send");
        assertTrue(controller.contains("sendPay"), "dedicated C2S pay channel send");
        assertTrue(controller.contains("PauseScreen"), "focus-loss Esc guard");
        assertTrue(controller.contains("suppressPauseUntil"), "one-shot pause suppression");
        assertFalse(controller.contains("\"pay confirm"), "the client must not confirm a payment");
        assertTrue(networking.contains("\"tab_s2c\""), "registers fugu:tab_s2c");
        assertTrue(networking.contains("\"tab_c2s\""), "registers fugu:tab_c2s");

        // Defensive harness pin reset inside closeScreen
        String closeScreen = methodBody(controller, "private static void closeScreen(");
        assertTrue(
                closeScreen.contains("overlayPinnedByHarness = false;"),
                "closeScreen must defensively reset overlayPinnedByHarness");

        // Pay availability must be gated strictly on fugu:tab_c2s capability, never chat /pay fallback.
        assertFalse(
                controller.contains("TabNetworking.canSend() || hasCommand"),
                "pay availability must not enable when fugu:tab_c2s is unavailable");
        assertTrue(
                controller.contains("static boolean sendPay("),
                "sendPay must report send success/failure");
        assertTrue(
                screen.contains("if (!TabNetworking.canSend())"),
                "pay submission must guard against unregistered fugu:tab_c2s");
        assertTrue(
                screen.contains("state.failPaySend("),
                "pay submission must recover cleanly when C2S send returns false");
        assertFalse(
                TabOverlayController.sendPay(null, null),
                "sendPay must safely return false when client/request is null");

        // Phase 1 (B-215R): /pay does not exist yet. Pay availability is fixed false, sendPay is
        // hard-disabled (FGT1|pay is never sent), and the screen hides the pay button/input mode.
        assertTrue(
                controller.contains("STATE.setPayCommandAvailable(false);"),
                "Phase 1 must pin payCommandAvailable=false");
        assertFalse(
                controller.contains("STATE.setPayCommandAvailable(TabNetworking.canSend())"),
                "Phase 1 must not enable pay from tab_c2s capability");
        String sendPay = methodBody(controller, "static boolean sendPay(");
        assertTrue(
                sendPay.contains("if (!payUiEnabled)"),
                "Phase 1 sendPay must hard-return before encoding FGT1|pay");
        String actionBand = methodBody(screen, "private List<Component> drawActionBand(");
        assertTrue(
                actionBand.contains("if (state.payCommandAvailable())"),
                "pay button must be hidden while pay is unavailable (Phase 1)");
        String startOrSubmitPay = methodBody(screen, "private void startOrSubmitPay(");
        assertTrue(
                startOrSubmitPay.contains("if (!state.payCommandAvailable())"),
                "Phase 1 must never enter pay input mode");
    }

    @Test
    void tradeSendFailureClearsInFlightAndPasteIsBounded() throws IOException {
        String controller = Files.readString(CONTROLLER);
        String screen = Files.readString(SCREEN);

        // send() reports success/failure so callers never assume a failed C2S handoff was sent.
        assertTrue(
                controller.contains("static boolean send(Minecraft client, TabOverlayState.Request request)"),
                "send must report success/failure");
        assertTrue(
                controller.contains("INBOX.cancelPending("),
                "failed sends must drop the outstanding nonce");

        // Trade: on send failure the in-flight lock is cleared (applyTradeResult) and the
        // "starting" note is shown only after a successful send (mirrors the pay failPaySend path).
        String startTrade = methodBody(screen, "private void startTrade(");
        int sendCheck = startTrade.indexOf("if (!TabOverlayController.send(minecraft, attempt.request()))");
        assertTrue(sendCheck >= 0, "startTrade must check the send() result");
        assertTrue(
                startTrade.contains("discardOutstandingRequest()"),
                "trade send failure must discard the outstanding nonce");
        assertTrue(
                startTrade.contains("applyTradeResult(\"SEND_FAILED\""),
                "trade send failure must clear trade in-flight and show an error");
        int successNote = startTrade.indexOf("state.note(attempt.message(), now)");
        assertTrue(successNote > sendCheck, "the starting note must follow a successful send only");

        // Clipboard paste is bounded to the field maximum before any scan/insert.
        String paste = methodBody(screen, "private void pasteIntoField(");
        assertTrue(paste.contains("TabPayEntry.MAX_AMOUNT_CHARS"), "pay paste bound");
        assertTrue(paste.contains("TabOverlayState.MAX_SEARCH_CHARS"), "search paste bound");
        assertFalse(paste.contains("raw.strip()"), "clipboard must be bounded before strip");
        assertTrue(
                paste.indexOf("Math.min(raw.length(), maxChars)") < paste.indexOf("TabTextField.insert("),
                "clipboard must be truncated before TabTextField.insert");
    }

    @Test
    void playerTabOverlayMixinPreservesJukeboxChipAndRowCapture() throws IOException {
        String mixin = Files.readString(MIXIN);
        assertTrue(
                mixin.contains("fugu$extractJukeboxListeningChip"),
                "Jukebox listening chip must remain intact");
        assertTrue(
                mixin.contains("implements TabRowSnapshotSource"),
                "TAB row snapshot capture must coexist");
        assertTrue(mixin.contains("fugu$captureRow"), "row capture hook present");
        assertTrue(
                mixin.contains("instanceof TabOverlayScreen"),
                "normal TAB must be suppressed while Alt-hold TabOverlayScreen is open");
        assertTrue(
                mixin.contains("NormalTabHudRenderer.render("),
                "normal TAB must delegate to NormalTabHudRenderer");
    }

    @Test
    void normalTabRendererIsSafeAndScreenP3FixesArePresent() throws IOException {
        String normal = Files.readString(NORMAL_TAB_RENDERER);
        for (String banned :
                List.of(
                        "sendCommand",
                        "TabNetworking.sendRequest",
                        "setScreen",
                        "Files.",
                        "new Thread",
                        "CompletableFuture",
                        "java.net",
                        "Thread.sleep")) {
            assertFalse(normal.contains(banned), "NormalTabHudRenderer must not use " + banned);
        }
        assertTrue(
                normal.contains("PlayerFaceExtractor.extractRenderState"),
                "normal TAB draws player faces including offline-mode");
        assertTrue(
                normal.contains("NormalTabLayout.compute("),
                "normal TAB uses pure NormalTabLayout math");
        assertTrue(
                normal.contains("drawJukeboxListeningChip"),
                "normal TAB preserves Jukebox listening chip");

        String screen = Files.readString(SCREEN);
        assertTrue(
                screen.contains("consumeNextEscapeRelease"),
                "TabOverlayScreen must guard keyReleased after Esc cancels payMode/searchMode");
        assertTrue(
                screen.contains(
                        "graphics.text(font, statusText, statusX, badgeY + 2, entry.status().color(), true);"),
                "dark status badge on player card must use shadow=true");

        // Status badge must fit the 8px label inside its 1px frame without crossing the
        // bottom border, and must end above Row 2 (card.y()+12) in the 22px card.
        String playerCard = methodBody(screen, "private void drawPlayerCard(");
        assertTrue(playerCard.contains("int badgeH = 11;"), "status badge height fits 8px text + frame");
        assertTrue(playerCard.contains("int badgeY = card.y() + 1;"), "status badge sits inside the card");
        assertTrue(
                playerCard.contains("badgeY + 2, entry.status().color()"),
                "status text must clear the badge top frame");
        assertFalse(playerCard.contains("int badgeH = 9;"), "9px badge let the label cross the bottom frame");
        assertFalse(
                playerCard.contains("badgeY + 1, entry.status().color()"),
                "status text must not start on the badge top frame");
        assertTrue(
                playerCard.contains("card.y() + 12"), "Row 2 stays below the 11px badge (card.y()+1..+11)");
    }

    private static int count(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        if (start < 0) {
            throw new AssertionError("missing " + signature);
        }
        int open = source.indexOf('{', start);
        if (open < 0) {
            throw new AssertionError("missing body for " + signature);
        }
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(open, i + 1);
                }
            }
        }
        throw new AssertionError("unbalanced body for " + signature);
    }
}
