package dev.fugu.proposal.bridge;

import java.util.List;
import java.util.UUID;

/** Optional UUID allowlist for dual approval. Empty means any permitted OP may approve. */
final class ApproverPolicy {
    private ApproverPolicy() {}

    static boolean allowed(UUID actor, List<String> allowlist) {
        if (allowlist == null || allowlist.isEmpty()) {
            return true;
        }
        if (actor == null) {
            return false;
        }
        String id = actor.toString();
        for (String entry : allowlist) {
            if (entry != null && entry.trim().equalsIgnoreCase(id)) {
                return true;
            }
        }
        return false;
    }
}
