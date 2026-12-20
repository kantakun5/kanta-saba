package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-296 L4 wiring contract (source level): the vanilla-visibility accessor is registered,
 * the mixin guards only Up/Down before multiline handling and passes the chat input to the
 * voice click entry, and {@code ChatEmojiUi.render} stays a pure read (no autocomplete
 * recompute, no auxiliary apply, no scroll clamp mutation).
 */
class ChatEmojiResolutionWiringTest {

    @Test
    void accessorRegisteredInMixinsJson() {
        String json = readSource("src/client/resources/fugu-companion.client.mixins.json");
        assertTrue(json.contains("\"ChatScreenAccessor\""), "accessor must be registered");
        assertTrue(json.contains("\"ChatScreenMixin\""), "existing mixin entry must remain");
    }

    @Test
    void accessorTargetsCommandSuggestionsField() {
        String source =
                readClientSource("dev/fugu/companion/fabric/client/mixin/ChatScreenAccessor.java");
        assertTrue(source.contains("@Accessor(\"commandSuggestions\")"), "accessor field mismatch");
        assertTrue(source.contains("fugu$commandSuggestions()"), "accessor method missing");
    }

    @Test
    void mixinGuardsVerticalKeysAndPassesInputToVoice() {
        String source =
                readClientSource("dev/fugu/companion/fabric/client/mixin/ChatScreenMixin.java");
        assertTrue(
                source.contains("vanillaPriorityBlocksFuguKeys"),
                "Up/Down vanilla-priority guard missing");
        assertTrue(
                compact(source)
                        .contains(
                                "ChatVoiceUi.onMouseClicked((ChatScreen)(Object)this,event,doubleClick,input)"),
                "voice click must use the 4-arg (screen,event,doubleClick,input) entry");
        // Shift+Enter / Ctrl+V handling stays with ChatInputEnhancements (not guarded away).
        assertTrue(
                source.contains("ChatInputEnhancements.onKeyPressed"),
                "multiline key entry must remain");
    }

    @Test
    void renderIsPureReadOnly() {
        String source = readClientSource("dev/fugu/companion/fabric/client/ChatEmojiUi.java");
        String renderBody = between(source, "public static void render(", "private static void renderChatButton");
        assertFalse(renderBody.contains("updateAutocomplete"), "render must not recompute autocomplete");
        assertFalse(renderBody.contains("applyResolution"), "render must not apply auxiliaries");
        assertFalse(renderBody.contains("applyEntry"), "render must not apply auxiliaries");
        assertFalse(renderBody.contains("clampScrollAtEntry"), "render must not clamp scroll state");
        assertTrue(source.contains("renderPickerFrameOnly"), "FRAME_ONLY drawing must exist");
        assertTrue(
                compact(source).contains("event.isConfirmation()&&!event.hasShiftDown()"),
                "B-288 Shift+Enter guard substring must remain");
    }

    @Test
    void testHooksPreserved() {
        String source = readClientSource("dev/fugu/companion/fabric/client/ChatEmojiUi.java");
        for (String hook :
                new String[] {
                    "isPickerOpenForTest",
                    "setPickerOpenForTest",
                    "setChatInputForTest",
                    "autocompleteMatchCountForTest",
                    "setSearchQueryForTest",
                    "setHoverOverrideForTest",
                    "clearHoverOverrideForTest",
                    "hasHoverOverrideForTest",
                    "effectiveMouseXForTest",
                    "effectiveMouseYForTest",
                    "chatButtonFaceIndexForTest",
                }) {
            assertTrue(source.contains(hook), "missing test hook: " + hook);
        }
    }

    private static String compact(String text) {
        return text.replaceAll("\\s+", "");
    }

    private static String between(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        assertTrue(start >= 0, "missing marker: " + startMarker);
        int end = source.indexOf(endMarker, start);
        assertTrue(end > start, "missing end marker after " + startMarker + ": " + endMarker);
        return source.substring(start, end);
    }

    private static String readClientSource(String relative) {
        return readSource("src/client/java/" + relative);
    }

    private static String readSource(String moduleRelative) {
        Path path = Path.of(moduleRelative);
        if (!Files.exists(path)) {
            path = Path.of("fugu-companion-fabric/" + moduleRelative);
        }
        assertTrue(Files.exists(path), "source missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }
}
