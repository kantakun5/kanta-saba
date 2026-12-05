package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class GachaRerollLogicTest {
    @TempDir java.io.File tempDir;

    @Test
    void itemRerollKeepsLevelAndMarksUsed() {
        // Unit-level: Session.withResult flags without Bukkit prize build.
        UUID id = UUID.randomUUID();
        GachaSessionStore.Session base =
                new GachaSessionStore.Session(
                        id,
                        "COMMON",
                        7,
                        false,
                        false,
                        "COAL",
                        "unbreaking",
                        "unbreaking",
                        null,
                        1L,
                        true,
                        false,
                        false);
        GachaSessionStore.Session next =
                base.withResult(7, false, "DIAMOND", "unbreaking", "unbreaking", null, true);
        assertTrue(next.rerollUsed());
        assertFalse(next.revealed());
        assertEquals(7, next.level());
        assertEquals("DIAMOND", next.materialName());
        assertEquals("unbreaking", next.enchantKey());
    }

    @Test
    void freeSpinFlagPersistsOnSession() {
        Logger logger = Logger.getLogger("reroll-test");
        GachaSessionStore store = new GachaSessionStore(tempDir, logger, s -> null);
        UUID id = UUID.fromString("33333333-3333-3333-3333-333333333333");
        store.put(
                new GachaSessionStore.Session(
                        id,
                        "DIRT",
                        3,
                        false,
                        false,
                        "DIRT",
                        "efficiency",
                        "efficiency",
                        null,
                        2L,
                        false,
                        false,
                        true));
        assertTrue(store.get(id).freeSpin());
        assertFalse(store.get(id).rerollUsed());
    }

    @Test
    void storedEnchantLookupAndSessionFallbackWorkWhenDirectEnchantsEmpty() {
        assertEquals(
                "lunge",
                GachaPullService.firstKey(Map.<String, Integer>of(), Map.of("lunge", 2048)));
        assertEquals(
                "unbreaking",
                GachaPullService.firstKey(Map.of("unbreaking", 3), Map.of("lunge", 2048)));
        assertNull(GachaPullService.firstKey(Map.<String, Integer>of(), Map.<String, Integer>of()));
        assertNull(GachaPullService.firstEnchant((ItemMeta) null));

        JaLang.load(
                GachaRerollLogicTest.class.getClassLoader().getResourceAsStream("lang/ja_jp.json"),
                Logger.getGlobal());
        PlainTextComponentSerializer plain = PlainTextComponentSerializer.plainText();
        String fallbackKey = GachaPullService.nonBlankKey("minecraft:lunge", "lunge");
        assertEquals("minecraft:lunge", fallbackKey);
        assertEquals("突進", plain.serialize(GachaPullService.enchantFallbackComponent(fallbackKey)));
        assertEquals(
                "ダメージ増加",
                plain.serialize(
                        GachaPullService.enchantFallbackComponent(
                                GachaPullService.nonBlankKey("", "sharpness"))));
        assertEquals("?", plain.serialize(GachaPullService.enchantComponent(null)));
    }
}
