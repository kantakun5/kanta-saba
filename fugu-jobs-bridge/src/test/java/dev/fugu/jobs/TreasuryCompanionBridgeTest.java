package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.jobs.TreasuryWireCodec.Action;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class TreasuryCompanionBridgeTest {

    @Test
    void nonAdminIsStrictlyBlockedFromAllAdminActionsAndAdminTab() throws Exception {
        JobsTaxSettings taxSettings =
                JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of())
                        .settings();
        TreasurySettings tSettings = TreasurySettings.defaults(2);
        TreasuryStateStore store = new TreasuryStateStore(null, Logger.getAnonymousLogger(), tSettings);
        AtomicLong now = new AtomicLong(50_000L);
        TreasuryService service =
                new TreasuryService(
                        new StubRuntime(),
                        new CurrencyId("fugu_coin"),
                        taxSettings,
                        tSettings,
                        store,
                        now::get);
        store.startBoost("b1", 2500, 1_000_000L, now.get(), 60 * 60_000L, "Admin");

        RecordingPacketPort port = new RecordingPacketPort();
        TreasuryCompanionBridge bridge =
                new TreasuryCompanionBridge(
                        null,
                        taxSettings,
                        service,
                        () -> null,
                        Logger.getAnonymousLogger(),
                        Runnable::run,
                        Runnable::run,
                        port,
                        now::get);

        Player nonAdmin = fakePlayer(UUID.randomUUID(), "Regular", false, true);
        assertTrue(bridge.isCompanionCapable(nonAdmin));

        // Attempt all 6 mutating OP actions as non-admin -> none may mutate store!
        List<Action> attempts =
                List.of(
                        new Action(TreasuryWireCodec.ACT_ADMIN_DIVIDEND, "ADMIN", 100_000L, 0, 0, false, "", ""),
                        new Action(TreasuryWireCodec.ACT_ADMIN_BOOST_START, "ADMIN", 100_000L, 2500, 30, false, "", ""),
                        new Action(TreasuryWireCodec.ACT_ADMIN_BOOST_STOP, "ADMIN", 0L, 0, 0, false, "", ""),
                        new Action(TreasuryWireCodec.ACT_ADMIN_GRANT, "ADMIN", 100_000L, 0, 0, false, "Regular", "test"),
                        new Action(TreasuryWireCodec.ACT_ADMIN_BURN, "ADMIN", 100_000L, 0, 0, false, "", "test"),
                        new Action(TreasuryWireCodec.ACT_ADMIN_AUTO_SET, "ADMIN", 5_000_000L, 0, 0, true, "dividend", ""));
        for (Action act : attempts) {
            now.addAndGet(200L);
            bridge.handleAction(nonAdmin, act);
        }
        // Boost must still be active and auto-trigger still disabled
        assertTrue(store.activeBoost(now.get()).isPresent(), "non-admin must not stop active boost");
        assertFalse(store.autoState().enabled(), "non-admin must not enable auto-trigger");

        // Admin CAN update auto-trigger and stop active boost
        Player admin = fakePlayer(UUID.randomUUID(), "OpUser", true, true);
        now.addAndGet(200L);
        bridge.handleAction(
                admin,
                new Action(
                        TreasuryWireCodec.ACT_ADMIN_AUTO_SET,
                        "ADMIN",
                        8_000_000L,
                        0,
                        0,
                        true,
                        "dividend",
                        ""));
        assertTrue(store.autoState().enabled());
        assertEquals(TreasurySettings.AutoMode.DIVIDEND, store.autoState().mode());
        assertEquals(8_000_000L, store.autoState().thresholdMinor());

        now.addAndGet(200L);
        bridge.handleAction(
                admin,
                new Action(
                        TreasuryWireCodec.ACT_ADMIN_BOOST_STOP,
                        "ADMIN",
                        0L,
                        0,
                        0,
                        false,
                        "",
                        ""));
        assertTrue(store.activeBoost(now.get()).isEmpty(), "admin must be able to stop active boost");

        // Classic toggle disables companion detection and opens classic chat on OPEN_CLASSIC
        assertTrue(bridge.toggleClassic(nonAdmin));
        assertFalse(bridge.isCompanionCapable(nonAdmin));
        assertFalse(bridge.toggleClassic(nonAdmin));
        assertTrue(bridge.isCompanionCapable(nonAdmin));

        now.addAndGet(200L);
        bridge.handleAction(
                nonAdmin,
                new Action(TreasuryWireCodec.ACT_OPEN_CLASSIC, "", 0L, 0, 0, false, "", ""));
        assertEquals(1, port.classicChatCalls);

        // Verify FTR1 v1 wire magic on sent snapshot
        byte[] last = port.packets.get(port.packets.size() - 1);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(last))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            assertEquals("FTR1", new String(magic, StandardCharsets.US_ASCII));
            assertEquals(1, in.readUnsignedByte());
        }

        // Player without any tax/treasury permission has C2S dropped
        Player noPerm = fakePlayer(UUID.randomUUID(), "NoPerm", false, true, false);
        int packetsBefore = port.packets.size();
        now.addAndGet(200L);
        bridge.handleAction(
                noPerm,
                new Action(TreasuryWireCodec.ACT_REFRESH, "OVERVIEW", 0L, 0, 0, false, "", ""));
        assertEquals(packetsBefore, port.packets.size(), "player lacking tax/treasury perm must be dropped");

        // Overflow-safe formatGauge for very large balances (both width=8 and width=10, and MAX_VALUE/1)
        String gauge10 = TreasuryStateStore.formatGauge(Long.MAX_VALUE / 2L, 100L, 10);
        assertTrue(gauge10.startsWith("[■■■■■■■■■■] "), "expected full 10-block gauge, got: " + gauge10);
        assertFalse(gauge10.contains("-"), "percentage must not overflow negative: " + gauge10);
        String gauge8 = TreasuryStateStore.formatGauge(Long.MAX_VALUE / 2L, 100L, 8);
        assertTrue(gauge8.startsWith("[■■■■■■■■] "), "expected full 8-block gauge, got: " + gauge8);
        String gaugeMax = TreasuryStateStore.formatGauge(Long.MAX_VALUE, 1L, 10);
        assertTrue(gaugeMax.startsWith("[■■■■■■■■■■] "), "expected full max gauge, got: " + gaugeMax);
        assertFalse(gaugeMax.contains("-"), "MAX_VALUE/1 percentage must not wrap negative: " + gaugeMax);
    }

    @Test
    void menuTaxPanelIncludesLiveTreasuryBalanceBoostAndTaxSummary() {
        JobsTaxSettings taxSettings =
                JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of())
                        .settings();
        TreasuryStateStore.ActiveBoost boost =
                new TreasuryStateStore.ActiveBoost(
                        "b-live", 2500, 2_000_000L, 500_000L, 1_000L, 1_000L + 30 * 60_000L, "Admin");
        HubPanelView view =
                JobsTaxPanelBuilder.buildView(
                        taxSettings,
                        new JobsDailyIncomeService.Snapshot(2_000_000L, 25_000L),
                        Duration.ofHours(2),
                        OptionalLong.of(6_500_000L),
                        10_000_000L,
                        Optional.of(boost),
                        1_000L);
        assertEquals(3, view.sections().size());
        HubPanelView.Section treasurySec = view.sections().get(2);
        assertEquals("サーバー国庫・還元", treasurySec.heading());
        assertEquals(3, treasurySec.rows().size());
        assertEquals("サーバー国庫残高", treasurySec.rows().get(0).label());
        assertTrue(treasurySec.rows().get(0).value().contains("65000"));
        assertTrue(treasurySec.rows().get(1).label().contains("ブースト"));
        assertTrue(treasurySec.rows().get(2).value().contains("0%"));
    }

    private static Player fakePlayer(UUID id, String name, boolean admin, boolean listening) {
        return fakePlayer(id, name, admin, listening, true);
    }

    private static Player fakePlayer(
            UUID id, String name, boolean admin, boolean listening, boolean hasBasePerm) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getName" -> name;
                                    case "isOnline" -> true;
                                    case "hasPermission" ->
                                            (hasBasePerm
                                                            && ("fugu.tax.use".equals(args[0])
                                                                    || "fugu.treasury.use".equals(args[0])))
                                                    || admin;
                                    case "getListeningPluginChannels" ->
                                            listening ? Set.of(TreasuryWireCodec.S2C_CHANNEL) : Set.of();
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> name;
                                    default -> null;
                                });
    }

    private static final class RecordingPacketPort implements TreasuryCompanionBridge.PacketPort {
        final List<byte[]> packets = new ArrayList<>();
        int classicChatCalls;

        @Override
        public void sendPacket(Player player, byte[] payload) {
            packets.add(payload);
        }

        @Override
        public List<String> onlinePlayerNames() {
            return List.of("fugubot1", "fugubot2");
        }

        @Override
        public Player findOnlinePlayer(String exactName) {
            return null;
        }

        @Override
        public void showClassicChat(Player player) {
            classicChatCalls++;
        }
    }

    private static final class StubRuntime implements TreasuryService.RuntimePort {
        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public void scheduleSync(Runnable task) {
            task.run();
        }

        @Override
        public void scheduleAsync(Runnable task) {
            task.run();
        }

        @Override
        public CurrencyService currencyService() {
            return null;
        }

        @Override
        public ControlPlaneService controlPlaneService() {
            return null;
        }

        @Override
        public List<TreasuryService.OnlineRecipient> onlinePlayers() {
            return List.of();
        }

        @Override
        public void sendPlayer(UUID playerId, String message) {}

        @Override
        public void broadcast(String message) {}

        @Override
        public Logger logger() {
            return Logger.getAnonymousLogger();
        }
    }
}
