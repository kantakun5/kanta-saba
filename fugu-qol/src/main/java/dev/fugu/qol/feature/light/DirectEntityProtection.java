package dev.fugu.qol.feature.light;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Tameable;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Direct PDC protection checks for the two unchanged plugins (B-243a §1.5), used by Q-05/Q-15
 * alongside {@link LightQolPorts.ProtectedBlockPort}:
 *
 * <ul>
 *   <li>{@code FuguPlayerUX}: a {@code fuguplayerux:pet_owner} PDC with any non-blank string
 *       value (UUID parseability is NOT required — a malformed owner stamp still means an
 *       owner was recorded), a tamed {@link Tameable} ({@code isTamed()} alone suffices; an
 *       owner UUID is not required), or a {@link Fox} with a trusted player marks the entity
 *       as owned/protected.</li>
 *   <li>{@code FuguTrader} (villager bridge): a {@code *:trader_id} PDC key (any namespace;
 *       the mere presence of the key protects, regardless of its value) or an invulnerable
 *       trader entity marks the entity as protected.</li>
 * </ul>
 *
 * <p>Fail-closed reading: any exception while reading PDC / Tameable / Fox / invulnerable state
 * of a live entity yields {@link ProtectionSnapshot#unknown()} instead of "unprotected", so an
 * unreadable entity is treated as protected/unknown rather than attackable.
 *
 * <p>The pure overloads take a plain {@code "namespace:key" -> value} snapshot so they are fully
 * unit-testable without a running server; {@link #isDirectlyProtected(Entity)} reads the live
 * entity with the exact same predicates.
 */
public final class DirectEntityProtection {

    /** {@code fuguplayerux:pet_owner} (STRING UUID) written by FuguPlayerUX. */
    public static final NamespacedKey PET_OWNER_KEY = NamespacedKey.fromString("fuguplayerux:pet_owner");

    private DirectEntityProtection() {}

    /**
     * Pure snapshot view of an entity's protection-relevant state.
     *
     * @param pdcValues {@code "namespace:key"} to string value (values may be blank or null;
     *     for {@code trader_id} the key's mere presence is what matters)
     * @param invulnerable {@code entity.isInvulnerable()}
     * @param tameableTamedWithOwner tamed {@code Tameable} ({@code isTamed()} was true; legacy
     *     component name kept for compatibility)
     * @param trustedFoxOwnerPresent a fox with a first/second trusted player
     * @param unknown live reading failed somewhere: treat as protected (fail-closed)
     */
    public record ProtectionSnapshot(
            Map<String, String> pdcValues,
            boolean invulnerable,
            boolean tameableTamedWithOwner,
            boolean trustedFoxOwnerPresent,
            boolean unknown) {

        public ProtectionSnapshot {
            // LinkedHashMap copy (not Map.copyOf) so that present-but-null values survive:
            // trader_id protection is by key presence, including null/blank values.
            pdcValues = pdcValues == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(pdcValues));
        }

        /** Legacy 4-component form (unknown = false) kept for existing callers/tests. */
        public ProtectionSnapshot(
                Map<String, String> pdcValues, boolean invulnerable, boolean tameableTamedWithOwner, boolean trustedFoxOwnerPresent) {
            this(pdcValues, invulnerable, tameableTamedWithOwner, trustedFoxOwnerPresent, false);
        }

        public static ProtectionSnapshot empty() {
            return new ProtectionSnapshot(Map.of(), false, false, false, false);
        }

        /** Fail-closed snapshot: the entity's protection state could not be fully read. */
        public static ProtectionSnapshot unknownSnapshot() {
            return new ProtectionSnapshot(Map.of(), false, false, false, true);
        }
    }

    /** True when a non-blank {@code fuguplayerux:pet_owner} value exists (UUID parse not required). */
    public static boolean hasPetOwnerPdc(Map<String, String> pdcValues) {
        if (pdcValues == null) {
            return false;
        }
        String raw = pdcValues.get("fuguplayerux:pet_owner");
        return raw != null && !raw.isBlank();
    }

    /**
     * True when any {@code *:trader_id} key is present at all (namespace-agnostic; the value —
     * blank, null, or otherwise — is irrelevant, presence alone protects).
     */
    public static boolean hasTraderPdc(Map<String, String> pdcValues) {
        if (pdcValues == null || pdcValues.isEmpty()) {
            return false;
        }
        for (String key : pdcValues.keySet()) {
            if (key != null && (key.endsWith(":trader_id") || key.equals("trader_id"))) {
                return true;
            }
        }
        return false;
    }

    /** True when a non-blank {@code fuguplayerux:pet_owner} value parses as a UUID (informational). */
    public static boolean hasParseablePetOwnerUuid(Map<String, String> pdcValues) {
        if (pdcValues == null) {
            return false;
        }
        String raw = pdcValues.get("fuguplayerux:pet_owner");
        if (raw == null || raw.isBlank()) {
            return false;
        }
        try {
            UUID.fromString(raw.trim());
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * The direct-protection predicate: pet-owner PDC, trader PDC key presence, tamed Tameable,
     * trusted fox, invulnerable (trader entities are invulnerable; treating invulnerability
     * alone as protected is the conservative direction for Q-05/Q-15), or an unreadable
     * (UNKNOWN) live reading.
     */
    public static boolean isDirectlyProtected(ProtectionSnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        return snapshot.unknown()
                || hasPetOwnerPdc(snapshot.pdcValues())
                || hasTraderPdc(snapshot.pdcValues())
                || snapshot.tameableTamedWithOwner()
                || snapshot.trustedFoxOwnerPresent()
                || snapshot.invulnerable();
    }

    /** Live-entity variant with identical semantics. */
    public static boolean isDirectlyProtected(Entity entity) {
        if (entity == null) {
            return false;
        }
        return isDirectlyProtected(snapshotOf(entity));
    }

    /**
     * Builds the pure snapshot from a live entity. Any read failure (PDC access, {@code isTamed},
     * trusted-fox getters, {@code isInvulnerable}) flips the snapshot to UNKNOWN (protected)
     * instead of silently reading as unprotected.
     */
    public static ProtectionSnapshot snapshotOf(Entity entity) {
        if (entity == null) {
            return ProtectionSnapshot.empty();
        }
        boolean unknown = false;
        boolean tameableTamed = false;
        if (entity instanceof Tameable tameable) {
            try {
                // isTamed() alone protects (owner UUID not required).
                tameableTamed = tameable.isTamed();
            } catch (RuntimeException | LinkageError ex) {
                unknown = true;
            }
        }
        boolean trustedFox = false;
        if (entity instanceof Fox fox) {
            try {
                trustedFox = fox.getFirstTrustedPlayer() != null || fox.getSecondTrustedPlayer() != null;
            } catch (RuntimeException | LinkageError ex) {
                unknown = true;
            }
        }
        Map<String, String> values = new LinkedHashMap<>();
        try {
            PersistentDataContainer pdc = entity.getPersistentDataContainer();
            String petOwner = pdc.get(PET_OWNER_KEY, PersistentDataType.STRING);
            if (petOwner != null) {
                values.put("fuguplayerux:pet_owner", petOwner);
            }
            for (NamespacedKey key : pdc.getKeys()) {
                if (key != null && "trader_id".equals(key.getKey())) {
                    // Presence alone protects: record the key even when its STRING value is
                    // null/unreadable (stored under another type) instead of skipping it.
                    String value = null;
                    try {
                        value = pdc.get(key, PersistentDataType.STRING);
                    } catch (RuntimeException | LinkageError ex) {
                        unknown = true;
                    }
                    values.put(key.toString(), value);
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            unknown = true;
        }
        boolean invulnerable = false;
        try {
            invulnerable = entity.isInvulnerable();
        } catch (RuntimeException | LinkageError ex) {
            unknown = true;
        }
        return new ProtectionSnapshot(values, invulnerable, tameableTamed, trustedFox, unknown);
    }
}
