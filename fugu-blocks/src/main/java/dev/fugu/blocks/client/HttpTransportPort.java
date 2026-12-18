package dev.fugu.blocks.client;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Test-substitutable HTTP transport port for the Worker/Gateway loopback
 * clients. Production uses {@link JdkHttpTransportPort}
 * ({@code java.net.http.HttpClient} with redirects never followed); unit
 * tests substitute a recording fake so no socket is opened.
 */
public interface HttpTransportPort {

    /** One outbound HTTP request. Headers/body are defensively copied. */
    record Request(String method, URI uri, Map<String, String> headers, byte[] body) {
        public Request {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(uri, "uri");
            LoopbackGuard.requireLoopback(uri);
            headers = headers == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(headers));
            body = body == null ? null : body.clone();
        }

        @Override
        public byte[] body() {
            return body == null ? null : body.clone();
        }
    }

    record Response(int statusCode, String body) {}

    CompletableFuture<Response> send(Request request);
}
