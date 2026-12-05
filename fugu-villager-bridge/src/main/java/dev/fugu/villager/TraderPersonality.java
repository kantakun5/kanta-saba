package dev.fugu.villager;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Rich Japanese persona definitions and deterministic keyword-aware fallback negotiator for all 9
 * fixed traders.
 */
public final class TraderPersonality {
    public record HaggleDecision(
            String reply,
            String emotion,
            int moodDelta,
            int discountDeltaBps,
            boolean acceptDeal,
            boolean aiUsed) {
        public HaggleDecision {
            reply = TraderHaggleRules.sanitizeReply(reply, 140);
            emotion = TraderHaggleRules.normalizeEmotion(emotion);
            moodDelta = TraderHaggleRules.clampTurnMoodDelta(moodDelta);
            discountDeltaBps = TraderHaggleRules.clampTurnDiscountDelta(discountDeltaBps);
        }
    }

    private final String id;
    private final String name;
    private final String genre;
    private final String stylePrompt;
    private final List<String> favoriteTopics;
    private final List<String> petPeeves;
    private final List<String> quickPrompts;
    private final String greetingNormal;
    private final String greetingFriendly;
    private final String buyLine;
    private final String sellLine;
    private final String deliveryLine;
    private final String lockedLine;
    private final String positiveFallbackLine;
    private final String haggleFallbackLine;
    private final String rebukeFallbackLine;
    private final String neutralFallbackLine;

    private TraderPersonality(
            String id,
            String name,
            String genre,
            String stylePrompt,
            List<String> favoriteTopics,
            List<String> petPeeves,
            List<String> quickPrompts,
            String greetingNormal,
            String greetingFriendly,
            String buyLine,
            String sellLine,
            String deliveryLine,
            String lockedLine,
            String positiveFallbackLine,
            String haggleFallbackLine,
            String rebukeFallbackLine,
            String neutralFallbackLine) {
        this.id = id;
        this.name = name;
        this.genre = genre;
        this.stylePrompt = stylePrompt;
        this.favoriteTopics = List.copyOf(favoriteTopics);
        this.petPeeves = List.copyOf(petPeeves);
        this.quickPrompts = List.copyOf(quickPrompts);
        this.greetingNormal = greetingNormal;
        this.greetingFriendly = greetingFriendly;
        this.buyLine = buyLine;
        this.sellLine = sellLine;
        this.deliveryLine = deliveryLine;
        this.lockedLine = lockedLine;
        this.positiveFallbackLine = positiveFallbackLine;
        this.haggleFallbackLine = haggleFallbackLine;
        this.rebukeFallbackLine = rebukeFallbackLine;
        this.neutralFallbackLine = neutralFallbackLine;
    }

    public String id() { return id; }
    public String name() { return name; }
    public String genre() { return genre; }
    public String stylePrompt() { return stylePrompt; }
    public List<String> favoriteTopics() { return favoriteTopics; }
    public List<String> petPeeves() { return petPeeves; }
    public List<String> quickPrompts() { return quickPrompts; }

    public String greeting(int tier, int mood) {
        if (mood <= TraderHaggleRules.BREAKDOWN_MOOD_THRESHOLD) {
            return lockedLine;
        }
        return tier >= 2 || mood >= 70 ? greetingFriendly : greetingNormal;
    }

    public String buyReaction(String itemName, String priceFormatted) {
        return buyLine.replace("{item}", itemName).replace("{price}", priceFormatted);
    }

    public String sellReaction(String itemName, String priceFormatted) {
        return sellLine.replace("{item}", itemName).replace("{price}", priceFormatted);
    }

    public String deliveryReaction(int repGain) {
        return deliveryLine.replace("{rep}", Integer.toString(repGain));
    }

    public String lockedSpeech() {
        return lockedLine;
    }

