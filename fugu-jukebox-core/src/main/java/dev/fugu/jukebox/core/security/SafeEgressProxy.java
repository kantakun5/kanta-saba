package dev.fugu.jukebox.core.security;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lightweight pure-Java loopback HTTP/CONNECT egress proxy bound to 127.0.0.1:0 (JB-01, JB-23, JB-24).
 * For every CONNECT or HTTP proxy request:
 *   - Enforces port 80 or 443 only
 *   - Optionally enforces domain allowlist
 *   - Resolves DNS and validates ALL returned IPs via {@link UrlSafety}
 *   - Opens the upstream Socket directly to the validated pinned InetAddress (blocking DNS rebinding)
 *   - Strips incoming Host header(s) and regenerates a single canonical Host from validated URI authority
 *   - Rejects conflicting Transfer-Encoding / Content-Length headers with 400 Bad Request
 *   - Enforces per-request wall-clock deadline and total transferred bytes cap across all stream copies
 *   - Rejects blocked targets with 403 Forbidden
 */
public final class SafeEgressProxy implements AutoCloseable {
    public static final int DEFAULT_IDLE_TIMEOUT_MS = 30_000;
    public static final long DEFAULT_REQUEST_DEADLINE_MS = 180_000L;
    public static final long DEFAULT_MAX_TRANSFER_BYTES = 150L * 1024L * 1024L;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    static final int MAX_CONCURRENT_CONNECTIONS = 64;
    private static final int MAX_HEADER_LINE_BYTES = 8192;
    private static final int MAX_HEADERS = 64;

    @FunctionalInterface
    interface UpstreamConnector {
        void connect(Socket socket, InetAddress pinnedAddress, int port, int connectTimeoutMs) throws IOException;
    }

    private final ServerSocket serverSocket;
    private final Set<String> allowedDomains;
    private final UrlSafety.DnsResolver dnsResolver;
    private final int idleTimeoutMs;
    private final long requestDeadlineMs;
    private final long maxTransferBytes;
    private final UpstreamConnector upstreamConnector;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Semaphore connectionPermits = new Semaphore(MAX_CONCURRENT_CONNECTIONS);
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private final ExecutorService workerPool;
    private final ScheduledExecutorService deadlineScheduler;
    private final Thread acceptThread;
    private volatile Runnable beforeWorkerExecuteHook;

    public SafeEgressProxy() throws IOException {
        this(null, UrlSafety.SYSTEM_DNS, DEFAULT_IDLE_TIMEOUT_MS, DEFAULT_REQUEST_DEADLINE_MS, DEFAULT_MAX_TRANSFER_BYTES);
    }

    public SafeEgressProxy(
            Collection<String> allowedDomains,
            UrlSafety.DnsResolver dnsResolver,
            int idleTimeoutMs
    ) throws IOException {
        this(allowedDomains, dnsResolver, idleTimeoutMs, DEFAULT_REQUEST_DEADLINE_MS, DEFAULT_MAX_TRANSFER_BYTES);
    }

    public SafeEgressProxy(
            Collection<String> allowedDomains,
            UrlSafety.DnsResolver dnsResolver,
            int idleTimeoutMs,
            long requestDeadlineMs,
            long maxTransferBytes
    ) throws IOException {
        this(
                allowedDomains,
                dnsResolver,
                idleTimeoutMs,
                requestDeadlineMs,
                maxTransferBytes,
                SafeEgressProxy::defaultConnect
        );
    }

