package dev.fugu.blocks.plugin;

import dev.fugu.blocks.anchor.GatewayDiskFileProbe;
import dev.fugu.blocks.client.GatewayTextureClient;
import dev.fugu.blocks.client.WorkerLoopbackClient;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.model.GatewayDiskProbeEvidence;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.order.DraftLifecycleService;
import dev.fugu.contracts.blocks.BlockArchetypeCatalog;
import dev.fugu.contracts.blocks.BlockFace6;
import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.imageio.ImageIO;

/**
 * {@link DbStudioActionPort.GenerationDispatchPort} over the loopback Worker
 * and Gateway clients (B-233b design 5.1): the durable
 * {@code SUBMITTED}/{@code CANCELLED} state is already committed by the
 * caller before any HTTP call. On a succeeded result this port verifies the
 * PNG hash, durably records the {@code draft_assets} PUT PRE row
 * ({@code put_phase='SUBMITTED'}, {@code status='RESERVED'}) before the
 * Gateway PUT, and only after an HTTP 2xx <em>and</em> a verified real-disk
 * observation ({@link GatewayDiskFileProbe#draftFile}: SHA-256, bytes and
 * meta triple) transitions that row to {@code FINISHED}/{@code STORED}. An
 * absent/unreadable/mismatched disk file, a missing {@code gatewayDataRoot}
 * (legacy 7-arg constructor), or a failed/timed-out PUT after the PRE row
 * isolates the asset as {@code UNKNOWN}/{@code UNKNOWN} and fails the
 * generation — HTTP 2xx alone never marks {@code STORED}. It then selects
 * the host archetype from the PNG top-face mean colour, enriches
 * {@code physics_json} with the host/base keys and applies the generation
 * result under the processing-gen CAS. The base PNG for a
 * later region edit is kept in a bounded in-memory cache (the Gateway client
 * contract is PUT/HEAD-only); a cache miss refuses the edit instead of
 * guessing a base image.
 */
public final class WorkerGenerationDispatchPort implements DbStudioActionPort.GenerationDispatchPort {

    private static final int MAX_CACHED_BASES = 32;
    private static final long DRAFT_ASSET_TTL_SEC = 86_400L;

    private final WorkerLoopbackClient worker;
    private final GatewayTextureClient gateway;
    private final Supplier<BlocksDatabase> databaseSupplier;
    private final DraftLifecycleService draftService;
    private final String playerKeySecret;
    private final LongSupplier nowEpochMs;
    private final java.util.function.Consumer<String> log;
    /** Gateway {@code --blocks-root}; null (legacy 7-arg ctor) fails the post-PUT disk probe closed. */
    private final java.nio.file.Path gatewayDataRoot;
    /**
     * Single-writer lane onto which every SQLite completion write
     * ({@code recordDraftPutSubmitted} / {@code markDraftPutUnknown} /
     * {@code failSubmitted} / {@code applyResult}) is dispatched, so no
     * completion-path write ever runs on an HTTP callback thread (N-8).
     * The legacy constructors delegate completion processing inline
     * ({@code Runnable::run}) for backwards compatibility.
     */
    private final Executor writerExecutor;
    private final Map<String, String> basePngBase64ByDraft = new ConcurrentHashMap<>();

    public WorkerGenerationDispatchPort(
            WorkerLoopbackClient worker, GatewayTextureClient gateway,
            Supplier<BlocksDatabase> databaseSupplier, DraftLifecycleService draftService,
            String playerKeySecret, LongSupplier nowEpochMs,
            java.util.function.Consumer<String> log) {
        this(worker, gateway, databaseSupplier, draftService, playerKeySecret, nowEpochMs, log, null,
                Runnable::run);
    }

    public WorkerGenerationDispatchPort(
            WorkerLoopbackClient worker, GatewayTextureClient gateway,
            Supplier<BlocksDatabase> databaseSupplier, DraftLifecycleService draftService,
            String playerKeySecret, LongSupplier nowEpochMs,
            java.util.function.Consumer<String> log,
            java.nio.file.Path gatewayDataRoot) {
        this(worker, gateway, databaseSupplier, draftService, playerKeySecret, nowEpochMs, log,
                gatewayDataRoot, Runnable::run);
    }

