package dev.fugu.companion.client.pet;

import dev.fugu.companion.client.pet.PetEmoteCodec.PetEmoteEntry;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe 144 FPS runtime store for active petting / washi-washi emote sessions (both local
 * optimistic hold and server-synced nearby multiplayer emotes).
 */
public final class PetEmoteState {
    private static final PetEmoteState INSTANCE = new PetEmoteState();

    public record ActiveEmoteSample(
            String playerUuid,
            String petEntityUuid,
            String species,
            String phase,
            double progress,
            double ageSec,
            double remainingSec,
            double totalDurationSec,
            boolean happy) {
        public boolean isActive() {
            return remainingSec > 0.0d;
        }
    }

    private record StoredEmote(
            String playerUuid,
            String petEntityUuid,
            String species,
            String phase,
            double progress,
            int serverElapsedMs,
            int durationMs,
            long receivedNanos,
            boolean happy) {
        ActiveEmoteSample sample(long nowNanos) {
            double sinceRxSec = Math.max(0.0d, (nowNanos - receivedNanos) / 1_000_000_000.0d);
            double totalSec = durationMs / 1000.0d;
            double remSec = Math.max(0.0d, totalSec - sinceRxSec);
            double ageSec = (serverElapsedMs / 1000.0d) + sinceRxSec;
            return new ActiveEmoteSample(
                    playerUuid, petEntityUuid, species, phase, progress, ageSec, remSec, totalSec, happy);
        }
    }

    private record RemoteMaps(Map<String, StoredEmote> byPlayer, Map<String, StoredEmote> byPet) {
        static final RemoteMaps EMPTY = new RemoteMaps(Map.of(), Map.of());
    }

    private volatile RemoteMaps remote = RemoteMaps.EMPTY;
    private final AtomicReference<StoredEmote> localOverride = new AtomicReference<>();

    private PetEmoteState() {}

    public static PetEmoteState get() {
        return INSTANCE;
    }

    public void onSnapshotBytes(byte[] payload) {
        List<PetEmoteEntry> entries = PetEmoteCodec.decodeSnapshotS2C(payload);
        replaceRemote(entries, System.nanoTime());
    }

    public void replaceRemote(List<PetEmoteEntry> entries, long nowNanos) {
        if (entries == null || entries.isEmpty()) {
            remote = RemoteMaps.EMPTY;
            return;
        }
        Map<String, StoredEmote> nextByPlayer = new HashMap<>(entries.size() * 2);
        Map<String, StoredEmote> nextByPet = new HashMap<>(entries.size() * 2);
        for (PetEmoteEntry e : entries) {
            if (e == null || e.playerUuid().isEmpty() || e.petEntityUuid().isEmpty()) {
                continue;
            }
            String pKey = norm(e.playerUuid());
            String petKey = norm(e.petEntityUuid());
            StoredEmote stored =
                    new StoredEmote(
                            pKey,
                            petKey,
                            e.species(),
                            e.phase(),
                            e.progress(),
                            e.elapsedMs(),
                            e.durationMs(),
                            nowNanos,
                            e.happy());
            nextByPlayer.put(pKey, stored);
            nextByPet.put(petKey, stored);
        }
        remote = new RemoteMaps(Map.copyOf(nextByPlayer), Map.copyOf(nextByPet));
    }

    public void setLocalOptimistic(
            String playerUuid,
            String petEntityUuid,
            String species,
            String phase,
            double progress,
            double elapsedSec,
            int holdDurationMs,
            boolean happy) {
        if (playerUuid == null || playerUuid.isBlank() || petEntityUuid == null || petEntityUuid.isBlank()) {
            localOverride.set(null);
            return;
        }
        localOverride.set(
                new StoredEmote(
                        norm(playerUuid),
                        norm(petEntityUuid),
                        species == null ? "" : species.trim().toUpperCase(Locale.ROOT),
                        phase == null ? PetEmoteCodec.PHASE_SOFT : phase.trim().toUpperCase(Locale.ROOT),
                        Math.max(0.0d, Math.min(1.0d, progress)),
                        (int) Math.max(0L, Math.round(elapsedSec * 1000.0d)),
                        Math.max(250, holdDurationMs),
                        System.nanoTime(),
                        happy));
    }

