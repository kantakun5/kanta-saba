package dev.fugu.soundboard;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Keeps configured sound keys that the registry knows, in order. Unknown keys are skipped. */
public final class SoundKeyList {
    private SoundKeyList() {}

    public record Selection(List<String> active, List<String> skipped) {}

    public static Selection select(List<String> configured, Predicate<String> known) {
        List<String> active = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (configured == null) {
            return new Selection(List.of(), List.of());
        }
        for (String raw : configured) {
            String key = HornAssignmentCodec.canonicalSoundKey(raw);
            if (key == null) {
                skipped.add(raw == null ? "" : raw);
                continue;
            }
            if (!seen.add(key)) {
                skipped.add(key);
                continue;
            }
            if (known == null || !known.test(key)) {
                skipped.add(key);
                continue;
            }
            active.add(key);
        }
        return new Selection(List.copyOf(active), List.copyOf(skipped));
    }
}
