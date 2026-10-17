package dev.fugu.soundboard;

/**
 * Per-listener horn loudness. {@code volume} is everyone else's horns.
 * {@code volume_self} is the player's own horn. A saved {@code volume} with no
 * {@code volume_self} is copied onto both, so the old single slider does not
 * jump to 100 for one of them.
 */
public final class PlayerVolumes {
    public static final int GUI_STEP = 10;
    /** Last three menu slots are own volume, others volume, and a blank pane. */
    public static final int GUI_RESERVED = 3;

    public record Resolved(int self, int others, boolean writeSelf) {}

    private PlayerVolumes() {}

    public static Resolved resolve(Integer storedSelf, Integer storedOthers, int fallback, int min, int max) {
        int others = HornAssignmentCodec.decodeVolume(storedOthers, fallback, min, max);
        if (storedSelf == null && storedOthers != null) {
            return new Resolved(others, others, true);
        }
        int self = HornAssignmentCodec.decodeVolume(storedSelf, fallback, min, max);
        return new Resolved(self, others, false);
    }

    /** The source hears their own slider. Every other listener hears their others slider. */
    public static int forListener(boolean listenerIsSource, int selfVolume, int othersVolume) {
        return listenerIsSource ? selfVolume : othersVolume;
    }

    public static int soundSlots(int guiSize) {
        return Math.max(0, guiSize - GUI_RESERVED);
    }

    public static int step(int current, int delta, int min, int max) {
        int low = Math.min(min, max);
        int high = Math.max(min, max);
        long next = (long) current + delta;
        if (next < low) {
            return low;
        }
        if (next > high) {
            return high;
        }
        return (int) next;
    }
}
