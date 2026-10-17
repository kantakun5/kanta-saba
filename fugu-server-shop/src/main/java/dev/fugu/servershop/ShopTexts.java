package dev.fugu.servershop;

/** Potion shop copy from docs/design/POTIONS-COPY.md 「ショップと醸造」. */
public final class ShopTexts {
    private ShopTexts() {}

    public static String potionCategory() {
        return "ポーション";
    }

    public static String potionCategoryLine1(int count) {
        return "買うだけ・" + count + " 種";
    }

    public static String potionCategoryLine2() {
        return "醸造台でも作れる";
    }

    public static String buyLine(String formatted) {
        return "購入  " + formatted + " ふぐコイン";
    }

    public static String unsellable() {
        return "売れません";
    }

    public static String sellLine(String formatted) {
        return "買取  " + formatted + " ふぐコイン";
    }

    public static String buyOne() {
        return "左クリックで購入 ×1";
    }

    public static String buyShift() {
        return "シフトクリック ×16";
    }

    public static String cannotSell() {
        return "この品は買い取れません";
    }

    public static String noPrice() {
        return "このアイテムは値段が決まっていないので売れません";
    }

    public static String enchantHint(int base, int cap) {
        return "エンチャントは1つあたり√レベル×" + base + "（上限" + cap + "）";
    }

    public static String priceChanged() {
        return "価格が更新されました。もう一度選んでください";
    }

    public static String cannotBuy() {
        return "この品は購入できません";
    }

    public static String tooMany() {
        return "数量が大きすぎます";
    }

    public static String inventoryFull() {
        return "インベントリの空きが足りません";
    }

    public static String economyDown() {
        return "経済が ACTIVE ではありません";
    }

    public static String noFunds() {
        return "残高が足りません";
    }

    public static String cannotBuyCode(String code) {
        return "購入できません: " + code;
    }

    public static String refundedFull() {
        return "空きがなくなったので返金しました";
    }

    public static String dropped() {
        return "空きが足りず一部を足元に落としました";
    }

    public static String boughtPrefix() {
        return "購入: ";
    }

    public static String boughtSuffix(int qty, String formatted) {
        return " ×" + qty + "  −" + formatted + " ふぐコイン";
    }
}
