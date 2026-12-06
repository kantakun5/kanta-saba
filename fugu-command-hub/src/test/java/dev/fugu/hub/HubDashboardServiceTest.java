package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class HubDashboardServiceTest {
    @Test
    void formatMinorFormatsIntegersFractionsNegativesAndCommas() {
        assertEquals("0", HubDashboardService.formatMinor(0L, 2));
        assertEquals("1", HubDashboardService.formatMinor(100L, 2));
        assertEquals("1.5", HubDashboardService.formatMinor(150L, 2));
        assertEquals("0.05", HubDashboardService.formatMinor(5L, 2));
        assertEquals("1,234.56", HubDashboardService.formatMinor(123456L, 2));
        assertEquals("1,000,000", HubDashboardService.formatMinor(100_000_000L, 2));
        assertEquals("-1,234.56", HubDashboardService.formatMinor(-123456L, 2));
        assertEquals("12,345", HubDashboardService.formatMinor(12345L, 0));
        assertEquals("1,000", HubDashboardService.formatMinor(1000L, -1));
    }

    @Test
    void worldDisplayNameMapsKnownWorldsAndFallsBackSafely() {
        assertEquals("オーバーワールド", HubDashboardService.worldDisplayName("world"));
        assertEquals("オーバーワールド", HubDashboardService.worldDisplayName(null));
        assertEquals("オーバーワールド", HubDashboardService.worldDisplayName("  "));
        assertEquals("ネザー", HubDashboardService.worldDisplayName("world_nether"));
        assertEquals("エンド", HubDashboardService.worldDisplayName("world_the_end"));
        assertEquals("レイド", HubDashboardService.worldDisplayName("fugu_raid"));
        assertEquals("レイド", HubDashboardService.worldDisplayName(" FUGU_RAID "));
        assertEquals("event_arena", HubDashboardService.worldDisplayName("event_arena"));
    }

    @Test
    void nullAndIsolatedLifecycleCallsNeverThrowOrBlock() {
        HubDashboard unknown = HubDashboard.unknown("オーバーワールド", 3);
        assertEquals("確認中...", unknown.balanceText());
        assertFalse(unknown.balanceKnown());
        assertEquals(0, unknown.mailboxPending());
        assertEquals(1, unknown.serverDay());
        assertEquals(0, unknown.difficultyPercent());
        assertEquals(3, unknown.onlineCount());
        assertEquals("オーバーワールド", unknown.worldName());

        HubDashboardService service = new HubDashboardService(2, "");
        UUID playerId = UUID.randomUUID();
        assertEquals(MailboxIcons.UNKNOWN, service.cachedMailboxPending(null));
        assertEquals(MailboxIcons.UNKNOWN, service.cachedMailboxPending(playerId));

        HubDashboard snapshot = service.snapshot(null, null);
        assertEquals("確認中...", snapshot.balanceText());
        assertFalse(snapshot.balanceKnown());
        assertEquals(0, snapshot.mailboxPending());

        service.invalidateMailbox(null);
        service.invalidateMailbox(playerId);
        service.invalidateBalance(null);
        service.invalidateForRefresh(null);
        service.clear(null);
        service.clear(playerId);
        service.shutdown();
    }

    @Test
    void invalidateBalanceAndRefreshExpireTtlWithoutFlicker() {
        HubDashboardService service = new HubDashboardService(2, "fugu_coin");
        UUID playerId = UUID.randomUUID();
        service.seedCacheForTest(playerId, 3, 12345L, 1_000L);

        assertEquals(3, service.cachedMailboxPending(playerId));
        assertEquals("123.45", service.cachedBalanceText(playerId));
        assertTrue(service.hasFreshMailbox(playerId));
        assertTrue(service.hasFreshBalance(playerId));
        assertEquals(0L, service.mailboxGeneration(playerId));
        assertEquals(0L, service.balanceGeneration(playerId));

        service.invalidateBalance(playerId);
        assertFalse(service.hasFreshBalance(playerId));
        assertEquals("123.45", service.cachedBalanceText(playerId));
        assertEquals(1L, service.balanceGeneration(playerId));
        assertTrue(service.hasFreshMailbox(playerId));
        assertEquals(3, service.cachedMailboxPending(playerId));
        assertEquals(0L, service.mailboxGeneration(playerId));

        service.seedCacheForTest(playerId, 4, 23456L, 2_000L);
        service.invalidateForRefresh(playerId);
        assertFalse(service.hasFreshMailbox(playerId));
        assertFalse(service.hasFreshBalance(playerId));
        assertEquals(4, service.cachedMailboxPending(playerId));
        assertEquals("234.56", service.cachedBalanceText(playerId));
        assertEquals(1L, service.mailboxGeneration(playerId));
        assertEquals(2L, service.balanceGeneration(playerId));
    }
}