    SafeEgressProxy(
            Collection<String> allowedDomains,
            UrlSafety.DnsResolver dnsResolver,
            int idleTimeoutMs,
            long requestDeadlineMs,
            long maxTransferBytes,
            UpstreamConnector upstreamConnector
    ) throws IOException {
        if (idleTimeoutMs <= 0) {
            throw new IllegalArgumentException("idleTimeoutMs must be > 0");
        }
        if (requestDeadlineMs <= 0L) {
            throw new IllegalArgumentException("requestDeadlineMs must be > 0");
        }
        if (maxTransferBytes <= 0L) {
            throw new IllegalArgumentException("maxTransferBytes must be > 0");
        }
        this.allowedDomains = (allowedDomains == null || allowedDomains.isEmpty())
                ? Set.of()
                : Collections.unmodifiableSet(Set.copyOf(allowedDomains));
        this.dnsResolver = dnsResolver != null ? dnsResolver : UrlSafety.SYSTEM_DNS;
        this.idleTimeoutMs = idleTimeoutMs;
        this.requestDeadlineMs = requestDeadlineMs;
        this.maxTransferBytes = maxTransferBytes;
        this.upstreamConnector = upstreamConnector != null ? upstreamConnector : SafeEgressProxy::defaultConnect;

        InetAddress loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        this.serverSocket = new ServerSocket(0, 64, loopback);
        int localPort = this.serverSocket.getLocalPort();
        this.workerPool = Executors.newVirtualThreadPerTaskExecutor();
        this.deadlineScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fugu-safe-egress-deadline-" + localPort);
            t.setDaemon(true);
            return t;
        });
        this.acceptThread = new Thread(this::acceptLoop, "fugu-safe-egress-accept-" + localPort);
        this.acceptThread.setDaemon(true);
        this.acceptThread.start();
    }

    private static void defaultConnect(Socket socket, InetAddress pinnedAddress, int port, int connectTimeoutMs)
            throws IOException {
        socket.connect(new InetSocketAddress(pinnedAddress, port), connectTimeoutMs);
    }

    void setBeforeWorkerExecuteHookForTest(Runnable hook) {
        this.beforeWorkerExecuteHook = hook;
    }

    int availablePermitsForTest() {
        return connectionPermits.availablePermits();
    }

    int activeSocketCountForTest() {
        return activeSockets.size();
    }

    void awaitAcceptThreadStopForTest(long timeoutMs) throws InterruptedException {
        acceptThread.join(timeoutMs);
    }

    public int getPort() {
        return serverSocket.getLocalPort();
    }

    public String getProxyUrl() {
        return "http://127.0.0.1:" + getPort();
    }

    public boolean isRunning() {
        return running.get() && !serverSocket.isClosed();
    }

    @Override
    public void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        try {
            serverSocket.close();
        } catch (IOException ignored) {
        }
        workerPool.shutdownNow();
        deadlineScheduler.shutdownNow();
        for (Socket s : activeSockets) {
            closeQuietly(s);
            activeSockets.remove(s);
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            Socket client;
            try {
                client = serverSocket.accept();
            } catch (IOException e) {
                if (!running.get()) {
                    break;
                }
                continue;
            }
            if (!running.get()) {
                closeQuietly(client);
                break;
            }
            if (!connectionPermits.tryAcquire()) {
                sendSimpleResponseQuietly(client, "503 Service Unavailable");
                closeQuietly(client);
                continue;
            }
            activeSockets.add(client);
            if (!running.get()) {
                activeSockets.remove(client);
                closeQuietly(client);
                connectionPermits.release();
                break;
            }
            Runnable hook = this.beforeWorkerExecuteHook;
            if (hook != null) {
                hook.run();
            }
            try {
                workerPool.execute(() -> {
                    try {
                        if (running.get()) {
                            handleClient(client);
                        }
                    } finally {
                        activeSockets.remove(client);
                        closeQuietly(client);
                        connectionPermits.release();
                    }
                });
            } catch (RejectedExecutionException rejected) {
                activeSockets.remove(client);
                closeQuietly(client);
                connectionPermits.release();
                if (!running.get()) {
                    break;
                }
            }
        }
    }

    private void handleClient(Socket client) {
        RequestBudget budget = new RequestBudget(client, requestDeadlineMs, maxTransferBytes);
        try {
            try {
                budget.deadlineTask = deadlineScheduler.schedule(
                        budget::abort,
                        requestDeadlineMs,
                        TimeUnit.MILLISECONDS
                );
            } catch (RejectedExecutionException rejected) {
                budget.abort();
                return;
            }
            client.setSoTimeout(effectiveReadTimeoutMs(budget));
            BufferedInputStream in = new BufferedInputStream(client.getInputStream(), 8192);
            OutputStream out = client.getOutputStream();

            String requestLine = readHeaderLine(in, budget);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            if (requestLine.indexOf('\r') >= 0 || requestLine.indexOf('\0') >= 0) {
                sendResponse(out, "400 Bad Request");
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length != 3) {
                sendResponse(out, "400 Bad Request");
                return;
            }
            String method = parts[0];
            String target = parts[1];
            String httpVersion = parts[2];
            if (!isValidHeaderName(method) || target.isEmpty() || !httpVersion.startsWith("HTTP/1.")) {
                sendResponse(out, "400 Bad Request");
                return;
            }

            List<String> headers = new ArrayList<>();
            while (true) {
                String line = readHeaderLine(in, budget);
                if (line == null) {
                    return;
                }
                if (line.isEmpty()) {
                    break;
                }
                if (headers.size() >= MAX_HEADERS) {
                    sendResponse(out, "431 Request Header Fields Too Large");
                    return;
                }
                headers.add(line);
            }

            if ("CONNECT".equalsIgnoreCase(method)) {
                handleConnect(client, in, out, target, budget);
            } else {
                handleHttpForward(client, in, out, method, target, headers, budget);
            }
        } catch (IOException ignored) {
            // Client closed, timed out, or budget breached
        } finally {
            budget.cancelDeadlineTask();
        }
    }

    private void handleConnect(
            Socket client,
            InputStream clientIn,
            OutputStream clientOut,
            String authority,
            RequestBudget budget
    ) throws IOException {
        HostPort hp = parseConnectAuthority(authority);
        if (hp == null || (hp.port != 80 && hp.port != 443)) {
            sendResponse(clientOut, "403 Forbidden");
            return;
        }
        if (!allowedDomains.isEmpty() && !UrlSafety.isHostAllowed(hp.host, allowedDomains)) {
            sendResponse(clientOut, "403 Forbidden");
            return;
        }
        List<InetAddress> validated;
        try {
            validated = UrlSafety.resolveAndValidateHost(hp.host, dnsResolver);
        } catch (IllegalArgumentException e) {
            sendResponse(clientOut, "403 Forbidden");
            return;
        }

        budget.checkDeadlineOrAbort();
        Socket upstream = new Socket();
        activeSockets.add(upstream);
        if (!running.get() || budget.isBreached()) {
            activeSockets.remove(upstream);
            closeQuietly(upstream);
            return;
        }
        budget.attachUpstream(upstream);

        boolean tunnelEstablished = false;
        try {
            int connectTimeout = (int) Math.min((long) CONNECT_TIMEOUT_MS, Math.max(1L, budget.remainingMillis()));
            upstreamConnector.connect(upstream, validated.get(0), hp.port, connectTimeout);
            budget.checkDeadlineOrAbort();
            upstream.setSoTimeout(effectiveReadTimeoutMs(budget));
            client.setSoTimeout(effectiveReadTimeoutMs(budget));
            byte[] established = "HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
            clientOut.write(established);
            clientOut.flush();
            tunnelEstablished = true;
            relayBidirectional(client, clientIn, clientOut, upstream, budget);
        } catch (IOException e) {
            if (!tunnelEstablished && !budget.isBreached() && running.get()) {
                sendResponse(clientOut, "502 Bad Gateway");
            }
        } finally {
            activeSockets.remove(upstream);
            closeQuietly(upstream);
        }
    }

    private void handleHttpForward(
            Socket client,
            InputStream clientIn,
            OutputStream clientOut,
            String method,
            String target,
            List<String> headers,
            RequestBudget budget
    ) throws IOException {
        // Parse and validate framing headers first (JB-23):
        // - Always strip incoming Host header(s) (case-insensitive)
        // - Reject malformed header lines, conflicting Transfer-Encoding + Content-Length,
        //   or multiple/conflicting Content-Length headers with 400 Bad Request
        long contentLength = 0L;
        int contentLengthCount = 0;
        int transferEncodingCount = 0;
        List<String> forwardedHeaders = new ArrayList<>(headers.size());
        for (String h : headers) {
            if (h.indexOf('\r') >= 0 || h.indexOf('\n') >= 0 || h.indexOf('\0') >= 0) {
                sendResponse(clientOut, "400 Bad Request");
                return;
            }
            int colon = h.indexOf(':');
            if (colon <= 0) {
                sendResponse(clientOut, "400 Bad Request");
                return;
            }
            String rawName = h.substring(0, colon);
            if (!isValidHeaderName(rawName)) {
                sendResponse(clientOut, "400 Bad Request");
                return;
            }
            String lower = rawName.toLowerCase(Locale.ROOT);
            String value = h.substring(colon + 1).trim();
            if (lower.equals("host")) {
                // ALWAYS strip incoming Host header(s); regenerated from validated URI authority
                continue;
            }
            if (lower.startsWith("proxy-") || lower.equals("connection")) {
                continue;
            }
            if (lower.equals("transfer-encoding")) {
                if (value.isEmpty()) {
                    sendResponse(clientOut, "400 Bad Request");
                    return;
                }
                transferEncodingCount++;
                continue;
            }
            if (lower.equals("content-length")) {
                contentLengthCount++;
                long parsed = parseStrictContentLength(value);
                if (parsed < 0L) {
                    sendResponse(clientOut, "400 Bad Request");
                    return;
                }
                contentLength = parsed;
                continue;
            }
            forwardedHeaders.add(rawName + ": " + value);
        }
        if (contentLengthCount > 1 || (transferEncodingCount > 0 && contentLengthCount > 0) || transferEncodingCount > 1) {
            sendResponse(clientOut, "400 Bad Request");
            return;
        }
        if (transferEncodingCount > 0) {
            sendResponse(clientOut, "501 Not Implemented");
            return;
        }

        UrlSafety.ValidationResult validation = UrlSafety.validateUrl(target, allowedDomains, dnsResolver);
        if (!validation.safe()) {
            sendResponse(clientOut, "403 Forbidden");
            return;
        }
        URI uri = validation.uri();
        int port = validation.port();
        if (!"http".equalsIgnoreCase(uri.getScheme()) || (port != 80 && port != 443)) {
            sendResponse(clientOut, "403 Forbidden");
            return;
        }
        InetAddress pinnedAddress = validation.resolvedAddresses().get(0);

        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        if (uri.getRawQuery() != null) {
            path = path + "?" + uri.getRawQuery();
        }

        String canonicalHost = formatHostHeader(validation.host(), port);
        StringBuilder outboundReq = new StringBuilder(512);
        outboundReq.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        outboundReq.append("Host: ").append(canonicalHost).append("\r\n");
        for (String fh : forwardedHeaders) {
            outboundReq.append(fh).append("\r\n");
        }
        if (contentLengthCount == 1) {
            outboundReq.append("Content-Length: ").append(contentLength).append("\r\n");
        }
        outboundReq.append("Connection: close\r\n\r\n");

        budget.checkDeadlineOrAbort();
        Socket upstream = new Socket();
        activeSockets.add(upstream);
        if (!running.get() || budget.isBreached()) {
            activeSockets.remove(upstream);
            closeQuietly(upstream);
            return;
        }
        budget.attachUpstream(upstream);

        long bytesBeforeResponse = -1L;
        try {
            int connectTimeout = (int) Math.min((long) CONNECT_TIMEOUT_MS, Math.max(1L, budget.remainingMillis()));
            upstreamConnector.connect(upstream, pinnedAddress, port, connectTimeout);
            budget.checkDeadlineOrAbort();
            upstream.setSoTimeout(effectiveReadTimeoutMs(budget));
            client.setSoTimeout(effectiveReadTimeoutMs(budget));
            OutputStream upOut = upstream.getOutputStream();
            upOut.write(outboundReq.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (contentLength > 0L) {
                copyBounded(clientIn, upOut, contentLength, budget);
            }
            upOut.flush();
            bytesBeforeResponse = budget.transferredBytes();
            copyStream(upstream.getInputStream(), clientOut, budget);
            clientOut.flush();
        } catch (IOException e) {
            boolean noResponseBytesSent = bytesBeforeResponse < 0L || budget.transferredBytes() == bytesBeforeResponse;
            if (noResponseBytesSent && !budget.isBreached() && running.get()) {
                sendResponse(clientOut, "502 Bad Gateway");
            }
        } finally {
            activeSockets.remove(upstream);
            closeQuietly(upstream);
        }
    }

    private void relayBidirectional(
            Socket client,
            InputStream clientIn,
            OutputStream clientOut,
            Socket upstream,
            RequestBudget budget
    ) throws IOException {
        InputStream upIn = upstream.getInputStream();
        OutputStream upOut = upstream.getOutputStream();
        Thread upToClient = Thread.ofVirtual().start(() -> {
            try {
                copyStream(upIn, clientOut, budget);
                clientOut.flush();
            } catch (IOException ignored) {
            } finally {
                shutdownOutputQuietly(client);
            }
        });
        try {
            copyStream(clientIn, upOut, budget);
            upOut.flush();
        } catch (IOException ignored) {
        } finally {
            shutdownOutputQuietly(upstream);
        }
        try {
            long remainingMs = budget.remainingMillis();
            if (remainingMs > 0L && !budget.isBreached()) {
                upToClient.join(remainingMs);
            }
            if (upToClient.isAlive()) {
                budget.abort();
                upToClient.interrupt();
                upToClient.join(1000L);
            }
        } catch (InterruptedException e) {
            budget.abort();
            upToClient.interrupt();
            Thread.currentThread().interrupt();
        }
    }

    private int effectiveReadTimeoutMs(RequestBudget budget) {
        long remaining = budget.remainingMillis();
        long bounded = Math.min((long) idleTimeoutMs, Math.max(1L, remaining));
        return (int) Math.min(Integer.MAX_VALUE, bounded);
    }

    static String formatHostHeader(String validatedHost, int port) {
        String host = validatedHost.trim().toLowerCase(Locale.ROOT);
        if (host.indexOf(':') >= 0 && !(host.startsWith("[") && host.endsWith("]"))) {
            host = "[" + host + "]";
        }
        return port == 80 ? host : (host + ":" + port);
    }

    private static boolean isValidHeaderName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '!' || c == '#' || c == '$' || c == '%' || c == '&'
                    || c == '\'' || c == '*' || c == '+' || c == '-' || c == '.'
                    || c == '^' || c == '_' || c == '`' || c == '|' || c == '~';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static long parseStrictContentLength(String value) {
        if (value == null || value.isEmpty() || value.length() > 19) {
            return -1L;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return -1L;
            }
        }
        try {
            long v = Long.parseLong(value);
            return v >= 0L ? v : -1L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static void copyStream(InputStream in, OutputStream out, RequestBudget budget) throws IOException {
        byte[] buf = new byte[8192];
        while (true) {
            budget.checkDeadlineOrAbort();
            int n = in.read(buf);
            if (n == -1) {
                break;
            }
            if (n > 0) {
                budget.recordBytesOrAbort(n);
                out.write(buf, 0, n);
                out.flush();
            }
        }
    }

    private static void copyBounded(InputStream in, OutputStream out, long remaining, RequestBudget budget)
            throws IOException {
        byte[] buf = new byte[8192];
        while (remaining > 0L) {
            budget.checkDeadlineOrAbort();
            int toRead = (int) Math.min(buf.length, remaining);
            int n = in.read(buf, 0, toRead);
            if (n == -1) {
                throw new IOException("Unexpected EOF while reading bounded request body");
            }
            if (n > 0) {
                budget.recordBytesOrAbort(n);
                out.write(buf, 0, n);
                remaining -= n;
            }
        }
    }

    private static String readHeaderLine(InputStream in, RequestBudget budget) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int prev = -1;
        while (true) {
            budget.checkDeadlineOrAbort();
            int b = in.read();
            if (b == -1) {
                return baos.size() == 0 ? null : baos.toString(StandardCharsets.ISO_8859_1);
            }
            if (b == '\n') {
                byte[] bytes = baos.toByteArray();
                int len = (prev == '\r' && bytes.length > 0) ? bytes.length - 1 : bytes.length;
                return new String(bytes, 0, len, StandardCharsets.ISO_8859_1);
            }
            if (baos.size() >= MAX_HEADER_LINE_BYTES) {
                throw new IOException("Header line exceeds limit");
            }
            baos.write(b);
            prev = b;
        }
    }

    private static final class RequestBudget {
        private final Socket client;
        private final long deadlineNanos;
        private final long maxBytes;
        private final AtomicLong transferredBytes = new AtomicLong(0L);
        private final AtomicBoolean breached = new AtomicBoolean(false);
        private volatile Socket upstream;
        private volatile ScheduledFuture<?> deadlineTask;

        RequestBudget(Socket client, long deadlineMs, long maxBytes) {
            this.client = client;
            this.deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(deadlineMs);
            this.maxBytes = maxBytes;
        }

        void attachUpstream(Socket upstream) {
            this.upstream = upstream;
            if (breached.get()) {
                closeQuietly(upstream);
            }
        }

        boolean isBreached() {
            return breached.get();
        }

        long transferredBytes() {
            return transferredBytes.get();
        }

        long remainingMillis() {
            long remNanos = deadlineNanos - System.nanoTime();
            if (remNanos <= 0L) {
                return 0L;
            }
            return Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remNanos));
        }

        void checkDeadlineOrAbort() throws IOException {
            if (breached.get() || (deadlineNanos - System.nanoTime()) <= 0L) {
                abort();
                throw new IOException("Proxy request deadline exceeded");
            }
        }

        void recordBytesOrAbort(int delta) throws IOException {
            if (breached.get() || (deadlineNanos - System.nanoTime()) <= 0L) {
                abort();
                throw new IOException("Proxy request deadline exceeded");
            }
            long total = transferredBytes.addAndGet(delta);
            if (total < 0L || total > maxBytes) {
                abort();
                throw new IOException("Proxy transfer byte limit exceeded: " + total + " > " + maxBytes);
            }
        }

        void abort() {
            breached.set(true);
            closeQuietly(client);
            Socket up = this.upstream;
            if (up != null) {
                closeQuietly(up);
            }
        }

        void cancelDeadlineTask() {
            ScheduledFuture<?> task = this.deadlineTask;
            if (task != null) {
                task.cancel(false);
            }
        }
    }

    private record HostPort(String host, int port) {
    }

    private static HostPort parseConnectAuthority(String authority) {
        if (authority == null || authority.isEmpty() || authority.indexOf('@') >= 0 || authority.indexOf('/') >= 0) {
            return null;
        }
        String host;
        String portStr;
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close <= 1 || close + 2 >= authority.length() || authority.charAt(close + 1) != ':') {
                return null;
            }
            host = authority.substring(0, close + 1);
            portStr = authority.substring(close + 2);
        } else {
            int colon = authority.lastIndexOf(':');
            if (colon <= 0 || colon >= authority.length() - 1) {
                return null;
            }
            host = authority.substring(0, colon);
            portStr = authority.substring(colon + 1);
        }
        int port;
        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException e) {
            return null;
        }
        if (port < 1 || port > 65535) {
            return null;
        }
        return new HostPort(host, port);
    }

    private static void sendResponse(OutputStream out, String status) throws IOException {
        String resp = "HTTP/1.1 " + status + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static void sendSimpleResponseQuietly(Socket socket, String status) {
        try {
            sendResponse(socket.getOutputStream(), status);
        } catch (IOException ignored) {
        }
    }

    private static void shutdownOutputQuietly(Socket s) {
        try {
            if (!s.isClosed() && !s.isOutputShutdown()) {
                s.shutdownOutput();
            }
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }
}
