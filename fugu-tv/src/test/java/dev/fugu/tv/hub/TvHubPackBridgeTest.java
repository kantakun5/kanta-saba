package dev.fugu.tv.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.pack.UnifiedResourcePackService;
import dev.fugu.tv.pack.TvResourcePackBridge;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TvHubPackBridgeTest {

    @Test
    void hubProviderShowsRealViewInWave2b() throws Exception {
        var config = dev.fugu.tv.config.TvPluginConfig.builder()
                .feature(dev.fugu.tv.config.TvPluginConfig.Feature.PURCHASE, true)
                .build();
        var provider = new TvHubPanelProvider(() -> config, () -> false, () -> true, null,
                id -> java.util.concurrent.CompletableFuture.completedFuture(true), id -> 1);
        assertEquals(Set.of("fugu_tv"), provider.supportedEntryIds());
        var view = provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Tester", "fugu_tv")).join();
        assertEquals("OPEN", view.statusBadge());
        assertFalse(view.metrics().isEmpty());
        assertEquals("1/3", view.metrics().get(0).value());
        assertEquals(3, view.sections().get(0).rows().size());
        assertTrue(view.actions().isEmpty());
        // Unknown actions fall back to the inspect view; no sealed notice remains.
        var acted = provider.act(HubPanelRequest.action(UUID.randomUUID(), "Tester", "fugu_tv", "anything")).join();
        assertEquals("OPEN", acted.statusBadge());
        assertTrue(acted.actions().isEmpty());
        assertFalse(acted.notice().contains("封止"), acted.notice());
    }

    static final class FakePack implements UnifiedResourcePackService {
        boolean sendResult;

        @Override public boolean isActive() { return true; }
        @Override public boolean sendToPlayer(UUID playerId) { return sendResult; }
        @Override public String downloadUrl() { return "http://127.0.0.1:8165/pack.zip"; }
        @Override public String sha1Hex() { return "abc123"; }
        @Override public int boundPort() { return 8165; }
    }

    @Test
    void packBridgeDelegatesAndFailsClosedWhenAbsent() {
        var fake = new FakePack();
        var bridge = new TvResourcePackBridge(() -> fake);
        assertTrue(bridge.isActive());
        assertEquals("abc123", bridge.sha1OrEmpty());
        assertEquals(8165, bridge.boundPortOrMinusOne());
        assertFalse(bridge.delegateSendToPlayer(UUID.randomUUID()));
        fake.sendResult = true;
        assertTrue(bridge.delegateSendToPlayer(UUID.randomUUID()));

        var absent = new TvResourcePackBridge(() -> null);
        assertFalse(absent.isActive());
        assertEquals("", absent.downloadUrlOrEmpty());
        assertEquals(-1, absent.boundPortOrMinusOne());
        assertFalse(absent.delegateSendToPlayer(UUID.randomUUID()));
    }
}
