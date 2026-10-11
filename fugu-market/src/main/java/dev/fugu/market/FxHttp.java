package dev.fugu.market;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Blocking HTTP for the async FX task. Never call this on the server thread. */
public final class FxHttp {
    private final HttpClient client =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();

    public String get(String url, int timeoutSeconds) throws IOException, InterruptedException {
        HttpRequest request =
                HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(Math.max(2, timeoutSeconds)))
                        .header("User-Agent", "FuguMarket/0.1 (private friends server)")
                        .header("Accept", "application/json, application/xml, text/xml, */*")
                        .GET()
                        .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() / 100 != 2) {
            throw new IOException("fx http " + response.statusCode());
        }
        return response.body();
    }
}
