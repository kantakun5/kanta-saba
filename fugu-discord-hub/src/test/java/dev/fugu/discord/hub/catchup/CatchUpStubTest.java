package dev.fugu.discord.hub.catchup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.discord.hub.chat.BidirectionalChatBridge;
import java.util.List;
import org.junit.jupiter.api.Test;

class CatchUpStubTest {
    @Test
    void redactsSnowflakeAndUuid() {
        assertEquals(
                "hi [id] [uuid]",
                CatchUpStub.redact(
                        "hi 606298990576664596 7f6ea1ec-386e-3cbd-a126-cc5c3d13273f"));
    }

    @Test
    void rendersRecentBuffer() {
        BidirectionalChatBridge bridge = new BidirectionalChatBridge(8);
        bridge.record(
                BidirectionalChatBridge.Direction.MINECRAFT_TO_DISCORD, "alice", "hello");
        CatchUpStub stub = new CatchUpStub(bridge, true, 5);
        List<String> lines = stub.render();
        assertTrue(lines.get(0).contains("MC→DC"));
        assertTrue(lines.get(0).contains("alice"));
    }

    @Test
    void circuitStopsRender() {
        BidirectionalChatBridge bridge = new BidirectionalChatBridge(8);
        CatchUpStub stub = new CatchUpStub(bridge, true, 5);
        stub.openCircuit("test");
        assertTrue(stub.render().get(0).contains("circuit open"));
    }
}
