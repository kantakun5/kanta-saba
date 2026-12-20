package dev.fugu.minion;

import dev.fugu.api.skill.LifeSkillService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Single-source-of-truth hash-chained journal for minion XP (B-302 R8-F/R9-F/R10): observation
 * cursors ({@code BASELINE_NO_GRANT} / {@code NO_GRANT}) and grant reservations are distinct entry
 * types in one compliant chain. Replay rebuilds cursors, reservations and per-owner/day usage;
 * held (PENDING/HELD/QUARANTINED) reservations keep consuming the day frame until authority-side
 * same-operation proof resolves them.
 */
final class LifeXpJournal {

    record Cursor(
            String individualId,
            long generation,
            UUID owner,
            String typeId,
            String actionKey,
            String dayKey,
            String runEpoch,
            long lastAction,
            long lastObservedAtMs) {}

    enum ReservationState {
        PENDING,
        CONFIRMED,
        HELD, // DAY_MISMATCH_HOLD: quota kept, player stopped.
        QUARANTINED,
        RELEASED // Authority-proven non-acceptance: quota freed, excluded from usage.
    }

    record Reservation(
            String eventId,
            String operationId,
            String parentCanonical,
            UUID owner,
            String individualId,
            long generation,
            String typeId,
            LifeSkillService.LifeJobKey job,
            String actionKey,
            long fromAction,
            long toAction,
            int count,
            String evidenceDigest,
            String dayKey,
            ReservationState state) {}

    record Replay(
            Map<String, Cursor> cursorsByIndividual,
            Map<String, Reservation> reservationsByEvent,
            String errorOrNull) {
        boolean ok() {
            return errorOrNull == null;
        }
    }

    private final ChainedLedger ledger;

    LifeXpJournal(ChainedLedger ledger) {
        this.ledger = ledger;
    }

    ChainedLedger ledger() {
        return ledger;
    }

    /** True when a durable NO_GRANT/BASELINE_NO_GRANT entry exists for the exact observation window. */
    boolean containsNoGrantEntry(
            UUID owner, String individualId, long fromAction, long toAction, String dayKey, String type) {
        ChainedLedger.LoadResult loaded = ledger.verify();
        if (!loaded.ok()) {
            return false;
        }
        for (ChainedLedger.Entry entry : loaded.entries()) {
            String json = entry.payloadJson();
            if (!type.equals(JsonMini.extractString(json, "type"))) {
                continue;
            }
            if (owner.toString().equals(JsonMini.extractString(json, "owner"))
                    && individualId.equals(JsonMini.extractString(json, "individualId"))
                    && Long.valueOf(fromAction).equals(JsonMini.extractLong(json, "fromAction"))
                    && Long.valueOf(toAction).equals(JsonMini.extractLong(json, "toAction"))
                    && dayKey.equals(JsonMini.extractString(json, "dayKey"))) {
                return true;
            }
        }
        return false;
    }

    ChainedLedger.Entry appendBaseline(Cursor cursor, long fromAction, long toAction) throws IOException {
        return ledger.append(cursorPayload("BASELINE_NO_GRANT", cursor, fromAction, toAction, null, null));
    }

    ChainedLedger.Entry appendNoGrant(Cursor cursorAfter, long fromAction, long toAction, String reason) throws IOException {
        return ledger.append(cursorPayload("NO_GRANT", cursorAfter, fromAction, toAction, reason, null));
    }

    ChainedLedger.Entry appendCursor(Cursor cursor) throws IOException {
        return ledger.append(cursorPayload("CURSOR", cursor, cursor.lastAction(), cursor.lastAction(), null, null));
    }

    private String cursorPayload(
            String type, Cursor cursor, long fromAction, long toAction, String reason, String ignored) {
        JsonMini.Obj obj =
                new JsonMini.Obj()
                        .put("type", type)
                        .put("individualId", cursor.individualId())
                        .putLong("generation", cursor.generation())
                        .put("owner", cursor.owner().toString())
                        .put("typeId", cursor.typeId())
                        .put("actionKey", cursor.actionKey())
                        .put("dayKey", cursor.dayKey())
                        .put("runEpoch", cursor.runEpoch())
                        .putLong("fromAction", fromAction)
                        .putLong("toAction", toAction)
                        .putLong("lastObservedAt", cursor.lastObservedAtMs());
        obj.put("reason", reason);
        return obj.build();
    }

    ChainedLedger.Entry appendReservation(Reservation reservation) throws IOException {
        return ledger.append(reservationPayload(reservation, "RESERVATION"));
    }

    ChainedLedger.Entry appendReservationState(String eventId, ReservationState state, String reason) throws IOException {
        return ledger.append(
                new JsonMini.Obj()
                        .put("type", "RES_STATE")
                        .put("eventId", eventId)
                        .put("state", state.name())
                        .put("reason", reason)
                        .build());
    }

    private String reservationPayload(Reservation r, String type) {
        return new JsonMini.Obj()
                .put("type", type)
                .put("eventId", r.eventId())
                .put("operationId", r.operationId())
                .put("parentCanonical", r.parentCanonical())
                .put("owner", r.owner().toString())
                .put("individualId", r.individualId())
                .putLong("generation", r.generation())
                .put("typeId", r.typeId())
                .put("job", r.job().name())
                .put("actionKey", r.actionKey())
                .putLong("fromAction", r.fromAction())
                .putLong("toAction", r.toAction())
                .putLong("count", r.count())
                .put("evidenceDigest", r.evidenceDigest())
                .put("dayKey", r.dayKey())
                .put("state", r.state().name())
                .build();
    }

