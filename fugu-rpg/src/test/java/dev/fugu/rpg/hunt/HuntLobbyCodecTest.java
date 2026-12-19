package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.List;
import java.util.Optional;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class HuntLobbyCodecTest {
    @Test
    void encodeSnapshotMatchesExactBigEndianFhl1v1ContractWithAllFiveBosses() throws Exception {
        YamlConfiguration cfg = new YamlConfiguration();
        List<HuntLobbyCompanionBridge.BossData> bosses =
                HuntLobbyCompanionBridge.buildBossEntries(cfg);
        assertEquals(5, bosses.size());

        List<String> statusLines = List.of("待機中", "選択中のボス: 灰燼の覇王・アシュヴァルド");
        HuntLobbyCompanionBridge.SnapshotPayload payload =
                new HuntLobbyCompanionBridge.SnapshotPayload(
                        true, false, true, true, "ashvald", statusLines, bosses);

        byte[] encoded = HuntLobbyCompanionBridge.encodeSnapshot(payload);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            assertArrayEquals(new byte[] {'F', 'H', 'L', '1'}, magic);
            assertEquals((byte) 1, in.readByte());
            assertTrue(in.readBoolean());
            assertFalse(in.readBoolean());
            assertTrue(in.readBoolean());
            assertTrue(in.readBoolean());
            assertEquals("ashvald", in.readUTF());

            assertEquals(2, in.readInt());
            assertEquals("待機中", in.readUTF());
            assertEquals("選択中のボス: 灰燼の覇王・アシュヴァルド", in.readUTF());

            assertEquals(5, in.readInt());
            HuntKitKind[] expectedKinds = HuntKitKind.values();
            for (int i = 0; i < expectedKinds.length; i++) {
                HuntKitKind kind = expectedKinds[i];
                assertEquals(kind.id(), in.readUTF());
                assertEquals(kind.displayName(), in.readUTF());
                assertEquals(kind.difficulty(), in.readUTF());
                assertEquals(kind.difficultyColor().value(), in.readInt());
                assertEquals(kind.recommendedPlayers(), in.readUTF());
                long soloHp = in.readLong();
                long partyHp = in.readLong();
                assertTrue(soloHp > 0, "soloHp must be positive for " + kind.id());
                assertTrue(partyHp > soloHp, "partyHp must exceed soloHp for " + kind.id());
                assertEquals(kind.usesVirtualHealthPool(), in.readBoolean());
                assertEquals((float) kind.hpMultiplier(), in.readFloat(), 1.0e-6f);
                assertEquals(
                        "minecraft:" + kind.icon().name().toLowerCase(java.util.Locale.ROOT),
                        in.readUTF());
                // B-275 §2.6: 弱点行が先頭に追加される（ワイヤ形式自体は FHL1 v1 のまま）。
                java.util.List<String> expectedLore = new java.util.ArrayList<>();
                expectedLore.add(kind.weaknessLoreLine());
                expectedLore.addAll(kind.moveLoreLines());
                int loreCount = in.readInt();
                assertEquals(expectedLore.size(), loreCount);
                for (int j = 0; j < loreCount; j++) {
                    assertEquals(expectedLore.get(j), in.readUTF());
                }
            }
            assertEquals(0, in.available(), "No trailing bytes allowed in FHL1 v1 packet");
        }
    }

    @Test
    void allFiveBossEntriesIncludeAshvaldVirtualHpAndIcons() {
        YamlConfiguration cfg = new YamlConfiguration();
        List<HuntLobbyCompanionBridge.BossData> bosses =
                HuntLobbyCompanionBridge.buildBossEntries(cfg);
        assertEquals(5, bosses.size());

        List<String> ids = bosses.stream().map(HuntLobbyCompanionBridge.BossData::id).toList();
        assertEquals(
                List.of("nikillum", "chogath", "ignis_rex", "glacies_mech", "ashvald"), ids);

        HuntLobbyCompanionBridge.BossData ashvald = bosses.get(4);
        assertEquals("灰燼の覇王・アシュヴァルド", ashvald.displayName());
        assertEquals("★★★★★ 絶望", ashvald.difficulty());
        assertEquals(0xD9381E, ashvald.difficultyColorRgb());
        assertEquals("2〜6人（ソロ可）", ashvald.recommendedPlayers());
        assertTrue(ashvald.virtualHp());
        assertEquals(1.0f, ashvald.hpMultiplier(), 1.0e-6f);
        assertEquals("minecraft:netherite_sword", ashvald.iconItemId());
        // B-275 §2.6: 弱点行が先頭に付いた 5 行になる（kind 本体の moveLoreLines は従来どおり 4 行）。
        assertEquals(5, ashvald.moveLoreLines().size());
        assertEquals(4, HuntKitKind.ASHVALD.moveLoreLines().size());
        assertTrue(ashvald.moveLoreLines().get(0).contains("弱点:"));

        for (int i = 0; i < 4; i++) {
            assertFalse(bosses.get(i).virtualHp(), "Only ashvald uses virtual HP");
        }
    }

    @Test
    void encodeCloseSetsOpenFalse() throws Exception {
        byte[] closed = HuntLobbyCompanionBridge.encodeClose();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(closed))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            assertArrayEquals(new byte[] {'F', 'H', 'L', '1'}, magic);
            assertEquals((byte) 1, in.readByte());
            assertFalse(in.readBoolean());
            assertFalse(in.readBoolean());
            assertFalse(in.readBoolean());
            assertFalse(in.readBoolean());
            assertEquals("", in.readUTF());
            assertEquals(0, in.readInt());
            assertEquals(0, in.readInt());
            assertEquals(0, in.available());
        }
    }

    @Test
    void decodeC2sActionHandlesAllValidActionsAndRejectsMalformedPackets() {
        List<String> actions =
                List.of(
                        "select:ashvald",
                        "select:nikillum",
                        "join",
                        "start",
                        "vote",
                        "leave",
                        "stop",
                        "menu",
                        "close");
        for (String action : actions) {
            byte[] encoded = HuntLobbyCompanionBridge.encodeC2sAction(action);
            assertEquals(Optional.of(action), HuntLobbyCompanionBridge.decodeC2sAction(encoded));
        }

        assertEquals(Optional.empty(), HuntLobbyCompanionBridge.decodeC2sAction(null));
        assertEquals(Optional.empty(), HuntLobbyCompanionBridge.decodeC2sAction(new byte[0]));
        assertEquals(
                Optional.empty(),
                HuntLobbyCompanionBridge.decodeC2sAction(new byte[] {'F', 'H', 'L', '1', 1, 0, 1, 'a'}));
        assertEquals(
                Optional.empty(),
                HuntLobbyCompanionBridge.decodeC2sAction(new byte[] {'F', 'H', 'A', '1', 2, 0, 4, 'j', 'o', 'i', 'n'}));

        byte[] trailing = HuntLobbyCompanionBridge.encodeC2sAction("join");
        byte[] withExtra = new byte[trailing.length + 1];
        System.arraycopy(trailing, 0, withExtra, 0, trailing.length);
        assertEquals(Optional.empty(), HuntLobbyCompanionBridge.decodeC2sAction(withExtra));
    }
}
