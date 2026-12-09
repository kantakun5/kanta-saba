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
 * Static guard for B-215 Companion TAB overlay safety, dedicated channel usage, MC UI v2 palette,
 * and PlayerTabOverlayMixin coexistence with FuguJukebox listening chips.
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

    @Test
    void renderPathHasNoNetworkFileOrThreadWorkAndUsesMcUiV2() throws IOException {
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
        // The Screen framework extracts the background once; the screen must not call it again.
        assertEquals(0, count(source, "extractBackground("));
        assertFalse(source.contains("setScreenAndShow"), "setScreenAndShow is forbidden");
        assertTrue(source.contains("closeRequested"), "Esc closes from tick, not render");
        assertTrue(source.contains("computeDetailFlow"), "small screens use a separate detail view");
        assertTrue(source.contains("TabDetailFlow"), "detail rows flow from the real value height");
        assertTrue(source.contains("backToList"), "the detail view has a back route");
        assertTrue(source.contains("MAX_SEARCH_CHARS"), "UUID-length search limit");
        assertTrue(source.contains("TabTextField"), "the search field scrolls to the caret");
        assertTrue(source.contains("drawCustomRows"), "rows are rendered with the fixed layout");
        assertTrue(source.contains("rowUnderCursor"), "clicks resolve the row under the cursor");
        assertFalse(source.contains("rows.get(0)"), "no fixed first-row index for clicks");
        assertTrue(
                source.contains("computeIfAbsent(textX"),
                "column widths are shared per column cell");
        assertTrue(source.contains("TabRowLayout.cellRect"), "rows use the single cell origin");
        assertEquals(2, count(source, "drawFace("), "exactly one face draw call per row");
        assertTrue(source.contains("PlayerFaceExtractor.extractRenderState"), "faces use the skin");
        assertTrue(source.contains("rowFailureLogged"), "a skin/row failure does not kill the list");
        // MC UI v2 stone/wood/parchment chrome & no legacy dark-gray hardcodes
        assertTrue(source.contains("McGuiChrome.drawTexturedContainerPanel"), "MC UI v2 stone panel");
        assertTrue(source.contains("McGuiChrome.drawWoodHeaderBar"), "MC UI v2 spruce wood header");
        assertTrue(source.contains("McGuiChrome.drawParchmentSpeechBox"), "MC UI v2 parchment card");
        assertTrue(source.contains("McUiPalette.PARCHMENT_TEXT"), "MC UI v2 dark ink on parchment");
        assertFalse(source.contains("0xF01E1E1E"), "legacy dark panel background must be removed");
        assertFalse(source.contains("0xFF4A4A4A"), "legacy dark title bar must be removed");
        // Pay only starts intent flow; confirmation stays in the server GUI.
        assertFalse(source.contains("\"pay confirm"), "the client must not confirm a payment");
        assertFalse(source.contains("CompanionHudState"), "the client must not read HUD balance state");
        assertFalse(source.contains("MoneyHud"), "the client must not read the money HUD");
    }

    @Test
    void usesDedicatedChannelInsteadOfChatInterception() throws IOException {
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
