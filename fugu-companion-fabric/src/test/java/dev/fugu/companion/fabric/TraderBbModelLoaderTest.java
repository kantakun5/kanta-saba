package dev.fugu.companion.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.fabric.client.TraderBbModelLoader;
import dev.fugu.companion.fabric.client.TraderBbModelLoader.ConvertedBox;
import dev.fugu.companion.fabric.client.TraderBbModelLoader.ConvertedPart;
import dev.fugu.companion.fabric.client.TraderBbModelLoader.PoseResult;
import dev.fugu.companion.fabric.client.TraderBbModelLoader.ResolvedSpec;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TraderBbModelLoaderTest {
    private static final List<String> ALL_TRADERS =
            List.of(
                    "general",
                    "blackmarket",
                    "potion",
                    "weapons",
                    "armor",
                    "food",
                    "ores",
                    "magic",
                    "blocks");

    @AfterEach
    void tearDown() {
        TraderBbModelLoader.clearCache();
    }

    @Test
    void loadsAndConvertsAllNineTraderModelsFromClasspath() {
        for (String id : ALL_TRADERS) {
            ResolvedSpec resolved = TraderBbModelLoader.loadSpecFromClasspathOrFallback(id);
            assertEquals(id, resolved.resolvedId());
            ConvertedPart root = TraderBbModelLoader.convertSpec(resolved.spec());
            assertEquals("root", root.name());
            assertEquals(24.0f, root.pose().y(), 1e-4f);
            assertTrue(root.child("body").isPresent(), "Missing body for " + id);
            assertTrue(root.child("right_leg").isPresent(), "Missing right_leg for " + id);
            assertTrue(root.child("left_leg").isPresent(), "Missing left_leg for " + id);
            ConvertedPart body = root.child("body").orElseThrow();
            assertTrue(body.child("head").isPresent(), "Missing head for " + id);
            assertTrue(body.child("right_arm").isPresent(), "Missing right_arm for " + id);
            assertTrue(body.child("left_arm").isPresent(), "Missing left_arm for " + id);
        }
    }

    @Test
    void fallsBackGracefullyForUnknownTraderId() {
        ResolvedSpec fallback = TraderBbModelLoader.loadSpecFromClasspathOrFallback("nonexistent_mystery_trader");
        assertEquals("general", fallback.resolvedId());
        ConvertedPart root = TraderBbModelLoader.convertSpec(fallback.spec());
        ConvertedPart body = root.child("body").orElseThrow();
        assertTrue(body.child("backpack").isPresent());
        assertTrue(body.child("backpack").orElseThrow().child("lantern").isPresent());
    }

    @Test
    void convertsBlockbenchToRightHandedMcModelPartCoordinatesAndRotatedCubes() {
        ResolvedSpec generalSpec = TraderBbModelLoader.loadSpecFromClasspathOrFallback("general");
        ConvertedPart root = TraderBbModelLoader.convertSpec(generalSpec.spec());
        assertEquals(0.0f, root.pose().x(), 1e-4f);
        assertEquals(24.0f, root.pose().y(), 1e-4f);
        assertEquals(0.0f, root.pose().z(), 1e-4f);

        ConvertedPart body = root.child("body").orElseThrow();
        assertEquals(-10.0f, body.pose().y(), 1e-4f);

        // right_arm pivot (6,22,0) in BB -> MC (-6, -12, 0), matching HumanoidModel right_arm on -X
        ConvertedPart rightArm = body.child("right_arm").orElseThrow();
        assertEquals(-6.0f, rightArm.pose().x(), 1e-4f);
        assertEquals(-12.0f, rightArm.pose().y(), 1e-4f);
        ConvertedPart leftArm = body.child("left_arm").orElseThrow();
        assertEquals(6.0f, leftArm.pose().x(), 1e-4f);

        // head pivot (0,22,0) relative to body pivot (0,10,0) -> dy = -(22 - 10) = -12
        ConvertedPart head = body.child("head").orElseThrow();
        assertEquals(-12.0f, head.pose().y(), 1e-4f);
        // head cube origin [-4,22,-4] size [8,8,8] relative to (0,22,0) -> x0 = -(-4+8-0) = -4, y0 = -8
        ConvertedBox headBox = head.boxes().get(0);
        assertEquals(-4.0f, headBox.x(), 1e-4f);
        assertEquals(-8.0f, headBox.y(), 1e-4f);
        assertEquals(-4.0f, headBox.z(), 1e-4f);
        assertEquals(8.0f, headBox.h(), 1e-4f);

        // general hat has rotated brim upturn & feather wrapped in __rot_ children
        ConvertedPart hat = head.child("hat").orElseThrow();
        ConvertedPart upturn = hat.child("hat__rot_0").orElseThrow();
        // brim upturn pivot (-6,29,0) rel to hat (0,29,0) -> x = +6.0, rot=[0,0,28] -> zRot = +rad(28)
        assertEquals(6.0f, upturn.pose().x(), 1e-4f);
        assertEquals(0.0f, upturn.pose().y(), 1e-4f);
        assertEquals((float) Math.toRadians(28.0), upturn.pose().zRot(), 1e-4f);

        ConvertedPart feather = hat.child("hat__rot_1").orElseThrow();
        // feather pivot (-4,31,1) -> x = +4.0, rot=[-22,0,20] -> xRot = +rad(22), zRot = +rad(20)
        assertEquals(4.0f, feather.pose().x(), 1e-4f);
        assertEquals((float) Math.toRadians(22.0), feather.pose().xRot(), 1e-4f);
        assertEquals((float) Math.toRadians(20.0), feather.pose().zRot(), 1e-4f);

        // potion crooked witch hat tip rot=[38,0,-42] -> xRot = -rad(38), zRot = -rad(42)
        ResolvedSpec potionSpec = TraderBbModelLoader.loadSpecFromClasspathOrFallback("potion");
        ConvertedPart potionHat =
                TraderBbModelLoader.convertSpec(potionSpec.spec())
                        .child("body").orElseThrow()
                        .child("head").orElseThrow()
                        .child("hat").orElseThrow();
        ConvertedPart hatTip = potionHat.child("hat__rot_2").orElseThrow();
        assertEquals((float) Math.toRadians(-38.0), hatTip.pose().xRot(), 1e-4f);
        assertEquals((float) Math.toRadians(-42.0), hatTip.pose().zRot(), 1e-4f);
    }

    @Test
    void blackmarketMonocleAlignsWithMinXSteelEyeForBoxUvParity() {
        ResolvedSpec bmSpec = TraderBbModelLoader.loadSpecFromClasspathOrFallback("blackmarket");
        ConvertedPart root = TraderBbModelLoader.convertSpec(bmSpec.spec());
        ConvertedPart body = root.child("body").orElseThrow();
        ConvertedPart head = body.child("head").orElseThrow();
        ConvertedPart monocle = head.child("monocle").orElseThrow();
        // monocle pivot [2,26,-4] rel to head [0,22,0] -> (-2, -4, -4) matching MC minX (-X) steel eye (u+d)
        assertEquals(-2.0f, monocle.pose().x(), 1e-4f);
        assertEquals(-4.0f, monocle.pose().y(), 1e-4f);
        assertEquals(-4.0f, monocle.pose().z(), 1e-4f);
        ConvertedBox frame = monocle.boxes().get(0);
        // origin [1,25,-5] size [3,3,1] rel to [2,26,-4] -> boxX = -(1+3-2) = -2 -> world X [-4, -1]
        assertEquals(-2.0f, frame.x(), 1e-4f);
        assertEquals(-2.0f, frame.y(), 1e-4f);
        assertEquals(-1.0f, frame.z(), 1e-4f);
        // cape bone [-4,21,0] rel to body [0,10,0] -> +4 (+X left shoulder in MC)
        ConvertedPart cape = body.child("cape").orElseThrow();
        assertEquals(4.0f, cape.pose().x(), 1e-4f);
    }

    @Test
    void computePoseClampsHeadTrackingAndAppliesRightHandedEmotions() {
        PoseResult neutral = TraderBbModelLoader.computePose("NEUTRAL", 0.0f, 5.0f, -5.0f);
        assertEquals(0.35f, neutral.head().yRot(), 1e-4f);
        assertEquals(-0.35f, neutral.head().xRot(), 1e-4f);

        // THINKING: right arm lifts forward (-xRot) and inward toward chin (-zRot on -X arm)
        PoseResult thinking = TraderBbModelLoader.computePose("THINKING", 0.5f, 0.0f, 0.0f);
        assertTrue(thinking.head().zRot() < -0.10f);
        assertTrue(thinking.rightArm().xRot() < -0.50f);
        assertTrue(thinking.rightArm().zRot() < -0.10f);

        // HAPPY / DEAL: right_arm (-X) spreads outward (+zRot), left_arm (+X) spreads outward (-zRot)
        PoseResult deal = TraderBbModelLoader.computePose("DEAL", 0.4f, 0.0f, 0.0f);
        assertTrue(deal.rightArm().zRot() > 0.25f);
        assertTrue(deal.leftArm().zRot() < -0.25f);

        // ANNOYED: both arms fold inward across chest (-zRot on -X, +zRot on +X)
        PoseResult annoyed = TraderBbModelLoader.computePose("ANNOYED", 0.2f, 0.0f, 0.0f);
        assertTrue(annoyed.rightArm().zRot() < -0.10f);
        assertTrue(annoyed.leftArm().zRot() > 0.10f);
        assertTrue(Math.abs(annoyed.rightArm().yRot()) > 0.10f);
        assertTrue(Math.abs(annoyed.leftArm().yRot()) > 0.10f);
    }
}
