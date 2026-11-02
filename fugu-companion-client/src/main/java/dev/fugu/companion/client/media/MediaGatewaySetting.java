package dev.fugu.companion.client.media;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Pure precedence for the MediaGateway upload origin. */
public final class MediaGatewaySetting {
    public static final String DEFAULT_GATEWAY = "http://127.0.0.1:8787";

    private MediaGatewaySetting() {}

    /** Server hint first, then a clipboard session, then media.properties, then the built-in. */
    public static String choose(String serverGateway, String sessionGateway, String fileGateway) {
        return choose(serverGateway, sessionGateway, fileGateway, false);
    }

    /**
     * For a loopback server, use the gateway from media.properties first so a local player does not
     * send image bytes through the public tunnel. Remote servers keep the server hint first.
     */
    public static String choose(
            String serverGateway, String sessionGateway, String fileGateway, boolean localServer) {
        return uploadOrder(serverGateway, sessionGateway, fileGateway, localServer).get(0);
    }

    /** Upload candidates in the order they should be tried. Duplicates are removed. */
    public static List<String> uploadOrder(
            String serverGateway, String sessionGateway, String fileGateway, boolean localServer) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (localServer && nonBlank(fileGateway)) {
            out.add(normalize(fileGateway));
        }
        if (nonBlank(serverGateway)) {
            out.add(normalize(serverGateway));
        }
        if (nonBlank(sessionGateway)) {
            out.add(normalize(sessionGateway));
        }
        if (nonBlank(fileGateway)) {
            out.add(normalize(fileGateway));
        }
        if (out.isEmpty()) {
            out.add(DEFAULT_GATEWAY);
        }
        return List.copyOf(out);
    }

    /** True for a loopback host in a server address such as 127.0.0.1:1123 or [::1]:1123. */
    public static boolean isLoopbackAddress(String address) {
        if (address == null || address.isBlank()) {
            return false;
        }
        String value = address.trim();
        String host;
        if (value.startsWith("[")) {
            int end = value.indexOf(']');
            host = end > 0 ? value.substring(1, end) : value;
        } else {
            int firstColon = value.indexOf(':');
            int lastColon = value.lastIndexOf(':');
            host = firstColon >= 0 && firstColon == lastColon ? value.substring(0, firstColon) : value;
        }
        host = host.toLowerCase(Locale.ROOT);
        if (host.equals("localhost") || host.equals("::1") || host.equals("0:0:0:0:0:0:0:1")) {
            return true;
        }
        if (!host.startsWith("127.")) {
            return false;
        }
        String[] parts = host.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            try {
                int n = Integer.parseInt(part);
                if (n < 0 || n > 255) {
                    return false;
                }
            } catch (NumberFormatException ex) {
                return false;
            }
        }
        return true;
    }

    private static String normalize(String value) {
        String trimmed = value.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private static boolean nonBlank(String value) {
        return value != null && !value.isBlank();
    }
}
