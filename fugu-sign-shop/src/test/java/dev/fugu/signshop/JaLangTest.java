package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class JaLangTest {
    @Test
    void loadsDiamondJapanese() {
        InputStream in = JaLangTest.class.getClassLoader().getResourceAsStream("lang/ja_jp.json");
        assertTrue(in != null, "ja_jp.json on test classpath");
        JaLang.load(in, Logger.getLogger("test"));
        assertTrue(JaLang.size() > 1000);
        assertEquals("ダイヤモンド", JaLang.translate("item.minecraft.diamond"));
    }
}
