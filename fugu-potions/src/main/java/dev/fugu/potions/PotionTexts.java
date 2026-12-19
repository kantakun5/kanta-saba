package dev.fugu.potions;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public final class PotionTexts {
    private PotionTexts() {}

    public static String name(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> "効果2倍ポーション";
            case LOW_GRAVITY -> "低重力ポーション";
            case HIGH_GRAVITY -> "高重力ポーション";
            case SHRINK -> "小さくなるポーション";
            case GROW -> "大きくなるポーション";
            case DEALT_UP -> "与ダメ増ポーション";
            case TAKEN_UP -> "被ダメ増ポーション";
            case FOOD_DOUBLE -> "満腹2倍ポーション";
            case FOOD_HALF -> "満腹半分ポーション";
            case POOP_SMELL -> "うんこ（臭い）";
            case POOP_SLIP -> "うんこ（スリップ）";
            case FOV_WIDE -> "広視野ポーション";
            case FOV_NARROW -> "狭視野ポーション";
            case MAGNET -> "回収マグネットの霊薬";
            case ORE_SONAR -> "鉱脈ソナーの霊薬";
            case MOON_LEAP -> "月面跳躍の霊薬";
            case DASH_WIND -> "疾風ダッシュの霊薬";
            case DECOY_CLONE -> "幻影デコイの霊薬";
            case RAINBOW_AURA -> "虹色オーラの霊薬";
            case TITAN_REACH -> "巨人の手の霊薬";
            case FEATHER_STEP -> "氷上疾走の霊薬";
            case DOUBLE_XP -> "知恵の霊薬";
            case MYSTERY_BREW -> "禁断の闇鍋ポーション";
            case BOSS_SLAYER_GUARD -> "王殺しの守り";
            case BOSS_SLAYER_FOCUS -> "王殺しの集中";
            case BOSS_SLAYER_PURGE -> "王殺しの浄化";
            case ABYSS_ELIXIR -> "深淵の霊薬";
        };
    }

    public static String loreFirst(PotionKind kind) {
        return loreFirst(kind, PotionTuning.defaults());
    }

    public static String loreFirst(PotionKind kind, PotionTuning tuning) {
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        return switch (kind) {
            case AMPLIFY -> "付いている効果を1段強める（悪いのも）";
            case LOW_GRAVITY -> "ジャンプが高く、落下がゆっくり";
            case HIGH_GRAVITY -> "ジャンプが低く、落下が速い";
            case SHRINK -> shrinkLore(use);
            case GROW -> "体が" + timesLabel(use.growScale()) + "くらいに大きくなる";
            case DEALT_UP -> "与えるダメージが" + percentUp(use.dealtMultiplier()) + "増える";
            case TAKEN_UP -> "受けるダメージが" + percentUp(use.takenMultiplier()) + "増える";
            case FOOD_DOUBLE -> "食べたときの満腹度の回復が2倍";
            case FOOD_HALF -> "食べたときの満腹度の回復が半分";
            case POOP_SMELL -> "体から臭いパーティクルが出る（害なし）";
            case POOP_SLIP -> "足元が滑って、止まりにくい";
            case FOV_WIDE -> "視野が広がる。遠くまで見やすい";
            case FOV_NARROW -> "視野が狭まる。遠くが見えにくい";
            case MAGNET -> "半径8mのドロップを足元へ穏やかに吸い寄せ";
            case ORE_SONAR -> "4秒ごとに半径12mの最寄り希少鉱石を案内";
            case MOON_LEAP -> "跳躍力を大きく高め、落下安全距離+12m";
            case DASH_WIND -> "移動+25%・段差越え＆スニーク右クリックで疾風";
            case DECOY_CLONE -> "5秒間透明化し、光る幻影へ通常モブを誘導";
            case RAINBOW_AURA -> "足元と背後に7色オーラ軌跡＆幸運+1";
            case TITAN_REACH -> "ブロック設置・採掘リーチ+2.5m（攻撃距離不変）";
            case FEATHER_STEP -> "水面を走ると2秒だけ安全な一時氷床を展開";
            case DOUBLE_XP -> "経験値オーブの獲得量が1.5倍（上限+" + use.doubleXpExtraCap() + "）";
            case MYSTERY_BREW -> "他22種からランダムに2つの効果が同時発動";
            case BOSS_SLAYER_GUARD -> "ボスからの被ダメージ -8%（対ボス限定）";
            case BOSS_SLAYER_FOCUS -> "ボスへの与ダメージ +5%（対ボス限定）";
            case BOSS_SLAYER_PURGE -> "ボスの状態異常時間 -30%（対ボス限定）";
            case ABYSS_ELIXIR -> "ボスからの被ダメージ -6%／ボスへの与ダメージ +3%（対ボス限定）";
        };
    }

    public static String loreSecond(PotionKind kind) {
        return loreSecond(kind, PotionTuning.defaults());
    }

    public static String loreSecond(PotionKind kind, PotionTuning tuning) {
        PotionTuning use = tuning == null ? PotionTuning.defaults() : tuning;
        int seconds = use.durationSeconds(kind);
        return switch (kind) {
            case AMPLIFY -> seconds + "秒。そのあと元の強さに戻る";
            case LOW_GRAVITY -> seconds + "秒・天井に頭をぶつけやすい";
            case HIGH_GRAVITY -> seconds + "秒・高所からの落下は痛い";
            case SHRINK -> seconds + "秒・切れると元の大きさに戻る";
            case GROW -> seconds + "秒・頭上が狭いと飲めない";
            case DEALT_UP -> seconds + "秒・ボスには" + percentUp(use.dealtBossMultiplier()) + "まで";
            case TAKEN_UP -> seconds + "秒・デバフ。HPに注意";
            case FOOD_DOUBLE -> seconds + "秒・増える分は1食+" + use.foodDoubleExtraCap() + "まで";
            case FOOD_HALF -> seconds + "秒・腹持ちが悪くなる";
            case POOP_SMELL -> seconds + "秒・ほかの人にも見える";
            case POOP_SLIP -> seconds + "秒・崖から落ちても死なない";
            case FOV_WIDE -> seconds + "秒・FOV演出オフで見た目だけ止まる";
            case FOV_NARROW -> seconds + "秒・視野の変化では切れない";
            case MAGNET -> seconds + "秒・他人のピックアップ遅延中アイテムは除外";
            case ORE_SONAR -> seconds + "秒・方位＆距離をActionBarと粒子で表示";
            case MOON_LEAP -> seconds + "秒・天井や高所からの落ちすぎに注意";
            case DASH_WIND -> seconds + "秒・クールダウン4秒・壁抜けしない安全設計";
            case DECOY_CLONE -> seconds + "秒・ボスや飼い慣らし済みモブは対象外";
            case RAINBOW_AURA -> seconds + "秒・街歩きやスクショ映えにおすすめ";
            case TITAN_REACH -> seconds + "秒・高所建築や整地作業に便利";
            case FEATHER_STEP -> seconds + "秒・元が水源のみ一時変換（レイド無効）";
            case DOUBLE_XP -> seconds + "秒・1オーブあたり最大+" + use.doubleXpExtraCap() + "まで";
            case MYSTERY_BREW -> seconds + "秒・何が起きるかはお楽しみ";
            case BOSS_SLAYER_GUARD, BOSS_SLAYER_FOCUS, BOSS_SLAYER_PURGE, ABYSS_ELIXIR ->
                    seconds + "秒・王殺し系は同時に1本のみ";
        };
    }

    public static int liquidRgb(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> 0xC2368F;
            case LOW_GRAVITY -> 0x8ED8FF;
            case HIGH_GRAVITY -> 0x1F3F66;
            case SHRINK -> 0xB5E65A;
            case GROW -> 0x1D6B2F;
            case DEALT_UP -> 0xE8382F;
            case TAKEN_UP -> 0x7F1D1D;
            case FOOD_DOUBLE -> 0xF5A623;
            case FOOD_HALF -> 0xF3E7A1;
            case POOP_SMELL -> 0x6E5A1E;
            case POOP_SLIP -> 0x8F7458;
            case FOV_WIDE -> 0xF2F6F8;
            case FOV_NARROW -> 0x4B2A7B;
            case MAGNET -> 0xE84118;
            case ORE_SONAR -> 0x19B5FE;
            case MOON_LEAP -> 0xD6E4FF;
            case DASH_WIND -> 0x7BED9F;
            case DECOY_CLONE -> 0xA29BFE;
            case RAINBOW_AURA -> 0xFF77E9;
            case TITAN_REACH -> 0xD97736;
            case FEATHER_STEP -> 0x74B9FF;
            case DOUBLE_XP -> 0x2E86DE;
            case MYSTERY_BREW -> 0x6C2DC7;
            case BOSS_SLAYER_GUARD -> 0x7A5C2E;
            case BOSS_SLAYER_FOCUS -> 0xB03A2E;
            case BOSS_SLAYER_PURGE -> 0x3E7CB1;
            case ABYSS_ELIXIR -> 0x3B2A5E;
        };
    }

    public static String shortName(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> "効果2倍";
            case LOW_GRAVITY -> "低重力";
            case HIGH_GRAVITY -> "高重力";
            case SHRINK -> "小さくなる";
            case GROW -> "大きくなる";
            case DEALT_UP -> "与ダメ増";
            case TAKEN_UP -> "被ダメ増";
            case FOOD_DOUBLE -> "満腹2倍";
            case FOOD_HALF -> "満腹半分";
            case POOP_SMELL -> "うんこ（臭い）";
            case POOP_SLIP -> "うんこ（スリップ）";
            case FOV_WIDE -> "広視野";
            case FOV_NARROW -> "狭視野";
            case MAGNET -> "回収マグネット";
            case ORE_SONAR -> "鉱脈ソナー";
            case MOON_LEAP -> "月面跳躍";
            case DASH_WIND -> "疾風ダッシュ";
            case DECOY_CLONE -> "幻影デコイ";
            case RAINBOW_AURA -> "虹色オーラ";
            case TITAN_REACH -> "巨人の手";
            case FEATHER_STEP -> "氷上疾走";
            case DOUBLE_XP -> "知恵";
            case MYSTERY_BREW -> "禁断の闇鍋";
            case BOSS_SLAYER_GUARD -> "王殺しの守り";
            case BOSS_SLAYER_FOCUS -> "王殺しの集中";
            case BOSS_SLAYER_PURGE -> "王殺しの浄化";
            case ABYSS_ELIXIR -> "深淵";
        };
    }

    public static String drank(PotionKind kind) {
        return drank(kind, PotionTuning.defaults().durationSeconds(kind));
    }

    public static String drank(PotionKind kind, int seconds) {
        return switch (kind) {
            case AMPLIFY -> "効果2倍：付いている効果が1段強まった（" + seconds + "秒）";
            case LOW_GRAVITY -> "低重力になった（" + seconds + "秒）";
            case HIGH_GRAVITY -> "高重力になった（" + seconds + "秒）";
            case SHRINK -> "小さくなった（" + seconds + "秒）";
            case GROW -> "大きくなった（" + seconds + "秒）";
            case DEALT_UP -> "与ダメ増になった（" + seconds + "秒）";
            case TAKEN_UP -> "被ダメ増になった（" + seconds + "秒）";
            case FOOD_DOUBLE -> "満腹2倍になった（" + seconds + "秒）";
            case FOOD_HALF -> "満腹半分になった（" + seconds + "秒）";
            case POOP_SMELL -> "臭いパーティクルが出はじめた（" + seconds + "秒）";
            case POOP_SLIP -> "足元が滑るようになった（" + seconds + "秒）";
            case FOV_WIDE -> "広視野になった（" + seconds + "秒）";
            case FOV_NARROW -> "狭視野になった（" + seconds + "秒）";
            case MAGNET -> "回収マグネットが発動した（" + seconds + "秒）";
            case ORE_SONAR -> "鉱脈ソナーが発動した（" + seconds + "秒）";
            case MOON_LEAP -> "月面跳躍になった（" + seconds + "秒）";
            case DASH_WIND -> "疾風ダッシュになった（" + seconds + "秒）";
            case DECOY_CLONE -> "幻影デコイを展開した（" + seconds + "秒）";
            case RAINBOW_AURA -> "虹色オーラをまとった（" + seconds + "秒）";
            case TITAN_REACH -> "巨人の手になった（" + seconds + "秒）";
            case FEATHER_STEP -> "氷上疾走になった（" + seconds + "秒）";
            case DOUBLE_XP -> "知恵の霊薬が発動した（" + seconds + "秒）";
            case MYSTERY_BREW -> "禁断の闇鍋が弾けた（" + seconds + "秒）";
            case BOSS_SLAYER_GUARD -> "王殺しの守りが発動した（" + seconds + "秒）";
            case BOSS_SLAYER_FOCUS -> "王殺しの集中が発動した（" + seconds + "秒）";
            case BOSS_SLAYER_PURGE -> "王殺しの浄化が発動した（" + seconds + "秒）";
            case ABYSS_ELIXIR -> "深淵の霊薬が発動した（" + seconds + "秒）";
        };
    }

    public static String expired(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> "効果2倍が切れた。元の強さに戻った";
            case LOW_GRAVITY -> "低重力が切れた";
            case HIGH_GRAVITY -> "高重力が切れた";
            case SHRINK, GROW -> "元の大きさに戻った";
            case DEALT_UP -> "与ダメ増が切れた";
            case TAKEN_UP -> "被ダメ増が切れた";
            case FOOD_DOUBLE -> "満腹2倍が切れた";
            case FOOD_HALF -> "満腹半分が切れた";
            case POOP_SMELL -> "臭いパーティクルが止まった";
            case POOP_SLIP -> "足元の滑りが止まった";
            case FOV_WIDE -> "広視野が切れた。視野が元に戻った";
            case FOV_NARROW -> "狭視野が切れた。視野が元に戻った";
            case MAGNET -> "回収マグネットが切れた";
            case ORE_SONAR -> "鉱脈ソナーが切れた";
            case MOON_LEAP -> "月面跳躍が切れた";
            case DASH_WIND -> "疾風ダッシュが切れた";
            case DECOY_CLONE -> "幻影デコイが切れた";
            case RAINBOW_AURA -> "虹色オーラが消えた";
            case TITAN_REACH -> "巨人の手が切れた";
            case FEATHER_STEP -> "氷上疾走が切れた";
            case DOUBLE_XP -> "知恵の霊薬が切れた";
            case MYSTERY_BREW -> "禁断の闇鍋が落ち着いた";
            case BOSS_SLAYER_GUARD -> "王殺しの守りが切れた";
            case BOSS_SLAYER_FOCUS -> "王殺しの集中が切れた";
            case BOSS_SLAYER_PURGE -> "王殺しの浄化が切れた";
            case ABYSS_ELIXIR -> "深淵の霊薬が切れた";
        };
    }

    public static String refreshed(PotionKind kind) {
        return refreshed(kind, PotionTuning.defaults().durationSeconds(kind));
    }

    public static String refreshed(PotionKind kind, int seconds) {
        return switch (kind) {
            case AMPLIFY -> "効果2倍：時間が延びた（" + seconds + "秒）";
            case LOW_GRAVITY -> "低重力：かけ直し（" + seconds + "秒）";
            case HIGH_GRAVITY -> "高重力：かけ直し（" + seconds + "秒）";
            case SHRINK -> "小さくなる：かけ直し（" + seconds + "秒）";
            case GROW -> "大きくなる：かけ直し（" + seconds + "秒）";
            case DEALT_UP -> "与ダメ増：かけ直し（" + seconds + "秒）";
            case TAKEN_UP -> "被ダメ増：かけ直し（" + seconds + "秒）";
            case FOOD_DOUBLE -> "満腹2倍：かけ直し（" + seconds + "秒）";
            case FOOD_HALF -> "満腹半分：かけ直し（" + seconds + "秒）";
            case POOP_SMELL -> "うんこ（臭い）：かけ直し（" + seconds + "秒）";
            case POOP_SLIP -> "うんこ（スリップ）：かけ直し（" + seconds + "秒）";
            case FOV_WIDE -> "広視野：かけ直し（" + seconds + "秒）";
            case FOV_NARROW -> "狭視野：かけ直し（" + seconds + "秒）";
            case MAGNET -> "回収マグネット：かけ直し（" + seconds + "秒）";
            case ORE_SONAR -> "鉱脈ソナー：かけ直し（" + seconds + "秒）";
            case MOON_LEAP -> "月面跳躍：かけ直し（" + seconds + "秒）";
            case DASH_WIND -> "疾風ダッシュ：かけ直し（" + seconds + "秒）";
            case DECOY_CLONE -> "幻影デコイ：かけ直し（" + seconds + "秒）";
            case RAINBOW_AURA -> "虹色オーラ：かけ直し（" + seconds + "秒）";
            case TITAN_REACH -> "巨人の手：かけ直し（" + seconds + "秒）";
            case FEATHER_STEP -> "氷上疾走：かけ直し（" + seconds + "秒）";
            case DOUBLE_XP -> "知恵：かけ直し（" + seconds + "秒）";
            case MYSTERY_BREW -> "禁断の闇鍋：かけ直し（" + seconds + "秒）";
            case BOSS_SLAYER_GUARD -> "王殺しの守り：かけ直し（" + seconds + "秒）";
            case BOSS_SLAYER_FOCUS -> "王殺しの集中：かけ直し（" + seconds + "秒）";
            case BOSS_SLAYER_PURGE -> "王殺しの浄化：かけ直し（" + seconds + "秒）";
            case ABYSS_ELIXIR -> "深淵の霊薬：かけ直し（" + seconds + "秒）";
        };
    }

    public static String overwritten(PotionKind applied, PotionKind removed) {
        return overwritten(applied, removed, PotionTuning.defaults().durationSeconds(applied));
    }

    public static String overwritten(PotionKind applied, PotionKind removed, int seconds) {
        return switch (applied) {
            case LOW_GRAVITY -> "高重力の効果を上書き。低重力になった（" + seconds + "秒）";
            case HIGH_GRAVITY -> "低重力の効果を上書き。高重力になった（" + seconds + "秒）";
            case SHRINK -> "大きくなるの効果を上書き。小さくなった（" + seconds + "秒）";
            case GROW -> "小さくなるの効果を上書き。大きくなった（" + seconds + "秒）";
            case DEALT_UP -> "被ダメ増の効果を上書き。与ダメ増になった（" + seconds + "秒）";
            case TAKEN_UP -> "与ダメ増の効果を上書き。被ダメ増になった（" + seconds + "秒）";
            case FOOD_DOUBLE -> "満腹半分の効果を上書き。満腹2倍になった（" + seconds + "秒）";
            case FOOD_HALF -> "満腹2倍の効果を上書き。満腹半分になった（" + seconds + "秒）";
            case FOV_WIDE -> "狭視野の効果を上書き。広視野になった（" + seconds + "秒）";
            case FOV_NARROW -> "広視野の効果を上書き。狭視野になった（" + seconds + "秒）";
            case AMPLIFY,
                    POOP_SMELL,
                    POOP_SLIP,
                    MAGNET,
                    ORE_SONAR,
                    MOON_LEAP,
                    DASH_WIND,
                    DECOY_CLONE,
                    RAINBOW_AURA,
                    TITAN_REACH,
                    FEATHER_STEP,
                    DOUBLE_XP,
                    MYSTERY_BREW,
                    BOSS_SLAYER_GUARD,
                    BOSS_SLAYER_FOCUS,
                    BOSS_SLAYER_PURGE,
                    ABYSS_ELIXIR -> drank(applied, seconds);
        };
    }

    public static final String FOV_EFFECT_OFF = "（演出オフ中）";

    public static String withFovEffectOff(String text) {
        if (text == null || text.isEmpty() || text.endsWith(FOV_EFFECT_OFF)) {
            return text;
        }
        return text + FOV_EFFECT_OFF;
    }

    public static String unusable(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> "強められる効果がない（上限含む）。ポーションは減らない";
            case GROW -> "狭すぎて大きくなれない。頭上を空けてから飲んで（ポーションは減らない）";
            default -> null;
        };
    }

    public static String milk(List<PotionKind> kinds) {
        return "牛乳で解除：" + labels(kinds);
    }

    public static String gave(String player, PotionKind kind, int count) {
        return player + " に" + name(kind) + " ×" + count + " を渡しました";
    }

    public static String received(PotionKind kind, int count) {
        return name(kind) + " ×" + count + " をインベントリに入れました";
    }

    public static String inventoryFull(String player) {
        return player + " の持ち物がいっぱい。1 個は渡せなかった";
    }

    public static String playerMissing() {
        return "プレイヤーが見つかりません";
    }

    public static String concentratedLore(int concentratedSeconds) {
        return "濃縮：効果時間 +30%（" + concentratedSeconds + "秒）";
    }

    public static String mysteryTriggered(PotionKind first, PotionKind second) {
        return "禁断の闇鍋発動：" + shortName(first) + " ＋ " + shortName(second);
    }

    public static String cauldronName() {
        return "禁断の錬金炉";
    }

    public static String unknownKind() {
        // 王殺し霊薬は解禁ゲート配下のため、通常の一覧には出さない（従来 23 種のみ列挙）。
        StringBuilder ids = new StringBuilder();
        for (PotionKind kind : PotionKind.values()) {
            if (kind.isBossPrep()) {
                continue;
            }
            if (!ids.isEmpty()) {
                ids.append(", ");
            }
            ids.append(kind.id());
        }
        return "種類が不正です。使えるのは " + ids;
    }

    public static String badCount() {
        return "個数は 1 以上の半角数字で";
    }

    public static String giveUsage() {
        return "使い方: /fugupotion give <player> <種類> [個数]";
    }

    public static String clearUsage() {
        return "使い方: /fugupotion clear <player>";
    }

    public static String clearedSender(String player, List<PotionKind> kinds) {
        return player + " の効果を解除しました（" + labels(kinds) + "）";
    }

    public static String clearedNone(String player) {
        return player + " に解除する効果はありません";
    }

    public static String clearedTarget(List<PotionKind> kinds) {
        return "運営が効果を解除しました：" + labels(kinds);
    }

    public static String noPermission() {
        return "権限がありません";
    }

    public static List<PotionKind> ordered(Collection<PotionKind> kinds) {
        ArrayList<PotionKind> out = new ArrayList<>();
        if (kinds == null) {
            return out;
        }
        for (PotionKind kind : PotionKind.values()) {
            if (kinds.contains(kind)) {
                out.add(kind);
            }
        }
        return out;
    }

    private static String shrinkLore(PotionTuning tuning) {
        double times = 1.0d + tuning.shrinkScale();
        if (Math.abs(times - 0.5d) < 1.0e-9) {
            return "体が半分くらいの大きさになる";
        }
        return "体が" + timesLabel(tuning.shrinkScale()) + "くらいの大きさになる";
    }

    private static String percentUp(double multiplier) {
        return Math.round((multiplier - 1.0d) * 100.0d) + "%";
    }

    private static String timesLabel(double addedScale) {
        double times = 1.0d + addedScale;
        if (Math.abs(times - Math.rint(times)) < 1.0e-9) {
            return ((long) Math.rint(times)) + "倍";
        }
        String text = Double.toString(times);
        if (text.endsWith(".0")) {
            text = text.substring(0, text.length() - 2);
        }
        return text + "倍";
    }

    public static String labels(List<PotionKind> kinds) {
        StringBuilder out = new StringBuilder();
        if (kinds == null) {
            return "";
        }
        for (PotionKind kind : kinds) {
            if (!out.isEmpty()) {
                out.append('、');
            }
            out.append(shortName(kind));
        }
        return out.toString();
    }
}
