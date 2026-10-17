package dev.fugu.signshop;

/** Player-facing tax copy from {@code docs/design/TAX-COPY.md}. */
public final class ShopTexts {
    private ShopTexts() {}

    /** Fourth sign line. {@code 税 2%（受取から）} when the rate is 2. */
    /** Buyer of a 販売 shop. The displayed price, with no tax sentence. */
    public static String bought(String item, int qty, String price) {
        return "購入: " + item + " \u00d7" + qty + "  \u2212" + price + " ふぐコイン";
    }

    /** Shop owner after a 販売. Net is what they receive. */
    public static String ownerSold(String item, int qty, String net, String tax, int taxPercent) {
        return "売上: "
                + item
                + " \u00d7"
                + qty
                + "  +"
                + net
                + " ふぐコイン（税 "
                + taxPercent
                + "%: "
                + tax
                + "）";
    }

    /** Player who sold an item into a 買取 shop. */
    public static String sold(String item, int qty, String net, String tax, int taxPercent) {
        return "売却: "
                + item
                + " \u00d7"
                + qty
                + "  +"
                + net
                + " ふぐコイン（税 "
                + taxPercent
                + "%: "
                + tax
                + "）";
    }

    /** Next chat line after a taxed receipt. Same sentence as the /trade tax lore. */
    public static String taxDestination() {
        return "税の半分は国庫へ、半分は消える";
    }
}
