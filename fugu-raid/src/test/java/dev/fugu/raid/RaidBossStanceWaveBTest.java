package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossHitContext;
import dev.fugu.api.combat.BossStanceRegistry;
import dev.fugu.api.combat.BossStanceRules;
import dev.fugu.api.combat.BossStanceTracker;
import dev.fugu.api.combat.BossStanceTracker.GainResult;
import dev.fugu.api.combat.BossStanceTuning;
import dev.fugu.api.combat.BossStanceView;
import dev.fugu.api.combat.BossWeaknessCatalog;
import dev.fugu.raid.RaidUiWireCodec.PlayerStatsInfo;
import dev.fugu.raid.RaidUiWireCodec.Snapshot;
import dev.fugu.raid.RaidUiWireCodec.TierInfo;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * B-275 Lane B2（レイド深化）の単体テスト。
 *
 * <p>共通コアは編集せず、レイド側の純 Java ヘルパ（{@link RaidBossStanceBridge} /
 * {@link RaidWardenShield} / {@link RaidWardenGeometry} / {@link RaidArchLichCastTracker} /
 * {@link RaidVoidPunishTracker}）、{@link RaidConfig#stanceTuning()}、弱点カタログ一致、
 * 既存ブレイク窓凍結・柱破壊 +25 の遅延発動、{@link RaidUiWireCodec} の任意フィールド、
 * {@link RaidLobbyGui} lore、サービス入口（シグナル・柱破壊）を固定する。サービス統合の
 * うち Bukkit テレグラフ実体に依存する経路は純 Java ヘルパ側で厚く固定する。</p>
 */
final class RaidBossStanceWaveBTest {
    private static final double EPS = 1e-9;
    private static final Logger LOGGER = Logger.getLogger("RaidBossStanceWaveBTest");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @BeforeEach
    void clearRegistryBefore() {
        BossStanceRegistry.clearAll();
    }

    @AfterEach
    void clearRegistryAfter() {
        BossStanceRegistry.clearAll();
    }

    // ------------------------------------------------------------------ 弱点・ID

    @Test
    void レイド4ボスのボスIDと弱点がカタログと一致する() {
        assertEquals("iron_warden", RaidBossArchetype.IRON_WARDEN.bossId());
        assertEquals("arch_lich", RaidBossArchetype.ARCH_LICH.bossId());
        assertEquals("forge_titan", RaidBossArchetype.FORGE_TITAN.bossId());
        assertEquals("void_sovereign", RaidBossArchetype.VOID_SOVEREIGN.bossId());

        assertEquals(BossElement.LIGHTNING, RaidBossArchetype.IRON_WARDEN.weakness());
        assertEquals(BossElement.LIGHT, RaidBossArchetype.ARCH_LICH.weakness());
        assertEquals(BossElement.ICE, RaidBossArchetype.FORGE_TITAN.weakness());
        assertEquals(BossElement.LIGHT, RaidBossArchetype.VOID_SOVEREIGN.weakness());

        for (RaidBossArchetype arch : RaidBossArchetype.values()) {
            assertEquals(
                    BossWeaknessCatalog.elementForBossId(arch.bossId()).orElseThrow(),
                    arch.weakness(),
                    arch.name());
            assertTrue(
                    BossWeaknessCatalog.isWeakness(arch.bossId(), arch.weakness()),
                    arch.name());
        }
    }

    // ------------------------------------------------------------------ RaidConfig

    private static final class TestFileConfiguration extends FileConfiguration {
        @Override
        public String saveToString() {
            return "";
        }

        @Override
        public void loadFromString(String contents) {
            throw new UnsupportedOperationException();
        }
    }

    private static RaidConfig configWith(Object... keyValues) {
        TestFileConfiguration yaml = new TestFileConfiguration();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            yaml.set((String) keyValues[i], keyValues[i + 1]);
        }
        return new RaidConfig(TestPluginSupport.plugin(yaml, LOGGER));
    }

    @Test
    void stanceTuning未設定時は既定値になる() {
        BossStanceTuning tuning = configWith().stanceTuning();
        assertEquals(BossStanceRules.GAIN_NORMAL, tuning.gainNormal(), EPS);
        assertEquals(BossStanceRules.GAIN_WEAK, tuning.gainWeak(), EPS);
        assertEquals(BossStanceRules.GAIN_JUST_DODGE, tuning.gainJustDodge(), EPS);
        assertEquals(BossStanceRules.GAIN_COUNTER, tuning.gainCounter(), EPS);
        assertEquals(BossStanceRules.GAIN_PART_BREAK, tuning.gainPartBreak(), EPS);
        assertEquals(BossStanceRules.BREAK_DURATION_MS, tuning.breakDurationMs());
        assertEquals(BossStanceRules.BREAK_DAMAGE_MULTIPLIER, tuning.breakDamageMultiplier(), EPS);
        assertEquals(BossStanceRules.LOCK_DURATION_MS, tuning.lockDurationMs());
    }

    @Test
    void stanceTuning設定値を読みミリ秒はlongへ変換する() {
        BossStanceTuning tuning =
                configWith(
                                "raid.stance.gain-normal", 3.5,
                                "raid.stance.gain-weak", 7.0,
                                "raid.stance.gain-just-dodge", 10.0,
                                "raid.stance.gain-counter", 11.0,
                                "raid.stance.gain-part-break", 30.0,
                                "raid.stance.break-duration-ms", 2500.9,
                                "raid.stance.break-damage-multiplier", 2.0,
                                "raid.stance.lock-duration-ms", 5000)
                        .stanceTuning();
        assertEquals(3.5, tuning.gainNormal(), EPS);
        assertEquals(7.0, tuning.gainWeak(), EPS);
        assertEquals(10.0, tuning.gainJustDodge(), EPS);
        assertEquals(11.0, tuning.gainCounter(), EPS);
        assertEquals(30.0, tuning.gainPartBreak(), EPS);
        assertEquals(2500L, tuning.breakDurationMs(), "小数部は切り捨て");
        assertEquals(2.0, tuning.breakDamageMultiplier(), EPS);
        assertEquals(5000L, tuning.lockDurationMs());
    }

    @Test
    void stanceTuning不正値は既定へ過大値は上限へクランプされる() {
        BossStanceTuning tuning =
                configWith(
                                "raid.stance.gain-normal", -1.0,
                                "raid.stance.gain-weak", Double.NaN,
                                "raid.stance.gain-just-dodge", Double.POSITIVE_INFINITY,
                                "raid.stance.gain-counter", 500.0,
                                "raid.stance.gain-part-break", 500.0,
                                "raid.stance.break-duration-ms", 0,
                                "raid.stance.break-damage-multiplier", 0.0,
                                "raid.stance.lock-duration-ms", -5)
                        .stanceTuning();
        assertEquals(2.0, tuning.gainNormal(), EPS);
        assertEquals(4.0, tuning.gainWeak(), EPS);
        assertEquals(12.0, tuning.gainJustDodge(), EPS);
        assertEquals(100.0, tuning.gainCounter(), EPS);
        assertEquals(100.0, tuning.gainPartBreak(), EPS);
        assertEquals(3000L, tuning.breakDurationMs());
        assertEquals(1.5, tuning.breakDamageMultiplier(), EPS);
        assertEquals(20000L, tuning.lockDurationMs());

        BossStanceTuning over =
                configWith(
                                "raid.stance.break-duration-ms", 999_999,
                                "raid.stance.break-damage-multiplier", 99.0,
                                "raid.stance.lock-duration-ms", 9_999_999)
                        .stanceTuning();
        assertEquals(60_000L, over.breakDurationMs());
        assertEquals(10.0, over.breakDamageMultiplier(), EPS);
        assertEquals(600_000L, over.lockDurationMs());
    }

    // ------------------------------------------------------------------ 共通蓄積・崩し・ロック

    @Test
    void 共通蓄積の既定量と崩し1_5倍とロックを固定する() {
        RaidBossStanceBridge bridge = new RaidBossStanceBridge();
        bridge.reset(0L);
        assertEquals(2.0, bridge.applyHit(false, 1.0, 0L).gained(), EPS);
        assertEquals(4.0, bridge.applyHit(true, 1.0, 0L).gained(), EPS);
        assertEquals(12.0, bridge.applyJustDodge(0L).gained(), EPS);
        assertEquals(12.0, bridge.applyCounter(0L).gained(), EPS);
        assertEquals(25.0, bridge.applyPartBreak(0L).gained(), EPS);
        assertEquals(55.0, bridge.gauge(), EPS);

        // 残り 45 を弱点ヒットで到達させ、崩し開始を観測する。
        bridge.tracker().applyGain(BossStanceTracker.GainKind.CUSTOM, 41.0, 1000L);
        GainResult trigger = bridge.applyHit(true, 1.0, 1000L);
        assertTrue(trigger.breakStarted());
        assertEquals(100.0, bridge.gauge(), EPS);
        assertTrue(bridge.isBroken(1000L));
        assertEquals(1.5, bridge.damageMultiplier(1000L), EPS);

        // 崩し中は蓄積無視。
        GainResult blocked = bridge.applyHit(true, 1.0, 2000L);
        assertEquals(0.0, blocked.gained(), EPS);
        assertTrue(blocked.blocked());

        // 3 秒で崩し終了 → 20 秒ロック（蓄積無視）→ 再開。
        assertFalse(bridge.isBroken(4000L));
        assertTrue(bridge.isLocked(4000L));
        assertEquals(0.0, bridge.applyJustDodge(10_000L).gained(), EPS);
        assertFalse(bridge.isLocked(24_000L));
        assertEquals(2.0, bridge.applyHit(false, 1.0, 24_000L).gained(), EPS);
    }

    @Test
    void スナップショットは弱点と進捗と崩し状態を運ぶ() {
        RaidBossStanceBridge bridge = new RaidBossStanceBridge();
        bridge.reset(1000L);
        bridge.applyHit(true, 1.0, 1000L);
        BossStanceView view = bridge.snapshot("forge_titan", BossElement.ICE, 1000L, 1_000_000_000L);
        assertEquals("forge_titan", view.bossId());
        assertEquals(BossElement.ICE, view.weakness());
        assertEquals(4.0, view.progress(), EPS);
        assertFalse(view.broken());
        assertFalse(view.displayOnly());
    }

    // ------------------------------------------------------------------ 倍率優先（非乗算）

    @Test
    void 倍率解決は既存倍率を優先し重複乗算しない() {
        // 共通崩し 1.5 は既存倍率 1.0 のときだけ。
        assertEquals(1.5, RaidBossStanceBridge.resolveCommonStanceMultiplier(1.0, 1.5), EPS);
        // config の break-damage-multiplier が既定と異なる場合はトラッカー値（2.0）を尊重する。
        assertEquals(2.0, RaidBossStanceBridge.resolveCommonStanceMultiplier(1.0, 2.0), EPS);
        assertEquals(1.0, RaidBossStanceBridge.resolveCommonStanceMultiplier(1.0, 1.0), EPS);
        for (double existing : new double[] {0.50, 1.35, 1.40, 1.45}) {
            assertEquals(
                    existing,
                    RaidBossStanceBridge.resolveCommonStanceMultiplier(existing, 1.5),
                    EPS,
                    "existing=" + existing);
            assertEquals(
                    existing,
                    RaidBossStanceBridge.resolveBossDamageMultiplier(existing, 1.5, true),
                    EPS,
                    "shield existing=" + existing);
        }
        // シールドブレイクは既存 1.0 のとき固定 1.5、共通倍率より優先される。
        assertEquals(1.5, RaidBossStanceBridge.resolveShieldBreakMultiplier(1.0, true), EPS);
        assertEquals(1.0, RaidBossStanceBridge.resolveShieldBreakMultiplier(1.0, false), EPS);
        assertEquals(
                1.5, RaidBossStanceBridge.resolveBossDamageMultiplier(1.0, 2.0, true), EPS);
        assertEquals(
                2.0, RaidBossStanceBridge.resolveBossDamageMultiplier(1.0, 2.0, false), EPS);
    }

    // ------------------------------------------------------------------ 既存窓凍結・柱破壊

    @Test
    void 既存窓凍結中は蓄積せず柱破壊のみ加算し解除後の初回有効打で遅延発動する() {
        RaidBossStanceBridge bridge = new RaidBossStanceBridge();
        bridge.reset(0L);
        bridge.tracker().applyGain(BossStanceTracker.GainKind.CUSTOM, 90.0, 0L);
        bridge.setExternalBreakWindow(true, 0L);

        GainResult hit = bridge.applyHit(true, 1.0, 100L);
        assertEquals(0.0, hit.gained(), EPS);
        assertTrue(hit.blocked());
        assertEquals(0.0, bridge.applyJustDodge(100L).gained(), EPS);
        assertEquals(0.0, bridge.applyCounter(100L).gained(), EPS);

        // 柱破壊（部位破壊）+25 は凍結中も加算されるが崩しは発動しない。
        GainResult part = bridge.applyPartBreak(100L);
        assertEquals(10.0, part.gained(), EPS, "上限 100 で切り捨て");
        assertEquals(100.0, bridge.gauge(), EPS);
        assertFalse(part.breakStarted());
        assertFalse(bridge.isBroken(100L));
        assertEquals(1.0, bridge.damageMultiplier(100L), EPS);

        // 凍結解除で自動発動はしない。
        bridge.setExternalBreakWindow(false, 1000L);
        assertFalse(bridge.isBroken(1000L));
        assertEquals(100.0, bridge.progress(1000L), EPS);

        // 次の有効ヒットで遅延発動する。
        GainResult trigger = bridge.applyHit(false, 1.0, 1000L);
        assertTrue(trigger.breakStarted());
        assertTrue(bridge.isBroken(1000L));
        assertEquals(1.5, bridge.damageMultiplier(1000L), EPS);
    }

    @Test
    void 崩し中とロック中の部位破壊は無視される() {
        RaidBossStanceBridge bridge = new RaidBossStanceBridge();
        bridge.reset(0L);
        bridge.tracker().applyGain(BossStanceTracker.GainKind.CUSTOM, 100.0, 0L);
        assertTrue(bridge.isBroken(0L));
        assertEquals(0.0, bridge.applyPartBreak(1000L).gained(), EPS);
        // ロック中（3000..23000）も無視される。
        assertEquals(0.0, bridge.applyPartBreak(3000L).gained(), EPS);
        assertEquals(0.0, bridge.gauge(), EPS);
    }

    // ------------------------------------------------------------------ ウォーデン

    @Test
    void ウォーデン角度判定は正面120度を内積で区切る() {
        // 正面・45度は正面、90度・真後ろ・退化は正面ではない。
        assertTrue(RaidWardenGeometry.isFrontHit(1.0, 0.0, 1.0, 0.0));
        assertTrue(RaidWardenGeometry.isFrontHit(1.0, 0.0, 1.0, 1.0));
        assertFalse(RaidWardenGeometry.isFrontHit(1.0, 0.0, 0.0, 1.0));
        assertFalse(RaidWardenGeometry.isFrontHit(1.0, 0.0, -1.0, 0.0));
        assertFalse(RaidWardenGeometry.isFrontHit(0.0, 0.0, 1.0, 0.0));
        assertFalse(RaidWardenGeometry.isFrontHit(1.0, 0.0, 0.0, 0.0));
        // 境界 cos(60°)=0.5 は正面、直下は正面ではない。
        assertTrue(RaidWardenGeometry.isFront(0.5));
        assertFalse(RaidWardenGeometry.isFront(0.49));
        double below = RaidWardenGeometry.horizontalDot(1.0, 0.0, 0.49, Math.sqrt(1.0 - 0.49 * 0.49));
        assertEquals(0.49, below, 1e-9);
        assertFalse(RaidWardenGeometry.isFront(below));
    }

    @Test
    void ウォーデン鉄壁周期とシールド進行と2秒窓を固定する() {
        RaidWardenShield shield = new RaidWardenShield();
        shield.reset(0L);
        assertFalse(shield.isStanceActive(5999L));
        var started = shield.tick(6000L);
        assertTrue(started.stanceStarted());
        assertTrue(shield.isStanceActive(6000L));
        assertEquals(10000L, shield.stanceUntilMs());
        assertEquals(18000L, shield.nextStanceStartMs());

        // 正面の非弱点は進行しない。背面 +20、弱点は正面・背面とも +40 を優先する。
        assertEquals(0.0, shield.onHit(true, false, 6000L).added(), EPS);
        assertEquals(20.0, shield.onHit(false, false, 6000L).added(), EPS);
        assertEquals(40.0, shield.onHit(true, true, 6000L).added(), EPS);
        assertEquals(60.0, shield.progress(), EPS);
        var breaking = shield.onHit(false, true, 6000L);
        assertTrue(breaking.shieldBreakStarted());
        assertEquals(100.0, shield.progress(), EPS);
        assertEquals(8000L, shield.shieldBreakUntilMs());
        assertFalse(shield.isStanceActive(6000L));

        // 2 秒窓中は進行せず、窓終了で進行 0 へ戻る。
        assertTrue(shield.isShieldBreakActive(7999L));
        assertEquals(0.0, shield.onHit(false, true, 7000L).added(), EPS);
        var ended = shield.tick(8000L);
        assertTrue(ended.shieldBreakEnded());
        assertFalse(shield.isShieldBreakActive(8000L));
        assertEquals(0.0, shield.progress(), EPS);

        // 次回の構えは開始間隔 12 秒の周期（18000）に従う。
        assertFalse(shield.isStanceActive(17999L));
        assertTrue(shield.tick(18000L).stanceStarted());
    }

    @Test
    void ウォーデン構えの時間切れで進行はリセットされる() {
        RaidWardenShield shield = new RaidWardenShield();
        shield.reset(0L);
        shield.tick(6000L);
        shield.onHit(false, false, 6000L);
        assertEquals(20.0, shield.progress(), EPS);
        var ended = shield.tick(10000L);
        assertTrue(ended.stanceEnded());
        assertFalse(shield.isStanceActive(10000L));
        assertEquals(0.0, shield.progress(), EPS);
    }

    @Test
    void ウォーデン周期は長時間経過後も現在周期へ直接進む() {
        RaidWardenShield shield = new RaidWardenShield();
        shield.reset(0L);
        // 見逃した周期を数えず、100000 時点の周期（102000開始の前）は構え中でない。
        var result = shield.tick(100_000L);
        assertFalse(result.stanceStarted());
        assertFalse(shield.isStanceActive(100_000L));
        assertEquals(102_000L, shield.nextStanceStartMs());
        assertTrue(shield.tick(102_000L).stanceStarted());
    }

    @Test
    void ウォーデンシールドブレイク中は共通蓄積を凍結して重複させない() {
        RaidBossStanceBridge bridge = new RaidBossStanceBridge();
        bridge.reset(0L);
        RaidWardenShield shield = bridge.wardenShield();
        shield.tick(6000L);
        shield.onHit(false, true, 6000L);
        shield.onHit(false, true, 6000L);
        assertTrue(shield.onHit(false, true, 6000L).shieldBreakStarted());
        // サービスはシールドブレイク中に external 凍結を同期する想定。
        bridge.setExternalBreakWindow(shield.isShieldBreakActive(6000L), 6000L);
        GainResult blocked = bridge.applyHit(true, 1.0, 6000L);
        assertEquals(0.0, blocked.gained(), EPS);
        assertTrue(blocked.blocked());
    }

    // ------------------------------------------------------------------ アーク・リッチ

    @Test
    void アークリッチ詠唱中断は最大HP8パーセント累積で成立する() {
        RaidArchLichCastTracker tracker = new RaidArchLichCastTracker();
        assertFalse(tracker.addDamage(1000.0), "詠唱前は加算しない");
        tracker.beginCast(1000.0);
        assertEquals(80.0, tracker.threshold(), EPS);
        assertFalse(tracker.addDamage(79.9));
        assertTrue(tracker.addDamage(0.1));
        assertEquals(80.0, tracker.accumulated(), 1e-9);

        // ちょうど 8% の一撃でも成立し、未満では成立しない。
        tracker.beginCast(1000.0);
        assertEquals(0.0, tracker.accumulated(), EPS, "詠唱開始でリセット");
        assertFalse(tracker.addDamage(79.99));
        tracker.beginCast(1000.0);
        assertTrue(tracker.addDamage(80.0));

        // 不正な加算量は無視され、終了後は加算しない。
        tracker.beginCast(1000.0);
        assertFalse(tracker.addDamage(-1.0));
        assertFalse(tracker.addDamage(Double.NaN));
        assertFalse(tracker.addDamage(Double.POSITIVE_INFINITY));
        assertEquals(0.0, tracker.accumulated(), EPS);
        tracker.endCast();
        assertFalse(tracker.isActive());
        assertFalse(tracker.addDamage(1000.0));
    }

    // ------------------------------------------------------------------ ヴォイド

    @Test
    void ヴォイド反撃窓は解決後1_5秒だけ弱点蓄積を2倍にする() {
        RaidVoidPunishTracker punish = new RaidVoidPunishTracker();
        assertFalse(punish.isActive(0L));
        assertEquals(1.0, punish.multiplierForHit(true, 0L), EPS);
        punish.onTelegraphResolved(1000L);
        assertEquals(2500L, punish.punishUntilMs());
        assertTrue(punish.isActive(1000L));
        assertTrue(punish.isActive(2499L));
        assertFalse(punish.isActive(2500L), "締切ちょうどは窓外");
        assertEquals(2.0, punish.multiplierForHit(true, 2000L), EPS);
        assertEquals(1.0, punish.multiplierForHit(false, 2000L), EPS);
        assertEquals(1.0, punish.multiplierForHit(true, 2500L), EPS);

        // ブリッジ経由では弱点 +4 → +8 になり、窓外は +4 に戻る。
        RaidBossStanceBridge bridge = new RaidBossStanceBridge();
        bridge.reset(0L);
        assertEquals(
                4.0,
                bridge
                        .applyHit(
                                true,
                                bridge.voidPunish().multiplierForHit(true, 0L),
                                0L)
                        .gained(),
                EPS);
        bridge.voidPunish().onTelegraphResolved(0L);
        assertEquals(
                8.0,
                bridge
                        .applyHit(
                                true,
                                bridge.voidPunish().multiplierForHit(true, 1000L),
                                1000L)
                        .gained(),
                EPS);
        assertEquals(
                4.0,
                bridge
                        .applyHit(
                                true,
                                bridge.voidPunish().multiplierForHit(true, 1500L),
                                1500L)
                        .gained(),
                EPS);
    }

    // ------------------------------------------------------------------ RaidUiWireCodec

    private static Snapshot snapshotWithTiers(List<TierInfo> tiers) {
        return new Snapshot(
                true,
                7L,
                0,
                false,
                100L,
                100L,
                "見習い",
                false,
                "IDLE",
                false,
                "",
                "",
                "",
                0L,
                0,
                false,
                false,
                "TIER_1",
                tiers,
                false,
                false,
                false,
                4,
                List.of(),
                List.of(),
                List.of(),
                0,
                0L,
                false,
                PlayerStatsInfo.empty(),
                List.of(),
                List.of(),
                List.of(),
                "",
                "",
                List.of(),
                "ok",
                "info");
    }

    private static TierInfo tier(String id) {
        return new TierInfo(id, "Tier", 2, 600, 0L, 0, 0L, false, "ボス", 500L, 1500L, 0);
    }

    @Test
    void RaidUiWireCodecは弱点任意フィールドを導出して出力し往復互換を保つ() {
        Snapshot original =
                snapshotWithTiers(
                        List.of(
                                tier("TIER_1"),
                                tier("TIER_2"),
                                tier("TIER_3"),
                                tier("TIER_4"),
                                tier("TIER_99")));
        byte[] encoded = RaidUiWireCodec.encodeSnapshotS2C(original);
        String rawJson =
                new String(
                        encoded,
                        RaidUiWireCodec.HEADER_BYTES,
                        encoded.length - RaidUiWireCodec.HEADER_BYTES,
                        StandardCharsets.UTF_8);
        assertTrue(rawJson.contains("\"bossWeakness\":\"LIGHTNING\""), rawJson);
        assertTrue(rawJson.contains("\"bossWeaknessDisplay\":\"雷\""), rawJson);
        assertTrue(rawJson.contains("\"bossWeakness\":\"LIGHT\""), rawJson);
        assertTrue(rawJson.contains("\"bossWeaknessDisplay\":\"光\""), rawJson);
        assertTrue(rawJson.contains("\"bossWeakness\":\"ICE\""), rawJson);
        assertTrue(rawJson.contains("\"bossWeaknessDisplay\":\"氷\""), rawJson);
        // 未知 ID は省略される（出現回数は既知 4 件のみ）。
        assertEquals(4, countOccurrences(rawJson, "\"bossWeakness\":"));

        Snapshot decoded = RaidUiWireCodec.decodeSnapshotS2C(encoded);
        assertEquals(original, decoded, "TierInfo の署名・往復は不変");
    }

    @Test
    void RaidUiWireCodecは弱点フィールドの無い旧JSONも復号できる() {
        Snapshot original = snapshotWithTiers(List.of(tier("TIER_2")));
        byte[] encoded = RaidUiWireCodec.encodeSnapshotS2C(original);
        String rawJson =
                new String(
                        encoded,
                        RaidUiWireCodec.HEADER_BYTES,
                        encoded.length - RaidUiWireCodec.HEADER_BYTES,
                        StandardCharsets.UTF_8);
        String oldJson =
                rawJson.replaceAll(
                        ",\"bossWeakness\":\"[A-Z]+\",\"bossWeaknessDisplay\":\"[^\"]*\"", "");
        assertFalse(oldJson.contains("bossWeakness"));
        byte[] oldFramed = frameWithHeader(oldJson);
        assertEquals(original, RaidUiWireCodec.decodeSnapshotS2C(oldFramed));
        assertNull(RaidUiWireCodec.bossWeaknessForTierId("UNKNOWN"));
        assertNull(RaidUiWireCodec.bossWeaknessForTierId(""));
        assertNull(RaidUiWireCodec.bossWeaknessForTierId(null));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while (true) {
            int found = text.indexOf(needle, index);
            if (found < 0) {
                return count;
            }
            count++;
            index = found + needle.length();
        }
    }

    private static byte[] frameWithHeader(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        byte[] framed = new byte[RaidUiWireCodec.HEADER_BYTES + body.length];
        System.arraycopy(
                java.nio.ByteBuffer.allocate(4)
                        .putInt(RaidUiWireCodec.MAGIC_S2C)
                        .array(),
                0,
                framed,
                0,
                4);
        framed[4] = (byte) RaidUiWireCodec.PROTOCOL_VERSION;
        System.arraycopy(body, 0, framed, RaidUiWireCodec.HEADER_BYTES, body.length);
        return framed;
    }

    // ------------------------------------------------------------------ RaidLobbyGui

    @Test
    void レイドロビーの難易度ボタンに弱点行が追記される() {
        assertLobbyWeakness(RaidTier.TIER_1, "弱点: 雷（弱点命中で体勢蓄積 2 倍）");
        assertLobbyWeakness(RaidTier.TIER_2, "弱点: 光（弱点命中で体勢蓄積 2 倍）");
        assertLobbyWeakness(RaidTier.TIER_3, "弱点: 氷（弱点命中で体勢蓄積 2 倍）");
        assertLobbyWeakness(RaidTier.TIER_4, "弱点: 光（弱点命中で体勢蓄積 2 倍）");
    }

    private static void assertLobbyWeakness(RaidTier tier, String expectedLine) {
        ItemStack item =
                RaidLobbyGui.buildTierButton(tier, Material.IRON_SWORD, true, true, 0L);
        ItemMeta meta = item.getItemMeta();
        assertNotNull(meta, tier.name());
        assertNotNull(meta.lore(), tier.name());
        List<String> lines =
                meta.lore().stream()
                        .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                        .toList();
        assertTrue(lines.contains(expectedLine), tier.name() + " lore=" + lines);
    }

    // ------------------------------------------------------------------ サービス入口

    private static RaidBossService newService() {
        return new RaidBossService(
                TestPluginSupport.plugin(new TestFileConfiguration(), LOGGER),
                configWith());
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    @Test
    void サービスのシグナル入口は攻撃元一致時のみ蓄積しビューを公開する() throws Exception {
        RaidBossService service = newService();
        UUID bossUuid = UUID.randomUUID();
        UUID playerUuid = UUID.randomUUID();
        setField(service, "activeBossUuid", bossUuid);
        setField(service, "activeArchetype", RaidBossArchetype.IRON_WARDEN);
        setField(service, "bossActive", true);
        RaidBossStanceBridge bridge = (RaidBossStanceBridge) getField(service, "stanceBridge");
        bridge.reset(System.nanoTime() / 1_000_000L);

        service.onBossStanceJustDodge(playerUuid, UUID.randomUUID());
        assertEquals(0.0, bridge.gauge(), EPS, "攻撃元不一致では蓄積しない");

        service.onBossStanceJustDodge(playerUuid, bossUuid);
        assertEquals(12.0, bridge.gauge(), EPS);
        service.onBossStanceCounter(playerUuid, bossUuid);
        assertEquals(24.0, bridge.gauge(), EPS);

        BossStanceView view = BossStanceRegistry.find(bossUuid).orElseThrow();
        assertEquals("iron_warden", view.bossId());
        assertEquals(BossElement.LIGHTNING, view.weakness());
        assertEquals(24.0, view.progress(), EPS);
        assertFalse(view.broken());
    }

    @Test
    void サービスの柱破壊は既存窓凍結下で25加算し解除後の初回蓄積で崩しを遅延発動する()
            throws Exception {
        RaidBossService service = newService();
        UUID bossUuid = UUID.randomUUID();
        UUID playerUuid = UUID.randomUUID();
        UUID pillarUuid = UUID.randomUUID();
        setField(service, "activeBossUuid", bossUuid);
        setField(service, "activeArchetype", RaidBossArchetype.ARCH_LICH);
        setField(service, "bossActive", true);
        RaidBossStanceBridge bridge = (RaidBossStanceBridge) getField(service, "stanceBridge");
        bridge.reset(0L);
        bridge.tracker().applyGain(BossStanceTracker.GainKind.CUSTOM, 90.0, 0L);

        @SuppressWarnings("unchecked")
        Set<UUID> pillars = (Set<UUID>) getField(service, "activePillarUuids");
        pillars.add(pillarUuid);

        long nowNanos = System.nanoTime();
        service.onPillarDestroyed(pillarUuid, nowNanos);

        long breakUntil = (long) getField(service, "breakWindowUntilNanos");
        assertTrue(breakUntil > nowNanos, "既存ブレイク窓が開く");
        assertEquals(100.0, bridge.gauge(), EPS, "凍結下でも柱破壊 +25 が上限まで加算される");
        assertFalse(bridge.isBroken(nowNanos / 1_000_000L), "既存窓中は共通崩しを発動しない");
        assertEquals(1.0, bridge.damageMultiplier(nowNanos / 1_000_000L), EPS);

        // 既存窓を終了させると、解除後の最初の有効蓄積で遅延発動する。
        setField(service, "breakWindowUntilNanos", 0L);
        service.onBossStanceJustDodge(playerUuid, bossUuid);
        assertTrue(bridge.isBroken(System.nanoTime() / 1_000_000L));
        assertEquals(1.5, bridge.damageMultiplier(System.nanoTime() / 1_000_000L), EPS);
        BossStanceView view = BossStanceRegistry.find(bossUuid).orElseThrow();
        assertTrue(view.broken());
        assertEquals("arch_lich", view.bossId());
        assertEquals(BossElement.LIGHT, view.weakness());
    }

    // ------------------------------------------------------------------ パトロール2指摘への対応

    @Test
    void ヴォイド反撃窓は負値クロックでも明示フラグで判定される() {
        RaidVoidPunishTracker punish = new RaidVoidPunishTracker();
        assertFalse(punish.isActive(-10_000L));
        punish.onTelegraphResolved(-10_000L);
        assertEquals(-8_500L, punish.punishUntilMs());
        assertTrue(punish.isActive(-10_000L));
        assertTrue(punish.isActive(-8_501L));
        assertFalse(punish.isActive(-8_500L), "締切ちょうどは窓外");
        assertEquals(2.0, punish.multiplierForHit(true, -9_000L), EPS);
        punish.clear();
        assertFalse(punish.isActive(-9_000L));
    }

    @Test
    void ウォーデン鉄壁の開始通知は被ダメ経路が先にrefreshしても一度だけ消費できる() {
        RaidWardenShield shield = new RaidWardenShield();
        shield.reset(0L);
        assertFalse(shield.hasPendingStanceStartNotice());
        assertFalse(shield.consumeStanceStartNotice());

        // tickBossStep ではなく被ダメ経路（isStanceActive）が先に開始を検出する。
        assertTrue(shield.isStanceActive(6000L));
        assertTrue(shield.hasPendingStanceStartNotice());
        assertTrue(shield.consumeStanceStartNotice(), "開始通知を一度だけ取得できる");
        assertFalse(shield.consumeStanceStartNotice(), "消費後は再通知しない");

        // 次周期の開始でも再び通知が立つ。
        assertTrue(shield.tick(18_000L).stanceStarted());
        assertTrue(shield.consumeStanceStartNotice());

        // リセットで未消費通知は消える。
        shield.reset(0L);
        assertFalse(shield.consumeStanceStartNotice());
    }

    @Test
    void 共通崩し開始時に進行中テレグラフは取消されずそのまま残る() throws Exception {
        RaidBossService service = newService();
        UUID bossUuid = UUID.randomUUID();
        setField(service, "activeBossUuid", bossUuid);
        setField(service, "activeArchetype", RaidBossArchetype.ARCH_LICH);
        setField(service, "bossActive", true);
        RaidBossStanceBridge bridge = (RaidBossStanceBridge) getField(service, "stanceBridge");
        bridge.reset(System.nanoTime() / 1_000_000L);

        // AoE 実体なしでも、取消有無だけを観測できるようコンストラクタなしで割り当てる。
        RaidBossService.ActiveTelegraph telegraph = allocateTelegraph();
        setField(service, "activeTelegraph", telegraph);

        GainResult breakStarted = new GainResult(2.0, 2.0, 100.0, true, false);
        invokeHandleStanceGainResult(service, breakStarted, System.nanoTime());

        assertEquals(
                telegraph,
                getField(service, "activeTelegraph"),
                "進行中テレグラフは取消せずそのまま解決させる（§2.2）");
        assertTrue(BossStanceRegistry.find(bossUuid).isPresent(), "崩しビューは公開される");

        // テレグラフが無い場合は従来どおり処理でき、例外なくビューが更新される。
        setField(service, "activeTelegraph", null);
        invokeHandleStanceGainResult(service, breakStarted, System.nanoTime());
        assertNull(getField(service, "activeTelegraph"));
    }

    private static RaidBossService.ActiveTelegraph allocateTelegraph() throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocateInstance = unsafeClass.getMethod("allocateInstance", Class.class);
        RaidBossService.ActiveTelegraph telegraph =
                (RaidBossService.ActiveTelegraph)
                        allocateInstance.invoke(unsafe, RaidBossService.ActiveTelegraph.class);
        Field clipField = RaidBossService.ActiveTelegraph.class.getDeclaredField("clip");
        clipField.setAccessible(true);
        clipField.set(telegraph, RaidBossArchetype.CLIP_CAST);
        return telegraph;
    }

    private static void invokeHandleStanceGainResult(
            RaidBossService service, GainResult result, long nowNanos) throws Exception {
        Method method =
                RaidBossService.class.getDeclaredMethod(
                        "handleStanceGainResult", GainResult.class, long.class);
        method.setAccessible(true);
        method.invoke(service, result, nowNanos);
    }

    private static void invokeHandleBossStanceHit(
            RaidBossService service, Entity victim, Entity damager, UUID attackerUuid, double damage)
            throws Exception {
        Method method =
                RaidBossService.class.getDeclaredMethod(
                        "handleBossStanceHit", Entity.class, Entity.class, UUID.class, double.class);
        method.setAccessible(true);
        method.invoke(service, victim, damager, attackerUuid, damage);
    }

    @Test
    void 同一ヒットでシールドブレイクと共通崩しが同時発動しない() throws Exception {
        RaidBossService service = newService();
        UUID bossUuid = UUID.randomUUID();
        setField(service, "activeBossUuid", bossUuid);
        setField(service, "activeArchetype", RaidBossArchetype.IRON_WARDEN);
        setField(service, "bossActive", true);
        RaidBossStanceBridge bridge = (RaidBossStanceBridge) getField(service, "stanceBridge");

        long nowMs = System.nanoTime() / 1_000_000L;
        bridge.reset(nowMs - 6_000L);
        assertTrue(bridge.wardenShield().tick(nowMs).stanceStarted());
        // ゲージ98（弱点+4で100到達圏）＋シールド80（弱点+40で100到達圏）の同時到達を作る。
        bridge.tracker().applyGain(BossStanceTracker.GainKind.CUSTOM, 98.0, nowMs);
        bridge.wardenShield().onHit(false, true, nowMs);
        bridge.wardenShield().onHit(false, true, nowMs);
        assertEquals(80.0, bridge.wardenShield().progress(), EPS);

        BossHitContext.run(
                BossElement.LIGHTNING,
                () -> {
                    try {
                        invokeHandleBossStanceHit(service, null, null, UUID.randomUUID(), 10.0);
                    } catch (Exception ex) {
                        throw new AssertionError(ex);
                    }
                });

        long afterMs = System.nanoTime() / 1_000_000L;
        assertTrue(
                bridge.wardenShield().isShieldBreakActive(afterMs),
                "シールドブレイクのみが発動する");
        assertFalse(bridge.isBroken(afterMs), "同一ヒットで共通崩しは発動しない");
        assertEquals(98.0, bridge.gauge(), EPS, "凍結により当該ヒットの共通蓄積はブロックされる");
        BossStanceView view = BossStanceRegistry.find(bossUuid).orElseThrow();
        assertFalse(view.broken());
        assertEquals(98.0, view.progress(), EPS);
    }

    @Test
    void 共通崩し中はウォーデンシールドが進行しない() throws Exception {
        RaidBossService service = newService();
        UUID bossUuid = UUID.randomUUID();
        setField(service, "activeBossUuid", bossUuid);
        setField(service, "activeArchetype", RaidBossArchetype.IRON_WARDEN);
        setField(service, "bossActive", true);
        RaidBossStanceBridge bridge = (RaidBossStanceBridge) getField(service, "stanceBridge");

        long nowMs = System.nanoTime() / 1_000_000L;
        bridge.reset(nowMs - 6_000L);
        assertTrue(bridge.wardenShield().tick(nowMs).stanceStarted());
        // 共通崩しを先に開始しておく。
        bridge.tracker().applyGain(BossStanceTracker.GainKind.CUSTOM, 100.0, nowMs);
        assertTrue(bridge.isBroken(nowMs));

        BossHitContext.run(
                BossElement.LIGHTNING,
                () -> {
                    try {
                        invokeHandleBossStanceHit(service, null, null, UUID.randomUUID(), 10.0);
                    } catch (Exception ex) {
                        throw new AssertionError(ex);
                    }
                });

        long afterMs = System.nanoTime() / 1_000_000L;
        assertEquals(0.0, bridge.wardenShield().progress(), EPS, "共通崩し中はシールドが進行しない");
        assertFalse(bridge.wardenShield().isShieldBreakActive(afterMs));
        assertTrue(bridge.isBroken(afterMs));
    }

    @Test
    void 攻撃者帰属は投射物の射手プレイヤーへ解決し帰属不能な攻撃は蓄積対象外になる() {
        UUID shooterUuid = UUID.randomUUID();
        Player shooter =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (method, args) ->
                                "getUniqueId".equals(method.getName()) ? shooterUuid : null);
        UUID projectileUuid = UUID.randomUUID();
        Projectile owned =
                BukkitServerTestSupport.proxy(
                        Projectile.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getShooter" -> shooter;
                                    case "getUniqueId" -> projectileUuid;
                                    default -> null;
                                });
        assertEquals(shooterUuid, RaidBossService.resolvePlayerAttackerUuid(owned));

        Projectile unattributable =
                BukkitServerTestSupport.proxy(
                        Projectile.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getShooter" -> null;
                                    case "getUniqueId" -> UUID.randomUUID();
                                    default -> null;
                                });
        assertNull(
                RaidBossService.resolvePlayerAttackerUuid(unattributable),
                "帰属オーナーが特定できない攻撃は体勢蓄積の対象にしない");
    }
}
