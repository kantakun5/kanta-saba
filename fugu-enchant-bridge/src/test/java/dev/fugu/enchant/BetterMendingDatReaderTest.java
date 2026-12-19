package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.enchant.BetterMendingListener.PlayerDatReader;
import dev.fugu.enchant.BetterMendingListener.PlayerDatReader.DatVerification;
import dev.fugu.enchant.EnchantPdcIntegrityValidator.NormalizedItemRecord;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

/**
 * Real-shaped player {@code .dat} verification (B-243a patrol P1-1/P1-2): the Inventory {@code
 * Slot} must be {@code TAG_Byte}, enchantment keys are full namespaced ids, lore/PDC round-trip,
 * and {@code Damage == 0} omission matches the live fingerprint exactly.
 */
final class BetterMendingDatReaderTest {
    private static final String OP_ID = "op-1";
    private static final long OP_GEN = 7L;
    private static final int SLOT = 3;

    /** Minimal sequential NBT writer (root compound + named tags + list payloads). */
    private static final class W {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final DataOutputStream out = new DataOutputStream(bytes);

        W() throws IOException {
            out.writeByte(10);
            out.writeUTF("");
        }

        private void header(int type, String name) throws IOException {
            out.writeByte(type);
            out.writeUTF(name);
        }

        void beginCompound(String name) throws IOException {
            header(10, name);
        }

        void endCompound() throws IOException {
            out.writeByte(0);
        }

        void beginListItemCompound() throws IOException {
            // List elements are bare payloads: a compound element has no leading type byte.
        }

        void str(String name, String value) throws IOException {
            header(8, name);
            out.writeUTF(value);
        }

        void rawString(String value) throws IOException {
            out.writeUTF(value);
        }

        void i32(String name, int value) throws IOException {
            header(3, name);
            out.writeInt(value);
        }

        void i64(String name, long value) throws IOException {
            header(4, name);
            out.writeLong(value);
        }

        void f32(String name, float value) throws IOException {
            header(5, name);
            out.writeFloat(value);
        }

        void byt(String name, int value) throws IOException {
            header(1, name);
            out.writeByte(value);
        }

        void listHeader(String name, int elementType, int length) throws IOException {
            header(9, name);
            out.writeByte(elementType);
            out.writeInt(length);
        }

