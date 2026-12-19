package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ModelItemHintTest {

    @Test
    void normalHintAccessors() {
        var hint = new ModelItemHint("fugu_raid:t5_abyssal_lens", "Abyssal Lens", 0x3366FF);
        assertEquals("fugu_raid:t5_abyssal_lens", hint.id());
        assertEquals("Abyssal Lens", hint.name());
        assertEquals(0x3366FF, hint.colorRgb());
        assertTrue(ModelItemHint.isValidId(hint.id()));
    }

    @Test
    void idPatternBoundaries() {
        for (String good : new String[] {
                "a:b", "minecraft:stone", "fugu_raid:t5_abyssal_lens", "a.b-c_d:e/f.g-h_i",
                "mod1:dir/sub/item-2.v3"}) {
            assertTrue(ModelItemHint.isValidId(good), good);
            new ModelItemHint(good, "Name", 0);
        }
        // Exactly 96 chars is valid; 97 is not.
        String maxId = "a:" + "b".repeat(94);
        assertEquals(96, maxId.length());
        assertTrue(ModelItemHint.isValidId(maxId));
        String overId = "a:" + "b".repeat(95);
        assertEquals(97, overId.length());
        assertFalse(ModelItemHint.isValidId(overId));
        assertThrows(IllegalArgumentException.class, () -> new ModelItemHint(overId, "Name", 0));
    }

    @Test
    void idRejectedForms() {
        for (String bad : new String[] {
                null, "", "nocolon", ":", ":path", "ns:", "a:b:c", "A:b", "a:B",
                "a b:c", "a:b c", " a:b", "a:b ", "a/b:c", "a:b+c", "a!:b", "a:b!", "a:b\tc",
                "a:b\nc", "mod_raid:T5_Lens"}) {
            assertFalse(ModelItemHint.isValidId(bad), String.valueOf(bad));
            assertThrows(IllegalArgumentException.class, () -> new ModelItemHint(bad, "Name", 0),
                    String.valueOf(bad));
        }
        assertFalse(ModelItemHint.isValidId("a".repeat(97)));
    }

    @Test
    void nameCodePointBoundariesAndControlChars() {
        new ModelItemHint("a:b", "x", 0);
        new ModelItemHint("a:b", "n".repeat(64), 0);
        // Code points, not chars: 64 supplementary characters are 128 chars but 64 code points.
        String emoji64 = "😀".repeat(64);
        assertEquals(128, emoji64.length());
        new ModelItemHint("a:b", emoji64, 0);
        assertThrows(IllegalArgumentException.class,
                () -> new ModelItemHint("a:b", "😀".repeat(65), 0));
        assertThrows(IllegalArgumentException.class, () -> new ModelItemHint("a:b", "", 0));
        assertThrows(IllegalArgumentException.class, () -> new ModelItemHint("a:b", null, 0));
        assertThrows(IllegalArgumentException.class, () -> new ModelItemHint("a:b", "n".repeat(65), 0));
        int[] controlPoints = {0x00, 0x09, 0x0A, 0x0D, 0x1F, 0x7F, 0x85, 0x9F};
        for (int cp : controlPoints) {
            String bad = "a" + (char) cp + "b";
            assertTrue(Character.isISOControl(cp), Integer.toHexString(cp));
            assertThrows(IllegalArgumentException.class, () -> new ModelItemHint("a:b", bad, 0),
                    Integer.toHexString(cp));
        }
        // Ordinary (incl. Japanese) names are fine.
        new ModelItemHint("a:b", "深淵のレンズ", 0);
    }

    @Test
    void colorRangeBoundaries() {
        new ModelItemHint("a:b", "Name", 0);
        new ModelItemHint("a:b", "Name", 0xFFFFFF);
        assertThrows(IllegalArgumentException.class, () -> new ModelItemHint("a:b", "Name", -1));
        assertThrows(IllegalArgumentException.class, () -> new ModelItemHint("a:b", "Name", 0x1000000));
    }

    @Test
    void errorMessagesDoNotEchoInput() {
        String giantId = "A" + "b".repeat(10_000);
        IllegalArgumentException idError = assertThrows(IllegalArgumentException.class,
                () -> new ModelItemHint(giantId, "Name", 0));
        assertTrue(idError.getMessage().length() < 200, idError.getMessage());
        assertFalse(idError.getMessage().contains(giantId));

        String giantName = "n".repeat(10_000);
        IllegalArgumentException nameError = assertThrows(IllegalArgumentException.class,
                () -> new ModelItemHint("a:b", giantName, 0));
        assertTrue(nameError.getMessage().length() < 200, nameError.getMessage());
        assertFalse(nameError.getMessage().contains(giantName));
    }
}
