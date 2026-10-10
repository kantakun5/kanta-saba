package dev.fugu.api.entitlement;

import java.util.UUID;

/** Read-only mailbox size for player GUIs (AVAILABLE entitlements). */
public interface MailboxPendingQuery {
    int availableCount(UUID playerId);
}
