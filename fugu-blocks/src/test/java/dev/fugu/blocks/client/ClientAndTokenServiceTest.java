package dev.fugu.blocks.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockGenEffort;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.BlockHardnessTier;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockTextureTokenFormat;
import dev.fugu.contracts.blocks.BlockToolKind;
import dev.fugu.contracts.blocks.ModelItemHint;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Loopback clients + Paper token authority (design 5.1/5.3): external hosts
 * refused, Worker generate/cancel contract, Gateway shared-SHA non-rewind and
 * ever-put-before-send ordering, DELETE PRE precondition, and token
 * projection binding with signature verification.
 */
class ClientAndTokenServiceTest {

    private static final String PLAYER = "123e4567-e89b-42d3-a456-426614174000";
    private static final String SHA = "a".repeat(64);

    private static final class RecordingTransport implements HttpTransportPort {
        final List<HttpTransportPort.Request> requests = new ArrayList<>();
        final List<String> sequence;
        Function<HttpTransportPort.Request, HttpTransportPort.Response> responder =
                req -> new HttpTransportPort.Response(200, "{}");

        RecordingTransport() {
            this(null);
        }

        RecordingTransport(List<String> sequence) {
            this.sequence = sequence;
        }

        @Override
        public CompletableFuture<HttpTransportPort.Response> send(HttpTransportPort.Request request) {
            requests.add(request);
            if (sequence != null) {
                sequence.add("send");
            }
            return CompletableFuture.completedFuture(responder.apply(request));
        }
    }

    private static final class FakeEligibility implements BlockTextureTokenService.TokenEligibilityPort {
        final Deque<Optional<BlockTextureTokenService.WorldSnapshot>> worldQueue = new ArrayDeque<>();
        final Deque<Optional<BlockTextureTokenService.DraftSnapshot>> draftQueue = new ArrayDeque<>();

        @Override
        public Optional<BlockTextureTokenService.WorldSnapshot> worldSnapshot(String playerUuid, String sha256) {
            Optional<BlockTextureTokenService.WorldSnapshot> next = worldQueue.pollFirst();
            return next == null ? Optional.empty() : next;
        }

        @Override
        public Optional<BlockTextureTokenService.DraftSnapshot> draftSnapshot(
                String playerUuid, String draftId, String sha256) {
            Optional<BlockTextureTokenService.DraftSnapshot> next = draftQueue.pollFirst();
            return next == null ? Optional.empty() : next;
        }
    }

    // ------------------------------------------------------------------ loopback

