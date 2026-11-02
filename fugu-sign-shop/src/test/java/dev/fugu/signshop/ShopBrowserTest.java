package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ShopBrowserTest {
    @Test
    void matchesJapaneseMaterialOwnerAndMode() {
        assertTrue(ShopBrowser.matches("ダイヤモンド", "DIAMOND", "kanta", "販売", "ダイヤ"));
        assertTrue(ShopBrowser.matches("ダイヤモンド", "DIAMOND", "kanta", "販売", "diamond"));
        assertTrue(ShopBrowser.matches("ダイヤモンド", "DIAMOND", "kanta", "販売", "kanta"));
        assertTrue(ShopBrowser.matches("ダイヤモンド", "DIAMOND", "kanta", "販売", "販売"));
        assertTrue(ShopBrowser.matches("小麦", "WHEAT", "maron", "買取", "買取"));
    }

    @Test
    void unknownQueryDoesNotMatch() {
        assertFalse(ShopBrowser.matches("ダイヤモンド", "DIAMOND", "kanta", "販売", "存在しない"));
        assertFalse(ShopBrowser.matches("ダイヤモンド", "DIAMOND", "kanta", "販売", ""));
    }
}
