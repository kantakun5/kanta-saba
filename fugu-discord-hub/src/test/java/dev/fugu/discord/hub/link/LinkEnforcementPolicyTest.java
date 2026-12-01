package dev.fugu.discord.hub.link;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LinkEnforcementPolicyTest {
    @Test
    void emptyAllowlistWithoutDiscordSrvFailsClosed() {
        assertTrue(LinkEnforcementPolicy.shouldEnforce(true, false, 0));
    }

    @Test
    void discordSrvOrAllowlistEnablesEnforcement() {
        assertTrue(LinkEnforcementPolicy.shouldEnforce(true, true, 0));
        assertTrue(LinkEnforcementPolicy.shouldEnforce(true, false, 1));
    }

    @Test
    void configuredFalseNeverEnforces() {
        assertFalse(LinkEnforcementPolicy.shouldEnforce(false, true, 10));
    }
}
