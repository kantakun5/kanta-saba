package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.jukebox.core.protocol.StrictJson;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JukeboxLocalizationAndPaletteTest {
    private static final List<String> REQUIRED_KEYS = List.of(
            "key.category.fugu-companion.jukebox",
            "key.fugu-companion.jukebox_open_ui",
            "key.fugu-companion.jukebox_play_pause",
            "key.fugu-companion.jukebox_next",
            "key.fugu-companion.jukebox_prev",
            "key.fugu-companion.jukebox_vol_up",
            "key.fugu-companion.jukebox_vol_down",
            "options.fugu.jukebox.header",
            "options.fugu-companion.jukebox_own_volume",
            "options.fugu-companion.jukebox_others_volume");

    @Test
    void jaAndEnLangFilesDefineAllJukeboxKeysWithoutMixedLocaleHeader() throws Exception {
        Path jaPath = Path.of("src/client/resources/assets/fugu-companion/lang/ja_jp.json");
        Path enPath = Path.of("src/client/resources/assets/fugu-companion/lang/en_us.json");
        Map<String, Object> ja = StrictJson.parseObjectUtf8(Files.readAllBytes(jaPath));
        Map<String, Object> en = StrictJson.parseObjectUtf8(Files.readAllBytes(enPath));

        for (String key : REQUIRED_KEYS) {
            assertTrue(ja.containsKey(key), "ja_jp.json missing key: " + key);
            assertTrue(en.containsKey(key), "en_us.json missing key: " + key);
            assertFalse(String.valueOf(ja.get(key)).isBlank(), "Blank ja_jp value for " + key);
            assertFalse(String.valueOf(en.get(key)).isBlank(), "Blank en_us value for " + key);
        }
        assertEquals("ジュークボックス", ja.get("options.fugu.jukebox.header"));
        assertEquals("Jukebox", en.get("options.fugu.jukebox.header"));
    }

    @Test
    void jukeboxUiV2UsesMcUiPaletteNonNeonAndRemovesAllNotionReferences() throws Exception {
        // Verify McUiPalette light & dark text contrasts used in Jukebox v2 (>= 4.5:1 WCAG AA)
        assertTrue(McUiPalette.contrastRatio(McUiPalette.PARCHMENT_TEXT, McUiPalette.PARCHMENT_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.TEXT_PRIMARY, McUiPalette.PANEL_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.DARK_TEXT_PRIMARY, McUiPalette.COUNTER_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.WOOD_HEADER_TEXT, McUiPalette.WOOD_BORDER_DARK) >= 4.5);
        assertTrue(McUiPalette.hslSaturation(McUiPalette.CREATIVE_TAB_GOLD) < 0.85);
        assertTrue(McUiPalette.hslSaturation(McUiPalette.BAR_GOOD) < 0.85);

        List<Path> v2Sources = List.of(
                Path.of("src/client/java/dev/fugu/companion/fabric/client/jukebox/JukeboxSettingsScreen.java"),
                Path.of("src/client/java/dev/fugu/companion/fabric/client/jukebox/JukeboxNowPlayingHud.java"),
                Path.of("src/client/java/dev/fugu/companion/fabric/client/jukebox/JukeboxWorldCoverRenderer.java"),
                Path.of("src/client/java/dev/fugu/companion/fabric/client/mixin/PlayerTabOverlayMixin.java"),
                Path.of("src/client/java/dev/fugu/companion/fabric/client/mixin/SoundOptionsScreenMixin.java"));
        for (Path p : v2Sources) {
            String src = Files.readString(p, StandardCharsets.UTF_8);
            assertFalse(src.contains("NotionDraw"), p + " must not reference NotionDraw");
            assertFalse(src.contains("NotionPalette"), p + " must not reference NotionPalette");
        }
        String soundMixin = Files.readString(v2Sources.get(4), StandardCharsets.UTF_8);
        assertTrue(soundMixin.contains("options.fugu.jukebox.header"));
    }
}
