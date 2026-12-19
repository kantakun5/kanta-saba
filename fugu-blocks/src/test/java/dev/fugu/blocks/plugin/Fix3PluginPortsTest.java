package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.client.GatewayTextureClient;
import dev.fugu.blocks.client.HttpTransportPort;
import dev.fugu.blocks.client.WorkerLoopbackClient;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.order.DraftLifecycleService;
import dev.fugu.contracts.blocks.BlockGenEffort;
import dev.fugu.contracts.codec.Sha256;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.zip.GZIPOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Fix-3 plugin-lane ports: DB-backed Gateway guard ports (item 2),
 * protected-worlds merge-only config (item 13), and PaperVmPulsePort
 * explicit DB-failure propagation (item 15).
 */
class Fix3PluginPortsTest {
    @TempDir
    Path tempDir;

    private static Map<String, String> validConfig() {
        Map<String, String> flat = new HashMap<>();
        flat.put("deployment-id", "dep-test");
        flat.put("control-epoch", "3");
        flat.put("config-profile-id", "cfg-1");
        flat.put("run-execution-id", "run-1");
        flat.put("upstream-drain-controller.id", "controller-1");
        flat.put("upstream-drain-controller.attestation-path", "C:/tmp/att.json");
        flat.put("preflight-proof-path", "C:/tmp/proof.json");
        flat.put("external-anchor-dir", "C:/tmp/anchor");
        flat.put("blocks-db-path", "C:/tmp/blocks.db");
        flat.put("blocks-db.inspection-copy-set-id", "set-b");
        flat.put("blocks-db.inspection-copy-generation-proof", "gen-b");
        flat.put("blocks-db.inspection-copy-path", "C:/tmp/blocks-copy.db");
        flat.put("core-db.inspection-copy-set-id", "set-c");
        flat.put("core-db.inspection-copy-generation-proof", "gen-c");
        flat.put("core-db.inspection-copy-path", "C:/tmp/core-copy.db");
        flat.put("gateway-blocks-root", "C:/tmp/gw-root");
        flat.put("worker-base-uri", "http://127.0.0.1:8791");
        flat.put("gateway-base-uri", "http://127.0.0.1:8810");
        flat.put("isolated-verification-mode", "true");
        flat.put("texture-token-master-secret", "test-secret-123");
        flat.put("worker-secret", "worker-secret-1");
        flat.put("gateway-media-secret", "gateway-secret-1");
        return flat;
    }

    @Test
    void protectedWorldsMergeDefaultsExpandOnly() {
        var custom = validConfig();
        custom.put("protected-worlds", "my_world");
        assertEquals(java.util.List.of("fugu_raid", "fugu_hunt_arena", "my_world"),
                FuguBlocksConfig.load(custom).protectedWorlds(),
                "configured worlds only expand the frozen defaults, never replace them");

        var overlapping = validConfig();
        overlapping.put("protected-worlds", "fugu_raid,other_world");
        assertEquals(java.util.List.of("fugu_raid", "fugu_hunt_arena", "other_world"),
                FuguBlocksConfig.load(overlapping).protectedWorlds());

        assertEquals(java.util.List.of("fugu_raid", "fugu_hunt_arena"),
                FuguBlocksConfig.load(validConfig()).protectedWorlds());
    }

