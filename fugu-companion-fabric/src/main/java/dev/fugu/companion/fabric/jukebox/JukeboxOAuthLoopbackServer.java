package dev.fugu.companion.fabric.jukebox;

import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Single-use loopback-only HTTP callback server ({@code 127.0.0.1:<ephemeral>}) for:
 * <ul>
 *   <li>OAuth 2.0 PKCE redirects (Spotify / Google YouTube) on {@code GET /callback?code=...&state=...}</li>
 *   <li>Official Apple MusicKit JS v3 browser authorization on {@code GET /apple-login} + {@code POST /apple-callback}</li>
 * </ul>
 *
 * <p>SECURITY: Binds strictly to {@code 127.0.0.1}, verifies CSRF {@code state} in constant time
 * via {@link MessageDigest#isEqual}, caps HTTP payload size to 16 KiB, closes immediately after one
 * valid completion or timeout (max 180s), and never logs tokens.
 */
public final class JukeboxOAuthLoopbackServer implements AutoCloseable {
    public static final int MAX_REQUEST_BYTES = 16 * 1024;
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(180);
    private static final int SOCKET_READ_TIMEOUT_MS = 5_000;
    private static final Pattern SAFE_JWT = Pattern.compile("^[A-Za-z0-9._-]{16,4096}$");
    private static final Pattern SAFE_STATE = Pattern.compile("^[A-Za-z0-9_-]{16,128}$");

    public record CallbackResult(
            boolean ok,
            String code,
            String musicUserToken,
            String error) {
        public static CallbackResult oauthCode(String code) {
            return new CallbackResult(true, code == null ? "" : code, "", "");
        }

        public static CallbackResult appleUserToken(String token) {
            return new CallbackResult(true, "", token == null ? "" : token, "");
        }

        public static CallbackResult fail(String error) {
            return new CallbackResult(false, "", "", error == null ? "error" : error);
        }

        @Override
        public String toString() {
            return "CallbackResult[ok=" + ok
                    + ", hasCode=" + (code != null && !code.isEmpty())
                    + ", hasAppleToken=" + (musicUserToken != null && !musicUserToken.isEmpty())
                    + ", error=" + error + "]";
        }
    }

    private final ServerSocket serverSocket;
    private final String expectedState;
    private final String appleDeveloperToken; // empty unless Apple MusicKit mode
    private final CompletableFuture<CallbackResult> future = new CompletableFuture<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final ExecutorService connPool;
    private final Thread worker;

    private JukeboxOAuthLoopbackServer(
            String expectedState,
            String appleDeveloperToken,
            Duration timeout) throws IOException {
        if (expectedState == null || !SAFE_STATE.matcher(expectedState).matches()) {
            throw new IllegalArgumentException("Invalid expectedState format");
        }
        String devTok = appleDeveloperToken == null ? "" : appleDeveloperToken.trim();
        if (!devTok.isEmpty() && !SAFE_JWT.matcher(devTok).matches()) {
            throw new IllegalArgumentException("Invalid Apple Developer Token format");
        }
        this.expectedState = expectedState;
        this.appleDeveloperToken = devTok;
        this.serverSocket = new ServerSocket(0, 8, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
        long maxWaitMs = Math.max(2_000L, Math.min(DEFAULT_TIMEOUT.toMillis(),
                timeout == null ? DEFAULT_TIMEOUT.toMillis() : timeout.toMillis()));
        this.serverSocket.setSoTimeout(500);
        this.connPool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "fugu-jb-oauth-conn");
            t.setDaemon(true);
            return t;
        });
        this.worker = new Thread(() -> acceptLoop(System.currentTimeMillis() + maxWaitMs), "fugu-jb-oauth-loopback");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    public static JukeboxOAuthLoopbackServer startOAuthCallback(String expectedState, Duration timeout)
            throws IOException {
        return new JukeboxOAuthLoopbackServer(expectedState, "", timeout);
    }

    public static JukeboxOAuthLoopbackServer startAppleMusicKit(
            String developerToken, String expectedState, Duration timeout) throws IOException {
        if (developerToken == null || developerToken.isBlank()) {
            throw new IllegalArgumentException("developerToken must not be blank");
        }
        return new JukeboxOAuthLoopbackServer(expectedState, developerToken, timeout);
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public String oauthRedirectUri() {
        return "http://127.0.0.1:" + port() + "/callback";
    }

    public String appleLoginUrl() {
        return "http://127.0.0.1:" + port() + "/apple-login?state=" + CatalogSearchModels.urlEncode(expectedState);
    }

    public CompletableFuture<CallbackResult> resultFuture() {
        return future;
    }

    private void acceptLoop(long deadlineMs) {
        try {
            while (!closed.get() && !future.isDone()) {
                if (System.currentTimeMillis() >= deadlineMs) {
                    future.complete(CallbackResult.fail("認証がタイムアウトしました（3分以内にもう一度お試しください）"));
                    break;
                }
                try {
                    Socket sock = serverSocket.accept();
                    connPool.execute(() -> {
                        try (Socket s = sock) {
                            s.setSoTimeout(SOCKET_READ_TIMEOUT_MS);
                            handleSocket(s);
                        } catch (IOException ignored) {
                        }
                    });
                } catch (SocketTimeoutException ignored) {
                    // Poll deadline / closed state
                } catch (IOException ex) {
                    if (closed.get()) {
                        break;
                    }
                } catch (RuntimeException ex) {
                    if (closed.get()) {
                        break;
                    }
                }
            }
        } finally {
            if (!future.isDone()) {
                future.complete(CallbackResult.fail("認証がキャンセルされました"));
            }
            closeQuietly();
        }
    }

    private void handleSocket(Socket sock) throws IOException {
        BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
        HttpRequestData req = readHttpRequest(in);
        if (req == null) {
            writeResponse(sock.getOutputStream(), 400, "text/plain; charset=utf-8", "Bad Request");
            return;
        }
        String path = req.path;
        if ("GET".equals(req.method) && "/callback".equals(path) && appleDeveloperToken.isEmpty()) {
            Map<String, String> params = parseQuery(req.query);
            String state = params.getOrDefault("state", "");
            if (!constantTimeEquals(expectedState, state)) {
                writeHtml(sock.getOutputStream(), 403, "認証エラー", "セキュリティ検証（state）が一致しませんでした。ゲーム内からやり直してください。");
                return;
            }
            String err = params.getOrDefault("error", "");
            if (!err.isBlank()) {
                writeHtml(sock.getOutputStream(), 200, "連携がキャンセルされました", "ウィンドウを閉じて Minecraft へ戻ってください。");
                future.complete(CallbackResult.fail("認証がキャンセルされました (" + sanitizeShort(err) + ")"));
                return;
            }
            String code = params.getOrDefault("code", "");
            if (code.isBlank()) {
                writeHtml(sock.getOutputStream(), 400, "認証エラー", "認証コードが見つかりませんでした。");
                future.complete(CallbackResult.fail("認証コードが取得できませんでした"));
                return;
            }
            writeHtml(sock.getOutputStream(), 200, "連携完了！", "FuguJukebox との連携が完了しました。このタブを閉じて Minecraft へ戻ってください。");
            future.complete(CallbackResult.oauthCode(code));
            return;
        }

        if ("GET".equals(req.method) && "/apple-login".equals(path) && !appleDeveloperToken.isEmpty()) {
            Map<String, String> params = parseQuery(req.query);
            if (!constantTimeEquals(expectedState, params.getOrDefault("state", ""))) {
                writeHtml(sock.getOutputStream(), 403, "認証エラー", "無効なログインリンクです。");
                return;
            }
            writeResponse(sock.getOutputStream(), 200, "text/html; charset=utf-8", buildAppleMusicKitHtml());
            return;
        }

        if ("POST".equals(req.method) && "/apple-callback".equals(path) && !appleDeveloperToken.isEmpty()) {
            Map<String, Object> body = CatalogSearchModels.parseJsonObjectSafe(req.body);
            String state = body != null && body.get("state") instanceof String s ? s : "";
            if (!constantTimeEquals(expectedState, state)) {
                writeResponse(sock.getOutputStream(), 403, "application/json; charset=utf-8", "{\"ok\":false}");
                return;
            }
            String err = body != null && body.get("error") instanceof String s ? s : "";
            String token = body != null && body.get("musicUserToken") instanceof String s ? s.trim() : "";
            if (!err.isBlank() || token.isBlank()) {
                writeResponse(sock.getOutputStream(), 200, "application/json; charset=utf-8", "{\"ok\":false}");
                future.complete(CallbackResult.fail(err.isBlank() ? "Apple Music 認証に失敗しました" : sanitizeShort(err)));
                return;
            }
            writeResponse(sock.getOutputStream(), 200, "application/json; charset=utf-8", "{\"ok\":true}");
            future.complete(CallbackResult.appleUserToken(token));
            return;
        }

        writeResponse(sock.getOutputStream(), 404, "text/plain; charset=utf-8", "Not Found");
    }

    private String buildAppleMusicKitHtml() {
        // developerToken is strictly validated against SAFE_JWT ([A-Za-z0-9._-]+); expectedState is base64url.
        return "<!doctype html><html lang='ja'><head><meta charset='utf-8'>"
                + "<title>FuguJukebox — Apple Music 連携</title>"
                + "<style>body{font-family:sans-serif;background:#1e1c1a;color:#f3ebd9;text-align:center;padding:48px}"
                + "button{background:#fa243c;color:#fff;border:0;padding:14px 28px;font-size:16px;border-radius:8px;cursor:pointer}"
                + "#st{margin-top:20px;color:#d6c7a8}</style>"
                + "<script src='https://js-cdn.music.apple.com/musickit/v3/musickit.js' async></script>"
                + "</head><body><h2>FuguJukebox — Apple Music 連携</h2>"
                + "<p>ボタンを押してご自身の Apple Music アカウントでサインインしてください（トークンはお使いの PC のみに保存されます）。</p>"
                + "<button id='btn' disabled onclick='go()'>Apple Music でサインイン</button><div id='st'>MusicKit を読み込み中...</div>"
                + "<script>"
                + "const DEV='" + appleDeveloperToken + "';const ST='" + expectedState + "';"
                + "function enableBtn(){const b=document.getElementById('btn');b.disabled=false;document.getElementById('st').textContent='準備完了: ボタンをクリックしてください';}"
                + "if(window.MusicKit){enableBtn();}else{document.addEventListener('musickitloaded',enableBtn);}"
                + "async function go(){const st=document.getElementById('st');if(!window.MusicKit){st.textContent='MusicKit 読み込み待機中...';return;}try{st.textContent='認証中...';"
                + "await MusicKit.configure({developerToken:DEV,app:{name:'FuguJukebox',build:'1.0'}});"
                + "const mk=MusicKit.getInstance();const tok=await mk.authorize();"
                + "await fetch('/apple-callback',{method:'POST',headers:{'Content-Type':'application/json'},"
                + "body:JSON.stringify({state:ST,musicUserToken:tok})});"
                + "st.textContent='連携完了！このタブを閉じて Minecraft へ戻ってください。';"
                + "}catch(e){st.textContent='連携エラー: '+(e&&e.message?e.message:e);"
                + "fetch('/apple-callback',{method:'POST',headers:{'Content-Type':'application/json'},"
                + "body:JSON.stringify({state:ST,error:'authorize_failed'})});}}"
                + "</script></body></html>";
    }

    private record HttpRequestData(String method, String path, String query, String body) {}

    private static HttpRequestData readHttpRequest(InputStream in) throws IOException {
        ByteArrayOutputStream headerBuf = new ByteArrayOutputStream(512);
        int matched = 0;
        int b;
        while ((b = in.read()) != -1) {
            headerBuf.write(b);
            if (headerBuf.size() > MAX_REQUEST_BYTES) {
                return null;
            }
            if ((matched == 0 || matched == 2) && b == '\r') {
                matched++;
            } else if ((matched == 1 || matched == 3) && b == '\n') {
                matched++;
                if (matched == 4) {
                    break;
                }
            } else {
                matched = (b == '\r') ? 1 : 0;
            }
        }
        if (matched < 4) {
            return null;
        }
        String headerText = headerBuf.toString(StandardCharsets.ISO_8859_1);
        String[] lines = headerText.split("\r\n");
        if (lines.length == 0) {
            return null;
        }
        String[] parts = lines[0].split(" ");
        if (parts.length < 2) {
            return null;
        }
        String method = parts[0].trim().toUpperCase(Locale.ROOT);
        String rawTarget = parts[1].trim();
        int qIdx = rawTarget.indexOf('?');
        String path = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;
        String query = qIdx >= 0 ? rawTarget.substring(qIdx + 1) : "";

        int contentLength = 0;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) continue;
            String name = lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT);
            if ("content-length".equals(name)) {
                try {
                    contentLength = Integer.parseInt(lines[i].substring(colon + 1).trim());
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        if (contentLength < 0 || contentLength > MAX_REQUEST_BYTES) {
            return null;
        }
        String body = "";
        if (contentLength > 0) {
            byte[] bodyBytes = new byte[contentLength];
            int readTotal = 0;
            while (readTotal < contentLength) {
                int r = in.read(bodyBytes, readTotal, contentLength - readTotal);
                if (r == -1) break;
                readTotal += r;
            }
            body = new String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8);
        }
        return new HttpRequestData(method, path, query, body);
    }

    static Map<String, String> parseQuery(String query) {
        Map<String, String> out = new LinkedHashMap<>();
        if (query == null || query.isBlank()) {
            return out;
        }
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            try {
                out.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return out;
    }

    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeHtml(OutputStream out, int code, String title, String message) throws IOException {
        String html = "<!doctype html><html lang='ja'><head><meta charset='utf-8'><title>" + escapeHtml(title)
                + "</title><style>body{font-family:sans-serif;background:#1e1c1a;color:#f3ebd9;text-align:center;padding:56px}"
                + "p{color:#d6c7a8}</style></head><body><h2>" + escapeHtml(title) + "</h2><p>" + escapeHtml(message)
                + "</p></body></html>";
        writeResponse(out, code, "text/html; charset=utf-8", html);
    }

    private static void writeResponse(OutputStream out, int code, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String reason = switch (code) {
            case 200 -> "OK";
            case 400 -> "Bad Request";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            default -> "Error";
        };
        String header = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Referrer-Policy: no-referrer\r\n"
                + "X-Frame-Options: DENY\r\n"
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.ISO_8859_1));
        out.write(bytes);
        out.flush();
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String sanitizeShort(String s) {
        if (s == null) return "";
        String clean = s.replaceAll("[^A-Za-z0-9_ -]", "").trim();
        return clean.length() > 48 ? clean.substring(0, 48) : clean;
    }

    private void closeQuietly() {
        closed.set(true);
        try {
            serverSocket.close();
        } catch (IOException ignored) {
        }
        connPool.shutdownNow();
    }

    @Override
    public void close() {
        closeQuietly();
        if (!future.isDone()) {
            future.complete(CallbackResult.fail("認証がキャンセルされました"));
        }
    }
}
