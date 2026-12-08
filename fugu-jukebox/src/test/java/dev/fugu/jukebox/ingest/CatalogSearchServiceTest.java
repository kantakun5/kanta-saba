package dev.fugu.jukebox.ingest;

import dev.fugu.jukebox.cmd.JukeboxCommand;
import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SearchSource;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.security.UrlSafety;
import dev.fugu.jukebox.net.ProtocolAuthRouter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class CatalogSearchServiceTest {
    private static final UrlSafety.DnsResolver FAKE_PUBLIC_DNS = host ->
            new InetAddress[]{InetAddress.getByAddress(host, new byte[]{(byte) 93, (byte) 184, (byte) 216, 34})};

    private static JukeboxConfig minimalConfig(Path dir) {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("media.mode", "STANDALONE");
        yml.set("media.shared-secret", "test-secret-key-0123456789abcdef");
        yml.set("media.standalone.http-port", 18899);
        yml.set("ingest.max-duration-seconds", 900);
        return JukeboxConfig.fromBukkit(yml, dir);
    }

    @Test
    void appleAndYoutubeCatalogSearchesAndRateLimitsWork(@TempDir Path dir) throws Exception {
        JukeboxConfig cfg = minimalConfig(dir);
        String itunesJson = "{\"resultCount\":1,\"results\":[{\"trackId\":424968468,\"trackName\":\"Sweden\",\"artistName\":\"C418\",\"collectionName\":\"Minecraft\",\"trackTimeMillis\":215000,\"trackViewUrl\":\"https://music.apple.com/jp/album/sweden/424968465?i=424968468\",\"artworkUrl100\":\"https://is1-ssl.mzstatic.com/image/thumb/a/100x100bb.jpg\"}]}";
        String ytNdjson = "{\"id\":\"aBkTkxKDduc\",\"title\":\"C418 - Sweden\",\"uploader\":\"C418\",\"duration\":216,\"is_live\":false}";

        try (ExternalMetadataResolver resolver = new ExternalMetadataResolver((uri, t) -> {
            assertEquals("itunes.apple.com", uri.getHost());
            assertTrue(uri.getRawQuery().contains("term=C418"));
            byte[] data = itunesJson.getBytes(StandardCharsets.UTF_8);
            return new ExternalMetadataResolver.HttpResponseData(200, "", new ByteArrayInputStream(data), data.length);
        }, FAKE_PUBLIC_DNS);
             CatalogSearchService svc = new CatalogSearchService(cfg, resolver, (q, lim, dl, c) -> ytNdjson, null)) {

            UUID player = UUID.randomUUID();

            // Apple search
            CountDownLatch l1 = new CountDownLatch(1);
            AtomicReference<CatalogSearchService.SearchResponse> r1 = new AtomicReference<>();
            svc.searchAsync(player, SearchSource.APPLE, "C418 Sweden", 8, resp -> {
                r1.set(resp);
                l1.countDown();
            });
            assertTrue(l1.await(5, TimeUnit.SECONDS));
            assertTrue(r1.get().ok());
            assertEquals(1, r1.get().items().size());
            assertEquals("Sweden", r1.get().items().get(0).title());
            assertTrue(r1.get().items().get(0).coverUrl().endsWith("/200x200bb.jpg"));

            // YouTube search
            CountDownLatch l2 = new CountDownLatch(1);
            AtomicReference<CatalogSearchService.SearchResponse> r2 = new AtomicReference<>();
            svc.searchAsync(player, SearchSource.YOUTUBE, "C418 Sweden", 8, resp -> {
                r2.set(resp);
                l2.countDown();
            });
            assertTrue(l2.await(5, TimeUnit.SECONDS));
            assertTrue(r2.get().ok());
            assertEquals(1, r2.get().items().size());
            assertEquals("https://www.youtube.com/watch?v=aBkTkxKDduc", r2.get().items().get(0).url());

            // Rate limit triggers after 10 calls within 60s
            for (int i = 0; i < 8; i++) {
                CountDownLatch l = new CountDownLatch(1);
                svc.searchAsync(player, SearchSource.APPLE, "C418", 5, resp -> l.countDown());
                assertTrue(l.await(5, TimeUnit.SECONDS));
            }
            AtomicReference<CatalogSearchService.SearchResponse> limited = new AtomicReference<>();
            svc.searchAsync(player, SearchSource.APPLE, "C418", 5, limited::set);
            assertNotNull(limited.get());
            assertFalse(limited.get().ok());
            assertTrue(limited.get().error().contains("多すぎ"));
        }
    }

    @Test
    void multiSearchArgsAndProtocolRouterAndCommandTabNormalization() {
        List<String> args = IngestPolicy.buildMultiSearchMetadataArgs(
                "yt-dlp.exe", "http://127.0.0.1:9999", "C418 Sweden", 25
        );
        assertTrue(args.contains("--flat-playlist"));
        assertTrue(args.contains("--no-cookies-from-browser"));
        assertEquals("--", args.get(args.size() - 2));
        assertEquals("ytsearch10:C418 Sweden", args.get(args.size() - 1));
        assertThrows(IllegalArgumentException.class, () ->
                IngestPolicy.buildMultiSearchMetadataArgs("yt-dlp", "http://127.0.0.1:9999", "--exec evil", 5));

        UUID actor = UUID.randomUUID();
        ProtocolAuthRouter.AuthOracle allowAll = new ProtocolAuthRouter.AuthOracle() {
            @Override public boolean canControlInstance(UUID a, boolean adm, UUID id) { return true; }
            @Override public boolean canInteractBlock(UUID a, boolean adm, String act, String w, int x, int y, int z) { return true; }
            @Override public boolean canViewCoverHash(UUID a, String h) { return true; }
            @Override public boolean canGrabTrack(UUID a, boolean adm, String sid, UUID target) { return true; }
        };
        ProtocolAuthRouter router = new ProtocolAuthRouter(allowAll, (u, adm, env) -> {});

        byte[] okSearch = JukeboxProtocol.encodeEnvelope(
                JukeboxProtocol.OP_CATALOG_SEARCH,
                Map.of("requestId", "r1", "source", "APPLE", "query", "C418", "limit", 8)
        );
        assertTrue(router.route(actor, false, okSearch, 1000L).accepted());

        byte[] badSource = JukeboxProtocol.encodeEnvelope(
                JukeboxProtocol.OP_CATALOG_SEARCH,
                Map.of("source", "EVIL", "query", "C418")
        );
        assertEquals(ProtocolAuthRouter.RejectCode.INVALID_ARGS, router.route(actor, false, badSource, 1001L).rejectCode());

        byte[] okIngestSearch = JukeboxProtocol.encodeEnvelope(
                JukeboxProtocol.OP_INGEST_SEARCH,
                Map.of("title", "Sweden", "artist", "C418", "autoPlay", true)
        );
        assertTrue(router.route(actor, false, okIngestSearch, 1002L).accepted());

        byte[] okIngestUrlAutoPlay = JukeboxProtocol.encodeEnvelope(
                "INGEST_URL",
                Map.of("url", "https://www.youtube.com/watch?v=aBkTkxKDduc", "playlist", false, "autoPlay", true)
        );
        assertTrue(router.route(actor, false, okIngestUrlAutoPlay, 1003L).accepted());

        assertEquals("discover", JukeboxCommand.normalizeUiTab("search"));
        assertEquals("discover", JukeboxCommand.normalizeUiTab("discover"));
        assertEquals("discover", JukeboxCommand.normalizeUiTab("sub"));
        assertEquals("discover", JukeboxCommand.normalizeUiTab("4"));
    }

    @Test
    void disconnectDoesNotBypassSearchRateLimit(@TempDir Path dir) throws Exception {
        JukeboxConfig cfg = minimalConfig(dir);
        byte[] emptyBytes = "{\"resultCount\":0,\"results\":[]}".getBytes(StandardCharsets.UTF_8);
        UUID player = UUID.randomUUID();
        try (ExternalMetadataResolver stubMeta = new ExternalMetadataResolver(
                (uri, t) -> new ExternalMetadataResolver.HttpResponseData(200, "", new ByteArrayInputStream(emptyBytes), emptyBytes.length),
                FAKE_PUBLIC_DNS);
             CatalogSearchService svc = new CatalogSearchService(cfg, stubMeta, (q, lim, dl, ct) -> "", null)) {
            for (int i = 0; i < CatalogSearchService.RATE_LIMIT_PER_MIN; i++) {
                java.util.concurrent.CompletableFuture<CatalogSearchService.SearchResponse> cf =
                        new java.util.concurrent.CompletableFuture<>();
                svc.searchAsync(player, SearchSource.APPLE, "C418", 5, cf::complete);
                assertTrue(cf.join().ok());
            }
            // Reconnect / clearPlayer must NOT reset unexpired rate limit
            svc.clearPlayer(player);
            java.util.concurrent.CompletableFuture<CatalogSearchService.SearchResponse> over =
                    new java.util.concurrent.CompletableFuture<>();
            svc.searchAsync(player, SearchSource.APPLE, "C418", 5, over::complete);
            assertFalse(over.join().ok());
        }
    }
}
