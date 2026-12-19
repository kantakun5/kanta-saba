package dev.fugu.minion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Restore-generation coordination (B-302 R8-B/R9-B): the shared {@code restore-generation.json}
 * manifest, the external anchor, and every tracked local ledger must agree before any new
 * irreversible operation. A stale same-generation prefix (local head behind the anchor's confirmed
 * high-water mark), equal-length-different-content heads, unresolved anchor PENDING entries, chain
 * corruption or generation mismatches all block new operations while existing rights stay intact.
 * Core/Life generation comparison is limited to what L0/L2 expose (no public read API exists for the
 * Core restore-ledger generation — see the L1 report); local manifest + anchor + ledger agreement
 * is enforced here.
 */
final class RestoreCoordinator {

    static final String ROUTE_UPGRADE = "upgrade";
    static final String ROUTE_MILESTONE_ISSUE = "milestone-issue";
    static final String ROUTE_MILESTONE_DELIVER = "milestone-deliver";
    static final String ROUTE_XP_GRANT = "xp-grant";
    static final String ROUTE_XP_NOGRANT = "xp-nogrant";

    /** Gate consumed by the overhaul services before any new irreversible step. */
    interface Gate {
        Optional<String> blockReason(String route);

        boolean anchorPending(String opId, String route, String digest, String storesCsv);

        boolean anchorConfirmed(
                String opId, String route, String digest, String store, long storeSeq, String storeHash);
    }

    private final Path bridgeDir;
    private final Path anchorFile;
    private final Map<String, ChainedLedger> trackedStores = new ConcurrentHashMap<>();

    private String generationId;
    private boolean manifestOk;
    private RestoreAnchor anchor;

    RestoreCoordinator(Path bridgeDir, Path anchorFile) {
        this.bridgeDir = bridgeDir;
        this.anchorFile = anchorFile;
    }

    synchronized void init() {
        Path manifest = bridgeDir.resolve("restore-generation.json");
        String loaded = null;
        boolean ok = true;
        try {
            Files.createDirectories(bridgeDir);
            if (Files.isRegularFile(manifest)) {
                String text = Files.readString(manifest, StandardCharsets.UTF_8);
                loaded = JsonMini.extractString(text, "generationId");
                if (loaded == null || loaded.isBlank()) {
                    ok = false;
                }
            } else {
                loaded = UUID.randomUUID().toString();
                String content =
                        new JsonMini.Obj()
                                .put("generationId", loaded)
                                .put("format", "b302-restore-generation-v1")
                                .putLong("createdAt", System.currentTimeMillis())
                                .build();
                DurableFiles.writeAtomic(manifest, content);
            }
        } catch (IOException | RuntimeException ex) {
            ok = false;
        }
        generationId = loaded;
        manifestOk = ok && loaded != null && !loaded.isBlank();
        if (manifestOk) {
            anchor = new RestoreAnchor(anchorFile, generationId);
        }
    }

    synchronized String generationId() {
        return generationId;
    }

    synchronized boolean manifestOk() {
        return manifestOk;
    }

    synchronized RestoreAnchor anchor() {
        return anchor;
    }

    void registerStore(String name, ChainedLedger ledger) {
        if (name != null && ledger != null) {
            trackedStores.put(name, ledger);
        }
    }

    Gate gate() {
        return new Gate() {
            @Override
            public Optional<String> blockReason(String route) {
                return RestoreCoordinator.this.blockReason(route);
            }

            @Override
            public boolean anchorPending(String opId, String route, String digest, String storesCsv) {
                RestoreAnchor current = anchor();
                return current != null && current.appendPending(opId, route, digest, storesCsv);
            }

            @Override
            public boolean anchorConfirmed(
                    String opId, String route, String digest, String store, long storeSeq, String storeHash) {
                RestoreAnchor current = anchor();
                return current != null
                        && current.appendConfirmed(opId, route, digest, store, storeSeq, storeHash);
            }
        };
    }

    /** Full check including unresolved PENDING entries for {@code route} (null = any route). */
    synchronized Optional<String> blockReason(String route) {
        return check(route, true);
    }

    /** Chain/manifest/stale-prefix health only (for panel display; PENDING entries do not hide here). */
    synchronized Optional<String> healthReason() {
        return check(null, false);
    }

    private Optional<String> check(String route, boolean includePending) {
        if (!manifestOk || generationId == null) {
            return Optional.of("復元世代マニフェストが不正なため新規処理を停止しています");
        }
        if (anchor == null) {
            return Optional.of("外部アンカーが利用できません");
        }
        RestoreAnchor.Snapshot snapshot = anchor.snapshot();
        if (!snapshot.ok()) {
            return Optional.of("外部アンカーの連鎖が不正なため新規処理を停止しています");
        }
        for (Map.Entry<String, ChainedLedger> store : trackedStores.entrySet()) {
            ChainedLedger ledger = store.getValue();
            if (!generationId.equals(ledger.restoreGenerationId())) {
                return Optional.of("台帳 " + store.getKey() + " の復元世代が一致しません");
            }
            ChainedLedger.LoadResult loaded = ledger.verify();
            if (!loaded.ok()) {
                return Optional.of("台帳 " + store.getKey() + " の連鎖が不正です");
            }
            RestoreAnchor.Head head = snapshot.storeHeads().get(store.getKey());
            if (head != null) {
                if (loaded.headSeq() < head.seq()) {
                    return Optional.of("台帳 " + store.getKey() + " が古い接頭辞です（巻戻し検出）");
                }
                if (loaded.headSeq() == head.seq() && !loaded.headHash().equals(head.hash())) {
                    return Optional.of("台帳 " + store.getKey() + " の内容がアンカーと一致しません");
                }
            }
        }
        if (includePending) {
            RestoreAnchor.Pending pending = snapshot.unresolvedForRoute(route);
            if (pending != null) {
                return Optional.of("未確定の操作があります（" + pending.opId() + "）。照合が完了するまで新規処理を停止しています");
            }
        }
        return Optional.empty();
    }
}
