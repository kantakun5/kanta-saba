package dev.fugu.paper.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.core.FuguCore;
import dev.fugu.paper.ticket.GachaTicketRarity;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoginRewardServiceTest {
    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    private static final PlayerId PLAYER = new PlayerId("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");

    @TempDir Path temp;

    @Test
    void claimGrantsCommonTicketAndIsIdempotent() throws Exception {
        Instant now =
                ZonedDateTime.of(2026, 8, 9, 15, 0, 0, 0, TOKYO).toInstant();
        Clock clock = Clock.fixed(now, TOKYO);
        try (FuguCore core = FuguCore.open(temp.resolve("login-svc.db"))) {
            ControlContext ctx = activate(core);
            LoginRewardService service = service(core, ctx, clock, 0);

            assertEquals(
                    LoginRewardService.ClaimOutcome.Kind.FAILED,
                    service.claimPeriod(PLAYER, LocalDate.of(2026, 8, 9)).kind());

            assertTrue(service.openCurrentPeriod(PLAYER));
            LoginRewardService.ClaimOutcome first =
                    service.claimPeriod(PLAYER, LocalDate.of(2026, 8, 9));
            assertEquals(LoginRewardService.ClaimOutcome.Kind.OK, first.kind());
            assertEquals(1, first.commonTickets());
            assertEquals(0, first.uncommonTickets());
            assertFalse(first.replay());

            List<EntitlementService.MailboxEntry> mail =
                    core.entitlements()
                            .listMailbox(new EntitlementService.MailboxRequest(PLAYER, ctx))
                            .entries();
            assertEquals(1, mail.size());
            assertTrue(mail.get(0).payloadJson().contains(GachaTicketRarity.COMMON.itemId()));

            LoginRewardService.ClaimOutcome second =
                    service.claimPeriod(PLAYER, LocalDate.of(2026, 8, 9));
            assertEquals(LoginRewardService.ClaimOutcome.Kind.ALREADY, second.kind());
            assertEquals(1L, service.status(PLAYER).cumulativeDays());
        }
    }

    @Test
    void forceUncommonGrantsSecondTicket() throws Exception {
        Instant now =
                ZonedDateTime.of(2026, 8, 9, 15, 0, 0, 0, TOKYO).toInstant();
        Clock clock = Clock.fixed(now, TOKYO);
        try (FuguCore core = FuguCore.open(temp.resolve("login-unc.db"))) {
            ControlContext ctx = activate(core);
            LoginRewardService service = service(core, ctx, clock, 0);
            service.openCurrentPeriod(PLAYER);
            LoginRewardService.ClaimOutcome out =
                    service.claimPeriod(PLAYER, LocalDate.of(2026, 8, 9), true);
            assertEquals(LoginRewardService.ClaimOutcome.Kind.OK, out.kind());
            assertEquals(1, out.commonTickets());
            assertEquals(1, out.uncommonTickets());
            List<EntitlementService.MailboxEntry> mail =
                    core.entitlements()
                            .listMailbox(new EntitlementService.MailboxRequest(PLAYER, ctx))
                            .entries();
            assertEquals(2, mail.size());
        }
    }

    @Test
    void backlogKeepsPriorOpenedUnclaimed() throws Exception {
        Instant day1 =
                ZonedDateTime.of(2026, 8, 8, 15, 0, 0, 0, TOKYO).toInstant();
        Instant day2 =
                ZonedDateTime.of(2026, 8, 9, 15, 0, 0, 0, TOKYO).toInstant();
        try (FuguCore core = FuguCore.open(temp.resolve("login-backlog.db"))) {
            ControlContext ctx = activate(core);
            LoginRewardService day1Svc = service(core, ctx, Clock.fixed(day1, TOKYO), 0);
            day1Svc.openCurrentPeriod(PLAYER);
            assertEquals(1, day1Svc.unclaimedPeriods(PLAYER).size());

            LoginRewardService day2Svc = service(core, ctx, Clock.fixed(day2, TOKYO), 0);
            day2Svc.openCurrentPeriod(PLAYER);
            assertEquals(
                    List.of(LocalDate.of(2026, 8, 8), LocalDate.of(2026, 8, 9)),
                    day2Svc.unclaimedPeriods(PLAYER));

            LoginRewardService.ClaimOutcome oldest = day2Svc.claimOldest(PLAYER);
            assertEquals(LocalDate.of(2026, 8, 8), oldest.period());
            assertEquals(LoginRewardService.ClaimOutcome.Kind.OK, oldest.kind());
            assertEquals(1, day2Svc.unclaimedPeriods(PLAYER).size());
        }
    }

    @Test
    void uncommonRollIsDeterministic() {
        boolean a =
                LoginRewardService.rollsUncommonBonus(PLAYER.value(), "2026-08-09", 10);
        boolean b =
                LoginRewardService.rollsUncommonBonus(PLAYER.value(), "2026-08-09", 10);
        assertEquals(a, b);
        assertFalse(LoginRewardService.rollsUncommonBonus(PLAYER.value(), "2026-08-09", 0));
        assertTrue(LoginRewardService.rollsUncommonBonus(PLAYER.value(), "2026-08-09", 100));
    }

    @Test
    void seventhClaimGrantsRareMilestone() throws Exception {
        try (FuguCore core = FuguCore.open(temp.resolve("login-ms.db"))) {
            ControlContext ctx = activate(core);
            Instant base =
                    ZonedDateTime.of(2026, 8, 1, 15, 0, 0, 0, TOKYO).toInstant();
            for (int i = 0; i < 7; i++) {
                Clock clock = Clock.fixed(base.plusSeconds(i * 86_400L), TOKYO);
                LoginRewardService svc = service(core, ctx, clock, 0);
                svc.openCurrentPeriod(PLAYER);
                LoginRewardService.ClaimOutcome out = svc.claimOldest(PLAYER);
                assertEquals(LoginRewardService.ClaimOutcome.Kind.OK, out.kind());
                if (i < 6) {
                    assertEquals(0, out.rareTickets());
                } else {
                    assertEquals(1, out.rareTickets());
                }
            }
            assertTrue(core.loginRewardClaims().hasMilestone(PLAYER.value(), 7));
        }
    }

    @Test
    void smokeMilestoneSeedsAndGrantsRare() throws Exception {
        Instant now = ZonedDateTime.of(2026, 8, 9, 15, 0, 0, 0, TOKYO).toInstant();
        Clock clock = Clock.fixed(now, TOKYO);
        try (FuguCore core = FuguCore.open(temp.resolve("login-smoke-ms.db"))) {
            ControlContext ctx = activate(core);
            LoginRewardService service = service(core, ctx, clock, 0);
            var result = service.smokeMilestone(PLAYER, 7);
            assertFalse(result.alreadyHad());
            assertEquals(7, result.seededClaims());
            assertEquals(1, result.rareGranted());
            assertTrue(service.status(PLAYER).rareMilestoneDone());
            assertEquals(7L, service.status(PLAYER).cumulativeDays());
            List<EntitlementService.MailboxEntry> mail =
                    core.entitlements()
                            .listMailbox(new EntitlementService.MailboxRequest(PLAYER, ctx))
                            .entries();
            assertTrue(
                    mail.stream()
                            .anyMatch(e -> e.payloadJson().contains(GachaTicketRarity.RARE.itemId())));
        }
    }

    @Test
    void statusDoesNotOpenCurrentPeriodAndResetsStreakAfterTwoDayGap() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            Instant day1 = ZonedDateTime.of(2026, 8, 1, 15, 0, 0, 0, TOKYO).toInstant();
            LoginRewardService svcDay1 = service(core, ctx, Clock.fixed(day1, TOKYO), 0);
            assertTrue(svcDay1.status(PLAYER).unclaimed().isEmpty());
            assertTrue(
                    core.loginRewardClaims()
                            .eligiblePeriodIds(PLAYER.value(), List.of("2026-08-01"))
                            .isEmpty());

            svcDay1.openCurrentPeriod(PLAYER);
            assertEquals(LoginRewardService.ClaimOutcome.Kind.OK, svcDay1.claimOldest(PLAYER).kind());
            assertEquals(1, svcDay1.status(PLAYER).consecutiveStreak());

            // +2 days (1 missed day = within grace) keeps streak
            Instant day3 = ZonedDateTime.of(2026, 8, 3, 15, 0, 0, 0, TOKYO).toInstant();
            LoginRewardService svcDay3 = service(core, ctx, Clock.fixed(day3, TOKYO), 0);
            assertEquals(1, svcDay3.status(PLAYER).consecutiveStreak());

            // +3 days (>2 day gap) resets streak to 0
            Instant day4 = ZonedDateTime.of(2026, 8, 4, 15, 0, 0, 0, TOKYO).toInstant();
            LoginRewardService svcDay4 = service(core, ctx, Clock.fixed(day4, TOKYO), 0);
            assertEquals(0, svcDay4.status(PLAYER).consecutiveStreak());
        }
    }

    @Test
    void claimAllStopsWithFailedAtMaxIterationGuardAndReplayMilestoneReturnsZero() throws Exception {
        Instant now = ZonedDateTime.of(2026, 8, 9, 15, 0, 0, 0, TOKYO).toInstant();
        Clock clock = Clock.fixed(now, TOKYO);
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            // Seed 6 claims so 7th claim triggers milestone; pre-execute milestone reward as replay.
            LoginRewardService realSvc = service(core, ctx, clock, 0);
            realSvc.smokeSeedClaims(PLAYER, 6);
            OperationService replayOps =
                    new OperationService() {
                        @Override
                        public OperationResult executeReward(RewardOperationRequest request) {
                            if (request.idempotencyKey().value().contains("-milestone-")) {
                                return OperationResult.ok(
                                        new OperationId("op-replay"),
                                        OperationStatus.COMMITTED,
                                        null,
                                        true);
                            }
                            return core.operations().executeReward(request);
                        }

                        @Override
                        public OperationResult getStatus(OperationId operationId) {
                            return core.operations().getStatus(operationId);
                        }
                    };
            RewardGrantService grants = new RewardGrantService(replayOps);
            RewardDefinition common =
                    new RewardDefinition(
                            "login_daily_common",
                            1,
                            "fugu_coin",
                            0L,
                            "item",
                            GachaTicketRarity.COMMON.entitlementPayloadJson(1));
            RewardDefinition uncommon =
                    new RewardDefinition(
                            "login_daily_uncommon",
                            1,
                            "fugu_coin",
                            0L,
                            "item",
                            GachaTicketRarity.UNCOMMON.entitlementPayloadJson(1));
            RewardDefinition rare =
                    new RewardDefinition(
                            "login_milestone_rare_7",
                            1,
                            "fugu_coin",
                            0L,
                            "item",
                            GachaTicketRarity.RARE.entitlementPayloadJson(1));
            RewardDefinition epic =
                    new RewardDefinition(
                            "login_milestone_epic_30",
                            1,
                            "fugu_coin",
                            0L,
                            "item",
                            GachaTicketRarity.EPIC.entitlementPayloadJson(1));
            LoginRewardService svc =
                    new LoginRewardService(
                            grants, core.loginRewardClaims(), common, uncommon, rare, epic, ctx, clock, 3, 0);

            svc.openCurrentPeriod(PLAYER);
            LoginRewardService.ClaimOutcome seventh = svc.claimOldest(PLAYER);
            assertEquals(LoginRewardService.ClaimOutcome.Kind.OK, seventh.kind());
            assertEquals(0, seventh.rareTickets());

            // Verify claimAll loop guard: simulate replay=true where recordClaim hits idempotency_key conflict.
            Instant day10 = ZonedDateTime.of(2026, 8, 10, 15, 0, 0, 0, TOKYO).toInstant();
            String collidingKey = "loginreward-" + PLAYER.value() + "-2026-08-10";
            assertTrue(
                    core.loginRewardClaims()
                            .recordClaim(
                                    dev.fugu.core.reward.LoginRewardClaimCore.ClaimRow.of(
                                            PLAYER.value(),
                                            "2026-08-01",
                                            collidingKey,
                                            0L,
                                            "seed",
                                            1,
                                            now)));
            OperationService alwaysReplayCommon =
                    new OperationService() {
                        @Override
                        public OperationResult executeReward(RewardOperationRequest request) {
                            return OperationResult.ok(
                                    new OperationId("op-loop"),
                                    OperationStatus.COMMITTED,
                                    null,
                                    true);
                        }

                        @Override
                        public OperationResult getStatus(OperationId operationId) {
                            return core.operations().getStatus(operationId);
                        }
                    };
            LoginRewardService guardedSvc =
                    new LoginRewardService(
                            new RewardGrantService(alwaysReplayCommon),
                            core.loginRewardClaims(),
                            common,
                            uncommon,
                            rare,
                            epic,
                            ctx,
                            Clock.fixed(day10, TOKYO),
                            2,
                            0);
            List<LoginRewardService.ClaimOutcome> outcomes = guardedSvc.claimAll(PLAYER);
            assertEquals(5, outcomes.size());
            LoginRewardService.ClaimOutcome last = outcomes.get(outcomes.size() - 1);
            assertEquals(LoginRewardService.ClaimOutcome.Kind.FAILED, last.kind());
            assertEquals("MAX_ITERATIONS", last.detail());
        }
    }

    private static LoginRewardService service(
            FuguCore core, ControlContext ctx, Clock clock, int uncommonChance) {
        RewardGrantService grants = new RewardGrantService(core.operations());
        RewardDefinition common =
                new RewardDefinition(
                        "login_daily_common",
                        1,
                        "fugu_coin",
                        0L,
                        "item",
                        GachaTicketRarity.COMMON.entitlementPayloadJson(1));
        RewardDefinition uncommon =
                new RewardDefinition(
                        "login_daily_uncommon",
                        1,
                        "fugu_coin",
                        0L,
                        "item",
                        GachaTicketRarity.UNCOMMON.entitlementPayloadJson(1));
        RewardDefinition rare =
                new RewardDefinition(
                        "login_milestone_rare_7",
                        1,
                        "fugu_coin",
                        0L,
                        "item",
                        GachaTicketRarity.RARE.entitlementPayloadJson(1));
        RewardDefinition epic =
                new RewardDefinition(
                        "login_milestone_epic_30",
                        1,
                        "fugu_coin",
                        0L,
                        "item",
                        GachaTicketRarity.EPIC.entitlementPayloadJson(1));
        return new LoginRewardService(
                grants, core.loginRewardClaims(), common, uncommon, rare, epic, ctx, clock, 90, uncommonChance);
    }

    private static ControlContext activate(FuguCore core) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane()
                        .adoptContract(
                                new ControlPlaneService.AdoptRequest(
                                        new DeploymentId("deploy-s3-paper-26.2-87"), 1L, true));
        assertTrue(adopted.errorCode().isOk());
        return adopted.adoptedContext();
    }
}
