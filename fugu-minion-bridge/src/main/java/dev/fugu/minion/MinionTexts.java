package dev.fugu.minion;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

/** Player-facing Japanese. One class. */
public final class MinionTexts {
    private MinionTexts() {}

    public static String toggled(boolean on) {
        return on
                ? "ミニオンの自動売却をオンにしました。つないだチェストの中の売れる物は、自分で入れた物も売れます"
                : "ミニオンの自動売却をオフにしました";
    }

    public static String status(boolean on, String spent, String cap) {
        return "ミニオンの自動売却は" + (on ? "オン" : "オフ") + "です（今日 " + spent + " / " + cap + "）";
    }

    public static String statusOpen(boolean on, String spent) {
        return "ミニオンの自動売却は" + (on ? "オン" : "オフ") + "です（今日 " + spent + "、上限なし）";
    }

    public static String statusBare(boolean on) {
        return "ミニオンの自動売却は" + (on ? "オン" : "オフ") + "です";
    }

    public static String summary(int minutes, String item, boolean more, String coins) {
        return "この" + minutes + "分でミニオンが " + item + middle(more) + coins + " ふぐコイン";
    }

    public static Component summary(int minutes, Component item, boolean more, String coins) {
        return Component.text("この" + minutes + "分でミニオンが ", NamedTextColor.GREEN)
                .append(item)
                .append(Component.text(middle(more) + coins + " ふぐコイン", NamedTextColor.GREEN));
    }

    public static String arrived(String coins) {
        return "ミニオンの売却が届きました +" + coins + " ふぐコイン";
    }

    public static String started() {
        return "売却を依頼しました";
    }

    public static String capped() {
        return "今日の自動売却の上限です";
    }

    public static String nothing() {
        return "売れる荷物はありません";
    }

    public static String noMinions() {
        return "ミニオンプラグインが無いので売れません";
    }

    public static String invalidScale() {
        return "設定の通貨スケールが不正なので売れません";
    }

    public static String noEconomy() {
        return "経済が ACTIVE ではありません";
    }

    public static String saveFailed() {
        return "設定を保存できませんでした";
    }

    public static String playersOnly() {
        return "プレイヤーだけが切り替えられます";
    }

    public static String noPermission() {
        return "権限がありません";
    }

    public static String usage() {
        return "使い方: /minionsell [on|off|status|run]";
    }

    private static String middle(boolean more) {
        return more ? " などを売って +" : " を売って +";
    }
}
