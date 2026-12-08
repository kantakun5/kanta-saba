package dev.fugu.companion.client.craft;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.craft.WorkbenchPanelSnapshot.RarityOdds;
import dev.fugu.companion.client.ui.McUiPalette;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

final class WorkbenchProtocolCodecTest {
    private static WorkbenchPanelSnapshot sampleLv3() {
        return new WorkbenchPanelSnapshot(
                3,
                5,
                132,
                60,
                150,
                18,
                List.of(
                        new RarityOdds(493, 440),
                        new RarityOdds(271, 281),
                        new RarityOdds(138, 156),
                        new RarityOdds(64, 76),
                        new RarityOdds(34, 46)));
    }

    @Test
    void roundTripMatchesExact44ByteWireFormat() {
        WorkbenchPanelSnapshot original = sampleLv3();
        byte[] encoded = WorkbenchProtocolCodec.encodeS2C(original);
        assertEquals(WorkbenchProtocolCodec.EXACT_V1_BYTES, encoded.length);

        WorkbenchPanelSnapshot decoded = WorkbenchProtocolCodec.decodeS2C(encoded);
        assertEquals(original, decoded);
        assertFalse(decoded.isMaxLevel());
        assertEquals(0.8f, decoded.progressRatio(), 0.001f);
        assertEquals(-53, decoded.odds().get(0).deltaTenths());
        assertEquals(12, decoded.odds().get(4).deltaTenths());
        assertEquals("49.3%", WorkbenchPanelSnapshot.formatTenths(493));
        assertEquals("+1.2%", WorkbenchPanelSnapshot.formatSignedDeltaTenths(12));
        assertEquals("-5.3%", WorkbenchPanelSnapshot.formatSignedDeltaTenths(-53));
        assertEquals("±0.0%", WorkbenchPanelSnapshot.formatSignedDeltaTenths(0));
    }

    @Test
    void rejectsMalformedTruncatedOversizedAndOutOfRangePayloads() {
        byte[] valid = WorkbenchProtocolCodec.encodeS2C(sampleLv3());

        assertThrows(IllegalArgumentException.class, () -> WorkbenchProtocolCodec.decodeS2C(null));
        assertThrows(IllegalArgumentException.class, () -> WorkbenchProtocolCodec.decodeS2C(new byte[0]));
        assertThrows(
                IllegalArgumentException.class,
                () -> WorkbenchProtocolCodec.decodeS2C(Arrays.copyOf(valid, valid.length - 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> WorkbenchProtocolCodec.decodeS2C(Arrays.copyOf(valid, valid.length + 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> WorkbenchProtocolCodec.decodeS2C(new byte[WorkbenchProtocolCodec.MAX_S2C_BYTES + 1]));

        byte[] badMagic = valid.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> WorkbenchProtocolCodec.decodeS2C(badMagic));

        byte[] badVersion = valid.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> WorkbenchProtocolCodec.decodeS2C(badVersion));

        byte[] badLevel = valid.clone();
        badLevel[5] = 9; // level > maxLevel (5)
        assertThrows(IllegalArgumentException.class, () -> WorkbenchProtocolCodec.decodeS2C(badLevel));

        byte[] badRarityCount = valid.clone();
        badRarityCount[23] = 4;
        assertThrows(IllegalArgumentException.class, () -> WorkbenchProtocolCodec.decodeS2C(badRarityCount));

        byte[] badTenths = valid.clone();
        badTenths[24] = 0x04;
        badTenths[25] = 0x00; // 1024 > 1000
        assertThrows(IllegalArgumentException.class, () -> WorkbenchProtocolCodec.decodeS2C(badTenths));
    }

    @Test
    void rarityAndInkColorsMeetWcagAaContrastOnStonePanelAndGrain() {
        // Plain #C6C6C6 stone and darkest stone-grain composite (#C6C6C6 blended with 11% #686868 = #BCBCBC).
        int[] backgrounds = {McUiPalette.PANEL_BG, 0xFFBCBCBC};
        for (int bg : backgrounds) {
            double rarityTarget = bg == McUiPalette.PANEL_BG ? 5.0 : 4.8;
            double inkTarget = bg == McUiPalette.PANEL_BG ? 5.0 : 4.5;
            for (int i = 0; i < WorkbenchPanelSnapshot.RARITY_COUNT; i++) {
                int argb = WorkbenchPanelSnapshot.rarityColorArgb(i);
                double ratio = McUiPalette.contrastRatio(argb, bg);
                assertTrue(
                        ratio >= rarityTarget,
                        "rarity " + i + " on " + Integer.toHexString(bg) + " contrast ratio was " + ratio);
                assertFalse(WorkbenchPanelSnapshot.rarityLabel(i, false).isBlank());
                assertFalse(WorkbenchPanelSnapshot.rarityLabel(i, true).isBlank());
            }
            for (int ink :
                    new int[] {
                        McUiPalette.INK_PRIMARY,
                        McUiPalette.INK_SECONDARY,
                        McUiPalette.INK_GREEN,
                        McUiPalette.INK_AMBER
                    }) {
                double ratio = McUiPalette.contrastRatio(ink, bg);
                assertTrue(
                        ratio >= inkTarget,
                        "ink " + Integer.toHexString(ink) + " on " + Integer.toHexString(bg) + " contrast=" + ratio);
            }
        }
    }

}
