package dev.fugu.minion;

import java.util.Objects;
import java.util.UUID;

/** Durable upgrade intent (B-302 §3.1.3): one fixed charge+apply operation bound to one individual minion. */
final class UpgradeIntent {

    enum State {
        PREPARED,
        CHARGING,
        COMMITTED,
        APPLIED_PENDING_VERIFY,
        APPLIED_VERIFIED,
        FAILED_PRECHECK,
        FAILED_DEFINITE,
        APPLIED_UNVERIFIED_RECEIPT,
        CHARGED_HELD_AUTH,
        QUARANTINED_MISMATCH,
        QUARANTINED_CORRUPT,
        STOP_UNRESOLVED;

        boolean active() {
            return switch (this) {
                case PREPARED,
                        CHARGING,
                        COMMITTED,
                        APPLIED_PENDING_VERIFY,
                        APPLIED_UNVERIFIED_RECEIPT,
                        CHARGED_HELD_AUTH,
                        STOP_UNRESOLVED ->
                        true;
                default -> false;
            };
        }
    }

    final String intentId;
    final UUID playerUUID;
    /** Rebound only by the CHARGED_HELD_AUTH resume path after full reauthorization. */
    long companionSessionGeneration;
    final long individualId;
    final long generation;
    final String locKey;
    final int locationId;
    final String typeId;
    final int fromLevel;
    final int toLevel;
    final long moneyMinor;
    final String currencyId;
    final int scale;
    final long requiredActions;
    final long observedActions;
    final long createdAt;
    State state;
    long updatedAt;
    int attemptCount;
    String lastErrorOrNull;
    String operationIdOrNull;
    String applyEvidenceHashOrNull;
    ChainedRecordFile.Header header = ChainedRecordFile.genesis("");

    UpgradeIntent(
            String intentId,
            UUID playerUUID,
            long companionSessionGeneration,
            long individualId,
            long generation,
            String locKey,
            int locationId,
            String typeId,
            int fromLevel,
            int toLevel,
            long moneyMinor,
            String currencyId,
            int scale,
            long requiredActions,
            long observedActions,
            long createdAt) {
        this.intentId = Objects.requireNonNull(intentId, "intentId");
        this.playerUUID = Objects.requireNonNull(playerUUID, "playerUUID");
        this.companionSessionGeneration = companionSessionGeneration;
        this.individualId = individualId;
        this.generation = generation;
        this.locKey = Objects.requireNonNull(locKey, "locKey");
        this.locationId = locationId;
        this.typeId = Objects.requireNonNull(typeId, "typeId");
        this.fromLevel = fromLevel;
        this.toLevel = toLevel;
        this.moneyMinor = moneyMinor;
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        this.scale = scale;
        this.requiredActions = requiredActions;
        this.observedActions = observedActions;
        this.createdAt = createdAt;
        this.state = State.PREPARED;
        this.updatedAt = createdAt;
    }

    String idempotencyKey() {
        return "minion-upgrade-" + intentId;
    }

    String payloadJson() {
        JsonMini.Obj obj =
                new JsonMini.Obj()
                        .put("intentId", intentId)
                        .put("key", idempotencyKey())
                        .put("playerUUID", playerUUID.toString())
                        .putLong("companionSessionGeneration", companionSessionGeneration)
                        .putLong("individualId", individualId)
                        .putLong("generation", generation)
                        .put("loc", locKey)
                        .putLong("locationId", locationId)
                        .put("typeId", typeId)
                        .putLong("fromLevel", fromLevel)
                        .putLong("toLevel", toLevel)
                        .putLong("moneyMinor", moneyMinor)
                        .put("currencyId", currencyId)
                        .putLong("scale", scale)
                        .putLong("requiredActions", requiredActions)
                        .putLong("observedActions", observedActions)
                        .put("state", state.name())
                        .putLong("createdAt", createdAt)
                        .putLong("updatedAt", updatedAt)
                        .putLong("attemptCount", attemptCount);
        if (lastErrorOrNull == null) {
            obj.putNull("lastError");
        } else {
            obj.put("lastError", lastErrorOrNull);
        }
        if (operationIdOrNull == null) {
            obj.putNull("operationId");
        } else {
            obj.put("operationId", operationIdOrNull);
        }
        if (applyEvidenceHashOrNull == null) {
            obj.putNull("applyEvidenceHash");
        } else {
            obj.put("applyEvidenceHash", applyEvidenceHashOrNull);
        }
        return obj.build();
    }

    static UpgradeIntent fromPayload(String json, ChainedRecordFile.Header header) {
        String intentId = JsonMini.extractString(json, "intentId");
        String player = JsonMini.extractString(json, "playerUUID");
        String loc = JsonMini.extractString(json, "loc");
        String typeId = JsonMini.extractString(json, "typeId");
        String currencyId = JsonMini.extractString(json, "currencyId");
        String stateName = JsonMini.extractString(json, "state");
        Long sessionGen = JsonMini.extractLong(json, "companionSessionGeneration");
        Long individualId = JsonMini.extractLong(json, "individualId");
        Long generation = JsonMini.extractLong(json, "generation");
        Long locationId = JsonMini.extractLong(json, "locationId");
        Long fromLevel = JsonMini.extractLong(json, "fromLevel");
        Long toLevel = JsonMini.extractLong(json, "toLevel");
        Long moneyMinor = JsonMini.extractLong(json, "moneyMinor");
        Long scale = JsonMini.extractLong(json, "scale");
        Long required = JsonMini.extractLong(json, "requiredActions");
        Long observed = JsonMini.extractLong(json, "observedActions");
        Long createdAt = JsonMini.extractLong(json, "createdAt");
        Long updatedAt = JsonMini.extractLong(json, "updatedAt");
        Long attempts = JsonMini.extractLong(json, "attemptCount");
        if (intentId == null
                || player == null
                || loc == null
                || typeId == null
                || currencyId == null
                || stateName == null
                || sessionGen == null
                || individualId == null
                || generation == null
                || locationId == null
                || fromLevel == null
                || toLevel == null
                || moneyMinor == null
                || scale == null
                || required == null
                || observed == null
                || createdAt == null
                || updatedAt == null
                || attempts == null) {
            throw new IllegalArgumentException("intent payload missing fields");
        }
        UpgradeIntent intent =
                new UpgradeIntent(
                        intentId,
                        UUID.fromString(player),
                        sessionGen,
                        individualId,
                        generation,
                        loc,
                        locationId.intValue(),
                        typeId,
                        fromLevel.intValue(),
                        toLevel.intValue(),
                        moneyMinor,
                        currencyId,
                        scale.intValue(),
                        required,
                        observed,
                        createdAt);
        intent.state = State.valueOf(stateName);
        intent.updatedAt = updatedAt;
        intent.attemptCount = attempts.intValue();
        intent.lastErrorOrNull = JsonMini.extractString(json, "lastError");
        intent.operationIdOrNull = JsonMini.extractString(json, "operationId");
        intent.applyEvidenceHashOrNull = JsonMini.extractString(json, "applyEvidenceHash");
        intent.header = header;
        return intent;
    }
}
