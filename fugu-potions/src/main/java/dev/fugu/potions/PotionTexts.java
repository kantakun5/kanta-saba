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
        };
    }

    public static String loreFirst(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> "付いている効果を1段強める（悪いのも）";
            case LOW_GRAVITY -> "ジャンプが高く、落下がゆっくり";
            case HIGH_GRAVITY -> "ジャンプが低く、落下が速い";
            case SHRINK -> "体が半分くらいの大きさになる";
            case GROW -> "体が1.5倍くらいに大きくなる";
            case DEALT_UP -> "与えるダメージが40%増える";
            case TAKEN_UP -> "受けるダメージが40%増える";
            case FOOD_DOUBLE -> "食べたときの満腹度の回復が2倍";
            case FOOD_HALF -> "食べたときの満腹度の回復が半分";
            case POOP_SMELL -> "体から臭いパーティクルが出る（害なし）";
            case POOP_SLIP -> "足元が滑って、止まりにくい";
            case FOV_WIDE -> "視野が広がる。遠くまで見やすい";
            case FOV_NARROW -> "視野が狭まる。遠くが見えにくい";
        };
    }

    public static String loreSecond(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> "60秒。そのあと元の強さに戻る";
            case LOW_GRAVITY -> "60秒・天井に頭をぶつけやすい";
            case HIGH_GRAVITY -> "60秒・高所からの落下は痛い";
            case SHRINK -> "45秒・切れると元の大きさに戻る";
            case GROW -> "45秒・頭上が狭いと飲めない";
            case DEALT_UP -> "30秒・ボスには20%まで";
            case TAKEN_UP -> "30秒・デバフ。HPに注意";
            case FOOD_DOUBLE -> "90秒・増える分は1食+8まで";
            case FOOD_HALF -> "90秒・腹持ちが悪くなる";
            case POOP_SMELL -> "45秒・ほかの人にも見える";
            case POOP_SLIP -> "30秒・崖から落ちても死なない";
            case FOV_WIDE -> "45秒・設定で演出を切れる";
            case FOV_NARROW -> "45秒・設定で演出を切れる";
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
        };
    }

    public static String drank(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> "効果2倍：付いている効果が1段強まった（60秒）";
            case LOW_GRAVITY -> "低重力になった（60秒）";
            case HIGH_GRAVITY -> "高重力になった（60秒）";
            case SHRINK -> "小さくなった（45秒）";
            case GROW -> "大きくなった（45秒）";
            case DEALT_UP -> "与ダメ増になった（30秒）";
            case TAKEN_UP -> "被ダメ増になった（30秒）";
            case FOOD_DOUBLE -> "満腹2倍になった（90秒）";
            case FOOD_HALF -> "満腹半分になった（90秒）";
            case POOP_SMELL -> "臭いパーティクルが出はじめた（45秒）";
            case POOP_SLIP -> "足元が滑るようになった（30秒）";
            case FOV_WIDE -> "広視野になった（45秒）";
            case FOV_NARROW -> "狭視野になった（45秒）";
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
        };
    }

    public static String refreshed(PotionKind kind) {
        return switch (kind) {
            case AMPLIFY -> "効果2倍：さらに1段強まった（60秒）";
            case LOW_GRAVITY -> "低重力：かけ直し（60秒）";
            case HIGH_GRAVITY -> "高重力：かけ直し（60秒）";
            case SHRINK -> "小さくなる：かけ直し（45秒）";
            case GROW -> "大きくなる：かけ直し（45秒）";
            case DEALT_UP -> "与ダメ増：かけ直し（30秒）";
            case TAKEN_UP -> "被ダメ増：かけ直し（30秒）";
            case FOOD_DOUBLE -> "満腹2倍：かけ直し（90秒）";
            case FOOD_HALF -> "満腹半分：かけ直し（90秒）";
            case POOP_SMELL -> "うんこ（臭い）：かけ直し（45秒）";
            case POOP_SLIP -> "うんこ（スリップ）：かけ直し（30秒）";
            case FOV_WIDE -> "広視野：かけ直し（45秒）";
            case FOV_NARROW -> "狭視野：かけ直し（45秒）";
        };
    }

    public static String overwritten(PotionKind applied, PotionKind removed) {
        return switch (applied) {
            case LOW_GRAVITY -> "高重力の効果を上書き。低重力になった（60秒）";
            case HIGH_GRAVITY -> "低重力の効果を上書き。高重力になった（60秒）";
            case SHRINK -> "大きくなるの効果を上書き。小さくなった（45秒）";
            case GROW -> "小さくなるの効果を上書き。大きくなった（45秒）";
            case DEALT_UP -> "被ダメ増の効果を上書き。与ダメ増になった（30秒）";
            case TAKEN_UP -> "与ダメ増の効果を上書き。被ダメ増になった（30秒）";
            case FOOD_DOUBLE -> "満腹半分の効果を上書き。満腹2倍になった（90秒）";
            case FOOD_HALF -> "満腹2倍の効果を上書き。満腹半分になった（90秒）";
            case FOV_WIDE -> "狭視野の効果を上書き。広視野になった（45秒）";
            case FOV_NARROW -> "広視野の効果を上書き。狭視野になった（45秒）";
            case AMPLIFY, POOP_SMELL, POOP_SLIP -> drank(applied);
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

    public static String unknownKind() {
        return "種類が不正です。使えるのは amplify, low_gravity, high_gravity, shrink, grow, dealt_up, taken_up, food_double, food_half, poop_smell, poop_slip, fov_wide, fov_narrow";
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
