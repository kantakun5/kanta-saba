package dev.fugu.companion.client.pet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import dev.fugu.companion.client.pet.PetSnapshot.PetEntry;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PetBackAccessoryCodecTest {

    @Test
    void roundTripAllSevenSpeciesAndFiveStylesPreservesAllFields() {
        List<String> speciesList =
                List.of(
                        PetBackAccessorySnapshot.SPECIES_WOLF,
                        PetBackAccessorySnapshot.SPECIES_CAT,
                        PetBackAccessorySnapshot.SPECIES_FOX,
                        PetBackAccessorySnapshot.SPECIES_PARROT,
                        PetBackAccessorySnapshot.SPECIES_ALLAY,
                        PetBackAccessorySnapshot.SPECIES_AXOLOTL,
                        PetBackAccessorySnapshot.SPECIES_TROPICAL_FISH);
        List<String> expectedStyles =
                List.of(
                        PetBackAccessorySnapshot.STYLE_BONESY_CRATE,
                        PetBackAccessorySnapshot.STYLE_WOVEN_BASKET,
                        PetBackAccessorySnapshot.STYLE_WOVEN_BASKET,
                        PetBackAccessorySnapshot.STYLE_PERCH_CAGE,
                        PetBackAccessorySnapshot.STYLE_FAIRY_LANTERN,
                        PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK,
                        PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK);

        List<BackEntry> entries = new ArrayList<>();
        for (int i = 0; i < speciesList.size(); i++) {
            String species = speciesList.get(i);
            String style = PetBackAccessorySnapshot.defaultCarrierStyle(species);
            assertEquals(expectedStyles.get(i), style);
            entries.add(
                    new BackEntry(
                            UUID.randomUUID().toString(),
                            UUID.randomUUID().toString(),
                            species,
                            style,
                            "ペッ\"ト\\" + i,
                            1 + (i * 3),
                            0xFFDC8212 + i,
                            0xFFFFFF,
                            0xCC3333,
                            "variant_" + i,
                            i % 2 == 0,
                            0x4AFF77,
                            i % 3 == 0,
                            i % 3 == 0 ? "DIAMOND_SWORD" : "",
                            List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString())));
        }

        PetBackAccessorySnapshot orig = new PetBackAccessorySnapshot(1, entries);
        byte[] wire = PetBackAccessoryCodec.encode(orig);

        ByteBuffer header = ByteBuffer.wrap(wire).order(ByteOrder.BIG_ENDIAN);
        assertEquals('F', wire[0]);
        assertEquals('P', wire[1]);
        assertEquals('B', wire[2]);
        assertEquals('1', wire[3]);
        assertEquals(PetBackAccessoryCodec.MAGIC, header.getInt(0));
        assertEquals(1, Byte.toUnsignedInt(wire[4]));
        int bodyLen = header.getInt(5);
        assertEquals(wire.length - PetBackAccessoryCodec.HEADER_BYTES, bodyLen);
        String json = new String(wire, PetBackAccessoryCodec.HEADER_BYTES, bodyLen, StandardCharsets.UTF_8);
        assertTrue(json.startsWith("{\"v\":1,\"entries\":["));

        PetBackAccessorySnapshot decoded = PetBackAccessoryCodec.decode(wire);
        assertEquals(orig, decoded);
        assertEquals(7, decoded.entries().size());
        assertEquals("TROPICAL_FISH", decoded.entries().get(6).species());
        assertEquals(PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK, decoded.entries().get(6).carrierStyle());
        // Primary color masked to 24-bit RGB
        assertEquals(0xDC8212, decoded.entries().get(0).primaryColor());
    }

    @Test
    void emptySnapshotAndDefaultStyleFallbackWorkCleanly() {
        byte[] wire = PetBackAccessoryCodec.encode(PetBackAccessorySnapshot.EMPTY);
        PetBackAccessorySnapshot decoded = PetBackAccessoryCodec.decode(wire);
        assertEquals(PetBackAccessorySnapshot.EMPTY, decoded);
        assertTrue(decoded.entries().isEmpty());

        assertEquals(
                PetBackAccessorySnapshot.STYLE_BONESY_CRATE,
                PetBackAccessorySnapshot.defaultCarrierStyle("UNKNOWN"));
        assertEquals(
                PetBackAccessorySnapshot.STYLE_BONESY_CRATE,
                PetBackAccessorySnapshot.defaultCarrierStyle(null));

        BackEntry defaulted =
                new BackEntry(
                        "p1",
                        "e1",
                        "tropical_fish",
                        "INVALID_STYLE",
                        "Nemo",
                        99,
                        0x12345678,
                        0,
                        0,
                        "k",
                        false,
                        0,
                        false,
                        "",
                        null);
        assertEquals("TROPICAL_FISH", defaulted.species());
        assertEquals(PetBackAccessorySnapshot.STYLE_AQUARIUM_TANK, defaulted.carrierStyle());
        assertEquals(20, defaulted.bondLevel());
        assertEquals(0x345678, defaulted.primaryColor());
    }

    @Test
    void enforcesMaxEntriesFallbackUuidsAndStringCapsOnDecode() {
        StringBuilder entriesJson = new StringBuilder();
        entriesJson.append("{\"v\":1,\"entries\":[");
        String longName = "N".repeat(50);
        String longVariant = "V".repeat(50);
        String longWeapon = "W".repeat(50);
        for (int i = 0; i < 70; i++) {
            if (i > 0) entriesJson.append(',');
            entriesJson.append("{\"playerUuid\":\"p").append(i).append("\"");
            entriesJson.append(",\"petEntityUuid\":\"e").append(i).append("\"");
            entriesJson.append(",\"species\":\"WOLF\"");
            entriesJson.append(",\"carrierStyle\":\"BONESY_CRATE\"");
            entriesJson.append(",\"petName\":\"").append(longName).append("\"");
            entriesJson.append(",\"bondLevel\":0");
            entriesJson.append(",\"variantKey\":\"").append(longVariant).append("\"");
            entriesJson.append(",\"weaponMaterial\":\"").append(longWeapon).append("\"");
            entriesJson.append(",\"fallbackDisplayUuids\":[");
            for (int f = 0; f < 20; f++) {
                if (f > 0) entriesJson.append(',');
                entriesJson.append("\"f").append(f).append("\"");
            }
            entriesJson.append("]}");
        }
        entriesJson.append("]}");
        byte[] utf8 = entriesJson.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue(utf8.length <= PetBackAccessoryCodec.MAX_PAYLOAD_BYTES);

        byte[] frame = frameRaw(PetBackAccessoryCodec.MAGIC, 1, utf8.length, utf8);
        PetBackAccessorySnapshot decoded = PetBackAccessoryCodec.decode(frame);
        assertEquals(PetBackAccessorySnapshot.MAX_ENTRIES, decoded.entries().size());
        BackEntry first = decoded.entries().get(0);
        assertEquals(PetBackAccessorySnapshot.MAX_FALLBACK_UUIDS, first.fallbackDisplayUuids().size());
        assertEquals(PetBackAccessorySnapshot.MAX_NAME_CHARS, first.petName().length());
        assertEquals(PetBackAccessorySnapshot.MAX_VARIANT_CHARS, first.variantKey().length());
        assertEquals(PetBackAccessorySnapshot.MAX_WEAPON_CHARS, first.weaponMaterial().length());
        assertEquals(1, first.bondLevel());
    }

    @Test
    void rejectsNullBadMagicBadVersionOversizedTruncatedAndMalformedPayloads() {
        byte[] valid = PetBackAccessoryCodec.encode(PetBackAccessorySnapshot.EMPTY);

        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.encode(null));
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.decode(null));
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.decode(new byte[4]));
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.decode(new byte[8]));

        byte[] badMagic = valid.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.decode(badMagic));

        byte[] badVersion = valid.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.decode(badVersion));

        // Truncated frame (length header claims more bytes than present)
        byte[] truncated = new byte[valid.length - 1];
        System.arraycopy(valid, 0, truncated, 0, truncated.length);
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.decode(truncated));

        // Trailing bytes beyond declared length
        byte[] trailing = new byte[valid.length + 1];
        System.arraycopy(valid, 0, trailing, 0, valid.length);
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.decode(trailing));

        // Oversized length header (> 32768)
        byte[] oversized = new byte[PetBackAccessoryCodec.HEADER_BYTES + PetBackAccessoryCodec.MAX_PAYLOAD_BYTES + 1];
        ByteBuffer.wrap(oversized)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(PetBackAccessoryCodec.MAGIC)
                .put((byte) 1)
                .putInt(PetBackAccessoryCodec.MAX_PAYLOAD_BYTES + 1);
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.decode(oversized));

        // Negative length
        byte[] negativeLen = frameRaw(PetBackAccessoryCodec.MAGIC, 1, -1, new byte[0]);
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.decode(negativeLen));

        // Zero length
        byte[] zeroLen = frameRaw(PetBackAccessoryCodec.MAGIC, 1, 0, new byte[0]);
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.decode(zeroLen));

        // Bad JSON
        byte[] badJson = "{not-json".getBytes(StandardCharsets.UTF_8);
        assertThrows(
                IllegalArgumentException.class,
                () -> PetBackAccessoryCodec.decode(frameRaw(PetBackAccessoryCodec.MAGIC, 1, badJson.length, badJson)));

        // Bad JSON version
        byte[] badJsonVer = "{\"v\":9,\"entries\":[]}".getBytes(StandardCharsets.UTF_8);
        assertThrows(
                IllegalArgumentException.class,
                () -> PetBackAccessoryCodec.decode(frameRaw(PetBackAccessoryCodec.MAGIC, 1, badJsonVer.length, badJsonVer)));

        // Invalid UTF-8
        byte[] badUtf8 = new byte[] {'{', '"', 'v', '"', ':', '1', ',', (byte) 0xFF, '}'};
        assertThrows(
                IllegalArgumentException.class,
                () -> PetBackAccessoryCodec.decode(frameRaw(PetBackAccessoryCodec.MAGIC, 1, badUtf8.length, badUtf8)));

        // Encode payload exceeding 32768 bytes
        List<BackEntry> hugeList = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            List<String> uuids = new ArrayList<>();
            for (int f = 0; f < 16; f++) {
                uuids.add(UUID.randomUUID().toString());
            }
            hugeList.add(
                    new BackEntry(
                            UUID.randomUUID().toString(),
                            UUID.randomUUID().toString(),
                            "WOLF",
                            "BONESY_CRATE",
                            "LongPetName1234567890",
                            15,
                            0x123456,
                            0x654321,
                            0xABCDEF,
                            "variant_long_name_here",
                            true,
                            0xFFFFFF,
                            true,
                            "NETHERITE_SWORD",
                            uuids));
        }
        PetBackAccessorySnapshot hugeSnap = new PetBackAccessorySnapshot(1, hugeList);
        assertThrows(IllegalArgumentException.class, () -> PetBackAccessoryCodec.encode(hugeSnap));
    }

    @Test
    void existingPetSnapshotSupportsTropicalFishSeamlessly() {
        PetEntry fish =
                new PetEntry(
                        "pet-fish-01",
                        "ニモ",
                        "TROPICAL_FISH",
                        "熱帯魚",
                        "TROPICAL_FISH",
                        PetSnapshot.STATUS_BACKPACK,
                        "リュック収納",
                        PetSnapshot.BEHAVIOR_PASSIVE,
                        "非戦闘",
                        5,
                        20,
                        100,
                        10.0,
                        10.0,
                        "world",
                        0,
                        64,
                        0,
                        false,
                        true,
                        0,
                        "コンブ",
                        0.0,
                        0.0,
                        0,
                        0,
                        0,
                        0,
                        0.0,
                        0,
                        10,
                        0,
                        5,
                        "アクアの癒し",
                        1,
                        "水中再生",
                        "Lv.10でRank 2",
                        List.of());
        PetSnapshot snap =
                new PetSnapshot(
                        true,
                        1L,
                        PetSnapshot.TAB_OVERVIEW,
                        "pet-fish-01",
                        12,
                        0,
                        true,
                        0,
                        0,
                        "",
                        List.of(fish));
        PetSnapshot roundTripped = PetProtocolCodec.decodeSnapshotS2C(PetProtocolCodec.encodeSnapshotS2C(snap));
        assertEquals(snap, roundTripped);
        assertFalse(roundTripped.selectedPet().isSoul());
        assertEquals("TROPICAL_FISH", roundTripped.selectedPet().species());
    }

    private static byte[] frameRaw(int magic, int version, int declaredLen, byte[] body) {
        ByteBuffer buf =
                ByteBuffer.allocate(PetBackAccessoryCodec.HEADER_BYTES + body.length)
                        .order(ByteOrder.BIG_ENDIAN);
        buf.putInt(magic);
        buf.put((byte) version);
        buf.putInt(declaredLen);
        buf.put(body);
        return buf.array();
    }
}
