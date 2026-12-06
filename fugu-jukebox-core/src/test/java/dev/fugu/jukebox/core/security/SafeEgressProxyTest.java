package dev.fugu.jukebox.core.security;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SafeEgressProxyTest {

    @Test
    void stripsSpoofedHostHeadersAndRegeneratesCanonicalHostFromValidatedUri() throws Exception {
        InetAddress publicIp = InetAddress.getByAddress(new byte[]{(byte) 93, (byte) 184, (byte) 216, 34});
        UrlSafety.DnsResolver dns = host -> new InetAddress[]{publicIp};

        // Unit check for formatHostHeader including unbracketed IPv6
        assertEquals("allowed.example", SafeEgressProxy.formatHostHeader("Allowed.Example", 80));
        assertEquals("allowed.example:443", SafeEgressProxy.formatHostHeader("allowed.example", 443));
        assertEquals("[2001:4860:4860::8888]", SafeEgressProxy.formatHostHeader("2001:4860:4860::8888", 80));
        assertEquals("[2001:4860:4860::8888]:443", SafeEgressProxy.formatHostHeader("[2001:4860:4860::8888]", 443));

        AtomicReference<List<String>> capturedLines = new AtomicReference<>();
        AtomicReference<InetAddress> capturedPinnedAddr = new AtomicReference<>();
        AtomicInteger capturedPort = new AtomicInteger();

        try (ServerSocket mockUpstream = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            int upstreamPort = mockUpstream.getLocalPort();
            Thread serverThread = Thread.ofVirtual().start(() -> {
                for (int i = 0; i < 4; i++) {
                    try (Socket s = mockUpstream.accept()) {
                        s.setSoTimeout(5000);
                        BufferedReader br = new BufferedReader(
                                new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1)
                        );
                        List<String> lines = new ArrayList<>();
                        String line;
                        while ((line = br.readLine()) != null && !line.isEmpty()) {
                            lines.add(line);
                        }
                        capturedLines.set(lines);
                        OutputStream out = s.getOutputStream();
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK"
                                .getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });

            SafeEgressProxy.UpstreamConnector redirectToLocal = (socket, pinned, port, timeoutMs) -> {
                capturedPinnedAddr.set(pinned);
                capturedPort.set(port);
                socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), upstreamPort), timeoutMs);
            };

            // 1) Allowlisted domain with multiple spoofed Host headers (mixed case) on default port 80
            try (SafeEgressProxy proxy = new SafeEgressProxy(
                    Set.of("allowed.example"), dns, 5_000, 10_000L, 1024L * 1024L, redirectToLocal
            )) {
                String resp = sendRawRequest(
                        proxy.getPort(),
                        "GET http://allowed.example/audio/song.opus?id=7 HTTP/1.1\r\n"
                                + "Host: internal.admin.local\r\n"
                                + "hOsT: evil.other.example:8080\r\n"
                                + "X-Custom: keep-me\r\n"
                                + "Proxy-Authorization: secret\r\n\r\n"
                );
                assertTrue(resp.startsWith("HTTP/1.1 200 OK"), "Expected 200 OK, got: " + resp);
                assertEquals(publicIp, capturedPinnedAddr.get());
                assertEquals(80, capturedPort.get());

                List<String> lines = capturedLines.get();
                assertNotNull(lines);
                assertEquals("GET /audio/song.opus?id=7 HTTP/1.1", lines.get(0));
                List<String> hostHeaders = findHeaders(lines, "host");
                assertEquals(List.of("Host: allowed.example"), hostHeaders,
                        "Proxy must strip spoofed Host headers and emit exactly one canonical Host");
                assertTrue(lines.stream().noneMatch(l -> l.toLowerCase(Locale.ROOT).contains("internal.admin.local")));
                assertTrue(lines.stream().noneMatch(l -> l.toLowerCase(Locale.ROOT).contains("evil.other.example")));
                assertTrue(lines.stream().noneMatch(l -> l.toLowerCase(Locale.ROOT).startsWith("proxy-")));
                assertTrue(lines.contains("X-Custom: keep-me"));

                // 2) Non-default port 443 on HTTP absolute-URI must include :443 in canonical Host
                String respPort443 = sendRawRequest(
                        proxy.getPort(),
                        "GET http://allowed.example:443/alt HTTP/1.1\r\n"
                                + "HOST: evil.internal\r\n\r\n"
                );
                assertTrue(respPort443.startsWith("HTTP/1.1 200 OK"));
                assertEquals(443, capturedPort.get());
                assertEquals(List.of("Host: allowed.example:443"), findHeaders(capturedLines.get(), "host"));
            }

            // 3 & 4) IPv6 literal targets (port 80 and non-default port 443) must keep [...] brackets in Host
            try (SafeEgressProxy proxy = new SafeEgressProxy(
                    null, dns, 5_000, 10_000L, 1024L * 1024L, redirectToLocal
            )) {
                String respV6Port443 = sendRawRequest(
                        proxy.getPort(),
                        "GET http://[2001:4860:4860::8888]:443/v6 HTTP/1.1\r\n"
                                + "Host: evil.internal\r\n\r\n"
                );
                assertTrue(respV6Port443.startsWith("HTTP/1.1 200 OK"));
                assertEquals(List.of("Host: [2001:4860:4860::8888]:443"), findHeaders(capturedLines.get(), "host"));

                String respV6Port80 = sendRawRequest(
                        proxy.getPort(),
                        "GET http://[2001:4860:4860::8888]/v6 HTTP/1.1\r\n"
                                + "Host: evil.internal\r\n\r\n"
                );
                assertTrue(respV6Port80.startsWith("HTTP/1.1 200 OK"));
                assertEquals(List.of("Host: [2001:4860:4860::8888]"), findHeaders(capturedLines.get(), "host"));
            }

            serverThread.join(3000);
        }
    }

    @Test
    void rejectsConflictingTransferEncodingAndContentLengthOrMultipleContentLengthWith400() throws Exception {
        InetAddress publicIp = InetAddress.getByAddress(new byte[]{(byte) 93, (byte) 184, (byte) 216, 34});
        UrlSafety.DnsResolver dns = host -> new InetAddress[]{publicIp};
        AtomicInteger upstreamConnectAttempts = new AtomicInteger(0);
        SafeEgressProxy.UpstreamConnector failIfConnected = (socket, pinned, port, timeoutMs) -> {
            upstreamConnectAttempts.incrementAndGet();
            throw new IOException("Should never connect upstream on 400 request");
        };

        try (SafeEgressProxy proxy = new SafeEgressProxy(
                Set.of("allowed.example"), dns, 5_000, 10_000L, 1024L * 1024L, failIfConnected
        )) {
            String[] badRequests = {
                    // Contradictory Content-Length + Transfer-Encoding
                    "POST http://allowed.example/x HTTP/1.1\r\nHost: allowed.example\r\nContent-Length: 5\r\nTransfer-Encoding: chunked\r\n\r\nhello",
                    "POST http://allowed.example/x HTTP/1.1\r\nHost: allowed.example\r\nTransfer-Encoding: chunked\r\nContent-Length: 5\r\n\r\nhello",
                    // Conflicting multiple Content-Length headers
                    "POST http://allowed.example/x HTTP/1.1\r\nHost: allowed.example\r\nContent-Length: 5\r\nContent-Length: 10\r\n\r\nhello",
                    // Duplicate Content-Length headers
                    "POST http://allowed.example/x HTTP/1.1\r\nHost: allowed.example\r\nContent-Length: 5\r\nContent-Length: 5\r\n\r\nhello",
                    // Comma-separated / negative Content-Length
                    "POST http://allowed.example/x HTTP/1.1\r\nHost: allowed.example\r\nContent-Length: 5, 10\r\n\r\nhello",
                    "POST http://allowed.example/x HTTP/1.1\r\nHost: allowed.example\r\nContent-Length: -5\r\n\r\n",
                    // Space before colon smuggling
                    "GET http://allowed.example/x HTTP/1.1\r\nHost : evil.internal\r\n\r\n"
            };

            for (String req : badRequests) {
                String status = sendRawRequestStatusLine(proxy.getPort(), req);
                assertNotNull(status, "Expected HTTP 400 status line");
                assertTrue(status.contains("400"), "Expected 400 Bad Request, got: " + status + " for req: " + req);
            }
            assertEquals(0, upstreamConnectAttempts.get(), "Malformed/smuggled requests must never reach upstream");
        }
    }

    @Test
    void wallClockDeadlineClosesSlowTrickleAndFreesBothSocketsAndPermits() throws Exception {
        InetAddress publicIp = InetAddress.getByAddress(new byte[]{(byte) 93, (byte) 184, (byte) 216, 34});
        UrlSafety.DnsResolver dns = host -> new InetAddress[]{publicIp};
        CountDownLatch upstreamClosed = new CountDownLatch(1);

        try (ServerSocket mockUpstream = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            int upstreamPort = mockUpstream.getLocalPort();
            Thread serverThread = Thread.ofVirtual().start(() -> {
                try (Socket s = mockUpstream.accept()) {
                    BufferedReader br = new BufferedReader(
                            new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1)
                    );
                    String line;
                    while ((line = br.readLine()) != null && !line.isEmpty()) {
                        // drain headers
                    }
                    OutputStream out = s.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    // Trickle 16 bytes every 40ms (far below 30s idleTimeoutMs) for up to 10s
                    byte[] chunk = new byte[16];
                    for (int i = 0; i < 250; i++) {
                        out.write(chunk);
                        out.flush();
                        Thread.sleep(40);
                    }
                } catch (IOException | InterruptedException ignored) {
                    // Expected when proxy closes upstream socket on deadline
                } finally {
                    upstreamClosed.countDown();
                }
            });

            SafeEgressProxy.UpstreamConnector redirectToLocal = (socket, pinned, port, timeoutMs) ->
                    socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), upstreamPort), timeoutMs);

            // idleTimeoutMs = 30_000 (30s), but absolute requestDeadlineMs = 300ms
            try (SafeEgressProxy proxy = new SafeEgressProxy(
                    Set.of("allowed.example"), dns, 30_000, 300L, 10L * 1024L * 1024L, redirectToLocal
            )) {
                long startNanos = System.nanoTime();
                try (Socket client = new Socket("127.0.0.1", proxy.getPort())) {
                    client.setSoTimeout(5000);
                    OutputStream out = client.getOutputStream();
                    out.write("GET http://allowed.example/trickle HTTP/1.1\r\nHost: allowed.example\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    InputStream in = client.getInputStream();
                    byte[] buf = new byte[256];
                    try {
                        while (in.read(buf) != -1) {
                            // keep reading until proxy aborts on deadline
                        }
                    } catch (IOException ignored) {
                        // Connection reset on forced close is expected
                    }
                }
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
                assertTrue(elapsedMs < 3000L,
                        "Wall-clock deadline (300ms) must abort slow trickle well before 30s idle timeout, took " + elapsedMs + "ms");
                assertTrue(upstreamClosed.await(3, TimeUnit.SECONDS),
                        "Upstream socket must also be closed immediately on deadline breach");
                awaitResourcesReleased(proxy);
            }
            serverThread.join(3000);
        }
    }

    @Test
    void maxTransferBytesCapClosesBothSocketsAcrossCopyStreamAndCopyBounded() throws Exception {
        InetAddress publicIp = InetAddress.getByAddress(new byte[]{(byte) 93, (byte) 184, (byte) 216, 34});
        UrlSafety.DnsResolver dns = host -> new InetAddress[]{publicIp};
        long capBytes = 512L;

        // 1) Response cap enforced in copyStream
        CountDownLatch streamUpstreamClosed = new CountDownLatch(1);
        try (ServerSocket mockUpstream = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            int upstreamPort = mockUpstream.getLocalPort();
            Thread serverThread = Thread.ofVirtual().start(() -> {
                try (Socket s = mockUpstream.accept()) {
                    BufferedReader br = new BufferedReader(
                            new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1)
                    );
                    String line;
                    while ((line = br.readLine()) != null && !line.isEmpty()) {
                        // drain headers
                    }
                    OutputStream out = s.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    byte[] chunk = new byte[256];
                    for (int i = 0; i < 64; i++) {
                        out.write(chunk);
                        out.flush();
                        Thread.sleep(10);
                    }
                } catch (IOException | InterruptedException ignored) {
                } finally {
                    streamUpstreamClosed.countDown();
                }
            });

            SafeEgressProxy.UpstreamConnector redirectToLocal = (socket, pinned, port, timeoutMs) ->
                    socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), upstreamPort), timeoutMs);

            try (SafeEgressProxy proxy = new SafeEgressProxy(
                    Set.of("allowed.example"), dns, 10_000, 10_000L, capBytes, redirectToLocal
            )) {
                long receivedBytes = 0L;
                try (Socket client = new Socket("127.0.0.1", proxy.getPort())) {
                    client.setSoTimeout(5000);
                    client.getOutputStream().write(
                            "GET http://allowed.example/big HTTP/1.1\r\nHost: allowed.example\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII)
                    );
                    client.getOutputStream().flush();
                    InputStream in = client.getInputStream();
                    byte[] buf = new byte[1024];
                    try {
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            receivedBytes += n;
                        }
                    } catch (IOException ignored) {
                    }
                }
                assertTrue(receivedBytes <= capBytes,
                        "Client must never receive more than maxTransferBytes (" + capBytes + "), got " + receivedBytes);
                assertTrue(streamUpstreamClosed.await(3, TimeUnit.SECONDS),
                        "Upstream socket must close immediately on byte cap breach");
                awaitResourcesReleased(proxy);
            }
            serverThread.join(3000);
        }

        // 2) Request body cap enforced in copyBounded
        AtomicLong upstreamBodyRead = new AtomicLong(0L);
        CountDownLatch boundedUpstreamDone = new CountDownLatch(1);
        try (ServerSocket mockUpstream = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            int upstreamPort = mockUpstream.getLocalPort();
            Thread serverThread = Thread.ofVirtual().start(() -> {
                try (Socket s = mockUpstream.accept()) {
                    s.setSoTimeout(3000);
                    InputStream in = s.getInputStream();
                    // Read until header terminator \r\n\r\n, counting any remaining body bytes
                    ByteArrayOutputStream raw = new ByteArrayOutputStream();
                    byte[] buf = new byte[256];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        raw.write(buf, 0, n);
                    }
                    byte[] all = raw.toByteArray();
                    int headerEnd = indexOfHeaderEnd(all);
                    if (headerEnd >= 0) {
                        upstreamBodyRead.set(all.length - headerEnd);
                    }
                } catch (IOException ignored) {
                } finally {
                    boundedUpstreamDone.countDown();
                }
            });

            SafeEgressProxy.UpstreamConnector redirectToLocal = (socket, pinned, port, timeoutMs) ->
                    socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), upstreamPort), timeoutMs);

            try (SafeEgressProxy proxy = new SafeEgressProxy(
                    Set.of("allowed.example"), dns, 10_000, 10_000L, capBytes, redirectToLocal
            )) {
                ByteArrayOutputStream clientResp = new ByteArrayOutputStream();
                try (Socket client = new Socket("127.0.0.1", proxy.getPort())) {
                    client.setSoTimeout(5000);
                    OutputStream out = client.getOutputStream();
                    out.write(("POST http://allowed.example/upload HTTP/1.1\r\n"
                            + "Host: allowed.example\r\n"
                            + "Content-Length: 4096\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    byte[] chunk = new byte[256];
                    try {
                        for (int i = 0; i < 16; i++) {
                            out.write(chunk);
                            out.flush();
                            Thread.sleep(10);
                        }
                    } catch (IOException ignored) {
                    }
                    try {
                        byte[] buf = new byte[256];
                        int n;
                        while ((n = client.getInputStream().read(buf)) != -1) {
                            clientResp.write(buf, 0, n);
                        }
                    } catch (IOException ignored) {
                    }
                }
                assertTrue(boundedUpstreamDone.await(3, TimeUnit.SECONDS),
                        "Upstream must close promptly when copyBounded breaches maxTransferBytes");
                assertTrue(upstreamBodyRead.get() <= capBytes,
                        "copyBounded must not forward more than maxTransferBytes (" + capBytes + "), forwarded " + upstreamBodyRead.get());
                assertFalse(clientResp.toString(StandardCharsets.US_ASCII).contains("200 OK"));
                awaitResourcesReleased(proxy);
            }
            serverThread.join(3000);
        }
    }

    @Test
    void connectTunnelEnforcesByteCapAndDeadlineAndClosesBothSockets() throws Exception {
        InetAddress publicIp = InetAddress.getByAddress(new byte[]{(byte) 93, (byte) 184, (byte) 216, 34});
        UrlSafety.DnsResolver dns = host -> new InetAddress[]{publicIp};
        long capBytes = 512L;
        CountDownLatch upstreamClosed = new CountDownLatch(1);

        try (ServerSocket mockUpstream = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            int upstreamPort = mockUpstream.getLocalPort();
            Thread serverThread = Thread.ofVirtual().start(() -> {
                try (Socket s = mockUpstream.accept()) {
                    OutputStream out = s.getOutputStream();
                    byte[] chunk = new byte[256];
                    for (int i = 0; i < 64; i++) {
                        out.write(chunk);
                        out.flush();
                        Thread.sleep(10);
                    }
                } catch (IOException | InterruptedException ignored) {
                } finally {
                    upstreamClosed.countDown();
                }
            });

            SafeEgressProxy.UpstreamConnector redirectToLocal = (socket, pinned, port, timeoutMs) ->
                    socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), upstreamPort), timeoutMs);

            try (SafeEgressProxy proxy = new SafeEgressProxy(
                    Set.of("allowed.example"), dns, 10_000, 10_000L, capBytes, redirectToLocal
            )) {
                long tunnelPayloadRead = 0L;
                try (Socket client = new Socket("127.0.0.1", proxy.getPort())) {
                    client.setSoTimeout(5000);
                    OutputStream out = client.getOutputStream();
                    out.write("CONNECT allowed.example:443 HTTP/1.1\r\nHost: allowed.example:443\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    InputStream in = client.getInputStream();
                    // Read "HTTP/1.1 200 Connection Established\r\n\r\n"
                    ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
                    int headerEnd = -1;
                    byte[] b = new byte[1];
                    while (headerEnd < 0 && in.read(b) == 1) {
                        headerBuf.write(b[0]);
                        headerEnd = indexOfHeaderEnd(headerBuf.toByteArray());
                    }
                    String connectResp = headerBuf.toString(StandardCharsets.US_ASCII);
                    assertTrue(connectResp.startsWith("HTTP/1.1 200"), "Expected 200 Established, got: " + connectResp);

                    byte[] buf = new byte[1024];
                    try {
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            tunnelPayloadRead += n;
                        }
                    } catch (IOException ignored) {
                    }
                }
                assertTrue(tunnelPayloadRead <= capBytes,
                        "CONNECT tunnel must enforce maxTransferBytes (" + capBytes + "), got " + tunnelPayloadRead);
                assertTrue(upstreamClosed.await(3, TimeUnit.SECONDS),
                        "CONNECT upstream socket must close immediately on byte cap breach");
                awaitResourcesReleased(proxy);
            }
            serverThread.join(3000);
        }
    }

    @Test
    void closeAcceptRaceHandlesRejectedExecutionAndReleasesPermitsWithoutLeak() throws Exception {
        // Deterministic test: force close() right between running check and workerPool.execute()
        CountDownLatch hookRan = new CountDownLatch(1);
        SafeEgressProxy proxy = new SafeEgressProxy();
        proxy.setBeforeWorkerExecuteHookForTest(() -> {
            proxy.close();
            hookRan.countDown();
        });

        try (Socket client = new Socket("127.0.0.1", proxy.getPort())) {
            client.setSoTimeout(3000);
            assertTrue(hookRan.await(3, TimeUnit.SECONDS), "Accept loop must hit pre-execute hook");
            // Client socket must be closed cleanly by RejectedExecutionException handler
            try {
                int r = client.getInputStream().read();
                assertEquals(-1, r, "Client must see EOF after rejected submission close");
            } catch (IOException ignored) {
                // Connection reset also confirms immediate socket close
            }
        }

        proxy.awaitAcceptThreadStopForTest(3000);
        assertFalse(proxy.isRunning());
        assertEquals(SafeEgressProxy.MAX_CONCURRENT_CONNECTIONS, proxy.availablePermitsForTest(),
                "RejectedExecutionException path must release its semaphore permit");
        assertEquals(0, proxy.activeSocketCountForTest(),
                "RejectedExecutionException path must remove client socket from activeSockets");

        // Concurrent multi-client connect + close stress test
        for (int round = 0; round < 5; round++) {
            SafeEgressProxy racingProxy = new SafeEgressProxy();
            int port = racingProxy.getPort();
            CountDownLatch startGate = new CountDownLatch(1);
            List<Thread> connectors = new ArrayList<>();
            for (int c = 0; c < 8; c++) {
                connectors.add(Thread.ofVirtual().start(() -> {
                    try {
                        startGate.await();
                        try (Socket s = new Socket("127.0.0.1", port)) {
                            s.setSoTimeout(500);
                            s.getOutputStream().write("GET http://127.0.0.1/ HTTP/1.1\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
                            s.getInputStream().read();
                        }
                    } catch (Exception ignored) {
                    }
                }));
            }
            startGate.countDown();
            Thread.sleep(5);
            racingProxy.close();
            for (Thread t : connectors) {
                t.join(3000);
            }
            racingProxy.awaitAcceptThreadStopForTest(3000);
            awaitResourcesReleased(racingProxy);
        }
    }

    private static void awaitResourcesReleased(SafeEgressProxy proxy) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (proxy.availablePermitsForTest() == SafeEgressProxy.MAX_CONCURRENT_CONNECTIONS
                    && proxy.activeSocketCountForTest() == 0) {
                return;
            }
            Thread.sleep(10);
        }
        assertEquals(SafeEgressProxy.MAX_CONCURRENT_CONNECTIONS, proxy.availablePermitsForTest(),
                "All connection permits must be released");
        assertEquals(0, proxy.activeSocketCountForTest(),
                "All active sockets must be removed");
    }

    private static List<String> findHeaders(List<String> lines, String lowerName) {
        List<String> out = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String l = lines.get(i);
            int colon = l.indexOf(':');
            if (colon > 0 && l.substring(0, colon).trim().toLowerCase(Locale.ROOT).equals(lowerName)) {
                out.add(l);
            }
        }
        return out;
    }

    private static String sendRawRequest(int port, String rawRequest) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
        }
    }

    private static String sendRawRequestStatusLine(int port, String rawRequest) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)
            );
            return reader.readLine();
        }
    }

    private static int indexOfHeaderEnd(byte[] bytes) {
        for (int i = 0; i + 3 < bytes.length; i++) {
            if (bytes[i] == '\r' && bytes[i + 1] == '\n' && bytes[i + 2] == '\r' && bytes[i + 3] == '\n') {
                return i + 4;
            }
        }
        return -1;
    }
}
