package dev.fugu.companion.fabric.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.fabric.client.FuguCompanionClient;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.map.MapClientMod;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

/**
 * Mechanical proof (B-242c) that every Fugu Companion default keybinding is unique and none of
 * them squats on the vanilla chat key {@code /} ({@link GLFW#GLFW_KEY_SLASH}). The Fugu Map keys
 * {@code M} / {@code B} / {@code N} are exclusively owned by {@link MapClientMod}. The former
 * clipboard upload binding (U) was removed in B-288: clipboard images are pasted with Ctrl+V
 * in chat instead, and {@link #uploadKeybindingIsAbsentFromCompanionClientSource()} fixes that.
 *
 * <p>{@code CombatKeyBindings} is included too, but without referencing the class: its static
 * initializer registers a Minecraft {@code KeyMapping.Category} and it exposes no {@code
 * DEFAULT_*_KEY} int constants, so referencing it would trigger client class loading in the unit
 * test JVM. Its {@code registerKey(...)} defaults are instead parsed from its source file.
 */
class KeybindNoConflictTest {

    private static final String COMBAT_SOURCE_MODULE_RELATIVE =
            "src/client/java/dev/fugu/companion/fabric/client/CombatKeyBindings.java";
    private static final String COMBAT_SOURCE_REPO_RELATIVE =
            "fugu-companion-fabric/" + COMBAT_SOURCE_MODULE_RELATIVE;
    private static final Pattern COMBAT_REGISTER_KEY =
            Pattern.compile("registerKey\\(\\s*\"([^\"]+)\"\\s*,\\s*GLFW\\.(GLFW_KEY_[A-Z0-9_]+)");

    /** Default key + human-readable owner label for failure messages. */
    private record Binding(String owner, int key) {}

    private static List<Binding> allDefaultBindings() {
        List<Binding> bindings = new ArrayList<>();
        // FuguCompanionClient (file picker / job skills; clipboard upload moved to Ctrl+V in B-288).
        bindings.add(new Binding("FuguCompanionClient.pickFile", FuguCompanionClient.DEFAULT_PICK_FILE_KEY));
        bindings.add(new Binding("FuguCompanionClient.jobSkill1", FuguCompanionClient.DEFAULT_JOB_SKILL_1_KEY));
        bindings.add(new Binding("FuguCompanionClient.jobSkill2", FuguCompanionClient.DEFAULT_JOB_SKILL_2_KEY));
        // HubClientMod (/menu).
        bindings.add(new Binding("HubClientMod.hubMenu", HubClientMod.DEFAULT_HUB_MENU_KEY));
        // JukeboxClientMod (open UI / play-pause / track / volume).
        bindings.add(new Binding("JukeboxClientMod.openUi", JukeboxClientMod.DEFAULT_OPEN_UI_KEY));
        bindings.add(new Binding("JukeboxClientMod.playPause", JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY));
        bindings.add(new Binding("JukeboxClientMod.next", JukeboxClientMod.DEFAULT_NEXT_KEY));
        bindings.add(new Binding("JukeboxClientMod.prev", JukeboxClientMod.DEFAULT_PREV_KEY));
        bindings.add(new Binding("JukeboxClientMod.volUp", JukeboxClientMod.DEFAULT_VOL_UP_KEY));
        bindings.add(new Binding("JukeboxClientMod.volDown", JukeboxClientMod.DEFAULT_VOL_DOWN_KEY));
        // MapClientMod (full map / quick pin / minimap toggle) — B-236 reservation band, taken over by Fugu Map.
        bindings.add(new Binding("MapClientMod.openMap", MapClientMod.DEFAULT_OPEN_MAP_KEY));
        bindings.add(new Binding("MapClientMod.quickPin", MapClientMod.DEFAULT_QUICK_PIN_KEY));
        bindings.add(new Binding("MapClientMod.toggleMinimap", MapClientMod.DEFAULT_TOGGLE_MINIMAP_KEY));
        // CombatKeyBindings (all non-UNKNOWN registerKey defaults), parsed from source.
        bindings.addAll(combatDefaultBindingsFromSource());
        return bindings;
    }

