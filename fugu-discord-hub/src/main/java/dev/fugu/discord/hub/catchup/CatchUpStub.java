package dev.fugu.discord.hub.catchup;

import dev.fugu.discord.hub.chat.BidirectionalChatBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Non-AI catch-up stub: redacted recent chat buffer only. Never sends Discord bodies to external AI.
 */
public final class CatchUpStub {
    private static final Pattern SNOWFLAKE = Pattern.compile("\\b\\d{17,20}\\b");
    private static final Pattern UUID =
            Pattern.compile(
                    "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");

    private final BidirectionalChatBridge bridge;
    private final boolean enabled;
    private final int maxLines;
    private volatile boolean circuitOpen;

    public CatchUpStub(BidirectionalChatBridge bridge, boolean enabled, int maxLines) {
        this.bridge = Objects.requireNonNull(bridge);
        this.enabled = enabled;
        this.maxLines = Math.max(1, maxLines);
    }

    public void openCircuit(String reason) {
        circuitOpen = true;
    }

    public void closeCircuit() {
        circuitOpen = false;
    }

    public boolean circuitOpen() {
        return circuitOpen;
    }

    public List<String> render() {
        if (!enabled) {
            return List.of("catch-up disabled (config)");
        }
        if (circuitOpen) {
            return List.of("catch-up circuit open — chat continues via DiscordSRV");
        }
        List<BidirectionalChatBridge.ChatEvent> recent = bridge.recent();
        int from = Math.max(0, recent.size() - maxLines);
        List<String> lines = new ArrayList<>();
        for (int i = from; i < recent.size(); i++) {
            BidirectionalChatBridge.ChatEvent e = recent.get(i);
            String dir =
                    e.direction() == BidirectionalChatBridge.Direction.MINECRAFT_TO_DISCORD
                            ? "MC→DC"
                            : "DC→MC";
            lines.add("[" + dir + "] " + redact(e.sender()) + ": " + redact(e.message()));
        }
        if (lines.isEmpty()) {
            lines.add("(no recent buffered chat)");
        }
        return lines;
    }

    static String redact(String raw) {
        if (raw == null) {
            return "";
        }
        String out = SNOWFLAKE.matcher(raw).replaceAll("[id]");
        out = UUID.matcher(out).replaceAll("[uuid]");
        return out;
    }
}