    @Test
    void loopbackGuardAcceptsOnlyLiteralLoopback() {
        LoopbackGuard.requireLoopback(URI.create("http://127.0.0.1:8787"));
        LoopbackGuard.requireLoopback(URI.create("http://[::1]:8787"));
        LoopbackGuard.requireLoopback(URI.create("https://127.0.0.1:8787"));
        assertThrows(IllegalArgumentException.class,
                () -> LoopbackGuard.requireLoopback(URI.create("http://localhost:8787")));
        assertThrows(IllegalArgumentException.class,
                () -> LoopbackGuard.requireLoopback(URI.create("http://192.168.1.10:8787")));
        assertThrows(IllegalArgumentException.class,
                () -> LoopbackGuard.requireLoopback(URI.create("http://example.com:8787")));
        assertThrows(IllegalArgumentException.class,
                () -> LoopbackGuard.requireLoopback(URI.create("ftp://127.0.0.1:8787")));
        assertThrows(IllegalArgumentException.class,
                () -> LoopbackGuard.requireLoopback(URI.create("http://user@127.0.0.1:8787")));
        assertThrows(IllegalArgumentException.class,
                () -> new WorkerLoopbackClient(URI.create("http://10.0.0.5:9999"), "s",
                        new RecordingTransport(), Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class,
                () -> new GatewayTextureClient(URI.create("http://gw.example.com"), "s",
                        new RecordingTransport(), Duration.ofSeconds(5),
                        sha -> {}, sha -> null, draftId -> false));
    }

    // -------------------------------------------------------------------- worker

    @Test
    void workerGenerateAndCancelContract() throws Exception {
        RecordingTransport transport = new RecordingTransport();
        transport.responder = req -> new HttpTransportPort.Response(200,
                "{\"requestId\":\"req-1\",\"status\":\"SUCCEEDED\",\"previewSha256\":\"" + SHA
                        + "\",\"resolution\":\"R16\",\"pngBase64\":\"AAAA\"}");
        WorkerLoopbackClient client = new WorkerLoopbackClient(
                URI.create("http://127.0.0.1:8791"), "worker-secret", transport, Duration.ofSeconds(5));
        BlockPhysicsSpec physics = new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, false, BlockToolKind.ANY,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.IMMOVABLE);
        WorkerLoopbackClient.WorkerResult result = client.generate(new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", "playerkey-12345678", 0L, "a stone cube",
                BlockResolution.R16, physics, 9_999_999L)).join();
        assertEquals("SUCCEEDED", result.status());
        assertEquals(SHA, result.previewSha256());
        HttpTransportPort.Request sent = transport.requests.get(0);
        assertEquals("POST", sent.method());
        assertEquals("/v1/blockgen/generate", sent.uri().getPath());
        assertEquals("worker-secret", sent.headers().get(WorkerLoopbackClient.SECRET_HEADER));
        String body = new String(sent.body(), StandardCharsets.UTF_8);
        assertTrue(body.contains("\"playerKey\":\"playerkey-12345678\""));
        assertTrue(body.contains("\"physics\""));
        assertTrue(body.contains("\"renderLayer\":\"SOLID\""));
        assertTrue(body.contains("\"resolution\":\"R16\""));

