package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.playerux.PetWireCodec.BackAccessoryEntry;
import dev.fugu.playerux.PetWireCodec.GearSlotEntry;
import dev.fugu.playerux.PetWireCodec.HudPetEntry;
import dev.fugu.playerux.PetWireCodec.PetAction;
import dev.fugu.playerux.PetWireCodec.PetEntry;
import dev.fugu.playerux.PetWireCodec.PetHudSnapshot;
import dev.fugu.playerux.PetWireCodec.PetSnapshot;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class PetWireCodecTest {
    @Test
    void snapshotRoundTripsAndMatchesFrozenWireSchema() {
        PetEntry wolf = new PetEntry(
                "pet-wolf-01",
                "シロ \"白狼\"\\改\n号",
                "WOLF",
                "狼",
                "WOLF_SPAWN_EGG",
                PetSnapshot.STATUS_FOLLOWING,
                "同行中",
                PetSnapshot.BEHAVIOR_AGGRESSIVE,
                "積極攻撃",
                12,
                340,
                305,
                38.5,
                44.0,
                "world",
                128,
                64,
                -240,
                true,
                true,
                0,
                "骨 / 肉類",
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
                10,
                "牙の出血＆群れ結束",
                2,
                "攻撃時40%で出血",
                "Lv15 で Rank 3 強化",
                List.of(
                        new GearSlotEntry(PetSnapshot.SLOT_HEAD, true, "DIAMOND_HELMET", "精巧な兜", "防具点 3、強靭 2", "[付加] 防御+4%"),
                        new GearSlotEntry(PetSnapshot.SLOT_CHEST, true, "DIAMOND_CHESTPLATE", "守護の鎧", "防具点 8、強靭 2", "[付加] HP+18%"),
                        new GearSlotEntry(PetSnapshot.SLOT_LEGS, false, "", "", "", ""),
                        new GearSlotEntry(PetSnapshot.SLOT_WEAPON, true, "NETHERITE_SWORD", "牙の大剣", "ペットの与ダメ +8", "[付加] 会心+15%")));

        PetEntry soulAllay = new PetEntry(
                "pet-allay-02",
                "ルリ",
                "ALLAY",
                "アレイ",
                "ALLAY_SPAWN_EGG",
                PetSnapshot.STATUS_SOUL,
                "魂の控え",
                PetSnapshot.BEHAVIOR_PASSIVE,
                "非戦闘",
                7,
                50,
                160,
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
                "Lv10 で Rank 2 強化",
                List.of());

        PetSnapshot orig = new PetSnapshot(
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

        byte[] wire = PetWireCodec.encodeSnapshotS2C(orig);
        assertEquals(PetWireCodec.MAGIC_S2C, ByteBuffer.wrap(wire).getInt(0));
        assertEquals(PetWireCodec.PROTOCOL_VERSION, wire[4]);
        String json = new String(wire, PetWireCodec.HEADER_BYTES, wire.length - PetWireCodec.HEADER_BYTES, StandardCharsets.UTF_8);
        for (String key : List.of(
                "\"open\":", "\"generation\":", "\"tab\":", "\"selectedPetId\":", "\"maxPets\":",
                "\"reviveShards\":", "\"hudEnabled\":", "\"callCooldownSec\":", "\"reviveCooldownSec\":",
                "\"notice\":", "\"pets\":[", "\"speciesLabel\":", "\"iconMaterial\":", "\"statusLabel\":",
                "\"behaviorLabel\":", "\"bondLevel\":", "\"bondXp\":", "\"bondNextXp\":", "\"worldName\":",
                "\"canHoldWeapon\":", "\"backpackEligible\":", "\"treatCooldownSec\":", "\"treatHint\":",
                "\"armorPoints\":", "\"armorToughness\":", "\"epfTotal\":", "\"affixDefensePct\":",
                "\"affixHealthPct\":", "\"affixKnockbackPct\":", "\"weaponBonus\":", "\"affixCritPct\":",
                "\"bondHpPct\":", "\"bondAtkPct\":", "\"bondSpeedPct\":", "\"passiveName\":",
                "\"passiveRank\":", "\"passiveDesc\":", "\"passiveNextUnlock\":", "\"gear\":[")) {
            assertTrue(json.contains(key), "Missing FPT1 JSON key: " + key);
        }
        assertEquals(orig, PetWireCodec.decodeSnapshotS2C(wire));
    }

    @Test
    void allSixteenActionsRoundTripAndValidateStrictly() {
        List<PetAction> actions = List.of(
                new PetAction(PetAction.TYPE_SELECT_PET, "pet-1", "", 1L),
                new PetAction(PetAction.TYPE_SET_TAB, "", "skill", 2L),
                new PetAction(PetAction.TYPE_SET_BEHAVIOR, "pet-1", "aggressive", 3L),
                new PetAction(PetAction.TYPE_TOGGLE_SIT, "pet-1", "", 4L),
                new PetAction(PetAction.TYPE_CALL_PET, "pet-1", "", 5L),
                new PetAction(PetAction.TYPE_CARRY, "pet-1", "", 6L),
                new PetAction(PetAction.TYPE_BACKPACK, "pet-1", "", 7L),
                new PetAction(PetAction.TYPE_DISMOUNT, "", "", 8L),
                new PetAction(PetAction.TYPE_FEED_TREAT, "pet-1", "", 9L),
                new PetAction(PetAction.TYPE_OPEN_GEAR, "pet-1", "", 10L),
                new PetAction(PetAction.TYPE_REVIVE_PET, "pet-1", "", 11L),
                new PetAction(PetAction.TYPE_RECLAIM_SOUL_GEAR, "pet-1", "", 12L),
                new PetAction(PetAction.TYPE_RELEASE_PET, "pet-1", "", 13L),
                new PetAction(PetAction.TYPE_TOGGLE_HUD, "", "", 14L),
                new PetAction(PetAction.TYPE_SWITCH_CLASSIC, "", "", 15L),
                new PetAction(PetAction.TYPE_CLOSE, "", "", 16L));

        for (PetAction action : actions) {
            assertTrue(action.isValid(), "Expected valid action: " + action);
            byte[] wire = PetWireCodec.encodeActionC2S(action);
            assertEquals(PetWireCodec.MAGIC_C2S, ByteBuffer.wrap(wire).getInt(0));
            assertEquals(action, PetWireCodec.decodeActionC2S(wire));
        }

        assertFalse(new PetAction("UNKNOWN", "pet-1", "", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_SELECT_PET, "", "", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_SET_TAB, "", "INVALID", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_SET_BEHAVIOR, "", "DEFENSIVE", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_SET_BEHAVIOR, "pet-1", "BERSERK", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_CALL_PET, "", "", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_REVIVE_PET, "pet-1", "", -1L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_CALL_PET, "a".repeat(65), "", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_CLOSE, "", "b".repeat(65), 0L).isValid());
        assertTrue(new PetAction(PetAction.TYPE_TOGGLE_HUD, "", "", 0L).isValid());
        assertTrue(new PetAction(PetAction.TYPE_TOGGLE_HUD, "", "ON", 0L).isValid());
        assertTrue(new PetAction(PetAction.TYPE_TOGGLE_HUD, "", "off", 0L).isValid());
        assertFalse(new PetAction(PetAction.TYPE_TOGGLE_HUD, "", "INVALID", 0L).isValid());
    }

    @Test
    void hudRoundTripsCapsAtThreeAndRejectsMalformedPayloads() {
        PetHudSnapshot hud = new PetHudSnapshot(
                true,
                List.of(
                        new HudPetEntry("p1", "ポチ", "WOLF", "WOLF_SPAWN_EGG", 5, 20.0, 24.0, "FOLLOWING", "DEFENSIVE"),
                        new HudPetEntry("p2", "ミケ", "CAT", "CAT_SPAWN_EGG", 10, 14.5, 18.0, "SITTING", "PASSIVE"),
                        new HudPetEntry("p3", "コン", "FOX", "FOX_SPAWN_EGG", 15, 30.0, 30.0, "BACKPACK", "AGGRESSIVE"),
                        new HudPetEntry("p4", "ピー", "PARROT", "PARROT_SPAWN_EGG", 20, 12.0, 12.0, "CARRIED", "STAY")));
        assertEquals(3, hud.entries().size());
        byte[] hudWire = PetWireCodec.encodeHudS2C(hud);
        assertEquals(PetWireCodec.MAGIC_HUD_S2C, ByteBuffer.wrap(hudWire).getInt(0));
        assertEquals(hud, PetWireCodec.decodeHudS2C(hudWire));

        byte[] snapWire = PetWireCodec.encodeSnapshotS2C(PetSnapshot.EMPTY);
        byte[] actionWire = PetWireCodec.encodeActionC2S(new PetAction(PetAction.TYPE_CLOSE, "", "", 0L));

        // Bad magic / cross channel
        byte[] badMagic = snapWire.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeSnapshotS2C(badMagic));
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeHudS2C(snapWire));
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeSnapshotS2C(hudWire));
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeActionC2S(snapWire));

        // Bad version
        byte[] badVersion = actionWire.clone();
        badVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeActionC2S(badVersion));

        // Oversized
        byte[] oversizedAction = new byte[PetWireCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(oversizedAction).putInt(PetWireCodec.MAGIC_C2S).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeActionC2S(oversizedAction));

        byte[] oversizedHud = new byte[PetWireCodec.MAX_HUD_S2C_BYTES + 1];
        ByteBuffer.wrap(oversizedHud).putInt(PetWireCodec.MAGIC_HUD_S2C).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeHudS2C(oversizedHud));

        byte[] oversizedSnap = new byte[PetWireCodec.MAX_S2C_BYTES + 1];
        ByteBuffer.wrap(oversizedSnap).putInt(PetWireCodec.MAGIC_S2C).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeSnapshotS2C(oversizedSnap));

        // B-207: FRONT_CRADLE round-trips cleanly over FPB1 v1 back-accessory wire
        var cradleEntry = new PetWireCodec.BackAccessoryEntry(
                "11111111-1111-1111-1111-111111111111",
                "22222222-2222-2222-2222-222222222222",
                "WOLF",
                PetWireCodec.STYLE_FRONT_CRADLE,
                "ポチ",
                12,
                0xD6CFC2,
                0xFFFFFF,
                0xD93832,
                "PALE",
                false,
                0,
                false,
                "",
                List.of());
        byte[] cradleWire = PetWireCodec.encodeBackAccessoryS2C(List.of(cradleEntry));
        var decodedCradle = PetWireCodec.decodeBackAccessoryS2C(cradleWire);
        assertEquals(1, decodedCradle.size());
        assertEquals(PetWireCodec.STYLE_FRONT_CRADLE, decodedCradle.get(0).carrierStyle());

        // Invalid UTF-8
        byte[] prefix = "{\"type\":\"CLOSE\",\"petId\":\"\",\"arg\":\"".getBytes(StandardCharsets.UTF_8);
        ByteBuffer badUtf8 = ByteBuffer.allocate(5 + prefix.length + 3);
        badUtf8.putInt(PetWireCodec.MAGIC_C2S).put((byte) 1).put(prefix).put((byte) 0xFF).put((byte) '"').put((byte) '}');
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeActionC2S(badUtf8.array()));
    }

    @Test
    void bridgeCapabilityAndRateLimiterWorkCorrectly() {
        assertTrue(PetCompanionBridge.isCompanionCapable(true, true, false));
        assertFalse(PetCompanionBridge.isCompanionCapable(false, true, false));
        assertFalse(PetCompanionBridge.isCompanionCapable(true, false, false));
        assertFalse(PetCompanionBridge.isCompanionCapable(true, true, true));

        PetCompanionBridge.RateBucket bucket = new PetCompanionBridge.RateBucket();
        long now = 10_000L;
        for (int i = 0; i < (int) PetCompanionBridge.RATE_BUCKET_CAPACITY; i++) {
            assertTrue(PetCompanionBridge.allowAction(bucket, PetAction.TYPE_CALL_PET, now));
        }
        assertFalse(PetCompanionBridge.allowAction(bucket, PetAction.TYPE_CALL_PET, now));
        assertTrue(PetCompanionBridge.allowAction(bucket, PetAction.TYPE_CLOSE, now));
        assertTrue(PetCompanionBridge.allowAction(bucket, PetAction.TYPE_CALL_PET, now + 200L));

        // Patrol B P1-1: explicit ON/OFF vs toggle
        assertTrue(PetCompanionBridge.resolveHudToggleTarget(false, "ON"));
        assertTrue(PetCompanionBridge.resolveHudToggleTarget(true, "on"));
        assertFalse(PetCompanionBridge.resolveHudToggleTarget(true, "OFF"));
        assertFalse(PetCompanionBridge.resolveHudToggleTarget(false, "off"));
        assertFalse(PetCompanionBridge.resolveHudToggleTarget(true, ""));
        assertTrue(PetCompanionBridge.resolveHudToggleTarget(false, null));

        // Patrol A P0-1 / Patrol B P1-2: reject closed session or active chest GUI
        PetCompanionBridge.SessionState openSt = new PetCompanionBridge.SessionState();
        PetCompanionBridge.SessionState closedSt = new PetCompanionBridge.SessionState();
        closedSt.open = false;
        assertTrue(PetCompanionBridge.canDispatchAction(openSt, false));
        assertFalse(PetCompanionBridge.canDispatchAction(null, false));
        assertFalse(PetCompanionBridge.canDispatchAction(closedSt, false));
        assertFalse(PetCompanionBridge.canDispatchAction(openSt, true));

        // Patrol B P2-7: -0.0d normalized to +0.0d
        PetEntry negZeroEntry = new PetEntry(
                "id", "n", "WOLF", "狼", "BONE", "FOLLOWING", "同行中", "DEFENSIVE", "防衛",
                1, 0, 50, -0.0d, -0.0d, "world", 0, 64, 0, true, true, 0, "", -0.0d, -0.0d,
                0, 0, 0, 0, -0.0d, 0, 0, 0, 0, "p", 0, "d", "n", List.of());
        assertEquals(Double.doubleToLongBits(0.0d), Double.doubleToLongBits(negZeroEntry.hp()));
        assertEquals(Double.doubleToLongBits(0.0d), Double.doubleToLongBits(negZeroEntry.maxHp()));
        assertEquals(Double.doubleToLongBits(0.0d), Double.doubleToLongBits(negZeroEntry.armorPoints()));
        assertEquals(Double.doubleToLongBits(0.0d), Double.doubleToLongBits(negZeroEntry.weaponBonus()));
        HudPetEntry negZeroHud = new HudPetEntry("id", "n", "WOLF", "BONE", 1, -0.0d, -0.0d, "FOLLOWING", "DEFENSIVE");
        assertEquals(Double.doubleToLongBits(0.0d), Double.doubleToLongBits(negZeroHud.hp()));
        assertEquals(Double.doubleToLongBits(0.0d), Double.doubleToLongBits(negZeroHud.maxHp()));
    }

    @Test
    void backAccessoryFpb1RoundTripsCapsAndRejectsMalformedPayloads() {
        assertEquals("fugu:pet_back_s2c", PetWireCodec.BACK_S2C_CHANNEL);
        assertEquals(PetWireCodec.BACK_S2C_CHANNEL, PetCompanionBridge.CHANNEL_BACK_S2C);

        List<String> twentyUuids = java.util.stream.IntStream.range(0, 20)
                .mapToObj(i -> "00000000-0000-0000-0000-" + String.format("%012d", i))
                .toList();
        BackAccessoryEntry wolfEntry = new BackAccessoryEntry(
                "player-1",
                "pet-1",
                "WOLF",
                "BONESY_CRATE",
                "ポチ \"白\"\\改",
                12,
                14451090,
                16777215,
                13382451,
                "minecraft:pale",
                true,
                4915175,
                true,
                "DIAMOND_SWORD",
                twentyUuids);
        assertEquals(16, wolfEntry.fallbackDisplayUuids().size());

        BackAccessoryEntry fishEntry = new BackAccessoryEntry(
                "player-2",
                "pet-2",
                "TROPICAL_FISH",
                "AQUARIUM_TANK",
                "ニモ",
                7,
                0xD87F33,
                0xFFFFFF,
                0xFFFFFF,
                "STRIPEY",
                false,
                0,
                false,
                "",
                List.of("disp-1", "disp-2"));

        byte[] wire = PetWireCodec.encodeBackAccessoryS2C(List.of(wolfEntry, fishEntry));
        ByteBuffer buf = ByteBuffer.wrap(wire);
        assertEquals((byte) 'F', buf.get(0));
        assertEquals((byte) 'P', buf.get(1));
        assertEquals((byte) 'B', buf.get(2));
        assertEquals((byte) '1', buf.get(3));
        assertEquals((byte) 1, buf.get(4));
        int jsonLen = buf.getInt(5);
        assertEquals(wire.length - 9, jsonLen);
        assertTrue(jsonLen <= 32_768);
        String json = new String(wire, 9, jsonLen, StandardCharsets.UTF_8);
        assertTrue(json.startsWith("{\"v\":1,\"entries\":["));
        for (String key : List.of(
                "\"playerUuid\":", "\"petEntityUuid\":", "\"species\":", "\"carrierStyle\":",
                "\"petName\":", "\"bondLevel\":", "\"primaryColor\":", "\"secondaryColor\":",
                "\"accentColor\":", "\"variantKey\":", "\"hasHelmet\":", "\"helmetColor\":",
                "\"hasWeapon\":", "\"weaponMaterial\":", "\"fallbackDisplayUuids\":[")) {
            assertTrue(json.contains(key), "Missing FPB1 key: " + key);
        }
        assertEquals(List.of(wolfEntry, fishEntry), PetWireCodec.decodeBackAccessoryS2C(wire));

        // Empty list round trip
        byte[] emptyWire = PetWireCodec.encodeBackAccessoryS2C(List.of());
        assertEquals(List.of(), PetWireCodec.decodeBackAccessoryS2C(emptyWire));

        // Cap at 64 entries
        List<BackAccessoryEntry> seventy = java.util.stream.IntStream.range(0, 70)
                .mapToObj(i -> new BackAccessoryEntry(
                        "p" + i, "e" + i, "CAT", "WOVEN_BASKET", "猫" + i, 5,
                        0xFFFFFF, 0xCCCCCC, 0x111111, "minecraft:calico",
                        false, 0, false, "", List.of()))
                .toList();
        byte[] cappedWire = PetWireCodec.encodeBackAccessoryS2C(seventy);
        assertEquals(64, PetWireCodec.decodeBackAccessoryS2C(cappedWire).size());

        // Graceful truncation when 64 large entries exceed 32 KiB JSON limit
        List<BackAccessoryEntry> oversized64 = java.util.stream.IntStream.range(0, 64)
                .mapToObj(i -> new BackAccessoryEntry(
                        "00000000-0000-0000-0000-" + String.format("%012d", i),
                        "11111111-1111-1111-1111-" + String.format("%012d", i),
                        "TROPICAL_FISH",
                        "AQUARIUM_TANK",
                        "大型ペット名_" + "あ".repeat(40) + "_" + i,
                        20,
                        0xD87F33,
                        0xFFFFFF,
                        0xFFFFFF,
                        "STRIPEY",
                        true,
                        0x4AEDD9,
                        false,
                        "",
                        twentyUuids))
                .toList();
        byte[] truncated32k = PetWireCodec.encodeBackAccessoryS2C(oversized64);
        int truncatedJsonLen = ByteBuffer.wrap(truncated32k).getInt(5);
        assertTrue(truncatedJsonLen <= PetWireCodec.MAX_BACK_JSON_BYTES);
        List<BackAccessoryEntry> decodedTruncated = PetWireCodec.decodeBackAccessoryS2C(truncated32k);
        assertTrue(decodedTruncated.size() > 0 && decodedTruncated.size() < 64);

        // Reject bad magic / version / length mismatch
        byte[] badMagic = wire.clone();
        badMagic[0] = 'X';
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeBackAccessoryS2C(badMagic));
        byte[] badVer = wire.clone();
        badVer[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeBackAccessoryS2C(badVer));
        byte[] truncated = java.util.Arrays.copyOf(wire, wire.length - 1);
        assertThrows(IllegalArgumentException.class, () -> PetWireCodec.decodeBackAccessoryS2C(truncated));
    }
}
