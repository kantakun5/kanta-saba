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
    void hubProviderSealedInWave2a() throws Exception {
        var provider = new TvHubPanelProvider();
        assertEquals(Set.of("fugu_tv"), provider.supportedEntryIds());
        var view = provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Tester", "fugu_tv")).join();
        assertEquals("SEALED", view.statusBadge());
        assertTrue(view.actions().isEmpty());
        assertTrue(view.metrics().isEmpty());
        assertTrue(view.notice().contains("封止"), view.notice());
        // act() is equally sealed: no state change path exists in Wave 2A.
        var acted = provider.act(HubPanelRequest.action(UUID.randomUUID(), "Tester", "fugu_tv", "anything")).join();
        assertEquals("SEALED", acted.statusBadge());
        assertTrue(acted.actions().isEmpty());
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