    Replay replay() {
        ChainedLedger.LoadResult loaded = ledger.verify();
        if (!loaded.ok()) {
            return new Replay(Map.of(), Map.of(), loaded.errorOrNull());
        }
        Map<String, Cursor> cursors = new HashMap<>();
        Map<String, Reservation> reservations = new HashMap<>();
        try {
            for (ChainedLedger.Entry entry : loaded.entries()) {
                String json = entry.payloadJson();
                String type = JsonMini.extractString(json, "type");
                if (type == null) {
                    throw new IllegalArgumentException("missing type");
                }
                switch (type) {
                    case "BASELINE_NO_GRANT" -> {
                        Cursor cursor = parseCursor(json, true);
                        cursors.put(cursor.individualId(), cursor);
                    }
                    case "NO_GRANT" -> {
                        Cursor cursor = parseCursor(json, true);
                        String reason = JsonMini.extractString(json, "reason");
                        if ("CAP_FULL".equals(reason)) {
                            cursors.put(cursor.individualId(), cursor);
                        } else {
                            Cursor previous = cursors.get(cursor.individualId());
                            if (previous != null) {
                                cursors.put(
                                        cursor.individualId(),
                                        new Cursor(
                                                previous.individualId(),
                                                previous.generation(),
                                                previous.owner(),
                                                previous.typeId(),
                                                previous.actionKey(),
                                                cursor.dayKey(),
                                                cursor.runEpoch(),
                                                previous.lastAction(),
                                                cursor.lastObservedAtMs()));
                            }
                        }
                    }
                    case "CURSOR" -> {
                        Cursor cursor = parseCursor(json, false);
                        cursors.put(cursor.individualId(), cursor);
                    }
                    case "RESERVATION" -> {
                        Reservation reservation = parseReservation(json);
                        reservations.put(reservation.eventId(), reservation);
                    }
                    case "RES_STATE" -> {
                        String eventId = JsonMini.extractString(json, "eventId");
                        String stateName = JsonMini.extractString(json, "state");
                        Reservation existing = eventId == null ? null : reservations.get(eventId);
                        if (existing == null || stateName == null) {
                            throw new IllegalArgumentException("RES_STATE without reservation");
                        }
                        reservations.put(
                                eventId,
                                new Reservation(
                                        existing.eventId(),
                                        existing.operationId(),
                                        existing.parentCanonical(),
                                        existing.owner(),
                                        existing.individualId(),
                                        existing.generation(),
                                        existing.typeId(),
                                        existing.job(),
                                        existing.actionKey(),
                                        existing.fromAction(),
                                        existing.toAction(),
                                        existing.count(),
                                        existing.evidenceDigest(),
                                        existing.dayKey(),
                                        ReservationState.valueOf(stateName)));
                    }
                    default -> throw new IllegalArgumentException("unknown journal entry type " + type);
                }
            }
        } catch (RuntimeException ex) {
            return new Replay(Map.of(), Map.of(), ex.getMessage());
        }
        return new Replay(Map.copyOf(cursors), Map.copyOf(reservations), null);
    }

    private Cursor parseCursor(String json, boolean toActionField) {
        String individual = require(JsonMini.extractString(json, "individualId"));
        Long generation = requireLong(JsonMini.extractLong(json, "generation"));
        UUID owner = UUID.fromString(require(JsonMini.extractString(json, "owner")));
        String typeId = require(JsonMini.extractString(json, "typeId"));
        String actionKey = require(JsonMini.extractString(json, "actionKey"));
        String dayKey = require(JsonMini.extractString(json, "dayKey"));
        String runEpoch = require(JsonMini.extractString(json, "runEpoch"));
        Long lastAction =
                requireLong(JsonMini.extractLong(json, toActionField ? "toAction" : "fromAction"));
        Long observed = JsonMini.extractLong(json, "lastObservedAt");
        return new Cursor(
                individual, generation, owner, typeId, actionKey, dayKey, runEpoch, lastAction, observed == null ? 0L : observed);
    }

    private Reservation parseReservation(String json) {
        return new Reservation(
                require(JsonMini.extractString(json, "eventId")),
                require(JsonMini.extractString(json, "operationId")),
                require(JsonMini.extractString(json, "parentCanonical")),
                UUID.fromString(require(JsonMini.extractString(json, "owner"))),
                require(JsonMini.extractString(json, "individualId")),
                requireLong(JsonMini.extractLong(json, "generation")),
                require(JsonMini.extractString(json, "typeId")),
                LifeSkillService.LifeJobKey.valueOf(require(JsonMini.extractString(json, "job"))),
                require(JsonMini.extractString(json, "actionKey")),
                requireLong(JsonMini.extractLong(json, "fromAction")),
                requireLong(JsonMini.extractLong(json, "toAction")),
                requireLong(JsonMini.extractLong(json, "count")).intValue(),
                require(JsonMini.extractString(json, "evidenceDigest")),
                require(JsonMini.extractString(json, "dayKey")),
                ReservationState.valueOf(require(JsonMini.extractString(json, "state"))));
    }

    private static String require(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("missing journal field");
        }
        return value;
    }

    private static Long requireLong(Long value) {
        if (value == null) {
            throw new IllegalArgumentException("missing journal numeric field");
        }
        return value;
    }

    static List<Reservation> reservationsOf(Map<String, Reservation> reservations, UUID owner) {
        ArrayList<Reservation> out = new ArrayList<>();
        for (Reservation reservation : reservations.values()) {
            if (reservation.owner().equals(owner)) {
                out.add(reservation);
            }
        }
        return out;
    }
}