    @Test
    void pulsePortPropagatesDbFailureAsExplicitError() throws Exception {
        PaperVmPulsePort noDb = new PaperVmPulsePort(() -> null);
        assertThrows(IllegalStateException.class, () -> noDb.findActivePulse(
                BlocksDbTestSupport.WORLD1, 0, 64, 0, "p1", 1L));

        BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir);
        PaperVmPulsePort closedDb = new PaperVmPulsePort(() -> db);
        db.close();
        assertThrows(IllegalStateException.class, () -> closedDb.findActivePulse(
                BlocksDbTestSupport.WORLD1, 0, 64, 0, "p1", 1L),
                "a broken DB read is unknown/error, never an empty 'no pulse'");
    }

    @Test
    void gatewayGuardPortsAreDbBackedAndFailClosed() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "RESERVED_UNSENT", 0L, 0L);
            var status = FuguBlocksPlugin.worldAssetStatusPort(() -> db);
            var everPut = FuguBlocksPlugin.everPutSubmittedPort(() -> db);
            var deletePrepared = FuguBlocksPlugin.deletePreparedPort(() -> db);

            assertEquals("RESERVED_UNSENT", status.worldAssetStatus(BlocksDbTestSupport.SHA_A));
            everPut.recordWorldPutSubmitted(BlocksDbTestSupport.SHA_A);
            assertEquals("PUT_SUBMITTED", status.worldAssetStatus(BlocksDbTestSupport.SHA_A));
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT ever_put_submitted FROM world_texture_assets WHERE sha256 = ?",
                    BlocksDbTestSupport.SHA_A));
            // Missing reservation row: recording refuses before any send.
            assertThrows(IllegalStateException.class,
                    () -> everPut.recordWorldPutSubmitted(BlocksDbTestSupport.SHA_B));
            // Unavailable DB: status fail-closed PUT_UNKNOWN, delete not prepared.
            assertEquals("PUT_UNKNOWN",
                    FuguBlocksPlugin.worldAssetStatusPort(() -> null).worldAssetStatus(BlocksDbTestSupport.SHA_A));
            assertFalse(FuguBlocksPlugin.deletePreparedPort(() -> null).isDeletePrepared("draft-1"));

            // DELETE PRE: OPEN rows are not prepared; SUBMITTED rows are.
            BlocksDbTestSupport.insertDraft(c, "draft-1", BlocksDbTestSupport.UUID1);
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                            + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                            + " VALUES ('draft-1', ?, 10, 9999, 0, 0, 'FINISHED', 'OPEN', 'STORED')",
                    BlocksDbTestSupport.SHA_A);
            assertFalse(deletePrepared.isDeletePrepared("draft-1"));
            BlocksDbTestSupport.exec(c,
                    "UPDATE draft_assets SET delete_phase = 'SUBMITTED' WHERE draft_id = 'draft-1'");
            assertTrue(deletePrepared.isDeletePrepared("draft-1"));
        }
    }

    // ------------------------------------------------- Stage 2 P1-5: draft PUT PRE + disk verify

    private static final String CONCRETE_PHYSICS_JSON =
            "{\"renderLayer\":\"SOLID\",\"lightLevel\":0,\"redstoneConductive\":true,"
                    + "\"toolKind\":\"PICKAXE\",\"hardnessTier\":\"NORMAL\",\"blastTier\":\"NORMAL\","
                    + "\"pistonPolicy\":\"MOVABLE\"}";

    private record DispatchRun(String preAtPut, String sha, String workerBody) {}

    private static final class RecordingTransport implements HttpTransportPort {
        final List<HttpTransportPort.Request> requests = new ArrayList<>();
        Function<HttpTransportPort.Request, HttpTransportPort.Response> responder =
                req -> new HttpTransportPort.Response(200, "{}");

        @Override
        public CompletableFuture<HttpTransportPort.Response> send(HttpTransportPort.Request request) {
            requests.add(request);
            return CompletableFuture.completedFuture(responder.apply(request));
        }
    }

    private static String queryString(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Real decodable 96x16 white PNG strip (white concrete archetype colour). */
    private static byte[] pngStripBytes() throws IOException {
        BufferedImage image = new BufferedImage(96, 16, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 96; x++) {
                image.setRGB(x, y, 0xFFFFFF);
            }
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", baos)) {
            throw new IllegalStateException("no PNG writer");
        }
        return baos.toByteArray();
    }

    /**
     * Drives dispatchGenerate end-to-end with recording transports. The
     * Gateway transport captures the draft_assets PRE row at PUT time
     * (proving the PRE record precedes the send) and optionally writes the
     * real disk file + meta exactly as the Gateway would.
     */
    private DispatchRun runGenerationDispatch(
            BlocksDatabase db, Path gatewayRoot, String draftId, String requestId,
            boolean writeDiskFile, boolean legacyCtor, int gatewayStatus) throws Exception {
        Connection c = db.connection();
        byte[] png = pngStripBytes();
        String sha = Sha256.hex(Sha256.digest(png));
        DraftLifecycleService drafts = new DraftLifecycleService(json -> true);
        drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                draftId, BlocksDbTestSupport.UUID1, "draft", 16L, CONCRETE_PHYSICS_JSON, 100L));
        drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                requestId, draftId, BlocksDbTestSupport.UUID1, "hash-" + requestId, 1000L, 1_000_000L));

        AtomicReference<String> preAtPut = new AtomicReference<>("NOT-CAPTURED");
        AtomicReference<String> workerBody = new AtomicReference<>(null);
        RecordingTransport workerTransport = new RecordingTransport();
        workerTransport.responder = req -> {
            workerBody.set(new String(req.body(), StandardCharsets.UTF_8));
            return new HttpTransportPort.Response(200,
                    "{\"requestId\":\"" + requestId + "\",\"status\":\"SUCCEEDED\",\"previewSha256\":\"" + sha
                            + "\",\"resolution\":\"R16\",\"pngBase64\":\""
                            + Base64.getEncoder().encodeToString(png)
                            + "\",\"modelAst\":{\"footprint\":{\"widthCells\":1,\"depthCells\":1}}}");
        };
        RecordingTransport gatewayTransport = new RecordingTransport();
        gatewayTransport.responder = req -> {
            try {
                String path = req.uri().getPath();
                String putSha = path.substring(path.lastIndexOf('/') + 1);
                preAtPut.set(queryString(c,
                        "SELECT put_phase || '|' || status FROM draft_assets"
                                + " WHERE draft_id = ? AND sha256 = ?",
                        draftId, putSha));
            } catch (Exception ex) {
                preAtPut.set("QUERY-FAILED:" + ex.getMessage());
            }
            if (writeDiskFile) {
                try {
                    Path dir = gatewayRoot.resolve("draft").resolve(draftId);
                    Files.createDirectories(dir);
                    Files.write(dir.resolve(sha + ".png"), req.body());
                    Files.writeString(dir.resolve("meta.properties"),
                            "ownerUuid=" + BlocksDbTestSupport.UUID1
                                    + "\ncreatedEpochSec=1000\nexpiresEpochSec=87400\n");
                } catch (IOException ex) {
                    throw new IllegalStateException(ex);
                }
            }
            return new HttpTransportPort.Response(gatewayStatus,
                    "{\"ok\":" + (gatewayStatus >= 200 && gatewayStatus < 300)
                            + ",\"expiresEpochSec\":87400}");
        };

        var worker = new WorkerLoopbackClient(
                URI.create("http://127.0.0.1:8791"), "worker-secret", workerTransport, Duration.ofSeconds(5));
        var gateway = new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "media-secret", gatewayTransport, Duration.ofSeconds(5),
                s -> {}, s -> null, d -> true);
        AtomicLong clockMs = new AtomicLong(1_000_000L);
        WorkerGenerationDispatchPort port = legacyCtor
                ? new WorkerGenerationDispatchPort(worker, gateway, () -> db, drafts,
                        "player-secret", clockMs::get, line -> {})
                : new WorkerGenerationDispatchPort(worker, gateway, () -> db, drafts,
                        "player-secret", clockMs::get, line -> {}, gatewayRoot);
        port.dispatchGenerate(BlocksDbTestSupport.UUID1, requestId, draftId, 1L, "a stone cube", 16);
        return new DispatchRun(preAtPut.get(), sha, workerBody.get());
    }

    @Test
    void draftPutPreRowWrittenBeforePutAndHttp200WithoutDiskFileIsNotStored() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Path gatewayRoot = tempDir.resolve("gw-root");
            Files.createDirectories(gatewayRoot);
            DispatchRun run = runGenerationDispatch(
                    db, gatewayRoot, "draft-1", "req-1", false, false, 200);
            Connection c = db.connection();
            assertEquals("SUBMITTED|RESERVED", run.preAtPut(),
                    "PRE row (SUBMITTED/RESERVED) must be durable before the Gateway PUT is sent");
            assertEquals("UNKNOWN|UNKNOWN", queryString(c,
                    "SELECT put_phase || '|' || status FROM draft_assets WHERE draft_id = 'draft-1'"),
                    "HTTP 200 without a verified disk file must isolate as UNKNOWN, never STORED");
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM draft_assets WHERE status = 'STORED'"));
            assertEquals("FAILED", queryString(c,
                    "SELECT status FROM generation_requests WHERE request_id = 'req-1'"));
        }
    }

    @Test
    void draftPutHttp200WithVerifiedDiskFileIsFinishedStored() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Path gatewayRoot = tempDir.resolve("gw-root");
            Files.createDirectories(gatewayRoot);
            DispatchRun run = runGenerationDispatch(
                    db, gatewayRoot, "draft-1", "req-1", true, false, 200);
            Connection c = db.connection();
            assertEquals("SUBMITTED|RESERVED", run.preAtPut(),
                    "PRE row (SUBMITTED/RESERVED) must be durable before the Gateway PUT is sent");
            assertEquals("FINISHED|STORED", queryString(c,
                    "SELECT put_phase || '|' || status FROM draft_assets WHERE draft_id = 'draft-1'"),
                    "verified disk file (SHA/bytes/meta) may finalize the PRE row");
            assertEquals("COMPLETED", queryString(c,
                    "SELECT status FROM generation_requests WHERE request_id = 'req-1'"));
            assertEquals(run.sha(), queryString(c,
                    "SELECT current_sha256 FROM block_drafts WHERE draft_id = 'draft-1'"));
            assertEquals("ready", queryString(c,
                    "SELECT status FROM block_drafts WHERE draft_id = 'draft-1'"));
        }
    }

    @Test
    void draftPutLegacyConstructorWithoutGatewayRootFailsClosed() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Path gatewayRoot = tempDir.resolve("gw-root");
            Files.createDirectories(gatewayRoot);
            // Even though the Gateway writes the file, a port built with the
            // legacy 7-arg constructor has no root to probe and must fail closed.
            DispatchRun run = runGenerationDispatch(
                    db, gatewayRoot, "draft-1", "req-1", true, true, 200);
            Connection c = db.connection();
            assertEquals("SUBMITTED|RESERVED", run.preAtPut());
            assertEquals("UNKNOWN|UNKNOWN", queryString(c,
                    "SELECT put_phase || '|' || status FROM draft_assets WHERE draft_id = 'draft-1'"));
            assertEquals("FAILED", queryString(c,
                    "SELECT status FROM generation_requests WHERE request_id = 'req-1'"));
        }
    }

    @Test
    void draftPutHttpFailureAfterPreIsIsolatedUnknown() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Path gatewayRoot = tempDir.resolve("gw-root");
            Files.createDirectories(gatewayRoot);
            DispatchRun run = runGenerationDispatch(
                    db, gatewayRoot, "draft-1", "req-1", false, false, 500);
            Connection c = db.connection();
            assertEquals("SUBMITTED|RESERVED", run.preAtPut());
            assertEquals("UNKNOWN|UNKNOWN", queryString(c,
                    "SELECT put_phase || '|' || status FROM draft_assets WHERE draft_id = 'draft-1'"),
                    "a failed PUT after the PRE record isolates as UNKNOWN, never STORED");
            assertEquals("FAILED", queryString(c,
                    "SELECT status FROM generation_requests WHERE request_id = 'req-1'"));
        }
    }

    @Test
    void dispatchGenerateDeadlineIsXhighRequestDeadlineAndSendsNoEffort() throws Exception {
        // B-268e: dispatchGenerate deadline = now + XHIGH request deadline (400s);
        // the server/UI effort is not wired yet, so no effort key is sent.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Path gatewayRoot = tempDir.resolve("gw-root");
            Files.createDirectories(gatewayRoot);
            DispatchRun run = runGenerationDispatch(
                    db, gatewayRoot, "draft-1", "req-1", true, false, 200);
            assertEquals(400_000L, BlockGenEffort.XHIGH.requestDeadlineMs());
            String expectedDeadline = "\"deadlineEpochMs\":"
                    + (1_000_000L + BlockGenEffort.XHIGH.requestDeadlineMs());
            assertTrue(run.workerBody() != null && run.workerBody().contains(expectedDeadline),
                    "worker body must carry now+400s deadline: " + run.workerBody());
            assertFalse(run.workerBody().contains("\"effort\""),
                    "dispatchGenerate must not send effort yet: " + run.workerBody());
        }
    }

    @Test
    void pluginWorkerWiringUsesContract420sTimeoutAndGatewayStays30s() throws Exception {
        // The plugin wiring cannot be booted without a Paper server, so guard
        // its declared timeouts at the source: Worker transport + client must
        // both use the 420s contract cap, and the Gateway 30s wiring is unchanged.
        Path source = null;
        for (Path candidate : List.of(
                Path.of("src/main/java/dev/fugu/blocks/plugin/FuguBlocksPlugin.java"),
                Path.of("fugu-blocks/src/main/java/dev/fugu/blocks/plugin/FuguBlocksPlugin.java"))) {
            if (Files.exists(candidate)) {
                source = candidate;
                break;
            }
        }
        assertTrue(source != null, "FuguBlocksPlugin.java not found from " + Path.of("").toAbsolutePath());
        String text = Files.readString(source, StandardCharsets.UTF_8);
        assertTrue(workerTimeoutOccurrences(text) >= 2,
                "plugin Worker wiring must use WORKER_CLIENT_HTTP_TIMEOUT_MS for both "
                        + "transport and client timeout");
        assertFalse(text.contains("Duration.ofSeconds(80)"),
                "stale 80s Worker timeout must be gone from plugin wiring");
        assertTrue(text.contains("new JdkHttpTransportPort(Duration.ofSeconds(30))"),
                "Gateway wiring must keep its 30s timeout");
    }

    private static long workerTimeoutOccurrences(String text) {
        long count = 0;
        int index = 0;
        while ((index = text.indexOf("WORKER_CLIENT_HTTP_TIMEOUT_MS", index)) >= 0) {
            count++;
            index += "WORKER_CLIENT_HTTP_TIMEOUT_MS".length();
        }
        return count;
    }

    // ------------------------------------------------- Stage 2 Round 2 N-8: writer-lane delegation

    /**
     * N-8: with an injected writer executor, every completion-path write
     * (PRE record before the PUT, and the final apply) must run on the
     * writer-lane thread, never on the HTTP completion (calling) thread.
     * The Gateway responder runs inside {@code gateway.putDraft}, which the
     * port invokes from its writer-dispatched completion handler, so the
     * responder thread name proves where completion processing ran; the
     * PRE row it reads back proves the write itself already happened there.
     */
    @Test
    void workerCompletionWritesRunOnInjectedWriterExecutorThread() throws Exception {
        ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "fix3-writer-lane");
            thread.setDaemon(true);
            return thread;
        });
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Path gatewayRoot = tempDir.resolve("gw-root");
            Files.createDirectories(gatewayRoot);
            Connection c = db.connection();
            byte[] png = pngStripBytes();
            String sha = Sha256.hex(Sha256.digest(png));
            DraftLifecycleService drafts = new DraftLifecycleService(json -> true);
            drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-1", BlocksDbTestSupport.UUID1, "draft", 16L, CONCRETE_PHYSICS_JSON, 100L));
            drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                    "req-1", "draft-1", BlocksDbTestSupport.UUID1, "hash-req-1", 1000L, 1_000_000L));

            AtomicReference<String> putThread = new AtomicReference<>(null);
            AtomicReference<String> preAtPut = new AtomicReference<>(null);
            RecordingTransport workerTransport = new RecordingTransport();
            workerTransport.responder = req -> new HttpTransportPort.Response(200,
                    "{\"requestId\":\"req-1\",\"status\":\"SUCCEEDED\",\"previewSha256\":\"" + sha
                            + "\",\"resolution\":\"R16\",\"pngBase64\":\""
                            + Base64.getEncoder().encodeToString(png)
                            + "\",\"modelAst\":{\"footprint\":{\"widthCells\":1,\"depthCells\":1}}}");
            RecordingTransport gatewayTransport = new RecordingTransport();
            gatewayTransport.responder = req -> {
                putThread.set(Thread.currentThread().getName());
                try {
                    Path dir = gatewayRoot.resolve("draft").resolve("draft-1");
                    Files.createDirectories(dir);
                    Files.write(dir.resolve(sha + ".png"), req.body());
                    Files.writeString(dir.resolve("meta.properties"),
                            "ownerUuid=" + BlocksDbTestSupport.UUID1
                                    + "\ncreatedEpochSec=1000\nexpiresEpochSec=87400\n");
                    synchronized (db) {
                        preAtPut.set(queryString(c,
                                "SELECT put_phase || '|' || status FROM draft_assets"
                                        + " WHERE draft_id = 'draft-1' AND sha256 = ?",
                                sha));
                    }
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
                return new HttpTransportPort.Response(200, "{\"ok\":true,\"expiresEpochSec\":87400}");
            };
            var worker = new WorkerLoopbackClient(
                    URI.create("http://127.0.0.1:8791"), "worker-secret", workerTransport,
                    Duration.ofSeconds(5));
            var gateway = new GatewayTextureClient(
                    URI.create("http://127.0.0.1:8810"), "media-secret", gatewayTransport,
                    Duration.ofSeconds(5), s -> {}, s -> null, d -> true);
            AtomicLong clockMs = new AtomicLong(1_000_000L);
            WorkerGenerationDispatchPort port = new WorkerGenerationDispatchPort(
                    worker, gateway, () -> db, drafts, "player-secret", clockMs::get, line -> {},
                    gatewayRoot, writer);
            String callerThread = Thread.currentThread().getName();
            port.dispatchGenerate(BlocksDbTestSupport.UUID1, "req-1", "draft-1", 1L, "a stone cube", 16);
            String generationStatus = null;
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < deadline) {
                synchronized (db) {
                    generationStatus = queryString(c,
                            "SELECT status FROM generation_requests WHERE request_id = 'req-1'");
                }
                if ("COMPLETED".equals(generationStatus) || "FAILED".equals(generationStatus)) {
                    break;
                }
                Thread.sleep(25L);
            }
            assertEquals("COMPLETED", generationStatus);
            assertEquals("fix3-writer-lane", putThread.get(),
                    "completion processing (PRE write -> Gateway PUT -> apply) must run on the writer lane");
            assertFalse(callerThread.equals(putThread.get()),
                    "completion must not run on the HTTP completion/calling thread");
            assertEquals("SUBMITTED|RESERVED", preAtPut.get(),
                    "PRE row was already committed when the PUT ran on the writer thread");
            assertEquals("FINISHED|STORED", queryString(c,
                    "SELECT put_phase || '|' || status FROM draft_assets WHERE draft_id = 'draft-1'"));
        } finally {
            writer.shutdownNow();
        }
    }

    @Test
    void inspectPlayerDataResolvesDimensionFolderToLevelRoot() throws Exception {
        // Paper 26.2: World#getWorldFolder() is the dimension folder, but
        // the .dat lives at <levelRoot>/players/data/<uuid>.dat.
        String uuid = "123e4567-e89b-42d3-a456-426614174000";
        Path levelRoot = tempDir.resolve("world");
        Path dimFolder = levelRoot.resolve("dimensions").resolve("minecraft").resolve("overworld");
        Files.createDirectories(dimFolder);
        Path modernDir = levelRoot.resolve("players").resolve("data");
        Files.createDirectories(modernDir);
        ByteArrayOutputStream nbtBytes = new ByteArrayOutputStream();
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(nbtBytes)) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(8);
            out.writeUTF("UUID");
            out.writeUTF(uuid);
            out.writeByte(0);
        }
        try (GZIPOutputStream gz = new GZIPOutputStream(
                Files.newOutputStream(modernDir.resolve(uuid + ".dat")))) {
            gz.write(nbtBytes.toByteArray());
        }

        var inspected = FuguBlocksPlugin.inspectPlayerData(dimFolder, new PlayerDatFileProbe());
        assertEquals(StartupClassifier.AreaAvailability.READABLE, inspected.availability());
        assertTrue(inspected.anomalies().isEmpty(), inspected.anomalies().toString());
        assertEquals(StartupClassifier.AreaAvailability.READABLE,
                FuguBlocksPlugin.inspectPlayerDataLite(dimFolder).availability());
    }

    @Test
    void emptyModelAstIsTreatedAsMissing() {
        // A "{}" modelAst must never be canonical-encoded and persisted as
        // current_texture_ast_json: null routes the caller to failSubmitted.
        assertNull(WorkerGenerationDispatchPort.extractModelAstJson(
                "{\"modelAst\":{}}"));
        assertNull(WorkerGenerationDispatchPort.extractModelAstJson("{\"other\":1}"));
        assertEquals("{\"footprint\":{\"depthCells\":1,\"widthCells\":1}}",
                WorkerGenerationDispatchPort.extractModelAstJson(
                "{\"modelAst\":{\"footprint\":{\"widthCells\":1,\"depthCells\":1}}}"),
                "a non-empty AST still encodes normally");
    }
}