    public void clearLocalOptimistic() {
        localOverride.set(null);
    }

    public void clearAll() {
        remote = RemoteMaps.EMPTY;
        localOverride.set(null);
    }

    public boolean hasRemoteFor(String playerUuid, String petEntityUuid) {
        if (playerUuid == null || playerUuid.isBlank() || petEntityUuid == null || petEntityUuid.isBlank()) {
            return false;
        }
        StoredEmote entry = remote.byPlayer().get(norm(playerUuid));
        if (entry == null || !norm(petEntityUuid).equals(entry.petEntityUuid())) {
            return false;
        }
        return entry.sample(System.nanoTime()).isActive();
    }

    public ActiveEmoteSample forPlayer(String playerUuid) {
        return forPlayer(playerUuid, System.nanoTime());
    }

    public ActiveEmoteSample forPlayer(String playerUuid, long nowNanos) {
        if (playerUuid == null || playerUuid.isBlank()) {
            return null;
        }
        String key = norm(playerUuid);
        StoredEmote local = localOverride.get();
        if (local != null && key.equals(local.playerUuid())) {
            ActiveEmoteSample sample = local.sample(nowNanos);
            if (sample.isActive()) {
                return sample;
            }
            localOverride.compareAndSet(local, null);
        }
        StoredEmote entry = remote.byPlayer().get(key);
        if (entry == null) {
            return null;
        }
        ActiveEmoteSample sample = entry.sample(nowNanos);
        return sample.isActive() ? sample : null;
    }

    public ActiveEmoteSample forPet(String petEntityUuid) {
        return forPet(petEntityUuid, System.nanoTime());
    }

    public ActiveEmoteSample forPet(String petEntityUuid, long nowNanos) {
        if (petEntityUuid == null || petEntityUuid.isBlank()) {
            return null;
        }
        String key = norm(petEntityUuid);
        StoredEmote local = localOverride.get();
        if (local != null && key.equals(local.petEntityUuid())) {
            ActiveEmoteSample sample = local.sample(nowNanos);
            if (sample.isActive()) {
                return sample;
            }
            localOverride.compareAndSet(local, null);
        }
        StoredEmote entry = remote.byPet().get(key);
        if (entry == null) {
            return null;
        }
        ActiveEmoteSample sample = entry.sample(nowNanos);
        return sample.isActive() ? sample : null;
    }

    public ActiveEmoteSample localSample() {
        StoredEmote local = localOverride.get();
        if (local == null) {
            return null;
        }
        ActiveEmoteSample sample = local.sample(System.nanoTime());
        if (!sample.isActive()) {
            localOverride.compareAndSet(local, null);
            return null;
        }
        return sample;
    }

    public List<ActiveEmoteSample> allActive() {
        long now = System.nanoTime();
        StoredEmote local = localOverride.get();
        Map<String, StoredEmote> byPet = remote.byPet();
        if (local == null && byPet.isEmpty()) {
            return List.of();
        }
        Map<String, ActiveEmoteSample> out = new HashMap<>();
        if (local != null) {
            ActiveEmoteSample s = local.sample(now);
            if (s.isActive()) {
                out.put(s.petEntityUuid(), s);
            } else {
                localOverride.compareAndSet(local, null);
            }
        }
        for (StoredEmote entry : byPet.values()) {
            if (out.containsKey(entry.petEntityUuid())) {
                continue;
            }
            ActiveEmoteSample s = entry.sample(now);
            if (s.isActive()) {
                out.put(s.petEntityUuid(), s);
            }
        }
        return out.isEmpty() ? List.of() : List.copyOf(out.values());
    }

    private static String norm(String uuid) {
        return uuid.trim().toLowerCase(Locale.ROOT);
    }
}
