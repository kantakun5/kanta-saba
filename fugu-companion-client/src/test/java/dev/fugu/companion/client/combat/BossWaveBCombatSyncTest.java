package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatStateSnapshot.TargetSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-275 Lane B3 クライアント同期テスト: TargetSnapshot の弱点・体勢任意フィールドの
 * 7 引数互換・sanitize・旧 JSON / 新 JSON のパース。
 */
class BossWaveBCombatSyncTest {

    @Test
    void legacySevenArgTargetSnapshotDefaultsStanceFields() {
        TargetSnapshot legacy =
                new TargetSnapshot(true, "Boss", 80.0, 100.0, 5.0, true, List.of("BURN"));
        assertEquals("", legacy.weakness());
        assertEquals(0.0, legacy.stance(), 1.0e-9);
        assertEquals(0.0, legacy.stanceMax(), 1.0e-9);
        assertFalse(legacy.stanceBroken());
        assertEquals(0L, legacy.staggerRemainMs());
        assertEquals(0L, legacy.stanceLockedMs());

        TargetSnapshot extended =
                new TargetSnapshot(true, "Boss", 80.0, 100.0, 5.0, true, List.of("BURN"),
                        "", 0.0, 0.0, false, 0L, 0L);
        assertEquals(extended, legacy);

        assertEquals("", TargetSnapshot.EMPTY.weakness());
        assertEquals(0.0, TargetSnapshot.EMPTY.stanceMax(), 1.0e-9);
        assertFalse(TargetSnapshot.EMPTY.active());
    }

    @Test
    void targetSnapshotSanitizesWeaknessStanceAndRemainTimes() {
        // 小文字コードは大文字化され、stance は上限へクランプされる
        TargetSnapshot normalized =
                new TargetSnapshot(true, "Boss", 1.0, 2.0, 0.0, true, List.of(),
                        " lightning ", 150.0, 100.0, true, -5L, 700_000L);
        assertEquals("LIGHTNING", normalized.weakness());
        assertEquals(100.0, normalized.stance(), 1.0e-9);
        assertEquals(0L, normalized.staggerRemainMs());
        assertEquals(TargetSnapshot.MAX_STANCE_REMAIN_MS, normalized.stanceLockedMs());

        // 英字以外を含むコード・長すぎるコードは空へ
        TargetSnapshot bogus =
                new TargetSnapshot(true, "Boss", 1.0, 2.0, 0.0, true, List.of(),
                        "FIRE2!", 10.0, Double.NaN, false, 0L, 0L);
        assertEquals("", bogus.weakness());
        assertEquals(0.0, bogus.stanceMax(), 1.0e-9);
        assertEquals(0.0, bogus.stance(), 1.0e-9);

        TargetSnapshot tooLong =
                new TargetSnapshot(true, "Boss", 1.0, 2.0, 0.0, true, List.of(),
                        "A".repeat(TargetSnapshot.MAX_WEAKNESS_CODE_CHARS + 1),
                        0.0, 0.0, false, 0L, 0L);
        assertEquals("", tooLong.weakness());

        // null コードは空、負の上限は 0
        TargetSnapshot nullCode =
                new TargetSnapshot(true, "Boss", 1.0, 2.0, 0.0, true, List.of(),
                        null, -1.0, -100.0, false, 0L, 0L);
        assertEquals("", nullCode.weakness());
        assertEquals(0.0, nullCode.stance(), 1.0e-9);
    }

    @Test
    void codecDecodesOldTargetJsonWithoutStanceKeys() {
        String json =
                """
                {
                  "v": 1,
                  "job": "warrior",
                  "mode": "COMBAT",
                  "target": {
                    "active": true,
                    "name": "古代ドラゴン",
                    "hp": 420.5,
                    "maxHp": 1000.0,
                    "dist": 8.25,
                    "boss": true,
                    "debuffs": ["BURN"]
                  }
                }
                """;
        CombatStateSnapshot snap =
                CombatProtocolCodec.decodeState(CombatProtocolCodec.encodeStateJson(json));
        assertTrue(snap.target().active());
        assertEquals("", snap.target().weakness());
        assertEquals(0.0, snap.target().stanceMax(), 1.0e-9);
        assertFalse(snap.target().stanceBroken());
        assertEquals(0L, snap.target().staggerRemainMs());
    }

    @Test
    void codecDecodesNewTargetJsonWithStanceKeys() {
        String json =
                """
                {
                  "v": 1,
                  "job": "warrior",
                  "mode": "COMBAT",
                  "target": {
                    "active": true,
                    "name": "古代ドラゴン",
                    "hp": 420.5,
                    "maxHp": 1000.0,
                    "dist": 8.25,
                    "boss": true,
                    "debuffs": ["BURN"],
                    "weakness": "LIGHTNING",
                    "stance": 42.0,
                    "stanceMax": 100.0,
                    "stanceBroken": true,
                    "staggerRemainMs": 2500,
                    "stanceLockedMs": 12345
                  }
                }
                """;
        CombatStateSnapshot snap =
                CombatProtocolCodec.decodeState(CombatProtocolCodec.encodeStateJson(json));
        assertEquals("LIGHTNING", snap.target().weakness());
        assertEquals(42.0, snap.target().stance(), 1.0e-9);
        assertEquals(100.0, snap.target().stanceMax(), 1.0e-9);
        assertTrue(snap.target().stanceBroken());
        assertEquals(2500L, snap.target().staggerRemainMs());
        assertEquals(12345L, snap.target().stanceLockedMs());
    }

    @Test
    void codecToleratesPartialStanceKeys() {
        String json =
                """
                {
                  "v": 1,
                  "job": "warrior",
                  "mode": "COMBAT",
                  "target": {
                    "active": true,
                    "name": "Boss",
                    "hp": 1.0,
                    "maxHp": 2.0,
                    "dist": 0.0,
                    "boss": true,
                    "debuffs": [],
                    "weakness": "ICE"
                  }
                }
                """;
        CombatStateSnapshot snap =
                CombatProtocolCodec.decodeState(CombatProtocolCodec.encodeStateJson(json));
        assertEquals("ICE", snap.target().weakness());
        assertEquals(0.0, snap.target().stanceMax(), 1.0e-9);
        assertEquals(0L, snap.target().stanceLockedMs());
    }
}