    /** Writer-lane constructor (N-8): completion writes are dispatched onto {@code writerExecutor}. */
    public WorkerGenerationDispatchPort(
            WorkerLoopbackClient worker, GatewayTextureClient gateway,
            Supplier<BlocksDatabase> databaseSupplier, DraftLifecycleService draftService,
            String playerKeySecret, LongSupplier nowEpochMs,
            java.util.function.Consumer<String> log,
            java.nio.file.Path gatewayDataRoot, Executor writerExecutor) {
        this.worker = Objects.requireNonNull(worker, "worker");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.databaseSupplier = Objects.requireNonNull(databaseSupplier, "databaseSupplier");
        this.draftService = Objects.requireNonNull(draftService, "draftService");
        this.playerKeySecret = Objects.requireNonNull(playerKeySecret, "playerKeySecret");
        this.nowEpochMs = Objects.requireNonNull(nowEpochMs, "nowEpochMs");
        this.log = log == null ? message -> {} : log;
        this.gatewayDataRoot = gatewayDataRoot;
        this.writerExecutor = Objects.requireNonNull(writerExecutor, "writerExecutor");
    }

    /**
     * Dispatches completion processing onto the writer lane. A rejected
     * dispatch is dropped fail-closed (logged) instead of falling back to
     * running SQLite writes on the HTTP callback thread.
     */
    private void dispatchToWriter(Runnable task, String draftId) {
        try {
            writerExecutor.execute(task);
        } catch (RejectedExecutionException ex) {
            log.accept("worker completion dispatch to writer lane rejected draft=" + draftId
                    + ": " + ex.getMessage());
        }
    }

    @Override
    public void dispatchGenerate(String playerUuid, String workerRequestId, String draftId,
                                 long processingGen, String prompt, int resolutionEdge) {
        DraftLifecycleService.DraftRow draft = requireDraft(draftId);
        BlockPhysicsSpec physics = DbStudioActionPort.parsePhysicsSpec(draft.physicsJson());
        if (physics == null) {
            throw new IllegalStateException("draft physics unreadable: " + draftId);
        }
        var request = new BlockGenDtos.GenerateRequest(
                workerRequestId, draftId, playerKey(playerUuid), draft.displayRev(),
                prompt, BlockResolution.fromEdge(resolutionEdge), physics, nowEpochMs.getAsLong() + 120_000L);
        worker.generate(request).whenComplete((result, error) ->
                onWorkerResult(playerUuid, workerRequestId, draftId, processingGen, result, error));
    }

    @Override
    public void dispatchEditRegion(String playerUuid, String workerRequestId, String draftId,
                                   long processingGen, String baseSha256, String face,
                                   int x0, int y0, int x1, int y1, int resolutionEdge) {
        String basePng = basePngBase64ByDraft.get(draftId);
        if (basePng == null) {
            throw new IllegalStateException("base PNG not cached for draft " + draftId
                    + " (Gateway client is PUT/HEAD-only); refusing region edit");
        }
        DraftLifecycleService.DraftRow draft = requireDraft(draftId);
        var request = new BlockGenDtos.EditRegionRequest(
                workerRequestId, draftId, playerKey(playerUuid), draft.displayRev(), baseSha256, basePng,
                BlockFace6.fromWireName(face), x0, y0, x1, y1,
                BlockResolution.fromEdge(resolutionEdge), "edit region " + face + " " + x0 + "," + y0 + "," + x1 + "," + y1,
                nowEpochMs.getAsLong() + 120_000L);
        worker.editRegion(request).whenComplete((result, error) ->
                onWorkerResult(playerUuid, workerRequestId, draftId, processingGen, result, error));
    }

    @Override
    public void dispatchCancel(String workerRequestId) {
        worker.cancel(workerRequestId, WorkerLoopbackClient.DEFAULT_CANCEL_REASON)
                .whenComplete((result, error) -> {
                    if (error != null) {
                        log.accept("worker cancel failed requestId=" + workerRequestId + ": " + error.getMessage());
                    }
                });
    }

    private void onWorkerResult(
            String playerUuid, String workerRequestId, String draftId, long processingGen,
            WorkerLoopbackClient.WorkerResult result, Throwable error) {
        // N-8: the HTTP completion thread never touches SQLite directly;
        // every completion write below runs on the writer lane.
        dispatchToWriter(
                () -> onWorkerResultOnWriter(playerUuid, workerRequestId, draftId, processingGen,
                        result, error),
                draftId);
    }

