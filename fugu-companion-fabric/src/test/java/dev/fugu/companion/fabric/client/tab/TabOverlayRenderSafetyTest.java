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
 * Static guard for the freeze rules (HANDOFF §7, B-135 §6.5). The game itself is not launched here;
 * this only proves the render path cannot send commands or block on I/O.
 */
class TabOverlayRenderSafetyTest {
    private static final Path SCREEN =
            Path.of(
                    "src/client/java/dev/fugu/companion/fabric/client/tab/TabOverlayScreen.java");
    private static final Path CONTROLLER =
            Path.of(
                    "src/client/java/dev/fugu/companion/fabric/client/tab/TabOverlayController.java");

    @Test
    void renderPathHasNoNetworkFileOrThreadWork() throws IOException {
        String source = Files.readString(SCREEN);
        String paint = methodBody(source, "private void paint(");
        for (String banned :
                List.of(
                        "sendCommand",
                        "state.tick(",
                        "Files.",
                        "new Thread",
                        "CompletableFuture",
                        "java.net",
                        "join(",
                        "Thread.sleep")) {
            assertFalse(paint.contains(banned), "render must not use " + banned);
        }
        String render =
                methodBody(
                        source,
                        "public void extractRenderState(");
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
        // The pay entry only starts B-136's intent flow; confirmation stays in the server GUI.
        assertFalse(source.contains("\"pay confirm"), "the client must not confirm a payment");
        assertFalse(source.contains("CompanionHudState"), "the client must not read HUD balance state");
        assertFalse(source.contains("MoneyHud"), "the client must not read the money HUD");
    }

    @Test
    void payFeatureComesFromTheServerCommandTree() throws IOException {
        String controller = Files.readString(CONTROLLER);
        assertTrue(controller.contains("getCommands()"), "feature detect uses the command tree");
        assertTrue(controller.contains("setPayCommandAvailable"), "state is fed from tick");
        assertTrue(controller.contains("sendRaw"), "the pay entry reuses /pay");
        assertTrue(controller.contains("PauseScreen"), "focus-loss Esc guard");
        assertTrue(controller.contains("suppressPauseUntil"), "one-shot pause suppression");
        assertFalse(controller.contains("\"pay confirm"), "the client must not confirm a payment");
    }

    @Test
    void allowGameIsRegisteredExactlyOnceAndNotFromRender() throws IOException {
        String controller = Files.readString(CONTROLLER);
        String screen = Files.readString(SCREEN);
        assertEquals(1, count(controller, "ClientReceiveMessageEvents.ALLOW_GAME.register"), "one listener");
        assertFalse(screen.contains("ALLOW_GAME"), "render/screen must not register the listener");
        assertTrue(controller.contains("private static boolean onGameMessage"), "single gate");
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
