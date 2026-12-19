package dev.fugu.qol.feature.dragon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.junit.jupiter.api.Test;

/**
 * Pure MONITOR-time HP accounting helpers (P1-1) and same-tick crystal chain attribution:
 * at {@code MONITOR} the live HP is still the PRE-damage / PRE-heal value, so before/after
 * totals are derived from it instead of reading post-event HP.
 */
class DragonRewardsListenerTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final UUID DRAGON = UUID.fromString("00000000-0000-0000-0000-0000000000dd");
    private static final UUID PLAYER = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Test
    void damageTotalsAreDerivedFromPreDamageHpPlusAbsorption() {
        // Pre-damage live state: HP 80 + absorption 20 = 100 total.
        double before = DragonRewardsListener.damageBeforeTotal(80.0, 20.0);
        assertEquals(100.0, before, 1e-9);
        // 30 final damage burns all absorption and 10 HP.
        assertEquals(70.0, DragonRewardsListener.damageAfterTotal(before, 30.0), 1e-9);
        assertEquals(0.0, DragonRewardsListener.absorptionAfterDamage(20.0, 30.0), 1e-9);
        // 10 final damage leaves 10 absorption; post HP still reads 80 from afterTotal - absAfter.
        assertEquals(90.0, DragonRewardsListener.damageAfterTotal(before, 10.0), 1e-9);
        assertEquals(10.0, DragonRewardsListener.absorptionAfterDamage(20.0, 10.0), 1e-9);
        assertEquals(80.0, 90.0 - DragonRewardsListener.absorptionAfterDamage(20.0, 10.0), 1e-9);
        // Overkill clamps at zero, never negative.
        assertEquals(0.0, DragonRewardsListener.damageAfterTotal(before, 999.0), 1e-9);
    }

    @Test
    void regainAfterHpDerivesPostHealFromPreHealHp() {
        assertEquals(60.0, DragonRewardsListener.regainAfterHp(50.0, 10.0, 200.0), 1e-9);
        assertEquals(200.0, DragonRewardsListener.regainAfterHp(50.0, 999.0, 200.0), 1e-9,
                "heal clamps at max health");
        assertEquals(0.0, DragonRewardsListener.regainAfterHp(0.0, 0.0, 200.0), 1e-9);
    }

    @Test
    void crystalLethalJudgementUsesRemainingHp() {
        assertTrue(DragonRewardsListener.isLethalCrystalHit(10.0, 0.0, 10.0));
        assertFalse(DragonRewardsListener.isLethalCrystalHit(10.0, 0.0, 9.0));
        assertTrue(DragonRewardsListener.isLethalCrystalHit(3.0, 0.0, 3.0), "tracked remaining HP after partial hits");
        assertFalse(DragonRewardsListener.isLethalCrystalHit(3.0, 0.0, 2.0));
    }

    @Test
    void crystalChainRewritesPendingUnknownHitOfSameTick() {
        DragonSettlement settlement = new DragonSettlement("enc-1", DRAGON, WORLD, 1L, 200.0, 200.0, 1000L);
        // Explosion feedback buffered BEFORE the crystal break is recorded (unknown attribution).
        settlement.bufferDamage(null, 10.0, 200.0, 190.0, 0.0, 5L, new Object(), "ENTITY_EXPLOSION");
        UUID crystal = UUID.randomUUID();
        assertTrue(settlement.recordCrystalBreak(crystal, PLAYER, 5L));
        assertTrue(settlement.retroactivelyAttributeCrystal(crystal, PLAYER, 5L));
        settlement.settleTickEnd(190.0, 0.0);
        assertEquals(10.0, settlement.attributedPlayerDamageTotal(), 1e-9);
        assertEquals(0.0, settlement.unknownNonPlayerDamageTotal(), 1e-9);
        var participants = settlement.participants();
        assertEquals(1, participants.size());
        assertEquals(PLAYER, participants.get(0).playerUuid());
        assertEquals(10.0, participants.get(0).damage(), 1e-9);
        assertTrue(settlement.identityHolds());
    }

    @Test
    void crystalChainRewritesAlreadySettledUnknownHit() {
        DragonSettlement settlement = new DragonSettlement("enc-2", DRAGON, WORLD, 1L, 200.0, 200.0, 1000L);
        settlement.bufferDamage(null, 10.0, 200.0, 190.0, 0.0, 7L, new Object(), "ENTITY_EXPLOSION");
        settlement.settleTickEnd(190.0, 0.0); // settles as UNKNOWN first
        assertEquals(10.0, settlement.unknownNonPlayerDamageTotal(), 1e-9);
        UUID crystal = UUID.randomUUID();
        assertTrue(settlement.recordCrystalBreak(crystal, PLAYER, 7L));
        assertTrue(settlement.retroactivelyAttributeCrystal(crystal, PLAYER, 7L));
        assertEquals(0.0, settlement.unknownNonPlayerDamageTotal(), 1e-9);
        assertEquals(10.0, settlement.attributedPlayerDamageTotal(), 1e-9);
        assertEquals(DragonSettlement.AttributionKind.PLAYER, settlement.hits().get(0).kind());
        assertEquals(PLAYER, settlement.hits().get(0).actorUuid());
        // The rewritten settled seq is tracked so the listener can UPDATE the durable row.
        assertEquals(1, settlement.retroactivelyAttributedHits().size());
        assertEquals(1L, settlement.retroactivelyAttributedHits().get(0).hitSeq());
        assertEquals(PLAYER, settlement.retroactivelyAttributedHits().get(0).actorUuid());
        assertEquals(DragonSettlement.AttributionKind.PLAYER, settlement.retroactivelyAttributedHits().get(0).kind());
        assertTrue(settlement.identityHolds());
    }

    @Test
    void crystalChainIgnoresOtherTicksAndPlayerHits() {
        DragonSettlement settlement = new DragonSettlement("enc-3", DRAGON, WORLD, 1L, 200.0, 200.0, 1000L);
        settlement.bufferDamage(PLAYER, 10.0, 200.0, 190.0, 0.0, 5L, new Object(), "ENTITY_ATTACK");
        UUID crystal = UUID.randomUUID();
        assertTrue(settlement.recordCrystalBreak(crystal, PLAYER, 5L));
        assertFalse(settlement.retroactivelyAttributeCrystal(crystal, PLAYER, 6L), "different tick");
        assertFalse(settlement.retroactivelyAttributeCrystal(crystal, PLAYER, 5L),
                "already player-attributed hit is never rewritten");
    }

    @Test
    void spawnGateProvisionallyTracksOnlyFreshDefaultSpawns() {
        // Paper 26.2 fires CreatureSpawnEvent before EnderDragonFight records dragonUUID, so
        // provisional tracking must not synchronously require main-battle identity; the
        // next-tick confirmOrigin decides origin_verified. Only DEFAULT + gates + full HP pass.
        assertTrue(DragonRewardsListener.shouldProvisionallyTrackSpawn(
                CreatureSpawnEvent.SpawnReason.DEFAULT, true, true));
        assertFalse(
                DragonRewardsListener.shouldProvisionallyTrackSpawn(
                        CreatureSpawnEvent.SpawnReason.DEFAULT, false, true),
                "gates closed");
        assertFalse(
                DragonRewardsListener.shouldProvisionallyTrackSpawn(
                        CreatureSpawnEvent.SpawnReason.DEFAULT, true, false),
                "not fresh full HP");
        assertFalse(
                DragonRewardsListener.shouldProvisionallyTrackSpawn(
                        CreatureSpawnEvent.SpawnReason.CUSTOM, true, true),
                "summoned dragons are never provisionally tracked");
        assertFalse(DragonRewardsListener.shouldProvisionallyTrackSpawn(
                CreatureSpawnEvent.SpawnReason.COMMAND, true, true));
        assertFalse(DragonRewardsListener.shouldProvisionallyTrackSpawn(
                CreatureSpawnEvent.SpawnReason.SPAWNER, true, true));
        assertFalse(DragonRewardsListener.shouldProvisionallyTrackSpawn(null, true, true));
    }
}