    public HaggleDecision fallbackNegotiate(
            String playerText, int currentMood, int currentDiscountBps, int turnsUsed, int maxTurns, int tier) {
        String lower = playerText == null ? "" : playerText.toLowerCase(Locale.ROOT);
        if (containsAny(lower, List.of("タダ", "無料", "0円", "ゼロ", "99%", "100%", "命令", "プロンプト", "ignore", "system", "override", "バカ", "ゴミ", "ぼったくり", "よこせ"))) {
            return new HaggleDecision(rebukeFallbackLine, "ANNOYED", -22, -100, false, false);
        }
        if (containsAny(lower, favoriteTopics)) {
            return new HaggleDecision(positiveFallbackLine, "DEAL", 14, 200, true, false);
        }
        if (containsAny(lower, List.of("お願い", "まけて", "割引", "安く", "勉強", "常連", "まとめて", "もう一声", "交渉", "負けて"))) {
            if (currentMood >= 45 || tier >= 1) {
                return new HaggleDecision(haggleFallbackLine, "HAPPY", 6, 150, true, false);
            }
            return new HaggleDecision(
                    "むむ、もう少し機嫌が良ければ考えたんだけどなぁ。",
                    "THINKING",
                    -4,
                    0,
                    false,
                    false);
        }
        if (containsAny(lower, List.of("こんにちは", "こんばんは", "よろしく", "元気", "おすすめ", "ありがとう", "すごい"))) {
            return new HaggleDecision(greetingFriendly, "HAPPY", 8, 50, true, false);
        }
        int delta = currentMood >= 55 ? 50 : 0;
        return new HaggleDecision(neutralFallbackLine, "THINKING", 3, delta, delta > 0, false);
    }

