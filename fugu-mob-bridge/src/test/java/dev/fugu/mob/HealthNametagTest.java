package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;

class HealthNametagTest {
    @Test
    void colorBandsFollowHpRatio() {
        assertEquals(HealthNametag.GREEN, HealthNametag.colorForRatio(1.0));
        assertEquals(HealthNametag.GREEN, HealthNametag.colorForRatio(0.75));
        assertEquals(HealthNametag.YELLOW, HealthNametag.colorForRatio(0.74));
        assertEquals(HealthNametag.YELLOW, HealthNametag.colorForRatio(0.50));
        assertEquals(HealthNametag.ORANGE, HealthNametag.colorForRatio(0.49));
        assertEquals(HealthNametag.ORANGE, HealthNametag.colorForRatio(0.25));
        assertEquals(HealthNametag.RED, HealthNametag.colorForRatio(0.24));
        assertEquals(HealthNametag.RED, HealthNametag.colorForRatio(0.0));
    }

    @Test
    void hpLabelShowsRoundedCurrentAndMax() {
        Component label = HealthNametag.hpLabel(142.4, 200);
        assertEquals("❤ 142/200", plain(label));
        assertEquals("❤ 1/20", plain(HealthNametag.hpLabel(0.6, 20)));
    }

    private static String plain(Component component) {
        StringBuilder sb = new StringBuilder();
        appendPlain(component, sb);
        return sb.toString();
    }

    private static void appendPlain(Component component, StringBuilder sb) {
        if (component instanceof TextComponent text) {
            sb.append(text.content());
        }
        for (Component child : component.children()) {
            appendPlain(child, sb);
        }
    }
}
