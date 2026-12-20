package dev.fugu.hub;

import java.util.List;
import java.util.Locale;

/**
 * Pure player-facing catalog for the in-game earning guide ({@code /kasegi}).
 * All numbers mirror current server rules (Jobs brackets, rewards, 9 traders, raid, market).
 */
public final class EarningGuideCatalog {
    public enum Tab {
        WALK(
                "walk",
                "歩き方・基本操作",
                "Hメニュー・初期スポーン街・3D家具の買い方・困った時のデスキープ/鏡",
                1,
                "COMPASS"),
        BEGINNER(
                "beginner",
                "序盤・最初の一歩",
                "まずは毎日もらえる報酬と職業からスタート！",
                2,
                "WOODEN_PICKAXE"),
        MID(
                "mid",
                "中盤・安定収入",
                "9商人の買取・納品・ミニオン・看板店でコツコツ資産を増やす",
                3,
                "EMERALD"),
        ENDGAME(
                "endgame",
                "上級・一攫千金",
                "レイド戦利品・株式配当・ハント・カジノで大きく稼ぐ",
                4,
                "NETHERITE_INGOT"),
        DAILY(
                "daily",
                "毎日02:00ルーティン",
                "日付リセット(東京02:00)のあと5分で回す鉄板チェックリスト",
                5,
                "CLOCK"),
        SPEND(
                "spend",
                "コインの使い道",
                "稼いだコインを次の効率アップやロマン装備へ投資しよう",
                6,
                "CHEST");

        private final String key;
        private final String label;
        private final String subtitle;
        private final int navSlot;
        private final String iconMaterial;

        Tab(String key, String label, String subtitle, int navSlot, String iconMaterial) {
            this.key = key;
            this.label = label;
            this.subtitle = subtitle;
            this.navSlot = navSlot;
            this.iconMaterial = iconMaterial;
        }

        public String key() { return key; }
        public String label() { return label; }
        public String subtitle() { return subtitle; }
        public int navSlot() { return navSlot; }
        public String iconMaterial() { return iconMaterial; }

