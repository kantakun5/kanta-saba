package dev.fugu.minion;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * External (restore-outside) two-phase anchor (B-302 R8-B/R9-B/R10). Irreversible operations append
 * a durable {@code PENDING} record <em>before</em> they run and a {@code CONFIRMED} record only after
 * every authoritative store for the route has been reconciled for the same operation. An unresolved
 * PENDING, a broken chain, or a local ledger head behind the anchor's confirmed high-water mark
 * blocks new operations (fail-closed); existing rights are preserved untouched.
 */
final class RestoreAnchor {

    record Pending(String opId, String route, String digest) {}

    record Head(long seq, String hash) {}

    record Snapshot(Map<String, Pending> unresolvedByKey, Map<String, Head> storeHeads, String errorOrNull) {
        boolean ok() {
            return errorOrNull == null;
        }

        Pending unresolvedForRoute(String route) {
            for (Pending pending : unresolvedByKey.values()) {
                if (route == null || route.equals(pending.route())) {
                    return pending;
                }
            }
            return null;
        }
    }

    private final ChainedLedger ledger;

    RestoreAnchor(Path file, String restoreGenerationId) {
        this.ledger = new ChainedLedger(file, restoreGenerationId);
    }

    ChainedLedger ledger() {
        return ledger;
    }

    synchronized boolean appendPending(String opId, String route, String digest, String storesCsv) {
        String payload =
                new JsonMini.Obj()
                        .put("type", "PENDING")
                        .put("opId", opId)
                        .put("route", route)
                        .put("digest", digest)
                        .put("stores", storesCsv)
                        .putLong("at", System.currentTimeMillis())
                        .build();
        return tryAppend(payload);
    }

    synchronized boolean appendConfirmed(
            String opId,
            String route,
            String digest,
            String store,
            long storeSeq,
            String storeHash,
            String detailOrNull) {
        JsonMini.Obj obj =
                new JsonMini.Obj()
                        .put("type", "CONFIRMED")
                        .put("opId", opId)
                        .put("route", route)
                        .put("digest", digest)
                        .putLong("at", System.currentTimeMillis());
        obj.put("detail", detailOrNull);
        if (store != null) {
            obj.put("store", store).putLong("storeSeq", storeSeq).put("storeHash", storeHash);
        }
        return tryAppend(obj.build());
    }

    private boolean tryAppend(String payload) {
        try {
            ledger.append(payload);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    synchronized Snapshot snapshot() {
        ChainedLedger.LoadResult loaded = ledger.verify();
        if (!loaded.ok()) {
            return new Snapshot(Map.of(), Map.of(), loaded.errorOrNull());
        }
        Map<String, Pending> pending = new LinkedHashMap<>();
        Map<String, Head> heads = new LinkedHashMap<>();
        for (ChainedLedger.Entry entry : loaded.entries()) {
            String json = entry.payloadJson();
            String type = JsonMini.extractString(json, "type");
            String opId = JsonMini.extractString(json, "opId");
            String route = JsonMini.extractString(json, "route");
            String digest = JsonMini.extractString(json, "digest");
            if (opId == null || route == null || digest == null) {
                return new Snapshot(Map.of(), Map.of(), "malformed anchor entry at seq " + entry.seq());
            }
            String key = route + "|" + opId;
            if ("PENDING".equals(type)) {
                Pending prior = pending.get(key);
                if (prior != null && !prior.digest().equals(digest)) {
                    return new Snapshot(
                            Map.of(), Map.of(), "anchor PENDING digest mismatch at seq " + entry.seq());
                }
                pending.put(key, new Pending(opId, route, digest));
            } else if ("CONFIRMED".equals(type)) {
                Pending prior = pending.remove(key);
                if (prior != null && !prior.digest().equals(digest)) {
                    return new Snapshot(
                            Map.of(), Map.of(), "anchor CONFIRMED digest mismatch at seq " + entry.seq());
                }
                String store = JsonMini.extractString(json, "store");
                Long storeSeq = JsonMini.extractLong(json, "storeSeq");
                String storeHash = JsonMini.extractString(json, "storeHash");
                if (store != null && storeSeq != null && storeHash != null) {
                    heads.put(store, new Head(storeSeq, storeHash));
                }
            } else {
                return new Snapshot(Map.of(), Map.of(), "unknown anchor entry type at seq " + entry.seq());
            }
        }
        return new Snapshot(Map.copyOf(pending), Map.copyOf(heads), null);
    }
}
