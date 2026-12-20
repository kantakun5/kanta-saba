package dev.fugu.companion.client.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Contract tests for {@code fugu:guide_s2c} ({@code FGS1} v1): frame shape, strict JSON schema
 * (all keys required, unknown/duplicate keys rejected) and the model consistency rules shared
 * with the server encoder (lane A).
 */
class GuideProtocolCodecTest {

    // ------------------------------------------------------------------ fixtures

    private static GuideStep step(String chapterId, String name, boolean done) {
        return new GuideStep(
                chapterId + "/" + name,
                "手順:" + name,
                "ヒント:" + name + " を実行してください",
                "/" + name,
                done);
    }

    private static GuideChapter chapter(String chapterId, boolean... dones) {
        String[] names = {"alpha", "beta", "gamma"};
        List<GuideStep> steps = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            steps.add(step(chapterId, names[i], dones.length > i && dones[i]));
        }
        boolean goalDone = dones.length == 3 && dones[0] && dones[1] && dones[2];
        return new GuideChapter(
                chapterId,
                "第" + chapterId.substring(2) + "章タイトル",
                "副題-" + chapterId,
                "minecraft:compass",
                goalDone,
                steps);
    }

    /** Valid snapshot: ch1 fully done, ch2 first step done (4/21), next = ch2/beta. */
    private static GuideSnapshot sampleSnapshot() {
        List<GuideChapter> chapters = new ArrayList<>();
        chapters.add(chapter("ch1", true, true, true));
        chapters.add(chapter("ch2", true, false, false));
        for (int i = 3; i <= 7; i++) {
            chapters.add(chapter("ch" + i, false, false, false));
        }
        return new GuideSnapshot(4, 21, "ch2/beta", chapters);
    }

    private static byte[] frame(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[9 + body.length];
        out[0] = 0x46; // F
        out[1] = 0x47; // G
        out[2] = 0x53; // S
        out[3] = 0x31; // 1
        out[4] = 1;
        out[5] = (byte) (body.length >>> 24);
        out[6] = (byte) (body.length >>> 16);
        out[7] = (byte) (body.length >>> 8);
        out[8] = (byte) body.length;
        System.arraycopy(body, 0, out, 9, body.length);
        return out;
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String stepJson(String chapterId, String name, boolean done) {
        return "{\"id\":\"" + chapterId + "/" + name + "\",\"title\":\"手順:" + name
                + "\",\"hint\":\"ヒント:" + name + " を実行してください\",\"command\":\"/" + name
                + "\",\"done\":" + done + "}";
    }

    private static String chapterJson(String chapterId, String... stepNamesAndDone) {
        StringBuilder steps = new StringBuilder();
        for (int i = 0; i < stepNamesAndDone.length; i++) {
            if (i > 0) {
                steps.append(',');
            }
            String[] parts = stepNamesAndDone[i].split(":");
            steps.append(stepJson(chapterId, parts[0], Boolean.parseBoolean(parts[1])));
        }
        boolean goalDone = stepNamesAndDone.length == 3
                && stepNamesAndDone[0].endsWith(":true")
                && stepNamesAndDone[1].endsWith(":true")
                && stepNamesAndDone[2].endsWith(":true");
        return "{\"id\":\"" + chapterId + "\",\"title\":\"第" + chapterId.substring(2)
                + "章タイトル\",\"subtitle\":\"副題-" + chapterId
                + "\",\"icon\":\"minecraft:compass\",\"goalDone\":" + goalDone
                + ",\"steps\":[" + steps + "]}";
    }

    private static String defaultChapterJson(String chapterId) {
        return chapterJson(chapterId, "alpha:false", "beta:false", "gamma:false");
    }

    /**
     * Real-catalog snapshot JSON (B-287 patrol Fix-2): the exact content the server-side
     * {@code GuideWireCodec.buildJson(Set.of())} produces from
     * {@code fugu-player-ux} {@code GuideCatalog} when no step is done (7 chapters x 3 steps,
     * real titles/hints/commands/chapter icons, {@code completedSteps=0},
     * {@code nextStepId="ch1/menu"}). Transcribed from {@code GuideCatalog} without adding a
     * server-module dependency to this client test.
     */
    private static final String REAL_CATALOG_EMPTY_JSON =
            "{\"completedSteps\":0,\"totalSteps\":21,\"nextStepId\":\"ch1/menu\",\"chapters\":["
                    + "{\"id\":\"ch1\",\"title\":\"はじめの一歩\",\"subtitle\":\"基本操作・メニュー\",\"icon\":\"minecraft:compass\",\"goalDone\":false,\"steps\":[{\"id\":\"ch1/menu\",\"title\":\"ふぐメニューを開く\",\"hint\":\"Hキー または /menu\",\"command\":\"/menu\",\"done\":false},{\"id\":\"ch1/kasegi\",\"title\":\"総合ガイドを開く\",\"hint\":\"/kasegi\",\"command\":\"/kasegi\",\"done\":false},{\"id\":\"ch1/combat_mode\",\"title\":\"戦闘モードを切り替える\",\"hint\":\"Gキー または /combat mode toggle\",\"command\":\"/combat mode toggle\",\"done\":false}]},"
                    + "{\"id\":\"ch2\",\"title\":\"暮らしと稼ぎ\",\"subtitle\":\"報酬・デイリー・実績\",\"icon\":\"minecraft:emerald\",\"goalDone\":false,\"steps\":[{\"id\":\"ch2/login\",\"title\":\"ログイン報酬を確認する\",\"hint\":\"/loginreward\",\"command\":\"/loginreward\",\"done\":false},{\"id\":\"ch2/daily\",\"title\":\"デイリーお題を確認する\",\"hint\":\"/daily\",\"command\":\"/daily\",\"done\":false},{\"id\":\"ch2/achievements\",\"title\":\"実績報酬を確認する\",\"hint\":\"/achievements（新ガイド実績の報酬もここで確認）\",\"command\":\"/achievements\",\"done\":false}]},"
                    + "{\"id\":\"ch3\",\"title\":\"生活職\",\"subtitle\":\"料理・釣り・仕事\",\"icon\":\"minecraft:wheat\",\"goalDone\":false,\"steps\":[{\"id\":\"ch3/cook\",\"title\":\"料理を1品作る\",\"hint\":\"/cook（例: ふぐ刺し。魚＋だし昆布・まな板）\",\"command\":\"/cook\",\"done\":false},{\"id\":\"ch3/fish\",\"title\":\"魚を1匹釣り上げる\",\"hint\":\"/fish／釣り竿で水辺へ\",\"command\":\"/fish\",\"done\":false},{\"id\":\"ch3/life\",\"title\":\"生活職の仕事を1回完了する\",\"hint\":\"/life（採掘・伐採・農林・畜産など）\",\"command\":\"/life\",\"done\":false}]},"
                    + "{\"id\":\"ch4\",\"title\":\"戦闘と冒険\",\"subtitle\":\"戦闘・ハント・レイド\",\"icon\":\"minecraft:diamond_sword\",\"goalDone\":false,\"steps\":[{\"id\":\"ch4/combat_skill\",\"title\":\"戦闘スキルを1回発動する\",\"hint\":\"/class で職業選択 → /fuguskill 1 など\",\"command\":\"/fuguskill 1\",\"done\":false},{\"id\":\"ch4/hunt_hit\",\"title\":\"協力ハントのボスにダメージを与える\",\"hint\":\"/hunt join → /hunt start（1人から開始可）\",\"command\":\"/hunt\",\"done\":false},{\"id\":\"ch4/raid_enter\",\"title\":\"レイドに入場する\",\"hint\":\"/raid start（Tier1 900コイン・ソロ可）\",\"command\":\"/raid start\",\"done\":false}]},"
                    + "{\"id\":\"ch5\",\"title\":\"お金と取引\",\"subtitle\":\"お店・オークション・株\",\"icon\":\"minecraft:gold_ingot\",\"goalDone\":false,\"steps\":[{\"id\":\"ch5/shop\",\"title\":\"お店で売買を成立させる\",\"hint\":\"初期スポーン街で商人解放 → /shop\",\"command\":\"/shop\",\"done\":false},{\"id\":\"ch5/auction\",\"title\":\"オークションに出品する\",\"hint\":\"/auction（1コイン〜・同時5件まで）\",\"command\":\"/auction\",\"done\":false},{\"id\":\"ch5/market\",\"title\":\"株を1回売買する\",\"hint\":\"/kabu（1コイン〜・手数料0.5%）\",\"command\":\"/kabu\",\"done\":false}]},"
                    + "{\"id\":\"ch6\",\"title\":\"遊びと社交\",\"subtitle\":\"ガチャ・ラウンジ・音楽\",\"icon\":\"minecraft:firework_rocket\",\"goalDone\":false,\"steps\":[{\"id\":\"ch6/gacha\",\"title\":\"ガチャを1回引く\",\"hint\":\"/gacha（1回100コイン or チケット）\",\"command\":\"/gacha\",\"done\":false},{\"id\":\"ch6/lounge\",\"title\":\"コイントスを1回プレイする\",\"hint\":\"/cointoss solo（無料・1人で可）\",\"command\":\"/cointoss solo\",\"done\":false},{\"id\":\"ch6/jukebox\",\"title\":\"ジュークボックス画面を開く\",\"hint\":\"/jb ui\",\"command\":\"/jb ui\",\"done\":false}]},"
                    + "{\"id\":\"ch7\",\"title\":\"拡張・やり込み\",\"subtitle\":\"討伐・鍛冶・ペット\",\"icon\":\"minecraft:nether_star\",\"goalDone\":false,\"steps\":[{\"id\":\"ch7/hunt_defeat\",\"title\":\"協力ハントのボスを討伐する\",\"hint\":\"/hunt（みんなで協力）\",\"command\":\"/hunt\",\"done\":false},{\"id\":\"ch7/forge\",\"title\":\"エンチャント鍛造を1回成功させる\",\"hint\":\"金床を Shift+右クリック／/forge open（ベース＋エンチャント素材＋コイン/XP）\",\"command\":\"/forge open\",\"done\":false},{\"id\":\"ch7/pet\",\"title\":\"ペットをなでる／おやつをあげる\",\"hint\":\"/pet（契約はアレイ/ウーパールーパー/熱帯魚に Shift+右クリック）\",\"command\":\"/pet\",\"done\":false}]}"
                    + "]}";

    /** Valid raw JSON matching {@link #sampleSnapshot()} (4 done, next ch2/beta). */
    private static String sampleJson() {
        StringBuilder chapters = new StringBuilder();
        chapters.append(chapterJson("ch1", "alpha:true", "beta:true", "gamma:true"));
        chapters.append(',').append(chapterJson("ch2", "alpha:true", "beta:false", "gamma:false"));
        for (int i = 3; i <= 7; i++) {
            chapters.append(',').append(defaultChapterJson("ch" + i));
        }
        return "{\"completedSteps\":4,\"totalSteps\":21,\"nextStepId\":\"ch2/beta\",\"chapters\":["
                + chapters + "]}";
    }

    // ------------------------------------------------------------------ round trip

    @Test
    void roundTripPreservesJapaneseAndProgress() {
        GuideSnapshot snapshot = sampleSnapshot();
        byte[] encoded = GuideProtocolCodec.encodeSnapshot(snapshot);

        // Frame: magic FGS1, version 1, big-endian body length covering the rest.
        assertEquals(0x46, encoded[0] & 0xFF);
        assertEquals(0x47, encoded[1] & 0xFF);
        assertEquals(0x53, encoded[2] & 0xFF);
        assertEquals(0x31, encoded[3] & 0xFF);
        assertEquals(1, encoded[4] & 0xFF);
        int bodyLen = ((encoded[5] & 0xFF) << 24) | ((encoded[6] & 0xFF) << 16)
                | ((encoded[7] & 0xFF) << 8) | (encoded[8] & 0xFF);
        assertEquals(encoded.length - 9, bodyLen);
        assertTrue(encoded.length <= GuideProtocolCodec.MAX_FRAME_BYTES);

        Optional<GuideSnapshot> decoded = GuideProtocolCodec.decodeSnapshot(encoded);
        assertTrue(decoded.isPresent());
        assertEquals(snapshot, decoded.get());
        assertEquals("手順:alpha", decoded.get().chapters().get(0).steps().get(0).title());
        assertEquals("ch2/beta", decoded.get().nextStepId());
        assertEquals("beta", decoded.get().nextStep().orElseThrow().id().substring(4));
        assertFalse(decoded.get().isComplete());
    }

    @Test
    void decodeAcceptsHandWrittenSpecJson() {
        Optional<GuideSnapshot> decoded = GuideProtocolCodec.decodeSnapshot(frame(sampleJson()));
        assertTrue(decoded.isPresent());
        assertEquals(sampleSnapshot(), decoded.get());
    }

    @Test
    void realCatalogSnapshotDecodes() {
        byte[] framed = frame(REAL_CATALOG_EMPTY_JSON);
        assertTrue(framed.length <= GuideProtocolCodec.MAX_FRAME_BYTES, "real catalog frame size");
        GuideSnapshot decoded = GuideProtocolCodec.decodeSnapshot(framed).orElseThrow();
        assertEquals(0, decoded.completedSteps());
        assertEquals(21, decoded.totalSteps());
        assertEquals("ch1/menu", decoded.nextStepId());
        assertFalse(decoded.isComplete());
        assertEquals(7, decoded.chapters().size());
        for (GuideChapter chapter : decoded.chapters()) {
            assertEquals(3, chapter.steps().size(), chapter.id());
            assertFalse(chapter.goalDone(), chapter.id());
            for (GuideStep step : chapter.steps()) {
                assertFalse(step.done(), step.id());
            }
        }
        assertEquals(
                List.of("はじめの一歩", "暮らしと稼ぎ", "生活職", "戦闘と冒険", "お金と取引", "遊びと社交", "拡張・やり込み"),
                decoded.chapters().stream().map(GuideChapter::title).toList());
        assertEquals(
                List.of("基本操作・メニュー", "報酬・デイリー・実績", "料理・釣り・仕事", "戦闘・ハント・レイド",
                        "お店・オークション・株", "ガチャ・ラウンジ・音楽", "討伐・鍛冶・ペット"),
                decoded.chapters().stream().map(GuideChapter::subtitle).toList());
        assertEquals(
                List.of("minecraft:compass", "minecraft:emerald", "minecraft:wheat", "minecraft:diamond_sword",
                        "minecraft:gold_ingot", "minecraft:firework_rocket", "minecraft:nether_star"),
                decoded.chapters().stream().map(GuideChapter::icon).toList());
        assertEquals(
                List.of("ch1/menu", "ch1/kasegi", "ch1/combat_mode", "ch2/login", "ch2/daily",
                        "ch2/achievements", "ch3/cook", "ch3/fish", "ch3/life", "ch4/combat_skill",
                        "ch4/hunt_hit", "ch4/raid_enter", "ch5/shop", "ch5/auction", "ch5/market",
                        "ch6/gacha", "ch6/lounge", "ch6/jukebox", "ch7/hunt_defeat", "ch7/forge", "ch7/pet"),
                decoded.chapters().stream()
                        .flatMap(chapter -> chapter.steps().stream())
                        .map(GuideStep::id)
                        .toList());
        // Spot-check the longest / most punctuation-sensitive catalog strings verbatim.
        assertEquals("/achievements（新ガイド実績の報酬もここで確認）",
                decoded.chapters().get(1).steps().get(2).hint());
        assertEquals("/cook（例: ふぐ刺し。魚＋だし昆布・まな板）",
                decoded.chapters().get(2).steps().get(0).hint());
        assertEquals("/hunt join → /hunt start（1人から開始可）",
                decoded.chapters().get(3).steps().get(1).hint());
        assertEquals("金床を Shift+右クリック／/forge open（ベース＋エンチャント素材＋コイン/XP）",
                decoded.chapters().get(6).steps().get(1).hint());
        assertEquals("/forge open", decoded.chapters().get(6).steps().get(1).command());
        assertEquals("ペットをなでる／おやつをあげる", decoded.chapters().get(6).steps().get(2).title());
        assertEquals("/pet（契約はアレイ/ウーパールーパー/熱帯魚に Shift+右クリック）",
                decoded.chapters().get(6).steps().get(2).hint());
        // Re-encoding reproduces the exact compact server-shaped JSON body.
        byte[] reencoded = GuideProtocolCodec.encodeSnapshot(decoded);
        String body = new String(
                reencoded, GuideProtocolCodec.HEADER_BYTES,
                reencoded.length - GuideProtocolCodec.HEADER_BYTES, StandardCharsets.UTF_8);
        assertEquals(REAL_CATALOG_EMPTY_JSON, body);
    }

    @Test
    void completeSnapshotHasEmptyNextStepId() {
        List<GuideChapter> chapters = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            chapters.add(chapter("ch" + i, true, true, true));
        }
        GuideSnapshot snapshot = new GuideSnapshot(21, 21, "", chapters);
        assertTrue(snapshot.isComplete());
        assertTrue(snapshot.nextStep().isEmpty());
        assertEquals(snapshot, GuideProtocolCodec.decodeSnapshot(
                GuideProtocolCodec.encodeSnapshot(snapshot)).orElseThrow());
    }

    @Test
    void displayOnlyCommandTextIsAccepted() {
        GuideStep step = new GuideStep("ch1/pet", "ペットをなでる", "ペットに近づいて右クリック", "ペットをなでる", false);
        assertEquals("ペットをなでる", step.command());
    }

    // ------------------------------------------------------------------ frame rejection

    @Test
    void rejectsBadMagicVersionAndLength() {
        byte[] good = frame(sampleJson());

        byte[] badMagic = good.clone();
        badMagic[3] = 0x32;
        assertTrue(GuideProtocolCodec.decodeSnapshot(badMagic).isEmpty(), "magic mismatch");

        byte[] badVersion = good.clone();
        badVersion[4] = 2;
        assertTrue(GuideProtocolCodec.decodeSnapshot(badVersion).isEmpty(), "version mismatch");

        byte[] shortBodyLen = good.clone();
        shortBodyLen[8] = (byte) (shortBodyLen[8] - 1);
        assertTrue(GuideProtocolCodec.decodeSnapshot(shortBodyLen).isEmpty(), "bodyLen shorter");

        byte[] longBodyLen = good.clone();
        longBodyLen[8] = (byte) (longBodyLen[8] + 1);
        assertTrue(GuideProtocolCodec.decodeSnapshot(longBodyLen).isEmpty(), "bodyLen longer");

        assertTrue(GuideProtocolCodec.decodeSnapshot(null).isEmpty(), "null");
        assertTrue(GuideProtocolCodec.decodeSnapshot(new byte[0]).isEmpty(), "empty");
        assertTrue(GuideProtocolCodec.decodeSnapshot(new byte[9]).isEmpty(), "header only");
    }

    @Test
    void rejectsTruncatedAndOversizeFrames() {
        byte[] good = frame(sampleJson());
        byte[] truncated = new byte[good.length - 3];
        System.arraycopy(good, 0, truncated, 0, truncated.length);
        assertTrue(GuideProtocolCodec.decodeSnapshot(truncated).isEmpty(), "truncated");

        byte[] oversize = new byte[GuideProtocolCodec.MAX_FRAME_BYTES + 1];
        System.arraycopy(good, 0, oversize, 0, good.length);
        assertTrue(GuideProtocolCodec.decodeSnapshot(oversize).isEmpty(), "oversize");

        // Malformed UTF-8 inside an otherwise well-framed body.
        byte[] badUtf8 = frame(sampleJson());
        badUtf8[badUtf8.length - 2] = (byte) 0xFF;
        badUtf8[badUtf8.length - 1] = (byte) 0xFE;
        assertTrue(GuideProtocolCodec.decodeSnapshot(badUtf8).isEmpty(), "malformed UTF-8");
    }

    @Test
    void frameExactly16384BytesAcceptedAnd16385Rejected() {
        // Whole-frame cap (server Fix-1 alignment): frame <= 16,384B, body <= 16,375B.
        assertEquals(16384, GuideProtocolCodec.MAX_FRAME_BYTES);
        assertEquals(9, GuideProtocolCodec.HEADER_BYTES);
        assertEquals(16375, GuideProtocolCodec.MAX_BODY_BYTES);
        assertEquals(
                GuideProtocolCodec.MAX_FRAME_BYTES,
                GuideProtocolCodec.MAX_BODY_BYTES + GuideProtocolCodec.HEADER_BYTES);

        String valid = sampleJson();
        int validBodyBytes = valid.getBytes(StandardCharsets.UTF_8).length;
        int padAtMax = GuideProtocolCodec.MAX_BODY_BYTES - validBodyBytes;
        assertTrue(padAtMax > 0, "sample JSON must leave room for boundary padding");

        // Trailing JSON whitespace pads the body to exactly the cap: frame == 16,384B.
        byte[] atMax = frame(valid + " ".repeat(padAtMax));
        assertEquals(GuideProtocolCodec.MAX_FRAME_BYTES, atMax.length);
        Optional<GuideSnapshot> decoded = GuideProtocolCodec.decodeSnapshot(atMax);
        assertTrue(decoded.isPresent(), "frame of exactly 16384 bytes must be accepted");
        assertEquals(sampleSnapshot(), decoded.get());

        // One byte more (bodyLen field still matches the actual body): frame == 16,385B.
        byte[] overMax = frame(valid + " ".repeat(padAtMax + 1));
        assertEquals(GuideProtocolCodec.MAX_FRAME_BYTES + 1, overMax.length);
        assertTrue(
                GuideProtocolCodec.decodeSnapshot(overMax).isEmpty(),
                "frame of 16385 bytes must be rejected");
    }

    // ------------------------------------------------------------------ JSON schema rejection

    @Test
    void rejectsUnknownMissingAndDuplicateKeys() {
        String unknownTop = sampleJson().replace("\"chapters\":[", "\"extra\":1,\"chapters\":[");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(unknownTop)).isEmpty(), "unknown top key");

        String missingTop = sampleJson().replace("\"nextStepId\":\"ch2/beta\",", "");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(missingTop)).isEmpty(), "missing nextStepId");

        String duplicateKey = sampleJson().replace(
                "\"completedSteps\":4", "\"completedSteps\":4,\"completedSteps\":4");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(duplicateKey)).isEmpty(), "duplicate key");

        String unknownStepKey = sampleJson().replace("\"done\":true}", "\"done\":true,\"x\":1}");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(unknownStepKey)).isEmpty(), "unknown step key");

        String missingChapterKey = sampleJson().replace("\"icon\":\"minecraft:compass\",", "");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(missingChapterKey)).isEmpty(), "missing icon");

        String trailing = sampleJson() + " garbage";
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(trailing)).isEmpty(), "trailing bytes");

        String floatNumber = sampleJson().replace("\"completedSteps\":4", "\"completedSteps\":4.0");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(floatNumber)).isEmpty(), "float number");

        String wrongType = sampleJson().replace("\"completedSteps\":4", "\"completedSteps\":\"4\"");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(wrongType)).isEmpty(), "string where int expected");
    }

    @Test
    void rejectsWrongChapterAndStepCounts() {
        // Only 6 chapters.
        StringBuilder six = new StringBuilder("{\"completedSteps\":4,\"totalSteps\":21,"
                + "\"nextStepId\":\"ch2/beta\",\"chapters\":[");
        six.append(chapterJson("ch1", "alpha:true", "beta:true", "gamma:true"));
        six.append(',').append(chapterJson("ch2", "alpha:true", "beta:false", "gamma:false"));
        for (int i = 3; i <= 6; i++) {
            six.append(',').append(defaultChapterJson("ch" + i));
        }
        six.append("]}");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(six.toString())).isEmpty(), "6 chapters");

        // Chapter with only 2 steps.
        String twoSteps = sampleJson().replace(
                stepJson("ch3", "gamma", false) + "]", "]");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(twoSteps)).isEmpty(), "2 steps");

        // Chapter with 4 steps.
        String fourSteps = sampleJson().replace(
                stepJson("ch3", "gamma", false) + "]",
                stepJson("ch3", "gamma", false) + "," + stepJson("ch3", "delta", false) + "]");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(fourSteps)).isEmpty(), "4 steps");

        // Chapters out of order (ch2 before ch1).
        String swapped = sampleJson().replace("\"id\":\"ch1\"", "\"id\":\"chX\"")
                .replace("\"id\":\"ch2\"", "\"id\":\"ch1\"")
                .replace("\"id\":\"chX\"", "\"id\":\"ch2\"");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(swapped)).isEmpty(), "chapter order");
    }

    @Test
    void rejectsDuplicateAndInvalidIds() {
        // Duplicate step id within ch1 (alpha twice; counts stay consistent).
        String duplicateStep = sampleJson().replace(
                stepJson("ch1", "beta", true), stepJson("ch1", "alpha", true));
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(duplicateStep)).isEmpty(), "duplicate step id");

        // Invalid step id shape (uppercase).
        String badStepId = sampleJson().replace("ch1/alpha", "ch1/Alpha");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(badStepId)).isEmpty(), "uppercase step id");

        // Step belonging to another chapter.
        String foreignStep = sampleJson().replace("ch1/alpha", "ch2/alpha");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(foreignStep)).isEmpty(), "foreign step id");
    }

    @Test
    void rejectsInvalidIconAndCommand() {
        String badIcon = sampleJson().replace("minecraft:compass", "compass");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(badIcon)).isEmpty(), "icon without namespace");

        String upperIcon = sampleJson().replace("minecraft:compass", "minecraft:Compass");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(upperIcon)).isEmpty(), "uppercase icon");

        String badCommand = sampleJson().replace("\"command\":\"/alpha\"", "\"command\":\"/Alpha!\"");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(badCommand)).isEmpty(), "invalid slash command");

        String emptyCommand = sampleJson().replace("\"command\":\"/alpha\"", "\"command\":\"\"");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(emptyCommand)).isEmpty(), "empty command");
    }

    @Test
    void rejectsInconsistentProgressFields() {
        // completedSteps out of range.
        String tooMany = sampleJson().replace("\"completedSteps\":4", "\"completedSteps\":22");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(tooMany)).isEmpty(), "completedSteps 22");

        String negative = sampleJson().replace("\"completedSteps\":4", "\"completedSteps\":-1");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(negative)).isEmpty(), "completedSteps -1");

        // completedSteps disagrees with done flags (3 done steps but claims 4).
        String mismatch = sampleJson().replace("\"completedSteps\":4", "\"completedSteps\":3");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(mismatch)).isEmpty(), "count mismatch");

        // totalSteps must be 21.
        String wrongTotal = sampleJson().replace("\"totalSteps\":21", "\"totalSteps\":20");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(wrongTotal)).isEmpty(), "totalSteps 20");

        // nextStepId unknown (quoted replace so the step ids themselves are untouched).
        String unknownNext = sampleJson().replace(
                "\"nextStepId\":\"ch2/beta\"", "\"nextStepId\":\"ch2/nope\"");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(unknownNext)).isEmpty(), "unknown nextStepId");

        // nextStepId points at a done step.
        String doneNext = sampleJson().replace(
                "\"nextStepId\":\"ch2/beta\"", "\"nextStepId\":\"ch2/alpha\"");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(doneNext)).isEmpty(), "done nextStepId");

        // nextStepId empty while incomplete.
        String emptyNext = sampleJson().replace("\"nextStepId\":\"ch2/beta\"", "\"nextStepId\":\"\"");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(emptyNext)).isEmpty(), "empty nextStepId");

        // goalDone disagrees with step states.
        String badGoal = sampleJson().replace("\"goalDone\":true", "\"goalDone\":false");
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(badGoal)).isEmpty(), "goalDone mismatch");
    }

    // ------------------------------------------------------------------ length boundaries

    @Test
    void lengthBoundariesAreEnforced() {
        // Title exactly 48 ok, 49 rejected (model level).
        new GuideStep("ch1/alpha", "あ".repeat(48), "ヒント", "/menu", false);
        assertThrows(IllegalArgumentException.class,
                () -> new GuideStep("ch1/alpha", "あ".repeat(49), "ヒント", "/menu", false));

        // Hint exactly 120 ok, 121 rejected.
        new GuideStep("ch1/alpha", "題", "い".repeat(120), "/menu", false);
        assertThrows(IllegalArgumentException.class,
                () -> new GuideStep("ch1/alpha", "題", "い".repeat(121), "/menu", false));

        // Command exactly 64 ok, 65 rejected.
        new GuideStep("ch1/alpha", "題", "ヒント", "/" + "a".repeat(63), false);
        assertThrows(IllegalArgumentException.class,
                () -> new GuideStep("ch1/alpha", "題", "ヒント", "/" + "a".repeat(64), false));

        // Step id exactly 32 ok ("ch1/" + 28 chars), 33 rejected.
        new GuideStep("ch1/" + "a".repeat(28), "題", "ヒント", "/menu", false);
        assertThrows(IllegalArgumentException.class,
                () -> new GuideStep("ch1/" + "a".repeat(29), "題", "ヒント", "/menu", false));

        // Decode level: an over-long title in JSON is rejected too.
        String longTitle = sampleJson().replace("手順:alpha", "あ".repeat(49));
        assertTrue(GuideProtocolCodec.decodeSnapshot(frame(longTitle)).isEmpty(), "JSON title 49");
    }

    // ------------------------------------------------------------------ model rules

    @Test
    void modelsRejectInvalidConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new GuideStep("menu", "題", "ヒント", "/menu", false));
        assertThrows(IllegalArgumentException.class, () -> new GuideStep("ch8/alpha", "題", "ヒント", "/menu", false));
        assertThrows(IllegalArgumentException.class, () -> new GuideStep("ch1/alpha", "題", "ヒント", null, false));
        assertThrows(IllegalArgumentException.class, () -> new GuideStep("ch1/alpha", "題", "ヒント\n改行", "/menu", false));
        assertThrows(IllegalArgumentException.class,
                () -> new GuideChapter("ch1", "題", "副題", "minecraft:Compass", false,
                        List.of(step("ch1", "alpha", false), step("ch1", "beta", false), step("ch1", "gamma", false))));
        assertThrows(IllegalArgumentException.class,
                () -> new GuideChapter("ch1", "題", "副題", "minecraft:compass", true,
                        List.of(step("ch1", "alpha", false), step("ch1", "beta", false), step("ch1", "gamma", false))));
        assertThrows(IllegalArgumentException.class,
                () -> new GuideChapter("ch1", "題", "副題", "minecraft:compass", false,
                        List.of(step("ch2", "alpha", false), step("ch1", "beta", false), step("ch1", "gamma", false))));
        assertThrows(IllegalArgumentException.class,
                () -> new GuideSnapshot(0, 21, "ch1/alpha", List.of(chapter("ch1"))));
        assertThrows(IllegalArgumentException.class, () -> GuideProtocolCodec.encodeSnapshot(null));
    }

    @Test
    void modelsAreImmutableAndDefensivelyCopied() {
        List<GuideStep> steps = new ArrayList<>(List.of(
                step("ch1", "alpha", false), step("ch1", "beta", false), step("ch1", "gamma", false)));
        GuideChapter chapter = new GuideChapter("ch1", "題", "副題", "minecraft:compass", false, steps);
        steps.clear();
        assertEquals(3, chapter.steps().size());
        assertThrows(UnsupportedOperationException.class,
                () -> chapter.steps().add(step("ch1", "delta", false)));

        List<GuideChapter> chapters = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            chapters.add(chapter("ch" + i, false, false, false));
        }
        GuideSnapshot snapshot = new GuideSnapshot(0, 21, "ch1/alpha", chapters);
        chapters.clear();
        assertEquals(7, snapshot.chapters().size());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.chapters().clear());
    }

    @Test
    void snapshotLookups() {
        GuideSnapshot snapshot = sampleSnapshot();
        assertEquals(1, snapshot.chapterIndexOf("ch2/beta"));
        assertEquals(-1, snapshot.chapterIndexOf("ch9/beta"));
        assertEquals(-1, snapshot.chapterIndexOf(null));
        assertTrue(snapshot.findStep("ch9/beta").isEmpty());
        assertTrue(snapshot.findStep(null).isEmpty());
        assertEquals(3, snapshot.chapters().get(0).doneCount());
        assertEquals(1, snapshot.chapters().get(1).doneCount());
        assertTrue(snapshot.chapters().get(0).goalDone());
        assertFalse(snapshot.chapters().get(1).goalDone());
        // Sanity: raw JSON escaping helper is exercised by the fixtures above.
        assertEquals("a\\\"b", esc("a\"b"));
    }
}