        transport.responder = req -> new HttpTransportPort.Response(200,
                "{\"requestId\":\"req-1\",\"status\":\"CANCELLED\"}");
        WorkerLoopbackClient.WorkerResult cancelled = client.cancel("req-1", null).join();
        assertEquals("CANCELLED", cancelled.status());
        HttpTransportPort.Request cancelSent = transport.requests.get(1);
        assertEquals("/v1/blockgen/cancel", cancelSent.uri().getPath());
        assertTrue(new String(cancelSent.body(), StandardCharsets.UTF_8)
                .contains("\"reason\":\"user_cancel\""));
    }

    private static Duration durationField(Object target, String name) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (Duration) field.get(target);
    }

    @Test
    void workerClientTimeoutsAreThreeHundredSixtySeconds() throws Exception {
        // B-268d: Worker HTTP client cap is xhigh request deadline (340s) + 20s.
        assertEquals(360_000L, CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS);
        assertEquals(Duration.ofMillis(360_000L), WorkerLoopbackClient.DEFAULT_TIMEOUT);
        assertEquals(Duration.ofMillis(CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS),
                WorkerLoopbackClient.DEFAULT_TIMEOUT);

        // JdkHttpTransportPort no-arg default carries the same 360s cap.
        assertEquals(Duration.ofMillis(360_000L),
                durationField(new JdkHttpTransportPort(), "requestTimeout"));

        // The 2-arg WorkerLoopbackClient wires that default transport + timeout.
        WorkerLoopbackClient client = new WorkerLoopbackClient(
                URI.create("http://127.0.0.1:8791"), "worker-secret");
        assertEquals(Duration.ofMillis(360_000L), durationField(client, "timeout"));
        java.lang.reflect.Field transportField = WorkerLoopbackClient.class.getDeclaredField("transport");
        transportField.setAccessible(true);
        Object transport = transportField.get(client);
        assertTrue(transport instanceof JdkHttpTransportPort);
        assertEquals(Duration.ofMillis(360_000L), durationField(transport, "requestTimeout"));

        // Gateway timeout is unchanged (30s, not the Worker 360s envelope).
        assertEquals(Duration.ofSeconds(30), GatewayTextureClient.DEFAULT_TIMEOUT);
    }

    @Test
    void workerGenerateSendsEffortOnlyWhenPresentAndLegacyCtorIsNull() throws Exception {
        RecordingTransport transport = new RecordingTransport();
        transport.responder = req -> new HttpTransportPort.Response(200,
                "{\"requestId\":\"req-1\",\"status\":\"SUCCEEDED\"}");
        WorkerLoopbackClient client = new WorkerLoopbackClient(
                URI.create("http://127.0.0.1:8791"), "worker-secret", transport, Duration.ofSeconds(5));
        BlockPhysicsSpec physics = new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, false, BlockToolKind.ANY,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.IMMOVABLE);

        // Legacy 8-arg constructor: effort stays null (Worker CLI default applies).
        BlockGenDtos.GenerateRequest legacy = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", "playerkey-12345678", 0L, "a stone cube",
                BlockResolution.R16, physics, 9_999_999L);
        assertNull(legacy.effort());
        client.generate(legacy).join();
        String legacyBody = new String(transport.requests.get(0).body(), StandardCharsets.UTF_8);
        assertFalse(legacyBody.contains("\"effort\""),
                "effort null must not send an effort key: " + legacyBody);

        // Explicit effort is sent as its lowercase wire name; nothing else changes.
        BlockGenDtos.GenerateRequest withEffort = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", "playerkey-12345678", 0L, "a stone cube",
                BlockResolution.R16, physics, 9_999_999L, BlockGenEffort.HIGH);
        assertEquals(BlockGenEffort.HIGH, withEffort.effort());
        client.generate(withEffort).join();
        String effortBody = new String(transport.requests.get(1).body(), StandardCharsets.UTF_8);
        assertTrue(effortBody.contains("\"effort\":\"high\""), effortBody);

        @SuppressWarnings("unchecked")
        Map<String, Object> legacyMap = (Map<String, Object>) BlockWireProtocol.parseStrictJson(legacyBody);
        @SuppressWarnings("unchecked")
        Map<String, Object> effortMap = (Map<String, Object>) BlockWireProtocol.parseStrictJson(effortBody);
        assertFalse(legacyMap.containsKey("effort"));
        assertEquals("high", effortMap.get("effort"));
        Map<String, Object> stripped = new LinkedHashMap<>(effortMap);
        stripped.remove("effort");
        assertEquals(legacyMap, stripped, "existing fields must be unchanged when effort is added");
        assertEquals("req-1", stripped.get("requestId"));
        assertEquals("draft-1", stripped.get("draftId"));
        assertEquals("playerkey-12345678", stripped.get("playerKey"));
        assertEquals(0L, stripped.get("draftRev"));
        assertEquals("a stone cube", stripped.get("prompt"));
        assertEquals("R16", stripped.get("resolution"));
        assertEquals(9_999_999L, stripped.get("deadlineEpochMs"));
    }

    @Test
    void workerGenerateSendsItemCatalogOnlyWhenNonEmpty() throws Exception {
        RecordingTransport transport = new RecordingTransport();
        transport.responder = req -> new HttpTransportPort.Response(200,
                "{\"requestId\":\"req-1\",\"status\":\"SUCCEEDED\"}");
        WorkerLoopbackClient client = new WorkerLoopbackClient(
                URI.create("http://127.0.0.1:8791"), "worker-secret", transport, Duration.ofSeconds(5));
        BlockPhysicsSpec physics = new BlockPhysicsSpec(
                BlockRenderLayer.SOLID, 0, false, BlockToolKind.ANY,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.IMMOVABLE);
        List<ModelItemHint> catalog = List.of(
                new ModelItemHint("fugu_raid:t5_abyssal_lens", "Abyssal Lens", 0x112233),
                new ModelItemHint("fugu_raid:t5_ember_heart", "Ember Heart", 0xFF8800));

        // Legacy 8-arg constructor: catalog empty -> no itemCatalog key at all.
        BlockGenDtos.GenerateRequest legacy = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", "playerkey-12345678", 0L, "a stone cube",
                BlockResolution.R16, physics, 9_999_999L);
        assertTrue(legacy.itemCatalog().isEmpty());
        assertNull(legacy.effort());
        client.generate(legacy).join();
        String legacyBody = new String(transport.requests.get(0).body(), StandardCharsets.UTF_8);
        assertFalse(legacyBody.contains("\"itemCatalog\""),
                "empty itemCatalog must not send an itemCatalog key: " + legacyBody);
        @SuppressWarnings("unchecked")
        Map<String, Object> legacyMap = (Map<String, Object>) BlockWireProtocol.parseStrictJson(legacyBody);
        assertFalse(legacyMap.containsKey("itemCatalog"));
        assertEquals(Set.of("requestId", "draftId", "playerKey", "draftRev", "prompt",
                "resolution", "physics", "deadlineEpochMs"), legacyMap.keySet());

        // 9-arg (effort only): still no itemCatalog; baseline for the catalog comparison.
        BlockGenDtos.GenerateRequest withEffort = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", "playerkey-12345678", 0L, "a stone cube",
                BlockResolution.R16, physics, 9_999_999L, BlockGenEffort.HIGH);
        assertTrue(withEffort.itemCatalog().isEmpty());
        client.generate(withEffort).join();
        String effortBody = new String(transport.requests.get(1).body(), StandardCharsets.UTF_8);
        assertFalse(effortBody.contains("\"itemCatalog\""), effortBody);
        @SuppressWarnings("unchecked")
        Map<String, Object> effortMap = (Map<String, Object>) BlockWireProtocol.parseStrictJson(effortBody);
        assertFalse(effortMap.containsKey("itemCatalog"));
        assertEquals("high", effortMap.get("effort"));

        // Canonical 10-arg with effort + 2-item catalog: exact ids/names/colors, stable order.
        BlockGenDtos.GenerateRequest withCatalog = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", "playerkey-12345678", 0L, "a stone cube",
                BlockResolution.R16, physics, 9_999_999L, BlockGenEffort.HIGH, catalog);
        assertEquals(catalog, withCatalog.itemCatalog());
        client.generate(withCatalog).join();
        String catalogBody = new String(transport.requests.get(2).body(), StandardCharsets.UTF_8);
        assertTrue(catalogBody.contains("\"itemCatalog\""), catalogBody);
        @SuppressWarnings("unchecked")
        Map<String, Object> catalogMap = (Map<String, Object>) BlockWireProtocol.parseStrictJson(catalogBody);
        assertEquals("high", catalogMap.get("effort"));
        assertEquals(9_999_999L, catalogMap.get("deadlineEpochMs"));
        assertTrue(catalogMap.get("itemCatalog") instanceof List<?>);
        List<?> sentCatalog = (List<?>) catalogMap.get("itemCatalog");
        assertEquals(2, sentCatalog.size());
        for (int i = 0; i < catalog.size(); i++) {
            assertTrue(sentCatalog.get(i) instanceof Map<?, ?>);
            @SuppressWarnings("unchecked")
            Map<String, Object> entry = (Map<String, Object>) sentCatalog.get(i);
            assertEquals(Set.of("id", "name", "colorRgb"), entry.keySet());
            assertEquals(catalog.get(i).id(), entry.get("id"));
            assertEquals(catalog.get(i).name(), entry.get("name"));
            assertEquals((long) catalog.get(i).colorRgb(), entry.get("colorRgb"));
        }
        // Existing fields unchanged: stripping itemCatalog yields exactly the effort-only body.
        Map<String, Object> catalogStripped = new LinkedHashMap<>(catalogMap);
        catalogStripped.remove("itemCatalog");
        assertEquals(effortMap, catalogStripped,
                "existing fields must be unchanged when itemCatalog is added");
        assertEquals("req-1", catalogStripped.get("requestId"));
        assertEquals("draft-1", catalogStripped.get("draftId"));
        assertEquals("playerkey-12345678", catalogStripped.get("playerKey"));
        assertEquals(0L, catalogStripped.get("draftRev"));
        assertEquals("a stone cube", catalogStripped.get("prompt"));
        assertEquals("R16", catalogStripped.get("resolution"));

        // Canonical with null effort + catalog: catalog sent, effort key still absent.
        BlockGenDtos.GenerateRequest catalogNoEffort = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", "playerkey-12345678", 0L, "a stone cube",
                BlockResolution.R16, physics, 9_999_999L, null, catalog);
        client.generate(catalogNoEffort).join();
        String catalogNoEffortBody = new String(transport.requests.get(3).body(), StandardCharsets.UTF_8);
        @SuppressWarnings("unchecked")
        Map<String, Object> catalogNoEffortMap =
                (Map<String, Object>) BlockWireProtocol.parseStrictJson(catalogNoEffortBody);
        assertTrue(catalogNoEffortMap.containsKey("itemCatalog"), catalogNoEffortBody);
        assertFalse(catalogNoEffortMap.containsKey("effort"));
        Map<String, Object> noEffortStripped = new LinkedHashMap<>(catalogNoEffortMap);
        noEffortStripped.remove("itemCatalog");
        assertEquals(legacyMap, noEffortStripped);

        // Canonical with explicitly empty catalog: no itemCatalog key, body identical to effort-only.
        BlockGenDtos.GenerateRequest emptyCatalog = new BlockGenDtos.GenerateRequest(
                "req-1", "draft-1", "playerkey-12345678", 0L, "a stone cube",
                BlockResolution.R16, physics, 9_999_999L, BlockGenEffort.HIGH, List.of());
        client.generate(emptyCatalog).join();
        String emptyBody = new String(transport.requests.get(4).body(), StandardCharsets.UTF_8);
        assertFalse(emptyBody.contains("\"itemCatalog\""), emptyBody);
        @SuppressWarnings("unchecked")
        Map<String, Object> emptyMap = (Map<String, Object>) BlockWireProtocol.parseStrictJson(emptyBody);
        assertEquals(effortMap, emptyMap);
    }

    // ------------------------------------------------------------------- gateway

    @Test
    void gatewayEverPutBeforeSendAndSharedShaNoRewind() throws Exception {
        List<String> sequence = new ArrayList<>();
        RecordingTransport transport = new RecordingTransport(sequence);
        transport.responder = req -> new HttpTransportPort.Response(200,
                "{\"ok\":true,\"sha256\":\"" + SHA + "\",\"bytes\":4}");
        GatewayTextureClient client = new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "media-secret", transport, Duration.ofSeconds(5),
                sha -> sequence.add("ever-put"),
                sha -> "RESERVED_UNSENT",
                draftId -> true);
        GatewayTextureClient.GatewayResult put = client.putWorld(SHA, new byte[] {1, 2, 3, 4}).join();
        assertTrue(put.ok());
        assertEquals(List.of("ever-put", "send"), sequence,
                "ever_put_submitted must be recorded strictly before the PUT send");
        assertEquals("/v1/blocks/textures/world/" + SHA, transport.requests.get(0).uri().getPath());
        assertEquals("media-secret",
                transport.requests.get(0).headers().get(GatewayTextureClient.MEDIA_SECRET_HEADER));

        // Confirmed shared SHA: PUT refused, nothing recorded, nothing sent.
        List<String> sequence2 = new ArrayList<>();
        RecordingTransport transport2 = new RecordingTransport(sequence2);
        GatewayTextureClient confirmed = new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "media-secret", transport2, Duration.ofSeconds(5),
                sha -> sequence2.add("ever-put"),
                sha -> "UPLOADED_REFERENCED",
                draftId -> true);
        assertThrows(IllegalStateException.class, () -> confirmed.putWorld(SHA, new byte[] {1}));
        assertTrue(sequence2.isEmpty());
        assertTrue(transport2.requests.isEmpty());

        // PUT_UNKNOWN also refuses.
        GatewayTextureClient unknown = new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "media-secret", transport2, Duration.ofSeconds(5),
                sha -> sequence2.add("ever-put"), sha -> "PUT_UNKNOWN", draftId -> true);
        assertThrows(IllegalStateException.class, () -> unknown.putWorld(SHA, new byte[] {1}));
        assertTrue(transport2.requests.isEmpty());
    }

    @Test
    void gatewayDeleteRequiresPreparedTargetSet() throws Exception {
        RecordingTransport transport = new RecordingTransport();
        transport.responder = req -> new HttpTransportPort.Response(200, "{\"ok\":true,\"deleted\":true}");
        GatewayTextureClient unprepared = new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "s", transport, Duration.ofSeconds(5),
                sha -> {}, sha -> null, draftId -> false);
        assertThrows(IllegalStateException.class, () -> unprepared.deleteDraft("draft-1"));
        assertTrue(transport.requests.isEmpty(), "DELETE PRE unprepared must send nothing");

        GatewayTextureClient prepared = new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "s", transport, Duration.ofSeconds(5),
                sha -> {}, sha -> null, draftId -> true);
        GatewayTextureClient.GatewayResult deleted = prepared.deleteDraft("draft-1").join();
        assertTrue(deleted.ok());
        assertEquals("DELETE", transport.requests.get(0).method());
        assertEquals("/v1/blocks/textures/draft/draft-1", transport.requests.get(0).uri().getPath());

        // Draft PUT carries the owner header.
        prepared.putDraft("draft-1", SHA, new byte[] {9}, PLAYER).join();
        HttpTransportPort.Request draftPut = transport.requests.get(1);
        assertEquals(PLAYER, draftPut.headers().get(GatewayTextureClient.OWNER_HEADER));
        assertEquals("/v1/blocks/textures/draft/draft-1/" + SHA, draftPut.uri().getPath());
    }

    // --------------------------------------------------------------------- token

    private static BlockTextureTokenService.WorldSnapshot worldSnap(
            long projectionGen, Set<BlockTextureTokenService.Ground> grounds) {
        return new BlockTextureTokenService.WorldSnapshot(projectionGen, 3L, 5L, false, grounds, 2000L);
    }

    private static BlockTextureTokenService.DraftSnapshot draftSnap(boolean shaInHistory) {
        return new BlockTextureTokenService.DraftSnapshot(
                7L, 3L, false, true, true, shaInHistory, true, 2000L);
    }

    @Test
    void tokenWorldEligibilitySurvivingGroundAndVerification() {
        FakeEligibility eligibility = new FakeEligibility();
        // SUBSCRIBER lost between evaluation and signing, PUBLIC_CATALOG survives.
        eligibility.worldQueue.add(Optional.of(worldSnap(7L,
                EnumSet.of(BlockTextureTokenService.Ground.SUBSCRIBER,
                        BlockTextureTokenService.Ground.PUBLIC_CATALOG))));
        eligibility.worldQueue.add(Optional.of(worldSnap(7L,
                EnumSet.of(BlockTextureTokenService.Ground.PUBLIC_CATALOG))));
        BlockTextureTokenService service = new BlockTextureTokenService(
                "test-master-secret", "dep1", eligibility, () -> 1000L);

        BlockTextureTokenService.IssueResult issued = service.issueWorld(PLAYER, SHA);
        assertTrue(issued.issued(), issued.toString());
        assertEquals(Set.of(BlockTextureTokenService.Ground.PUBLIC_CATALOG), issued.grounds());
        assertEquals(1300L, issued.expiresEpochSec(), "min(now+300, gateway expiry)");
        assertTrue(issued.token().getBytes(StandardCharsets.UTF_8).length <= 640);
        BlockTextureTokenFormat.Result verified = service.verify(
                issued.token(), BlockTextureTokenFormat.SCOPE_WORLD, "", SHA, 1000L);
        assertTrue(verified.ok(), String.valueOf(verified.error()));
        assertEquals(PLAYER, verified.claims().orElseThrow().subject());
        // Tampered signature fails verification.
        BlockTextureTokenFormat.Result tampered = service.verify(
                issued.token() + "x", BlockTextureTokenFormat.SCOPE_WORLD, "", SHA, 1000L);
        assertFalse(tampered.ok());
    }

    @Test
    void tokenProjectionChangeAndNoGroundsAndUnknownRefused() {
        FakeEligibility eligibility = new FakeEligibility();
        BlockTextureTokenService service = new BlockTextureTokenService(
                "test-master-secret", "dep1", eligibility, () -> 1000L);

        eligibility.worldQueue.add(Optional.of(worldSnap(7L,
                EnumSet.of(BlockTextureTokenService.Ground.CREATOR))));
        eligibility.worldQueue.add(Optional.of(worldSnap(8L,
                EnumSet.of(BlockTextureTokenService.Ground.CREATOR))));
        BlockTextureTokenService.IssueResult changed = service.issueWorld(PLAYER, SHA);
        assertFalse(changed.issued());
        assertEquals(BlockTextureTokenService.Rejection.PROJECTION_CHANGED, changed.rejection());

        eligibility.worldQueue.add(Optional.of(worldSnap(7L, Set.of())));
        BlockTextureTokenService.IssueResult noGrounds = service.issueWorld(PLAYER, SHA);
        assertFalse(noGrounds.issued());
        assertEquals(BlockTextureTokenService.Rejection.NO_GROUNDS, noGrounds.rejection());

        eligibility.worldQueue.add(Optional.empty());
        BlockTextureTokenService.IssueResult unknown = service.issueWorld(PLAYER, SHA);
        assertFalse(unknown.issued());
        assertEquals(BlockTextureTokenService.Rejection.UNKNOWN_ELIGIBILITY, unknown.rejection());
    }

    @Test
    void tokenDraftHistoryGateBatchCapAndExpiryClamp() {
        FakeEligibility eligibility = new FakeEligibility();
        eligibility.draftQueue.add(Optional.of(draftSnap(true)));
        eligibility.draftQueue.add(Optional.of(draftSnap(true)));
        eligibility.draftQueue.add(Optional.of(draftSnap(false)));
        BlockTextureTokenService service = new BlockTextureTokenService(
                "test-master-secret", "dep1", eligibility, () -> 1000L);

        BlockTextureTokenService.IssueResult draft = service.issueDraft(PLAYER, "draft-1", SHA);
        assertTrue(draft.issued(), draft.toString());
        assertEquals(1300L, draft.expiresEpochSec());
        assertTrue(service.verify(draft.token(), BlockTextureTokenFormat.SCOPE_DRAFT,
                "draft-1", SHA, 1000L).ok());

        BlockTextureTokenService.IssueResult outsideHistory = service.issueDraft(PLAYER, "draft-1", SHA);
        assertFalse(outsideHistory.issued());
        assertEquals(BlockTextureTokenService.Rejection.FORBIDDEN_DRAFT, outsideHistory.rejection());

        assertThrows(IllegalArgumentException.class, () -> service.issueGrants(PLAYER,
                new ArrayList<>(java.util.Collections.nCopies(17,
                        new BlockTextureTokenService.TokenRequest("world", "", SHA)))));
    }

    // ------------------------------------------------- Fix-3: mandatory guards + re-read binding

    @Test
    void gatewayGuardPortsAreMandatory() {
        RecordingTransport transport = new RecordingTransport();
        assertThrows(NullPointerException.class, () -> new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "s", transport, Duration.ofSeconds(5),
                null, sha -> null, draftId -> true));
        assertThrows(NullPointerException.class, () -> new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "s", transport, Duration.ofSeconds(5),
                sha -> {}, null, draftId -> true));
        assertThrows(NullPointerException.class, () -> new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "s", transport, Duration.ofSeconds(5),
                sha -> {}, sha -> null, null));
        assertTrue(transport.requests.isEmpty());
    }

    @Test
    void tokenWorldReReadExpiryLapseRefused() {
        FakeEligibility eligibility = new FakeEligibility();
        eligibility.worldQueue.add(Optional.of(new BlockTextureTokenService.WorldSnapshot(
                7L, 3L, 5L, false, EnumSet.of(BlockTextureTokenService.Ground.CREATOR), 2000L)));
        // Gateway expiry moved into the past between first read and re-read.
        eligibility.worldQueue.add(Optional.of(new BlockTextureTokenService.WorldSnapshot(
                7L, 3L, 5L, false, EnumSet.of(BlockTextureTokenService.Ground.CREATOR), 900L)));
        BlockTextureTokenService service = new BlockTextureTokenService(
                "test-master-secret", "dep1", eligibility, () -> 1000L);
        BlockTextureTokenService.IssueResult result = service.issueWorld(PLAYER, SHA);
        assertFalse(result.issued());
        assertEquals(BlockTextureTokenService.Rejection.EXPIRED, result.rejection());
    }

    @Test
    void tokenDraftReReadExpiryLapseRefused() {
        FakeEligibility eligibility = new FakeEligibility();
        eligibility.draftQueue.add(Optional.of(draftSnap(true)));
        eligibility.draftQueue.add(Optional.of(new BlockTextureTokenService.DraftSnapshot(
                7L, 3L, false, true, true, true, true, 900L)));
        BlockTextureTokenService service = new BlockTextureTokenService(
                "test-master-secret", "dep1", eligibility, () -> 1000L);
        BlockTextureTokenService.IssueResult result = service.issueDraft(PLAYER, "draft-1", SHA);
        assertFalse(result.issued());
        assertEquals(BlockTextureTokenService.Rejection.EXPIRED, result.rejection());
    }

    @Test
    void tokenDispatcherBoundConnectionEpochMustMatch() {
        FakeEligibility eligibility = new FakeEligibility();
        BlockTextureTokenService service = new BlockTextureTokenService(
                "test-master-secret", "dep1", eligibility, () -> 1000L);

        // World: snapshot epoch 3, dispatcher expects 99 -> refused; expects 3 -> issued with binding.
        eligibility.worldQueue.add(Optional.of(worldSnap(7L,
                EnumSet.of(BlockTextureTokenService.Ground.CREATOR))));
        eligibility.worldQueue.add(Optional.of(worldSnap(7L,
                EnumSet.of(BlockTextureTokenService.Ground.CREATOR))));
        assertFalse(service.issueWorld(PLAYER, SHA, 99L).issued());
        eligibility.worldQueue.add(Optional.of(worldSnap(7L,
                EnumSet.of(BlockTextureTokenService.Ground.CREATOR))));
        eligibility.worldQueue.add(Optional.of(worldSnap(7L,
                EnumSet.of(BlockTextureTokenService.Ground.CREATOR))));
        BlockTextureTokenService.IssueResult world = service.issueWorld(PLAYER, SHA, 3L);
        assertTrue(world.issued(), world.toString());
        assertEquals(3L, world.connectionEpoch());
        assertEquals(5L, world.subscriptionEpoch());

        // Draft: same binding rule on the draft snapshot connection epoch.
        eligibility.draftQueue.add(Optional.of(draftSnap(true)));
        eligibility.draftQueue.add(Optional.of(draftSnap(true)));
        assertFalse(service.issueDraft(PLAYER, "draft-1", SHA, 99L).issued());
        eligibility.draftQueue.add(Optional.of(draftSnap(true)));
        eligibility.draftQueue.add(Optional.of(draftSnap(true)));
        BlockTextureTokenService.IssueResult draft = service.issueDraft(PLAYER, "draft-1", SHA, 3L);
        assertTrue(draft.issued(), draft.toString());
        assertEquals(3L, draft.connectionEpoch());
    }
}
