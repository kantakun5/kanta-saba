package dev.fugu.proposal.bridge;

/** Fail-closed policy for the proposal HMAC secret. */
final class ProposalSecretPolicy {
    static final String DEV_SECRET = "dev-only-change-me";

    private ProposalSecretPolicy() {}

    static boolean allowed(String secret, boolean allowDevSecret, boolean production) {
        if (secret == null || secret.isBlank()) {
            return false;
        }
        if (!printableAscii(secret)) {
            return false;
        }
        if (production && secret.length() < 16) {
            return false;
        }
        if (!DEV_SECRET.equals(secret)) {
            return true;
        }
        return !production && allowDevSecret;
    }

    private static boolean printableAscii(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }
}
