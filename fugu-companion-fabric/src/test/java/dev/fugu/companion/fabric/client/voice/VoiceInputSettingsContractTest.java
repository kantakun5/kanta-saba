package dev.fugu.companion.fabric.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.jukebox.core.protocol.StrictJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Source-level contracts for B-281: recorder selection + system-default
 * fallback ordering, sound-options injection (Jukebox kept intact), the
 * picker screen wiring, client-load hook, clientBot scenario, and both
 * locale files. Screen/network classes are verified as text so no Minecraft
 * bootstrap runs for the wiring checks.
 */
class VoiceInputSettingsContractTest {
    private static final String VOICE_CLIENT = "dev/fugu/companion/fabric/client/voice/";
    private static final List<String> LANG_KEYS =
            List.of(
                    "options.fugu.voice.header",
                    "options.fugu-companion.microphone",
                    "options.fugu-companion.microphone.tooltip",
                    "options.fugu-companion.microphone.system_default",
                    "options.fugu-companion.microphone.unavailable",
                    "screen.fugu-companion.voice_input.title",
                    "screen.fugu-companion.voice_input.subtitle",
                    "screen.fugu-companion.voice_input.back",
                    "screen.fugu-companion.voice_input.none",
                    "screen.fugu-companion.voice_input.hint",
                    "screen.fugu-companion.voice_input.saved");

    @AfterEach
    void clearFixture() {
        VoiceInputDevices.clearTestDevicesForTest();
    }

