package dev.fugu.map.gateway.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Strict HTTP/1.1 parser enforcing bounded headers (16 KiB) and bounded body (64 KiB)
 * with request-smuggling guards.
 */
public final class HttpParser {
    public static final int MAX_HEADER_BYTES = 16 * 1024;
    public static final int MAX_BODY_BYTES = 64 * 1024;

    private HttpParser() {
    }

    public static final class HttpParseException extends IOException {
        private final int status;
        private final String errorCode;

        public HttpParseException(int status, String errorCode, String message) {
            super(message);
            this.status = status;
            this.errorCode = errorCode;
        }

        public int status() {
            return status;
        }

        public String errorCode() {
            return errorCode;
        }
    }

    public static Optional<HttpRequest> parse(InputStream in, String remoteAddress) throws IOException {
        byte[] headerBlock = readHeaderBlock(in);
        if (headerBlock == null) {
            return Optional.empty();
        }
        if (headerBlock.length == 0) {
            throw new HttpParseException(400, "empty_request_line", "Empty request line");
        }
        String rawHeaders = new String(headerBlock, StandardCharsets.ISO_8859_1);
        String[] lines = rawHeaders.split("\r\n", -1);
        if (lines.length == 0 || lines[0].isEmpty()) {
            throw new HttpParseException(400, "empty_request_line", "Empty request line");
        }
        // Validate no stray bare CR/LF inside header lines.
        for (String line : lines) {
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '\r' || c == '\n' || c == '\0') {
                    throw new HttpParseException(400, "malformed_line_ending", "Control character in header");
                }
            }
        }

        // Request line: METHOD SP request-target SP HTTP/1.x
        String requestLine = lines[0];
        int sp1 = requestLine.indexOf(' ');
        int sp2 = sp1 >= 0 ? requestLine.indexOf(' ', sp1 + 1) : -1;
        if (sp1 <= 0 || sp2 <= sp1 + 1 || requestLine.indexOf(' ', sp2 + 1) >= 0) {
            throw new HttpParseException(400, "malformed_request_line", "Invalid HTTP request line");
        }
        String method = requestLine.substring(0, sp1);
        String rawTarget = requestLine.substring(sp1 + 1, sp2);
        String version = requestLine.substring(sp2 + 1);
        validateMethod(method);
        if (!"HTTP/1.1".equals(version) && !"HTTP/1.0".equals(version)) {
            throw new HttpParseException(400, "unsupported_http_version", "Unsupported HTTP version: " + version);
        }

        ParsedTarget target = parseTarget(rawTarget);

        Map<String, String> headers = new LinkedHashMap<>();
        Long contentLength = null;
        boolean hasHost = false;
        boolean hasTransferEncoding = false;

        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty()) {
                continue;
            }
            if (line.charAt(0) == ' ' || line.charAt(0) == '\t') {
                throw new HttpParseException(400, "obsolete_line_folding", "Header line folding is forbidden");
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw new HttpParseException(400, "malformed_header", "Missing colon in header");
            }
            String rawName = line.substring(0, colon);
            validateHeaderName(rawName);
            String name = rawName.toLowerCase(Locale.ROOT);
            String value = trimOws(line.substring(colon + 1));
            validateHeaderValue(value);

            if ("host".equals(name)) {
                if (hasHost) {
                    throw new HttpParseException(400, "duplicate_host", "Multiple Host headers are forbidden");
                }
                hasHost = true;
            } else if ("content-length".equals(name)) {
                long parsedLen = parseContentLength(value);
                if (contentLength != null) {
                    throw new HttpParseException(400, "duplicate_content_length", "Multiple Content-Length headers are forbidden");
                }
                contentLength = parsedLen;
            } else if ("transfer-encoding".equals(name)) {
                hasTransferEncoding = true;
            }

            if ("cookie".equals(name)) {
                headers.merge(name, value, (a, b) -> a + "; " + b);
            } else {
                headers.merge(name, value, (a, b) -> a + ", " + b);
            }
        }

        if ("HTTP/1.1".equals(version) && !hasHost) {
            throw new HttpParseException(400, "missing_host", "HTTP/1.1 requires Host header");
        }
        if (hasTransferEncoding) {
            throw new HttpParseException(400, "unsupported_transfer_encoding", "Transfer-Encoding is not supported");
        }

        byte[] body = new byte[0];
        if (contentLength != null && contentLength > 0) {
            if (contentLength > MAX_BODY_BYTES) {
                throw new HttpParseException(413, "payload_too_large", "Request body exceeds 64 KiB limit");
            }
            int len = (int) contentLength.longValue();
            body = in.readNBytes(len);
            if (body.length != len) {
                throw new HttpParseException(400, "truncated_body", "Request body truncated before Content-Length");
            }
        }

        return Optional.of(new HttpRequest(
                method,
                rawTarget,
                target.path,
                target.rawPathAndQuery,
                target.queryString,
                target.queryParams,
                version,
                headers,
                body,
                remoteAddress));
    }

    private static byte[] readHeaderBlock(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(1024);
        int state = 0; // tracks 


        while (true) {
            int b = in.read();
            if (b < 0) {
                if (buf.size() == 0) {
                    return null;
                }
                throw new HttpParseException(400, "incomplete_headers", "Unexpected EOF while reading headers");
            }
            if (buf.size() >= MAX_HEADER_BYTES) {
                throw new HttpParseException(431, "headers_too_large", "Headers exceed 16 KiB limit");
            }
            buf.write(b);
            if (b == '\r') {
                state = (state == 0 || state == 2) ? state + 1 : 1;
            } else if (b == '\n') {
                if (state == 1) {
                    state = 2;
                } else if (state == 3) {
                    byte[] full = buf.toByteArray();
                    // Strip trailing 


                    byte[] trimmed = new byte[full.length - 4];
                    System.arraycopy(full, 0, trimmed, 0, trimmed.length);
                    return trimmed;
                } else {
                    throw new HttpParseException(400, "bare_lf", "Bare LF without CR in HTTP headers");
                }
            } else {
                if (state == 1 || state == 3) {
                    throw new HttpParseException(400, "bare_cr", "Bare CR without LF in HTTP headers");
                }
                state = 0;
            }
        }
    }

    private static void validateMethod(String method) throws HttpParseException {
        if (method.isEmpty() || method.length() > 16) {
            throw new HttpParseException(400, "invalid_method", "Invalid HTTP method");
        }
        for (int i = 0; i < method.length(); i++) {
            char c = method.charAt(i);
            if (c < 'A' || c > 'Z') {
                throw new HttpParseException(400, "invalid_method", "Invalid HTTP method: " + method);
            }
        }
    }

    private static void validateHeaderName(String name) throws HttpParseException {
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!isTokenChar(c)) {
                throw new HttpParseException(400, "invalid_header_name", "Invalid character in header name");
            }
        }
    }

    private static void validateHeaderValue(String value) throws HttpParseException {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < 0x20 && c != '\t') || c == 0x7F) {
                throw new HttpParseException(400, "invalid_header_value", "Control character in header value");
            }
        }
    }

    private static boolean isTokenChar(char c) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
            return true;
        }
        return "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
    }

    private static String trimOws(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (s.charAt(start) == ' ' || s.charAt(start) == '\t')) {
            start++;
        }
        while (end > start && (s.charAt(end - 1) == ' ' || s.charAt(end - 1) == '\t')) {
            end--;
        }
        return s.substring(start, end);
    }

    private static long parseContentLength(String value) throws HttpParseException {
        if (value.isEmpty()) {
            throw new HttpParseException(400, "invalid_content_length", "Empty Content-Length");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                throw new HttpParseException(400, "invalid_content_length", "Non-numeric Content-Length");
            }
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw new HttpParseException(413, "payload_too_large", "Content-Length overflow");
        }
    }

    private record ParsedTarget(String path, String rawPathAndQuery, String queryString,
            Map<String, String> queryParams) {
    }

    private static ParsedTarget parseTarget(String rawTarget) throws HttpParseException {
        if (rawTarget.isEmpty() || rawTarget.charAt(0) != '/') {
            throw new HttpParseException(400, "invalid_target", "Request target must be origin-form");
        }
        for (int i = 0; i < rawTarget.length(); i++) {
            char c = rawTarget.charAt(i);
            if (c <= 0x20 || c >= 0x7F || c == '#') {
                throw new HttpParseException(400, "invalid_target", "Illegal character in request target");
            }
        }
        // Guard against protocol-relative //host redirects
        String safeRawPathAndQuery = rawTarget.startsWith("//") ? "/" + rawTarget.replaceFirst("^/+", "") : rawTarget;
        int qIdx = rawTarget.indexOf('?');
        String rawPath = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;
        String query = qIdx >= 0 ? rawTarget.substring(qIdx + 1) : "";
        String decodedPath = decodePercentUtf8(rawPath, false);
        if (decodedPath.indexOf('\0') >= 0) {
            throw new HttpParseException(400, "invalid_target", "NUL byte in path");
        }
        Map<String, String> queryParams = parseQueryParams(query);
        return new ParsedTarget(decodedPath, safeRawPathAndQuery, query, queryParams);
    }

    private static Map<String, String> parseQueryParams(String query) throws HttpParseException {
        if (query == null || query.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        String[] pairs = query.split("&", -1);
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
            String rawVal = eq >= 0 ? pair.substring(eq + 1) : "";
            String key = decodeQueryComponent(rawKey);
            String val = decodeQueryComponent(rawVal);
            out.putIfAbsent(key, val);
        }
        return out;
    }

    private static String decodeQueryComponent(String s) throws HttpParseException {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw new HttpParseException(400, "invalid_query_encoding", "Invalid query percent encoding");
        }
    }

    private static String decodePercentUtf8(String s, boolean plusAsSpace) throws HttpParseException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '+') {
                out.write(plusAsSpace ? ' ' : '+');
            } else if (c == '%') {
                if (i + 2 >= s.length()) {
                    throw new HttpParseException(400, "invalid_percent_encoding", "Truncated percent escape");
                }
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    throw new HttpParseException(400, "invalid_percent_encoding", "Invalid hex in percent escape");
                }
                out.write((hi << 4) | lo);
                i += 2;
            } else {
                out.write(c);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(out.toByteArray()))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new HttpParseException(400, "invalid_utf8_path", "Invalid UTF-8 in path");
        }
    }
}
