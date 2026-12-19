package dev.fugu.chatai;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * OpenAI-compatible {@code /chat/completions} client for the single configured route (design
 * section 2.2, additional-design section 4.2). Non-streaming, {@code Redirect.NEVER},
 * {@code Accept-Encoding: identity} only, response size capped while reading, no automatic
 * retry or fallback. The API key comes only from the approved dedicated environment variable
 * named by config and is never logged.
 *
 * <p>Billing classification (additional-design sections 3.5/4.2): only locally rejected,
 * provably unsent requests (empty messages, invalid route/model, closed client) are
 * {@link Status#FAILURE_NOT_BILLED}. Everything that reaches the transport — timeouts,
 * disconnects, interrupts, transport errors, any non-2xx status (including redirects, which
 * are never followed), non-identity encodings, oversize bodies and unparseable 2xx payloads —
 * is {@link Status#FAILURE_BILLING_UNKNOWN}, because an HTTP error or parse failure alone
 * cannot prove zero billing. A 2xx response with usable content is {@link Status#SUCCESS}
 * even when {@code usage} is absent ({@code usage == null}); reconciling the budget
 * reservation for missing usage is the store layer's job. Error codes are fixed category
 * strings and never contain the key, URL, request or response body.
 *
 * <p>Route enablement/consent/permission gates belong to the service layer; this client
 * sends for whatever config it was built with (including {@code enabled=false} defaults in
 * tests). Concurrency is likewise owned by {@link ChatRateLimiter}/the service, not here.
 */
public final class ChatAiClient implements AutoCloseable {

    /** Test/transport seam, following the existing client modules. */
    public interface Transport {
        Result post(String url, String bearer, String body, Duration timeout)
                throws IOException, InterruptedException;
    }

    /**
     * @param status HTTP status
     * @param body response body (already size-capped by the transport)
     * @param retryAfter {@code Retry-After} header value, or empty
     * @param contentEncoding {@code Content-Encoding} header value, or empty; anything other
     *     than empty/{@code identity} must be rejected by the caller
     */
    public record Result(int status, String body, String retryAfter, String contentEncoding) {
        public Result(int status, String body) {
            this(status, body, "", "");
        }

        public Result(int status, String body, String retryAfter) {
            this(status, body, retryAfter, "");
        }
    }

    public record Message(String role, String content) {
        public Message {
            Objects.requireNonNull(role, "role");
            content = content == null ? "" : content;
        }

        public static Message system(String content) {
            return new Message("system", content);
        }

        public static Message user(String content) {
            return new Message("user", content);
        }

        public static Message assistant(String content) {
            return new Message("assistant", content);
        }
    }

    public record Usage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {}

    public enum Status {
        SUCCESS,
        /** Proven not sent / not billed (for example a locally rejected, unsent request). */
        FAILURE_NOT_BILLED,
        /** HTTP/parse failure where billing reservation must be reconciled, not released. */
        FAILURE_BILLING_UNKNOWN
    }

    public record ChatResult(Status status, String content, Usage usage, String errorCode) {
        public ChatResult {
            status = status == null ? Status.FAILURE_NOT_BILLED : status;
            content = content == null ? "" : content;
            errorCode = errorCode == null ? "" : errorCode;
        }

        public static ChatResult success(String content, Usage usage) {
            return new ChatResult(Status.SUCCESS, content, usage, "");
        }

        public static ChatResult notBilledFailure(String errorCode) {
            return new ChatResult(Status.FAILURE_NOT_BILLED, "", null, errorCode);
        }

        public static ChatResult billingUnknownFailure(String errorCode) {
            return new ChatResult(Status.FAILURE_BILLING_UNKNOWN, "", null, errorCode);
        }

        public boolean isSuccess() {
            return status == Status.SUCCESS;
        }
    }

    private final ChatAiConfig config;
    private final Transport transport;
    private final HttpClient httpClient;
    private final boolean ownsHttpClient;
    private final Function<String, String> envLookup;
    private final ChatJson json = new ChatJson();
    private volatile boolean closed;
    private final AtomicBoolean httpShutdownInitiated = new AtomicBoolean(false);

    public ChatAiClient(ChatAiConfig config) {
        this(config, null, null, System::getenv);
    }

    public ChatAiClient(
            ChatAiConfig config,
            Transport transport,
            HttpClient httpClient,
            Function<String, String> envLookup) {
        this.config = config == null ? ChatAiConfig.defaults() : config;
        this.envLookup = envLookup == null ? System::getenv : envLookup;
        if (transport != null) {
            this.transport = transport;
            this.httpClient = httpClient;
            this.ownsHttpClient = false;
        } else {
            HttpClient client = httpClient;
            boolean owned = false;
            if (client == null) {
                client =
                        HttpClient.newBuilder()
                                .connectTimeout(Duration.ofSeconds(10))
                                .followRedirects(HttpClient.Redirect.NEVER)
                                .build();
                owned = true;
            }
            // A caller-supplied HttpClient keeps its own redirect policy; production code
            // passes null here so the NEVER policy above applies.
            this.httpClient = client;
            this.ownsHttpClient = owned;
            int maxBytes = Math.max(1, this.config.request().responseMaxBytes());
            HttpClient effective = client;
            this.transport =
                    (url, bearer, body, timeout) -> {
                        HttpRequest.Builder builder =
                                HttpRequest.newBuilder(URI.create(url))
                                        .timeout(timeout)
                                        .header("Accept-Encoding", "identity")
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        body, StandardCharsets.UTF_8));
                        if (bearer != null && !bearer.isBlank()) {
                            builder.header("Authorization", "Bearer " + bearer.strip());
                        }
                        HttpResponse<InputStream> response =
                                effective.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                        String responseBody;
                        try (InputStream in = response.body()) {
                            responseBody = readCappedUtf8(in, maxBytes);
                        }
                        String retryAfter =
                                response.headers().firstValue("Retry-After").orElse("");
                        String encoding =
                                response.headers().firstValue("Content-Encoding").orElse("");
                        return new Result(
                                response.statusCode(), responseBody, retryAfter, encoding);
                    };
        }
    }

    /**
     * Sends one non-streaming completion for the configured route. Never throws for remote
     * failures: they are reported in {@link ChatResult}.
     */
    public CompletableFuture<ChatResult> completeAsync(List<Message> messages) {
        if (closed) {
            return CompletableFuture.completedFuture(
                    ChatResult.notBilledFailure("client-closed"));
        }
        if (messages == null || messages.isEmpty()) {
            return CompletableFuture.completedFuture(
                    ChatResult.notBilledFailure("empty-messages"));
        }
        String endpoint = endpoint();
        String model = activeModel();
        if (endpoint.isEmpty() || model.isBlank()) {
            return CompletableFuture.completedFuture(
                    ChatResult.notBilledFailure("invalid-route"));
        }
        String body =
                json.chatCompletionsBody(
                        model,
                        messages,
                        config.request().maxCompletionTokens(),
                        config.request().temperature(),
                        config.request().reasoningEffort());
        String bearer = resolveBearer();
        Duration timeout =
                Duration.ofSeconds(Math.max(1, config.request().timeoutSeconds()));
        return CompletableFuture.supplyAsync(() -> doComplete(endpoint, bearer, body, timeout));
    }

    private ChatResult doComplete(String endpoint, String bearer, String body, Duration timeout) {
        Result result;
        try {
            result = transport.post(endpoint, bearer, body, timeout);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return ChatResult.billingUnknownFailure("interrupted");
        } catch (HttpTimeoutException ex) {
            return ChatResult.billingUnknownFailure("timeout");
        } catch (IOException ex) {
            return ChatResult.billingUnknownFailure("io-error");
        } catch (RuntimeException ex) {
            return ChatResult.billingUnknownFailure("transport-error");
        }
        if (result == null) {
            return ChatResult.billingUnknownFailure("transport-error");
        }
        String encoding = result.contentEncoding() == null ? "" : result.contentEncoding().strip();
        if (!encoding.isEmpty() && !encoding.equalsIgnoreCase("identity")) {
            return ChatResult.billingUnknownFailure("non-identity-encoding");
        }
        String responseBody = result.body() == null ? "" : result.body();
        int maxBytes = Math.max(1, config.request().responseMaxBytes());
        if (responseBody.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            return ChatResult.billingUnknownFailure("response-too-large");
        }
        int status = result.status();
        if (status < 200 || status >= 300) {
            return ChatResult.billingUnknownFailure("http-" + status);
        }
        String content = json.extractContent(responseBody).orElse(null);
        if (content == null || content.isEmpty()) {
            return ChatResult.billingUnknownFailure("invalid-response");
        }
        ChatAiClient.Usage usage = json.extractUsage(responseBody).orElse(null);
        return ChatResult.success(content, usage);
    }

    private String resolveBearer() {
        String envName = config.activeApiKeyEnv();
        if (envName == null || envName.isBlank()) {
            return "";
        }
        String value;
        try {
            value = envLookup.apply(envName.strip());
        } catch (RuntimeException ex) {
            return "";
        }
        return value == null ? "" : value.strip();
    }

    /** Normalized {@code <base>/chat/completions} endpoint for the active provider. */
    public String endpoint() {
        String base = activeBaseUrl();
        if (base == null || base.isBlank()) {
            return "";
        }
        String root = base.strip();
        while (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        if (root.isEmpty() || !isValidHttpUri(root)) {
            return "";
        }
        if (root.endsWith("/chat/completions")) {
            return root;
        }
        return root + "/chat/completions";
    }

    private String activeBaseUrl() {
        if (config.provider() == ChatAiConfig.Provider.SARASHINA) {
            return config.sarashina().baseUrl();
        }
        return config.local().baseUrl();
    }

    private String activeModel() {
        String model =
                config.provider() == ChatAiConfig.Provider.SARASHINA
                        ? config.sarashina().model()
                        : config.local().model();
        return model == null ? "" : model.strip();
    }

    private static boolean isValidHttpUri(String value) {
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (scheme == null
                    || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isEmpty()) {
                return false;
            }
            return uri.getQuery() == null
                    && uri.getFragment() == null
                    && uri.getUserInfo() == null;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static String readCappedUtf8(InputStream in, int maxBytes) throws IOException {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(4096, maxBytes));
        byte[] buffer = new byte[4096];
        int total = 0;
        int read;
        while ((read = in.read(buffer, 0, Math.min(buffer.length, maxBytes - total + 1))) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new IOException("HTTP response exceeds byte cap");
            }
            out.write(buffer, 0, read);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    public ChatAiConfig config() {
        return config;
    }

    /**
     * Starts orderly, non-blocking shutdown of the owned {@link HttpClient} (if any) and
     * rejects new completions from this client. Already-submitted requests keep running to
     * their own completion/timeout in the background; their slots are released by the caller's
     * own settlement path, exactly as before. Idempotent and best-effort: failures never
     * propagate to the caller.
     */
    public void shutdown() {
        closed = true;
        if (!ownsHttpClient || httpClient == null) {
            return;
        }
        if (!httpShutdownInitiated.compareAndSet(false, true)) {
            return;
        }
        try {
            httpClient.shutdown();
        } catch (RuntimeException ex) {
            // Shutdown initiation is best-effort; never break reload/disable paths.
        }
    }

    /**
     * Non-blocking {@link AutoCloseable} close: delegates to {@link #shutdown()} and never
     * calls {@link HttpClient#close()}, because the JDK {@code HttpClient.close()} waits
     * until every in-flight operation has completed — which would freeze the main thread
     * during {@code /ai reload} for as long as a slow request (up to the configured timeout)
     * is still running. Safe to call on the main thread and safe to repeat.
     */
    @Override
    public void close() {
        shutdown();
    }
}
