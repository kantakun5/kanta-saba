package dev.fugu.map.gateway.http;

import dev.fugu.map.gateway.config.MapGatewayConfig;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pure Java 25 virtual-thread HTTP/1.1 + RFC 6455 WebSocket server bound strictly to loopback.
 */
public final class MapHttpWsServer implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(MapHttpWsServer.class);
    private static final int INITIAL_HTTP_TIMEOUT_MS = 30_000;

    private final String bindHost;
    private final int requestedPort;
    private final MapHttpRouter router;
    private final WebSocketHub wsHub;
    private final InetAddress bindAddress;
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();

    private volatile boolean running;
    private volatile ServerSocket serverSocket;
    private ExecutorService executor;
    private Thread acceptThread;

    public MapHttpWsServer(MapGatewayConfig config, MapHttpRouter router, WebSocketHub wsHub) {
        this(
                Objects.requireNonNull(config, "config").publicHost(),
                config.publicPort(),
                router,
                wsHub);
    }

    public MapHttpWsServer(MapGatewayConfig config, int portOverride, MapHttpRouter router, WebSocketHub wsHub) {
        this(
                Objects.requireNonNull(config, "config").publicHost(),
                portOverride,
                router,
                wsHub);
    }

    public MapHttpWsServer(String bindHost, int port, MapHttpRouter router, WebSocketHub wsHub) {
        if (bindHost == null || bindHost.isBlank()) {
            throw new IllegalArgumentException("publicHost must not be blank");
        }
        if (port < 0 || port > 65_535) {
            throw new IllegalArgumentException("port out of range 0..65535: " + port);
        }
        this.bindHost = bindHost.trim();
        this.requestedPort = port;
        this.router = Objects.requireNonNull(router, "router");
        this.wsHub = Objects.requireNonNull(wsHub, "wsHub");
        this.bindAddress = resolveLoopbackAddress(this.bindHost);
    }

    public static InetAddress resolveLoopbackAddress(String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalStateException("publicHost must not be blank (fail-closed)");
        }
        String clean = host.trim();
        if (clean.startsWith("[") && clean.endsWith("]") && clean.length() > 2) {
            clean = clean.substring(1, clean.length() - 1);
        }
        try {
            InetAddress[] addrs = InetAddress.getAllByName(clean);
            if (addrs == null || addrs.length == 0) {
                throw new IllegalStateException("publicHost resolved to no addresses (fail-closed): " + host);
            }
            for (InetAddress addr : addrs) {
                if (!addr.isLoopbackAddress()) {
                    throw new IllegalStateException(
                            "publicHost must resolve exclusively to loopback (fail-closed): " + host);
                }
            }
            return addrs[0];
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot resolve publicHost (fail-closed): " + host, ex);
        }
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(bindAddress, requestedPort), 128);
        if (!ss.getInetAddress().isLoopbackAddress()) {
            ss.close();
            throw new IllegalStateException("Bound address is not loopback (fail-closed)");
        }
        this.serverSocket = ss;
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        this.running = true;
        Thread thread = Thread.ofVirtual().name("fugu-map-http-accept").start(this::acceptLoop);
        this.acceptThread = thread;
        LOG.info("MapHttpWsServer listening on {}:{}", bindAddress.getHostAddress(), ss.getLocalPort());
    }

    public int localPort() {
        ServerSocket ss = serverSocket;
        return ss == null ? -1 : ss.getLocalPort();
    }

    public boolean isRunning() {
        return running;
    }

    private void acceptLoop() {
        while (running) {
            ServerSocket ss = serverSocket;
            if (ss == null || ss.isClosed()) {
                return;
            }
            Socket socket;
            try {
                socket = ss.accept();
            } catch (IOException ex) {
                if (running) {
                    LOG.warn("HTTP/WS accept error: {}", ex.getMessage());
                }
                return;
            }
            activeSockets.add(socket);
            try {
                executor.execute(() -> handleConnection(socket));
            } catch (RuntimeException ex) {
                activeSockets.remove(socket);
                closeQuietly(socket);
            }
        }
    }

    private void handleConnection(Socket socket) {
        WebSocketHub.SlotReservation reservation = null;
        try {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(INITIAL_HTTP_TIMEOUT_MS);
            InputStream in = new BufferedInputStream(socket.getInputStream(), 8192);
            OutputStream out = socket.getOutputStream();
            String remoteIp = socket.getInetAddress() == null ? "" : socket.getInetAddress().getHostAddress();

            Optional<HttpRequest> optReq;
            try {
                optReq = HttpParser.parse(in, remoteIp);
            } catch (HttpParser.HttpParseException parseEx) {
                HttpResponse err = HttpResponse.json(
                                parseEx.status(),
                                "{\"ok\":false,\"error\":\"" + parseEx.errorCode() + "\"}")
                        .setHeader("Cache-Control", "no-store");
                MapHttpRouter.applySecurityHeaders(err);
                err.writeTo(out, false);
                return;
            }
            if (optReq.isEmpty()) {
                return;
            }
            HttpRequest req = optReq.get();
            MapHttpRouter.RouteResult result = router.route(req);
            if (result.wsUpgrade() == null) {
                result.response().writeTo(out, "HEAD".equals(req.method()));
                return;
            }

            reservation = result.wsUpgrade().reservation();
            result.response().writeTo(out, false);
            socket.setSoTimeout(0);
            wsHub.serveConnection(reservation, result.wsUpgrade().session(), socket, in, out);
            reservation = null;
        } catch (IOException ex) {
            // connection closed or reset
        } catch (RuntimeException ex) {
            LOG.warn("Unhandled HTTP/WS request error: {}", ex.getMessage());
        } finally {
            if (reservation != null) {
                wsHub.releaseReservation(reservation);
            }
            activeSockets.remove(socket);
            closeQuietly(socket);
        }
    }

    @Override
    public synchronized void close() {
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
        wsHub.closeAll(WebSocketFrame.CLOSE_GOING_AWAY, "server_shutdown");
        for (Socket s : activeSockets) {
            closeQuietly(s);
        }
        activeSockets.clear();
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        if (acceptThread != null) {
            acceptThread.interrupt();
            acceptThread = null;
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
    }
}
