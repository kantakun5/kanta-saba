package dev.fugu.cooking.visual;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.cooking.companion.MiniJson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CookingVisualAiClientTest {

    @Test
    void loopbackUrlAcceptsIpv6BracketsAnd127Slash8Only() {
        assertTrue(CookingVisualAiClient.isLoopbackUrl("http://[::1]:28895/v1"));
        assertTrue(CookingVisualAiClient.isLoopbackUrl("http://[0:0:0:0:0:0:0:1]:28895/v1"));
        assertTrue(CookingVisualAiClient.isLoopbackUrl("http://127.0.0.1:28895/v1"));
        assertTrue(CookingVisualAiClient.isLoopbackUrl("http://127.5.0.9:28895/v1"));
        assertTrue(CookingVisualAiClient.isLoopbackUrl("https://localhost:28895/v1"));
        assertTrue(CookingVisualAiClient.isLoopbackUrl("http://LOCALHOST:28895/v1"));

        assertFalse(CookingVisualAiClient.isLoopbackUrl("http://foo.localhost:28895/v1"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("http://sub.localhost:28895/v1"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("file://localhost/tmp/x"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("ftp://127.0.0.1/x"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("http://example.com/v1"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("http://128.0.0.1/v1"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("http://[::2]/v1"));
        assertFalse(CookingVisualAiClient.isLoopbackUrl(null));
        assertFalse(CookingVisualAiClient.isLoopbackUrl(""));
        assertFalse(CookingVisualAiClient.isLoopbackUrl("not a url"));
    }

    private static String visualJson(String palette1) {
        List<Object> rows = new ArrayList<>();
        rows.add("111111111111111111111111");
        rows.add("111111111111111111111111");
        for (int i = 2; i < 24; i++) {
            rows.add(".".repeat(24));
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("vessel", "plate");
        root.put("palette", Map.of("1", palette1));
        root.put("icon_24", rows);
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("shape", "box");
        part.put("color", "#FF0000");
        root.put("parts", List.of(part));
        return MiniJson.stringify(root);
    }

    @Test
    void parseVisualJsonIgnoresFullyTransparentPaletteColors() {
        // 48 non-'.' cells, but the only palette color is #RRGGBBAA with alpha 00.
        assertTrue(CookingVisualAiClient.parseVisualJson(visualJson("#FF000000"), true).isEmpty());
        assertTrue(CookingVisualAiClient.parseVisualJson(visualJson("#FF00001F"), true).isEmpty());
        // Opaque form counts, and alpha exactly 32 counts as visible.
        assertTrue(CookingVisualAiClient.parseVisualJson(visualJson("#FF0000"), true).isPresent());
        assertTrue(CookingVisualAiClient.parseVisualJson(visualJson("#FF000020"), true).isPresent());
    }
}
