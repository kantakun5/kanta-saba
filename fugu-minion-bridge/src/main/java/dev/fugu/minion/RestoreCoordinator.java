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
 * External generations are also mandatory (patrol D P1-2): the Core restore-ledger baseline
 * (L0), the Life store generation tuple (L2) and the Ax backup generation + live DB probe must all
 * be observed, pinned and monotone-consistent. Unknown/unavailable/stale/mismatched generations
 * block every new operation — never treated as matching.
 *
 * <p>Detection scope note: {@code placement-generations.jsonl} and {@code generation-pins.json}
 * heads are chain-verified locally but intentionally NOT anchor-CONFIRMED (generation bumps are
 * high-frequency). Rollback of those files is detected via manifest/generation-id mismatch,
 * intent/claim record chains and anchor pending/high-water checks on the tracked ledgers.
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

        /** Like {@link #blockReason(String)} but ignores the caller's own unresolved PENDING entry. */
        Optional<String> blockReasonExcluding(String route, String excludeOpId);

        boolean anchorPending(String opId, String route, String digest, String storesCsv);

        boolean anchorConfirmed(
                String opId,
                String route,
                String digest,
                String store,
                long storeSeq,
                String storeHash,
                String detailOrNull);

        RestoreAnchor.Snapshot snapshot();
    }

    /** External generation probes (wired by the plugin; null = unwired = everything blocked). */
    interface ExternalProbes {
        record CoreSnap(boolean ok, long generation, long minOps, String checkpointOrNull) {}

        record LifeSnap(boolean ok, long maxSeq, long watermarkMs, long parents) {}

        CoreSnap core();

        LifeSnap life();

        boolean axProbeAvailable();
    }

    private record ExternalSnapshot(
            ExternalProbes.CoreSnap core,
            ExternalProbes.LifeSnap life,
            boolean axOk,
            long atMs) {}

    private record Pins(
            Long coreGen,
            Long coreMinOps,
            String coreCheckpoint,
            Long lifeSeq,
            Long lifeWatermarkMs,
            Long lifeParents,
            String axBackupId) {
        static Pins empty() {
            return new Pins(null, null, null, null, null, null, null);
        }
    }

    private static final long EXTERNAL_FRESH_MS = 15L * 60L * 1000L;

    private final Path bridgeDir;
    private final Path anchorFile;
    private final ExternalProbes probes;
    private final Map<String, ChainedLedger> trackedStores = new ConcurrentHashMap<>();
    private final Map<String, Path> trackedRecordDirs = new ConcurrentHashMap<>();

    private String generationId;
    private boolean manifestOk;
    private RestoreAnchor anchor;
    private volatile String manifestAxBackupId;
    private volatile ExternalSnapshot lastExternal;
    private volatile Pins pins = Pins.empty();
    private volatile boolean pinsBroken;
    private ChainedRecordFile.Header pinsHeader = ChainedRecordFile.genesis("");

    RestoreCoordinator(Path bridgeDir, Path anchorFile) {
        this(bridgeDir, anchorFile, null);
    }

    RestoreCoordinator(Path bridgeDir, Path anchorFile, ExternalProbes probes) {
        this.bridgeDir = bridgeDir;
        this.anchorFile = anchorFile;
        this.probes = probes;
    }

    synchronized void init() {
        Path manifest = bridgeDir.resolve("restore-generation.json");
        String loaded = null;
        String axBackup = null;
        boolean ok = true;
        try {
            Files.createDirectories(bridgeDir);
            if (Files.isRegularFile(manifest)) {
                String text = Files.readString(manifest, StandardCharsets.UTF_8);
                loaded = JsonMini.extractString(text, "generationId");
                axBackup = JsonMini.extractString(text, "axBackupGenerationId");
                if (loaded == null || loaded.isBlank()) {
                    ok = false;
                }
            } else {
                loaded = UUID.randomUUID().toString();
                axBackup = "bootstrap-" + loaded;
                String content =
                        new JsonMini.Obj()
                                .put("generationId", loaded)
                                .put("axBackupGenerationId", axBackup)
                                .put("format", "b302-restore-generation-v1")
                                .putLong("createdAt", System.currentTimeMillis())
                                .build();
                DurableFiles.writeAtomic(manifest, content);
            }
        } catch (IOException | RuntimeException ex) {
            ok = false;
        }
        generationId = loaded;
        manifestAxBackupId = axBackup;
        manifestOk = ok && loaded != null && !loaded.isBlank();
        if (manifestOk) {
            anchor = new RestoreAnchor(anchorFile, generationId);
            loadPins();
        }
    }

    private void loadPins() {
        Path file = bridgeDir.resolve("generation-pins.json");
        pinsHeader = ChainedRecordFile.genesis(generationId);
        pins = Pins.empty();
        pinsBroken = false;
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            ChainedRecordFile.Parsed parsed = ChainedRecordFile.read(file, generationId);
            pinsHeader = parsed.header();
            String json = parsed.payloadJson();
            pins =
                    normalizePins(
                            new Pins(
                                    JsonMini.extractLong(json, "coreGen"),
                                    JsonMini.extractLong(json, "coreMinOps"),
                                    JsonMini.extractString(json, "coreCheckpoint"),
                                    JsonMini.extractLong(json, "lifeSeq"),
                                    JsonMini.extractLong(json, "lifeWatermarkMs"),
                                    JsonMini.extractLong(json, "lifeParents"),
                                    JsonMini.extractString(json, "axBackupId")));
        } catch (IOException | RuntimeException ex) {
            pinsBroken = true;
        }
    }

    private void persistPins(Pins next) {
        String payload =
                new JsonMini.Obj()
                        .putLong("coreGen", next.coreGen() == null ? -1L : next.coreGen())
                        .putLong("coreMinOps", next.coreMinOps() == null ? -1L : next.coreMinOps())
                        .put("coreCheckpoint", next.coreCheckpoint())
                        .putLong("lifeSeq", next.lifeSeq() == null ? -1L : next.lifeSeq())
                        .putLong("lifeWatermarkMs", next.lifeWatermarkMs() == null ? -1L : next.lifeWatermarkMs())
                        .putLong("lifeParents", next.lifeParents() == null ? -1L : next.lifeParents())
                        .put("axBackupId", next.axBackupId())
                        .build();
        // -1 sentinels decode back to null below via normalizePins.
        try {
            pinsHeader =
                    ChainedRecordFile.write(
                            bridgeDir.resolve("generation-pins.json"), generationId, pinsHeader, payload);
            pins = normalizePins(next);
        } catch (IOException ex) {
            pinsBroken = true;
        }
    }

    private static Pins normalizePins(Pins p) {
        return new Pins(
                p.coreGen() == null || p.coreGen() < 0L ? null : p.coreGen(),
                p.coreMinOps() == null || p.coreMinOps() < 0L ? null : p.coreMinOps(),
                p.coreCheckpoint(),
                p.lifeSeq() == null || p.lifeSeq() < 0L ? null : p.lifeSeq(),
                p.lifeWatermarkMs() == null || p.lifeWatermarkMs() < 0L ? null : p.lifeWatermarkMs(),
                p.lifeParents() == null || p.lifeParents() < 0L ? null : p.lifeParents(),
                p.axBackupId());
    }

    /**
     * Refreshes external generation probes and pins (call off the main thread from the probe cycle).
     * First observation pins each generation; pinned values are monotone (Core minOps, Life tuple).
     */
    synchronized void refreshExternalGenerations() {
        if (probes == null || !manifestOk) {
            return;
        }
        ExternalProbes.CoreSnap core;
        ExternalProbes.LifeSnap life;
        boolean axOk;
        try {
            core = probes.core();
            life = probes.life();
            axOk = probes.axProbeAvailable();
        } catch (RuntimeException ex) {
            return;
        }
        lastExternal =
                new ExternalSnapshot(
                        core == null ? new ExternalProbes.CoreSnap(false, 0L, 0L, null) : core,
                        life == null ? new ExternalProbes.LifeSnap(false, 0L, 0L, 0L) : life,
                        axOk,
                        System.currentTimeMillis());
        Pins current = pins;
        Pins next =
                new Pins(
                        current.coreGen() != null
                                ? current.coreGen()
                                : (core != null && core.ok() ? core.generation() : null),
                        Math.max(
                                current.coreMinOps() == null ? -1L : current.coreMinOps(),
                                core != null && core.ok() ? core.minOps() : -1L),
                        current.coreCheckpoint() != null
                                ? current.coreCheckpoint()
                                : (core != null ? core.checkpointOrNull() : null),
                        Math.max(
                                current.lifeSeq() == null ? -1L : current.lifeSeq(),
                                life != null && life.ok() ? life.maxSeq() : -1L),
                        Math.max(
                                current.lifeWatermarkMs() == null ? -1L : current.lifeWatermarkMs(),
                                life != null && life.ok() ? life.watermarkMs() : -1L),
                        Math.max(
                                current.lifeParents() == null ? -1L : current.lifeParents(),
                                life != null && life.ok() ? life.parents() : -1L),
                        current.axBackupId() != null ? current.axBackupId() : manifestAxBackupId);
        next = normalizePins(next);
        if (!next.equals(current)) {
            persistPins(next);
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

    /** Registers a directory of per-record chained files (upgrade intents / milestone claims) for chain checks. */
    void registerRecordDir(String name, Path dir) {
        if (name != null && dir != null) {
            trackedRecordDirs.put(name, dir);
        }
    }

    Gate gate() {
        return new Gate() {
            @Override
            public Optional<String> blockReason(String route) {
                return RestoreCoordinator.this.blockReason(route);
            }

            @Override
            public Optional<String> blockReasonExcluding(String route, String excludeOpId) {
                return RestoreCoordinator.this.blockReasonExcluding(route, excludeOpId);
            }

            @Override
            public boolean anchorPending(String opId, String route, String digest, String storesCsv) {
                RestoreAnchor current = anchor();
                return current != null && current.appendPending(opId, route, digest, storesCsv);
            }

            @Override
            public boolean anchorConfirmed(
                    String opId,
                    String route,
                    String digest,
                    String store,
                    long storeSeq,
                    String storeHash,
                    String detailOrNull) {
                RestoreAnchor current = anchor();
                return current != null
                        && current.appendConfirmed(
                                opId, route, digest, store, storeSeq, storeHash, detailOrNull);
            }

            @Override
            public RestoreAnchor.Snapshot snapshot() {
                RestoreAnchor current = anchor();
                return current == null
                        ? new RestoreAnchor.Snapshot(Map.of(), Map.of(), "anchor unavailable")
                        : current.snapshot();
            }
        };
    }

    /** Full check including unresolved PENDING entries for {@code route} (null = any route). */
    synchronized Optional<String> blockReason(String route) {
        return check(route, true, null);
    }

    synchronized Optional<String> blockReasonExcluding(String route, String excludeOpId) {
        return check(route, true, excludeOpId);
    }

    /** Chain/manifest/stale-prefix health only (for panel display; PENDING entries do not hide here). */
    synchronized Optional<String> healthReason() {
        return check(null, false, null);
    }

    private Optional<String> check(String route, boolean includePending, String excludeOpId) {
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
        for (Map.Entry<String, Path> dir : trackedRecordDirs.entrySet()) {
            String corrupt = firstCorruptRecord(dir.getKey(), dir.getValue());
            if (corrupt != null) {
                return Optional.of("記録ディレクトリ " + dir.getKey() + " の連鎖が不正です（" + corrupt + "）");
            }
        }
        String external = externalBlockReason();
        if (external != null) {
            return Optional.of(external);
        }
        if (includePending) {
            for (RestoreAnchor.Pending pending : snapshot.unresolvedByKey().values()) {
                if (route != null && !route.equals(pending.route())) {
                    continue;
                }
                if (excludeOpId != null && excludeOpId.equals(pending.opId())) {
                    continue;
                }
                return Optional.of("未確定の操作があります（" + pending.opId() + "）。照合が完了するまで新規処理を停止しています");
            }
        }
        return Optional.empty();
    }

    /** External generations are mandatory: unknown/unavailable/stale/regressed generations block. */
    private String externalBlockReason() {
        if (pinsBroken) {
            return "世代ピン記録が不正なため新規処理を停止しています";
        }
        if (probes == null) {
            return "外部世代照会が未配線のため新規処理を停止しています";
        }
        ExternalSnapshot snap = lastExternal;
        if (snap == null || System.currentTimeMillis() - snap.atMs() > EXTERNAL_FRESH_MS) {
            return "外部世代が未確認のため新規処理を停止しています";
        }
        Pins pin = pins;
        ExternalProbes.CoreSnap core = snap.core();
        if (core == null || !core.ok()) {
            return "Core復元世代が未確認のため新規処理を停止しています";
        }
        if (pin.coreGen() != null && core.generation() != pin.coreGen().longValue()) {
            return "Core復元世代が一致しません";
        }
        if (pin.coreMinOps() != null && core.minOps() < pin.coreMinOps().longValue()) {
            return "Core台帳の最小件数が巻き戻されています";
        }
        if (pin.coreCheckpoint() != null
                && core.checkpointOrNull() != null
                && !pin.coreCheckpoint().equals(core.checkpointOrNull())) {
            return "Core復元チェックポイントが一致しません";
        }
        ExternalProbes.LifeSnap life = snap.life();
        if (life == null || !life.ok()) {
            return "Life世代が未確認のため新規処理を停止しています";
        }
        if ((pin.lifeSeq() != null && life.maxSeq() < pin.lifeSeq().longValue())
                || (pin.lifeWatermarkMs() != null && life.watermarkMs() < pin.lifeWatermarkMs().longValue())
                || (pin.lifeParents() != null && life.parents() < pin.lifeParents().longValue())) {
            return "Life世代が巻き戻されています";
        }
        if (!snap.axOk()) {
            return "Ax DBプローブが未確認のため新規処理を停止しています";
        }
        String axId = manifestAxBackupId;
        if (axId == null || axId.isBlank()) {
            return "Axバックアップ世代が未確認のため新規処理を停止しています";
        }
        if (pin.axBackupId() != null && !pin.axBackupId().equals(axId)) {
            return "Axバックアップ世代が一致しません";
        }
        return null;
    }

    private String firstCorruptRecord(String name, Path dir) {
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (var stream = Files.list(dir)) {
            for (Path file : stream.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList()) {
                try {
                    ChainedRecordFile.read(file, generationId);
                } catch (IOException | RuntimeException ex) {
                    return file.getFileName().toString();
                }
            }
        } catch (IOException ex) {
            return name + ": " + ex.getMessage();
        }
        return null;
    }
}
