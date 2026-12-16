package dev.fugu.companion.fabric.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.boss.AshvaldZone;
import dev.fugu.companion.client.boss.AshvaldZone.Shape;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AshvaldZoneRendererTest {
    private record Point(float x, float z) {}

    @Test
    void submittedQuadsCoverTheDangerAreaOnceThroughoutCharge() {
        for (int tick : new int[] {0, 7, 21, 23}) {
            checkArea(Shape.CIRCLE, 11, 0, tick, Math.PI * 121);
            checkArea(Shape.CONE, 8.5, 110, tick, Math.toRadians(110) * 8.5 * 8.5);
            checkArea(Shape.LINE, 14, 2.4, tick, 14 * 4.8);
            checkArea(Shape.DONUT, 13, 5.5, tick, Math.PI * (169 - 5.5 * 5.5));
        }
    }

    private static void checkArea(Shape shape, double size, double secondary, int tick, double expected) {
        List<Point> vertices = new ArrayList<>();
        VertexConsumer sink = (VertexConsumer) Proxy.newProxyInstance(
                VertexConsumer.class.getClassLoader(), new Class<?>[] {VertexConsumer.class}, (proxy, method, args) -> {
                    if (method.getName().equals("addVertex")) {
                        assertEquals(0.035f, (float) args[2], 1e-5f);
                        vertices.add(new Point((float) args[1], (float) args[3]));
                    }
                    return proxy;
                });
        var zone = new AshvaldZone(shape, 5, 64, -8, 0, 1, size, secondary, tick, 23);
        AshvaldZoneRenderer.submitZone(new PoseStack().last(), sink, zone, 5, 64, -8, 0);
        assertEquals(0, vertices.size() % 4);
        double area = 0;
        for (int i = 0; i < vertices.size(); i += 4) {
            double twice = 0;
            for (int j = 0; j < 4; j++) {
                Point a = vertices.get(i + j);
                Point b = vertices.get(i + (j + 1) % 4);
                twice += a.z * b.x - a.x * b.z;
                double r = Math.hypot(a.x, a.z);
                if (shape == Shape.DONUT) {
                    assertTrue(r >= secondary - 1e-5);
                } else if (shape == Shape.CONE && r > 0) {
                    assertTrue(a.z / r >= Math.cos(Math.toRadians(secondary)) - 1e-5);
                } else if (shape == Shape.LINE) {
                    assertTrue(Math.abs(a.x) <= secondary + 1e-5 && a.z >= 0 && a.z <= size);
                }
            }
            assertTrue(twice > 0, "quad must face up");
            area += twice * 0.5;
        }
        assertEquals(expected, area, expected * 0.001, shape.toString());
    }
}
