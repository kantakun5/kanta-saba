package dev.fugu.companion.client.media;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * Per-connection gateway hint received from the current server, plus the local fallback chosen
 * when the server itself is loopback. Never written to disk.
 */
public final class MediaGatewayState {
    private static volatile String serverGateway = "";
    private static volatile String serverGrant = "";
    private static volatile String localGateway = "";
    private static volatile boolean localServer;

    private MediaGatewayState() {}

    public static void accept(String gateway) {
        accept(gateway, "");
    }

    public static void accept(String gateway, String grant) {
        serverGateway = gateway == null ? "" : gateway.trim();
        serverGrant = grant == null ? "" : grant.trim();
    }

    /** Gateway from media.properties, used only when the current server is loopback. */
    public static void localGateway(String gateway) {
        localGateway = gateway == null ? "" : gateway.trim();
    }

    public static String localGateway() {
        return localGateway;
    }

    public static void localServer(boolean value) {
        localServer = value;
    }

    public static boolean localServer() {
        return localServer;
    }

    /** Replaces the offer's public URL with the local gateway only for a loopback server. */
    public static String fetchGateway(String offeredGateway) {
        if (localServer && !localGateway.isBlank()) {
            return normalize(localGateway);
        }
        return offeredGateway == null ? "" : normalize(offeredGateway);
    }

    /** Fetch candidates: local gateway first for a loopback server, then the offer's URL. */
    public static List<String> fetchOrder(String offeredGateway) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (localServer && !localGateway.isBlank()) {
            out.add(normalize(localGateway));
        }
        if (offeredGateway != null && !offeredGateway.isBlank()) {
            out.add(normalize(offeredGateway));
        }
        return List.copyOf(out);
    }

    private static String normalize(String value) {
        String trimmed = value.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    public static void clear() {
        serverGateway = "";
        serverGrant = "";
        localServer = false;
    }

    public static String serverGateway() {
        return serverGateway;
    }

    public static String serverGrant() {
        return serverGrant;
    }
}
