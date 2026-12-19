package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeConsentClientStateTest {
    private static final UUID WORLD_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID WORLD_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID CASTER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BENEFICIARY = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final long EXP = 1_800_000_000_000L;

    private static LifeConsentClientState.BindingKey key() {
        return new LifeConsentClientState.BindingKey(CASTER, BENEFICIARY, 3, 2);
    }

    private static LifeWireCodec.ConsentStatus status(long session, long worldGen, String consentId,
                                                      long consentGen, long epoch, int state, long effectExpires) {
        return new LifeWireCodec.ConsentStatus(session, worldGen, consentId, consentGen, epoch,
                CASTER, BENEFICIARY, 3, 2, 7, 1L, state, EXP, effectExpires);
    }

    private static LifeWireCodec.ConsentPrompt prompt(long session, long worldGen, String consentId,
                                                      long consentGen, long epoch) {
        String hash = "0123456789abcdef".repeat(4);
        return new LifeWireCodec.ConsentPrompt(session, worldGen, session, worldGen, consentId, consentGen, epoch,
                CASTER, BENEFICIARY, 3, 2, 7, 1L, 1, "item:fingerprint:x", hash, EXP);
    }

    private static LifeConsentClientState activeState() {
        LifeConsentClientState state = new LifeConsentClientState();
        state.onWorldChanged(1L, WORLD_A, 1L);
        return state;
    }

    @Test
    void stateRanks() {
        assertEquals(1, LifeConsentClientState.stateRank(1));
        assertEquals(2, LifeConsentClientState.stateRank(2));
        assertEquals(3, LifeConsentClientState.stateRank(8));
        assertEquals(4, LifeConsentClientState.stateRank(3));
        assertEquals(4, LifeConsentClientState.stateRank(4));
        assertEquals(4, LifeConsentClientState.stateRank(5));
        assertEquals(4, LifeConsentClientState.stateRank(6));
        assertEquals(4, LifeConsentClientState.stateRank(7));
        assertEquals(4, LifeConsentClientState.stateRank(9));
    }

    @Test
    void promptThenGoldenApprovedStatus() {
        LifeConsentClientState state = activeState();
        assertTrue(state.onConsentPrompt(prompt(1L, 1L, "con-1", 1L, 1L)));
        assertNotNull(state.activeEntry(key()));
        assertEquals(1, state.activeEntry(key()).consentState());
        // Golden 2c is the caster-side APPROVED notification for the same consent.
        assertTrue(state.onConsentStatus(LifeWireCodecTest.goldenConsentStatus()));
        assertEquals(2, state.activeEntry(key()).consentState());
        assertEquals(2, state.tombstoneByBindingKey().get(key()).stateRank());
    }

    @Test
    void rankProgressionPendingApprovedActiveTerminal() {
        LifeConsentClientState state = activeState();
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 1, 0L)));
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 2, 0L)));
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 8, EXP + 60_000L)));
        assertEquals(8, state.activeEntry(key()).consentState());
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 5, 0L))); // REVOKED_STOPPED terminal
        assertNull(state.activeEntry(key()));
        assertEquals(4, state.tombstone(key()).stateRank());
        // A late PENDING for the same (epoch, gen, id) is dropped.
        assertFalse(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 1, 0L)));
        assertNull(state.activeEntry(key()));
    }

    @Test
    void secondConsentC2LateC1DoesNotInterfere() {
        LifeConsentClientState state = activeState();
        assertTrue(state.onConsentPrompt(prompt(1L, 1L, "c1", 1L, 1L)));
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 4, 0L))); // REVOKED terminal
        assertNull(state.activeEntry(key()));
        assertTrue(state.onConsentPrompt(prompt(1L, 1L, "c2", 2L, 2L)));
        assertEquals("c2", state.activeEntry(key()).consentId());
        // Late c1 frames (lower epoch/gen) and a late c1 REVOKE must not disturb c2.
        assertFalse(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 1, 0L)));
        assertFalse(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 4, 0L)));
        assertEquals("c2", state.activeEntry(key()).consentId());
        assertEquals(1, state.activeEntry(key()).consentState());
        assertEquals(2L, state.tombstone(key()).consentGen());
    }

    @Test
    void consentGenRegressionRejectedEvenWithHigherEpoch() {
        LifeConsentClientState state = activeState();
        assertTrue(state.onConsentStatus(status(1L, 1L, "c2", 2L, 2L, 2, 0L)));
        // Higher epoch but regressed consentGen: rejected by the monotonic rule.
        assertFalse(state.onConsentStatus(status(1L, 1L, "c3", 1L, 9L, 2, 0L)));
        assertEquals("c2", state.activeEntry(key()).consentId());
        assertEquals(2L, state.tombstone(key()).effectBindingEpoch());
    }

    @Test
    void sameEpochGenDifferentConsentIdRejected() {
        LifeConsentClientState state = activeState();
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 1, 0L)));
        assertFalse(state.onConsentStatus(status(1L, 1L, "other", 1L, 1L, 2, 0L)));
        assertEquals("c1", state.activeEntry(key()).consentId());
    }

    @Test
    void duplicateSameFrameIsDropped() {
        LifeConsentClientState state = activeState();
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 2, 0L)));
        assertFalse(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 2, 0L)));
        assertEquals(2, state.activeEntry(key()).consentState());
    }

    @Test
    void worldChangeClearsActiveKeepsTombstoneAndBlocksOldWorld() {
        LifeConsentClientState state = activeState();
        assertTrue(state.onConsentPrompt(prompt(1L, 1L, "c1", 1L, 1L)));
        state.onWorldChanged(1L, WORLD_B, 2L);
        assertNull(state.activeEntry(key()));
        assertNotNull(state.tombstone(key())); // retained within the session
        assertEquals(WORLD_B, state.activeWorldId());
        // Old-world (gen 1) late frame dropped by the generation gate.
        assertFalse(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 2, 0L)));
        assertNull(state.activeEntry(key()));
        // Same-generation re-notification of the old pending frame is also blocked
        // by the tombstone (equal rank is not a strict advance).
        assertFalse(state.onConsentPrompt(prompt(1L, 2L, "c1", 1L, 1L)));
        assertNull(state.activeEntry(key()));
        // A genuinely advanced frame in the new world enters the active map again.
        assertTrue(state.onConsentStatus(status(1L, 2L, "c1", 1L, 1L, 2, 0L)));
        assertEquals(2, state.activeEntry(key()).consentState());
    }

    @Test
    void leadingNewWorldFrameTombstoneOnly() {
        LifeConsentClientState state = activeState();
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 2, 0L)));
        // Leading gen-2 frame: world becomes unknown, active cleared, tombstone advances.
        assertFalse(state.onConsentStatus(status(1L, 2L, "c1", 1L, 1L, 8, EXP + 60_000L)));
        assertNull(state.activeWorldId());
        assertEquals(2L, state.currentWorldTransitionGen());
        assertNull(state.activeEntry(key()));
        assertEquals(3, state.tombstone(key()).stateRank());
        // Stale gen-1 notification must not reopen (R4).
        state.onWorldChanged(1L, WORLD_A, 1L);
        assertNull(state.activeWorldId());
        state.onWorldChanged(1L, WORLD_B, 2L);
        assertEquals(WORLD_B, state.activeWorldId());
        assertNull(state.activeEntry(key())); // still tombstone-only until an advancing frame
        assertTrue(state.onConsentStatus(status(1L, 2L, "c1", 1L, 1L, 9, 0L))); // COMPLETED_EXPIRED terminal advance
        assertNull(state.activeEntry(key()));
        assertEquals(4, state.tombstone(key()).stateRank());
    }

    @Test
    void sessionSwitchClearsBothMapsAndRecordsTombstoneOnly() {
        LifeConsentClientState state = activeState();
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 2, 0L)));
        // First frame of session 2 (worldTransitionGen reset to 1).
        assertFalse(state.onConsentStatus(status(2L, 1L, "c9", 1L, 1L, 2, 0L)));
        assertEquals(2L, state.currentSessionGen());
        assertEquals(1L, state.currentWorldTransitionGen());
        assertNull(state.activeWorldId());
        assertTrue(state.activeByBindingKey().isEmpty());
        assertEquals("c9", state.tombstone(key()).consentId());
        // Old-session world notification must not reopen the new session (R4).
        state.onWorldChanged(1L, WORLD_A, 9L);
        assertNull(state.activeWorldId());
        state.onWorldChanged(2L, WORLD_B, 1L);
        assertEquals(WORLD_B, state.activeWorldId());
        assertTrue(state.activeByBindingKey().isEmpty());
        // An advancing frame now enters the active map.
        assertTrue(state.onConsentStatus(status(2L, 1L, "c9", 1L, 1L, 8, EXP + 60_000L)));
        assertEquals(8, state.activeEntry(key()).consentState());
    }

    @Test
    void unknownWorldFramesAdvanceTombstoneOnly() {
        LifeConsentClientState state = new LifeConsentClientState();
        // First-ever frame: session switch semantics (tombstone only, world unknown).
        assertFalse(state.onConsentPrompt(prompt(1L, 1L, "c1", 1L, 1L)));
        assertNull(state.activeWorldId());
        assertTrue(state.activeByBindingKey().isEmpty());
        assertNotNull(state.tombstone(key()));
        state.onWorldChanged(1L, WORLD_A, 1L);
        assertEquals(WORLD_A, state.activeWorldId());
        assertTrue(state.activeByBindingKey().isEmpty());
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 2, 0L)));
        assertEquals(2, state.activeEntry(key()).consentState());
    }

    @Test
    void differentBindingKeyIsIndependent() {
        LifeConsentClientState state = activeState();
        assertTrue(state.onConsentStatus(status(1L, 1L, "c1", 1L, 1L, 1, 0L)));
        LifeWireCodec.ConsentStatus otherSlot = new LifeWireCodec.ConsentStatus(1L, 1L, "c1", 1L, 1L,
                CASTER, BENEFICIARY, 3, 1, 6, 1L, 1, EXP, 0L);
        assertTrue(state.onConsentStatus(otherSlot));
        assertEquals(2, state.activeByBindingKey().size());
    }
}
