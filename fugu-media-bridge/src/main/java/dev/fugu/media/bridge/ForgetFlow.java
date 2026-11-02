package dev.fugu.media.bridge;

/** Pure decision for /media forget: local removal only after a successful gateway outcome. */
final class ForgetFlow {
    private ForgetFlow() {}

    static boolean removeLocal(boolean gatewayOk, String code) {
        if (gatewayOk) {
            return true;
        }
        if (code == null) {
            return false;
        }
        return "ASSET_DELETED".equals(code)
                || "ASSET_EXPIRED".equals(code)
                || "UNKNOWN_ASSET".equals(code);
    }
}
