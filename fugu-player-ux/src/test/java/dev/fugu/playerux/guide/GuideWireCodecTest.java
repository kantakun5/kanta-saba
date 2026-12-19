package dev.fugu.playerux.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.guide.AdventureGuideSteps;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GuideWireCodecTest {

    private static int occurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while (true) {
            int found = text.indexOf(needle, index);
            if (found < 0) {
                return count;
            }
            count++;
            index = found + needle.length();
        }
    }

    @Test
    void frameHeaderMagicVersionAndLengthMatchBody() {
        byte[] frame = GuideWireCodec.encode(Set.of("ch1/menu"));
        ByteBuffer buffer = ByteBuffer.wrap(frame);
        assertEquals(0x46475331, buffer.getInt());
        assertEquals(1, buffer.get());
        int bodyLen = buffer.getInt();
        assertEquals(frame.length - GuideWireCodec.HEADER_BYTES, bodyLen);
        byte[] body = new byte[bodyLen];
        buffer.get(body);
        String json = new String(body, StandardCharsets.UTF_8);
        assertEquals(json, GuideWireCodec.buildJson(Set.of("ch1/menu")));
        assertEquals(GuideWireCodec.S2C_CHANNEL, "fugu:guide_s2c");
    }

    @Test
    void emptyProgressJsonShapeHasSevenChaptersAndNextStep() {
        String json = GuideWireCodec.buildJson(Set.of());
        assertTrue(json.startsWith("{\"completedSteps\":0,\"totalSteps\":21,"), json);
        assertTrue(json.contains("\"nextStepId\":\"ch1/menu\""), json);
        // 章は7件、各章に "goalDone" が1つずつ、ステップ "done" は21件（全面 false）。
        assertEquals(7, occurrences(json, "\"goalDone\":"));
        assertEquals(21, occurrences(json, "\"done\":"));
        assertEquals(21, occurrences(json, "\"done\":false"));
        assertTrue(json.contains("\"id\":\"ch1\""), json);
        assertTrue(json.contains("\"icon\":\"minecraft:compass\""), json);
        assertTrue(json.contains("\"id\":\"ch7/pet\""), json);
        assertTrue(json.contains("ふぐメニューを開く"), json); // 日本語はそのまま UTF-8
    }

    @Test
    void partialProgressCountsAndNextStep() {
        Set<String> done = Set.of("ch1/menu", "ch1/kasegi", "ch7/pet");
        String json = GuideWireCodec.buildJson(done);
        assertTrue(json.contains("\"completedSteps\":3"), json);
        assertTrue(json.contains("\"nextStepId\":\"ch1/combat_mode\""), json);
        assertEquals(3, occurrences(json, "\"done\":true"));
        // ch1 ゴールは未完了、ch7 も未完了（pet のみ達成）。
        assertTrue(json.contains("\"goalDone\":false"), json);
        assertTrue(json.contains("\"command\":\"/menu\""), json);
        assertTrue(json.contains("\"command\":\"/fight\"") == false, json);
    }

    @Test
    void fullProgressHasEmptyNextStepAndAllGoalsDone() {
        String json = GuideWireCodec.buildJson(Set.copyOf(AdventureGuideSteps.ALL_STEPS));
        assertTrue(json.contains("\"completedSteps\":21"), json);
        assertTrue(json.contains("\"nextStepId\":\"\""), json);
        assertEquals(7, occurrences(json, "\"goalDone\":true"));
        assertEquals(21, occurrences(json, "\"done\":true"));
    }

    @Test
    void encodedBodyStaysUnderLimitAndEscapesCorrectly() {
        byte[] frame = GuideWireCodec.encode(Set.copyOf(AdventureGuideSteps.ALL_STEPS));
        int bodyLen = ByteBuffer.wrap(frame).getInt(5);
        // フレーム全体 ≤ 16,384B（header 9B込み）、body ≤ 16,375B（Companion側上限と統一）。
        assertEquals(16_384, GuideWireCodec.MAX_FRAME_BYTES);
        assertEquals(16_375, GuideWireCodec.MAX_BODY_BYTES);
        assertEquals(
                GuideWireCodec.MAX_FRAME_BYTES - GuideWireCodec.HEADER_BYTES,
                GuideWireCodec.MAX_BODY_BYTES);
        assertTrue(bodyLen <= GuideWireCodec.MAX_BODY_BYTES, "body=" + bodyLen);
        assertTrue(frame.length <= GuideWireCodec.MAX_FRAME_BYTES, "frame=" + frame.length);

        assertEquals("\"plain\"", GuideWireCodec.jsonString("plain"));
        assertEquals("\"a\\\"b\"", GuideWireCodec.jsonString("a\"b"));
        assertEquals("\"a\\\\b\"", GuideWireCodec.jsonString("a\\b"));
        assertEquals("\"a\\nb\"", GuideWireCodec.jsonString("a\nb"));
        assertEquals(
                "\"a\\" + "u0001b\"", GuideWireCodec.jsonString("a" + (char) 1 + "b"));
        assertEquals("\"\"", GuideWireCodec.jsonString(null));
        // null 集合も空進捗として扱える（例外なし）。
        assertEquals(GuideWireCodec.buildJson(Set.of()), GuideWireCodec.buildJson(null));
    }
}
