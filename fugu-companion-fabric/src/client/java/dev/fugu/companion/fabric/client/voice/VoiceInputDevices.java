package dev.fugu.companion.fabric.client.voice;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;

/**
 * B-281 enumeration of recordable input devices. The first entry is always
 * {@link #SYSTEM_DEFAULT} (key {@code ""}); enumeration failures degrade to
 * that entry only so headless / microphone-less environments stay safe.
 */
public final class VoiceInputDevices {
    /** Same format as {@code VoiceRecorder} capture: 48kHz/16bit/mono/signed/little-endian. */
    public static final AudioFormat FORMAT = new AudioFormat(48_000.0f, 16, 1, true, false);

    public record Device(String key, String label) {
        public Device {
            key = key == null ? "" : key;
            label = label == null ? "" : label;
        }
    }

    public static final Device SYSTEM_DEFAULT = new Device("", "");

    private static volatile List<String> testDeviceLabels;

    private VoiceInputDevices() {}

    /** Test-only fixture for clientBot UI verification; production code never calls this. */
    public static void setTestDeviceLabelsForTest(List<String> labels) {
        testDeviceLabels =
                labels == null ? null : Collections.unmodifiableList(new ArrayList<>(labels));
    }

    public static void clearTestDevicesForTest() {
        testDeviceLabels = null;
    }

    public static List<Device> listInputDevices() {
        List<String> testLabels = testDeviceLabels;
        if (testLabels != null) {
            List<Device> raw = new ArrayList<>();
            raw.add(SYSTEM_DEFAULT);
            for (String label : testLabels) {
                if (label == null || label.isBlank()) {
                    continue;
                }
                String trimmed = label.trim();
                raw.add(new Device("test:" + trimmed, trimmed));
            }
            return dedupeAndSort(raw);
        }
        List<Device> raw = new ArrayList<>();
        raw.add(SYSTEM_DEFAULT);
        try {
            TargetDataLine.Info info = new TargetDataLine.Info(TargetDataLine.class, FORMAT);
            for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
                try {
                    Mixer mixer = AudioSystem.getMixer(mixerInfo);
                    if (!mixer.isLineSupported(info)) {
                        continue;
                    }
                    String name = mixerInfo.getName() == null ? "" : mixerInfo.getName();
                    String description =
                            mixerInfo.getDescription() == null ? "" : mixerInfo.getDescription();
                    String label = name.isBlank() ? description : name;
                    raw.add(new Device(mixerKey(name, description), label));
                } catch (Throwable ignored) {
                    // Skip an unusable mixer; enumeration must never fail the caller.
                }
            }
        } catch (Throwable ignored) {
            // Fall through with whatever was collected (at minimum the system default).
        }
        return dedupeAndSort(raw);
    }

    public static String mixerKey(String name, String description) {
        return (name == null ? "" : name) + " | " + (description == null ? "" : description);
    }

    /** Display name portion of a saved key: text before {@code " | "} (empty key stays empty). */
    public static String deviceNameFromKey(String key) {
        if (key == null || key.isEmpty()) {
            return "";
        }
        if (key.startsWith("test:")) {
            return key.substring("test:".length());
        }
        int separator = key.indexOf(" | ");
        return separator >= 0 ? key.substring(0, separator) : key;
    }

    /** Returns the saved key when it is currently available, otherwise {@code ""} (system default). */
    public static String resolveSelectedKey(String savedKey, List<Device> devices) {
        if (savedKey == null || savedKey.isEmpty() || devices == null) {
            return "";
        }
        for (Device device : devices) {
            if (device != null && savedKey.equals(device.key())) {
                return savedKey;
            }
        }
        return "";
    }

    /**
     * Drops duplicate keys, disambiguates duplicate display labels with
     * {@code " (2)"} suffixes, sorts case-insensitively by label, and always
     * puts {@link #SYSTEM_DEFAULT} first.
     */
    public static List<Device> dedupeAndSort(List<Device> raw) {
        Map<String, Device> byKey = new LinkedHashMap<>();
        if (raw != null) {
            for (Device device : raw) {
                if (device == null || device.key().isEmpty()) {
                    continue;
                }
                byKey.putIfAbsent(device.key(), device);
            }
        }
        List<Device> rest = new ArrayList<>(byKey.values());
        rest.sort(
                Comparator.comparing((Device device) -> device.label(), String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(Device::key, String.CASE_INSENSITIVE_ORDER));

        List<Device> out = new ArrayList<>(rest.size() + 1);
        out.add(SYSTEM_DEFAULT);
        Set<String> usedLabels = new HashSet<>();
        for (Device device : rest) {
            String base = device.label().isBlank() ? device.key() : device.label();
            String candidate = base;
            int suffix = 1;
            while (usedLabels.contains(candidate.toLowerCase(Locale.ROOT))) {
                suffix++;
                candidate = base + " (" + suffix + ")";
            }
            usedLabels.add(candidate.toLowerCase(Locale.ROOT));
            out.add(new Device(device.key(), candidate));
        }
        return List.copyOf(out);
    }
}
