package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.SoundEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.TrailEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.MotionTimelineJson;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class MotionTimelineTest {
    @Test
    void parsesAndRoundTripsAllFourBundledMotions() throws Exception {
        for (String id : List.of("hunter_basic_1", "hunter_heavy", "hunter_rapid", "hunter_ult")) {
            try (InputStream in =
                    MotionTimelineTest.class.getResourceAsStream("/fugu-companion/motions/" + id + ".json")) {
                String raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                MotionTimeline parsed = MotionTimelineJson.parse(raw);
                assertEquals(1, parsed.schemaVersion());
                assertEquals(id, parsed.id());
                assertTrue(parsed.totalFrames() > 0);

                String serialized = MotionTimelineJson.toJson(parsed);
                MotionTimeline roundTripped = MotionTimelineJson.parse(serialized);
                assertEquals(parsed, roundTripped);
            }
        }
    }

    @Test
    void handlesJapaneseUtf8EscapesAndIgnoresUnknownKeys() {
        String json =
                """
                {
                  "schemaVersion": 1,
                  "id": "escape_test",
                  "name": "疾風\\\\\\\"改\\\"\\n二段",
                  "job": "hunter",
                  "fps": 60,
                  "totalFrames": 20,
                  "unknownRoot": { "nested": [1, 2, 3] },
                  "bones": {
                    "head": [
                      { "frame": 0, "pos": [0, 0, 0], "rot": [0, 0, 0], "ease": "linear", "extra": true },
                      { "frame": 10, "pos": [1, 2, 3], "rot": [10, 20, 30], "ease": "easeOutQuad" }
                    ]
                  },
                  "cutin": [
                    {
                      "id": "c1",
                      "startFrame": 2,
                      "endFrame": 12,
                      "title": "\\u767e\\u7363",
                      "subtitle": "OK",
                      "barRatio": 0.14,
                      "accentColor": "#FFB830",
                      "timeScale": 0.35,
                      "cameraMode": "hero_closeup",
                      "ignored": 99
                    }
                  ]
                }
                """;
        MotionTimeline clip = MotionTimelineJson.parse(json);
        assertEquals("疾風\\\"改\"\n二段", clip.name());
        assertEquals("百獣", clip.cutin().get(0).title());

        MotionTimeline reparsed = MotionTimelineJson.parse(MotionTimelineJson.toJson(clip));
        assertEquals(clip, reparsed);
    }

    @Test
    void validatesSchemaVersionIdAndTotalFrames() {
        assertThrows(IllegalArgumentException.class, () -> MotionTimelineJson.parse(""));
        assertThrows(
                IllegalArgumentException.class,
                () -> MotionTimelineJson.parse("{\"schemaVersion\":2,\"id\":\"ok\",\"totalFrames\":10}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> MotionTimelineJson.parse("{\"schemaVersion\":\"1\",\"id\":\"ok\",\"totalFrames\":10}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> MotionTimelineJson.parse("{\"schemaVersion\":1,\"id\":\"../bad\",\"totalFrames\":10}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> MotionTimelineJson.parse("{\"schemaVersion\":1,\"id\":\"ok\",\"totalFrames\":0}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> MotionTimelineJson.parse("{\"schemaVersion\":1,\"id\":\"ok\"}"));
    }

    @Test
    void rejectsMalformedSignedUnicodeEscapesAndClampsKeyFrames() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MotionTimelineJson.parse(
                                "{\"schemaVersion\":1,\"id\":\"u_plus\",\"name\":\"\\u+001\",\"totalFrames\":10}"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MotionTimelineJson.parse(
                                "{\"schemaVersion\":1,\"id\":\"u_minus\",\"name\":\"\\u-001\",\"totalFrames\":10}"));

        MotionTimeline clamped =
                MotionTimelineJson.parse(
                        "{\"schemaVersion\":1,\"id\":\"kf_clamp\",\"totalFrames\":20,\"keyFrames\":[-5,-1,0,8,20,999]}");
        assertEquals(List.of(0, 8, 20), clamped.keyFrames());
    }

    @Test
    void evaluatesEasingsSpansCameraAndSoundsBetween() throws Exception {
        MotionTimeline custom = new MotionTimeline(
                1,
                "ease_clip",
                "Easing",
                "hunter",
                60,
                30,
                "CROSSBOW",
                List.of(0, 10),
                Map.of(
                        "rightArm",
                        List.of(
                                new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(0, 0, 0), Easing.EASE_IN_QUAD),
                                new BoneKeyframe(10, new Vec3f(10, 0, 0), new Vec3f(100, 0, 0), Easing.STEP),
                                new BoneKeyframe(20, new Vec3f(20, 0, 0), new Vec3f(200, 0, 0), Easing.LINEAR))),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(
                        new SoundEvent("s0", 0, "a", 1f, 1f),
                        new SoundEvent("s7", 7, "b", 1f, 1f),
                        new SoundEvent("s11", 11, "c", 1f, 1f)));

        // Before first keyframe clamps to first
        BonePose before = MotionTimelineEvaluator.evaluate(custom, -5).bone("rightArm");
        assertEquals(0f, before.pos().x(), 1e-5f);

        // Midpoint of [0,10] with easeInQuad: u=0.5 -> e=0.25
        BonePose mid = MotionTimelineEvaluator.evaluate(custom, 5).bone("rightArm");
        assertEquals(2.5f, mid.pos().x(), 1e-4f);
        assertEquals(25.0f, mid.rot().x(), 1e-4f);

        // Midpoint of [10,20] with step: holds keyframe 10 until frame 20
        BonePose stepped = MotionTimelineEvaluator.evaluate(custom, 15).bone("rightArm");
        assertEquals(10.0f, stepped.pos().x(), 1e-4f);
        assertEquals(20.0f, MotionTimelineEvaluator.evaluate(custom, 25).bone("rightArm").pos().x(), 1e-4f);

        // Sounds between in half-open (prev, cur]
        assertEquals(List.of("s0"), ids(MotionTimelineEvaluator.soundsBetween(custom, -1.0, 0.0)));
        assertEquals(List.of("s7"), ids(MotionTimelineEvaluator.soundsBetween(custom, 0.0, 7.0)));
        assertEquals(List.of("s11"), ids(MotionTimelineEvaluator.soundsBetween(custom, 7.0, 11.0)));
        assertTrue(MotionTimelineEvaluator.soundsBetween(custom, 11.0, 11.0).isEmpty());
        assertTrue(MotionTimelineEvaluator.soundsBetween(custom, 10.0, 5.0).isEmpty());

        // Evaluate bundled hunter_ult at frame 14 (cutin active + camera zoom + hitboxes inactive)
        try (InputStream in =
                MotionTimelineTest.class.getResourceAsStream("/fugu-companion/motions/hunter_ult.json")) {
            MotionTimeline ult = MotionTimelineJson.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            EvaluatedFrame f14 = MotionTimelineEvaluator.evaluate(ult, 14.0);
            assertTrue(f14.hasCameraEffect());
            assertTrue(f14.camera().fovDelta() < 0f);
            assertTrue(f14.primaryCutin().isPresent());
            assertEquals(0.35f, f14.timeScale(), 1e-5f);
            assertEquals(0, f14.hitstopFrames());

            EvaluatedFrame f30 = MotionTimelineEvaluator.evaluate(ult, 30.0);
            assertFalse(f30.activeHitboxes().isEmpty());
            assertEquals(6, f30.hitstopFrames());
            assertTrue(f30.camera().shake() > 0f);
            EvaluatedFrame f50 = MotionTimelineEvaluator.evaluate(ult, 50.0);
            assertEquals(10, f50.hitstopFrames());
        }
    }

    @Test
    void evaluatesNewV2EasingsAndSnakeCaseParsing() {
        assertEquals(17, Easing.values().length);

        for (Easing e : List.of(
                Easing.EASE_IN_EXPO,
                Easing.EASE_OUT_EXPO,
                Easing.EASE_OUT_BACK,
                Easing.EASE_IN_OUT_BACK)) {
            assertEquals(0.0, e.apply(0.0), 1e-6);
            assertEquals(0.0, e.apply(-0.5), 1e-6);
            assertEquals(0.0, e.apply(Double.NaN), 1e-6);
            assertEquals(1.0, e.apply(1.0), 1e-6);
            assertEquals(1.0, e.apply(1.5), 1e-6);
        }

        assertEquals(Math.pow(2.0, -5.0), Easing.EASE_IN_EXPO.apply(0.5), 1e-6);
        assertEquals(1.0 - Math.pow(2.0, -5.0), Easing.EASE_OUT_EXPO.apply(0.5), 1e-6);
        double outBackMid = Easing.EASE_OUT_BACK.apply(0.5);
        assertTrue(outBackMid > 1.0, "easeOutBack should overshoot past 1.0 at midpoint");
        assertEquals(1.0 + 2.70158 * (-0.125) + 1.70158 * 0.25, outBackMid, 1e-6);

        assertEquals(0.5, Easing.EASE_IN_OUT_BACK.apply(0.5), 1e-6);
        assertTrue(Easing.EASE_IN_OUT_BACK.apply(0.25) < 0.0, "easeInOutBack should undershoot < 0");
        assertTrue(Easing.EASE_IN_OUT_BACK.apply(0.75) > 1.0, "easeInOutBack should overshoot > 1");

        assertEquals(Easing.EASE_IN_EXPO, Easing.fromString("easeInExpo"));
        assertEquals(Easing.EASE_IN_EXPO, Easing.fromString("ease_in_expo"));
        assertEquals(Easing.EASE_OUT_EXPO, Easing.fromString("easeOutExpo"));
        assertEquals(Easing.EASE_OUT_EXPO, Easing.fromString("ease_out_expo"));
        assertEquals(Easing.EASE_OUT_BACK, Easing.fromString("easeOutBack"));
        assertEquals(Easing.EASE_OUT_BACK, Easing.fromString("ease_out_back"));
        assertEquals(Easing.EASE_IN_OUT_BACK, Easing.fromString("easeInOutBack"));
        assertEquals(Easing.EASE_IN_OUT_BACK, Easing.fromString("ease_in_out_back"));

        MotionTimeline clip = new MotionTimeline(
                1,
                "v2_easings",
                "V2 Easings",
                "hunter",
                60,
                40,
                "DIAMOND_SWORD",
                List.of(0, 10, 20, 30, 40),
                Map.of(
                        "rightArm",
                        List.of(
                                new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.EASE_IN_EXPO),
                                new BoneKeyframe(10, new Vec3f(1, 0, 0), Vec3f.ZERO, Easing.EASE_OUT_EXPO),
                                new BoneKeyframe(20, new Vec3f(2, 0, 0), Vec3f.ZERO, Easing.EASE_OUT_BACK),
                                new BoneKeyframe(30, new Vec3f(3, 0, 0), Vec3f.ZERO, Easing.EASE_IN_OUT_BACK),
                                new BoneKeyframe(40, new Vec3f(4, 0, 0), Vec3f.ZERO, Easing.LINEAR))),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        MotionTimeline roundTripped = MotionTimelineJson.parse(MotionTimelineJson.toJson(clip));
        assertEquals(clip, roundTripped);
    }

    @Test
    void parsesClampsAndRoundTripsTrailEventV2Fields() {
        TrailEvent legacy = new TrailEvent("t_legacy", 2, 10, 0.4f, "#38BDF8", "#E0F7FF", 8, "weapon", 120f);
        assertTrue(Float.isNaN(legacy.tiltDeg()));
        assertEquals(0f, legacy.rollDeg(), 1e-6f);
        assertEquals("crescent", legacy.style());
        assertEquals(1.0f, legacy.radiusScale(), 1e-6f);

        TrailEvent clamped = new TrailEvent(
                "t_clamp", 0, 10, 0.4f, "#38BDF8", "#E0F7FF", 8, "leftArm", 140f,
                135f, -240f, "  RIBBON  ", 5.0f);
        assertEquals(90f, clamped.tiltDeg(), 1e-6f);
        assertEquals(-180f, clamped.rollDeg(), 1e-6f);
        assertEquals("ribbon", clamped.style());
        assertEquals(2.2f, clamped.radiusScale(), 1e-6f);

        TrailEvent fallbackStyle = new TrailEvent(
                "t_fb", 0, 10, 0.4f, "#38BDF8", "#E0F7FF", 8, "body", 90f,
                -120f, Float.NaN, "unknown_style", 0.1f);
        assertEquals(-90f, fallbackStyle.tiltDeg(), 1e-6f);
        assertEquals(0f, fallbackStyle.rollDeg(), 1e-6f);
        assertEquals("crescent", fallbackStyle.style());
        assertEquals(0.5f, fallbackStyle.radiusScale(), 1e-6f);

        MotionTimeline withDefaultsOnly = new MotionTimeline(
                1, "trail_default", "Default", "hunter", 60, 20, "SWORD",
                List.of(0), Map.of(), List.of(legacy),
                List.of(), List.of(), List.of(), List.of(), List.of());
        String defaultJson = MotionTimelineJson.toJson(withDefaultsOnly);
        assertFalse(defaultJson.contains("\"tiltDeg\""));
        assertFalse(defaultJson.contains("\"rollDeg\""));
        assertFalse(defaultJson.contains("\"style\""));
        assertFalse(defaultJson.contains("\"radiusScale\""));
        assertEquals(withDefaultsOnly, MotionTimelineJson.parse(defaultJson));

        TrailEvent explicitZeroTilt = new TrailEvent(
                "t_zero_tilt", 1, 12, 0.5f, "#06B6D4", "#67E8F9", 10, "weapon", 160f,
                0f, 15f, "ring", 1.6f);
        TrailEvent thrust = new TrailEvent(
                "t_thrust", 3, 14, 0.35f, "#FF6B6B", "#FFF3B0", 8, "body", 0f,
                45f, -20f, "thrust", 1.4f);
        MotionTimeline withV2 = new MotionTimeline(
                1, "trail_v2", "V2", "hunter", 60, 20, "SWORD",
                List.of(0), Map.of(), List.of(explicitZeroTilt, thrust, clamped),
                List.of(), List.of(), List.of(), List.of(), List.of());
        String v2Json = MotionTimelineJson.toJson(withV2);
        assertTrue(v2Json.contains("\"tiltDeg\": 0"));
        assertTrue(v2Json.contains("\"style\": \"ring\""));
        assertTrue(v2Json.contains("\"style\": \"thrust\""));
        assertTrue(v2Json.contains("\"style\": \"ribbon\""));
        assertEquals(withV2, MotionTimelineJson.parse(v2Json));
    }

    @Test
    void detectsClipHasLeftWeaponAcrossZeroStartAndEndFrames() {
        MotionTimeline guardLike = new MotionTimeline(
                1,
                "warrior_guard_test",
                "Guard",
                "warrior",
                60,
                20,
                "NETHERITE_AXE",
                List.of(0, 10, 20),
                Map.of(
                        "leftWeapon",
                        List.of(
                                new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR),
                                new BoneKeyframe(10, new Vec3f(0.1f, 0.2f, 0.0f), new Vec3f(0f, -45f, 0f), Easing.EASE_OUT_QUAD),
                                new BoneKeyframe(20, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        assertTrue(guardLike.hasAnyLeftWeapon());
        assertTrue(MotionTimelineEvaluator.evaluate(guardLike, 0.0).clipHasLeftWeapon());
        assertTrue(MotionTimelineEvaluator.evaluate(guardLike, 10.0).clipHasLeftWeapon());
        assertTrue(MotionTimelineEvaluator.evaluate(guardLike, 20.0).clipHasLeftWeapon());

        MotionTimeline rootSpaceLeft = new MotionTimeline(
                1,
                "mage_float_test",
                "Float",
                "mage",
                60,
                10,
                "BLAZE_ROD",
                List.of(0),
                Map.of(
                        "leftWeapon",
                        List.of(
                                new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR, Vec3f.ONE, MotionTimeline.SPACE_ROOT))),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        assertTrue(rootSpaceLeft.hasAnyLeftWeapon());
        assertTrue(MotionTimelineEvaluator.evaluate(rootSpaceLeft, 0.0).clipHasLeftWeapon());

        MotionTimeline emptyLeft = new MotionTimeline(
                1,
                "warrior_slash_test",
                "Slash",
                "warrior",
                60,
                10,
                "NETHERITE_AXE",
                List.of(0),
                Map.of("leftWeapon", List.of(new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        assertFalse(emptyLeft.hasAnyLeftWeapon());
        assertFalse(MotionTimelineEvaluator.evaluate(emptyLeft, 0.0).clipHasLeftWeapon());
    }

    private static List<String> ids(List<SoundEvent> events) {
        return events.stream().map(SoundEvent::id).toList();
    }
}
