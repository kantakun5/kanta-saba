package dev.fugu.life.ledger;

/**
 * Sandbox-local copy of the two-state core availability flag (spec 3.2.4): {@code ACTIVE}
 * permits new money movement in procedures A/B/C; {@code MAINTENANCE} (same generation,
 * independently toggled) permits only the four local operations — read-only query, IN_FLIGHT
 * normalization, already-committed local completion apply, and confirmed-conflict local
 * quarantine. Kept distinct from any error code such as {@code MAINTENANCE_REQUIRED}.
 */
public enum CoreLocalState {
    ACTIVE,
    MAINTENANCE
}