    private void onWorkerResultOnWriter(
            String playerUuid, String workerRequestId, String draftId, long processingGen,
            WorkerLoopbackClient.WorkerResult result, Throwable error) {
        if (error != null || result == null || !"SUCCEEDED".equals(result.status())) {
            log.accept("worker generation not succeeded draft=" + draftId
                    + " error=" + (error == null ? String.valueOf(result) : error.getMessage()));
            failSubmitted(playerUuid, workerRequestId, draftId, processingGen,
                    "worker-not-succeeded");
            return;
        }
        byte[] png;
        try {
            png = Base64.getDecoder().decode(result.pngBase64());
        } catch (RuntimeException ex) {
            log.accept("worker PNG not base64 draft=" + draftId + ": " + ex.getMessage());
            failSubmitted(playerUuid, workerRequestId, draftId, processingGen, "worker-png-undecodable");
            return;
        }
        String sha = Sha256.hex(Sha256.digest(png));
        if (!sha.equals(result.textureSha256())) {
            log.accept("worker PNG hash mismatch draft=" + draftId);
            failSubmitted(playerUuid, workerRequestId, draftId, processingGen, "worker-png-hash-mismatch");
            return;
        }
        String textureAstJson = extractTextureAstJson(result.rawBody());
        if (textureAstJson == null) {
            // Never write a dummy "{}" AST: without the Worker's real texture
            // AST the result fails cleanly back to an idle draft state.
            log.accept("worker result carries no texture AST draft=" + draftId);
            failSubmitted(playerUuid, workerRequestId, draftId, processingGen, "worker-ast-absent");
            return;
        }
        // Durable PUT PRE record BEFORE any Gateway send: if this cannot be
        // committed, nothing is PUT (a sent-but-unrecorded PUT could never
        // be reconciled).
        if (!recordDraftPutSubmitted(draftId, sha, png.length)) {
            failSubmitted(playerUuid, workerRequestId, draftId, processingGen, "draft-put-pre-failed");
            return;
        }
        java.util.concurrent.CompletableFuture<GatewayTextureClient.GatewayResult> putFuture;
        try {
            putFuture = gateway.putDraft(draftId, sha, png, playerUuid);
        } catch (RuntimeException ex) {
            log.accept("gateway draft PUT refused draft=" + draftId + ": " + ex.getMessage());
            markDraftPutUnknown(draftId, sha);
            failSubmitted(playerUuid, workerRequestId, draftId, processingGen, "gateway-put-failed");
            return;
        }
        String pngBase64 = result.pngBase64();
        putFuture.whenComplete((gatewayResult, gatewayError) ->
                // N-8: the Gateway HTTP callback thread also stays off SQLite;
                // disk verification + UNKNOWN isolation + apply run on the writer lane.
                dispatchToWriter(
                        () -> onGatewayPutResultOnWriter(playerUuid, workerRequestId, draftId,
                                processingGen, sha, png, pngBase64, textureAstJson,
                                gatewayResult, gatewayError),
                        draftId));
    }

    private void onGatewayPutResultOnWriter(
            String playerUuid, String workerRequestId, String draftId, long processingGen,
            String sha, byte[] png, String pngBase64, String textureAstJson,
            GatewayTextureClient.GatewayResult gatewayResult, Throwable gatewayError) {
        if (gatewayError != null || gatewayResult == null || !gatewayResult.ok()) {
            log.accept("gateway draft PUT failed draft=" + draftId
                    + " error=" + (gatewayError == null ? String.valueOf(gatewayResult) : gatewayError.getMessage()));
            // The PRE row exists but the PUT outcome is unknown/failed:
            // isolate as UNKNOWN instead of leaving SUBMITTED behind.
            markDraftPutUnknown(draftId, sha);
            failSubmitted(playerUuid, workerRequestId, draftId, processingGen, "gateway-put-failed");
            return;
        }
        // HTTP 2xx alone never finalizes: the actual file must be
        // observed on the Gateway disk (SHA-256 + bytes + meta) first.
        if (!verifyGatewayDraftOnDisk(playerUuid, draftId, sha, png.length)) {
            markDraftPutUnknown(draftId, sha);
            failSubmitted(playerUuid, workerRequestId, draftId, processingGen, "gateway-disk-unverified");
            return;
        }
        cacheBase(draftId, pngBase64);
        applyResult(playerUuid, workerRequestId, draftId, processingGen, sha, png,
                textureAstJson, gatewayResult);
    }

