package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.logging.Logger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class JaLangTest {
    @BeforeAll
    static void load() {
        JaLang.load(JaLangTest.class.getClassLoader().getResourceAsStream("lang/ja_jp.json"), Logger.getGlobal());
    }

    @Test
    void loadsJapaneseItemNames() {
        assertTrue(JaLang.size() > 1000);
        assertEquals("ダイヤモンド", JaLang.translate("item.minecraft.diamond"));
        assertEquals("ダメージ増加", JaLang.translate("enchantment.minecraft.sharpness"));
        assertEquals("突進", JaLang.translate("enchantment.minecraft.lunge"));
    }
}
