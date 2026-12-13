package dev.fugu.map.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class McChatFallbackListenerTest {

    private record Push(String source, String name, String message, long ts) {
    }

    @Test
    void relaysToGatewayOnceWhenSpiAbsent() {
        List<Push> pushes = new ArrayList<>();
        boolean pushed = McChatFallbackListener.relay(false, false, "Alice", "hello §a web", 42L,
                (source, name, message, ts) -> {
                    pushes.add(new Push(source, name, message, ts));
                    return true;
                });
        assertTrue(pushed);
        assertEquals(List.of(new Push("MC", "Alice", "hello  web", 42L)), pushes);
    }

    @Test
    void neverRelaysWhileSpiPresentSoNoDuplicateWithHubRelay() {
        List<Push> pushes = new ArrayList<>();
        boolean pushed = McChatFallbackListener.relay(false, true, "Alice", "hello", 42L,
                (source, name, message, ts) -> {
                    pushes.add(new Push(source, name, message, ts));
                    return true;
                });
        assertFalse(pushed);
        assertTrue(pushes.isEmpty(), "SPI-present MC chat is relayed by DiscordHub only");
    }

    @Test
    void cancelledOrEmptyMessagesAreNotRelayed() {
        List<Push> pushes = new ArrayList<>();
        WebChatRelayService.GatewayChatPusher pusher = (source, name, message, ts) -> {
            pushes.add(new Push(source, name, message, ts));
            return true;
        };
        assertFalse(McChatFallbackListener.relay(true, false, "Alice", "hello", 1L, pusher));
        assertFalse(McChatFallbackListener.relay(false, false, "Alice", "§a", 1L, pusher));
        assertFalse(McChatFallbackListener.relay(false, false, "Alice", "hello", 1L, null));
        assertTrue(pushes.isEmpty());
    }

    @Test
    void crLfInMcMessageBecomesSpacesBeforePush() {
        List<Push> pushes = new ArrayList<>();
        boolean pushed = McChatFallbackListener.relay(false, false, "Alice", "line1\r\nline2", 7L,
                (source, name, message, ts) -> {
                    pushes.add(new Push(source, name, message, ts));
                    return true;
                });
        assertTrue(pushed);
        assertEquals("line1  line2", pushes.get(0).message());
    }
}
