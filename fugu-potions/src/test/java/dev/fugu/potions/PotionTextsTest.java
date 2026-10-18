package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;

class PotionTextsTest {
    @Test
    void namesLoreAndMessagesMatchTheCopyTable() {
        assertEquals("効果2倍ポーション", PotionTexts.name(PotionKind.AMPLIFY));
        assertEquals("低重力ポーション", PotionTexts.name(PotionKind.LOW_GRAVITY));
        assertEquals("高重力ポーション", PotionTexts.name(PotionKind.HIGH_GRAVITY));
        assertEquals("小さくなるポーション", PotionTexts.name(PotionKind.SHRINK));
        assertEquals("大きくなるポーション", PotionTexts.name(PotionKind.GROW));
        assertEquals("与ダメ増ポーション", PotionTexts.name(PotionKind.DEALT_UP));
        assertEquals("被ダメ増ポーション", PotionTexts.name(PotionKind.TAKEN_UP));
        assertEquals("満腹2倍ポーション", PotionTexts.name(PotionKind.FOOD_DOUBLE));
        assertEquals("満腹半分ポーション", PotionTexts.name(PotionKind.FOOD_HALF));
        assertEquals("うんこ（臭い）", PotionTexts.name(PotionKind.POOP_SMELL));
        assertEquals("うんこ（スリップ）", PotionTexts.name(PotionKind.POOP_SLIP));
        assertEquals("広視野ポーション", PotionTexts.name(PotionKind.FOV_WIDE));
        assertEquals("狭視野ポーション", PotionTexts.name(PotionKind.FOV_NARROW));

        assertEquals(0xC2368F, PotionTexts.liquidRgb(PotionKind.AMPLIFY));
        assertEquals(0x8ED8FF, PotionTexts.liquidRgb(PotionKind.LOW_GRAVITY));
        assertEquals(0x1F3F66, PotionTexts.liquidRgb(PotionKind.HIGH_GRAVITY));
        assertEquals(0xB5E65A, PotionTexts.liquidRgb(PotionKind.SHRINK));
        assertEquals(0x1D6B2F, PotionTexts.liquidRgb(PotionKind.GROW));
        assertEquals(0xE8382F, PotionTexts.liquidRgb(PotionKind.DEALT_UP));
        assertEquals(0x7F1D1D, PotionTexts.liquidRgb(PotionKind.TAKEN_UP));
        assertEquals(0xF5A623, PotionTexts.liquidRgb(PotionKind.FOOD_DOUBLE));
        assertEquals(0xF3E7A1, PotionTexts.liquidRgb(PotionKind.FOOD_HALF));
        assertEquals(0x6E5A1E, PotionTexts.liquidRgb(PotionKind.POOP_SMELL));
        assertEquals(0x8F7458, PotionTexts.liquidRgb(PotionKind.POOP_SLIP));
        assertEquals(0xF2F6F8, PotionTexts.liquidRgb(PotionKind.FOV_WIDE));
        assertEquals(0x4B2A7B, PotionTexts.liquidRgb(PotionKind.FOV_NARROW));

        assertEquals("付いている効果を1段強める（悪いのも）", PotionTexts.loreFirst(PotionKind.AMPLIFY));
        assertEquals("60秒。そのあと元の強さに戻る", PotionTexts.loreSecond(PotionKind.AMPLIFY));
        assertEquals("ジャンプが高く、落下がゆっくり", PotionTexts.loreFirst(PotionKind.LOW_GRAVITY));
        assertEquals("60秒・天井に頭をぶつけやすい", PotionTexts.loreSecond(PotionKind.LOW_GRAVITY));
        assertEquals("体が1.5倍くらいに大きくなる", PotionTexts.loreFirst(PotionKind.GROW));
        assertEquals("45秒・頭上が狭いと飲めない", PotionTexts.loreSecond(PotionKind.GROW));
        assertEquals("体から臭いパーティクルが出る（害なし）", PotionTexts.loreFirst(PotionKind.POOP_SMELL));
        assertEquals("足元が滑って、止まりにくい", PotionTexts.loreFirst(PotionKind.POOP_SLIP));

        assertEquals("効果2倍：付いている効果が1段強まった（60秒）", PotionTexts.drank(PotionKind.AMPLIFY));
        assertEquals("効果2倍が切れた。元の強さに戻った", PotionTexts.expired(PotionKind.AMPLIFY));
        assertEquals("効果2倍：時間が延びた（60秒）", PotionTexts.refreshed(PotionKind.AMPLIFY));
        assertFalse(PotionTexts.refreshed(PotionKind.AMPLIFY).contains("さらに1段"));
        assertFalse(PotionTexts.drank(PotionKind.AMPLIFY).contains("さらに1段"));
        assertEquals("低重力になった（60秒）", PotionTexts.drank(PotionKind.LOW_GRAVITY));
        assertEquals("低重力が切れた", PotionTexts.expired(PotionKind.LOW_GRAVITY));
        assertEquals("高重力の効果を上書き。低重力になった（60秒）", PotionTexts.overwritten(PotionKind.LOW_GRAVITY, PotionKind.HIGH_GRAVITY));
        assertEquals("元の大きさに戻った", PotionTexts.expired(PotionKind.SHRINK));
        assertEquals("元の大きさに戻った", PotionTexts.expired(PotionKind.GROW));
        assertEquals("小さくなった（45秒）", PotionTexts.drank(PotionKind.SHRINK));
        assertEquals("大きくなった（45秒）", PotionTexts.drank(PotionKind.GROW));
        assertEquals("臭いパーティクルが出はじめた（45秒）", PotionTexts.drank(PotionKind.POOP_SMELL));
        assertEquals("臭いパーティクルが止まった", PotionTexts.expired(PotionKind.POOP_SMELL));
        assertEquals("足元が滑るようになった（30秒）", PotionTexts.drank(PotionKind.POOP_SLIP));
        assertEquals("足元の滑りが止まった", PotionTexts.expired(PotionKind.POOP_SLIP));
        assertEquals("視野が広がる。遠くまで見やすい", PotionTexts.loreFirst(PotionKind.FOV_WIDE));
        assertEquals("45秒・FOV演出オフで見た目だけ止まる", PotionTexts.loreSecond(PotionKind.FOV_WIDE));
        assertEquals("45秒・視野の変化では切れない", PotionTexts.loreSecond(PotionKind.FOV_NARROW));
        assertEquals("広視野になった（45秒）", PotionTexts.drank(PotionKind.FOV_WIDE));
        assertEquals("狭視野になった（45秒）", PotionTexts.drank(PotionKind.FOV_NARROW));
        assertEquals("広視野が切れた。視野が元に戻った", PotionTexts.expired(PotionKind.FOV_WIDE));
        assertEquals("狭視野が切れた。視野が元に戻った", PotionTexts.expired(PotionKind.FOV_NARROW));
        assertEquals("広視野：かけ直し（45秒）", PotionTexts.refreshed(PotionKind.FOV_WIDE));
        assertEquals("広視野の効果を上書き。狭視野になった（45秒）", PotionTexts.overwritten(PotionKind.FOV_NARROW, PotionKind.FOV_WIDE));
        assertNull(PotionTexts.unusable(PotionKind.FOV_WIDE));
        assertEquals("強められる効果がない（上限含む）。ポーションは減らない", PotionTexts.unusable(PotionKind.AMPLIFY));
        assertEquals("狭すぎて大きくなれない。頭上を空けてから飲んで（ポーションは減らない）", PotionTexts.unusable(PotionKind.GROW));
        assertNull(PotionTexts.unusable(PotionKind.LOW_GRAVITY));

        assertEquals("牛乳で解除：低重力、与ダメ増", PotionTexts.milk(List.of(PotionKind.LOW_GRAVITY, PotionKind.DEALT_UP)));
        assertEquals("Taro に低重力ポーション ×2 を渡しました", PotionTexts.gave("Taro", PotionKind.LOW_GRAVITY, 2));
        assertEquals("低重力ポーション ×2 をインベントリに入れました", PotionTexts.received(PotionKind.LOW_GRAVITY, 2));
        assertEquals("Taro の持ち物がいっぱい。1 個は渡せなかった", PotionTexts.inventoryFull("Taro"));
        assertEquals("プレイヤーが見つかりません", PotionTexts.playerMissing());
        assertEquals(
                "種類が不正です。使えるのは amplify, low_gravity, high_gravity, shrink, grow, dealt_up, taken_up, food_double, food_half, poop_smell, poop_slip, fov_wide, fov_narrow",
                PotionTexts.unknownKind());
        assertEquals("個数は 1 以上の半角数字で", PotionTexts.badCount());
        assertEquals("使い方: /fugupotion give <player> <種類> [個数]", PotionTexts.giveUsage());
        assertEquals("Taro の効果を解除しました（低重力、与ダメ増）", PotionTexts.clearedSender("Taro", List.of(PotionKind.LOW_GRAVITY, PotionKind.DEALT_UP)));
        assertEquals("Taro に解除する効果はありません", PotionTexts.clearedNone("Taro"));
        assertEquals("運営が効果を解除しました：低重力、与ダメ増", PotionTexts.clearedTarget(List.of(PotionKind.LOW_GRAVITY, PotionKind.DEALT_UP)));
        assertEquals("権限がありません", PotionTexts.noPermission());
        assertEquals("使い方: /fugupotion clear <player>", PotionTexts.clearUsage());
    }
}
