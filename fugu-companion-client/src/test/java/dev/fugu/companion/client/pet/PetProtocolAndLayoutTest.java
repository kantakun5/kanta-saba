package dev.fugu.companion.client.pet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.pet.PetHudSnapshot.HudPetEntry;
import dev.fugu.companion.client.pet.PetLayoutMath.Layout;
import dev.fugu.companion.client.pet.PetLayoutMath.Rect;
import dev.fugu.companion.client.pet.PetSnapshot.GearSlotEntry;
import dev.fugu.companion.client.pet.PetSnapshot.PetEntry;
import dev.fugu.companion.client.ui.McUiPalette;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PetProtocolAndLayoutTest {
    @TempDir
    Path tempDir;

    @Test
    void snapshotRoundTripPreservesAllFieldsAndHelpers() {
        PetEntry wolf =
                new PetEntry(
                        "pet-wolf-01",
                        "シロ \"白狼\"\\改\n号",
                        "WOLF",
                        "狼",
                        "BONE",
                        PetSnapshot.STATUS_FOLLOWING,
                        "同行中",
                        PetSnapshot.BEHAVIOR_AGGRESSIVE,
                        "積極攻撃",
                        12,
                        340,
                        500,
                        38.5,
                        44.0,
                        "world",
                        128,
                        64,
                        -240,
                        true,
                        true,
                        0,
                        "生の牛肉 / 骨",
                        14.5,
                        4.0,
                        8,
                        12,
                        18,
                        25,
                        7.5,
                        15,
                        90,
                        60,
                        12,
                        "牙の出血 & 群れ結束",
                        2,
                        "攻撃時40%で出血(3.0×3秒)",
                        "Lv.15でRank 3へ強化",
                        List.of(
                                new GearSlotEntry(
                                        PetSnapshot.SLOT_HEAD,
                                        true,
                                        "DIAMOND_HELMET",
                                        "精巧な兜",
                                        "防御+3 / 保護IV",
                                        "[付加] 防御+4%"),
                                new GearSlotEntry(
                                        PetSnapshot.SLOT_CHEST,
                                        true,
                                        "DIAMOND_CHESTPLATE",
                                        "守護の鎧",
                                        "防御+8 / 耐久III",
                                        "[付加] HP+18%"),
                                new GearSlotEntry(
                                        PetSnapshot.SLOT_LEGS,
                                        true,
                                        "IRON_LEGGINGS",
                                        "踏ん張り脚甲",
                                        "防御+5",
                                        "[付加] KB耐性+25%"),
                                new GearSlotEntry(
                                        PetSnapshot.SLOT_WEAPON,
                                        true,
                                        "NETHERITE_SWORD",
                                        "牙の大剣",
                                        "攻撃+7.5",
                                        "[付加] 会心+15%")));

        PetEntry soulAllay =
                new PetEntry(
                        "pet-allay-02",
                        "ルリ",
                        "ALLAY",
                        "アレイ",
                        "AMETHYST_SHARD",
                        PetSnapshot.STATUS_SOUL,
                        "魂控え",
                        PetSnapshot.BEHAVIOR_PASSIVE,
                        "非戦闘",
                        7,
                        50,
                        220,
                        0.0,
                        20.0,
                        "world_nether",
                        -12,
                        48,
                        90,
                        false,
                        false,
                        42,
                        "アメジストの欠片",
                        6.0,
                        0.0,
                        2,
                        5,
                        0,
                        0,
                        0.0,
                        0,
                        35,
                        20,
                        5,
                        "妖精の収集＆守護",
                        1,
                        "半径12m自動回収",
                        "Lv.10でRank 2へ強化",
                        List.of());

        PetSnapshot orig =
                new PetSnapshot(
                        true,
                        42L,
                        PetSnapshot.TAB_GEAR,
                        "pet-wolf-01",
                        12,
                        3,
                        true,
                        15,
                        0,
                        "魂の結晶で蘇生できます（\"テスト\"）",
                        List.of(wolf, soulAllay));

        byte[] wire = PetProtocolCodec.encodeSnapshotS2C(orig);
        PetSnapshot decoded = PetProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(orig, decoded);
        assertEquals(4, decoded.selectedPet().gear().size());
        assertEquals("pet-wolf-01", decoded.selectedPet().id());
        assertEquals(1, decoded.alivePets().size());
        assertEquals(1, decoded.soulPets().size());
        assertNotNull(decoded.findPet("PET-ALLAY-02"));
        assertNull(decoded.findPet("missing"));
        assertTrue(decoded.soulPets().get(0).isSoul());
        assertFalse(decoded.selectedPet().gearSlot(PetSnapshot.SLOT_WEAPON).displayName().isEmpty());
        assertFalse(decoded.selectedPet().gearSlot("UNKNOWN").occupied());
    }

    @Test
    void emptySnapshotAndEmptyHudRoundTripCleanly() {
        byte[] emptySnapWire = PetProtocolCodec.encodeSnapshotS2C(PetSnapshot.EMPTY);
        assertEquals(PetSnapshot.EMPTY, PetProtocolCodec.decodeSnapshotS2C(emptySnapWire));

        byte[] emptyHudWire = PetProtocolCodec.encodeHudS2C(PetHudSnapshot.EMPTY);
        assertEquals(PetHudSnapshot.EMPTY, PetProtocolCodec.decodeHudS2C(emptyHudWire));
    }

    @Test
    void allSixteenActionsRoundTripAndValidateStrictly() {
        List<PetAction> actions =
                List.of(
                        PetAction.selectPet("pet-1", 1L),
                        PetAction.setTab("skill", 2L),
                        PetAction.setBehavior("pet-1", "aggressive", 3L),
                        PetAction.toggleSit("pet-1", 4L),
                        PetAction.callPet("pet-1", 5L),
                        PetAction.carry("pet-1", 6L),
                        PetAction.backpack("pet-1", 7L),
                        PetAction.dismount(8L),
                        PetAction.feedTreat("pet-1", 9L),
                        PetAction.openGear("pet-1", 10L),
                        PetAction.revivePet("pet-1", 11L),
                        PetAction.reclaimSoulGear("pet-1", 12L),
                        PetAction.releasePet("pet-1", 13L),
                        PetAction.toggleHud(14L),
                        PetAction.toggleHud(true, 1L),
                        PetAction.toggleHud(false, 1L),
                        PetAction.switchClassic(15L),
                        PetAction.close(16L));

        for (PetAction action : actions) {
            assertTrue(action.isValid(), "Expected valid action: " + action);
            byte[] wire = PetProtocolCodec.encodeActionC2S(action);
            PetAction decoded = PetProtocolCodec.decodeActionC2S(wire);
            assertEquals(action, decoded);
        }

        assertFalse(new PetAction("UNKNOWN_ACTION", "pet-1", "", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_SELECT_PET, "", "", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_SET_TAB, "", "INVALID_TAB", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_SET_BEHAVIOR, "", "DEFENSIVE", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_SET_BEHAVIOR, "pet-1", "BERSERK", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_CALL_PET, "", "", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_REVIVE_PET, "pet-1", "", -1L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_CALL_PET, "a".repeat(65), "", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_CLOSE, "", "b".repeat(65), 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_TOGGLE_HUD, "", "MAYBE", 1L).isValid());
        assertEquals("ON", PetAction.toggleHud(true, 1L).arg());
        assertEquals("OFF", PetAction.toggleHud(false, 1L).arg());

        assertThrows(
                IllegalArgumentException.class,
                () -> PetProtocolCodec.encodeActionC2S(new PetAction("BAD", "pet-1", "", 0L)));
    }

    @Test
    void hudSnapshotCapsAtThreeEntriesAndRoundTrips() {
        List<HudPetEntry> fourEntries =
                List.of(
                        new HudPetEntry("p1", "ポチ", "WOLF", "BONE", 5, 20.0, 24.0, "FOLLOWING", "DEFENSIVE"),
                        new HudPetEntry("p2", "ミケ", "CAT", "COD", 10, 14.5, 18.0, "SITTING", "PASSIVE"),
                        new HudPetEntry("p3", "コン", "FOX", "SWEET_BERRIES", 15, 30.0, 30.0, "BACKPACK", "AGGRESSIVE"),
                        new HudPetEntry("p4", "ピー", "PARROT", "FEATHER", 20, 12.0, 12.0, "CARRIED", "STAY"));
        PetHudSnapshot hud = new PetHudSnapshot(true, fourEntries);
        assertEquals(3, hud.entries().size());
        assertEquals("p3", hud.entries().get(2).id());

        byte[] wire = PetProtocolCodec.encodeHudS2C(hud);
        PetHudSnapshot decoded = PetProtocolCodec.decodeHudS2C(wire);
        assertEquals(hud, decoded);
    }

    @Test
    void codecRejectsBadMagicBadVersionOversizedAndInvalidUtf8() {
        byte[] snapWire = PetProtocolCodec.encodeSnapshotS2C(PetSnapshot.EMPTY);
        byte[] hudWire = PetProtocolCodec.encodeHudS2C(PetHudSnapshot.EMPTY);
        byte[] actionWire = PetProtocolCodec.encodeActionC2S(PetAction.close());

        // Bad magic & cross-channel mismatch
        byte[] badMagic = snapWire.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeSnapshotS2C(badMagic));
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeHudS2C(snapWire));
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeSnapshotS2C(hudWire));
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeActionC2S(snapWire));

        // Bad version
        byte[] badVersion = actionWire.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeActionC2S(badVersion));

        // Too short / null
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeSnapshotS2C(null));
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeSnapshotS2C(new byte[5]));

        // Oversized payloads
        byte[] oversizedAction = new byte[PetProtocolCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(oversizedAction).putInt(PetProtocolCodec.MAGIC_C2S).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeActionC2S(oversizedAction));

        byte[] oversizedHud = new byte[PetProtocolCodec.MAX_HUD_S2C_BYTES + 1];
        ByteBuffer.wrap(oversizedHud).putInt(PetProtocolCodec.MAGIC_HUD_S2C).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeHudS2C(oversizedHud));

        byte[] oversizedSnap = new byte[PetProtocolCodec.MAX_S2C_BYTES + 1];
        ByteBuffer.wrap(oversizedSnap).putInt(PetProtocolCodec.MAGIC_S2C).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeSnapshotS2C(oversizedSnap));

        // Invalid UTF-8 sequence inside framed payload
        byte[] badUtf8Json = "{\"type\":\"CLOSE\",\"petId\":\"\",\"arg\":\"".getBytes(StandardCharsets.UTF_8);
        ByteBuffer badUtf8Buf = ByteBuffer.allocate(5 + badUtf8Json.length + 3);
        badUtf8Buf.putInt(PetProtocolCodec.MAGIC_C2S);
        badUtf8Buf.put((byte) 1);
        badUtf8Buf.put(badUtf8Json);
        badUtf8Buf.put((byte) 0xFF);
        badUtf8Buf.put((byte) '"');
        badUtf8Buf.put((byte) '}');
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeActionC2S(badUtf8Buf.array()));

        // Unknown action type on decode
        byte[] unknownJson = "{\"type\":\"HACK\",\"petId\":\"\",\"arg\":\"\",\"generation\":0}".getBytes(StandardCharsets.UTF_8);
        ByteBuffer unknownBuf = ByteBuffer.allocate(5 + unknownJson.length);
        unknownBuf.putInt(PetProtocolCodec.MAGIC_C2S);
        unknownBuf.put((byte) 1);
        unknownBuf.put(unknownJson);
        assertThrows(IllegalArgumentException.class, () -> PetProtocolCodec.decodeActionC2S(unknownBuf.array()));
    }

    @Test
    void layoutFitsAndDoesNotOverlapAcrossStandardWindowSizes() {
        int[][] sizes = {
            {427, 240},
            {455, 256},
            {480, 270},
            {640, 360},
            {854, 480},
            {960, 540},
            {1920, 1080}
        };
        for (int[] s : sizes) {
            int sw = s[0];
            int sh = s[1];
            Layout layout = PetLayoutMath.compute(sw, sh);
            Rect screen = new Rect(0, 0, sw, sh);

            assertTrue(screen.containsRect(layout.panel()));
            assertTrue(screen.containsRect(layout.tabBar()));
            assertFalse(layout.leftPane().intersects(layout.rightPane()));

            assertTrue(layout.leftPane().containsRect(layout.leftHeader()));
            assertTrue(layout.leftPane().containsRect(layout.petListWell()));
            assertTrue(layout.leftPane().containsRect(layout.leftFooter()));
            assertTrue(layout.leftFooter().containsRect(layout.shardPill()));
            assertTrue(layout.leftFooter().containsRect(layout.hudToggleButton()));
            assertFalse(layout.shardPill().intersects(layout.hudToggleButton()));
            assertFalse(layout.leftHeader().intersects(layout.petListWell()));
            assertFalse(layout.petListWell().intersects(layout.leftFooter()));

            assertTrue(layout.rightPane().containsRect(layout.rightHeader()));
            assertTrue(layout.rightPane().containsRect(layout.contentWell()));
            assertTrue(layout.rightPane().containsRect(layout.actionBar()));
            assertTrue(layout.rightPane().containsRect(layout.noticeBar()));
            assertFalse(layout.rightHeader().intersects(layout.contentWell()));
            assertFalse(layout.contentWell().intersects(layout.actionBar()));
            assertFalse(layout.actionBar().intersects(layout.noticeBar()));

            for (int t = 0; t < PetLayoutMath.TAB_COUNT; t++) {
                Rect tab = layout.tabRect(t);
                assertTrue(layout.tabBar().containsRect(tab));
                if (t > 0) {
                    assertFalse(layout.tabRect(t - 1).intersects(tab));
                }
            }
            Rect gearSummary = PetLayoutMath.gearSummaryRect(layout);
            assertTrue(layout.contentWell().containsRect(gearSummary));
            assertTrue(gearSummary.y() >= layout.contentWell().y() + 4);
            assertTrue(gearSummary.x() >= layout.contentWell().x() + 4);
            assertTrue(gearSummary.right() <= layout.contentWell().right() - 4);
            assertTrue(gearSummary.bottom() <= layout.contentWell().bottom() - 2);
            assertFalse(gearSummary.intersects(layout.actionBar()));
            for (int g = 0; g < PetLayoutMath.GEAR_SLOT_COUNT; g++) {
                Rect slot = PetLayoutMath.gearSlotRect(layout, g);
                assertEquals(slot, layout.gearSlotRect(g));
                assertTrue(layout.contentWell().containsRect(slot));
                assertTrue(slot.y() >= layout.contentWell().y() + 4);
                assertTrue(slot.x() >= layout.contentWell().x() + 4);
                assertTrue(slot.right() <= layout.contentWell().right() - 4);
                assertFalse(slot.intersects(gearSummary));
                assertFalse(slot.intersects(layout.actionBar()));
                if (g >= 2) {
                    assertTrue(slot.bottom() + 4 <= gearSummary.y());
                }
                for (int prev = 0; prev < g; prev++) {
                    assertFalse(layout.gearSlotRect(prev).intersects(slot));
                }
            }
            Rect scrollHint = layout.petScrollHintRect();
            assertTrue(layout.petListWell().containsRect(scrollHint));
            for (int r = 0; r < PetLayoutMath.DEFAULT_LEFT_VISIBLE_SLOTS; r++) {
                Rect row = PetLayoutMath.petRowRect(layout, r, true);
                assertTrue(layout.petListWell().containsRect(row));
                assertFalse(row.intersects(scrollHint));
            }
            for (int b = 0; b < PetLayoutMath.BEHAVIOR_COUNT; b++) {
                Rect btn = layout.behaviorButtonRect(b);
                assertTrue(layout.contentWell().containsRect(btn));
                if (b > 0) {
                    assertFalse(layout.behaviorButtonRect(b - 1).intersects(btn));
                }
            }
            for (int a = 0; a < 4; a++) {
                Rect act = layout.actionButtonRect(a, 4);
                assertTrue(layout.actionBar().containsRect(act));
                if (a > 0) {
                    assertFalse(layout.actionButtonRect(a - 1, 4).intersects(act));
                }
            }
            List<Rect> weighted = layout.actionButtonRects(new int[] {42, 42, 33, 42, 33, 24, 42});
            assertEquals(7, weighted.size());
            for (int w = 0; w < weighted.size(); w++) {
                Rect act = weighted.get(w);
                assertTrue(layout.actionBar().containsRect(act));
                if (w > 0) {
                    assertFalse(weighted.get(w - 1).intersects(act));
                }
            }

            List<Rect> hudRects = PetLayoutMath.computeHudRects(sw, sh, 3);
            assertEquals(3, hudRects.size());
            for (int i = 0; i < hudRects.size(); i++) {
                Rect card = hudRects.get(i);
                assertTrue(screen.containsRect(card));
                assertEquals(PetLayoutMath.HUD_ORIGIN_X, card.x());
                assertEquals(PetLayoutMath.HUD_CARD_HEIGHT, card.height());
                assertTrue(card.width() <= PetLayoutMath.HUD_WIDTH);
                assertTrue(card.right() < sw / 2);
                assertTrue(card.bottom() <= sh - PetLayoutMath.HUD_CHAT_CLEARANCE);
                if (i == 0) {
                    assertEquals(PetLayoutMath.HUD_ORIGIN_Y, card.y());
                } else {
                    assertFalse(hudRects.get(i - 1).intersects(card));
                }
            }
        }
    }

    @Test
    void paletteColorsMeetWcagAaContrast() {
        String[] statuses = {
            PetSnapshot.STATUS_FOLLOWING,
            PetSnapshot.STATUS_SITTING,
            PetSnapshot.STATUS_CARRIED,
            PetSnapshot.STATUS_BACKPACK,
            PetSnapshot.STATUS_REMOTE,
            PetSnapshot.STATUS_SOUL
        };
        for (String status : statuses) {
            assertTrue(
                    McUiPalette.contrastRatio(
                                    PetLayoutMath.statusBadgeColor(status), McUiPalette.MICRO_TAG_BG)
                            >= 4.5,
                    "Status badge contrast failed for " + status);
            assertTrue(
                    McUiPalette.contrastRatio(
                                    PetLayoutMath.statusTextColorOnLight(status), McUiPalette.PANEL_BG)
                            >= 4.5,
                    "Status light contrast failed for " + status);
            assertTrue(
                    McUiPalette.contrastRatio(
                                    PetLayoutMath.statusTextColorOnLight(status), McUiPalette.PARCHMENT_BG)
                            >= 4.5,
                    "Status parchment contrast failed for " + status);
        }

        String[] behaviors = {
            PetSnapshot.BEHAVIOR_AGGRESSIVE,
            PetSnapshot.BEHAVIOR_DEFENSIVE,
            PetSnapshot.BEHAVIOR_PASSIVE,
            PetSnapshot.BEHAVIOR_STAY
        };
        for (String behavior : behaviors) {
            assertTrue(
                    McUiPalette.contrastRatio(
                                    PetLayoutMath.behaviorBadgeColor(behavior), McUiPalette.MICRO_TAG_BG)
                            >= 4.5,
                    "Behavior badge contrast failed for " + behavior);
            assertTrue(
                    McUiPalette.contrastRatio(
                                    PetLayoutMath.behaviorTextColorOnLight(behavior), McUiPalette.PANEL_BG)
                            >= 4.5,
                    "Behavior light contrast failed for " + behavior);
        }

        int[] creamAndStoneInks = {
            McUiPalette.INK_PRIMARY,
            McUiPalette.INK_SECONDARY,
            McUiPalette.INK_AMBER,
            McUiPalette.INK_GREEN,
            McUiPalette.INK_BLUE,
            McUiPalette.INK_RED
        };
        int[] lightBgs = {McUiPalette.CREAM_PARCHMENT_BG, McUiPalette.PARCHMENT_BG, McUiPalette.PANEL_BG};
        for (int bg : lightBgs) {
            for (int fg : creamAndStoneInks) {
                double ratio = McUiPalette.contrastRatio(fg, bg);
                assertTrue(
                        ratio >= 4.5,
                        String.format(
                                "Foreground 0x%08X on 0x%08X must meet WCAG AA (4.5:1), actual=%.2f",
                                fg, bg, ratio));
            }
        }
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_SECONDARY, McUiPalette.CREAM_PARCHMENT_BG) >= 4.5,
                "TEXT_SECONDARY ([未解放]) on CREAM_PARCHMENT_BG must meet WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_SECONDARY, McUiPalette.PARCHMENT_BG) >= 4.5,
                "TEXT_SECONDARY ([未解放]) on PARCHMENT_BG must meet WCAG AA");
        for (int tileBg : new int[] {McUiPalette.SLOT_TILE_BG, McUiPalette.SLOT_TILE_HOVER}) {
            for (int fg : new int[] {McUiPalette.INK_PRIMARY, McUiPalette.INK_SECONDARY, McUiPalette.INK_RED}) {
                double ratio = McUiPalette.contrastRatio(fg, tileBg);
                assertTrue(
                        ratio >= 4.5,
                        String.format("Tile ink 0x%08X on 0x%08X failed WCAG AA: %.2f", fg, tileBg, ratio));
            }
        }
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.INK_PRIMARY, McUiPalette.WELL_BG) >= 4.5,
                "INK_PRIMARY on WELL_BG (shard counter & scroll hint) must meet WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.INK_PRIMARY, McUiPalette.CARD_BG_DISABLED) >= 4.5,
                "INK_PRIMARY on CARD_BG_DISABLED must meet WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_DANGER, McUiPalette.CARD_BG_DISABLED) >= 4.5,
                "TEXT_DANGER on CARD_BG_DISABLED must meet WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_ON_DISABLED, McUiPalette.DISABLED_BTN_BG) >= 4.5,
                "TEXT_ON_DISABLED on DISABLED_BTN_BG must meet WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_PRIMARY, McUiPalette.SLOT_TILE_BG) >= 4.5,
                "TEXT_PRIMARY on SLOT_TILE_BG must meet WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_PRIMARY, McUiPalette.SLOT_TILE_LOCKED)
                        >= 4.5,
                "TEXT_PRIMARY on SLOT_TILE_LOCKED must meet WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_PRICE_GOLD, McUiPalette.PARCHMENT_BG)
                        >= 4.5,
                "TEXT_PRICE_GOLD on PARCHMENT_BG must meet WCAG AA");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_ON_DISABLED, McUiPalette.CARD_BG_DISABLED)
                        >= 4.5,
                "TEXT_ON_DISABLED on CARD_BG_DISABLED must meet WCAG AA");

        assertEquals(McUiPalette.BAR_GOOD, PetLayoutMath.hpBarColor(18.0, 20.0));
        assertEquals(McUiPalette.BAR_MID, PetLayoutMath.hpBarColor(9.0, 20.0));
        assertEquals(McUiPalette.BAR_LOW, PetLayoutMath.hpBarColor(4.0, 20.0));
        assertEquals("18/20", PetLayoutMath.formatHp(18.0, 20.0));
        assertEquals("18.5/20.0", PetLayoutMath.formatHp(18.5, 20.0));
    }

    @Test
    void clientStatePersistsHudPropertiesAndResetsCleanly() throws Exception {
        PetClientState state = new PetClientState();
        state.ensureLoaded(tempDir);

        Path props = tempDir.resolve("config").resolve("fugu-companion").resolve("pet_hud.properties");
        assertTrue(Files.isRegularFile(props));
        assertTrue(state.hudLocallyEnabled());

        assertFalse(state.toggleHudLocallyEnabled());
        assertFalse(state.hudLocallyEnabled());

        PetClientState reloaded = new PetClientState();
        reloaded.ensureLoaded(tempDir);
        assertFalse(reloaded.hudLocallyEnabled());

        // Corrupt/invalid properties fall back to default true
        Path corruptFile = tempDir.resolve("corrupt_pet_hud.properties");
        Files.writeString(corruptFile, "hudLocallyEnabled=not_a_boolean\n", StandardCharsets.UTF_8);
        PetClientState corruptState = new PetClientState();
        corruptState.loadFromFile(corruptFile);
        assertTrue(corruptState.hudLocallyEnabled());

        // Snapshot & HUD bytes update + reset
        byte[] snapWire = PetProtocolCodec.encodeSnapshotS2C(PetSnapshot.EMPTY);
        PetHudSnapshot hud =
                new PetHudSnapshot(
                        true,
                        List.of(
                                new HudPetEntry(
                                        "p1", "ポチ", "WOLF", "BONE", 3, 18.0, 20.0, "FOLLOWING", "DEFENSIVE")));
        byte[] hudWire = PetProtocolCodec.encodeHudS2C(hud);

        reloaded.onSnapshotBytes(snapWire);
        reloaded.onHudBytes(hudWire);
        assertTrue(reloaded.hasSnapshot());
        assertTrue(reloaded.hasHudSnapshot());
        assertFalse(reloaded.shouldRenderHud()); // hudLocallyEnabled is false
        reloaded.setHudLocallyEnabled(true);
        assertTrue(reloaded.shouldRenderHud());

        reloaded.reset();
        assertFalse(reloaded.hasSnapshot());
        assertFalse(reloaded.hasHudSnapshot());
        assertEquals(PetSnapshot.EMPTY, reloaded.snapshot());
        assertEquals(PetHudSnapshot.EMPTY, reloaded.hudSnapshot());
        assertFalse(reloaded.shouldRenderHud());
    }
}
