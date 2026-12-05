package dev.fugu.paper.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.FuguCore;
import dev.fugu.paper.ticket.GachaTicketRarity;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class OnlineBonusServiceTest {
    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final UUID PLAYER_UUID =
            UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");
    private static final PlayerId PLAYER_ID = new PlayerId(PLAYER_UUID.toString());

    @Test
    void slotBasedCoinIdempotencyPreventsDoubleGrantAfterTicketFailure() throws Exception {
        Instant start = ZonedDateTime.of(2026, 8, 9, 12, 0, 0, 0, TOKYO).toInstant();
        MutableClock clock = new MutableClock(start, TOKYO);
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            AtomicBoolean failTicket = new AtomicBoolean(true);
            OperationService flakeyOps =
                    new OperationService() {
                        @Override
                        public OperationResult executeReward(RewardOperationRequest request) {
                            if (failTicket.get()) {
                                return OperationResult.error(FuguErrorCode.QUEUE_FULL);
                            }
                            return core.operations().executeReward(request);
                        }

                        @Override
                        public OperationResult getStatus(OperationId operationId) {
                            return core.operations().getStatus(operationId);
                        }
                    };
            OnlineBonusService service =
                    new OnlineBonusService(
                            core.onlineBonus(),
                            core.currency(),
                            new RewardGrantService(flakeyOps),
                            commonTicket(),
                            ctx,
                            COIN,
                            15_000L,
                            clock,
                            Logger.getLogger("test"));

            assertEquals(
                    "online-bonus-coin-" + PLAYER_UUID + "-2026-08-09-1",
                    OnlineBonusService.coinIdempotencyKey(PLAYER_UUID.toString(), "2026-08-09", 1));
            assertEquals(
                    "online-bonus-coin-" + PLAYER_UUID + "-2026-08-09-2",
                    OnlineBonusService.coinIdempotencyKey(PLAYER_UUID.toString(), "2026-08-09", 2));

            Player player = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL);
            service.onJoin(player);
            clock.advanceMillis(OnlineBonusService.INTERVAL_60_MS);
            service.tick(player);

            OnlineBonusService.ClaimResult failed = service.claim(PLAYER_ID);
            assertFalse(failed.ok());
            assertEquals("QUEUE_FULL", failed.detail());
            assertEquals(4, core.onlineBonus().loadDay(PLAYER_ID.value(), "2026-08-09").claimed15());
            assertEquals(0, core.onlineBonus().load(PLAYER_ID.value()).pending15());
            assertEquals(1, core.onlineBonus().load(PLAYER_ID.value()).pending60());
            assertEquals(60_000L, balanceOf(core, ctx));

            // Earn 1 more 15m slot and retry after ticket issue recovers.
            clock.advanceMillis(OnlineBonusService.INTERVAL_15_MS);
            service.tick(player);
            failTicket.set(false);

            OnlineBonusService.ClaimResult retried = service.claim(PLAYER_ID);
            assertTrue(retried.ok());
            assertEquals(1, retried.granted15());
            assertEquals(1, retried.granted60());
            assertEquals(5, core.onlineBonus().loadDay(PLAYER_ID.value(), "2026-08-09").claimed15());
            assertEquals(75_000L, balanceOf(core, ctx));
        }
    }

    @Test
    void ticketFailureFollowedBy0200RolloverDoesNotDoubleGrantCoins() throws Exception {
        Instant beforeRollover = ZonedDateTime.of(2026, 8, 10, 0, 59, 0, 0, TOKYO).toInstant();
        MutableClock clock = new MutableClock(beforeRollover, TOKYO);
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            AtomicBoolean failTicket = new AtomicBoolean(true);
            OperationService flakeyOps =
                    new OperationService() {
                        @Override
                        public OperationResult executeReward(RewardOperationRequest request) {
                            if (failTicket.get()) {
                                return OperationResult.error(FuguErrorCode.QUEUE_FULL);
                            }
                            return core.operations().executeReward(request);
                        }

                        @Override
                        public OperationResult getStatus(OperationId operationId) {
                            return core.operations().getStatus(operationId);
                        }
                    };
            OnlineBonusService service =
                    new OnlineBonusService(
                            core.onlineBonus(),
                            core.currency(),
                            new RewardGrantService(flakeyOps),
                            commonTicket(),
                            ctx,
                            COIN,
                            15_000L,
                            clock,
                            Logger.getLogger("test"));

            Player player = fakePlayer(PLAYER_UUID, GameMode.SURVIVAL);
            service.onJoin(player);
            clock.advanceMillis(OnlineBonusService.INTERVAL_60_MS);
            service.tick(player);

            // Claim before 02:00 JST: coins succeed, ticket fails.
            OnlineBonusService.ClaimResult failed = service.claim(PLAYER_ID);
            assertFalse(failed.ok());
            assertEquals(60_000L, balanceOf(core, ctx));
            assertEquals(0, core.onlineBonus().load(PLAYER_ID.value()).pending15());
            assertEquals(1, core.onlineBonus().load(PLAYER_ID.value()).pending60());

            // Cross 02:00 JST (01:59 -> 02:01) into next period (2026-08-10) without earning more 15m slots.
            clock.advanceMillis(2L * 60L * 1000L);
            failTicket.set(false);

            OnlineBonusService.ClaimResult retriedNextDay = service.claim(PLAYER_ID);
            assertTrue(retriedNextDay.ok());
            assertEquals(0, retriedNextDay.granted15());
            assertEquals(1, retriedNextDay.granted60());
            assertEquals(0L, retriedNextDay.coinMinor());
            assertEquals(60_000L, balanceOf(core, ctx));
        }
    }

    @Test
    void creativeAndSpectatorDoNotEarnOnlineBonusOrCumulativeTime() throws Exception {
        Instant start = ZonedDateTime.of(2026, 8, 9, 12, 0, 0, 0, TOKYO).toInstant();
        MutableClock clock = new MutableClock(start, TOKYO);
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            OnlineBonusService service =
                    new OnlineBonusService(
                            core.onlineBonus(),
                            core.currency(),
                            new RewardGrantService(core.operations()),
                            commonTicket(),
                            ctx,
                            COIN,
                            15_000L,
                            clock,
                            Logger.getLogger("test"));

            Player creative = fakePlayer(PLAYER_UUID, GameMode.CREATIVE);
            service.onJoin(creative);
            clock.advanceMillis(OnlineBonusService.INTERVAL_15_MS + 5_000L);
            service.tick(creative);
            assertEquals(0, service.snapshot(PLAYER_ID).pending15());
            assertEquals(0L, service.snapshot(PLAYER_ID).sessionMs());
            service.onQuit(creative);
            assertEquals(0L, core.onlineBonus().load(PLAYER_ID.value()).cumulativeOnlineMs());

            Player spectator = fakePlayer(PLAYER_UUID, GameMode.SPECTATOR);
            service.onJoin(spectator);
            clock.advanceMillis(OnlineBonusService.INTERVAL_15_MS);
            service.tick(spectator);
            assertEquals(0, service.snapshot(PLAYER_ID).pending15());
            service.onQuit(spectator);
            assertEquals(0L, core.onlineBonus().load(PLAYER_ID.value()).cumulativeOnlineMs());

            Player adventure = fakePlayer(PLAYER_UUID, GameMode.ADVENTURE);
            service.onJoin(adventure);
            clock.advanceMillis(OnlineBonusService.INTERVAL_15_MS);
            service.tick(adventure);
            assertEquals(1, service.snapshot(PLAYER_ID).pending15());
            service.onQuit(adventure);
            assertEquals(
                    OnlineBonusService.INTERVAL_15_MS,
                    core.onlineBonus().load(PLAYER_ID.value()).cumulativeOnlineMs());
        }
    }

    private static long balanceOf(FuguCore core, ControlContext ctx) {
        return core.currency()
                .getBalance(new CurrencyService.BalanceRequest(PLAYER_ID, COIN, ctx))
                .balance()
                .orElseThrow()
                .amountMinor();
    }

    private static RewardDefinition commonTicket() {
        return new RewardDefinition(
                "online_bonus_common",
                1,
                COIN.value(),
                0L,
                "item",
                GachaTicketRarity.COMMON.entitlementPayloadJson(1));
    }

    private static Player fakePlayer(UUID uuid, GameMode mode) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> uuid;
                                    case "getGameMode" -> mode;
                                    case "getName" -> "Tester";
                                    case "isOnline" -> true;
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
                                        new DeploymentId("deploy-online-test"), 1L, true));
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

        void advanceMillis(long millis) {
            current = current.plusMillis(millis);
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
