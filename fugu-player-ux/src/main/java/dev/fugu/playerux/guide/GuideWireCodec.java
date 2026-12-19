package dev.fugu.playerux.guide;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * B-287 Companion 向け S2C エンコーダ（チャネル {@code fugu:guide_s2c}）。
 *
 * <p>フレーム形式: {@code [4B "FGS1" 0x46475331][1B version=1][4B bodyLen BE][UTF-8 JSON]}、
 * フレーム全体で最大 16,384B（header 9B 込み、body は最大 16,375B。Companion 側の上限と統一）。
 * body JSON は固定契約の形（キー名厳密）:
 * {@code {"completedSteps":int,"totalSteps":21,"nextStepId":string,"chapters":[...]}}。
 * chapters は必ず7件（ch1..ch7順）、各3ステップ。{@code nextStepId} は未完了の最初のステップID
 * （章順・ステップ順）、全完了時のみ空文字。日本語はそのまま UTF-8 で送る。
 */
public final class GuideWireCodec {

    public static final String S2C_CHANNEL = "fugu:guide_s2c";
    public static final int MAGIC = 0x46475331; // "FGS1"
    public static final int VERSION = 1;
    public static final int HEADER_BYTES = 4 + 1 + 4;
    /** フレーム全体（header込み）の上限。Companion 側 {@code GuideProtocolCodec.MAX_FRAME_BYTES} と統一。 */
    public static final int MAX_FRAME_BYTES = 16_384;
    /** body の上限（フレーム全体上限 − header）。 */
    public static final int MAX_BODY_BYTES = MAX_FRAME_BYTES - HEADER_BYTES;

    private GuideWireCodec() {}

    /** 達成済みステップ集合からフレーム全体（ヘッダ＋JSON body）をエンコードする。 */
    public static byte[] encode(Set<String> doneSteps) {
        String json = buildJson(doneSteps);
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (body.length > MAX_BODY_BYTES) {
            throw new IllegalArgumentException(
                    "guide wire body too large: " + body.length + " > " + MAX_BODY_BYTES);
        }
        ByteBuffer buffer = ByteBuffer.allocate(HEADER_BYTES + body.length);
        buffer.putInt(MAGIC);
        buffer.put((byte) VERSION);
        buffer.putInt(body.length);
        buffer.put(body);
        return buffer.array();
    }

    /** body JSON のみを構築する（単体テスト・サイズ確認用）。 */
    public static String buildJson(Set<String> doneStepsInput) {
        Set<String> done = doneStepsInput == null ? Set.of() : doneStepsInput;
        int completed = GuideCatalog.doneCount(done);
        String nextStepId = GuideCatalog.nextStep(done).map(GuideCatalog.Step::id).orElse("");
        StringBuilder sb = new StringBuilder(4096);
        sb.append('{');
        sb.append("\"completedSteps\":").append(completed).append(',');
        sb.append("\"totalSteps\":").append(GuideCatalog.TOTAL_STEPS).append(',');
        sb.append("\"nextStepId\":").append(jsonString(nextStepId)).append(',');
        sb.append("\"chapters\":[");
        boolean firstChapter = true;
        for (GuideCatalog.Chapter chapter : GuideCatalog.chapters()) {
            if (!firstChapter) {
                sb.append(',');
            }
            firstChapter = false;
            sb.append('{');
            sb.append("\"id\":").append(jsonString(chapter.id())).append(',');
            sb.append("\"title\":").append(jsonString(chapter.title())).append(',');
            sb.append("\"subtitle\":").append(jsonString(chapter.subtitle())).append(',');
            sb.append("\"icon\":").append(jsonString(chapter.wireIcon())).append(',');
            sb.append("\"goalDone\":")
                    .append(GuideCatalog.isGoalDone(done, chapter))
                    .append(',');
            sb.append("\"steps\":[");
            boolean firstStep = true;
            for (GuideCatalog.Step step : chapter.steps()) {
                if (!firstStep) {
                    sb.append(',');
                }
                firstStep = false;
                sb.append('{');
                sb.append("\"id\":").append(jsonString(step.id())).append(',');
                sb.append("\"title\":").append(jsonString(step.title())).append(',');
                sb.append("\"hint\":").append(jsonString(step.hint())).append(',');
                sb.append("\"command\":").append(jsonString(step.command())).append(',');
                sb.append("\"done\":").append(done.contains(step.id()));
                sb.append('}');
            }
            sb.append("]}");
        }
        sb.append("]}");
        return sb.toString();
    }

    /** JSON 文字列リテラル（ダブルクォート付き）。制御文字は \\uXXXX へエスケープする。 */
    static String jsonString(String value) {
        String safe = value == null ? "" : value;
        StringBuilder sb = new StringBuilder(safe.length() + 2);
        sb.append('"');
        for (int i = 0; i < safe.length(); i++) {
            char c = safe.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
