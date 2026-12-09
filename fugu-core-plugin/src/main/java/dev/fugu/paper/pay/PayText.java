package dev.fugu.paper.pay;

import dev.fugu.core.pay.PayAmount;
import dev.fugu.core.pay.PayIntent;
import dev.fugu.core.pay.PayIntentState;
import dev.fugu.core.pay.PayNotification;
import java.util.UUID;
import java.util.function.Function;

/**
 * Chat copy for B-136.
 *
 * <p><strong>仮文言 / DESIGN PENDING.</strong> These strings are provisional, written in the tone of
 * the existing reward screens. The design owner should replace them from
 * {@code docs/design/*-COPY.md}; only this file has to change.
 */
public final class PayText {
    private PayText() {}

    public static String message(
            PayResult result, int scale, Function<UUID, String> nameOf) {
        PayIntent intent = result.intent();
        String target = intent == null ? "?" : safe(nameOf, intent.to());
        String amount = intent == null ? "?" : PayAmount.formatMajor(intent.amountMinor(), scale);
        return switch (result.code()) {
            case CREATED ->
                    "送金の下書きを作りました: "
                            + target
                            + " へ "
                            + amount
                            + " コイン。3秒後に最終確認を表示します。中止は /pay cancel";
            case REUSED ->
                    "同じ内容の確認待ちがあります: "
                            + target
                            + " へ "
                            + amount
                            + " コイン。3秒後に最終確認を表示します。中止は /pay cancel";
            case PENDING ->
                    "確認待ちです。あと "
                            + seconds(result.remainingMillis())
                            + " 秒で最終確認を表示します。中止は /pay cancel";
            case AWAITING_CONFIRM ->
                    "最終確認待ちです。画面のボタンか /pay confirm "
                            + (intent == null ? "<id>" : intent.intentId())
                            + " で1回だけ実行します。中止は /pay cancel";
            case SENDING ->
                    "送金を処理中です。結果が確定するまで待ってください。/pay status "
                            + (intent == null ? "<id>" : intent.intentId())
                            + " で確認できます。";
            case COMMITTED -> "送金しました: " + target + " へ " + amount + " コイン。";
            case FAILED ->
                    "送金できませんでした（"
                            + (result.errorCode() == null ? "ERROR" : result.errorCode())
                            + "）。残高は変わりません。";
            case UNKNOWN ->
                    "送金の結果が不明です。二重送金を防ぐため再送はしません。/pay status "
                            + (intent == null ? "<id>" : intent.intentId())
                            + " で照会してください。";
            case CANCELLED -> "送金を中止しました。";
            case EXPIRED -> "送金の最終確認は期限切れです。もう一度 /pay から始めてください。";
            case REJECTED_SELF -> "自分には送金できません。";
            case REJECTED_AMOUNT -> "金額は 0.01〜1,000,000.00 の数字（小数は2桁まで）で入力してください。";
            case REJECTED_LIMIT -> "1回に送れるのは 1,000,000.00 コインまでです。";
            case REJECTED_NOT_FOUND ->
                    "その相手は送金先の一覧にいません。サーバーに参加したことのある人だけに送れます。";
            case REJECTED_AMBIGUOUS ->
                    "名前が複数の人に当てはまります。UUID か完全な名前で指定してください。";
            case REJECTED_DIRECTORY_UNAVAILABLE ->
                    "送金先の一覧を読めないため、いまは送金できません。";
            case REJECTED_TARGET_MISMATCH ->
                    "オンラインの名前と送金先の記録が一致しません。安全のため中止しました。";
            case REJECTED_IN_FLIGHT ->
                    "前の送金がまだ進行中です。/pay status で確認するか、終わるまで待ってください。";
            case REJECTED_NOT_OWNER -> "その送金はあなたのものではありません。";
            case REJECTED_TOO_EARLY ->
                    "最終確認はあと " + seconds(result.remainingMillis()) + " 秒後です。";
            case REJECTED_STATE -> "その送金は今の状態では実行できません。";
            case REJECTED_UNAVAILABLE -> "いまは送金を処理できません。少し待ってください。";
        };
    }

    public static String historyLine(
            PayIntent intent, UUID viewer, int scale, Function<UUID, String> nameOf) {
        boolean outgoing = intent.from().equals(viewer);
        String counterpart = safe(nameOf, outgoing ? intent.to() : intent.from());
        return (outgoing ? "送金 → " : "受取 ← ")
                + counterpart
                + " "
                + PayAmount.formatMajor(intent.amountMinor(), scale)
                + " コイン ["
                + stateJa(intent.state())
                + "] "
                + intent.intentId();
    }

    public static String notification(
            PayNotification notification, int scale, Function<UUID, String> nameOf) {
        String amount = PayAmount.formatMajor(notification.amountMinor(), scale);
        if (notification.kind() == PayNotification.Kind.SENDER_RESULT) {
            return "送金結果のお知らせ: "
                    + safe(nameOf, notification.from())
                    + " への "
                    + amount
                    + " コインの結果は履歴で確認できます（/pay history）。";
        }
        return safe(nameOf, notification.from())
                + " から "
                + amount
                + " コインを受け取りました。";
    }

    public static String stateJa(PayIntentState state) {
        return switch (state) {
            case PENDING -> "確認待ち";
            case AWAITING_CONFIRM -> "最終確認待ち";
            case SENDING -> "送信中";
            case COMMITTED -> "完了";
            case FAILED -> "失敗";
            case UNKNOWN -> "結果不明";
            case EXPIRED -> "期限切れ";
            case CANCELLED -> "中止";
        };
    }

    private static long seconds(long millis) {
        if (millis <= 0L) {
            return 0L;
        }
        return (millis + 999L) / 1_000L;
    }

    private static String safe(Function<UUID, String> nameOf, UUID id) {
        if (id == null) {
            return "?";
        }
        try {
            String name = nameOf == null ? null : nameOf.apply(id);
            return name == null || name.isBlank() ? id.toString() : name;
        } catch (RuntimeException ex) {
            return id.toString();
        }
    }
}
