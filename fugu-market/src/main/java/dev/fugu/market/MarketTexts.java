package dev.fugu.market;

/** Player-facing copy. Wording is locked in docs/design/MARKET-COPY.md. */
public final class MarketTexts {
    private MarketTexts() {}

    public static String help1() {
        return "ドル円とユーロ円は、公表の数字です。";
    }

    public static String help2() {
        return "ほかの会社は、このサーバーの架空です。";
    }

    public static String help3() {
        return "遊び用の価格です。現実の為替の取引ではありません。";
    }

    public static String help4() {
        return "/kabu buy <銘柄> <コイン>";
    }

    public static String help5() {
        return "/kabu sell <銘柄> <コイン>";
    }

    public static String help6() {
        return "銘柄: " + MarketCatalog.ids();
    }

    public static String playersOnly() {
        return "このコマンドはプレイヤーだけです";
    }

    public static String noPerm() {
        return "権限がありません";
    }

    public static String usage() {
        return "使い方: /kabu help";
    }

    public static String bought(String name, long amountMinor, long feeMinor) {
        return "買った " + name + " " + MarketMath.formatMinor(amountMinor) + "（手数料 " + MarketMath.formatMinor(feeMinor) + "）";
    }

    public static String sold(String name, long amountMinor, long netMinor, long feeMinor, long profitMinor) {
        if (profitMinor > 0) {
            return "売った "
                    + name
                    + " "
                    + MarketMath.formatMinor(amountMinor)
                    + " 受け取り "
                    + MarketMath.formatMinor(netMinor)
                    + "（手数料 "
                    + MarketMath.formatMinor(feeMinor)
                    + "、利益 "
                    + MarketMath.formatMinor(profitMinor)
                    + "）";
        }
        return "売った "
                + name
                + " "
                + MarketMath.formatMinor(amountMinor)
                + " 受け取り "
                + MarketMath.formatMinor(netMinor)
                + "（手数料 "
                + MarketMath.formatMinor(feeMinor)
                + "）";
    }

    public static String economy() {
        return "いまは売買できません。少し待って";
    }

    public static String notEnoughCoins() {
        return "コインが足りません";
    }

    public static String refuse(MarketBook.Refuse refuse) {
        return switch (refuse) {
            case STALE -> "更新待ちです";
            case HALTED -> "この銘柄は止まっています";
            case BLACKOUT -> "値動きの直後です。少し待って";
            case COOLDOWN -> "少し待ってからもう一度";
            case QUOTE_CHANGED -> "値段が変わったので、もう一度";
            case AMOUNT -> "数量が使えません";
            case POSITION -> "持ち分が足りません";
            case CAP_INSTRUMENT -> "この銘柄の上限です";
            case CAP_PLAYER -> "持ち分の合計が上限です";
            case CAP_SERVER -> "市場の上限です";
            case CAP_PROFIT -> "今日の利益の上限です";
            case CAP_ISSUE -> "今日の支払い上限です";
            case CAP_ORDER -> "一度に使える上限です";
            case BUSY -> "前の注文が終わっていません";
            case NO_UNITS -> "数量が小さすぎます";
            case UNKNOWN -> "その銘柄はありません";
            case OK -> "";
        };
    }

    public static String adminSet(String name, String token) {
        return "検証用の値段を入れた " + name + " " + token;
    }

    public static String adminClear(String name) {
        return "検証用の値段を消した " + name;
    }

    public static String adminOff() {
        return "検証用の値段は、検証サーバーだけで使えます";
    }

    public static String adminTick() {
        return "架空の値段を1回動かした";
    }

    public static String adminFetch() {
        return "公表を取りに行きました";
    }

    public static String adminUsage() {
        return "使い方: /kabu admin fx <USDJPY|EURJPY> <値段>";
    }

    public static String adminFxOnly() {
        return "検証用にできるのはドル円とユーロ円だけです";
    }

    public static String adminStatus(long escrowMinor, long issuedMinor) {
        return "市場の預かり " + MarketMath.formatMinor(escrowMinor) + "、今日の新しいコイン " + MarketMath.formatMinor(issuedMinor);
    }

    public static String listTitle() {
        return "株と為替";
    }

    public static String confirmTitle() {
        return "確認";
    }

    public static String playPrice(long unitMinor) {
        return "遊び用の価格  " + (unitMinor <= 0 ? "—" : MarketMath.formatMinor(unitMinor));
    }

    public static String official(String token) {
        return "公表  " + (token == null || token.isBlank() ? "—" : token);
    }

    public static String creditBoj() {
        return "出所: 日本銀行";
    }

    public static String creditEcb() {
        return "Source: ECB statistics";
    }

    public static String fiction() {
        return "架空の会社";
    }

    public static String adminLabel() {
        return "検証用の値段";
    }

    public static String notRealFx() {
        return "現実の為替取引ではありません";
    }

    public static String change(String label) {
        return "動き  " + label;
    }

    public static String position(long costMinor) {
        return "あなたの持ち分  " + MarketMath.formatMinor(costMinor);
    }

    public static String chart(String spark) {
        return "チャート  " + spark;
    }

    public static String waiting() {
        return "更新待ち";
    }

    public static String halted() {
        return "止まっています";
    }

    public static String buy(long coinsMinor) {
        return "買う " + MarketMath.formatMinor(coinsMinor);
    }

    public static String sell(long coinsMinor) {
        return "売る " + MarketMath.formatMinor(coinsMinor);
    }

    public static String confirmBuy(long coinsMinor) {
        return MarketMath.formatMinor(coinsMinor) + " を買う";
    }

    public static String confirmSell(long coinsMinor) {
        return MarketMath.formatMinor(coinsMinor) + " を売る";
    }

    public static String feeLine(long feeMinor) {
        return "手数料 " + MarketMath.formatMinor(feeMinor);
    }

    public static String confirmYes() {
        return "この値段で確定";
    }

    public static String confirmNo() {
        return "やめる";
    }

    public static String back() {
        return "戻る";
    }

    public static String listHint() {
        return "クリックで売買";
    }
}
