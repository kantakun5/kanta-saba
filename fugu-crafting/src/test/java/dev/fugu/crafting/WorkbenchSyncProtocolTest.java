package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

final class WorkbenchSyncProtocolTest {
    @Test
    void encodesExactFwb1WireLayoutAcrossLevelsAndMatchesCraftGui() throws IOException {
        CraftTables tables = CraftTables.defaults();

        // Lv.1 (count=0, next=20)
        byte[] lv1 = WorkbenchSyncProtocol.encodeSnapshot(0, tables);
        assertEquals(44, lv1.length);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(lv1))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            assertArrayEquals(WorkbenchSyncProtocol.MAGIC, magic);
            assertEquals(1, in.readUnsignedByte());
            assertEquals(1, in.readUnsignedByte());
            assertEquals(5, in.readUnsignedByte());
            assertEquals(0, in.readInt());
            assertEquals(0, in.readInt());
            assertEquals(20, in.readInt());
            assertEquals(20, in.readInt());
            assertEquals(5, in.readUnsignedByte());
            // Common: 60.0% -> 54.6%, Uncommon: 25.0% -> 26.1%, Rare: 10.0% -> 11.9%, Epic: 4.0% -> 5.2%, Legendary: 1.0% -> 2.2%
            int[] expectedCur = {600, 250, 100, 40, 10};
            int[] expectedNext = {546, 261, 119, 52, 22};
            for (int i = 0; i < 5; i++) {
                assertEquals(expectedCur[i], in.readUnsignedShort(), "cur[" + i + "]");
                assertEquals(expectedNext[i], in.readUnsignedShort(), "next[" + i + "]");
            }
            assertEquals(0, in.available());
        }

        // Lv.3 (count=132, curThreshold=60, nextThreshold=150, toNext=18)
        byte[] lv3 = WorkbenchSyncProtocol.encodeSnapshot(132, tables);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(lv3))) {
            in.skipBytes(5);
            assertEquals(3, in.readUnsignedByte());
            assertEquals(5, in.readUnsignedByte());
            assertEquals(132, in.readInt());
            assertEquals(60, in.readInt());
            assertEquals(150, in.readInt());
            assertEquals(18, in.readInt());
            assertEquals(5, in.readUnsignedByte());
            assertEquals(493, in.readUnsignedShort());
            assertEquals(440, in.readUnsignedShort());
        }

        // Lv.5 max (count=312 -> next==cur, toNext==0)
        byte[] lv5 = WorkbenchSyncProtocol.encodeSnapshot(312, tables);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(lv5))) {
            in.skipBytes(5);
            assertEquals(5, in.readUnsignedByte());
            assertEquals(5, in.readUnsignedByte());
            assertEquals(312, in.readInt());
            assertEquals(300, in.readInt());
            assertEquals(300, in.readInt());
            assertEquals(0, in.readInt());
            assertEquals(5, in.readUnsignedByte());
            for (int i = 0; i < 5; i++) {
                int cur = in.readUnsignedShort();
                int next = in.readUnsignedShort();
                assertEquals(cur, next, "max level delta must be 0");
            }
        }

        // Parity with CraftGui.levelOddsLines across all 5 levels.
        for (int level = 1; level <= 5; level++) {
            List<String> guiLines = CraftGui.levelOddsLines(tables, level);
            int[] tenths = WorkbenchSyncProtocol.oddsTenths(tables, level);
            for (int i = 0; i < 5; i++) {
                assertTrue(
                        guiLines.get(i).endsWith(": " + WorkbenchSyncProtocol.formatTenths(tenths[i])),
                        "level=" + level + " rarity=" + i + " line=" + guiLines.get(i));
            }
        }
    }

    @Test
    void handlesNegativeCountNullTablesFormattingAndChannelCheck() throws IOException {
        byte[] neg = WorkbenchSyncProtocol.encodeSnapshot(-50, null);
        assertEquals(44, neg.length);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(neg))) {
            in.skipBytes(5);
            assertEquals(1, in.readUnsignedByte());
            assertEquals(5, in.readUnsignedByte());
            assertEquals(0, in.readInt());
        }

        assertEquals("0.0%", WorkbenchSyncProtocol.formatTenths(-5));
        assertEquals("100.0%", WorkbenchSyncProtocol.formatTenths(1500));
        assertEquals("+1.2%", WorkbenchSyncProtocol.formatSignedDeltaTenths(12));
        assertEquals("-5.4%", WorkbenchSyncProtocol.formatSignedDeltaTenths(-54));
        assertEquals("±0.0%", WorkbenchSyncProtocol.formatSignedDeltaTenths(0));

        assertFalse(WorkbenchCompanionSync.isChannelListening(null));
        assertFalse(WorkbenchCompanionSync.isChannelListening(List.of()));
        assertFalse(WorkbenchCompanionSync.isChannelListening(List.of("fugu:state_s2c")));
        assertTrue(WorkbenchCompanionSync.isChannelListening(List.of("fugu:craft_wb_s2c")));
        assertTrue(WorkbenchCompanionSync.isChannelListening(List.of("FUGU:CRAFT_WB_S2C")));
    }
}
