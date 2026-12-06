package dev.fugu.jukebox.service;

import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import org.bukkit.Material;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Server-authoritative vanilla music disc interrupt coordinator keyed by BlockKey + interruptEpoch (JB-12 [P1]).
 *
 * Invariants:
 * - When IDLE (no yt-dlp custom playback active), disc insertion returns VANILLA_PASSTHROUGH (100% vanilla, Req 14).
 * - When CUSTOM_PLAYING, disc insertion snapshots custom playback, increments interruptEpoch, and transitions
 *   to DISC_INTERRUPT so FuguCompanion routes the client-local vanilla .ogg through 10-band EQ + volume sync (Req 13).
 * - Eject, hopper extract, block break, owner change, or expected disc end cleanly resumes custom playback
 *   ONLY if the saved custom session was not explicitly stopped/broken/changed in the meantime.
 * - Each BlockKey maintains independent state so nearby jukeboxes never interfere.
 */
public final class VanillaDiscCoordinator {
    public static final long DEFAULT_DISC_DURATION_MS = 200_000L;

    public enum State {
        IDLE,
        CUSTOM_PLAYING,
        DISC_INTERRUPT
    }

    public enum ActionType {
        VANILLA_PASSTHROUGH,
        INTERRUPT_WITH_EQ,
        RESUME_CUSTOM,
        STOP_TO_IDLE,
        NO_OP
    }

    public record SavedCustomSnapshot(
            UUID instanceId,
            UUID ownerUuid,
            String trackId,
            String albumId,
            int albumIndex,
            long positionMs,
            boolean paused
    ) {
    }

    public record EntryState(
            BlockKey key,
            State state,
            long interruptEpoch,
            SavedCustomSnapshot savedCustom,
            String discSoundId,
            String discTitle,
            long discExpectedEndMs
    ) {
    }

    public record Action(
            ActionType type,
            BlockKey key,
            long interruptEpoch,
            UUID instanceId,
            UUID ownerUuid,
            String discSoundId,
            String discTitle,
            SavedCustomSnapshot resumeSnapshot
    ) {
        public static Action passthrough(BlockKey key) {
            return new Action(ActionType.VANILLA_PASSTHROUGH, key, 0L, null, null, "", "", null);
        }

        public static Action noOp(BlockKey key) {
            return new Action(ActionType.NO_OP, key, 0L, null, null, "", "", null);
        }
    }

    private static final Map<String, Long> DISC_DURATIONS_MS = Map.ofEntries(
            Map.entry("13", 178_000L),
            Map.entry("cat", 185_000L),
            Map.entry("blocks", 345_000L),
            Map.entry("chirp", 185_000L),
            Map.entry("far", 174_000L),
            Map.entry("mall", 197_000L),
            Map.entry("mellohi", 96_000L),
            Map.entry("stal", 150_000L),
            Map.entry("strad", 188_000L),
            Map.entry("ward", 251_000L),
            Map.entry("11", 71_000L),
            Map.entry("wait", 238_000L),
            Map.entry("otherside", 195_000L),
            Map.entry("5", 178_000L),
            Map.entry("pigstep", 149_000L),
            Map.entry("relic", 218_000L),
            Map.entry("creator", 176_000L),
            Map.entry("creator_music_box", 73_000L),
            Map.entry("precipice", 299_000L),
            Map.entry("tears", 175_000L),
            Map.entry("lava_chicken", 134_000L)
    );

    private final Map<BlockKey, EntryState> entries = new HashMap<>();

    public synchronized Optional<EntryState> getState(BlockKey key) {
        return key == null ? Optional.empty() : Optional.ofNullable(entries.get(key));
    }

    public synchronized int trackedEntryCount() {
        return entries.size();
    }

    public synchronized long currentEpoch(BlockKey key) {
        EntryState e = entries.get(key);
        return e == null ? 0L : e.interruptEpoch();
    }