        byte[] gzipDone() throws IOException {
            out.flush();
            ByteArrayOutputStream gz = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(gz)) {
                gzip.write(bytes.toByteArray());
            }
            return gz.toByteArray();
        }
    }

    private static byte[] buildDat(boolean slotAsByte, boolean includeDamage) throws IOException {
        W w = new W();
        w.i32("DataVersion", 3463);
        w.i32("XpLevel", 10);
        w.f32("XpP", 0.0f);
        w.listHeader("Inventory", 10, 1);
        w.beginListItemCompound();
        if (slotAsByte) {
            w.byt("Slot", SLOT);
        } else {
            w.i32("Slot", SLOT);
        }
        w.str("id", "minecraft:diamond_sword");
        w.i32("count", 1);
        w.beginCompound("components");
        if (includeDamage) {
            w.i32("minecraft:damage", 60);
        }
        w.beginCompound("minecraft:enchantments");
        w.beginCompound("levels");
        w.i32("minecraft:mending", 1);
        w.endCompound();
        w.endCompound();
        w.listHeader("minecraft:lore", 8, 1);
        w.rawString("{\"text\":\"hello\",\"insertion\":\"x\"}");
        w.beginCompound("minecraft:custom_data");
        w.beginCompound("PublicBukkitValues");
        w.i32("fuguenchantbridge:unbreaking_base_max", 1561);
        w.byt("fugu:gacha_prize", 1);
        w.endCompound();
        w.endCompound();
        w.endCompound();
        w.endCompound();
        w.beginCompound("BukkitValues");
        w.str("fuguenchantbridge:last_mending_op_id", OP_ID);
        w.i64("fuguenchantbridge:last_mending_op_gen", OP_GEN);
        w.endCompound();
        w.endCompound();
        return w.gzipDone();
    }

    /**
     * Real Paper 26.2 {@code .dat} item components shape (Gate 3 dump): enchantments is a direct
     * id-to-level map (no {@code levels} sub-compound), lore elements are TAG_Compound
     * TextComponents ({@code text}/{@code insertion} and {@code translate}/{@code extra}), and
     * {@code custom_name} is a compound tree.
     */
    private static byte[] buildDatPaper262() throws IOException {
        W w = new W();
        w.i32("DataVersion", 3463);
        w.i32("XpLevel", 10);
        w.f32("XpP", 0.0f);
        w.listHeader("Inventory", 10, 1);
        w.byt("Slot", SLOT);
        w.str("id", "minecraft:diamond_sword");
        w.i32("count", 1);
        w.beginCompound("components");
        w.i32("minecraft:damage", 540);
        w.beginCompound("minecraft:enchantments");
        w.i32("minecraft:mending", 1);
        w.endCompound();
        w.listHeader("minecraft:lore", 10, 2);
        // Lore line 1: {"text":"✦ 実効","insertion":"...","italic":0,"color":"gray"}
        w.str("text", "✦ 実効");
        w.str("insertion", "fuguenchantbridge/stat_lore");
        w.byt("italic", 0);
        w.str("color", "gray");
        w.endCompound();
        // Lore line 2: {"translate":"enchantment.minecraft.mending","extra":[...],"insertion":"..."}
        w.str("translate", "enchantment.minecraft.mending");
        w.str("insertion", "fuguenchantbridge/stat_lore");
        w.byt("italic", 0);
        w.listHeader("extra", 10, 2);
        w.str("color", "white");
        w.str("text", " Lv1");
        w.endCompound();
        w.str("text", " ✦");
        w.listHeader("extra", 10, 1);
        w.str("text", " 実効");
        w.endCompound();
        w.endCompound();
        w.endCompound();
        w.beginCompound("minecraft:custom_name");
        w.str("text", "伝説の剣");
        w.listHeader("extra", 10, 1);
        w.str("text", "・改");
        w.endCompound();
        w.endCompound();
        w.beginCompound("minecraft:custom_data");
        w.beginCompound("PublicBukkitValues");
        w.str("fuguenchantbridge:stat_lore_sig", "mending:1|v13");
        w.i32("fuguenchantbridge:unbreaking_base_max", 1561);
        w.endCompound();
        w.endCompound();
        w.endCompound();
        w.endCompound();
        w.beginCompound("BukkitValues");
        w.str("fuguenchantbridge:last_mending_op_id", OP_ID);
        w.i64("fuguenchantbridge:last_mending_op_gen", OP_GEN);
        w.endCompound();
        w.endCompound();
        return w.gzipDone();
    }

    private static String expectedFingerprintPaper262() {
        return EnchantPdcIntegrityValidator.recordFromDatComponents(
                        "minecraft:diamond_sword",
                        1,
                        540,
                        null,
                        Map.of("minecraft:mending", 1),
                        Map.of(),
                        "伝説の剣・改",
                        List.of(
                                EnchantPdcIntegrityValidator.encodeLoreLine(
                                        "✦ 実効", "fuguenchantbridge/stat_lore"),
                                EnchantPdcIntegrityValidator.encodeLoreLine(
                                        "enchantment.minecraft.mending Lv1 ✦ 実効",
                                        "fuguenchantbridge/stat_lore")),
                        Map.of(
                                "fuguenchantbridge:stat_lore_sig", "STRING:mending:1|v13",
                                "fuguenchantbridge:unbreaking_base_max", "INTEGER:1561"),
                        false)
                .fingerprintCore();
    }

    /**
     * Paper 26.2 TAG_String lore/custom_name elements are literal text: the string content
     * (including surrounding quotes) is the plain text, with no insertion. Only legacy JSON
     * strings (starting with '{' or '[' after trim) are JSON-parsed.
     */
    private static byte[] buildDatLiteralStringLore() throws IOException {
        W w = new W();
        w.i32("DataVersion", 3463);
        w.i32("XpLevel", 10);
        w.f32("XpP", 0.0f);
        w.listHeader("Inventory", 10, 1);
        w.byt("Slot", SLOT);
        w.str("id", "minecraft:diamond_sword");
        w.i32("count", 1);
        w.beginCompound("components");
        w.i32("minecraft:damage", 60);
        w.beginCompound("minecraft:enchantments");
        w.beginCompound("levels");
        w.i32("minecraft:mending", 1);
        w.endCompound();
        w.endCompound();
        w.listHeader("minecraft:lore", 8, 1);
        w.rawString("\"ExternalKeepLore\"");
        w.str("minecraft:custom_name", "\"Named\"");
        w.beginCompound("minecraft:custom_data");
        w.beginCompound("PublicBukkitValues");
        w.i32("fuguenchantbridge:unbreaking_base_max", 1561);
        w.byt("fugu:gacha_prize", 1);
        w.endCompound();
        w.endCompound();
        w.endCompound();
        w.endCompound();
        w.beginCompound("BukkitValues");
        w.str("fuguenchantbridge:last_mending_op_id", OP_ID);
        w.i64("fuguenchantbridge:last_mending_op_gen", OP_GEN);
        w.endCompound();
        w.endCompound();
        return w.gzipDone();
    }

    private static String expectedFingerprintLiteralStringLore() {
        return new NormalizedItemRecord(
                        "minecraft:diamond_sword",
                        1,
                        60,
                        null,
                        Map.of("minecraft:mending", 1),
                        Map.of(),
                        "\"Named\"",
                        List.of(EnchantPdcIntegrityValidator.encodeLoreLine("\"ExternalKeepLore\"", "")),
                        List.of(),
                        Map.of(
                                "fuguenchantbridge:unbreaking_base_max", "INTEGER:1561",
                                "fugu:gacha_prize", "BYTE:1"),
                        false)
                .fingerprintCore();
    }

    private static String expectedFingerprint(int damage) {
        return new NormalizedItemRecord(
                        "minecraft:diamond_sword",
                        1,
                        damage,
                        null,
                        Map.of("minecraft:mending", 1),
                        Map.of(),
                        "",
                        List.of(EnchantPdcIntegrityValidator.encodeLoreLine("hello", "x")),
                        List.of(),
                        Map.of(
                                "fuguenchantbridge:unbreaking_base_max", "INTEGER:1561",
                                "fugu:gacha_prize", "BYTE:1"),
                        false)
                .fingerprintCore();
    }

    private static long expectedTotalXp() {
        return ExperienceMath.totalToReachLevel(10);
    }

    @Test
    void datFingerprintMatchesLiveRecordExactly() throws Exception {
        String expected = expectedFingerprint(60);
        DatVerification result =
                PlayerDatReader.verify(buildDat(true, true), SLOT, expectedTotalXp(), expected, OP_ID, OP_GEN);
        assertTrue(result.ok(), result.reason());
        assertEquals(expected, result.itemFingerprintCore());
        assertEquals(expectedTotalXp(), result.totalXp());
    }

    @Test
    void datFingerprintMatchesLiveRecordForPaper262Components() throws Exception {
        String expected = expectedFingerprintPaper262();
        DatVerification result =
                PlayerDatReader.verify(buildDatPaper262(), SLOT, expectedTotalXp(), expected, OP_ID, OP_GEN);
        assertTrue(result.ok(), result.reason());
        assertEquals(expected, result.itemFingerprintCore());
    }

    @Test
    void literalStringLoreKeepsQuotesAsPlainText() throws Exception {
        String expected = expectedFingerprintLiteralStringLore();
        DatVerification result =
                PlayerDatReader.verify(
                        buildDatLiteralStringLore(), SLOT, expectedTotalXp(), expected, OP_ID, OP_GEN);
        assertTrue(result.ok(), result.reason());
        assertEquals(expected, result.itemFingerprintCore());
    }

    @Test
    void zeroDamageOmissionMatchesLiveRecord() throws Exception {
        String expected = expectedFingerprint(0);
        DatVerification result =
                PlayerDatReader.verify(buildDat(true, false), SLOT, expectedTotalXp(), expected, OP_ID, OP_GEN);
        assertTrue(result.ok(), result.reason());
        assertEquals(expected, result.itemFingerprintCore());
    }

    @Test
    void slotAsTagIntIsStrictlyRejected() throws Exception {
        DatVerification result =
                PlayerDatReader.verify(
                        buildDat(false, true), SLOT, expectedTotalXp(), expectedFingerprint(60), OP_ID, OP_GEN);
        assertFalse(result.ok());
        assertTrue(result.reason().contains("TAG_Byte"), result.reason());
    }

    @Test
    void wrongSlotStampAndXpAreRejected() throws Exception {
        byte[] dat = buildDat(true, true);
        assertFalse(PlayerDatReader.verify(dat, 4, expectedTotalXp(), expectedFingerprint(60), OP_ID, OP_GEN).ok());
        assertFalse(
                PlayerDatReader.verify(dat, SLOT, expectedTotalXp(), expectedFingerprint(60), "other", OP_GEN)
                        .ok());
        assertFalse(
                PlayerDatReader.verify(dat, SLOT, expectedTotalXp() + 1, expectedFingerprint(60), OP_ID, OP_GEN)
                        .ok());
        assertFalse(
                PlayerDatReader.verify(dat, SLOT, expectedTotalXp(), expectedFingerprint(0), OP_ID, OP_GEN)
                        .ok());
    }
}
