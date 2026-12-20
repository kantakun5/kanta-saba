package dev.fugu.core.companion;

import dev.fugu.api.companion.CompanionSessionService;

/**
 * Core-owned Companion session ledger (B-302): the thread-safe in-memory implementation shared
 * between the hub {@code HELLO} writer (via the Bukkit {@code CompanionSessionService}
 * registration owned by {@code FuguCorePlugin}) and synchronous guard verification.
 */
public final class CompanionSessionCore extends CompanionSessionService.InMemory {}