    /**
     * Transitions a SUBMITTED generation to FAILED/idle after any Worker or
     * Gateway failure so the draft is never left stuck in SUBMITTED.
     */
    private void failSubmitted(
            String playerUuid, String workerRequestId, String draftId, long processingGen, String reason) {
        BlocksDatabase database = databaseSupplier.get();
        if (database == null) {
            log.accept("generation fail transition skipped (DB unavailable) draft=" + draftId
                    + " reason=" + reason);
            return;
        }
        long nowSec = nowEpochMs.getAsLong() / 1000L;
        try {
            database.inImmediateTransaction(conn -> {
                draftService.failGeneration(conn, new DraftLifecycleService.FailGenerationCommand(
                        workerRequestId, draftId, playerUuid, processingGen, nowSec));
                return null;
            });
        } catch (Exception ex) {
            log.accept("generation fail transition failed draft=" + draftId
                    + " reason=" + reason + ": " + ex.getMessage());
        }
    }

    /**
     * Durable draft-PUT PRE record, committed before {@code gateway.putDraft}
     * is called: {@code put_phase='SUBMITTED'} / {@code status='RESERVED'}
     * (both allowed by the {@code draft_assets} CHECK constraints), expiry at
     * the conservative Paper-side TTL until the Gateway response is known.
     * Returns false when the row could not be recorded — the caller must not
     * send the PUT in that case.
     */
    private boolean recordDraftPutSubmitted(String draftId, String sha, int pngBytes) {
        BlocksDatabase database = databaseSupplier.get();
        if (database == null) {
            log.accept("draft PUT PRE skipped (DB unavailable) draft=" + draftId);
            return false;
        }
        long gatewayExpires = nowEpochMs.getAsLong() / 1000L + DRAFT_ASSET_TTL_SEC;
        try {
            database.inImmediateTransaction(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                                + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                                + " VALUES (?, ?, ?, ?, 1, 0, 'SUBMITTED', 'OPEN', 'RESERVED')"
                                + " ON CONFLICT(draft_id, sha256) DO UPDATE SET"
                                + " bytes = excluded.bytes,"
                                + " gateway_expires_epoch_sec = excluded.gateway_expires_epoch_sec,"
                                + " put_gen = excluded.put_gen,"
                                + " put_phase = 'SUBMITTED', status = 'RESERVED'"
                                + " WHERE draft_assets.status <> 'STORED'"
                                + " AND draft_assets.put_phase <> 'FINISHED'")) {
                    ps.setString(1, draftId);
                    ps.setString(2, sha);
                    ps.setLong(3, pngBytes);
                    ps.setLong(4, gatewayExpires);
                    ps.executeUpdate();
                }
                return null;
            });
            return true;
        } catch (Exception ex) {
            log.accept("draft PUT PRE failed draft=" + draftId + ": " + ex.getMessage());
            return false;
        }
    }

    /**
     * Post-PUT real-disk verification under {@code gatewayDataRoot}. A null
     * root (legacy 7-arg constructor), a non-verified probe state, or any
     * SHA-256/byte-count/meta-owner mismatch fails closed.
     */
    private boolean verifyGatewayDraftOnDisk(String playerUuid, String draftId, String sha, int pngBytes) {
        if (gatewayDataRoot == null) {
            log.accept("gateway draft disk probe absent (no gatewayDataRoot) draft=" + draftId
                    + "; failing closed instead of trusting HTTP 2xx");
            return false;
        }
        GatewayDiskProbeEvidence evidence =
                GatewayDiskFileProbe.draftFile(gatewayDataRoot, draftId, sha).observe();
        if (evidence.state() != GatewayDiskProbeState.PRESENT_VERIFIED) {
            log.accept("gateway draft disk probe not verified draft=" + draftId
                    + " state=" + evidence.state());
            return false;
        }
        if (!sha.equals(evidence.diskSha256()) || evidence.diskBytes() != pngBytes
                || !playerUuid.equals(evidence.metaOwnerUuid())
                || evidence.metaCreatedEpochSec() == null || evidence.metaExpiresEpochSec() == null) {
            log.accept("gateway draft disk probe mismatch draft=" + draftId
                    + " diskSha=" + evidence.diskSha256() + " diskBytes=" + evidence.diskBytes()
                    + " metaOwner=" + evidence.metaOwnerUuid());
            return false;
        }
        return true;
    }

    /**
     * Isolates a PRE-recorded draft PUT whose outcome could not be verified:
     * {@code put_phase='UNKNOWN'} / {@code status='UNKNOWN'} (both allowed by
     * the CHECK constraints) so startup reconciliation owns it instead of a
     * stale SUBMITTED/RESERVED row or a fabricated STORED row.
     */
    private void markDraftPutUnknown(String draftId, String sha) {
        BlocksDatabase database = databaseSupplier.get();
        if (database == null) {
            log.accept("draft PUT UNKNOWN isolation skipped (DB unavailable) draft=" + draftId);
            return;
        }
        try {
            database.inImmediateTransaction(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE draft_assets SET put_phase = 'UNKNOWN', status = 'UNKNOWN'"
                                + " WHERE draft_id = ? AND sha256 = ? AND put_phase = 'SUBMITTED'")) {
                    ps.setString(1, draftId);
                    ps.setString(2, sha);
                    ps.executeUpdate();
                }
                return null;
            });
        } catch (Exception ex) {
            log.accept("draft PUT UNKNOWN isolation failed draft=" + draftId + ": " + ex.getMessage());
        }
    }

    /** Extracts the Worker's real {@code textureAst} object from the raw response body, canonical-encoded. */
    static String extractTextureAstJson(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            return null;
        }
        try {
            Object parsed = BlockWireProtocol.parseStrictJson(rawBody);
            if (parsed instanceof Map<?, ?> map && map.get("textureAst") instanceof Map<?, ?> ast) {
                // An empty AST object is no AST: never persist a dummy "{}" as
                // current_texture_ast_json; null makes the caller fail cleanly.
                return ast.isEmpty() ? null : CanonicalJson.encode(ast);
            }
        } catch (RuntimeException ignored) {
            // Absent/unparseable AST: caller fails the generation cleanly.
        }
        return null;
    }

    private void applyResult(
            String playerUuid, String workerRequestId, String draftId, long processingGen,
            String sha, byte[] png, String textureAstJson, GatewayTextureClient.GatewayResult gatewayResult) {
        BlocksDatabase database = databaseSupplier.get();
        if (database == null) {
            log.accept("generation apply skipped: blocks DB unavailable draft=" + draftId);
            failSubmitted(playerUuid, workerRequestId, draftId, processingGen, "apply-db-unavailable");
            return;
        }
        long nowSec = nowEpochMs.getAsLong() / 1000L;
        long gatewayExpires = gatewayExpiresEpochSec(gatewayResult.body(), nowSec + DRAFT_ASSET_TTL_SEC);
        try {
            database.inImmediateTransaction(conn -> {
                DraftLifecycleService.DraftRow draft = draftService.findDraft(conn, draftId)
                        .orElseThrow(() -> new SQLException("draft vanished: " + draftId));
                BlockPhysicsSpec physics = DbStudioActionPort.parsePhysicsSpec(draft.physicsJson());
                if (physics == null) {
                    throw new SQLException("draft physics unreadable: " + draftId);
                }
                var match = BlockArchetypeCatalog.select(physics, topMeanRgb(png));
                if (!match.isMatched()) {
                    throw new SQLException("no host archetype matches draft physics: " + draftId);
                }
                String enriched = DbStudioActionPort.withHostKeys(
                        draft.physicsJson(),
                        match.archetype().materialKey(), match.archetype().baseCraftMaterialKey());
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE block_drafts SET physics_json = ? WHERE draft_id = ? AND processing_gen = ?")) {
                    ps.setString(1, enriched);
                    ps.setString(2, draftId);
                    ps.setLong(3, processingGen);
                    if (ps.executeUpdate() != 1) {
                        throw new SQLException("physics enrichment CAS failed: " + draftId);
                    }
                }
                // Only reached after the post-PUT disk verification, so the
                // PRE row (SUBMITTED/RESERVED) may now finalize.
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                                + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                                + " VALUES (?, ?, ?, ?, 1, 0, 'FINISHED', 'OPEN', 'STORED')"
                                + " ON CONFLICT(draft_id, sha256) DO UPDATE SET"
                                + " bytes = excluded.bytes,"
                                + " gateway_expires_epoch_sec = excluded.gateway_expires_epoch_sec,"
                                + " put_gen = excluded.put_gen,"
                                + " put_phase = 'FINISHED', status = 'STORED'")) {
                    ps.setString(1, draftId);
                    ps.setString(2, sha);
                    ps.setLong(3, png.length);
                    ps.setLong(4, gatewayExpires);
                    ps.executeUpdate();
                }
                var outcome = draftService.applyGenerationResult(conn,
                        new DraftLifecycleService.GenerationResultCommand(
                                workerRequestId, draftId, playerUuid, processingGen, sha,
                                textureAstJson, nowSec));
                if (!outcome.applied()) {
                    throw new SQLException("generation apply rejected as stale: " + draftId);
                }
                appendHistory(conn, draftId, sha, processingGen);
                return null;
            });
        } catch (Exception ex) {
            log.accept("generation apply failed draft=" + draftId + ": " + ex.getMessage());
            // The transaction rolled the PRE row back to SUBMITTED/RESERVED;
            // isolate it so it cannot sit as an unverified in-flight PUT.
            markDraftPutUnknown(draftId, sha);
            failSubmitted(playerUuid, workerRequestId, draftId, processingGen, "apply-failed");
        }
    }

    private void appendHistory(Connection conn, String draftId, String sha, long processingGen)
            throws SQLException {
        DraftLifecycleService.DraftRow draft = draftService.findDraft(conn, draftId).orElseThrow();
        List<String> items = new ArrayList<>();
        String historyJson = draft.historyJson();
        try {
            Object parsed = BlockWireProtocol.parseStrictJson(historyJson);
            if (parsed instanceof Map<?, ?> map && map.get("items") instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof String s) {
                        items.add(s);
                    }
                }
            } else if (parsed instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof String s) {
                        items.add(s);
                    }
                }
            }
        } catch (RuntimeException ignored) {
            items.clear();
        }
        if (!items.contains(sha)) {
            items.add(sha);
        }
        while (items.size() > 32) {
            items.remove(0);
        }
        int pointer = items.indexOf(sha);
        Map<String, Object> encoded = new LinkedHashMap<>();
        encoded.put("items", new ArrayList<>(items));
        encoded.put("pointer", (long) pointer);
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE block_drafts SET history_json = ?, display_rev = ?"
                        + " WHERE draft_id = ? AND processing_gen = ?")) {
            ps.setString(1, CanonicalJson.encode(encoded));
            ps.setLong(2, pointer);
            ps.setString(3, draftId);
            ps.setLong(4, processingGen);
            ps.executeUpdate();
        }
    }

    private DraftLifecycleService.DraftRow requireDraft(String draftId) {
        BlocksDatabase database = databaseSupplier.get();
        if (database == null) {
            throw new IllegalStateException("blocks DB unavailable");
        }
        try {
            synchronized (database) {
                return draftService.findDraft(database.connection(), draftId)
                        .orElseThrow(() -> new IllegalStateException("draft not found: " + draftId));
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("draft read failed: " + draftId, ex);
        }
    }

    private String playerKey(String playerUuid) {
        String hex = Sha256.hexOfUtf8(playerKeySecret + "|" + playerUuid);
        return hex.substring(0, 32);
    }

    private void cacheBase(String draftId, String basePngBase64) {
        if (basePngBase64ByDraft.size() >= MAX_CACHED_BASES && !basePngBase64ByDraft.containsKey(draftId)) {
            String eldest = basePngBase64ByDraft.keySet().iterator().next();
            basePngBase64ByDraft.remove(eldest);
        }
        basePngBase64ByDraft.put(draftId, basePngBase64);
    }

    static int topMeanRgb(byte[] pngBytes) throws Exception {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(pngBytes));
        if (image == null) {
            throw new IllegalArgumentException("PNG undecodable");
        }
        long r = 0;
        long g = 0;
        long b = 0;
        int w = image.getWidth();
        for (int x = 0; x < w; x++) {
            int rgb = image.getRGB(x, 0);
            r += (rgb >> 16) & 0xFF;
            g += (rgb >> 8) & 0xFF;
            b += rgb & 0xFF;
        }
        int n = Math.max(1, w);
        return ((int) (r / n) << 16) | ((int) (g / n) << 8) | (int) (b / n);
    }

    private static long gatewayExpiresEpochSec(String body, long fallback) {
        if (body == null || body.isBlank()) {
            return fallback;
        }
        try {
            Object parsed = BlockWireProtocol.parseStrictJson(body);
            if (parsed instanceof Map<?, ?> map && map.get("expiresEpochSec") instanceof Long n && n > 0) {
                return n;
            }
        } catch (RuntimeException ignored) {
            // fall through to the conservative Paper-side TTL
        }
        return fallback;
    }
}
