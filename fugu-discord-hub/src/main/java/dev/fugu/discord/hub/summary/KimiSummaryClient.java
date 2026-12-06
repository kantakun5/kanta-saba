package dev.fugu.discord.hub.summary;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.logging.Logger;

/** OpenAI-compatible Kimi chat call. Logs sizes and latency only. */
public final class KimiSummaryClient implements SummaryModel {
    public interface Transport {
        Result post(String url, String bearer, String body, Duration timeout)
                throws IOException, InterruptedException;
    }

    public record Result(int status, String body) {}

    private final String apiKey;
    private final String completionsUrl;
    private final String model;
    private final Duration timeout;
    private final Logger logger;
    private static final long DEFAULT_RETRY_BACKOFF_MS = 1500L;

    private final Transport transport;
    private final HttpClient http;
    private final long retryBackoffMs;

    public KimiSummaryClient(
            String apiKey,
            String baseUrl,
            String model,
            Duration timeout,
            Logger logger,
            Transport transport) {
        this(apiKey, baseUrl, model, timeout, logger, transport, null, 0L);
    }

    KimiSummaryClient(
            String apiKey,
            String baseUrl,
            String model,
            Duration timeout,
            Logger logger,
            Transport transport,
            long retryBackoffMs) {
        this(apiKey, baseUrl, model, timeout, logger, transport, null, retryBackoffMs);
    }

    private KimiSummaryClient(
            String apiKey,
            String baseUrl,
            String model,
            Duration timeout,
            Logger logger,
            Transport transport,
            HttpClient http,
            long retryBackoffMs) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("kimi key");
        }
        this.apiKey = apiKey.strip();
        String root = baseUrl == null || baseUrl.isBlank() ? "https://api.moonshot.ai/v1" : baseUrl.strip();
        while (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        this.completionsUrl = root + "/chat/completions";
        this.model = model == null || model.isBlank() ? "kimi-k2.7-code" : model.strip();
        this.timeout = timeout == null ? Duration.ofSeconds(120) : timeout;
        this.logger = Objects.requireNonNull(logger, "logger");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.http = http;
        this.retryBackoffMs = Math.max(0L, retryBackoffMs);
    }

    public static KimiSummaryClient open(
            String apiKey, String baseUrl, String model, Duration timeout, Logger logger) {
        HttpClient http =
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(15))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
        Transport transport =
                (url, bearer, body, callTimeout) -> {
                    HttpRequest request =
                            HttpRequest.newBuilder(java.net.URI.create(url))
                                    .timeout(callTimeout)
                                    .header("Authorization", "Bearer " + bearer)
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                                    .build();
                    HttpResponse<String> response =
                            http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                    return new Result(response.statusCode(), response.body());
                };
        return new KimiSummaryClient(
                apiKey, baseUrl, model, timeout, logger, transport, http, DEFAULT_RETRY_BACKOFF_MS);
    }

    @Override
    public String complete(String system, String user) throws IOException {
        String body = SummaryJson.request(model, system == null ? "" : system, user == null ? "" : user);
        int inputChars = user == null ? 0 : user.length();
        long started = System.nanoTime();
        for (int attempt = 0; attempt < 2; attempt++) {
            Result result;
            try {
                result = transport.post(completionsUrl, apiKey, body, timeout);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                logFailure(started, "interrupted");
                throw new SummaryModel.Failure("interrupted");
            } catch (IOException ex) {
                if (attempt == 0 && retryableIo(ex)) {
                    sleepBeforeRetry(started);
                    continue;
                }
                String reason = retryableIo(ex) ? "timeout" : "io";
                logFailure(started, reason);
                throw new SummaryModel.Failure(reason);
            }
            if (retryableStatus(result.status()) && attempt == 0) {
                sleepBeforeRetry(started);
                continue;
            }
            if (result.status() < 200 || result.status() >= 300) {
                logFailure(started, "http-" + result.status());
                throw new SummaryModel.Failure("http-" + result.status());
            }
            String text = SummaryPrompt.stripFences(SummaryJson.messageContent(result.body()));
            if (text.isBlank()) {
                logFailure(started, "bad-response");
                throw new SummaryModel.Failure("bad-response");
            }
            long latencyMs = elapsedMs(started);
            logger.info(
                    "kimi summary inputChars="
                            + inputChars
                            + " outputChars="
                            + text.length()
                            + " latencyMs="
                            + latencyMs);
            return text;
        }
        logFailure(started, "failed");
        throw new SummaryModel.Failure("failed");
    }

    public void close() {
        if (http != null) {
            http.close();
        }
    }

    private void sleepBeforeRetry(long started) throws SummaryModel.Failure {
        if (retryBackoffMs <= 0L) {
            return;
        }
        try {
            Thread.sleep(retryBackoffMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            logFailure(started, "interrupted");
            throw new SummaryModel.Failure("interrupted");
        }
    }

    private void logFailure(long started, String reason) {
        logger.info("kimi summary failed reason=" + reason + " latencyMs=" + elapsedMs(started));
    }

    private static long elapsedMs(long started) {
        return Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
    }

    private static boolean retryableStatus(int status) {
        return status == 429 || status >= 500;
    }

    private static boolean retryableIo(IOException ex) {
        if (ex instanceof HttpTimeoutException || ex instanceof SummaryModel.Failure) {
            return ex instanceof HttpTimeoutException;
        }
        if (timeoutClass(ex)) {
            return true;
        }
        Throwable cause = ex.getCause();
        return cause instanceof IOException && timeoutClass((IOException) cause);
    }

    private static boolean timeoutClass(IOException ex) {
        String name = ex.getClass().getSimpleName();
        return name.contains("Timeout") || name.contains("Connect");
    }
}
