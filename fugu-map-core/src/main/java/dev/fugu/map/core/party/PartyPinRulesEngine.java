package dev.fugu.map.core.party;

import dev.fugu.map.core.protocol.MapDyeColor;
import dev.fugu.map.core.protocol.MapProtocolConstants;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure party temporary-pin rules (B-242a section 3.4): at most 3 pins per player and
 * 12 pins per party, no time-based expiry. When the owner already holds 3 pins their
 * oldest pin is FIFO-replaced (total stays the same). When the party total is 12 and
 * the owner holds fewer than 3 pins, placement is refused with
 * {@link PartyPinStatus#PARTY_TOTAL_LIMIT_REACHED} and nobody else's pin is ever removed.
 * Disbanding the party clears every pin.
 */
public final class PartyPinRulesEngine {
    public enum PartyPinStatus {
        OK,
        PARTY_TOTAL_LIMIT_REACHED,
        INVALID_ARGUMENT
    }

    public record PartyPin(UUID pinId, UUID partyId, UUID ownerUuid, String worldName, double x, double y, double z,
            String label, String dyeColorId, long createdAtMs) {
        public PartyPin {
            Objects.requireNonNull(pinId, "pinId");
            Objects.requireNonNull(partyId, "partyId");
            Objects.requireNonNull(ownerUuid, "ownerUuid");
            Objects.requireNonNull(worldName, "worldName");
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(dyeColorId, "dyeColorId");
            MapProtocolConstants.requireFinite(x, "pin x");
            MapProtocolConstants.requireFinite(y, "pin y");
            MapProtocolConstants.requireFinite(z, "pin z");
            MapProtocolConstants.checkStringLength(label, MapProtocolConstants.MAX_PIN_NAME_CHARS, "pin label");
            MapDyeColor.fromId(dyeColorId);
        }
    }

    public record PartyPinResult(PartyPinStatus status, Optional<PartyPin> pin, Optional<PartyPin> replacedPin,
            String message) {
        public PartyPinResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(pin, "pin");
            Objects.requireNonNull(replacedPin, "replacedPin");
            Objects.requireNonNull(message, "message");
        }

        public boolean ok() {
            return status == PartyPinStatus.OK;
        }
    }

    private final UUID partyId;
    private final List<PartyPin> pins = new ArrayList<>();

    public PartyPinRulesEngine(UUID partyId) {
        this.partyId = Objects.requireNonNull(partyId, "partyId");
    }

    public UUID partyId() {
        return partyId;
    }

    public synchronized PartyPinResult addPin(PartyPin pin) {
        Objects.requireNonNull(pin, "pin");
        if (!partyId.equals(pin.partyId())) {
            throw new IllegalArgumentException("pin partyId " + pin.partyId() + " does not match engine party " + partyId);
        }
        for (PartyPin existing : pins) {
            if (existing.pinId().equals(pin.pinId())) {
                return new PartyPinResult(PartyPinStatus.INVALID_ARGUMENT, Optional.empty(), Optional.empty(),
                        "duplicate pinId: " + pin.pinId());
            }
        }
        List<PartyPin> owned = pinsOfInternal(pin.ownerUuid());
        if (owned.size() >= MapProtocolConstants.MAX_PARTY_PINS_PER_PLAYER) {
            PartyPin oldest = owned.stream()
                    .min(Comparator.comparingLong(PartyPin::createdAtMs).thenComparing(PartyPin::pinId))
                    .orElseThrow();
            pins.remove(oldest);
            pins.add(pin);
            return new PartyPinResult(PartyPinStatus.OK, Optional.of(pin), Optional.of(oldest),
                    "replaced owner's oldest pin (FIFO)");
        }
        if (pins.size() >= MapProtocolConstants.MAX_PARTY_PINS_TOTAL) {
            return new PartyPinResult(PartyPinStatus.PARTY_TOTAL_LIMIT_REACHED, Optional.empty(), Optional.empty(),
                    "party already holds " + MapProtocolConstants.MAX_PARTY_PINS_TOTAL
                            + " pins; delete a pin manually to make room");
        }
        pins.add(pin);
        return new PartyPinResult(PartyPinStatus.OK, Optional.of(pin), Optional.empty(), "pin placed");
    }

    public synchronized PartyPinResult addPin(UUID pinId, UUID ownerUuid, String worldName, double x, double y,
            double z, String label, String dyeColorId, long createdAtMs) {
        return addPin(new PartyPin(pinId, partyId, ownerUuid, worldName, x, y, z, label, dyeColorId, createdAtMs));
    }

    public synchronized boolean removePin(UUID pinId) {
        Objects.requireNonNull(pinId, "pinId");
        return pins.removeIf(p -> p.pinId().equals(pinId));
    }

    public synchronized boolean removePin(UUID ownerUuid, UUID pinId) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        Objects.requireNonNull(pinId, "pinId");
        return pins.removeIf(p -> p.pinId().equals(pinId) && p.ownerUuid().equals(ownerUuid));
    }

    /** Called when the party is disbanded: every pin is cleared, unconditionally. */
    public synchronized void clearAll() {
        pins.clear();
    }

    public synchronized void onPartyDisbanded() {
        clearAll();
    }

    public synchronized List<PartyPin> pins() {
        return pins.stream()
                .sorted(Comparator.comparingLong(PartyPin::createdAtMs).thenComparing(PartyPin::pinId))
                .toList();
    }

    public synchronized List<PartyPin> pinsOf(UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return pinsOfInternal(ownerUuid);
    }

    public synchronized int countOf(UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return pinsOfInternal(ownerUuid).size();
    }

    public synchronized int totalCount() {
        return pins.size();
    }

    private List<PartyPin> pinsOfInternal(UUID ownerUuid) {
        return pins.stream()
                .filter(p -> p.ownerUuid().equals(ownerUuid))
                .sorted(Comparator.comparingLong(PartyPin::createdAtMs).thenComparing(PartyPin::pinId))
                .toList();
    }
}
