package dev.fugu.jukebox.core.policy;

import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.EqBand;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.PlayerEqState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class EqPolicyTest {

    @Test
    void allEightBuiltInProfilesExistAndAreImmutable() {
        assertEquals(8, DefaultEqProfiles.ALL.size());
        Set<String> ids = DefaultEqProfiles.ALL.stream().map(EqProfile::id).collect(Collectors.toSet());
        assertEquals(Set.of(
                "flat", "bass_boost", "vocal_clear", "lofi_warm",
                "club_edm", "acoustic", "treble_sparkle", "late_night"
        ), ids);

        double[] expectedFreqs = {32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
        for (EqProfile p : DefaultEqProfiles.ALL) {
            assertTrue(p.builtIn(), p.id() + " must be builtIn");
            assertEquals(10, p.bands().size());
            assertEquals(EqBand.FilterType.LOW_SHELF, p.bands().get(0).type());
            assertEquals(EqBand.FilterType.HIGH_SHELF, p.bands().get(9).type());
            for (int i = 0; i < 10; i++) {
                assertEquals(expectedFreqs[i], p.bands().get(i).freqHz(), 1e-9);
                if (i >= 1 && i <= 8) {
                    assertEquals(EqBand.FilterType.PEAKING, p.bands().get(i).type());
                }
            }
            assertThrows(UnsupportedOperationException.class, () -> p.bands().add(p.bands().get(0)));
        }
    }

    @Test
    void copyOnWriteHappensOnceOnFirstEditOfBuiltInAndNeverMutatesDefault() {
        PlayerEqState s0 = EqPolicy.selectOwnProfile(PlayerEqState.initial(), "bass_boost");
        double origBand0Gain = DefaultEqProfiles.BASS_BOOST.bands().get(0).gainDb();
        assertEquals("bass_boost", s0.activeProfileId());
        assertTrue(s0.customProfiles().isEmpty());

        // First edit triggers COW once
        PlayerEqState s1 = EqPolicy.editOwnBand(s0, 0, 9.5, 1.0, EqBand.FilterType.LOW_SHELF);
        assertNotEquals("bass_boost", s1.activeProfileId());
        assertEquals(1, s1.customProfiles().size());
        assertEquals(s0.revision() + 1, s1.revision());
        assertFalse(s1.activeOwnProfile().builtIn());
        assertEquals(9.5, s1.activeOwnProfile().bands().get(0).gainDb(), 1e-9);
        // Built-in default untouched!
        assertEquals(origBand0Gain, DefaultEqProfiles.BASS_BOOST.bands().get(0).gainDb(), 1e-9);

        // Second edit updates the same custom profile without spawning a second copy
        String cowId = s1.activeProfileId();
        PlayerEqState s2 = EqPolicy.editOwnBand(s1, 5, -3.5, 2.0, EqBand.FilterType.PEAKING);
        assertEquals(cowId, s2.activeProfileId());
        assertEquals(1, s2.customProfiles().size());
        assertEquals(s1.revision() + 1, s2.revision());
        assertEquals(9.5, s2.activeOwnProfile().bands().get(0).gainDb(), 1e-9);
        assertEquals(-3.5, s2.activeOwnProfile().bands().get(5).gainDb(), 1e-9);

        // Preamp edit also updates same custom profile
        PlayerEqState s3 = EqPolicy.editOwnPreamp(s2, 4.0);
        assertEquals(cowId, s3.activeProfileId());
        assertEquals(1, s3.customProfiles().size());
        assertEquals(4.0, s3.activeOwnProfile().preampDb(), 1e-9);
    }

    @Test
    void preampEditOnBuiltInTriggersCowOnce() {
        PlayerEqState s0 = PlayerEqState.initial();
        PlayerEqState s1 = EqPolicy.editOwnPreamp(s0, 3.0);
        assertFalse(s1.activeOwnProfile().builtIn());
        assertEquals(3.0, s1.activeOwnProfile().preampDb(), 1e-9);
        assertEquals(0.0, DefaultEqProfiles.FLAT.preampDb(), 1e-9);
    }

    @Test
    void customProfileCrudAndBuiltInProtection() {
        PlayerEqState s = EqPolicy.createCustomProfile(PlayerEqState.initial(), "my_eq", "My EQ", "acoustic");
        assertEquals("my_eq", s.activeProfileId());
        assertEquals("My EQ", s.activeOwnProfile().name());

        s = EqPolicy.renameCustomProfile(s, "my_eq", "My Renamed EQ");
        assertEquals("My Renamed EQ", s.activeOwnProfile().name());

        s = EqPolicy.duplicateProfile(s, "my_eq_dup", "my_eq");
        assertEquals("my_eq_dup", s.activeProfileId());
        assertEquals(2, s.customProfiles().size());

        // Refuse deleting/renaming built-in
        PlayerEqState snapshot = s;
        assertThrows(IllegalArgumentException.class, () -> EqPolicy.deleteCustomProfile(snapshot, "flat"));
        assertThrows(IllegalArgumentException.class, () -> EqPolicy.renameCustomProfile(snapshot, "flat", "Hacked"));

        // Deleting active custom profile falls back to flat
        s = EqPolicy.deleteCustomProfile(s, "my_eq_dup");
        assertEquals("flat", s.activeProfileId());
        assertEquals(1, s.customProfiles().size());
    }

    @Test
    void othersOverrideLatchInheritanceAndReset() {
        PlayerEqState s0 = EqPolicy.selectOwnProfile(PlayerEqState.initial(), "vocal_clear");
        assertFalse(s0.othersOverrideEnabled());
        // Before override, others inherits own profile
        assertEquals("vocal_clear", EqPolicy.resolveListenerEq(s0, false).id());

        // Updating own profile updates others while override is disabled
        PlayerEqState s1 = EqPolicy.selectOwnProfile(s0, "lofi_warm");
        assertEquals("lofi_warm", EqPolicy.resolveListenerEq(s1, false).id());

        // Editing others latches othersOverrideEnabled = true
        PlayerEqState s2 = EqPolicy.editOthersBand(s1, 9, -8.0, 0.8, EqBand.FilterType.HIGH_SHELF);
        assertTrue(s2.othersOverrideEnabled());
        assertEquals(-8.0, EqPolicy.resolveListenerEq(s2, false).bands().get(9).gainDb(), 1e-9);
        // Own profile unaffected
        assertEquals("lofi_warm", EqPolicy.resolveListenerEq(s2, true).id());

        // Changing own profile does NOT overwrite latched others override
        PlayerEqState s3 = EqPolicy.selectOwnProfile(s2, "club_edm");
        assertEquals("club_edm", EqPolicy.resolveListenerEq(s3, true).id());
        assertEquals(-8.0, EqPolicy.resolveListenerEq(s3, false).bands().get(9).gainDb(), 1e-9);

        // Resetting others override immediately inherits active own profile again
        PlayerEqState s4 = EqPolicy.resetOthersOverride(s3);
        assertFalse(s4.othersOverrideEnabled());
        assertEquals("club_edm", EqPolicy.resolveListenerEq(s4, false).id());
    }

    @Test
    void bypassEmitterEqZeroesOnlyEmitterStageAndPreservesListenerEq() {
        PlayerEqState s = EqPolicy.selectOwnProfile(PlayerEqState.initial(), "acoustic");
        s = EqPolicy.selectOthersProfile(s, "late_night");
        EqProfile emitterEq = DefaultEqProfiles.BASS_BOOST;

        // Own session never applies emitter stage
        EffectiveEq ownStages = EqPolicy.resolveEffectiveStages(true, s, emitterEq);
        assertEquals("acoustic", ownStages.listenerStage().id());
        assertNull(ownStages.emitterStageOrNull());

        // Others session with bypass=false applies both listener others-override and emitter stage
        EffectiveEq othersNoBypass = EqPolicy.resolveEffectiveStages(false, s, emitterEq);
        assertEquals("Late Night", othersNoBypass.listenerStage().name());
        assertEquals(emitterEq, othersNoBypass.emitterStageOrNull());

        // Others session with bypass=true zeroes ONLY emitter stage while keeping listener EQ
        PlayerEqState bypassed = EqPolicy.setBypassEmitterEq(s, true);
        EffectiveEq othersBypassed = EqPolicy.resolveEffectiveStages(false, bypassed, emitterEq);
        assertEquals("Late Night", othersBypassed.listenerStage().name());
        assertNull(othersBypassed.emitterStageOrNull());
    }

    @Test
    void staleServerSyncIsRejectedAndConcurrentUpdatesKeepMonotonicRevision() throws Exception {
        PlayerEqState s1 = EqPolicy.selectOwnProfile(PlayerEqState.initial(), "bass_boost"); // rev 1
        PlayerEqState s2 = EqPolicy.editOwnBand(s1, 2, 4.0, 1.4, EqBand.FilterType.PEAKING); // rev 2
        assertEquals(2L, s2.revision());

        // Stale sync (rev 1 < rev 2) rejected
        assertSame(s2, EqPolicy.applyServerSync(s2, s1));

        // Newer sync accepted
        PlayerEqState s3 = EqPolicy.setBypassEmitterEq(s2, true); // rev 3
        assertSame(s3, EqPolicy.applyServerSync(s2, s3));

        // Concurrent CAS updates on immutable state machine
        AtomicReference<PlayerEqState> ref = new AtomicReference<>(PlayerEqState.initial());
        int threads = 4;
        int opsPerThread = 25;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        for (int t = 0; t < threads; t++) {
            final int band = t;
            pool.submit(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                for (int i = 0; i < opsPerThread; i++) {
                    double gain = ((i % 20) - 10) * 0.5;
                    ref.updateAndGet(cur -> EqPolicy.editOwnBand(cur, band, gain, 1.4, EqBand.FilterType.PEAKING));
                }
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));

        PlayerEqState finalState = ref.get();
        assertEquals(threads * opsPerThread, finalState.revision());
        assertEquals(1, finalState.customProfiles().size()); // COW happened exactly ONCE!
        assertTrue(DefaultEqProfiles.FLAT.isFlat());
    }
}
