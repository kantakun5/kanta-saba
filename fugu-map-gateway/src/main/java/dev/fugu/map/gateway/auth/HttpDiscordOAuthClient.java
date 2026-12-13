package dev.fugu.map.gateway.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fugu.map.gateway.config.MapGatewayConfig;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * {@link HttpClient}-based Discord OAuth2 token + {@code @me} fetcher.
 *
 * <p>Uses {@link HttpClient.Redirect#NEVER}, an end-to-end request/body timeout, and a 64 KiB
 * bounded {@link HttpResponse.BodySubscriber}.
 */
public final class HttpDiscordOAuthClient implements DiscordOAuthClient {
    public static final URI TOKEN_URI = URI.create("https://discord.com/api/oauth2/token");
    public static final URI USER_ME_URI = URI.create("https://discord.com/api/users/@me");
    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(3);
    public static final int MAX_RESPONSE_BYTES = 65_536;
    public static final int MAX_ACCESS_TOKEN_LENGTH = 4096;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final String clientId;
    private final String clientSecret;
    private final HttpClient httpClient;
    private final URI tokenUri;
    private final URI userMeUri;
    private final Duration requestTimeout;

    public HttpDiscordOAuthClient(MapGatewayConfig config) {
        this(Objects.requireNonNull(config, "config").discordClientId(), config.discordOauthSecret());
    }

    public HttpDiscordOAuthClient(String clientId, String clientSecret) {
        this(
                clientId,
                clientSecret,
                HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(REQUEST_TIMEOUT)
                        .build(),
                TOKEN_URI,
                USER_ME_URI,
                REQUEST_TIMEOUT);
    }

    HttpDiscordOAuthClient(
            String clientId,
            String clientSecret,
            HttpClient httpClient,
            URI tokenUri,
            URI userMeUri) {
        this(clientId, clientSecret, httpClient, tokenUri, userMeUri, REQUEST_TIMEOUT);
    }

    HttpDiscordOAuthClient(
            String clientId,
            String clientSecret,
            HttpClient httpClient,
            URI tokenUri,
            URI userMeUri,
            Duration requestTimeout) {
        this.clientId = clientId == null ? "" : clientId.trim();
        this.clientSecret = clientSecret == null ? "" : clientSecret.trim();
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.tokenUri = Objects.requireNonNull(tokenUri, "tokenUri");
        this.userMeUri = Objects.requireNonNull(userMeUri, "userMeUri");
        Objects.requireNonNull(requestTimeout, "requestTimeout");
        if (requestTimeout.isNegative() || requestTimeout.isZero()) {
            throw new IllegalArgumentException("requestTimeout must be positive: " + requestTimeout);
        }
        this.requestTimeout = requestTimeout;
    }

    @Override
    public DiscordOAuthService.DiscordUserProfile exchangeCodeAndFetchUser(
            String code, String codeVerifier, String redirectUri) throws IOException {
        if (clientId.isEmpty() || clientSecret.isEmpty()) {
            throw new IOException("Discord OAuth client credentials are not configured");
        }
        if (code == null || code.isBlank() || codeVerifier == null || codeVerifier.isBlank()
                || redirectUri == null || redirectUri.isBlank()) {
            throw new IOException("missing Discord OAuth token exchange parameter");
        }

        String form = "client_id=" + urlEncode(clientId)
                + "&client_secret=" + urlEncode(clientSecret)
                + "&grant_type=authorization_code"
                + "&code=" + urlEncode(code)
                + "&redirect_uri=" + urlEncode(redirectUri)
                + "&code_verifier=" + urlEncode(codeVerifier);

        HttpRequest tokenReq = HttpRequest.newBuilder(tokenUri)
                .timeout(requestTimeout)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();

        byte[] tokenBody = sendBounded(tokenReq, "Discord token endpoint");
        JsonNode tokenJson = parseObjectJson(tokenBody, "Discord token response");
        String accessToken = requireAccessToken(tokenJson);

        HttpRequest userReq = HttpRequest.newBuilder(userMeUri)
                .timeout(requestTimeout)
                .header("Authorization", "Bearer " + accessToken)
                .header("Accept", "application/json")
                .GET()
                .build();

        byte[] userBody = sendBounded(userReq, "Discord @me endpoint");
        JsonNode userJson = parseObjectJson(userBody, "Discord @me response");
        String id = strictTextField(userJson, "id").trim();
        if (id.isEmpty()) {
            throw new IOException("Discord @me response missing id");
        }
        String username = strictTextField(userJson, "username").trim();
        String globalName = strictTextField(userJson, "global_name").trim();
        return new DiscordOAuthService.DiscordUserProfile(id, username, globalName);
    }

    private byte[] sendBounded(HttpRequest request, String endpointLabel) throws IOException {
        BoundedByteArrayBodySubscriber subscriber = new BoundedByteArrayBodySubscriber(MAX_RESPONSE_BYTES);
        CompletableFuture<HttpResponse<byte[]>> future = httpClient.sendAsync(
                request,
                responseInfo -> responseInfo.statusCode() == 200
                        ? subscriber
                        : HttpResponse.BodySubscribers.replacing(new byte[0]));
        HttpResponse<byte[]> response;
        long timeoutMs = Math.max(1L, requestTimeout.toMillis());
        try {
            response = future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            subscriber.cancel();
            future.cancel(true);
            throw new IOException(endpointLabel + " timed out after " + timeoutMs + "ms", ex);
        } catch (InterruptedException ex) {
            subscriber.cancel();
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("Discord HTTP request interrupted", ex);
        } catch (ExecutionException ex) {
            subscriber.cancel();
            future.cancel(true);
            Throwable cause = ex.getCause();
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof IOException ioEx) {
                throw ioEx;
            }
            throw new IOException(endpointLabel + " request failed", cause);
        }
        if (response.statusCode() != 200) {
            throw new IOException(endpointLabel + " returned HTTP " + response.statusCode());
        }
        byte[] body = response.body();
        if (body == null) {
            throw new IOException(endpointLabel + " returned empty body");
        }
        return body;
    }

    static final class BoundedByteArrayBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final int maxBytes;
        private final Object lock = new Object();
        private final CompletableFuture<byte[]> bodyFuture = new CompletableFuture<>();
        private final ByteArrayOutputStream out;
        private Flow.Subscription subscription;
        private int totalBytes;
        private boolean cancelled;

        BoundedByteArrayBodySubscriber(int maxBytes) {
            if (maxBytes <= 0) {
                throw new IllegalArgumentException("maxBytes must be > 0");
            }
            this.maxBytes = maxBytes;
            this.out = new ByteArrayOutputStream(Math.min(4096, maxBytes));
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            Objects.requireNonNull(subscription, "subscription");
            boolean cancelNow = false;
            synchronized (lock) {
                if (cancelled || this.subscription != null || bodyFuture.isDone()) {
                    cancelNow = true;
                } else {
                    this.subscription = subscription;
                }
            }
            if (cancelNow) {
                subscription.cancel();
            } else {
                subscription.request(Long.MAX_VALUE);
            }
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            Objects.requireNonNull(items, "items");
            Flow.Subscription subToCancel = null;
            synchronized (lock) {
                if (cancelled || bodyFuture.isDone()) {
                    subToCancel = this.subscription;
                } else {
                    for (ByteBuffer buf : items) {
                        if (buf == null) {
                            continue;
                        }
                        int remaining = buf.remaining();
                        if (remaining == 0) {
                            continue;
                        }
                        if ((long) totalBytes + remaining > maxBytes) {
                            bodyFuture.completeExceptionally(new IOException("response_too_large"));
                            subToCancel = this.subscription;
                            break;
                        }
                        byte[] tmp = new byte[remaining];
                        buf.get(tmp);
                        out.write(tmp, 0, remaining);
                        totalBytes += remaining;
                    }
                }
            }
            if (subToCancel != null) {
                subToCancel.cancel();
            }
        }

        @Override
        public void onError(Throwable throwable) {
            synchronized (lock) {
                if (!bodyFuture.isDone()) {
                    bodyFuture.completeExceptionally(throwable);
                }
            }
        }

        @Override
        public void onComplete() {
            synchronized (lock) {
                if (!cancelled && !bodyFuture.isDone()) {
                    bodyFuture.complete(out.toByteArray());
                }
            }
        }

        @Override
        public CompletableFuture<byte[]> getBody() {
            return bodyFuture;
        }

        void cancel() {
            Flow.Subscription subToCancel;
            synchronized (lock) {
                cancelled = true;
                subToCancel = this.subscription;
                if (!bodyFuture.isDone()) {
                    bodyFuture.completeExceptionally(new CancellationException("aborted"));
                }
            }
            if (subToCancel != null) {
                subToCancel.cancel();
            }
        }
    }

    private static JsonNode parseObjectJson(byte[] body, String label) throws IOException {
        JsonNode root = JSON.readTree(body);
        if (root == null || !root.isObject()) {
            throw new IOException(label + " must be a JSON object");
        }
        return root;
    }

    private static String requireAccessToken(JsonNode tokenJson) throws IOException {
        String token = strictTextField(tokenJson, "access_token");
        if (token.isEmpty()) {
            throw new IOException("Discord token response missing access_token");
        }
        if (token.length() > MAX_ACCESS_TOKEN_LENGTH) {
            throw new IOException("Discord access_token exceeds max length");
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i); 
            if (c <= 0x20 || c > 0x7E) {
                throw new IOException("Discord access_token contains invalid characters");
            }
        }
        return token;
    }

    private static String strictTextField(JsonNode node, String field) throws IOException {
        JsonNode child = node.get(field);
        if (child == null || child.isNull()) {
            return "";
        }
        if (!child.isTextual()) {
            throw new IOException("Discord response field '" + field + "' must be textual");
        }
        return child.asText("");
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
