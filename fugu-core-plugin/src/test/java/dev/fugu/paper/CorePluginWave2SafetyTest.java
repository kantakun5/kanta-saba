package dev.fugu.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.FuguCore;
import dev.fugu.core.reward.LoginRewardClaimCore;
import dev.fugu.core.reward.LoginRewardPeriods;
import dev.fugu.paper.claim.ClaimAttemptMarker;
import dev.fugu.paper.reward.LoginRewardService;
import dev.fugu.paper.reward.OnlineBonusService;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import dev.fugu.paper.vault.VaultPlayerNames;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.logging.Logger;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;

/** Regression tests for W2-A fugu-core-plugin fixes (BUG-071, BUG-109, BUG-110, BUG-134, BUG-140). */
final class CorePluginWave2SafetyTest {
    @Test
    void bug109And134ClaimAttemptMarkerTracksAndRemovesIdsWithBound() {
        String state = null;
        assertFalse(ClaimAttemptMarker.containsId(state, "claim-1"));
        state = ClaimAttemptMarker.addId(state, "claim-1");
        assertTrue(ClaimAttemptMarker.containsId(state, "claim-1"));
        state = ClaimAttemptMarker.addId(state, "claim-2");
        assertTrue(ClaimAttemptMarker.containsId(state, "claim-1"));
        assertTrue(ClaimAttemptMarker.containsId(state, "claim-2"));
        state = ClaimAttemptMarker.removeId(state, "claim-1");
        assertFalse(ClaimAttemptMarker.containsId(state, "claim-1"));
        assertTrue(ClaimAttemptMarker.containsId(state, "claim-2"));
    }

    @Test
    void bug071OnlineBonusRejectsNegativeRateAndMultiplicationOverflow() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx =
                    core.controlPlane()
                            .adoptContract(
                                    new ControlPlaneService.AdoptRequest(
                                            new DeploymentId("dep-bonus"), 1L, true))
                            .adoptedContext();
            RewardDefinition ticket =
                    new RewardDefinition(
                            "ticket.common", 1, "fugu_coin", 0L, "item", "{\"id\":\"minecraft:paper\"}");
            RewardGrantService grants = new RewardGrantService(core.operations());
            Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
            Logger log = Logger.getLogger("bonus-test");

            // Negative coin rate rejected at construction.
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            new OnlineBonusService(
                                    core.onlineBonus(),
                                    core.currency(),
                                    grants,
                                    ticket,
                                    ctx,
                                    new CurrencyId("fugu_coin"),
                                    -100L,
                                    clock,
                                    log));

            // Overflowing grant15 * coinMinorPer15 fails cleanly without consuming pending.
            OnlineBonusService svc =
                    new OnlineBonusService(
                            core.onlineBonus(),
                            core.currency(),
                            grants,
                            ticket,
                            ctx,
                            new CurrencyId("fugu_coin"),
                            Long.MAX_VALUE / 2 + 10,
                            clock,
                            log);
            PlayerId p = new PlayerId("00000000-0000-0000-0000-0000000000d1");
            core.onlineBonus().save(core.onlineBonus().load(p.value()).withPending(2, 0));
            OnlineBonusService.ClaimResult res = svc.claim(p);
            assertFalse(res.ok());
            assertEquals("OVERFLOW", res.detail());
            assertEquals(2, core.onlineBonus().load(p.value()).pending15());
        }
    }

    @Test
    void bug110LoginRewardAlreadyBranchRecoversMissedMilestone() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx =
                    core.controlPlane()
                            .adoptContract(
                                    new ControlPlaneService.AdoptRequest(
                                            new DeploymentId("dep-login"), 1L, true))
                            .adoptedContext();
            RewardDefinition common =
                    new RewardDefinition("common", 1, "fugu_coin", 0L, "item", "{\"id\":\"minecraft:paper\"}");
            RewardDefinition uncommon =
                    new RewardDefinition("uncommon", 1, "fugu_coin", 0L, "item", "{\"id\":\"minecraft:paper\"}");
            RewardDefinition rare =
                    new RewardDefinition("rare", 1, "fugu_coin", 0L, "item", "{\"id\":\"minecraft:diamond\"}");
            RewardDefinition epic =
                    new RewardDefinition("epic", 1, "fugu_coin", 0L, "item", "{\"id\":\"minecraft:netherite_ingot\"}");
            Clock clock = Clock.fixed(Instant.parse("2026-12-07T03:00:00Z"), ZoneOffset.UTC);
            LoginRewardService svc =
                    new LoginRewardService(
                            new RewardGrantService(core.operations()),
                            core.loginRewardClaims(),
                            common,
                            uncommon,
                            rare,
                            epic,
                            ctx,
                            clock,
                            14,
                            0);
            PlayerId p = new PlayerId("00000000-0000-0000-0000-0000000000e1");
            LocalDate today = svc.currentPeriod();
            // Simulate 7 claims recorded in DB, but crash occurred BEFORE 7-day Rare milestone was granted.
            for (int i = 6; i >= 0; i--) {
                String pid = LoginRewardPeriods.periodId(today.minusDays(i));
                core.loginRewardClaims().openPeriod(p.value(), pid, clock.instant());
                core.loginRewardClaims()
                        .recordClaim(
                                LoginRewardClaimCore.ClaimRow.of(
                                        p.value(), pid, "k-" + pid, 0L, "common", 1, clock.instant()));
            }
            assertFalse(core.loginRewardClaims().hasMilestone(p.value(), 7));

            // Re-claiming today recovers the missed 7-day Rare milestone.
            LoginRewardService.ClaimOutcome recovered = svc.claimPeriod(p, today, false);
            assertEquals(LoginRewardService.ClaimOutcome.Kind.OK, recovered.kind());
            assertEquals(1, recovered.rareTickets());
            assertTrue(core.loginRewardClaims().hasMilestone(p.value(), 7));

            // Second retry now cleanly returns ALREADY.
            LoginRewardService.ClaimOutcome second = svc.claimPeriod(p, today, false);
            assertEquals(LoginRewardService.ClaimOutcome.Kind.ALREADY, second.kind());
        }
    }

    @Test
    void bug140VaultNameOfHandlesNullUuidWithoutNpe() {
        OfflinePlayer nullBoth =
                (OfflinePlayer)
                        Proxy.newProxyInstance(
                                OfflinePlayer.class.getClassLoader(),
                                new Class<?>[] {OfflinePlayer.class},
                                (p, m, a) -> null);
        assertNull(VaultPlayerNames.nameOf(null));
        assertNull(VaultPlayerNames.nameOf(nullBoth));
    }
}
