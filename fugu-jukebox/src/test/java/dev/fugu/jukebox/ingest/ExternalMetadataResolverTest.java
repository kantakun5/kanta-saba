package dev.fugu.jukebox.ingest;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.ClassifiedUrl;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.ResolvedCollection;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.SourceKind;
import dev.fugu.jukebox.core.security.SafeEgressProxy;
import dev.fugu.jukebox.core.security.UrlSafety;
import dev.fugu.jukebox.cover.CoverArtService;
import dev.fugu.jukebox.store.LibraryStore;
import dev.fugu.jukebox.store.QuotaManager;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ExternalMetadataResolverTest {
    private static final UrlSafety.DnsResolver FAKE_PUBLIC_DNS = host ->
            new InetAddress[]{InetAddress.getByAddress(host, new byte[]{(byte) 93, (byte) 184, (byte) 216, 34})};

    private static final UrlSafety.DnsResolver LOOPBACK_DNS = host ->
            new InetAddress[]{InetAddress.getByAddress(host, new byte[]{127, 0, 0, 1})};

    private static final UrlSafety.DnsResolver PRIVATE_IP_DNS = host ->
            new InetAddress[]{InetAddress.getByAddress(host, new byte[]{10, 0, 0, 5})};

    @Test
    void blocksSsrfHostsPrivateIpsAndDisallowedRedirects() throws Exception {
        long deadline = System.currentTimeMillis() + 30_000L;
        ProcessTreeRunner.CancellationToken cancel = new ProcessTreeRunner.CancellationToken();

        // 1. Disallowed host never reaches fetcher
        AtomicInteger calls = new AtomicInteger(0);
        ExternalMetadataResolver resolver = new ExternalMetadataResolver((uri, t) -> {
            calls.incrementAndGet();
            return new ExternalMetadataResolver.HttpResponseData(200, "", new ByteArrayInputStream(new byte[0]), 0);
        }, FAKE_PUBLIC_DNS);
        assertNull(resolver.fetchTextSafe("https://evil.example.com/payload", deadline, cancel));
        assertEquals(0, calls.get());

        // 2. DNS resolving to 127.0.0.1 or 10.0.0.5 is blocked
        ExternalMetadataResolver loopbackResolver = new ExternalMetadataResolver((uri, t) -> {
            calls.incrementAndGet();
            return new ExternalMetadataResolver.HttpResponseData(200, "", new ByteArrayInputStream(new byte[0]), 0);
        }, LOOPBACK_DNS);
        assertNull(loopbackResolver.fetchTextSafe("https://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC", deadline, cancel));
        assertEquals(0, calls.get());

        ExternalMetadataResolver privateResolver = new ExternalMetadataResolver((uri, t) -> {
            calls.incrementAndGet();
            return new ExternalMetadataResolver.HttpResponseData(200, "", new ByteArrayInputStream(new byte[0]), 0);
        }, PRIVATE_IP_DNS);
        assertNull(privateResolver.fetchTextSafe("https://itunes.apple.com/lookup?id=12345", deadline, cancel));
        assertEquals(0, calls.get());

        // 3. Redirect to non-allowlisted host is blocked before second request
        AtomicInteger redirectCalls = new AtomicInteger(0);
        ExternalMetadataResolver badRedirect = new ExternalMetadataResolver((uri, t) -> {
            redirectCalls.incrementAndGet();
            return new ExternalMetadataResolver.HttpResponseData(302, "https://evil.example.com/steal", InputStream.nullInputStream(), 0);
        }, FAKE_PUBLIC_DNS);
        assertNull(badRedirect.fetchTextSafe("https://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC", deadline, cancel));
        assertEquals(1, redirectCalls.get());

        // 4. Redirect within allowlist (<= 2 hops) succeeds; > 2 hops rejected
        ExternalMetadataResolver okRedirect = new ExternalMetadataResolver((uri, t) -> {
            if (uri.getPath().contains("hop1")) {
                return new ExternalMetadataResolver.HttpResponseData(302, "https://open.spotify.com/embed/track/final", InputStream.nullInputStream(), 0);
            }
            byte[] ok = "ok-body".getBytes(StandardCharsets.UTF_8);
            return new ExternalMetadataResolver.HttpResponseData(200, "", new ByteArrayInputStream(ok), ok.length);
        }, FAKE_PUBLIC_DNS);
        assertEquals("ok-body", okRedirect.fetchTextSafe("https://open.spotify.com/hop1", deadline, cancel));

        ExternalMetadataResolver tooManyRedirects = new ExternalMetadataResolver((uri, t) ->
                new ExternalMetadataResolver.HttpResponseData(302, "https://open.spotify.com/next", InputStream.nullInputStream(), 0),
                FAKE_PUBLIC_DNS);
        assertNull(tooManyRedirects.fetchTextSafe("https://open.spotify.com/start", deadline, cancel));
    }

    @Test
    void enforcesTwoMibBodyCap() throws Exception {
        long deadline = System.currentTimeMillis() + 30_000L;
        ProcessTreeRunner.CancellationToken cancel = new ProcessTreeRunner.CancellationToken();

        // Content-Length header > 2 MiB rejected immediately
        ExternalMetadataResolver headerTooBig = new ExternalMetadataResolver((uri, t) ->
                new ExternalMetadataResolver.HttpResponseData(
                        200, "", new ByteArrayInputStream(new byte[16]), ExternalMetadataResolver.MAX_BODY_BYTES + 1L
                ), FAKE_PUBLIC_DNS);
        assertNull(headerTooBig.fetchTextSafe("https://open.spotify.com/embed/track/abc1234567", deadline, cancel));

        // Streaming body > 2 MiB without Content-Length rejected cleanly
        byte[] oversized = new byte[ExternalMetadataResolver.MAX_BODY_BYTES + 1024];
        ExternalMetadataResolver streamTooBig = new ExternalMetadataResolver((uri, t) ->
                new ExternalMetadataResolver.HttpResponseData(
                        200, "", new ByteArrayInputStream(oversized), -1L
                ), FAKE_PUBLIC_DNS);
        assertNull(streamTooBig.fetchTextSafe("https://open.spotify.com/embed/track/abc1234567", deadline, cancel));
    }

    @Test
    void resolvesSpotifyAndAppleMetadataWithMockFetcher() throws Exception {
        long deadline = System.currentTimeMillis() + 30_000L;
        ProcessTreeRunner.CancellationToken cancel = new ProcessTreeRunner.CancellationToken();

        ExternalMetadataResolver resolver = new ExternalMetadataResolver((uri, t) -> {
            String path = uri.getPath();
            String query = uri.getRawQuery() == null ? "" : uri.getRawQuery();
            String body;
            if (path.startsWith("/embed/track/fallback12345")) {
                body = "<html><body>no metadata</body></html>";
            } else if (path.startsWith("/oembed")) {
                body = "{\"title\":\"Fallback Song\",\"author_name\":\"Fallback Artist\",\"thumbnail_url\":\"https://i.scdn.co/image/fallback\"}";
            } else if (path.startsWith("/embed/track/")) {
                body = "<html><script id=\"__NEXT_DATA__\" type=\"application/json\">"
                        + "{\"props\":{\"pageProps\":{\"state\":{\"data\":{\"entity\":{\"name\":\"Tracing\",\"artists\":[{\"name\":\"YOASOBI\"}],\"duration\":240000}}}}}}</script></html>";
            } else if (path.startsWith("/embed/playlist/")) {
                body = "<html><script id=\"__NEXT_DATA__\" type=\"application/json\">"
                        + "{\"props\":{\"pageProps\":{\"state\":{\"data\":{\"entity\":{\"name\":\"Chill Vibes\",\"trackList\":[{\"title\":\"Track A\",\"subtitle\":\"Artist A\",\"duration\":180000,\"uri\":\"spotify:track:trk0000000001\"}]}}}}}}</script></html>";
            } else if (uri.getHost().equals("itunes.apple.com") && query.contains("id=987654321")) {
                body = "{\"resultCount\":1,\"results\":[{\"wrapperType\":\"track\",\"kind\":\"song\",\"trackId\":987654321,\"trackName\":\"Apple Song\",\"artistName\":\"Apple Artist\",\"collectionName\":\"Apple Album\",\"trackTimeMillis\":195000,\"artworkUrl100\":\"https://is1-ssl.mzstatic.com/100x100bb.jpg\"}]}";
            } else if (uri.getHost().equals("itunes.apple.com") && query.contains("id=1440857781")) {
                body = "{\"resultCount\":3,\"results\":["
                        + "{\"wrapperType\":\"collection\",\"collectionName\":\"Best Album\",\"artworkUrl100\":\"https://is1-ssl.mzstatic.com/100x100bb.jpg\"},"
                        + "{\"wrapperType\":\"track\",\"kind\":\"song\",\"trackId\":1001,\"trackName\":\"First\",\"artistName\":\"Band\",\"trackTimeMillis\":150000},"
                        + "{\"wrapperType\":\"track\",\"kind\":\"song\",\"trackId\":1002,\"trackName\":\"Second\",\"artistName\":\"Band\",\"trackTimeMillis\":160000}]}";
            } else if (uri.getHost().equals("music.apple.com") && path.contains("pl.u-123456")) {
                body = "<html><script type=\"application/ld+json\">"
                        + "{\"@type\":\"MusicPlaylist\",\"name\":\"J-Pop Mix\",\"track\":[{\"name\":\"KICK BACK\",\"byArtist\":{\"name\":\"Kenshi Yonezu\"},\"duration\":\"PT3M13S\"}]}"
                        + "</script></html>";
            } else {
                return new ExternalMetadataResolver.HttpResponseData(404, "", InputStream.nullInputStream(), 0);
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            return new ExternalMetadataResolver.HttpResponseData(200, "", new ByteArrayInputStream(bytes), bytes.length);
        }, FAKE_PUBLIC_DNS);

        ClassifiedUrl spTrack = ExternalMusicUrlParser.classify("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC");
        ResolvedCollection spTrackRes = resolver.resolve(spTrack, 50, deadline, cancel);
        assertEquals("Tracing", spTrackRes.tracks().get(0).title());

        ClassifiedUrl spFallback = new ClassifiedUrl(SourceKind.SPOTIFY_TRACK, "fallback12345", "", "", "https://open.spotify.com/track/fallback12345");
        ResolvedCollection spFallbackRes = resolver.resolve(spFallback, 50, deadline, cancel);
        assertEquals("Fallback Song", spFallbackRes.tracks().get(0).title());
        assertEquals("Fallback Artist", spFallbackRes.tracks().get(0).artist());

        ClassifiedUrl spPlaylist = ExternalMusicUrlParser.classify("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M");
        ResolvedCollection spPlaylistRes = resolver.resolve(spPlaylist, 50, deadline, cancel);
        assertEquals("Chill Vibes", spPlaylistRes.collectionTitle());
        assertEquals(1, spPlaylistRes.tracks().size());

        ClassifiedUrl apSong = ExternalMusicUrlParser.classify("https://music.apple.com/jp/song/s/987654321");
        ResolvedCollection apSongRes = resolver.resolve(apSong, 50, deadline, cancel);
        assertEquals("Apple Song", apSongRes.tracks().get(0).title());
        assertEquals("https://is1-ssl.mzstatic.com/600x600bb.jpg", apSongRes.tracks().get(0).coverUrl());

        ClassifiedUrl apAlbum = ExternalMusicUrlParser.classify("https://music.apple.com/jp/album/a/1440857781");
        ResolvedCollection apAlbumRes = resolver.resolve(apAlbum, 50, deadline, cancel);
        assertEquals("Best Album", apAlbumRes.collectionTitle());
        assertEquals(2, apAlbumRes.tracks().size());

        ClassifiedUrl apPl = ExternalMusicUrlParser.classify("https://music.apple.com/jp/playlist/p/pl.u-123456");
        ResolvedCollection apPlRes = resolver.resolve(apPl, 50, deadline, cancel);
        assertEquals("J-Pop Mix", apPlRes.collectionTitle());
        assertEquals("KICK BACK", apPlRes.tracks().get(0).title());
    }

    @Test
    void buildSearchMetadataArgsAndDefaultConfigAllowlistAreHardened(@TempDir Path tempDir) {
        List<String> args = IngestPolicy.buildSearchMetadataArgs("yt-dlp", "http://127.0.0.1:9999", "YOASOBI - Idol");
        assertTrue(args.contains("--ignore-config"));
        assertTrue(args.contains("--no-exec"));
        assertTrue(args.contains("--no-cookies"));
        assertTrue(args.contains("--no-playlist"));
        assertTrue(args.contains("--proxy"));
        assertEquals("--", args.get(args.size() - 2));
        assertEquals("ytsearch1:YOASOBI - Idol", args.get(args.size() - 1));

        assertThrows(IllegalArgumentException.class,
                () -> IngestPolicy.buildSearchMetadataArgs("yt-dlp", "http://127.0.0.1:9999", "--exec=calc"));
        assertThrows(IllegalArgumentException.class,
                () -> IngestPolicy.buildSearchMetadataArgs("yt-dlp", "http://127.0.0.1:9999", "  -flag"));
        assertThrows(IllegalArgumentException.class,
                () -> IngestPolicy.buildSearchMetadataArgs("yt-dlp", "http://127.0.0.1:9999", "bad\nquery"));
        assertThrows(IllegalArgumentException.class,
                () -> IngestPolicy.buildSearchMetadataArgs("yt-dlp", "http://127.0.0.1:9999", "a".repeat(141)));
        assertThrows(IllegalArgumentException.class,
                () -> IngestPolicy.buildSearchMetadataArgs("yt-dlp", "http://127.0.0.1:9999", "   "));

        JukeboxConfig cfg = JukeboxConfig.fromBukkit(new YamlConfiguration(), tempDir);
        assertTrue(cfg.allowedHosts().contains("youtube.com"));
        assertTrue(cfg.allowedHosts().contains("open.spotify.com"));
        assertTrue(cfg.allowedHosts().contains("music.apple.com"));
        assertEquals(8, cfg.allowedHosts().size());
    }

    @Test
    void strictMetadataUriBlocksNonHttpsNon443SubdomainsAndPrivateRedirects() throws Exception {
        long deadline = System.currentTimeMillis() + 30_000L;
        ProcessTreeRunner.CancellationToken cancel = new ProcessTreeRunner.CancellationToken();

        AtomicInteger calls = new AtomicInteger(0);
        ExternalMetadataResolver resolver = new ExternalMetadataResolver((uri, t) -> {
            calls.incrementAndGet();
            return new ExternalMetadataResolver.HttpResponseData(200, "", new ByteArrayInputStream(new byte[0]), 0);
        }, FAKE_PUBLIC_DNS);

        // Non-HTTPS, non-443 port, and subdomain of allowlisted host must be rejected before fetcher
        assertNull(resolver.fetchTextSafe("http://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC", deadline, cancel));
        assertNull(resolver.fetchTextSafe("https://open.spotify.com:8443/embed/track/4uLU6hMCjMI75M1A2tKUQC", deadline, cancel));
        assertNull(resolver.fetchTextSafe("https://sub.open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC", deadline, cancel));
        assertNull(resolver.fetchTextSafe("https://evil.music.apple.com/jp/playlist/p/pl.u-1", deadline, cancel));
        assertEquals(0, calls.get());

        // Redirect downgrade to HTTP, non-443, subdomain, or private IP blocked before 2nd hop
        List<String> badTargets = List.of(
                "http://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC",
                "https://open.spotify.com:8443/embed/track/4uLU6hMCjMI75M1A2tKUQC",
                "https://sub.open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC"
        );
        for (String target : badTargets) {
            AtomicInteger hopCalls = new AtomicInteger(0);
            ExternalMetadataResolver redirector = new ExternalMetadataResolver((uri, t) -> {
                hopCalls.incrementAndGet();
                return new ExternalMetadataResolver.HttpResponseData(302, target, InputStream.nullInputStream(), 0);
            }, FAKE_PUBLIC_DNS);
            assertNull(redirector.fetchTextSafe("https://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC", deadline, cancel));
            assertEquals(1, hopCalls.get(), "Blocked redirect target should never invoke hop 2: " + target);
        }

        // Redirect to host whose DNS resolves to private IP is blocked on hop 2
        AtomicInteger privateHopCalls = new AtomicInteger(0);
        UrlSafety.DnsResolver splitDns = host -> "itunes.apple.com".equalsIgnoreCase(host)
                ? new InetAddress[]{InetAddress.getByAddress(host, new byte[]{10, 0, 0, 9})}
                : new InetAddress[]{InetAddress.getByAddress(host, new byte[]{(byte) 93, (byte) 184, (byte) 216, 34})};
        ExternalMetadataResolver privateHopRedirector = new ExternalMetadataResolver((uri, t) -> {
            privateHopCalls.incrementAndGet();
            return new ExternalMetadataResolver.HttpResponseData(302, "https://itunes.apple.com/lookup?id=12345", InputStream.nullInputStream(), 0);
        }, splitDns);
        assertNull(privateHopRedirector.fetchTextSafe("https://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC", deadline, cancel));
        assertEquals(1, privateHopCalls.get());
    }

    @Test
    void enforcesDeadlineTimeoutAndCancellationAndAutoCloseLifecycle() throws Exception {
        ProcessTreeRunner.CancellationToken activeCancel = new ProcessTreeRunner.CancellationToken();

        // 1. Expired deadline before oEmbed fallback throws IngestTimeoutException
        long soonDeadline = System.currentTimeMillis() + 60L;
        ExternalMetadataResolver oembedTimeoutResolver = new ExternalMetadataResolver((uri, t) -> {
            if (uri.getPath().startsWith("/embed/track/")) {
                Thread.sleep(75L);
                byte[] html = "<html><body>empty</body></html>".getBytes(StandardCharsets.UTF_8);
                return new ExternalMetadataResolver.HttpResponseData(200, "", new ByteArrayInputStream(html), html.length);
            }
            fail("oEmbed fallback should not run after deadline expires");
            return null;
        }, FAKE_PUBLIC_DNS);
        ClassifiedUrl spTrack = ExternalMusicUrlParser.classify("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC");
        assertThrows(YtDlpIngestService.IngestTimeoutException.class,
                () -> oembedTimeoutResolver.resolve(spTrack, 50, soonDeadline, activeCancel));

        // 2. Blocking streaming read interrupted by deadline throws IngestTimeoutException
        InputStream hangingStream = new InputStream() {
            @Override
            public int read() throws IOException {
                try {
                    Thread.sleep(5_000L);
                } catch (InterruptedException e) {
                    throw new IOException("interrupted", e);
                }
                return -1;
            }
        };
        ExternalMetadataResolver slowBodyResolver = new ExternalMetadataResolver(
                (uri, t) -> new ExternalMetadataResolver.HttpResponseData(200, "", hangingStream, -1L),
                FAKE_PUBLIC_DNS
        );
        assertThrows(YtDlpIngestService.IngestTimeoutException.class,
                () -> slowBodyResolver.fetchTextSafe(
                        "https://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC",
                        System.currentTimeMillis() + 80L,
                        activeCancel));
        assertFalse(Thread.currentThread().isInterrupted(), "Caller thread must not retain stray interrupt after read timeout");

        // 3. CancellationToken cancels in-flight fetch cleanly
        ProcessTreeRunner.CancellationToken cancel = new ProcessTreeRunner.CancellationToken();
        CountDownLatch entered = new CountDownLatch(1);
        ExternalMetadataResolver cancelResolver = new ExternalMetadataResolver((uri, t) -> {
            entered.countDown();
            Thread.sleep(5_000L);
            return new ExternalMetadataResolver.HttpResponseData(200, "", InputStream.nullInputStream(), 0);
        }, FAKE_PUBLIC_DNS);
        Thread canceller = new Thread(() -> {
            try {
                if (entered.await(2, TimeUnit.SECONDS)) {
                    Thread.sleep(30L);
                    cancel.cancel();
                }
            } catch (InterruptedException ignored) {
            }
        });
        canceller.setDaemon(true);
        canceller.start();
        assertNull(cancelResolver.fetchTextSafe(
                "https://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC",
                System.currentTimeMillis() + 5_000L,
                cancel));
        canceller.join(2_000L);

        // 4. Production constructor (SafeEgressProxy, DnsResolver) closes cleanly and returns null after close()
        try (SafeEgressProxy proxy = new SafeEgressProxy(Set.of("open.spotify.com"), FAKE_PUBLIC_DNS, 5_000);
             ExternalMetadataResolver prodResolver = new ExternalMetadataResolver(proxy, FAKE_PUBLIC_DNS)) {
            assertNull(prodResolver.fetchTextSafe("https://evil.example.com/nope", System.currentTimeMillis() + 5_000L, activeCancel));
            prodResolver.close();
            prodResolver.close(); // idempotent
            assertNull(prodResolver.fetchTextSafe("https://open.spotify.com/embed/track/4uLU6hMCjMI75M1A2tKUQC", System.currentTimeMillis() + 5_000L, activeCancel));
        }
    }

    @Test
    void ingestPolicyAndServiceSeparateExternalMetadataFromDirectAudioAndRejectMalformedUrls(@TempDir Path tempDir) throws Exception {
        Set<String> hosts = Set.of("youtube.com", "youtu.be", "music.youtube.com", "open.spotify.com", "music.apple.com");
        IngestPolicy policy = new IngestPolicy(300, 50, 10, hosts, FAKE_PUBLIC_DNS);

        // Entry validation accepts valid Spotify/Apple track/album/playlist URLs
        assertTrue(policy.validateEntryUrl("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC").allowed());
        assertTrue(policy.validateEntryUrl("https://music.apple.com/jp/playlist/p/pl.u-123456").allowed());

        // Entry validation rejects malformed Spotify/Apple URLs and subdomains with friendly error
        IngestPolicy.ValidationOutcome badSp = policy.validateEntryUrl("https://open.spotify.com/artist/4uLU6hMCjMI75M1A2tKUQC");
        assertFalse(badSp.allowed());
        assertEquals(IngestPolicy.EXTERNAL_METADATA_ONLY_ERROR, badSp.error());

        IngestPolicy.ValidationOutcome subSp = policy.validateEntryUrl("https://sub.open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC");
        assertFalse(subSp.allowed());
        assertEquals(IngestPolicy.EXTERNAL_METADATA_ONLY_ERROR, subSp.error());

        IngestPolicy.ValidationOutcome badAp = policy.validateEntryUrl("https://music.apple.com/jp/artist/foo/12345");
        assertFalse(badAp.allowed());
        assertEquals(IngestPolicy.EXTERNAL_METADATA_ONLY_ERROR, badAp.error());

        // Direct audio validation & YouTube search candidate validation NEVER accept Spotify/Apple/iTunes hosts or subdomains
        Set<String> hostsWithItunes = Set.of(
                "youtube.com", "youtu.be", "music.youtube.com",
                "open.spotify.com", "music.apple.com", "itunes.apple.com"
        );
        IngestPolicy policyWithItunes = new IngestPolicy(300, 50, 10, hostsWithItunes, FAKE_PUBLIC_DNS);
        for (String blockedUrl : List.of(
                "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC",
                "https://sub.open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC",
                "https://music.apple.com/jp/song/s/987654321",
                "https://sub.music.apple.com/jp/song/s/987654321",
                "https://itunes.apple.com/lookup?id=987654321",
                "https://sub.itunes.apple.com/lookup?id=987654321"
        )) {
            assertFalse(policyWithItunes.validateDirectAudioUrl(blockedUrl).allowed(), "Direct audio must reject " + blockedUrl);
            assertFalse(policyWithItunes.validateYouTubeSearchCandidateUrl(blockedUrl).allowed(), "YT search candidate must reject " + blockedUrl);
        }
        assertTrue(policy.validateDirectAudioUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ").allowed());
        assertTrue(policy.validateYouTubeSearchCandidateUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ").allowed());
        assertTrue(policy.validateYouTubeSearchCandidateUrl("https://youtu.be/dQw4w9WgXcQ").allowed());

        // YtDlpIngestService.submit() rejects malformed Spotify/Apple URLs immediately without queueing
        JukeboxConfig cfg = new JukeboxConfig(
                "yt-dlp-nonexistent", "ffmpeg-nonexistent", "ffprobe-nonexistent",
                "opus", 192, false,
                300, 50, 1, 8, 20,
                180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, hosts,
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                "test-secret-0123456789", false, true, false,
                "deploy-test", tempDir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, false
        );
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        QuotaManager qm = new QuotaManager(cfg.maxJobBytes(), cfg.maxUserBytes(), cfg.maxTotalBytes());
        CoverArtService cover = new CoverArtService(store, null);
        try (YtDlpIngestService svc = new YtDlpIngestService(
                cfg, policy, store, qm, cover, tempDir.resolve("tmp"), null, null, null)) {
            UUID uid = UUID.randomUUID();
            YtDlpIngestService.SubmitResult r1 = svc.submit(uid, "https://open.spotify.com/artist/4uLU6hMCjMI75M1A2tKUQC", false);
            assertFalse(r1.accepted());
            assertEquals(IngestPolicy.EXTERNAL_METADATA_ONLY_ERROR, r1.error());
            YtDlpIngestService.SubmitResult r2 = svc.submit(uid, "https://sub.open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC", false);
            assertFalse(r2.accepted());
            assertEquals(IngestPolicy.EXTERNAL_METADATA_ONLY_ERROR, r2.error());
            assertEquals(0, svc.activeJobCount());
            assertEquals(0L, qm.activeReservationCount());

            // Search candidate parser filters out non-YouTube loopback, live streams, and over-duration candidates,
            // then picks the first safe YouTube candidate while preserving Spotify/Apple metadata.
            ExternalMusicUrlParser.ResolvedTrackHint hint = new ExternalMusicUrlParser.ResolvedTrackHint(
                    "Idol", "YOASOBI", 213_000L, "https://i.scdn.co/image/idol640", "spotify:trk1234567890"
            );
            String candidateLines = String.join("\n",
                    "{\"webpage_url\":\"https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC\",\"duration\":200,\"title\":\"Loopback\"}",
                    "{\"webpage_url\":\"https://www.youtube.com/watch?v=live0000001\",\"is_live\":true,\"duration\":200,\"title\":\"Live Stream\"}",
                    "{\"webpage_url\":\"https://www.youtube.com/watch?v=long0000002\",\"duration\":999,\"title\":\"Too Long\"}",
                    "{\"webpage_url\":\"https://www.youtube.com/watch?v=zero0000003\",\"duration\":0,\"title\":\"Zero Dur\"}",
                    "{\"webpage_url\":\"https://www.youtube.com/watch?v=good0000004\",\"duration\":213,\"title\":\"YT Title\",\"uploader\":\"YT Chan\"}"
            );
            YtDlpIngestService.ParsedEntry chosen = svc.parseFirstValidYouTubeSearchEntry(
                    candidateLines, hint, "JP Hits", "https://i.scdn.co/image/pl640",
                    System.currentTimeMillis() + 30_000L, new ProcessTreeRunner.CancellationToken()
            );
            assertNotNull(chosen);
            assertEquals("https://www.youtube.com/watch?v=good0000004", chosen.url());
            assertEquals("Idol", chosen.title());
            assertEquals("YOASOBI", chosen.artist());
            assertEquals(213_000L, chosen.durationMs());
            assertEquals("spotify:trk1234567890", chosen.sourceKey());
            assertEquals("JP Hits", chosen.playlistTitle());
            assertEquals("https://i.scdn.co/image/idol640", chosen.fallbackThumbUrl());
        }
    }
}
