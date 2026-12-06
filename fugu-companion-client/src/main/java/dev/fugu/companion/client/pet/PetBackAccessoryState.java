package dev.fugu.companion.client.pet;

import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe, lock-free client state for B-183 3D pet back accessories and world-entity
 * suppression.
 */
public final class PetBackAccessoryState {
    private static final PetBackAccessoryState INSTANCE = new PetBackAccessoryState();

    private record View(
            PetBackAccessorySnapshot snapshot,
            Map<UUID, BackEntry> byPlayer,
            Set<UUID> suppressedWorldEntities) {
        static final View EMPTY =
                new View(PetBackAccessorySnapshot.EMPTY, Map.of(), Set.of());
    }

    private final AtomicReference<View> view = new AtomicReference<>(View.EMPTY);
    private final AtomicLong revision = new AtomicLong(0L);

    public PetBackAccessoryState() {}

    public static PetBackAccessoryState get() {
        return INSTANCE;
    }

    public PetBackAccessorySnapshot onSnapshotBytes(byte[] bytes) {
        PetBackAccessorySnapshot decoded = PetBackAccessoryCodec.decode(bytes);
        update(decoded);
        return decoded;
    }

    public void update(PetBackAccessorySnapshot snapshot) {
        PetBackAccessorySnapshot safe =
                snapshot == null ? PetBackAccessorySnapshot.EMPTY : snapshot;
        Map<UUID, BackEntry> byPlayer = new HashMap<>(safe.entries().size() * 2 + 1);
        Set<UUID> suppressed = new HashSet<>();
        for (BackEntry entry : safe.entries()) {
            UUID playerUuid = tryParseUuid(entry.playerUuid());
            if (playerUuid != null) {
                byPlayer.put(playerUuid, entry);
            }
            UUID petUuid = tryParseUuid(entry.petEntityUuid());
            if (petUuid != null) {
                suppressed.add(petUuid);
            }
            for (String fallbackRaw : entry.fallbackDisplayUuids()) {
                UUID fallbackUuid = tryParseUuid(fallbackRaw);
                if (fallbackUuid != null) {
                    suppressed.add(fallbackUuid);
                }
            }
        }
        suppressed.removeAll(byPlayer.keySet());
        view.set(new View(safe, Map.copyOf(byPlayer), Set.copyOf(suppressed)));
        revision.incrementAndGet();
    }

    public Optional<BackEntry> entryForPlayer(UUID playerUuid) {
        if (playerUuid == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(view.get().byPlayer().get(playerUuid));
    }

    public boolean hasEntry(UUID playerUuid) {
        return playerUuid != null && view.get().byPlayer().containsKey(playerUuid);
    }

    public boolean shouldSuppressWorldEntity(UUID entityUuid) {
        return entityUuid != null && view.get().suppressedWorldEntities().contains(entityUuid);
    }

    public List<BackEntry> entries() {
        return view.get().snapshot().entries();
    }

    public PetBackAccessorySnapshot snapshot() {
        return view.get().snapshot();
    }

    public long revision() {
        return revision.get();
    }

    public void clear() {
        view.set(View.EMPTY);
        revision.set(0L);
    }

    private static UUID tryParseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
