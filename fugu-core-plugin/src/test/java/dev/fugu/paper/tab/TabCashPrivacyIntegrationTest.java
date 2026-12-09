package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabState;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.core.FuguCore;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R7 regression: public → opt-out → opt-in must show the real balance again, using the real
 * CurrencyCore read path and a real background thread (not a direct executor).
 */
class TabCashPrivacyIntegrationTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID TARGET = UUID.fromString("027d603b-0e5e-397e-8a16-c3ecc151901b");
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-cash-r7");

    @TempDir Path dataFolder;

    private static ControlContext activate(FuguCore core) {
        var adopted =
                core.controlPlane()
                        .adoptContract(
                                new dev.fugu.api.control.ControlPlaneService.AdoptRequest(
                                        DEPLOYMENT, 1L, true));
        assertEquals(FuguErrorCode.OK, adopted.errorCode());
        assertEquals(CoreLocalState.ACTIVE, adopted.localState());
        return adopted.adoptedContext();
    }

    private static void reward(FuguCore core, ControlContext ctx, UUID player, long minor) {
        CurrencyService.PostingResult result =
                core.currency()
                        .postSourceReward(
                                new CurrencyService.PostingRequest(
                                        new IdempotencyKey("cash-seed-" + minor),
                                        new PlayerId(player.toString()),
                                        new AccountId("unused:sink"),
                                        Money.ofMinor(COIN, minor),
                                        ctx,
                                        "test_seed"));
        assertEquals(FuguErrorCode.OK, result.errorCode());
    }

    /** The same read TabCoreServices performs on its background thread. */
    private static java.util.OptionalLong read(FuguCore core, ControlContext ctx, UUID id) {
        try {
            CurrencyService.BalanceResult result =
                    core.currency()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(id.toString()), COIN, ctx));
            if (result == null || result.balance().isEmpty()) {
                return java.util.OptionalLong.empty();
            }
            return java.util.OptionalLong.of(result.balance().orElseThrow().amountMinor());
        } catch (RuntimeException ex) {
            return java.util.OptionalLong.empty();
        }
    }

    private TabSnapshot snapshot() {
        TabSnapshot.Row row =
                new TabSnapshot.Row(
                        TARGET,
                        "Target",
                        false,
                        TabFieldValue.hidden(TabFieldKind.COORDINATES, System.currentTimeMillis()));
        return new TabSnapshot(Map.of(TARGET, row), System.currentTimeMillis(), 1L);
    }

    private static TabFieldValue cash(TabCashSource source) {
        return source.read(new TabQuery(VIEWER, TARGET)).field(TabFieldKind.CASH_MINOR).orElseThrow();
    }

    /** Waits for the background read to publish the expected amount. */
    private static TabFieldValue awaitValue(TabCashSource source, long expectMinor) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        TabFieldValue last = null;
        while (System.nanoTime() < deadline) {
            last = cash(source);
            if (last.state() == TabState.VISIBLE
                    && last.numberValue() != null
                    && last.numberValue() == expectMinor) {
                return last;
            }
            Thread.sleep(50L);
        }
        throw new AssertionError("cash never reached " + expectMinor + "; last=" + last);
    }

    @Test
    void publicHiddenPublicReturnsTheDatabaseBalance() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            reward(core, ctx, TARGET, 10_000_000L);
            ExecutorService executor =
                    Executors.newSingleThreadExecutor(
                            r -> {
                                Thread t = new Thread(r, "test-tab-cash");
                                t.setDaemon(true);
                                return t;
                            });
            try {
                TabCashCache cache =
                        new TabCashCache(
                                id -> read(core, ctx, id),
                                5_000L,
                                5_000L,
                                System::currentTimeMillis,
                                executor);
                TabPreferences prefs = new TabPreferences(dataFolder, Logger.getLogger("cash-it"));
                TabCashSource source = new TabCashSource(this::snapshot, prefs, cache);

                // Public by default: the first read queues a refresh, the next one sees the value.
                assertTrue(
                        cash(source).state() == TabState.UNKNOWN
                                || cash(source).state() == TabState.VISIBLE);
                awaitValue(source, 10_000_000L);

                // Opt-out hides it and carries no number.
                prefs.setCashVisible(TARGET, false);
                cache.invalidate(TARGET);
                TabFieldValue hidden = cash(source);
                assertEquals(TabState.HIDDEN, hidden.state());
                assertTrue(hidden.number().isEmpty());

                // Opt-in: the command invalidates, the cache refetches from the DB.
                prefs.setCashVisible(TARGET, true);
                cache.invalidate(TARGET);
                awaitValue(source, 10_000_000L);
                assertFalse(prefs.cashHidden(TARGET));

                // `/fugu tab cash reload` re-reads the file and refreshes online players without
                // dropping the last known value: the next detail is still VISIBLE.
                prefs.reload();
                assertFalse(prefs.cashHidden(TARGET));
                TabFieldValue afterReload = cash(source);
                assertEquals(TabState.VISIBLE, afterReload.state());
                assertEquals(10_000_000L, afterReload.numberValue());
                awaitValue(source, 10_000_000L);
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void commitInvalidationShowsTheNewBalance() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx = activate(core);
            reward(core, ctx, TARGET, 1_000L);
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                TabCashCache cache =
                        new TabCashCache(
                                id -> read(core, ctx, id),
                                60_000L,
                                5_000L,
                                System::currentTimeMillis,
                                executor);
                TabPreferences prefs = new TabPreferences(dataFolder, Logger.getLogger("cash-it2"));
                TabCashSource source = new TabCashSource(this::snapshot, prefs, cache);
                awaitValue(source, 1_000L);

                reward(core, ctx, TARGET, 5_000L);
                // The commit listener refreshes in place: the detail keeps showing the previous
                // balance until the new one is read, and never drops to UNKNOWN.
                cache.refresh(TARGET);
                TabFieldValue during = cash(source);
                assertEquals(TabState.VISIBLE, during.state(), "value kept during the commit refresh");
                awaitValue(source, 6_000L);
            } finally {
                executor.shutdownNow();
            }
        }
    }
}
