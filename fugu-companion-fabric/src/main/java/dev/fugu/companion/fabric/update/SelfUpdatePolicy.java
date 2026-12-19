package dev.fugu.companion.fabric.update;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * セルフ更新パッチの検証ポリシー（job 改ざん対策の二重検証を含む）。
 * URL は https かつホスト www.knt5.com / knt5.com のみ、userinfo と非既定ポートは拒否する。
 *
 * <p>B-P3-1: パッチ種別ごとのサイズ上限の正本は mod 側 SelfUpdatePlan
 * （Companion 100MiB / Fabric API 20MiB を種別ごとに判定）である。job.properties 契約には
 * 種別（kind）を持たないため、ヘルパーは全パッチ共通で 100MiB を防御上限として検証する。</p>
 */
public final class SelfUpdatePolicy {
    public static final long MAX_PATCH_BYTES = 100L * 1024L * 1024L;

    private SelfUpdatePolicy() {
    }

    public static boolean isAllowedDownloadUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c <= 0x20 || c == 0x7f || c == '\\') {
                return false;
            }
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            return false;
        }
        if (uri.getScheme() == null || !"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        if (uri.getUserInfo() != null) {
            return false;
        }
        if (uri.getFragment() != null) {
            return false;
        }
        String host = uri.getHost();
        if (host == null) {
            return false;
        }
        if (!"www.knt5.com".equalsIgnoreCase(host) && !"knt5.com".equalsIgnoreCase(host)) {
            return false;
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            return false;
        }
        String path = uri.getRawPath();
        return path != null && !path.isBlank();
    }

    public static void requireAllowedDownloadUrl(String url) {
        if (!isAllowedDownloadUrl(url)) {
            throw new IllegalArgumentException("invalid download url");
        }
    }

    public static boolean isValidSha256(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    public static String normalizeSha256(String value) {
        if (!isValidSha256(value)) {
            throw new IllegalArgumentException("invalid sha256");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    public static boolean isValidJarFilename(String filename) {
        if (filename == null || filename.isBlank() || filename.length() > 255 || filename.length() <= 4) {
            return false;
        }
        if (!filename.trim().equals(filename)) {
            return false;
        }
        if (!filename.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            return false;
        }
        if (filename.contains("..") || filename.contains("/") || filename.contains("\\")) {
            return false;
        }
        if (filename.startsWith(".")) {
            return false;
        }
        for (int i = 0; i < filename.length(); i++) {
            char c = filename.charAt(i);
            if (Character.isISOControl(c) || "/\\:*?\"<>|".indexOf(c) >= 0) {
                return false;
            }
        }
        return true;
    }

    public static void validatePatch(String filename, String url, String sha256, long sizeBytes) {
        if (!isValidJarFilename(filename)) {
            throw new IllegalArgumentException("invalid filename");
        }
        requireAllowedDownloadUrl(url);
        normalizeSha256(sha256);
        if (sizeBytes <= 0 || sizeBytes > MAX_PATCH_BYTES) {
            throw new IllegalArgumentException("invalid size");
        }
    }
}
