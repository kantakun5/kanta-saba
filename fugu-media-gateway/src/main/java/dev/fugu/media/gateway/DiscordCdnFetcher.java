package dev.fugu.media.gateway;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Optional;

/** Downloads a Discord CDN object with host checks on every redirect. No DNS inside {@link #follow}. */
public final class DiscordCdnFetcher {
    public static final int MAX_REDIRECTS = 3;

    public record Exchange(int status, String location, byte[] body, String contentType) {}

    @FunctionalInterface
    public interface Transport {
        Exchange open(URI uri) throws IOException, CdnRejected;
    }

    public static final class CdnRejected extends Exception {
        private final String code;

        public CdnRejected(String code) {
            super(code);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public record Download(byte[] body, String contentType) {}

    private DiscordCdnFetcher() {}

    public static Download follow(URI start, Transport transport, int maxBytes, int maxRedirects)
            throws IOException, CdnRejected {
        if (start == null || transport == null) {
            throw new CdnRejected("BAD_URL");
        }
        URI current = start;
        int hops = Math.max(0, maxRedirects);
        for (int i = 0; i <= hops; i++) {
            Optional<String> bad = DiscordCdnUrls.reject(current);
            if (bad.isPresent()) {
                throw new CdnRejected(bad.get());
            }
            Exchange ex = transport.open(current);
            int status = ex.status();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                if (i == hops) {
                    throw new CdnRejected("TOO_MANY_REDIRECTS");
                }
                if (ex.location() == null || ex.location().isBlank()) {
                    throw new CdnRejected("BAD_REDIRECT");
                }
                current = current.resolve(ex.location());
                continue;
            }
            if (status != 200) {
                throw new CdnRejected("CDN_HTTP");
            }
            byte[] body = ex.body() == null ? new byte[0] : ex.body();
            if (body.length == 0) {
                throw new CdnRejected("EMPTY");
            }
            if (body.length > maxBytes) {
                throw new CdnRejected("OVERSIZED");
            }
            return new Download(body, ex.contentType());
        }
        throw new CdnRejected("TOO_MANY_REDIRECTS");
    }

    public static Transport http(int connectTimeoutMs, int readTimeoutMs, int maxBytes) {
        return uri -> {
            Optional<String> dns = DiscordCdnUrls.rejectResolved(uri.getHost());
            if (dns.isPresent()) {
                throw new CdnRejected(dns.get());
            }
            HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("User-Agent", "FuguMediaGateway");
            conn.setRequestProperty("Accept", "image/png,image/jpeg,image/gif,image/webp");
            try {
                int status = conn.getResponseCode();
                String location = conn.getHeaderField("Location");
                String type = conn.getContentType();
                if (status != 200) {
                    return new Exchange(status, location, new byte[0], type);
                }
                InputStream in = conn.getInputStream();
                byte[] body = in == null ? new byte[0] : in.readNBytes(maxBytes + 1);
                return new Exchange(status, location, body, type);
            } finally {
                conn.disconnect();
            }
        };
    }
}
