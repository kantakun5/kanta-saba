package dev.fugu.paper.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.FuguCore;
import dev.fugu.core.reward.DailyChallengeCore;
import dev.fugu.paper.ticket.GachaTicketRarity;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.junit.jupiter.api.Test;

class DailyChallengeServiceTest {
    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final UUID PLAYER_UUID =
            UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");
    private static final PlayerId PLAYER_ID = new PlayerId(PLAYER_UUID.toString());

    @Test
    void pendingKeySeparatesPeriodsAcross0200JstBoundary() throws Exception {
        Instant beforeRollover =
                ZonedDateTime.of(2026, 8, 9, 1, 59, 59, 0, TOKYO).toInstant();
        MutableClock clock = new MutableClock(beforeRollover, TOKYO);
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            DailyChallengeService service = service(core, ctx, clock, 5_000L, 3_000L);
            Player player = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL, false, false);

            service.onObjective(player, "break_blocks", 1);
            clock.setInstant(ZonedDateTime.of(2026, 8, 9, 2, 0, 0, 0, TOKYO).toInstant());
            service.onObjective(player, "break_blocks", 1);

            assertTrue(
                    service.hasPendingWrite(
                            "2026-08-08", PLAYER_ID.value(), DailyChallengeCore.SLOT_SHARED));
            assertTrue(
                    service.hasPendingWrite(
                            "2026-08-09", PLAYER_ID.value(), DailyChallengeCore.SLOT_SHARED));
            assertEquals(2, service.pendingWriteCount());
        }
    }

    @Test
    void zeroCoinConfigurationClaimsSuccessfully() throws Exception {
        Instant now = ZonedDateTime.of(2026, 8, 9, 12, 0, 0, 0, TOKYO).toInstant();
        MutableClock clock = new MutableClock(now, TOKYO);
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            DailyChallengeService service = service(core, ctx, clock, 0L, 0L);

            service.smokeComplete(PLAYER_ID, DailyChallengeService.ClaimTarget.ALL);
            DailyChallengeService.ClaimBatchResult batch =
                    service.claim(PLAYER_ID, DailyChallengeService.ClaimTarget.ALL);
            assertEquals(4, batch.results().size());
            assertTrue(batch.results().stream().allMatch(DailyChallengeService.ClaimResult::ok));
            assertTrue(batch.results().stream().allMatch(r -> r.coinMinor() == 0L));
        }
    }

    @Test
    void forgetPreservesDayCacheWhenFlushFails() throws Exception {
        Instant now = ZonedDateTime.of(2026, 8, 9, 12, 0, 0, 0, TOKYO).toInstant();
        MutableClock clock = new MutableClock(now, TOKYO);
        FuguCore core = FuguCore.openInMemory();
        ControlContext ctx = activate(core);
        DailyChallengeService service = service(core, ctx, clock, 5_000L, 3_000L);
        Player player = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL, false, false);

        service.onObjective(player, "break_blocks", 1);
        assertTrue(service.hasCachedDay(PLAYER_UUID));
        assertTrue(service.pendingWriteCount() >= 1);

        core.close();
        service.forget(PLAYER_UUID);
        assertTrue(service.hasCachedDay(PLAYER_UUID));
        assertTrue(service.pendingWriteCount() >= 1);
    }

    @Test
    void unflushedProgressSurvivesFlushFailureAndOtherSlotClaimWithoutRegressing() throws Exception {
        Instant now = ZonedDateTime.of(2026, 8, 9, 12, 0, 0, 0, TOKYO).toInstant();
        MutableClock clock = new MutableClock(now, TOKYO);
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            RewardDefinition shared =
                    new RewardDefinition(
                            "daily_shared_common",
                            1,
                            COIN.value(),
                            0L,
                            "item",
                            GachaTicketRarity.COMMON.entitlementPayloadJson(1));
            RewardDefinition bonus =
                    new RewardDefinition(
                            "daily_bonus_uncommon",
                            1,
                            COIN.value(),
                            0L,
                            "item",
                            GachaTicketRarity.UNCOMMON.entitlementPayloadJson(1));
            DailyChallengeService.ProgressWriter failSharedOnly =
                    (periodId, playerId, slot, progress, targetN, at) -> {
                        if (DailyChallengeCore.SLOT_SHARED.equals(slot)) {
                            throw new IllegalStateException("simulated shared flush error");
                        }
                        core.dailyChallenge().setProgress(periodId, playerId, slot, progress, targetN, at);
                    };
            DailyChallengeService service =
                    new DailyChallengeService(
                            core.dailyChallenge(),
                            failSharedOnly,
                            core.currency(),
                            new RewardGrantService(core.operations()),
                            shared,
                            bonus,
                            ctx,
                            COIN,
                            5_000L,
                            3_000L,
                            "test-secret",
                            clock,
                            Logger.getLogger("test"));
            Player player = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL, false, false);

            service.onObjective(player, "break_blocks", 3);
            assertEquals(3, service.snapshot(PLAYER_ID).shared().progress());

            // Complete personal0 directly in store, then claim PERSONAL1 while shared flush fails.
            DailyChallengeService.Snapshot snap = service.snapshot(PLAYER_ID);
            core.dailyChallenge()
                    .smokeComplete(
                            "2026-08-09",
                            PLAYER_ID.value(),
                            DailyChallengeCore.SLOT_PERSONAL0,
                            snap.personal0().targetN(),
                            now);
            DailyChallengeService.ClaimBatchResult claimedPersonal =
                    service.claim(PLAYER_ID, DailyChallengeService.ClaimTarget.PERSONAL1);
            assertTrue(claimedPersonal.anyOk());

            // dayCache was invalidated by successful claim, yet dayFor must merge unflushed shared=3.
            DailyChallengeService.Snapshot afterClaim = service.snapshot(PLAYER_ID);
            assertTrue(afterClaim.personal0().claimed());
            assertEquals(3, afterClaim.shared().progress());

            service.onObjective(player, "break_blocks", 1);
            assertEquals(4, service.snapshot(PLAYER_ID).shared().progress());
        }
    }

    @Test
    void listenerExcludesTeleportVehicleGlidingOver10mSelfDamageAndNonLiving() {
        Player walker = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL, false, false);
        Location from = new Location(null, 0.0, 64.0, 0.0);
        Location walk5m = new Location(null, 3.0, 64.0, 4.0);
        Location walk11m = new Location(null, 11.0, 64.0, 0.0);

        assertEquals(5.0, DailyChallengeListener.countableWalkMeters(new PlayerMoveEvent(walker, from, walk5m)), 1e-6);
        assertEquals(0.0, DailyChallengeListener.countableWalkMeters(new PlayerMoveEvent(walker, from, walk11m)), 1e-6);
        assertEquals(
                0.0,
                DailyChallengeListener.countableWalkMeters(
                        new PlayerTeleportEvent(walker, from, walk5m, PlayerTeleportEvent.TeleportCause.PLUGIN)));

        Player rider = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL, true, false);
        assertEquals(0.0, DailyChallengeListener.countableWalkMeters(new PlayerMoveEvent(rider, from, walk5m)));

        Player glider = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL, false, true);
        assertEquals(0.0, DailyChallengeListener.countableWalkMeters(new PlayerMoveEvent(glider, from, walk5m)));

        // Damage exclusions
        LivingEntity mob = fakeLivingEntity(UUID.randomUUID());
        Entity nonLiving = fakeNonLivingEntity(UUID.randomUUID());
        assertEquals(
                5,
                DailyChallengeListener.countableDamage(
                        mob, walker, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 4.2));
        assertEquals(
                0,
                DailyChallengeListener.countableDamage(
                        walker, walker, EntityDamageEvent.DamageCause.PROJECTILE, 4.2));
        assertEquals(
                0,
                DailyChallengeListener.countableDamage(
                        nonLiving, walker, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 10.0));
    }

    private static DailyChallengeService service(
            FuguCore core, ControlContext ctx, Clock clock, long sharedCoin, long personalCoin) {
        RewardDefinition shared =
                new RewardDefinition(
                        "daily_shared_common",
                        1,
                        COIN.value(),
                        0L,
                        "item",
                        GachaTicketRarity.COMMON.entitlementPayloadJson(1));
        RewardDefinition bonus =
                new RewardDefinition(
                        "daily_bonus_uncommon",
                        1,
                        COIN.value(),
                        0L,
                        "item",
                        GachaTicketRarity.UNCOMMON.entitlementPayloadJson(1));
        return new DailyChallengeService(
                core.dailyChallenge(),
                core.currency(),
                new RewardGrantService(core.operations()),
                shared,
                bonus,
                ctx,
                COIN,
                sharedCoin,
                personalCoin,
                "test-secret",
                clock,
                Logger.getLogger("test"));
    }

    private static Player fakePlayer(UUID uuid, GameMode mode, boolean inVehicle, boolean gliding) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> uuid;
                                    case "getGameMode" -> mode;
                                    case "isInsideVehicle" -> inVehicle;
                                    case "isGliding" -> gliding;
                                    case "getName" -> "Tester";
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> null;
                                });
    }

    private static LivingEntity fakeLivingEntity(UUID uuid) {
        return (LivingEntity)
                Proxy.newProxyInstance(
                        LivingEntity.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> uuid;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> null;
                                });
    }

    private static Entity fakeNonLivingEntity(UUID uuid) {
        return (Entity)
                Proxy.newProxyInstance(
                        Entity.class.getClassLoader(),
                        new Class<?>[] {Entity.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> uuid;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> null;
                                });
    }

    private static ControlContext activate(FuguCore core) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane()
                        .adoptContract(
                                new ControlPlaneService.AdoptRequest(
                                        new DeploymentId("deploy-daily-test"), 1L, true));
        assertTrue(adopted.errorCode().isOk());
        return adopted.adoptedContext();
    }

    private static final class MutableClock extends Clock {
        private Instant current;
        private final ZoneId zone;

        MutableClock(Instant current, ZoneId zone) {
            this.current = current;
            this.zone = zone;
        }

        void setInstant(Instant next) {
            this.current = next;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(current, zone);
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
