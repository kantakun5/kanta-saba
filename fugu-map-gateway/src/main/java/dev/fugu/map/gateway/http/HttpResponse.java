package dev.fugu.map.gateway.http;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Mutable-builder / serializable HTTP/1.1 response supporting multi-value headers
 * (e.g., multiple {@code Set-Cookie}) and {@code HEAD} body omission.
 */
public final class HttpResponse {
    private final int status;
    private final String reasonPhrase;
    private final Map<String, HeaderEntry> headers = new LinkedHashMap<>();
    private final byte[] body;

    private static final class HeaderEntry {
        final String displayName;
        final List<String> values = new ArrayList<>();

        HeaderEntry(String displayName) {
            this.displayName = displayName;
        }
    }

    private HttpResponse(int status, String reasonPhrase, byte[] body) {
        this.status = status;
        this.reasonPhrase = reasonPhrase == null ? defaultReason(status) : sanitizeHeaderValue(reasonPhrase);
        this.body = body == null ? new byte[0] : body.clone();
    }

    public static HttpResponse of(int status, String contentType, byte[] body) {
        HttpResponse resp = new HttpResponse(status, defaultReason(status), body);
        if (contentType != null && !contentType.isBlank()) {
            resp.setHeader("Content-Type", contentType);
        }
        return resp;
    }

    public static HttpResponse text(int status, String contentType, String text) {
        byte[] bytes = text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
        return of(status, contentType, bytes);
    }

    public static HttpResponse json(int status, String json) {
        return text(status, "application/json; charset=utf-8", json == null ? "{}" : json);
    }

    public static HttpResponse redirect(int status, String location) {
        HttpResponse resp = new HttpResponse(status, defaultReason(status), new byte[0]);
        resp.setHeader("Location", Objects.requireNonNull(location, "location"));
        return resp;
    }

    public static HttpResponse empty(int status) {
        return new HttpResponse(status, defaultReason(status), new byte[0]);
    }

    public HttpResponse setHeader(String name, String value) {
        String cleanName = sanitizeHeaderName(name);
        String cleanVal = sanitizeHeaderValue(value);
        String key = cleanName.toLowerCase(Locale.ROOT);
        HeaderEntry entry = new HeaderEntry(cleanName);
        entry.values.add(cleanVal);
        headers.put(key, entry);
        return this;
    }

    public HttpResponse addHeader(String name, String value) {
        if (value == null || value.isBlank()) {
            return this;
        }
        String cleanName = sanitizeHeaderName(name);
        String cleanVal = sanitizeHeaderValue(value);
        String key = cleanName.toLowerCase(Locale.ROOT);
        HeaderEntry entry = headers.computeIfAbsent(key, ignored -> new HeaderEntry(cleanName));
        entry.values.add(cleanVal);
        return this;
    }

    public HttpResponse setHeaderIfAbsent(String name, String value) {
        String key = sanitizeHeaderName(name).toLowerCase(Locale.ROOT);
        if (!headers.containsKey(key)) {
            setHeader(name, value);
        }
        return this;
    }

    public int status() {
        return status;
    }

    public String reasonPhrase() {
        return reasonPhrase;
    }

    public byte[] body() {
        return body.clone();
    }

    public String firstHeader(String name) {
        if (name == null) {
            return null;
        }
        HeaderEntry entry = headers.get(name.toLowerCase(Locale.ROOT));
        return entry == null || entry.values.isEmpty() ? null : entry.values.get(0);
    }

    public List<String> headerValues(String name) {
        if (name == null) {
            return List.of();
        }
        HeaderEntry entry = headers.get(name.toLowerCase(Locale.ROOT));
        return entry == null ? List.of() : Collections.unmodifiableList(entry.values);
    }

    public void writeTo(OutputStream out, boolean headRequest) throws IOException {
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reasonPhrase).append("\r\n");
        for (HeaderEntry entry : headers.values()) {
            String key = entry.displayName.toLowerCase(Locale.ROOT);
            if ("content-length".equals(key) || "connection".equals(key)) {
                continue;
            }
            for (String val : entry.values) {
                sb.append(entry.displayName).append(": ").append(val).append("\r\n");
            }
        }
        if (status != 101 && status != 204 && status != 304) {
            sb.append("Content-Length: ").append(body.length).append("\r\n");
        }
        if (status == 101) {
            sb.append("Connection: Upgrade\r\n");
        } else {
            sb.append("Connection: close\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!headRequest && status != 101 && status != 204 && status != 304 && body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    private static String sanitizeHeaderName(String name) {
        Objects.requireNonNull(name, "header name");
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Header name must not be blank");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x20 || c >= 0x7F || c == ':') {
                throw new IllegalArgumentException("Invalid header name character");
            }
        }
        return trimmed;
    }

    private static String sanitizeHeaderValue(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder clean = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < 0x20 && c != '\t') || c == 0x7F) {
                continue;
            }
            clean.append(c);
        }
        return clean.toString().trim();
    }

    public static String defaultReason(int status) {
        return switch (status) {
            case 101 -> "Switching Protocols";
            case 200 -> "OK";
            case 204 -> "No Content";
            case 206 -> "Partial Content";
            case 301 -> "Moved Permanently";
            case 302 -> "Found";
            case 304 -> "Not Modified";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 413 -> "Content Too Large";
            case 416 -> "Range Not Satisfiable";
            case 429 -> "Too Many Requests";
            case 431 -> "Request Header Fields Too Large";
            case 500 -> "Internal Server Error";
            case 502 -> "Bad Gateway";
            case 503 -> "Service Unavailable";
            default -> "Status " + status;
        };
    }
}
