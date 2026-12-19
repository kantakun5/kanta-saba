package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class TypedValueTest {

    @Test
    void catalogTextAcceptsPlainCatalogNames() {
        assertCatalog("ハンター");
        assertCatalog("石炭の採掘");
        assertCatalog("採掘師");
        assertCatalog("IRON_SWORD");
        assertCatalog("3つ星回数");
        assertCatalog("Jobs Hunter");
        assertCatalog("2026-12-19");
    }

    @Test
    void catalogTextTrimsSurroundingWhitespace() {
        Optional<TypedValue> value = TypedValue.catalogText("  ハンター  ");
        assertTrue(value.isPresent());
        assertEquals("ハンター", value.get().textValue());
        assertEquals(TypedValue.Kind.CATALOG_TEXT, value.get().kind());
    }

    @Test
    void catalogTextRejectsBlankNullAndOverlong() {
        assertTrue(TypedValue.catalogText(null).isEmpty());
        assertTrue(TypedValue.catalogText("").isEmpty());
        assertTrue(TypedValue.catalogText("   ").isEmpty());
        assertTrue(TypedValue.catalogText("あ".repeat(65)).isEmpty());
        assertTrue(TypedValue.catalogText("あ".repeat(64)).isPresent());
    }

    @Test
    void catalogTextRejectsFreeFormAndSentencePunctuation() {
        assertTrue(TypedValue.catalogText("名前です。よろしくお願いします").isEmpty());
        assertTrue(TypedValue.catalogText("hello, world!").isEmpty());
        assertTrue(TypedValue.catalogText("buy: 100 coins").isEmpty());
        assertTrue(TypedValue.catalogText("line1\nline2").isEmpty());
        assertTrue(TypedValue.catalogText("a.b").isEmpty());
    }

    @Test
    void catalogTextRejectsEachFullWidthSentencePunctuation() {
        // Patrol C-11: pin every full-width clause punctuation added to the reject set.
        assertTrue(TypedValue.catalogText("名前です。").isEmpty());
        assertTrue(TypedValue.catalogText("名前、住所").isEmpty());
        assertTrue(TypedValue.catalogText("名前，住所").isEmpty());
        assertTrue(TypedValue.catalogText("名前．住所").isEmpty());
        assertTrue(TypedValue.catalogText("名前：住所").isEmpty());
        assertTrue(TypedValue.catalogText("名前；住所").isEmpty());
        assertTrue(TypedValue.catalogText("名前…住所").isEmpty());
    }

    @Test
    void catalogTextAcceptsFullWidthExclamationInRealCatalogTitles() {
        // Real catalog titles (e.g. Minecraft advancement titles) can end with ！.
        assertCatalog("ダイヤモンド！");
        assertCatalog("石器時代");
    }

    @Test
    void catalogTextRejectsUuidHexUrlAndBareNumbers() {
        assertTrue(
                TypedValue.catalogText("123e4567-e89b-12d3-a456-426614174000").isEmpty());
        assertTrue(
                TypedValue.catalogText("0123456789abcdef0123456789abcdef").isEmpty());
        assertTrue(TypedValue.catalogText("http://example.invalid/x").isEmpty());
        assertTrue(TypedValue.catalogText("12345").isEmpty());
        assertTrue(TypedValue.catalogText("-42").isEmpty());
    }

    @Test
    void factoriesProduceTypedValues() {
        assertEquals(TypedValue.Kind.INTEGER, TypedValue.ofInt(3).kind());
        assertEquals(3L, TypedValue.ofInt(3).numericValue());
        assertEquals(1234567890123L, TypedValue.ofLong(1234567890123L).numericValue());
        assertTrue(TypedValue.ofBoolean(true).booleanValue());
        assertEquals(TypedValue.Kind.BOOLEAN, TypedValue.ofBoolean(false).kind());
    }

    private static void assertCatalog(String text) {
        Optional<TypedValue> value = TypedValue.catalogText(text);
        assertTrue(value.isPresent(), "expected catalog acceptance for: " + text);
        assertEquals(text.trim(), value.get().textValue());
    }
}
