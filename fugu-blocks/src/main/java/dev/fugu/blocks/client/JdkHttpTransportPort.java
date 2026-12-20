package dev.fugu.blocks.client;

import dev.fugu.contracts.blocks.CustomBlockContract;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Production {@link HttpTransportPort} on {@code java.net.http.HttpClient}:
 * redirects are never followed ({@link HttpClient.Redirect#NEVER}) and every
 * request carries a bounded timeout. Bodies are UTF-8 text on the loopback
 * JSON/texture contracts; no secret, prompt or payload is ever logged here.
 */
public final class JdkHttpTransportPort implements HttpTransportPort {

    private final HttpClient client;
    private final Duration requestTimeout;

    public JdkHttpTransportPort(Duration requestTimeout) {
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public JdkHttpTransportPort() {
        this(Duration.ofMillis(CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS));
    }

    @Override
    public CompletableFuture<Response> send(Request request) {
        Objects.requireNonNull(request, "request");
        HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri())
                .timeout(requestTimeout);
        request.headers().forEach(builder::header);
        byte[] body = request.body();
        builder.method(request.method(),
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofByteArray(body));
        return client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(resp -> new Response(resp.statusCode(), resp.body()));
    }
}