    /**
     * Marks a jukebox block as playing custom yt-dlp music.
     * If a disc interrupt was active, bumps epoch and replaces it with CUSTOM_PLAYING.
     */
    public synchronized EntryState onCustomPlayStart(
            BlockKey key,
            UUID instanceId,
            UUID ownerUuid,
            String trackId,
            String albumId,
            int albumIndex,
            long positionMs,
            boolean paused
    ) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        EntryState prev = entries.get(key);
        long nextEpoch = prev == null ? 1L : (prev.state() == State.DISC_INTERRUPT ? prev.interruptEpoch() + 1L : Math.max(1L, prev.interruptEpoch()));
        SavedCustomSnapshot snap = new SavedCustomSnapshot(instanceId, ownerUuid, trackId, albumId, albumIndex, positionMs, paused);
        EntryState next = new EntryState(key, State.CUSTOM_PLAYING, nextEpoch, snap, "", "", 0L);
        entries.put(key, next);
        return next;
    }

    /**
     * Updates the current custom track position snapshot while CUSTOM_PLAYING.
     */
    public synchronized void updateCustomPosition(BlockKey key, long positionMs, boolean paused) {
        EntryState cur = entries.get(key);
        if (cur == null || cur.state() != State.CUSTOM_PLAYING || cur.savedCustom() == null) {
            return;
        }
        SavedCustomSnapshot s = cur.savedCustom();
        SavedCustomSnapshot updated = new SavedCustomSnapshot(
                s.instanceId(), s.ownerUuid(), s.trackId(), s.albumId(), s.albumIndex(), Math.max(0L, positionMs), paused
        );
        entries.put(key, new EntryState(key, State.CUSTOM_PLAYING, cur.interruptEpoch(), updated, "", "", 0L));
    }

    /**
     * Marks custom playback explicitly stopped. If currently in DISC_INTERRUPT, clears the saved custom snapshot
     * so ending/ejecting the vanilla disc will NOT resurrect a stopped track (JB-12).
     */
    public synchronized long onCustomPlayStop(BlockKey key) {
        EntryState cur = entries.get(key);
        if (cur == null) {
            return 0L;
        }
        long nextEpoch = cur.interruptEpoch() + 1L;
        if (cur.state() == State.DISC_INTERRUPT) {
            entries.put(key, new EntryState(
                    key, State.DISC_INTERRUPT, nextEpoch, null,
                    cur.discSoundId(), cur.discTitle(), cur.discExpectedEndMs()
            ));
        } else {
            // Remove dead IDLE entry when no active disc or saved custom snapshot remains (JB-27)
            entries.remove(key);
        }
        return nextEpoch;
    }

    /**
     * Handles player or hopper insertion of a vanilla music disc at BlockKey.
     */
    public synchronized Action onDiscInsert(
            BlockKey key,
            String discSoundId,
            String discTitle,
            long discDurationMs,
            long currentCustomPosMs,
            boolean currentCustomPaused,
            long nowMs
    ) {
        Objects.requireNonNull(key, "key");
        EntryState cur = entries.get(key);
        if (cur == null || cur.state() == State.IDLE) {
            // Requirement 14: standalone vanilla disc must remain 100% native vanilla.
            return Action.passthrough(key);
        }
        long duration = discDurationMs > 0L ? discDurationMs : DEFAULT_DISC_DURATION_MS;
        long nextEpoch = cur.interruptEpoch() + 1L;
        SavedCustomSnapshot saved = cur.savedCustom();
        if (cur.state() == State.CUSTOM_PLAYING && saved != null) {
            saved = new SavedCustomSnapshot(
                    saved.instanceId(),
                    saved.ownerUuid(),
                    saved.trackId(),
                    saved.albumId(),
                    saved.albumIndex(),
                    Math.max(0L, currentCustomPosMs),
                    currentCustomPaused
            );
        }
        String cleanSound = discSoundId == null ? "" : discSoundId;
        String cleanTitle = discTitle == null ? "Music Disc" : discTitle;
        EntryState next = new EntryState(
                key, State.DISC_INTERRUPT, nextEpoch, saved, cleanSound, cleanTitle, nowMs + duration
        );
        entries.put(key, next);
        UUID instId = saved != null ? saved.instanceId() : null;
        UUID ownerId = saved != null ? saved.ownerUuid() : null;
        return new Action(ActionType.INTERRUPT_WITH_EQ, key, nextEpoch, instId, ownerId, cleanSound, cleanTitle, saved);
    }

    /**
     * Handles disc eject, hopper extraction, or expected disc completion timer.
     * Pass expectedEpoch >= 0 when invoked from a timer so stale timers are safely ignored.
     */
    public synchronized Action onDiscEjectOrEnd(BlockKey key, long expectedEpoch) {
        EntryState cur = entries.get(key);
        if (cur == null || cur.state() != State.DISC_INTERRUPT) {
            return Action.noOp(key);
        }
        if (expectedEpoch >= 0L && cur.interruptEpoch() != expectedEpoch) {
            return Action.noOp(key);
        }
        long nextEpoch = cur.interruptEpoch() + 1L;
        SavedCustomSnapshot saved = cur.savedCustom();
        if (saved != null && saved.trackId() != null && !saved.trackId().isEmpty()) {
            entries.put(key, new EntryState(key, State.CUSTOM_PLAYING, nextEpoch, saved, "", "", 0L));
            return new Action(
                    ActionType.RESUME_CUSTOM, key, nextEpoch,
                    saved.instanceId(), saved.ownerUuid(), "", "", saved
            );
        }
        // Remove dead IDLE entry when no saved custom snapshot remains (JB-27)
        entries.remove(key);
        return new Action(ActionType.STOP_TO_IDLE, key, nextEpoch, null, null, "", "", null);
    }

    /**
     * Handles block break or ownership invalidation: immediately cancels any interrupt/resume
     * and removes the dead entry to prevent unbounded map retention (JB-27).
     */
    public synchronized Action onBlockBreakOrInvalidated(BlockKey key) {
        EntryState cur = entries.remove(key);
        if (cur == null) {
            return Action.noOp(key);
        }
        long nextEpoch = cur.interruptEpoch() + 1L;
        UUID instId = cur.savedCustom() != null ? cur.savedCustom().instanceId() : null;
        UUID ownerId = cur.savedCustom() != null ? cur.savedCustom().ownerUuid() : null;
        if (cur.state() == State.IDLE) {
            return Action.noOp(key);
        }
        return new Action(ActionType.STOP_TO_IDLE, key, nextEpoch, instId, ownerId, "", "", null);
    }

    /**
     * Scans active DISC_INTERRUPT states and completes any whose expected disc duration elapsed.
     */
    public synchronized List<Action> tick(long nowMs) {
        List<Action> actions = new ArrayList<>();
        List<EntryState> snapshot = new ArrayList<>(entries.values());
        for (EntryState e : snapshot) {
            if (e.state() == State.DISC_INTERRUPT && e.discExpectedEndMs() > 0L && nowMs >= e.discExpectedEndMs()) {
                Action a = onDiscEjectOrEnd(e.key(), e.interruptEpoch());
                if (a.type() != ActionType.NO_OP) {
                    actions.add(a);
                }
            }
        }
        return actions;
    }

    public record DiscInfo(String soundId, String displayTitle, long durationMs) {
    }

    public static Optional<DiscInfo> describeDisc(Material material) {
        if (material == null || !material.isRecord()) {
            return Optional.empty();
        }
        String key = material.getKey().getKey().toLowerCase(Locale.ROOT);
        String suffix = key.startsWith("music_disc_") ? key.substring("music_disc_".length()) : key;
        String soundId = "minecraft:music_disc." + suffix;
        String title = "Music Disc - " + suffix.replace('_', ' ');
        long dur = DISC_DURATIONS_MS.getOrDefault(suffix, DEFAULT_DISC_DURATION_MS);
        return Optional.of(new DiscInfo(soundId, title, dur));
    }
}
