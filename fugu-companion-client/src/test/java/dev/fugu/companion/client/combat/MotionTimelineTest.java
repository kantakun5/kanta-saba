package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.SoundEvent;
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
            assertEquals(4, f30.hitstopFrames());
            assertTrue(f30.camera().shake() > 0f);
        }
    }

    private static List<String> ids(List<SoundEvent> events) {
        return events.stream().map(SoundEvent::id).toList();
    }
}
