package dev.fugu.companion.fabric.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import javax.sound.sampled.AudioFormat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class VoiceInputDevicesTest {
    @AfterEach
    void clearFixture() {
        VoiceInputDevices.clearTestDevicesForTest();
    }

    @Test
    void formatMatchesVoiceRecorderCapture() {
        assertEquals(48_000.0, VoiceInputDevices.FORMAT.getSampleRate(), 0.001);
        assertEquals(16, VoiceInputDevices.FORMAT.getSampleSizeInBits());
        assertEquals(1, VoiceInputDevices.FORMAT.getChannels());
        assertEquals(AudioFormat.Encoding.PCM_SIGNED, VoiceInputDevices.FORMAT.getEncoding());
        assertFalse(VoiceInputDevices.FORMAT.isBigEndian());
    }

    @Test
    void mixerKeyAndDeviceNameFromKeyRoundTrip() {
        assertEquals("Mic | USB Mic", VoiceInputDevices.mixerKey("Mic", "USB Mic"));
        assertEquals("Mic", VoiceInputDevices.deviceNameFromKey("Mic | USB Mic"));
        assertEquals("Mic", VoiceInputDevices.deviceNameFromKey("Mic"));
        assertEquals("", VoiceInputDevices.deviceNameFromKey(""));
        assertEquals("", VoiceInputDevices.deviceNameFromKey(null));
        assertEquals(
                "デスクマイク（テスト）",
                VoiceInputDevices.deviceNameFromKey("test:デスクマイク（テスト）"));
    }

    @Test
    void resolveSelectedKeyMatchesOnlyAvailableDevices() {
        List<VoiceInputDevices.Device> devices =
                List.of(
                        VoiceInputDevices.SYSTEM_DEFAULT,
                        new VoiceInputDevices.Device("Mic | USB", "Mic"));
        assertEquals("Mic | USB", VoiceInputDevices.resolveSelectedKey("Mic | USB", devices));
        assertEquals("", VoiceInputDevices.resolveSelectedKey("Gone | USB", devices));
        assertEquals("", VoiceInputDevices.resolveSelectedKey("", devices));
        assertEquals("", VoiceInputDevices.resolveSelectedKey(null, devices));
        assertEquals("", VoiceInputDevices.resolveSelectedKey("Mic | USB", null));
    }

    @Test
    void dedupeAndSortDedupesKeysLabelsAndSortsCaseInsensitively() {
        List<VoiceInputDevices.Device> result =
                VoiceInputDevices.dedupeAndSort(
                        List.of(
                                new VoiceInputDevices.Device("k2", "Mic"),
                                new VoiceInputDevices.Device("k1", "mic"),
                                new VoiceInputDevices.Device("k2", "Mic"),
                                new VoiceInputDevices.Device("k3", "Alpha"),
                                VoiceInputDevices.SYSTEM_DEFAULT));
        assertEquals(
                List.of("", "k3", "k1", "k2"),
                result.stream().map(VoiceInputDevices.Device::key).toList());
        assertEquals(
                List.of("", "Alpha", "mic", "Mic (2)"),
                result.stream().map(VoiceInputDevices.Device::label).toList());
    }

    @Test
    void dedupeAndSortAlwaysPutsSystemDefaultFirst() {
        assertEquals(
                List.of(VoiceInputDevices.SYSTEM_DEFAULT),
                VoiceInputDevices.dedupeAndSort(null));
        assertEquals(
                List.of(VoiceInputDevices.SYSTEM_DEFAULT),
                VoiceInputDevices.dedupeAndSort(List.of()));
        List<VoiceInputDevices.Device> result =
                VoiceInputDevices.dedupeAndSort(
                        List.of(new VoiceInputDevices.Device("k1", "Mic")));
        assertEquals(VoiceInputDevices.SYSTEM_DEFAULT, result.get(0));
    }

    @Test
    void testFixtureListsSyntheticDevicesAfterSystemDefault() {
        VoiceInputDevices.clearTestDevicesForTest();
        VoiceInputDevices.setTestDeviceLabelsForTest(
                List.of("デスクマイク（テスト）", "ヘッドセット（テスト・長い名前の表示確認用デバイス）"));
        List<VoiceInputDevices.Device> devices = VoiceInputDevices.listInputDevices();
        assertEquals(VoiceInputDevices.SYSTEM_DEFAULT, devices.get(0));
        assertEquals(3, devices.size());
        assertTrue(devices.stream().skip(1).allMatch(d -> d.key().startsWith("test:")));

        VoiceInputDevices.clearTestDevicesForTest();
        List<VoiceInputDevices.Device> cleared = VoiceInputDevices.listInputDevices();
        assertEquals(VoiceInputDevices.SYSTEM_DEFAULT, cleared.get(0));
        assertTrue(cleared.stream().noneMatch(d -> d.key().startsWith("test:")));
    }

    @Test
    void realEnumerationReturnsSystemDefaultFirstWithoutThrowing() {
        List<VoiceInputDevices.Device> devices = VoiceInputDevices.listInputDevices();
        assertFalse(devices.isEmpty());
        assertEquals(VoiceInputDevices.SYSTEM_DEFAULT, devices.get(0));
    }
}
