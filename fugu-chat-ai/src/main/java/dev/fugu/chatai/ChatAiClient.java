package dev.fugu.chatai;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * OpenAI-compatible {@code /chat/completions} client for the single configured route (design
 * section 2.2, additional-design section 4.2). Non-streaming, {@code Redirect.NEVER},
 * {@code Accept-Encoding: identity} only, response size capped while reading, no automatic
 * retry or fallback. The API key comes only from the approved dedicated environment variable
 * named by config and is never logged.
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
    private final Function<String, String> envLookup;

    public ChatAiClient(ChatAiConfig config) {
        this(config, null, null, System::getenv);
    }

    public ChatAiClient(
            ChatAiConfig config,
            Transport transport,
            HttpClient httpClient,
            Function<String, String> envLookup) {
        this.config = config == null ? ChatAiConfig.defaults() : config;
        this.transport = transport;
        this.httpClient = httpClient;
        this.envLookup = envLookup == null ? System::getenv : envLookup;
    }

    /**
     * Sends one non-streaming completion for the configured route. L1 implements URL
     * normalization, the {@code identity} check, the response byte cap and usage parsing.
     * Never throws for remote failures: they are reported in {@link ChatResult}.
     */
    public CompletableFuture<ChatResult> completeAsync(List<Message> messages) {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    /** Normalized {@code <base>/chat/completions} endpoint for the active provider. */
    public String endpoint() {
        throw new UnsupportedOperationException("L0 skeleton");
    }

    public ChatAiConfig config() {
        return config;
    }

    @Override
    public void close() {
        // L0 skeleton: L1 closes any owned HTTP resources. No retry or fallback on close.
    }
}
