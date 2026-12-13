package dev.fugu.map.gateway.proxy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Shared bounded HTTP fetcher and media magic validators for gateway proxies.
 */
final class ProxyHttpSupport {
    static final int MAX_SMALL_MEDIA_BYTES = 64 * 1024;
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(3);

    record UpstreamResult(int status, String contentType, String contentRange, String etag, byte[] body) {
        UpstreamResult {
            body = body == null ? new byte[0] : body.clone();
        }
    }

    @FunctionalInterface
    interface UpstreamFetcher {
        UpstreamResult fetch(URI uri, Map<String, String> headers, int maxBodyBytes) throws IOException;
    }

    private ProxyHttpSupport() {
    }

    static String validateLoopbackBaseUrl(String baseUrl) {
        Objects.requireNonNull(baseUrl, "mediaGatewayBaseUrl");
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        URI uri = URI.create(trimmed);
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalStateException("mediaGatewayBaseUrl must be http/https: " + baseUrl);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalStateException("mediaGatewayBaseUrl missing host: " + baseUrl);
        }
        InetAddress[] addrs;
        try {
            addrs = InetAddress.getAllByName(host);
        } catch (UnknownHostException ex) {
            throw new IllegalStateException("mediaGatewayBaseUrl host unresolvable: " + host, ex);
        }
        if (addrs == null || addrs.length == 0) {
            throw new IllegalStateException("mediaGatewayBaseUrl resolved no addresses: " + host);
        }
        for (InetAddress addr : addrs) {
            if (addr == null || !addr.isLoopbackAddress()) {
                throw new IllegalStateException(
                        "mediaGatewayBaseUrl must be loopback (fail-closed): " + host);
            }
        }
        return trimmed;
    }

    static UpstreamFetcher defaultHttpFetcher() {
        return httpFetcher(DEFAULT_TIMEOUT);
    }

    static UpstreamFetcher httpFetcher(Duration totalTimeout) {
        Objects.requireNonNull(totalTimeout, "totalTimeout");
        long timeoutMs = Math.max(1L, totalTimeout.toMillis());
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(totalTimeout)
                .build();
        return (uri, headers, maxBodyBytes) -> {
            HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                    .GET()
                    .timeout(totalTimeout);
            if (headers != null) {
                for (Map.Entry<String, String> h : headers.entrySet()) {
                    if (h.getKey() != null && h.getValue() != null) {
                        req.header(h.getKey(), h.getValue());
                    }
                }
            }
            HttpResponse.BodyHandler<byte[]> handler = responseInfo -> {
                long contentLength = responseInfo.headers().firstValueAsLong("Content-Length").orElse(-1L);
                if (contentLength > maxBodyBytes) {
                    return new RejectingBodySubscriber(
                            new BodyTooLargeException("Content-Length exceeds " + maxBodyBytes + ": " + contentLength));
                }
                return new BoundedBodySubscriber(maxBodyBytes);
            };
            CompletableFuture<HttpResponse<byte[]>> rawFuture = client.sendAsync(req.build(), handler);
            try {
                HttpResponse<byte[]> rsp = rawFuture.get(timeoutMs, TimeUnit.MILLISECONDS);
                return new UpstreamResult(
                        rsp.statusCode(),
                        rsp.headers().firstValue("Content-Type").orElse(""),
                        rsp.headers().firstValue("Content-Range").orElse(null),
                        rsp.headers().firstValue("ETag").orElse(null),
                        rsp.body());
            } catch (TimeoutException ex) {
                rawFuture.cancel(true);
                throw new IOException("HTTP request timed out after " + timeoutMs + "ms", ex);
            } catch (ExecutionException ex) {
                rawFuture.cancel(true);
                Throwable cause = ex.getCause();
                if (cause instanceof BodyTooLargeException btl) {
                    throw btl;
                }
                if (cause instanceof TimeoutException) {
                    throw new IOException("HTTP request timed out after " + timeoutMs + "ms", cause);
                }
                if (cause instanceof IOException ioe) {
                    throw ioe;
                }
                throw new IOException("HTTP request failed: " + (cause != null ? cause.getMessage() : ex.getMessage()), cause);
            } catch (InterruptedException ex) {
                rawFuture.cancel(true);
                Thread.currentThread().interrupt();
                throw new IOException("HTTP request interrupted", ex);
            }
        };
    }

    private static final class RejectingBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final Throwable error;
        private final CompletableFuture<byte[]> future = new CompletableFuture<>();

        RejectingBodySubscriber(Throwable error) {
            this.error = error;
            this.future.completeExceptionally(error);
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            subscription.cancel();
        }

        @Override
        public void onNext(List<ByteBuffer> item) {
        }

        @Override
        public void onError(Throwable throwable) {
            future.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            future.completeExceptionally(error);
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return future;
        }
    }

    private static final class BoundedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final int maxBytes;
        private final CompletableFuture<byte[]> future = new CompletableFuture<>();
        private final ByteArrayOutputStream out;
        private Flow.Subscription subscription;
        private int received;
        private boolean failed;

        BoundedBodySubscriber(int maxBytes) {
            this.maxBytes = Math.max(0, maxBytes);
            this.out = new ByteArrayOutputStream(Math.min(this.maxBytes, 8192));
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (failed) {
                return;
            }
            for (ByteBuffer buf : items) {
                int rem = buf.remaining();
                if (rem > maxBytes - received) {
                    failed = true;
                    if (subscription != null) {
                        subscription.cancel();
                    }
                    future.completeExceptionally(
                            new BodyTooLargeException("upstream body exceeds limit " + maxBytes));
                    return;
                }
                byte[] tmp = new byte[rem];
                buf.get(tmp);
                out.write(tmp, 0, rem);
                received += rem;
            }
        }

        @Override
        public void onError(Throwable throwable) {
            if (!failed) {
                failed = true;
                future.completeExceptionally(throwable);
            }
        }

        @Override
        public void onComplete() {
            if (!failed) {
                future.complete(out.toByteArray());
            }
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return future;
        }
    }

    static boolean isPngMagic(byte[] data) {
        return data != null && data.length >= 8
                && (data[0] & 0xFF) == 0x89
                && data[1] == 0x50
                && data[2] == 0x4E
                && data[3] == 0x47
                && data[4] == 0x0D
                && data[5] == 0x0A
                && data[6] == 0x1A
                && data[7] == 0x0A;
    }

    static boolean isJpegMagic(byte[] data) {
        return data != null && data.length >= 3
                && (data[0] & 0xFF) == 0xFF
                && (data[1] & 0xFF) == 0xD8
                && (data[2] & 0xFF) == 0xFF;
    }

    static boolean isGifMagic(byte[] data) {
        if (data == null || data.length < 6) {
            return false;
        }
        return data[0] == 'G' && data[1] == 'I' && data[2] == 'F' && data[3] == '8'
                && (data[4] == '7' || data[4] == '9') && data[5] == 'a';
    }

    static final class BodyTooLargeException extends IOException {
        BodyTooLargeException(String message) {
            super(message);
        }
    }
}