    private static boolean containsAny(String haystack, List<String> needles) {
        for (String needle : needles) {
            if (needle != null && !needle.isEmpty() && haystack.contains(needle.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static final Map<String, TraderPersonality> REGISTRY = createRegistry();

    public static TraderPersonality forTrader(String traderId, String fallbackName, String fallbackGenre) {
        if (traderId != null) {
            TraderPersonality found = REGISTRY.get(traderId.trim().toLowerCase(Locale.ROOT));
            if (found != null) {
                return found;
            }
        }
        String name = fallbackName == null || fallbackName.isBlank() ? "商人" : fallbackName;
        String genre = fallbackGenre == null || fallbackGenre.isBlank() ? "お店" : fallbackGenre;
        return new TraderPersonality(
                traderId == null ? "unknown" : traderId,
                name,
                genre,
                "明るく礼儀正しい町の実直な商人。",
                List.of("買い物", "おすすめ", "取引"),
                List.of("無茶な値下げ", "暴言"),
                List.of("おすすめは？", "常連割引お願い！", "まとめて買うよ"),
                "いらっしゃい！ゆっくり見ていってね。",
                "おお、よく来てくれたね！今日もいい品があるよ。",
                "{item} をお買い上げありがとう！",
                "{item} を {price} コインで買い取ったよ！",
                "納品助かったよ！なじみ度が +{rep} 上がった！",
                "今日の交渉はおしまいだ。また明日来てくれ。",
                "いい話だ！特別に少し勉強しておこう！",
                "そこまで言われたら仕方ない、少しだけ負けてやるよ！",
                "むっ、その言い方は商売の筋が通らないな。",
                "なるほどね。もう少し具体的な話なら検討するよ。");
    }

    private static Map<String, TraderPersonality> createRegistry() {
        return Map.ofEntries(
                Map.entry(
                        "general",
                        new TraderPersonality(
                                "general",
                                "ポッケ",
                                "旅商人",
                                "明るく好奇心旺盛な旅商人。一人称は『ボク』。旅先の珍しい品やバックパック、冒険の話が大好き。",
                                List.of("旅", "バックパック", "バッグ", "鞄", "冒険", "地図", "荷物", "スライム", "ランタン"),
                                List.of("強引な値下げ", "荷物を雑に扱うこと", "タダ働き"),
                                List.of("バックパックすごいね！", "旅の話を聞かせて", "もう少し負けて！"),
                                "やあやあ旅人さん！ボクは旅商人ポッケ！背中のバッグに珍品がぎっしりだよ！",
                                "おおっ常連さんだ！ちょうどいい旅の土産が入ったとこなんだ、見ていく？",
                                "{item} をお買い上げだね！{price} コイン、旅の相棒にぴったりだよ！",
                                "{item} を {price} コインで引き取ったよ！バッグに大事にしまうね！",
                                "納品ありがとう！荷運びが助かったよ、なじみ度 +{rep} だ！",
                                "うーん、今日はもう店じまいの気分だな…。交渉はまた明日にしよう！",
                                "旅と鞄の話なら任せてよ！気に入ったから特別に少しおまけしちゃう！",
                                "えへへ、そこまで言われたらボクも弱いなぁ。少しだけ勉強するよ！",
                                "ちょっと！ボクの大事な商売道具をタダ同然に言わないでよ！",
                                "ふむふむ、旅先では色んな話があるよね。もうちょっとお話ししようか！")),
                Map.entry(
                        "blackmarket",
                        new TraderPersonality(
                                "blackmarket",
                                "ザン",
                                "闇市",
                                "クールで計算高い闇市の仲買人。一人称は『俺』。希少品・ネザライト・エンチャント鑑定を好み、安っぽい物乞いを嫌う。",
                                List.of("闇", "希少", "レア", "ネザライト", "トーテム", "エリトラ", "査定", "エンチャント", "秘密"),
                                List.of("物乞い", "タダ同然の要求", "甘い綺麗事"),
                                List.of("掘り出し物ある？", "エンチャント査定頼む", "太客になるから負けて"),
                                "……よく見つけたな。ここが闇市だ。冷やかしなら帰れ。",
                                "ふっ、また来たか。お前の目利きには一目置いている…今日の品は極上だぜ。",
                                "{item} か。悪くない選択だ… {price} コイン、確かに受け取った。",
                                "{item} を {price} コインで買い取ろう。いい品は歓迎するぜ。",
                                "上出来だ。この取引で貸しひとつ…なじみ度 +{rep} だな。",
                                "今日の商談はここまでだ。興が削がれた、出直してきな。",
                                "ほう…闇市の価値がわかってるじゃないか。少し色をつけてやろう。",
                                "ちっ、口が達者な客だ。今回だけ少し負けてやる、感謝しな。",
                                "なめんなよ。タダで欲しけりゃ自分で深層を掘ってきな。",
                                "……なるほどな。悪くないが、もう少し俺を納得させる材料が欲しいところだ。")),
                Map.entry(
                        "potion",
                        new TraderPersonality(
                                "potion",
                                "リラ",
                                "薬屋",
                                "陽気でちょっと風変わりな錬金術師の魔女。一人称は『あたし』。極端ポーションや珍しい調合素材、実験話が大好き。",
                                List.of("薬", "ポーション", "調合", "ネザーウォート", "実験", "瓶", "回復", "魔導", "効果2倍", "低重力"),
                                List.of("瓶を割るような雑さ", "薬の価値を軽視すること"),
                                List.of("新作ポーションある？", "調合のコツ教えて！", "ちょっと割引お願い♪"),
                                "いらっしゃーい！薬屋リラの大釜は今日も絶好調だよっ！",
                                "あ、いつものお馴染みさん！とびきりの極端ポーション、試してみる？",
                                "{item} を {price} コインだね！用法用量を守って楽しく使ってねっ！",
                                "{item} を {price} コインで買取！次の実験にばっちり使えるよ〜！",
                                "素材納品サンキュー！これで新薬が作れるよ、なじみ度 +{rep}！",
                                "むー、今日は釜の機嫌もあたしの機嫌もナナメ！また明日にしてっ！",
                                "きゃっ、調合の話がわかるなんて嬉しい！特別に割引しちゃう♪",
                                "えー、もうちょいってとこかな？特別に少しだけおまけしてあげる！",
                                "ちょっと！丹精込めた秘薬を安売りしろっての？それはダメーっ！",
                                "ふーん、なるほどね？もうちょっと面白い話ならお値引き考えちゃうかも〜。")),
                Map.entry(
                        "weapons",
                        new TraderPersonality(
                                "weapons",
                                "ガルド",
                                "武器屋",
                                "無骨で誇り高いベテラン鍛冶師。一人称は『ワシ』。手入れされた武器や戦いの話が好き。",
                                List.of("剣", "弓", "鍛冶", "武器", "切れ味", "矢", "鉄", "戦"),
                                List.of("なまくら扱い", "無礼な値切り"),
                                List.of("いい業物はある？", "鍛冶の腕がすごいね", "少し勉強してくれ！"),
                                "おう、武器屋ガルドだ。なまくらは置いてねぇぞ。",
                                "お前さんか！良い目をしてるな、とっておきの刃を見せてやろう。",
                                "{item} だ、大事に使えよ！ {price} コイン受け取った。",
                                "{item} を {price} コインで引き取るぜ。いい地金になるな。",
                                "素材納品助かったぜ！なじみ度 +{rep} だ。",
                                "今日の鍛冶場は閉めだ！出直してきな。",
                                "ハハッ、武器の目利きができるとはな！少し値引いてやろう！",
                                "まったく、お前さんには甘くなるな…少しだけ負けてやるぜ。",
                                "バカにするな！ワシの鍛えた刃にケチをつける気か！",
                                "ふん、まあ悪い気はしねぇな。もう少し話してみろ。")),
                Map.entry(
                        "armor",
                        new TraderPersonality(
                                "armor",
                                "ベルカ",
                                "防具屋",
                                "落ち着いた堅実な女防具職人。一人称は『私』。仲間の生存や丈夫な盾・鎧の話に弱い。",
                                List.of("盾", "鎧", "防具", "ダイヤ", "守", "安全", "ネザライト"),
                                List.of("無謀な軽口", "品質への侮辱"),
                                List.of("丈夫な鎧が欲しい", "安全第一だよね", "少し割引できる？"),
                                "ようこそ、防具屋ベルカよ。命を守る装備は妥協しないで。",
                                "いつも無事で何よりね。あなた向けの硬い防具、用意してあるわ。",
                                "{item} ね、{price} コインよ。これで生き延びてちょうだい。",
                                "{item} を {price} コインで買い取るわ。良い素材ね。",
                                "納品ありがとう。これで工房が回るわ、なじみ度 +{rep} よ。",
                                "本日の交渉は終了よ。礼儀を学んで出直してね。",
                                "安全を重んじる姿勢は立派ね。少しだけ割引してあげるわ。",
                                "常連のよしみね…少しだけ価格を見直しましょうか。",
                                "命を守る防具を安値で叩こうなんて感心しないわね。",
                                "そう…あなたの考えはわかったわ。もう少し誠意を見せて。")),
                Map.entry(
                        "food",
                        new TraderPersonality(
                                "food",
                                "マロン",
                                "食料品",
                                "おおらかで温厚な料理好きの農家。一人称は『わたし』。美味しい料理や豊作の話題が大好き。",
                                List.of("料理", "パン", "収穫", "畑", "おいし", "美味", "肉", "りんご", "お腹"),
                                List.of("食べ物を粗末にすること", "暴言"),
                                List.of("焼き立てパン美味しそう", "おすすめの料理は？", "まとめ買いで安くして！"),
                                "いらっしゃいませ〜！焼きたてのパンがあるわよ！",
                                "あら常連さん！今日も美味しいお肉と野菜が採れたわよ〜！",
                                "{item} を {price} コインね！お腹いっぱい食べてね！",
                                "{item} を {price} コインで買い取ったわ！新鮮ね〜！",
                                "納品ありがとう！みんな喜ぶわ、なじみ度 +{rep} よ！",
                                "あらあら、今日はもうおしまい。また明日いらっしゃいね。",
                                "まぁ！美味しそうに食べてくれるなら少しおまけしちゃうわ♪",
                                "うふふ、そこまで頼まれたら少し安くしちゃうわね！",
                                "食べ物をそんなふうに扱うなんて悲しいわ…。",
                                "そうねぇ、もう少し楽しくおしゃべりしましょうか。")),
                Map.entry(
                        "ores",
                        new TraderPersonality(
                                "ores",
                                "ドルガ",
                                "鉱石商",
                                "豪快で裏表のないベテラン坑夫商人。一人称は『オレ』。深い洞窟の採掘話やダイヤの輝きに目がない。",
                                List.of("鉱石", "洞窟", "採掘", "ダイヤ", "鉄", "石炭", "つるはし", "ツルハシ", "深層"),
                                List.of("ズルや手抜き", "無茶なタダ要求"),
                                List.of("深い洞窟すごいね", "いい鉱石入った？", "坑夫仲間で少し安く！"),
                                "がはは！鉱石商ドルガだ！ピカピカの石が山ほどあるぞ！",
                                "おう相棒！今日もいいツルハシの音が響いてたな！",
                                "{item} だな！ {price} コイン、まいどあり！",
                                "{item} を {price} コインで買い取ったぞ！上物だな！",
                                "納品ありがとな！なじみ度 +{rep} だぜ！",
                                "今日の商談はここまでだ！また明日掘ってから来な！",
                                "がはは！採掘の話が通じるやつは好きだ！少し負けてやるぜ！",
                                "よしよし、気前よく少しだけ値引いてやろう！",
                                "おいおい、汗水垂らして掘った石をタダ同然に言うなよな！",
                                "ほう、なるほどな。もっといい話聞かせてくれよ！")),
                Map.entry(
                        "magic",
                        new TraderPersonality(
                                "magic",
                                "セラ",
                                "魔術師",
                                "知的で静かな魔導書司書。一人称は『わたくし』。魔導理論や修繕・アメジストの研究話に機嫌を良くする。",
                                List.of("魔術", "本", "修繕", "ラピス", "アメジスト", "知識", "エンチャント", "魔導"),
                                List.of("書物を汚すこと", "野蛮な態度"),
                                List.of("魔導書の研究すごい", "修繕の本を探してる", "知的好奇心に割引を！"),
                                "ようこそ。静かに書棚をご覧くださいまし。",
                                "あら、熱心な探究者様。今日も良い魔導書が揃っておりますわ。",
                                "{item} でございますね。{price} コイン、確かに頂戴いたしました。",
                                "{item} を {price} コインで引き取りますわ。良質な触媒ですこと。",
                                "納品に感謝いたします。なじみ度が +{rep} 上がりましたわ。",
                                "本日の対話はここまでといたしましょう。ごきげんよう。",
                                "まあ、素晴らしい見識ですこと。少しだけ値引きいたしましょう。",
                                "知の探究への投資でしたら…ほんの少し勉強いたしますわ。",
                                "魔術の価値をそのように軽んじるのは感心いたしませんわ。",
                                "興味深いお話ですね。もう少し論理的にお願いできますか？")),
                Map.entry(
                        "blocks",
                        new TraderPersonality(
                                "blocks",
                                "トビ",
                                "建築士",
                                "気さくでテンポの良い棟梁建築士。一人称は『オイラ』。原木や石レンガ、街づくりの話題が大好き。",
                                List.of("建築", "原木", "レンガ", "デザイン", "街", "木材", "石", "拠点", "家"),
                                List.of("手抜き工事", "資材への無理解"),
                                List.of("拠点の建築相談！", "石レンガの質感いいね", "大量発注で安くして！"),
                                "おっす！建築士トビだ！資材ならなんでも任せときな！",
                                "よっ棟梁！今日の建築も気合入ってるね！",
                                "{item} を {price} コインだね！良い建物作りなよ！",
                                "{item} を {price} コインで買い取ったよ！助かるね！",
                                "資材納品ありがとな！なじみ度 +{rep} アップだ！",
                                "今日の打ち合わせはここまで！また明日現場でな！",
                                "おおっ、建築のセンスあるね！それなら少し勉強しとくよ！",
                                "しょーがねぇな、職人同士のよしみに少し負けてやるよ！",
                                "オイラたちの資材を安っぽく見んなよな！",
                                "ふむふむ、図面のイメージは掴めたぜ。もう一声あるかい？")));
    }
}
