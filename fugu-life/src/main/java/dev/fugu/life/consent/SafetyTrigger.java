package dev.fugu.life.consent;

/**
 * The seven clock-independent safety-stop triggers (spec 3.6.5, N2). All seven are
 * handled by the identical immediate in-memory force-stop gate.
 */
public enum SafetyTrigger {
    USER_REVOKE,
    PARTY_LEAVE,
    DISCONNECT,
    DEATH,
    WORLD_CHANGE,
    PROTECTION_CHANGE,
    PROVIDER_UNHEALTHY
}