    /**
     * Parses every {@code registerKey("...", GLFW.GLFW_KEY_*)} default from {@code
     * CombatKeyBindings.java} source. Never loads the {@code CombatKeyBindings} class itself, so
     * no Minecraft client bootstrap runs in the unit test JVM. {@code GLFW_KEY_UNKNOWN} defaults
     * are skipped.
     */
    private static List<Binding> combatDefaultBindingsFromSource() {
        Path source = Path.of(COMBAT_SOURCE_MODULE_RELATIVE);
        if (!Files.exists(source)) {
            source = Path.of(COMBAT_SOURCE_REPO_RELATIVE);
        }
        assertTrue(Files.exists(source), "CombatKeyBindings source missing: " + source);
        String code;
        try {
            code = Files.readString(source, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("Failed to read CombatKeyBindings source: " + source, e);
        }
        List<Binding> bindings = new ArrayList<>();
        Matcher matcher = COMBAT_REGISTER_KEY.matcher(code);
        while (matcher.find()) {
            String translationKey = matcher.group(1);
            int key = glfwConstant(matcher.group(2));
            if (key == GLFW.GLFW_KEY_UNKNOWN) {
                continue;
            }
            String suffix = translationKey.substring(translationKey.lastIndexOf('.') + 1);
            bindings.add(new Binding("CombatKeyBindings." + suffix, key));
        }
        assertFalse(
                bindings.isEmpty(),
                "no CombatKeyBindings registerKey defaults parsed from " + source);
        return bindings;
    }

    /** Maps a parsed GLFW constant name to its value; unlisted names fail loudly. */
    private static int glfwConstant(String name) {
        return switch (name) {
            case "GLFW_KEY_UNKNOWN" -> GLFW.GLFW_KEY_UNKNOWN;
            case "GLFW_KEY_SPACE" -> GLFW.GLFW_KEY_SPACE;
            case "GLFW_KEY_APOSTROPHE" -> GLFW.GLFW_KEY_APOSTROPHE;
            case "GLFW_KEY_COMMA" -> GLFW.GLFW_KEY_COMMA;
            case "GLFW_KEY_MINUS" -> GLFW.GLFW_KEY_MINUS;
            case "GLFW_KEY_PERIOD" -> GLFW.GLFW_KEY_PERIOD;
            case "GLFW_KEY_SLASH" -> GLFW.GLFW_KEY_SLASH;
            case "GLFW_KEY_0" -> GLFW.GLFW_KEY_0;
            case "GLFW_KEY_1" -> GLFW.GLFW_KEY_1;
            case "GLFW_KEY_2" -> GLFW.GLFW_KEY_2;
            case "GLFW_KEY_3" -> GLFW.GLFW_KEY_3;
            case "GLFW_KEY_4" -> GLFW.GLFW_KEY_4;
            case "GLFW_KEY_5" -> GLFW.GLFW_KEY_5;
            case "GLFW_KEY_6" -> GLFW.GLFW_KEY_6;
            case "GLFW_KEY_7" -> GLFW.GLFW_KEY_7;
            case "GLFW_KEY_8" -> GLFW.GLFW_KEY_8;
            case "GLFW_KEY_9" -> GLFW.GLFW_KEY_9;
            case "GLFW_KEY_SEMICOLON" -> GLFW.GLFW_KEY_SEMICOLON;
            case "GLFW_KEY_EQUAL" -> GLFW.GLFW_KEY_EQUAL;
            case "GLFW_KEY_A" -> GLFW.GLFW_KEY_A;
            case "GLFW_KEY_B" -> GLFW.GLFW_KEY_B;
            case "GLFW_KEY_C" -> GLFW.GLFW_KEY_C;
            case "GLFW_KEY_D" -> GLFW.GLFW_KEY_D;
            case "GLFW_KEY_E" -> GLFW.GLFW_KEY_E;
            case "GLFW_KEY_F" -> GLFW.GLFW_KEY_F;
            case "GLFW_KEY_G" -> GLFW.GLFW_KEY_G;
            case "GLFW_KEY_H" -> GLFW.GLFW_KEY_H;
            case "GLFW_KEY_I" -> GLFW.GLFW_KEY_I;
            case "GLFW_KEY_J" -> GLFW.GLFW_KEY_J;
            case "GLFW_KEY_K" -> GLFW.GLFW_KEY_K;
            case "GLFW_KEY_L" -> GLFW.GLFW_KEY_L;
            case "GLFW_KEY_M" -> GLFW.GLFW_KEY_M;
            case "GLFW_KEY_N" -> GLFW.GLFW_KEY_N;
            case "GLFW_KEY_O" -> GLFW.GLFW_KEY_O;
            case "GLFW_KEY_P" -> GLFW.GLFW_KEY_P;
            case "GLFW_KEY_Q" -> GLFW.GLFW_KEY_Q;
            case "GLFW_KEY_R" -> GLFW.GLFW_KEY_R;
            case "GLFW_KEY_S" -> GLFW.GLFW_KEY_S;
            case "GLFW_KEY_T" -> GLFW.GLFW_KEY_T;
            case "GLFW_KEY_U" -> GLFW.GLFW_KEY_U;
            case "GLFW_KEY_V" -> GLFW.GLFW_KEY_V;
            case "GLFW_KEY_W" -> GLFW.GLFW_KEY_W;
            case "GLFW_KEY_X" -> GLFW.GLFW_KEY_X;
            case "GLFW_KEY_Y" -> GLFW.GLFW_KEY_Y;
            case "GLFW_KEY_Z" -> GLFW.GLFW_KEY_Z;
            case "GLFW_KEY_LEFT_BRACKET" -> GLFW.GLFW_KEY_LEFT_BRACKET;
            case "GLFW_KEY_BACKSLASH" -> GLFW.GLFW_KEY_BACKSLASH;
            case "GLFW_KEY_RIGHT_BRACKET" -> GLFW.GLFW_KEY_RIGHT_BRACKET;
            case "GLFW_KEY_GRAVE_ACCENT" -> GLFW.GLFW_KEY_GRAVE_ACCENT;
            case "GLFW_KEY_ESCAPE" -> GLFW.GLFW_KEY_ESCAPE;
            case "GLFW_KEY_ENTER" -> GLFW.GLFW_KEY_ENTER;
            case "GLFW_KEY_TAB" -> GLFW.GLFW_KEY_TAB;
            case "GLFW_KEY_BACKSPACE" -> GLFW.GLFW_KEY_BACKSPACE;
            case "GLFW_KEY_INSERT" -> GLFW.GLFW_KEY_INSERT;
            case "GLFW_KEY_DELETE" -> GLFW.GLFW_KEY_DELETE;
            case "GLFW_KEY_RIGHT" -> GLFW.GLFW_KEY_RIGHT;
            case "GLFW_KEY_LEFT" -> GLFW.GLFW_KEY_LEFT;
            case "GLFW_KEY_DOWN" -> GLFW.GLFW_KEY_DOWN;
            case "GLFW_KEY_UP" -> GLFW.GLFW_KEY_UP;
            case "GLFW_KEY_PAGE_UP" -> GLFW.GLFW_KEY_PAGE_UP;
            case "GLFW_KEY_PAGE_DOWN" -> GLFW.GLFW_KEY_PAGE_DOWN;
            case "GLFW_KEY_HOME" -> GLFW.GLFW_KEY_HOME;
            case "GLFW_KEY_END" -> GLFW.GLFW_KEY_END;
            case "GLFW_KEY_CAPS_LOCK" -> GLFW.GLFW_KEY_CAPS_LOCK;
            case "GLFW_KEY_SCROLL_LOCK" -> GLFW.GLFW_KEY_SCROLL_LOCK;
            case "GLFW_KEY_NUM_LOCK" -> GLFW.GLFW_KEY_NUM_LOCK;
            case "GLFW_KEY_PRINT_SCREEN" -> GLFW.GLFW_KEY_PRINT_SCREEN;
            case "GLFW_KEY_PAUSE" -> GLFW.GLFW_KEY_PAUSE;
            case "GLFW_KEY_F1" -> GLFW.GLFW_KEY_F1;
            case "GLFW_KEY_F2" -> GLFW.GLFW_KEY_F2;
            case "GLFW_KEY_F3" -> GLFW.GLFW_KEY_F3;
            case "GLFW_KEY_F4" -> GLFW.GLFW_KEY_F4;
            case "GLFW_KEY_F5" -> GLFW.GLFW_KEY_F5;
            case "GLFW_KEY_F6" -> GLFW.GLFW_KEY_F6;
            case "GLFW_KEY_F7" -> GLFW.GLFW_KEY_F7;
            case "GLFW_KEY_F8" -> GLFW.GLFW_KEY_F8;
            case "GLFW_KEY_F9" -> GLFW.GLFW_KEY_F9;
            case "GLFW_KEY_F10" -> GLFW.GLFW_KEY_F10;
            case "GLFW_KEY_F11" -> GLFW.GLFW_KEY_F11;
            case "GLFW_KEY_F12" -> GLFW.GLFW_KEY_F12;
            case "GLFW_KEY_KP_0" -> GLFW.GLFW_KEY_KP_0;
            case "GLFW_KEY_KP_1" -> GLFW.GLFW_KEY_KP_1;
            case "GLFW_KEY_KP_2" -> GLFW.GLFW_KEY_KP_2;
            case "GLFW_KEY_KP_3" -> GLFW.GLFW_KEY_KP_3;
            case "GLFW_KEY_KP_4" -> GLFW.GLFW_KEY_KP_4;
            case "GLFW_KEY_KP_5" -> GLFW.GLFW_KEY_KP_5;
            case "GLFW_KEY_KP_6" -> GLFW.GLFW_KEY_KP_6;
            case "GLFW_KEY_KP_7" -> GLFW.GLFW_KEY_KP_7;
            case "GLFW_KEY_KP_8" -> GLFW.GLFW_KEY_KP_8;
            case "GLFW_KEY_KP_9" -> GLFW.GLFW_KEY_KP_9;
            case "GLFW_KEY_KP_DECIMAL" -> GLFW.GLFW_KEY_KP_DECIMAL;
            case "GLFW_KEY_KP_DIVIDE" -> GLFW.GLFW_KEY_KP_DIVIDE;
            case "GLFW_KEY_KP_MULTIPLY" -> GLFW.GLFW_KEY_KP_MULTIPLY;
            case "GLFW_KEY_KP_SUBTRACT" -> GLFW.GLFW_KEY_KP_SUBTRACT;
            case "GLFW_KEY_KP_ADD" -> GLFW.GLFW_KEY_KP_ADD;
            case "GLFW_KEY_KP_ENTER" -> GLFW.GLFW_KEY_KP_ENTER;
            case "GLFW_KEY_KP_EQUAL" -> GLFW.GLFW_KEY_KP_EQUAL;
            default -> throw new AssertionError(
                    "Unsupported GLFW constant parsed from CombatKeyBindings: " + name);
        };
    }

    @Test
    void mapDefaultsAreMBOwnedByFuguMap() {
        assertEquals(GLFW.GLFW_KEY_M, MapClientMod.DEFAULT_OPEN_MAP_KEY);
        assertEquals(GLFW.GLFW_KEY_B, MapClientMod.DEFAULT_QUICK_PIN_KEY);
        assertEquals(GLFW.GLFW_KEY_N, MapClientMod.DEFAULT_TOGGLE_MINIMAP_KEY);
    }

    @Test
    void existingDefaultsKeepTheirExpectedKeys() {
        assertEquals(GLFW.GLFW_KEY_J, FuguCompanionClient.DEFAULT_PICK_FILE_KEY);
        assertEquals(GLFW.GLFW_KEY_SEMICOLON, FuguCompanionClient.DEFAULT_JOB_SKILL_1_KEY);
        assertEquals(GLFW.GLFW_KEY_APOSTROPHE, FuguCompanionClient.DEFAULT_JOB_SKILL_2_KEY);
        assertEquals(GLFW.GLFW_KEY_H, HubClientMod.DEFAULT_HUB_MENU_KEY);
        assertEquals(GLFW.GLFW_KEY_COMMA, JukeboxClientMod.DEFAULT_OPEN_UI_KEY);
        assertEquals(GLFW.GLFW_KEY_PERIOD, JukeboxClientMod.DEFAULT_PLAY_PAUSE_KEY);
    }

    @Test
    void combatDefaultsAreAllParsedFromSource() {
        List<Binding> combat = combatDefaultBindingsFromSource();
        assertEquals(
                12,
                combat.size(),
                "every non-UNKNOWN CombatKeyBindings registerKey default must be parsed: " + combat);
        Set<Integer> keys = new HashSet<>();
        for (Binding binding : combat) {
            assertTrue(
                    binding.owner().startsWith("CombatKeyBindings."),
                    "combat owner label expected: " + binding.owner());
            assertFalse(
                    binding.key() == GLFW.GLFW_KEY_UNKNOWN,
                    binding.owner() + " must not default to UNKNOWN");
            assertFalse(
                    binding.key() == GLFW.GLFW_KEY_SLASH,
                    binding.owner() + " must never default to vanilla '/' (GLFW_KEY_SLASH)");
            keys.add(binding.key());
        }
        assertEquals(
                Set.of(
                        GLFW.GLFW_KEY_G,
                        GLFW.GLFW_KEY_Q,
                        GLFW.GLFW_KEY_E,
                        GLFW.GLFW_KEY_R,
                        GLFW.GLFW_KEY_Z,
                        GLFW.GLFW_KEY_X,
                        GLFW.GLFW_KEY_F,
                        GLFW.GLFW_KEY_V,
                        GLFW.GLFW_KEY_C,
                        GLFW.GLFW_KEY_I,
                        GLFW.GLFW_KEY_K,
                        GLFW.GLFW_KEY_L),
                keys,
                "CombatKeyBindings defaults changed; update this expected set together with it");
    }

    @Test
    void allDefaultKeybindingsAreUnique() {
        List<Binding> bindings = allDefaultBindings();
        Set<Integer> seen = new HashSet<>();
        for (Binding binding : bindings) {
            assertTrue(
                    seen.add(binding.key()),
                    "duplicate default keybinding: " + binding.owner() + " (key=" + binding.key() + ")");
        }
        assertEquals(
                bindings.size(),
                seen.size(),
                "every Fugu Companion default keybinding must be unique: "
                        + Map.of("bindings", bindings.toString()));
    }

    @Test
    void noDefaultKeybindingUsesVanillaSlash() {
        for (Binding binding : allDefaultBindings()) {
            assertFalse(
                    binding.key() == GLFW.GLFW_KEY_SLASH,
                    binding.owner() + " must never default to vanilla '/' (GLFW_KEY_SLASH)");
        }
    }

    @Test
    void mapKeysDoNotCollideWithAnyOtherFeature() {
        Set<Integer> otherKeys = new HashSet<>();
        for (Binding binding : allDefaultBindings()) {
            if (!binding.owner().startsWith("MapClientMod.")) {
                otherKeys.add(binding.key());
            }
        }
        assertFalse(otherKeys.contains(MapClientMod.DEFAULT_OPEN_MAP_KEY), "M must be Fugu Map only");
        assertFalse(otherKeys.contains(MapClientMod.DEFAULT_QUICK_PIN_KEY), "B must be Fugu Map only");
        assertFalse(otherKeys.contains(MapClientMod.DEFAULT_TOGGLE_MINIMAP_KEY), "N must be Fugu Map only");
    }

    @Test
    void uploadKeybindingIsAbsentFromCompanionClientSource() {
        String source =
                readModuleText(
                        "src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java");
        assertFalse(source.contains("DEFAULT_UPLOAD_KEY"), "U upload default key must stay removed (B-288)");
        assertFalse(source.contains("uploadKey"), "U upload KeyMapping field must stay removed (B-288)");
        assertFalse(
                source.contains("key.fugu-companion.upload"),
                "U upload translation key must stay removed (B-288)");
        assertFalse(source.contains("onUploadKey"), "old U handler must stay removed (B-288)");
        assertTrue(
                source.contains("pasteClipboardImageFromChat"),
                "Ctrl+V chat paste entry point must exist (B-288)");
        assertTrue(
                source.contains("DEFAULT_PICK_FILE_KEY"),
                "J file picker default key must be kept (B-288)");
    }

    @Test
    void uploadTranslationKeyIsAbsentFromLangFiles() {
        for (String lang : List.of("ja_jp.json", "en_us.json")) {
            String content =
                    readModuleText("src/client/resources/assets/fugu-companion/lang/" + lang);
            assertFalse(
                    content.contains("key.fugu-companion.upload"),
                    lang + " must not keep the removed U upload key (B-288)");
            assertTrue(
                    content.contains("key.fugu-companion.pick_file"),
                    lang + " must keep the J file picker key (B-288)");
        }
    }

    private static String readModuleText(String moduleRelative) {
        Path path = Path.of(moduleRelative);
        if (!Files.exists(path)) {
            path = Path.of("fugu-companion-fabric/" + moduleRelative);
        }
        assertTrue(Files.exists(path), "module file missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }
}
