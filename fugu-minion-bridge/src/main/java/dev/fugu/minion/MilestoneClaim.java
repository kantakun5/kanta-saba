package dev.fugu.minion;

import java.util.Objects;
import java.util.UUID;

/** Local milestone claim cache record; Core (permanent key + delivery proof) remains the authority. */
final class MilestoneClaim {

    enum State {
        INTENT,
        ISSUED,
        DELIVERED_CONFIRMED,
        FAILED_DEFINITE,
        QUARANTINED;

        boolean nonTerminal() {
            return this == INTENT || this == ISSUED;
        }
    }

    final String claimId;
    final UUID owner;
    final int stage;
    final String rewardKey;
    String displayName;
    String typeId;
    String itemSha256;
    String payloadJson;
    State state = State.INTENT;
    String entitlementIdOrNull;
    String operationIdOrNull;
    long createdAt;
    long updatedAt;
    String lastErrorOrNull;
    ChainedRecordFile.Header header = ChainedRecordFile.genesis("");

    MilestoneClaim(String claimId, UUID owner, int stage, long now) {
        this.claimId = Objects.requireNonNull(claimId, "claimId");
        this.owner = Objects.requireNonNull(owner, "owner");
        if (stage < 1 || stage > 10) {
            throw new IllegalArgumentException("stage 1..10");
        }
        this.stage = stage;
        this.rewardKey = MilestoneSupport.rewardKey(owner, stage);
        this.createdAt = now;
        this.updatedAt = now;
    }

    String payloadJson() {
        JsonMini.Obj obj =
                new JsonMini.Obj()
                        .put("claimId", claimId)
                        .put("owner", owner.toString())
                        .putLong("stage", stage)
                        .put("rewardKey", rewardKey)
                        .put("displayName", displayName)
                        .put("typeId", typeId)
                        .put("itemSha256", itemSha256)
                        .put("payload", payloadJson)
                        .put("state", state.name())
                        .putLong("createdAt", createdAt)
                        .putLong("updatedAt", updatedAt);
        obj.put("entitlementId", entitlementIdOrNull);
        obj.put("operationId", operationIdOrNull);
        obj.put("lastError", lastErrorOrNull);
        return obj.build();
    }

    static MilestoneClaim fromPayload(String json, ChainedRecordFile.Header header) {
        String claimId = JsonMini.extractString(json, "claimId");
        String owner = JsonMini.extractString(json, "owner");
        Long stage = JsonMini.extractLong(json, "stage");
        Long createdAt = JsonMini.extractLong(json, "createdAt");
        Long updatedAt = JsonMini.extractLong(json, "updatedAt");
        String stateName = JsonMini.extractString(json, "state");
        String payload = JsonMini.extractString(json, "payload");
        if (claimId == null
                || owner == null
                || stage == null
                || createdAt == null
                || updatedAt == null
                || stateName == null) {
            throw new IllegalArgumentException("claim payload missing fields");
        }
        MilestoneClaim claim = new MilestoneClaim(claimId, UUID.fromString(owner), stage.intValue(), createdAt);
        claim.displayName = JsonMini.extractString(json, "displayName");
        claim.typeId = JsonMini.extractString(json, "typeId");
        claim.itemSha256 = JsonMini.extractString(json, "itemSha256");
        claim.payloadJson = payload;
        claim.state = State.valueOf(stateName);
        claim.updatedAt = updatedAt;
        claim.entitlementIdOrNull = JsonMini.extractString(json, "entitlementId");
        claim.operationIdOrNull = JsonMini.extractString(json, "operationId");
        claim.lastErrorOrNull = JsonMini.extractString(json, "lastError");
        claim.header = header;
        return claim;
    }
}
