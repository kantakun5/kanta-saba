package dev.fugu.hub;

import java.util.List;

/**
 * Player-facing command buttons for {@code /menu}. Slots are 0–53 (54-chest).
 * Grouped by row. {@code plugin} empty = always show. {@code command} {@code close} closes the GUI.
 */
public final class HubCatalog {
    public record Entry(
            int slot,
            String material,
            String title,
            String lore,
            String command,
            String plugin,
            String permission) {}

    private HubCatalog() {}

    public static List<Entry> entries() {
        return List.of(
                new Entry(0, "NETHER_STAR", "ふぐメニュー", "ここからクリックするだけ", "", "", ""),
                new Entry(1, "EMERALD", "残高", "/fugu balance", "fugu balance", "FuguCore", "fugu.balance"),
                new Entry(2, "PAPER", "郵便", "クリックで全部受け取る", "fugu claim", "FuguCore", "fugu.command"),
                new Entry(3, "PAPER", "郵便一覧", "未受取は赤い丸", "fugu mailbox", "FuguCore", "fugu.command"),
                new Entry(4, "CLOCK", "稼働日・モブ強化", "/difficulty", "difficulty", "FuguCore", "fugu.difficulty.view"),
                new Entry(53, "BARRIER", "閉じる", "メニューを閉じる", "close", "", ""),
                new Entry(
                        10,
                        "SUNFLOWER",
                        "ログイン報酬",
                        "/loginreward",
                        "loginreward",
                        "FuguCore",
                        "fugu.rewards.use"),
                new Entry(
                        11,
                        "COOKIE",
                        "接続ボーナス",
                        "/onlinebonus",
                        "onlinebonus",
                        "FuguCore",
                        "fugu.rewards.use"),
                new Entry(12, "WRITABLE_BOOK", "デイリー", "/daily", "daily", "FuguCore", "fugu.rewards.use"),
                new Entry(
                        13,
                        "GOLDEN_HELMET",
                        "実績報酬",
                        "/achievements",
                        "achievements",
                        "FuguCore",
                        "fugu.rewards.use"),
                new Entry(
                        32,
                        "GOLD_NUGGET",
                        "今日の税",
                        "Jobs 収入と税（02:00 リセット）",
                        "tax",
                        "FuguJobsBridge",
                        "fugu.tax.use"),
                new Entry(33, "BREAD", "物価", "5品の今の値段", "bukka", "", "fugu.bukka.use"),
                new Entry(5, "GOLD_INGOT", "所持金トップ", "/baltop", "baltop", "FuguPlayerUx", "fugu.baltop.use"),
                new Entry(6, "BOOK", "稼ぎ方ガイド", "序盤〜上級の稼ぎ方・ルーティン /kasegi", "kasegi", "", "fugu.guide.use"),
                new Entry(34, "EMERALD", "株と為替", "/kabu", "kabu", "FuguMarket", "fugu.market.use"),
                new Entry(
                        35,
                        "SMITHING_TABLE",
                        "作業台レベル",
                        "/craftlevel",
                        "craftlevel",
                        "FuguCrafting",
                        ""),
                new Entry(
                        46,
                        "GOAT_HORN",
                        "サウンドボード",
                        "角笛の音を選ぶ",
                        "soundboard",
                        "FuguSoundboard",
                        ""),
                new Entry(19, "EMERALD_BLOCK", "ショップ", "/shop トレーダー一覧・検索", "shop", "FuguVillagerBridge", "fugu.villager.use"),
                new Entry(20, "CHEST", "自分の店", "チェスト店の一覧", "fugushop list", "FuguSignShop", "fugu.signshop.use"),
                new Entry(21, "IRON_AXE", "職業", "/jobs browse", "jobs browse", "Jobs", ""),
                new Entry(22, "BUNDLE", "バッグ", "/bag", "bag", "FuguBags", "fugu.bag.use"),
                new Entry(
                        23,
                        "EMERALD",
                        "村人相場",
                        "/fuguvillager prices",
                        "fuguvillager prices",
                        "FuguVillagerBridge",
                        "fugu.villager.use"),
                new Entry(24, "ENDER_CHEST", "ガチャ", "/gacha", "gacha", "FuguGacha", "fugu.gacha.use"),
                new Entry(
                        25,
                        "GOLD_BLOCK",
                        "直接取引",
                        "/trade 相手をクリック",
                        "trade",
                        "FuguTrade",
                        "fugu.trade.use"),
                new Entry(
                        26,
                        "NAME_TAG",
                        "オークション",
                        "/auction sell 最低額",
                        "auction",
                        "FuguAuction",
                        "fugu.auction.use"),
                new Entry(27, "CROSSBOW", "戦闘", "/combat", "combat", "FuguCombat", "fugu.combat.use"),
                new Entry(28, "DIAMOND_SWORD", "攻撃ルーン", "/runes", "runes", "FuguRpg", "fugu.runes.use"),
                new Entry(29, "EXPERIENCE_BOTTLE", "進捗 XP/SP", "/progress", "progress", "FuguRpg", "fugu.progress.view"),
                new Entry(30, "TOTEM_OF_UNDYING", "職スキル", "/jobskill", "jobskill", "FuguRpg", "fugu.jobskill.use"),
                new Entry(31, "ROTTEN_FLESH", "協力ハント", "参加・開始・投票", "hunt", "FuguRpg", "fugu.hunt.use"),
                new Entry(37, "ENDER_PEARL", "ランダムTP", "/rtp", "rtp", "FuguPlayerUx", "fugu.rtp.use"),
                new Entry(38, "RECOVERY_COMPASS", "魔法の鏡", "/mirror", "mirror", "FuguPlayerUx", "fugu.mirror.use"),
                new Entry(39, "MAP", "死亡座標", "/deathcoords", "deathcoords", "FuguPlayerUx", "fugu.deathcoords.use"),
                new Entry(
                        40,
                        "CHEST_MINECART",
                        "デスキープ",
                        "/deathkeep",
                        "deathkeep",
                        "FuguPlayerUx",
                        "fugu.deathkeep.use"),
                new Entry(41, "BONE", "ペット", "/pet", "pet", "FuguPlayerUx", "fugu.pet.use"),
                new Entry(42, "SPYGLASS", "HUD表示", "/hud", "hud", "FuguCore", "fugu.hud.use"),
                new Entry(43, "COMPASS", "座標・TAB公開", "共有と表示設定", "coords gui", "FuguCore", "fugu.coords.share"),
                new Entry(44, "BELL", "チャット音", "/chatsound", "chatsound", "FuguDiscordHub", "fugu.chatsound.toggle"),
                new Entry(47, "GOLD_INGOT", "ブラックジャック", "/blackjack", "blackjack", "FuguGacha", "fugu.casino.use"),
                new Entry(48, "SUNFLOWER", "コイントス", "/coinflip", "coinflip", "FuguGacha", "fugu.casino.use"),
                new Entry(
                        49,
                        "NOTE_BLOCK",
                        "スロット確率",
                        "遊ぶときは設置した筐体に座る",
                        "slot odds",
                        "FuguGacha",
                        "fugu.casino.use"),
                new Entry(
                        50,
                        "LODESTONE",
                        "レイド",
                        "多階層ハクスラ脱出ダンジョン /raid",
                        "raid",
                        "FuguRaid",
                        "fugu.raid.use"),
                new Entry(
                        51,
                        "PAPER",
                        "市場NEWS板",
                        "相場の動き・為替・配当 /kabu news",
                        "kabu news",
                        "FuguMarket",
                        "fugu.market.use"),
                new Entry(
                        52,
                        "FIREWORK_ROCKET",
                        "カジノラウンジ",
                        "CRASH・ルーレット・BJ・スロット・JP /casino",
                        "casino",
                        "FuguGacha",
                        "fugu.casino.use"));
    }
}
