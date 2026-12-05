package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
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

    @Test
    void necroMinionIsNotTreatedAsEnemy() {
        assertTrue(HealthNametag.isEnemy(enemyProxy(Set.of())));
        assertFalse(HealthNametag.isEnemy(enemyProxy(Set.of("fugu_combat_minion"))));
        assertFalse(HealthNametag.isEnemy(null));
    }

    private static LivingEntity enemyProxy(Set<String> scoreboardTags) {
        return (LivingEntity)
                Proxy.newProxyInstance(
                        HealthNametagTest.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class, Enemy.class},
                        (proxy, method, args) -> {
                            if ("getScoreboardTags".equals(method.getName())
                                    && method.getParameterCount() == 0) {
                                return scoreboardTags;
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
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