    private static String read(String moduleRelative) {
        Path path = Path.of(moduleRelative);
        if (!Files.exists(path)) {
            path = Path.of("fugu-companion-fabric/" + moduleRelative);
        }
        assertTrue(Files.exists(path), "source missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }

    private static String clientSource(String relative) {
        return read("src/client/java/" + relative);
    }

    @Test
    void recorderPrefersSelectedDeviceThenFallsBackToSystemDefault() {
        String recorder = clientSource(VOICE_CLIENT + "VoiceRecorder.java");
        int selectedIdx = recorder.indexOf("VoiceInputSettings.selectedDevice()");
        int fallbackIdx = recorder.indexOf("AudioSystem.getTargetDataLine(format)");
        assertTrue(selectedIdx >= 0, "recorder must consult the selected microphone");
        assertTrue(fallbackIdx > selectedIdx, "selected-device path must precede system-default fallback");
        assertTrue(recorder.contains("VoiceInputDevices.mixerKey"));
        assertTrue(recorder.contains("VoiceTestTone.isEnabled()"), "test-tone path must stay intact");
        int selectedBlockIdx = recorder.indexOf("if (!selected.isEmpty())");
        assertTrue(selectedBlockIdx >= 0 && selectedBlockIdx < fallbackIdx);
        String selectedBlock = recorder.substring(selectedBlockIdx, fallbackIdx);
        assertTrue(selectedBlock.contains("isLineSupported"), "selected block must check line support");
        assertTrue(selectedBlock.contains("getLine"), "selected block must obtain the mixer line");
        assertTrue(selectedBlock.contains("open(format)"), "selected block must open the line");
        assertTrue(selectedBlock.contains("start()"), "selected block must start the line");
        int toneIdx = recorder.indexOf("VoiceTestTone.isEnabled()");
        int openCallIdx = recorder.indexOf("openMicrophone()");
        assertTrue(toneIdx >= 0 && openCallIdx > toneIdx, "test-tone check must precede openMicrophone() in start()");
    }

    @Test
    void soundOptionsMixinKeepsJukeboxAndAddsMicrophoneSection() {
        String mixin =
                clientSource("dev/fugu/companion/fabric/client/mixin/SoundOptionsScreenMixin.java");
        assertTrue(mixin.contains("options.fugu.jukebox.header"), "jukebox header must stay");
        assertTrue(mixin.contains("addSmall"), "jukebox sliders must stay");
        assertTrue(mixin.contains("options.fugu.voice.header"));
        assertTrue(mixin.contains("list.addBig"));
        assertTrue(mixin.contains("VoiceInputSettingsScreen"));
        assertTrue(mixin.contains("options.fugu-companion.microphone.tooltip"));
        assertTrue(mixin.contains("VoiceInputSettings.ensureLoaded"));
        assertFalse(mixin.contains("NotionPalette"));
    }

    @Test
    void settingsScreenUsesStoneChromeAndPersistsSelection() {
        String screen = clientSource(VOICE_CLIENT + "VoiceInputSettingsScreen.java");
        assertTrue(screen.contains("VoiceInputDevices.listInputDevices"));
        assertTrue(screen.contains("VoiceInputSettings.selectDevice"));
        assertTrue(screen.contains("McUiPalette"));
        assertTrue(screen.contains("McGuiChrome"));
        assertTrue(screen.contains("drawScreenBackdrop"));
        assertTrue(screen.contains("drawTexturedContainerPanel"));
        assertTrue(screen.contains("selectedDeviceLabel"));
        assertTrue(screen.contains("options.fugu-companion.microphone.system_default"));
        assertTrue(screen.contains("options.fugu-companion.microphone.unavailable"));
        assertFalse(screen.contains("NotionPalette"));
        int noneIdx = screen.indexOf("screen.fugu-companion.voice_input.none");
        assertTrue(noneIdx >= 0, "no-devices message must be rendered");
        String noneBlock = screen.substring(noneIdx, Math.min(screen.length(), noneIdx + 400));
        assertTrue(noneBlock.contains("McUiPalette.TEXT_PRIMARY"), "none message must use TEXT_PRIMARY");
        assertFalse(noneBlock.contains("TEXT_MUTED"), "none message must not use TEXT_MUTED");
    }

    @Test
    void clientLoadsVoiceSettingsOnTick() {
        String client = clientSource("dev/fugu/companion/fabric/client/FuguCompanionClient.java");
        assertTrue(client.contains("VoiceInputSettings.ensureLoaded"));
    }

    @Test
    void botModAndScenarioAreWired() {
        String mod = read("src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java");
        assertTrue(mod.contains("voice-input-settings-ui"));
        assertTrue(mod.contains("VoiceInputSettingsBotScenario"));
        String scenario =
                read("src/clientBot/java/dev/fugu/companion/bot/VoiceInputSettingsBotScenario.java");
        assertTrue(scenario.contains("SoundOptionsScreen"));
        assertTrue(scenario.contains("VoiceInputSettingsScreen"));
        assertTrue(scenario.contains("setTestDeviceLabelsForTest"));
        assertTrue(scenario.contains("clearTestDevicesForTest"));
        assertTrue(scenario.contains("01-sound-options-microphone.png"));
        assertTrue(scenario.contains("03-voice-input-selected.png"));
    }

    @Test
    void langFilesDefineAllVoiceKeysInBothLocales() throws Exception {
        Path jaPath = Path.of("src/client/resources/assets/fugu-companion/lang/ja_jp.json");
        Path enPath = Path.of("src/client/resources/assets/fugu-companion/lang/en_us.json");
        if (!Files.exists(jaPath)) {
            jaPath = Path.of("fugu-companion-fabric/src/client/resources/assets/fugu-companion/lang/ja_jp.json");
            enPath = Path.of("fugu-companion-fabric/src/client/resources/assets/fugu-companion/lang/en_us.json");
        }
        Map<String, Object> ja = StrictJson.parseObjectUtf8(Files.readAllBytes(jaPath));
        Map<String, Object> en = StrictJson.parseObjectUtf8(Files.readAllBytes(enPath));
        for (String key : LANG_KEYS) {
            assertTrue(ja.containsKey(key), "ja_jp.json missing key: " + key);
            assertTrue(en.containsKey(key), "en_us.json missing key: " + key);
            assertFalse(String.valueOf(ja.get(key)).isBlank(), "Blank ja_jp value for " + key);
            assertFalse(String.valueOf(en.get(key)).isBlank(), "Blank en_us value for " + key);
        }
        assertEquals("マイク入力", ja.get("options.fugu.voice.header"));
        assertEquals("Microphone", en.get("options.fugu.voice.header"));
        assertEquals("システム既定", ja.get("options.fugu-companion.microphone.system_default"));
    }

    @Test
    void screenLayoutHelpersRespectBounds() {
        VoiceInputSettingsScreen.Layout layout = VoiceInputSettingsScreen.computeLayout(540, 360);
        assertTrue(layout.panelW() <= 400, "panel width must fit 540x360 GUI");
        assertTrue(layout.panelH() <= 360 - 16, "panel height must fit 540x360 GUI");
        assertTrue(layout.listH() > 0);

        assertEquals(0, VoiceInputSettingsScreen.visibleRowCount(0));
        assertEquals(0, VoiceInputSettingsScreen.visibleRowCount(VoiceInputSettingsScreen.ROW_STEP - 1));
        assertEquals(1, VoiceInputSettingsScreen.visibleRowCount(VoiceInputSettingsScreen.ROW_STEP));
        assertEquals(2, VoiceInputSettingsScreen.visibleRowCount(VoiceInputSettingsScreen.ROW_STEP * 2 + 5));

        assertEquals(0, VoiceInputSettingsScreen.clampedScroll(-3, 10, VoiceInputSettingsScreen.ROW_STEP * 2));
        assertEquals(
                8,
                VoiceInputSettingsScreen.clampedScroll(100, 10, VoiceInputSettingsScreen.ROW_STEP * 2));

        int[] first = VoiceInputSettingsScreen.rowRect(layout, 0, 0);
        assertTrue(first != null);
        double cx = first[0] + first[2] / 2.0;
        double cy = first[1] + first[3] / 2.0;
        assertEquals(0, VoiceInputSettingsScreen.rowIndexAt(cx, cy, layout, 0, 3));
        // Gap band between rows must not hit.
        assertEquals(
                -1,
                VoiceInputSettingsScreen.rowIndexAt(
                        cx, first[1] + VoiceInputSettingsScreen.ROW_H + 1.0, layout, 0, 3));
        // Outside the list must not hit.
        assertEquals(-1, VoiceInputSettingsScreen.rowIndexAt(0, 0, layout, 0, 3));
        // Past the last row must not hit.
        assertEquals(-1, VoiceInputSettingsScreen.rowIndexAt(cx, cy, layout, 5, 3));
    }

    @Test
    void rowIndexAtRejectsPartialRowBandAtViewportBottom() {
        VoiceInputSettingsScreen.Layout layout = VoiceInputSettingsScreen.computeLayout(540, 360);
        assertEquals(224, layout.listH());
        assertTrue(layout.listH() % VoiceInputSettingsScreen.ROW_STEP != 0, "partial band must exist");
        assertNull(VoiceInputSettingsScreen.rowRect(layout, 10, 0));
        double x = layout.listX() + 5.0;
        // Partial band below the last fully visible row must not hit.
        assertEquals(
                -1,
                VoiceInputSettingsScreen.rowIndexAt(
                        x, layout.listY() + 10.0 * VoiceInputSettingsScreen.ROW_STEP + 1.0, layout, 0, 12));
        // Inside the last fully visible row still hits.
        assertEquals(
                9,
                VoiceInputSettingsScreen.rowIndexAt(
                        x, layout.listY() + 9.0 * VoiceInputSettingsScreen.ROW_STEP + 1.0, layout, 0, 12));
        // With scrollOffset=2 the partial band still misses, last full row maps to index 11.
        assertEquals(
                -1,
                VoiceInputSettingsScreen.rowIndexAt(
                        x, layout.listY() + 10.0 * VoiceInputSettingsScreen.ROW_STEP + 1.0, layout, 2, 12));
        assertEquals(
                11,
                VoiceInputSettingsScreen.rowIndexAt(
                        x, layout.listY() + 9.0 * VoiceInputSettingsScreen.ROW_STEP + 1.0, layout, 2, 12));
    }
}