        public static Tab parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return WALK;
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            return switch (norm) {
                case "walk", "guide", "basic", "歩き方", "基本操作", "はじめに", "入門" -> WALK;
                case "beginner" -> BEGINNER;
                case "mid", "middle", "中盤" -> MID;
                case "endgame", "end", "high", "上級" -> ENDGAME;
                case "daily", "routine", "毎日", "ルーティン" -> DAILY;
                case "spend", "use", "使い道", "投資" -> SPEND;
                default -> WALK;
            };
        }
    }

    public record Card(
            int slot,
            String material,
            String title,
            String tag,
            List<String> lines,
            String command,
            String plugin) {
        public Card {
            lines = lines == null ? List.of() : List.copyOf(lines);
        }
    }

    private EarningGuideCatalog() {}

    public static List<Card> cardsFor(Tab tab) {
        return switch (tab == null ? Tab.WALK : tab) {
            case WALK -> WALK_CARDS;
            case BEGINNER -> BEGINNER_CARDS;
            case MID -> MID_CARDS;
            case ENDGAME -> ENDGAME_CARDS;
            case DAILY -> DAILY_CARDS;
            case SPEND -> SPEND_CARDS;
        };
    }

    private static final List<Card> WALK_CARDS =
            List.of(
                    new Card(
                            19,
                            "BOOK",
                            "基本キー：Hメニュー・G戦闘モード",
                            "最初に覚える",
                            List.of(
                                    "Hキーはふぐメニュー（/menu）を開きます",
                                    "Gキーは戦闘モードの切替です（クラス選択後に試せます）",
                                    "キーは設定 → 操作設定で変更できます"),
                            "menu",
                            ""),
                    new Card(
                            21,
                            "EMERALD",
                            "初期スポーン街の歩き方と商人解放",
                            "街を歩いてみよう",
                            List.of(
                                    "スポーンしたら初期スポーン街を歩き、商人に話しかけて解放しよう",
                                    "解放した商人は /shop から売買・納品できます",
                                    "迷ったら Hキーのふぐメニューからお店を開くのが確実です"),
                            "shop",
                            "FuguVillagerBridge"),
                    new Card(
                            23,
                            "ARMOR_STAND",
                            "3D家具・設備の買い方",
                            "購入は郵便で届く",
                            List.of(
                                    "商人を解放して /shop で3D家具・設備を選んで購入します",
                                    "購入した品は郵便に届くので /fugu claim で受け取ります",
                                    "受け取った家具は拠点に置いて使えます"),
                            "fugu claim",
                            "FuguCore"),
                    new Card(
                            25,
                            "CHEST_MINECART",
                            "困った時のデスキープ",
                            "死亡ロスト保護",
                            List.of(
                                    "倒れても /deathkeep から預かり装備をコインで回収できます",
                                    "大事な装備を持って出かける前に確認しておくと安心です"),
                            "deathkeep",
                            "FuguPlayerUx"),
                    new Card(
                            29,
                            "RECOVERY_COMPASS",
                            "魔法の鏡で拠点へ戻る",
                            "帰還",
                            List.of(
                                    "迷子になったら /mirror で拠点へ帰還できます",
                                    "魔法の鏡は商人から購入できます"),
                            "mirror",
                            "FuguPlayerUx"),
                    new Card(
                            31,
                            "WRITABLE_BOOK",
                            "/kasegi の使い方・総合ガイド",
                            "このガイドの開き方",
                            List.of(
                                    "/kasegi walk で歩き方・基本操作を開きます（無引数でもこのタブです）",
                                    "/kasegi beginner|mid|endgame|daily|spend で段階を切替できます",
                                    "/kasegi text walk で文字情報だけでも読めます"),
                            "kasegi",
                            ""),
                    new Card(
                            33,
                            "PAPER",
                            "復帰時の不在まとめ・郵便・看板店売上",
                            "戻ったらまず確認",
                            List.of(
                                    "不在中の会話は /matome でまとめて確認できます",
                                    "未受取の郵便は /fugu claim で一括受取できます",
                                    "看板店の売上は /fugushop sales で履歴確認できます"),
                            "matome",
                            "FuguDiscordHub"),
                    new Card(
                            37,
                            "COMPASS",
                            "冒険ガイド：次の一歩",
                            "チュートリアル",
                            List.of(
                                    "7章で基本操作〜やり込みを案内",
                                    "各ステップ達成で実績報酬（コイン＋チケット）",
                                    "次の一歩は /guide で確認"),
                            "guide",
                            "FuguPlayerUx"),
                    new Card(
                            39,
                            "LODESTONE",
                            "冒険者広場：体験設備と商店街",
                            "練習・拠点",
                            List.of(
                                    "最大9商人［登録状況による］・調理・釣り・かかし・ラウンジ・ペット牧場",
                                    "ハント/レイド出発案内台も利用できます（一部は別ワールド・費用要）",
                                    "無料・3秒静止詠唱の /hub で移動し、/hub back で元の場所へ帰還"),
                            "hub",
                            "FuguPlayerUx"));

    private static final List<Card> BEGINNER_CARDS =
            List.of(
                    new Card(
                            19,
                            "SUNFLOWER",
                            "1. ログイン報酬を受け取る",
                            "毎日必須",
                            List.of(
                                    "入室だけでは入らないので毎日 /loginreward！",
                                    "Commonチケット確定＋10%でUncommon",
                                    "累計7日でRare・30日でEpic（最大90日保管）"),
                            "loginreward",
                            "FuguCore"),
                    new Card(
                            21,
                            "COOKIE",
                            "2. 接続ボーナスを回収",
                            "遊ぶだけで貯まる",
                            List.of(
                                    "15分ごとに 150コイン（1日8〜16回）",
                                    "60分ごとに Commonチケット（1日4〜8回）",
                                    "溜まったら /onlinebonus でまとめて受取"),
                            "onlinebonus",
                            "FuguCore"),
                    new Card(
                            23,
                            "WRITABLE_BOOK",
                            "3. デイリーお題をクリア",
                            "毎日02:00更新",
                            List.of(
                                    "全員共通：ブロック破壊64 → 50コイン＋Common",
                                    "個人2枠（歩く・食べる等）→ 各30コイン",
                                    "3つ全達成で Uncommonチケット1枚！"),
                            "daily",
                            "FuguCore"),
                    new Card(
                            25,
                            "GOLDEN_HELMET",
                            "4. バニラ進捗でドカンと獲得",
                            "序盤のまとまった資金",
                            List.of(
                                    "ダイヤ採掘 5,000 / ネザー 10,000 コイン",
                                    "エンドラ討伐 50,000コイン＋Epicチケット！",
                                    "報酬は郵便へ届くので /fugu claim で受取"),
                            "achievements",
                            "FuguCore"),
                    new Card(
                            29,
                            "IRON_AXE",
                            "5. 職業について普段プレイで稼ぐ",
                            "基本の稼ぎ柱",
                            List.of(
                                    "/jobs browse で鉱夫・木こり・狩人などを選択",
                                    "1日 15,000コインまで非課税！",
                                    "超えた分だけ段階税（5%→10%・/tax と /treasury で確認）"),
                            "jobs browse",
                            "Jobs"),
                    new Card(
                            33,
                            "BREAD",
                            "6. 今の相場と税ラインを確認",
                            "経済の基本チェック",
                            List.of(
                                    "/bukka でパン・鉄など5品の現在相場を確認",
                                    "/tax・/treasury で税ラインと国庫残高・還元ブーストを確認",
                                    "相場が上がったタイミングで売却するとお得！"),
                            "bukka",
                            ""));

    private static final List<Card> MID_CARDS =
            List.of(
                    new Card(
                            19,
                            "EMERALD_BLOCK",
                            "9商人の買取＆日替わり納品",
                            "毎日コツコツ最強",
                            List.of(
                                    "/shop から全9名の固有トレーダーと売買・納品",
                                    "余剰アイテムの買取は相場の基準80%",
                                    "日替わり納品でなじみ度UP→最大8%割引＆報酬強化",
                                    "画面の会話欄で商人に話しかけて交渉も試そう！"),
                            "shop",
                            "FuguVillagerBridge"),
                    new Card(
                            21,
                            "HOPPER",
                            "ミニオンで自動売却＆受取・強化",
                            "5分ごとに自動売却",
                            List.of(
                                    "生活職7職すべてがLv10到達で1体、Lv20…Lv100まで最大10体（受取時に7種から選択）",
                                    "受取とアップグレード（強化）は /menu のミニオン管理から（対応Companion＋売却権限が必要）",
                                    "自動売却は5分ごと。ONにすると自分で入れた保護対象外の物も売れることがあります",
                                    "受取の最大10体と、同時に置ける配置上限5体は別の上限です",
                                    "/minionsell で自動売却のON/OFFと本日の売却累計を確認できます"),
                            "minionsell",
                            "FuguMinionBridge"),
                    new Card(
                            23,
                            "CHEST",
                            "自分の看板店を出店する",
                            "プレイヤー間商売",
                            List.of(
                                    "商品を持ってチェストをShift+左クリックでワンタッチ出店！",
                                    "現地でも /menu（/fugushop gui）から遠隔でも一律2%で売買OK",
                                    "不在中の売上まとめ通知・/fugushop sales で履歴確認"),
                            "fugushop gui",
                            "FuguSignShop"),
                    new Card(
                            25,
                            "NAME_TAG",
                            "常設オークションハウスで売買",
                            "複数出品＆即決対応",
                            List.of(
                                    "/auction でフリマ型オークション画面を開く（検索・絞込対応）",
                                    "/auction post <開始額> [即決額] [時間h] で複数同時出品！",
                                    "高Lv装備や付加効果装備の競り合い・即決取引に最適"),
                            "auction",
                            "FuguAuction"),
                    new Card(
                            29,
                            "GOLD_BLOCK",
                            "直接トレード＆送金",
                            "手数料ゼロの取引",
                            List.of(
                                    "/trade <相手> でアイテムとコインを安全に交換",
                                    "友達との割り勘やまとめ買いに便利",
                                    "コインの直接送金は /pay（税0%・2段階確認）"),
                            "trade",
                            "FuguTrade"),
                    new Card(
                            33,
                            "PAPER",
                            "郵便の未受取をまとめて回収",
                            "取り忘れ防止",
                            List.of(
                                    "実績報酬・ハント報酬・売却代金などは郵便に届く",
                                    "/fugu claim で未受取をワンクリック一括回収",
                                    "中身の一覧は /fugu mailbox で確認"),
                            "fugu claim",
                            "FuguCore"),
                    new Card(
                            31,
                            "CAMPFIRE",
                            "バフ飯＆大皿団らんで作業効率UP",
                            "食べれば効率アップ",
                            List.of(
                                    "/cook で定番40種＆6大調理器具を使いこなす",
                                    "採掘・釣り・戦闘バフ飯で普段プレイがはかどる",
                                    "2人以上の大皿団らんでバフが延長される"),
                            "cook",
                            "FuguCooking"),
                    new Card(
                            37,
                            "WHEAT",
                            "生活職（FuguLife）で7職＋依頼を回す",
                            "王道7職・ギルド依頼",
                            List.of(
                                    "王道7職：採掘師／農林料理師／漁師／鍛冶職人／錬金術師／建築士／探検家",
                                    "メイン専門職2枠（作業報酬・XP +20%）、無料切替は1日1回",
                                    "ギルド依頼3枠は税引前額面で計10,000C（1,000C+250XP／2,500C+600XP／4,000C+1,200XP）",
                                    "3枠完走ボーナスは2,500C+500XP／目標時給10,000〜20,000C帯が目安",
                                    "/life で生活職ハブを開き、左上の「← メニュー」で戻れます",
                                    "※金額は税引前額面の目安です。報酬の実支給はWave 2まで準備中（OFF）のため案内していません。有料切替は案内していません"),
                            "life",
                            "FuguLife"));

    private static final List<Card> ENDGAME_CARDS =
            List.of(
                    new Card(
                            19,
                            "LODESTONE",
                            "多階層レイド → 闇市ザン査定",
                            "最高クラスの一攫千金",
                            List.of(
                                    "/raid で T1〜T3 の脱出ダンジョンへ挑戦！",
                                    "鑑定アーティファクトは闇市ザン査定で 1万〜8万コイン",
                                    "死亡しても自前装備は100%保護（戦利品のみロスト）"),
                            "raid",
                            "FuguRaid"),
                    new Card(
                            21,
                            "EMERALD",
                            "株式＆為替で資産運用",
                            "配当＋値上がり益",
                            List.of(
                                    "/kabu で8社＋為替のチャート＆取引端末を開く",
                                    "12時間以上保有すると毎日02:00に日次配当（基準0.25%/日）",
                                    "指値・逆指値注文と /kabu news で相場イベントを狙おう"),
                            "kabu",
                            "FuguMarket"),
                    new Card(
                            23,
                            "DIAMOND_SWORD",
                            "協力ハントでボス討伐",
                            "みんなで共闘報酬",
                            List.of(
                                    "/hunt で参加者を募って投票開始！",
                                    "参加中は職業スキルが戦闘向けに強化される",
                                    "討伐報酬は郵便に届くので /fugu claim で受取"),
                            "hunt",
                            "FuguRpg"),
                    new Card(
                            25,
                            "FIREWORK_ROCKET",
                            "新カジノラウンジで一攫千金",
                            "5大ゲーム＆共有JACKPOT",
                            List.of(
                                    "/casino でクラッシュ・ルーレット・BJ・スロット・コイントス",
                                    "無インフレ共有JACKPOT（最大50万）＆連勝FEVER対応！",
                                    "1日の賭け枠は仕事（Jobs）で稼ぐほど増える連動式"),
                            "casino",
                            "FuguGacha"),
                    new Card(
                            29,
                            "OBSIDIAN",
                            "闇市ザンへ直行売却",
                            "エンチャ・付加効果・戦利品査定",
                            List.of(
                                    "/shop sell で闇市ザンの買取タブを一発オープン",
                                    "エンチャ装備・クラフト付加効果装備・レイド戦利品を上乗せ査定",
                                    "手持ちの不要品をまとめてコインへ換金できる"),
                            "shop sell",
                            "FuguVillagerBridge"),
                    new Card(
                            33,
                            "GOLD_NUGGET",
                            "所持金ランキングに挑戦",
                            "目指せ鯖トップ資産家",
                            List.of(
                                    "/baltop でサーバー内の所持金トップを確認",
                                    "Jobs＋9商人＋レイド＋株の組み合わせが近道！"),
                            "baltop",
                            "FuguPlayerUx"));

    private static final List<Card> DAILY_CARDS =
            List.of(
                    new Card(
                            19,
                            "SUNFLOWER",
                            "STEP 1：ログイン報酬",
                            "所要 10秒",
                            List.of("まずは /loginreward でその日のチケットを受け取る", "自動付与されないので忘れる前にポチッ！"),
                            "loginreward",
                            "FuguCore"),
                    new Card(
                            21,
                            "WRITABLE_BOOK",
                            "STEP 2：デイリーお題確認",
                            "所要 1〜3分",
                            List.of("/daily で今日の個人2枠と共通お題を確認", "普段のプレイついでに3枠コンプでUncommon確定！"),
                            "daily",
                            "FuguCore"),
                    new Card(
                            23,
                            "EMERALD_BLOCK",
                            "STEP 3：9商人の納品＆交渉",
                            "所要 2分",
                            List.of("/shop で得意商人の日替わり納品を済ませてなじみ度UP", "買い物予定の商人には会話で交渉もしてみよう"),
                            "shop",
                            "FuguVillagerBridge"),
                    new Card(
                            25,
                            "PAPER",
                            "STEP 4：市場NEWS＆配当チェック",
                            "所要 30秒",
                            List.of("/kabu news で今日の相場ニュースと配当を確認", "指値・逆指値の設定や利確タイミングを見極める"),
                            "kabu news",
                            "FuguMarket"),
                    new Card(
                            30,
                            "COOKIE",
                            "STEP 5：接続ボーナス＆郵便回収",
                            "所要 15秒",
                            List.of("/onlinebonus と /fugu claim で溜まった報酬を一括回収", "ログアウト前の習慣にすると取りこぼしゼロ！"),
                            "fugu claim",
                            "FuguCore"),
                    new Card(
                            32,
                            "GOLD_NUGGET",
                            "STEP 6：今日の税ライン確認",
                            "所要 10秒",
                            List.of("/tax・/treasury でJobs税区分（15k/50k）と国庫還元を確認", "国庫ブースト中はJobsキャッシュバック！対面 /trade は非課税0%"),
                            "tax",
                            "FuguJobsBridge"),
                    new Card(
                            34,
                            "COOKED_BEEF",
                            "STEP 7：本日のまかない＆シェフ手帳",
                            "毎日02:00更新",
                            List.of(
                                    "/cook で本日のまかないを確認（毎日02:00更新・料理XP 2倍）",
                                    "シェフ手帳4軸を達成すると称号＆調味料がもらえる"),
                            "cook",
                            "FuguCooking"));

    private static final List<Card> SPEND_CARDS =
            List.of(
                    new Card(
                            19,
                            "BUNDLE",
                            "バックパックで所持枠を拡張",
                            "最優先おすすめ投資",
                            List.of(
                                    "旅商人ポッケ(/shop)で 25,000〜2,500,000コイン",
                                    "採掘・レイド・探索の持ち帰り量が劇的に増える！",
                                    "手持ちで /bag（中身入りはチェストに入らないので注意）"),
                            "shop",
                            "FuguVillagerBridge"),
                    new Card(
                            21,
                            "CHEST_MINECART",
                            "デスキープで死亡ロスト保護",
                            "大事な装備を守る保険",
                            List.of(
                                    "倒れても /deathkeep から預かり装備をコインで回収できる",
                                    "ネザー遠征や高難度モブ戦でも安心して挑める！"),
                            "deathkeep",
                            "FuguPlayerUx"),
                    new Card(
                            23,
                            "BONE",
                            "ペット専用装備で相棒を強化",
                            "頼れる相棒を武装しよう",
                            List.of(
                                    "ペットをShift+右クリック、または /pet で装備メニューを表示",
                                    "ペットに装備を整えて冒険や狩りの頼もしい味方に！"),
                            "pet",
                            "FuguPlayerUx"),
                    new Card(
                            25,
                            "ENDER_CHEST",
                            "高Lvガチャ＆10連一括開封",
                            "最大Lv2048のロマン",
                            List.of(
                                    "/gacha buy で1枚100コイン（1日5枚まで）・天井90連",
                                    "/gacha open10 で所持チケットを最大10連まとめて開封！",
                                    "同じレア9枚を工作台で1ランク上へ合成できる"),
                            "gacha",
                            "FuguGacha"),
                    new Card(
                            28,
                            "ANVIL",
                            "クラフト付加効果リロール",
                            "全12種の装備厳選",
                            List.of(
                                    "/craftlevel で全12種の付加効果をコインで付け直し",
                                    "全体リロール（500〜5,000）とレア維持リロールの2方式",
                                    "高レア装備は闇市ザン査定や /auction でも人気！"),
                            "craftlevel",
                            "FuguCrafting"),
                    new Card(
                            30,
                            "RECOVERY_COMPASS",
                            "魔法の鏡＆ランダムTP",
                            "移動ストレス激減",
                            List.of(
                                    "魔法の鏡（店 50,000 / 使用 1,500）でいつでもホーム帰還",
                                    "未開拓エリア探しは /rtp（2,500コイン / 3分）"),
                            "mirror",
                            "FuguPlayerUx"),
                    new Card(
                            32,
                            "LODESTONE",
                            "レイド入場＆上位装備へ投資",
                            "稼ぐための先行投資",
                            List.of(
                                    "入場料と防具・ポーションを整えて高ティアの /raid へ",
                                    "持ち帰った戦利品が次の資金源になる好循環！"),
                            "raid",
                            "FuguRaid"),
                    new Card(
                            34,
                            "FILLED_MAP",
                            "リアルタイム壁掛け株価ボード",
                            "拠点や広場を取引所に",
                            List.of(
                                    "/kabu board buy で 1×1〜4×4・6×2・2×6 の全5サイズ購入",
                                    "バニラでもチャート＆最新NEWSが常時更新（最大6台/人）",
                                    "右クリックでその銘柄の /kabu 取引画面をすぐ開ける！"),
                            "kabu",
                            "FuguMarket"),
                    new Card(
                            37,
                            "IRON_SHOVEL",
                            "グルメ料理の器具＆調味料＆AI創作",
                            "料理への先行投資",
                            List.of(
                                    "設置型5器具は400〜800C・調味料3種は100〜500C（/cook shop）",
                                    "AI文字創作は30回を超えると100C/回（失敗時は返金）",
                                    "レイドやボス戦の前にはバフ飯を準備しよう"),
                            "cook shop",
                            "FuguCooking"));
}
