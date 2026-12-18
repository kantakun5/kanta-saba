package dev.fugu.playerux.onboarding;

/**
 * First-action toast catalog (B-239 design §3-5): ids 0..5, lifetime-once each, exact texts.
 * Availability gates are the real plugin names verified against each module's {@code plugin.yml}
 * ({@code FuguJobsBridge}, {@code FuguCrafting}, {@code FuguEnchantBridge}, {@code FuguPotions},
 * {@code FuguCooking}, {@code FuguFishing}); id 0 additionally requires the external Jobs
 * {@code jobs} command to exist.
 */
public final class FirstActionToasts {

    public static final int ID_MINING = 0;
    public static final int ID_CRAFT = 1;
    public static final int ID_ANVIL = 2;
    public static final int ID_BREWING = 3;
    public static final int ID_COOKING = 4;
    public static final int ID_FISHING = 5;

    public static final int COUNT = 6;

    private static final String[] TEXTS = {
        "💼 生活の仕事（Jobs）に就くと採掘や伐採でコインが貯まります！（Hメニュー → 職業一覧）",
        "⚒ 装備を作るとランダム付加効果が付きます！作業台右横のパネルで確率アップ進捗を確認",
        "🔨 金床をShift+右クリックでLv2048エンチャント鍛造ができます！",
        "⚗ 薬屋リラの「禁断の錬金炉」なら全23種のロマン霊薬を調合できます！（/alchemy）",
        "🍳 6大3D調理器具でバフ付きグルメ料理が作れます！（/cook でレシピ手帳）",
        "🎣 全56種の魚図鑑・水槽展示・毎時00分から10分間の釣り大会も開催！（/fish）"
    };

    private static final String[] PLUGIN_NAMES = {
        "FuguJobsBridge", "FuguCrafting", "FuguEnchantBridge", "FuguPotions", "FuguCooking",
        "FuguFishing"
    };

    private FirstActionToasts() {}

    public static String text(int toastId) {
        requireValid(toastId);
        return TEXTS[toastId];
    }

    public static String pluginName(int toastId) {
        requireValid(toastId);
        return PLUGIN_NAMES[toastId];
    }

    /** Mining additionally needs the Jobs plugin's own {@code jobs} command. */
    public static boolean requiresJobsCommand(int toastId) {
        requireValid(toastId);
        return toastId == ID_MINING;
    }

    static void requireValid(int toastId) {
        if (toastId < 0 || toastId >= COUNT) {
            throw new IllegalArgumentException("toastId out of range: " + toastId);
        }
    }
}
