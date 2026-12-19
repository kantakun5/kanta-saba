package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossHitContext;
import dev.fugu.api.combat.BossStanceRegistry;
import dev.fugu.api.combat.BossStanceSignals;
import dev.fugu.api.combat.BossStanceView;
import dev.fugu.combat.core.CombatProtocolCodec;
import dev.fugu.combat.core.CombatProtocolCodec.TargetSnapshot;
import dev.fugu.combat.core.ElementType;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-275 Lane B3（戦闘同期）テスト: 元素伝播・体勢シグナル・TARGET_BAR 任意フィールド・
 * CombatTargetTracker のレジストリ読み取り・チョガス雄叫び相互作用の回帰固定。
 */
class BossWaveBCombatSyncTest {

    // ---------- 元素対応（ElementType → BossElement 全 6 種） ----------

    @Test
    void elementTypeMapsOneToOneToBossElementIncludingNull() {
        assertEquals(BossElement.FIRE, CombatBossElement.from(ElementType.FIRE));
        assertEquals(BossElement.ICE, CombatBossElement.from(ElementType.ICE));
        assertEquals(BossElement.LIGHTNING, CombatBossElement.from(ElementType.LIGHTNING));
        assertEquals(BossElement.NATURE, CombatBossElement.from(ElementType.NATURE));
        assertEquals(BossElement.LIGHT, CombatBossElement.from(ElementType.LIGHT));
        assertEquals(BossElement.DARK, CombatBossElement.from(ElementType.DARK));
        assertNull(CombatBossElement.from(null));

        for (ElementType type : ElementType.values()) {
            assertEquals(type.name(), CombatBossElement.code(type));
            assertEquals(CombatBossElement.from(type), CombatBossElement.parseCode(type.name()));
        }
        assertEquals("", CombatBossElement.code((BossElement) null));
        assertEquals("", CombatBossElement.code((ElementType) null));
        assertNull(CombatBossElement.parseCode("bogus"));
        assertNull(CombatBossElement.parseCode(null));
        // parse は大文字小文字無視（BossElement.parse の契約）
        assertEquals(BossElement.LIGHTNING, CombatBossElement.parseCode("lightning"));
    }

    // ---------- BossHitContext 伝播（SkillService.runSkillDamage overload 経由） ----------

    @Test
    void runSkillDamagePropagatesElementAndRestoresOuterContext() throws Exception {
        SkillService skills = new SkillService(null, null, null, null, null, null, null, null);
        Method runWithElement =
                SkillService.class.getDeclaredMethod("runSkillDamage", ElementType.class, Runnable.class);
        runWithElement.setAccessible(true);

        AtomicReference<BossElement> seen = new AtomicReference<>();
        AtomicReference<Boolean> skillDamageInside = new AtomicReference<>();
        runWithElement.invoke(
                skills,
                ElementType.LIGHTNING,
                (Runnable)
                        () -> {
                            seen.set(BossHitContext.current());
                            skillDamageInside.set(skills.isSkillDamage());
                        });
        assertEquals(BossElement.LIGHTNING, seen.get());
        assertTrue(skillDamageInside.get());
        assertNull(BossHitContext.current(), "実行後は元素なしへ復元される");

        // ネスト: 外側 FIRE の中で ICE を積んでも、外側へ復元される
        AtomicReference<BossElement> innerSeen = new AtomicReference<>();
        AtomicReference<BossElement> afterInner = new AtomicReference<>();
        BossHitContext.run(
                BossElement.FIRE,
                () -> {
                    try {
                        runWithElement.invoke(
                                skills, ElementType.ICE, (Runnable) () -> innerSeen.set(BossHitContext.current()));
                    } catch (ReflectiveOperationException ex) {
                        throw new IllegalStateException(ex);
                    }
                    afterInner.set(BossHitContext.current());
                });
        assertEquals(BossElement.ICE, innerSeen.get());
        assertEquals(BossElement.FIRE, afterInner.get());
        assertNull(BossHitContext.current());

        // 元素なし: 内側は null だが isSkillDamage は立つ
        AtomicReference<BossElement> noneSeen = new AtomicReference<>(BossElement.DARK);
        AtomicReference<Boolean> noneSkill = new AtomicReference<>();
        runWithElement.invoke(
                skills,
                null,
                (Runnable)
                        () -> {
                            noneSeen.set(BossHitContext.current());
                            noneSkill.set(skills.isSkillDamage());
                        });
        assertNull(noneSeen.get());
        assertTrue(noneSkill.get());
    }

    @Test
    void skillServiceDamageCallSitesPassElementToRunSkillDamage() throws Exception {
        // 全ダメージ経路（dealCombatDamage/反応スプラッシュ/反応本体/トラップ本体/トラップAoE/出血）が
        // 元素付き overload を通ることをソース契約で固定する（実行時検証は上記 overload テスト）。
        String code =
                Files.readString(
                        Path.of("src/main/java/dev/fugu/combat/SkillService.java"), StandardCharsets.UTF_8);
        assertEquals(5, countOccurrences(code, "runSkillDamage(element,"));
        assertEquals(1, countOccurrences(code, "runSkillDamage(ElementType.NATURE,"));
        assertEquals(0, countOccurrences(code, "runSkillDamage(() ->"));
    }

    // ---------- 攻撃元解決 ----------

    @Test
    void damageSourceResolvesDamagerShooterAndNullCases() {
        UUID bossId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        LivingEntity boss = stubLiving(bossId, stubWorld(), EntityType.ZOMBIE, "Boss", new AtomicLong(100));
        Player victim = stubPlayer(playerId, stubWorld(), null);

        EntityDamageByEntityEvent melee =
                new EntityDamageByEntityEvent(boss, victim, EntityDamageEvent.DamageCause.ENTITY_ATTACK, stubDamageSource(), 5.0);
        assertEquals(bossId, CombatBossElement.resolveDamageSource(melee));

        // 投射物は射手へ解決する
        UUID arrowId = UUID.randomUUID();
        Projectile arrow =
                (Projectile)
                        Proxy.newProxyInstance(
                                Projectile.class.getClassLoader(),
                                new Class<?>[] {Projectile.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getShooter" -> boss;
                                            case "getUniqueId" -> arrowId;
                                            case "equals" -> proxy == args[0];
                                            case "hashCode" -> arrowId.hashCode();
                                            default -> defaultValue(method.getReturnType());
                                        });
        EntityDamageByEntityEvent shot =
                new EntityDamageByEntityEvent(arrow, victim, EntityDamageEvent.DamageCause.PROJECTILE, stubDamageSource(), 5.0);
        assertEquals(bossId, CombatBossElement.resolveDamageSource(shot));

        // EntityDamageByEntityEvent でなければ null
        EntityDamageEvent plain =
                new EntityDamageEvent(victim, EntityDamageEvent.DamageCause.FALL, stubDamageSource(), 5.0);
        assertNull(CombatBossElement.resolveDamageSource(plain));
        assertNull(CombatBossElement.resolveDamageSource(null));
        assertNull(CombatBossElement.resolveEntityId(null));
    }

    // ---------- ジャスト回避シグナル（CombatModeService 実経路） ----------

    @Test
    void justDodgeSignalIsEmittedOnceInsideJustDodgeBlock() throws Exception {
        // CombatModeService のジャスト回避ブロックは org.bukkit.Sound のレジストリ初期化を
        // 伴うためサーバー未起動の単体テストでは実行できない。代わりに dedup（dodgeJustTriggered）
        // の直後・ブロック内でのみ emit されることをソース契約で固定し、シグナル配送自体は
        // 下記 bossStanceSignals コア契約テストで検証する。
        String code =
                Files.readString(
                        Path.of("src/main/java/dev/fugu/combat/CombatModeService.java"), StandardCharsets.UTF_8);
        int dedupPut = code.indexOf("dodgeJustTriggered.put(id, true)");
        int emit = code.indexOf("BossStanceSignals.emitJustDodge(id, CombatBossElement.resolveDamageSource(event))");
        assertTrue(dedupPut >= 0 && emit > dedupPut, "dedup 後にブロック内で emit される");
        assertEquals(1, countOccurrences(code, "BossStanceSignals.emitJustDodge"));
    }

    // ---------- カウンターシグナル（WarriorSkillExecutor 実経路） ----------

    @Test
    void counterSignalIsEmittedAfterSuccessfulCounterRemove() throws Exception {
        // tryTriggerCounter も Sound レジストリ初期化を伴う演出を含むため実行時検証は行わず、
        // counters.remove 成功直後（失敗時は return=false で emit しない位置）に emit される
        // ことをソース契約で固定する。
        String code =
                Files.readString(
                        Path.of("src/main/java/dev/fugu/combat/WarriorSkillExecutor.java"), StandardCharsets.UTF_8);
        int remove = code.indexOf("if (!counters.remove(player.getUniqueId(), state))");
        int emit =
                code.indexOf(
                        "BossStanceSignals.emitCounter(", remove);
        assertTrue(remove >= 0 && emit > remove, "remove 成功後に emit される");
        int soulsAdd = code.indexOf("skills.souls().add(player, 6)", remove);
        assertTrue(emit >= 0 && soulsAdd > emit, "emit は既存のソウル加算より前（挙動不変）");
        assertEquals(1, countOccurrences(code, "BossStanceSignals.emitCounter"));
    }

    @Test
    void bossStanceSignalsDispatchJustDodgeAndCounterToRegisteredListeners() {
        SignalRecorder recorder = new SignalRecorder();
        UUID playerId = UUID.randomUUID();
        UUID bossId = UUID.randomUUID();
        BossStanceSignals.register(recorder);
        try {
            BossStanceSignals.emitJustDodge(playerId, bossId);
            BossStanceSignals.emitCounter(playerId, bossId);
            // 攻撃元解決不能ケース（null）もそのまま配送される
            BossStanceSignals.emitCounter(playerId, null);
            assertEquals(1, recorder.justDodges.size());
            assertEquals(playerId, recorder.justDodges.get(0)[0]);
            assertEquals(bossId, recorder.justDodges.get(0)[1]);
            assertEquals(2, recorder.counters.size());
            assertEquals(bossId, recorder.counters.get(0)[1]);
            assertNull(recorder.counters.get(1)[1]);
        } finally {
            BossStanceSignals.unregister(recorder);
        }
        // 解除後は配送されない
        BossStanceSignals.emitJustDodge(playerId, bossId);
        assertEquals(1, recorder.justDodges.size());
    }

    // ---------- CombatProtocolCodec（サーバー）任意フィールド ----------

    private static String targetJson(TargetSnapshot target) {
        CombatProtocolCodec.StateSnapshot snapshot =
                new CombatProtocolCodec.StateSnapshot(
                        1, "hunter", "ハンター", "CROSSBOW", "COMBAT",
                        0, 100, 0, 0L, 0L, 0, 0, 0L, 0L, 0L,
                        List.of(), 0, 0,
                        new CombatProtocolCodec.StatsSnapshot(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                        CombatProtocolCodec.DummySnapshot.inactive(), "",
                        target, List.of());
        return CombatProtocolCodec.decodeStateJsonS2C(CombatProtocolCodec.encodeStateS2C(snapshot));
    }

    @Test
    void targetJsonOmitsStanceKeysWhenNoStanceInfo() {
        TargetSnapshot legacy = new TargetSnapshot(true, "Boss", 80.0, 100.0, 5.0, true, List.of("BURN"));
        String json = targetJson(legacy);
        assertFalse(json.contains("\"weakness\""), json);
        assertFalse(json.contains("\"stance\""), json);
        assertFalse(json.contains("\"stanceMax\""), json);
        assertFalse(json.contains("\"staggerRemainMs\""), json);
        assertTrue(json.contains("\"debuffs\":[\"BURN\"]"), json);

        // 旧7引数は新フィールド既定値と等価
        TargetSnapshot extended =
                new TargetSnapshot(true, "Boss", 80.0, 100.0, 5.0, true, List.of("BURN"),
                        "", 0.0, 0.0, false, 0L, 0L);
        assertEquals(extended, legacy);
        assertEquals("", TargetSnapshot.inactive().weakness());
    }

    @Test
    void targetJsonIncludesStanceKeysWhenStanceInfoPresent() {
        TargetSnapshot boss =
                new TargetSnapshot(true, "Boss", 80.0, 100.0, 5.0, true, List.of(),
                        "LIGHTNING", 42.0, 100.0, true, 2500L, 0L);
        String json = targetJson(boss);
        assertTrue(json.contains("\"weakness\":\"LIGHTNING\""), json);
        assertTrue(json.contains("\"stance\":42.00"), json);
        assertTrue(json.contains("\"stanceMax\":100.00"), json);
        assertTrue(json.contains("\"stanceBroken\":true"), json);
        assertTrue(json.contains("\"staggerRemainMs\":2500"), json);
        assertTrue(json.contains("\"stanceLockedMs\":0"), json);

        // 弱点のみ（上限なし）でもキーは付与される
        TargetSnapshot weaknessOnly =
                new TargetSnapshot(true, "Boss", 80.0, 100.0, 5.0, true, List.of(),
                        "ICE", 0.0, 0.0, false, 0L, 0L);
        assertTrue(targetJson(weaknessOnly).contains("\"weakness\":\"ICE\""));
    }

    @Test
    void targetSnapshotNormalizesWeaknessStanceAndRemainTimes() {
        // 未知コードは空へ、stance は上限へクランプ、ms は負値を 0 へ
        TargetSnapshot clamped =
                new TargetSnapshot(true, "Boss", 1.0, 2.0, 0.0, true, List.of(),
                        "bogus", 150.0, 100.0, false, -5L, -1L);
        assertEquals("", clamped.weakness());
        assertEquals(100.0, clamped.stance(), 1.0e-9);
        assertEquals(0L, clamped.staggerRemainMs());
        assertEquals(0L, clamped.stanceLockedMs());

        // 小文字コードは正規化され、上限は 0..1000、NaN は 0
        TargetSnapshot normalized =
                new TargetSnapshot(true, "Boss", 1.0, 2.0, 0.0, true, List.of(),
                        "fire", Double.NaN, 5000.0, false, 10L, 20L);
        assertEquals("FIRE", normalized.weakness());
        assertEquals(1000.0, normalized.stanceMax(), 1.0e-9);
        assertEquals(0.0, normalized.stance(), 1.0e-9);

        TargetSnapshot nanMax =
                new TargetSnapshot(true, "Boss", 1.0, 2.0, 0.0, true, List.of(),
                        "", 10.0, Double.NaN, false, 0L, 0L);
        assertEquals(0.0, nanMax.stanceMax(), 1.0e-9);
        assertEquals(0.0, nanMax.stance(), 1.0e-9);
        assertFalse(targetJson(nanMax).contains("\"stanceMax\""));
    }

    // ---------- CombatTargetStance / CombatTargetTracker レジストリ読み取り ----------

    @Test
    void targetTrackerReadsBossStanceRegistryForBossTargetsOnly(@TempDir Path tempDir) {
        World world = stubWorld();
        UUID bossId = UUID.randomUUID();
        UUID plainId = UUID.randomUUID();
        LivingEntity boss =
                stubLiving(bossId, world, EntityType.WARDEN, "Ancient Warden", new AtomicLong(120));
        LivingEntity plain =
                stubLiving(plainId, world, EntityType.ZOMBIE, "Zombie", new AtomicLong(20));
        // Boss インターフェース経由の boss 判定はタグでも成立する（stubLiving はタグなしのため型で判定）
        Player attacker = stubPlayer(UUID.randomUUID(), world, stubServer(bossId, boss));
        Player plainAttacker = stubPlayer(UUID.randomUUID(), world, stubServer(plainId, plain));

        AtomicLong clock = new AtomicLong(1_000L);
        CombatTargetTracker tracker = new CombatTargetTracker(clock::get);
        long nowNanos = System.nanoTime();
        BossStanceView brokenView =
                new BossStanceView("nikillum", BossElement.LIGHTNING, 100.0, 100.0, true, false,
                        nowNanos, nowNanos + 2_500_000_000L, 0L);
        BossStanceRegistry.publish(bossId, brokenView);
        BossStanceRegistry.publish(
                plainId,
                new BossStanceView("nikillum", BossElement.LIGHTNING, 50.0, 100.0, false, false,
                        nowNanos, 0L, nowNanos + 5_000_000_000L));
        try {
            tracker.recordHit(attacker, boss);
            TargetSnapshot bossSnap = tracker.resolveSnapshot(attacker);
            assertTrue(bossSnap.active());
            assertTrue(bossSnap.boss());
            assertEquals("LIGHTNING", bossSnap.weakness());
            assertEquals(100.0, bossSnap.stance(), 1.0e-9);
            assertEquals(100.0, bossSnap.stanceMax(), 1.0e-9);
            assertTrue(bossSnap.stanceBroken());
            assertTrue(bossSnap.staggerRemainMs() > 0L && bossSnap.staggerRemainMs() <= 2500L,
                    "残りは単調ナノ秒から算出: " + bossSnap.staggerRemainMs());
            assertEquals(0L, bossSnap.stanceLockedMs());

            // 非ボスはビューがあっても任意フィールド既定（省略）のまま
            tracker.recordHit(plainAttacker, plain);
            TargetSnapshot plainSnap = tracker.resolveSnapshot(plainAttacker);
            assertTrue(plainSnap.active());
            assertFalse(plainSnap.boss());
            assertEquals("", plainSnap.weakness());
            assertEquals(0.0, plainSnap.stanceMax(), 1.0e-9);

            // ビュー削除後は既定へ戻る
            BossStanceRegistry.remove(bossId);
            clock.set(1_500L);
            // TTL 内（recordHit は clock=1000）にもう一度解決する: 未登録なら既定
            TargetSnapshot afterRemove = tracker.resolveSnapshot(attacker);
            assertEquals("", afterRemove.weakness());
            assertEquals(0.0, afterRemove.stanceMax(), 1.0e-9);
            assertFalse(afterRemove.stanceBroken());
        } finally {
            BossStanceRegistry.remove(bossId);
            BossStanceRegistry.remove(plainId);
        }
    }

    @Test
    void raidBossTaggedTargetsGetStanceFieldsFromRegistry() {
        // P1-1（パトロール2）: Boss でも WARDEN 等でもない型のレイドボス
        // （fugu_raid_boss タグ）も TARGET_BAR の弱点・体勢対象になること。
        assertEquals("fugu_raid_boss", dev.fugu.combat.prep.BossPrepTarget.RAID_BOSS_TAG);
        for (EntityType type : List.of(EntityType.PIGLIN_BRUTE, EntityType.STRAY)) {
            World world = stubWorld();
            UUID bossId = UUID.randomUUID();
            LivingEntity raidBoss =
                    stubLivingTagged(
                            bossId,
                            world,
                            type,
                            "Raid Boss",
                            new AtomicLong(200),
                            Set.of(dev.fugu.combat.prep.BossPrepTarget.RAID_BOSS_TAG));
            assertTrue(CombatTargetTracker.isBossTarget(raidBoss), type.name());

            Player attacker = stubPlayer(UUID.randomUUID(), world, stubServer(bossId, raidBoss));
            AtomicLong clock = new AtomicLong(1_000L);
            CombatTargetTracker tracker = new CombatTargetTracker(clock::get);
            long nowNanos = System.nanoTime();
            BossStanceRegistry.publish(
                    bossId,
                    new BossStanceView("arch_lich", BossElement.LIGHT, 30.0, 100.0, false, false,
                            nowNanos, 0L, nowNanos + 4_000_000_000L));
            try {
                tracker.recordHit(attacker, raidBoss);
                TargetSnapshot snap = tracker.resolveSnapshot(attacker);
                assertTrue(snap.active());
                assertTrue(snap.boss(), type.name());
                assertEquals("LIGHT", snap.weakness());
                assertEquals(30.0, snap.stance(), 1.0e-9);
                assertEquals(100.0, snap.stanceMax(), 1.0e-9);
                assertFalse(snap.stanceBroken());
                assertTrue(snap.stanceLockedMs() > 0L && snap.stanceLockedMs() <= 4000L,
                        "locked=" + snap.stanceLockedMs());
            } finally {
                BossStanceRegistry.remove(bossId);
            }
        }
    }

    // ---------- チョガス雄叫び相互作用の回帰固定（§2.5 / 要件5） ----------

    @Test
    void chogathRoarDebuffsAreShortenedByBossPrepPotionCleanse() {
        // (a) POTION_CLEANSE の状態異常短縮: snapshot の statusDurationMultiplier → 80t 雄叫びへの適用
        dev.fugu.combat.prep.BossPrepServiceImpl service =
                new dev.fugu.combat.prep.BossPrepServiceImpl();
        UUID player = UUID.randomUUID();
        assertEquals(1.0, service.snapshot(player).statusDurationMultiplier(), 1.0e-9);
        assertTrue(service.apply(player, dev.fugu.api.combat.BossPrepService.Kind.POTION_CLEANSE, 0.30, 60_000L));
        double statusMultiplier = service.snapshot(player).statusDurationMultiplier();
        assertEquals(0.70, statusMultiplier, 1.0e-9);
        double factor = dev.fugu.combat.prep.BossPrepDamageMath.statusDurationFactor(0, statusMultiplier);
        assertEquals(0.70, factor, 1.0e-9);
        assertEquals(56, dev.fugu.combat.prep.BossPrepDamageMath.scaledDurationTicks(80, factor));

        // CC耐性との合成でも 1.0 を超えず、二重に 1.0 超へ戻らない
        assertEquals(0.49, dev.fugu.combat.prep.BossPrepDamageMath.statusDurationFactor(30, 0.70), 1.0e-9);
    }

    @Test
    void priestCleanseRemovesSlownessAndWeakness() throws Exception {
        // (b) PriestSkillExecutor.cleanseDebuffs が雄叫びの Slowness/Weakness(80t) を除去する。
        // PotionEffectType の静的初期化はサーバー未起動の単体テストでは行えないため、
        // 実行時呼び出しではなくソース契約として除去対象を固定する（本体挙動は変更しない）。
        String code =
                Files.readString(
                        Path.of("src/main/java/dev/fugu/combat/PriestSkillExecutor.java"), StandardCharsets.UTF_8);
        assertTrue(code.contains("ally.removePotionEffect(PotionEffectType.SLOWNESS)"));
        assertTrue(code.contains("ally.removePotionEffect(PotionEffectType.WEAKNESS)"));
        assertTrue(code.contains("cleanseDebuffs(ally)"));
    }

    // ---------- フィクスチャ ----------

    private static final class SignalRecorder implements BossStanceSignals.Listener {
        final List<UUID[]> justDodges = new ArrayList<>();
        final List<UUID[]> counters = new ArrayList<>();

        @Override
        public void onJustDodge(UUID playerId, UUID sourceEntityId) {
            justDodges.add(new UUID[] {playerId, sourceEntityId});
        }

        @Override
        public void onCounter(UUID playerId, UUID sourceEntityId) {
            counters.add(new UUID[] {playerId, sourceEntityId});
        }
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static DamageSource stubDamageSource() {
        return (DamageSource)
                Proxy.newProxyInstance(
                        DamageSource.class.getClassLoader(),
                        new Class<?>[] {DamageSource.class},
                        (proxy, method, args) -> null);
    }

    private static Server stubServer(UUID targetId, Entity entity) {
        return (Server)
                Proxy.newProxyInstance(
                        Server.class.getClassLoader(),
                        new Class<?>[] {Server.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getEntity" -> targetId.equals(args[0]) ? entity : null;
                                    default -> defaultValue(method.getReturnType());
                                });
    }

    private static World stubWorld() {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("equals".equals(name)) {
                                return proxy == args[0];
                            }
                            if ("hashCode".equals(name)) {
                                return System.identityHashCode(proxy);
                            }
                            if ("getNearbyEntities".equals(name) || "getPlayers".equals(name)) {
                                return List.of();
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static PlayerInventory stubInventory() {
        return (PlayerInventory)
                Proxy.newProxyInstance(
                        PlayerInventory.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (proxy, method, args) -> defaultValue(method.getReturnType()));
    }

    private static Player stubPlayer(UUID id, World world, Server server) {
        Location loc = new Location(world, 0.0, 64.0, 0.0);
        PlayerInventory inventory = stubInventory();
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getName" -> "Tester";
                                    case "isOnline" -> true;
                                    case "isDead" -> false;
                                    case "getWorld" -> world;
                                    case "getLocation" -> loc.clone();
                                    case "getServer" -> server;
                                    case "getHealth" -> 20.0;
                                    case "getVelocity" -> new Vector(0.0, 0.0, 0.0);
                                    case "getInventory" -> inventory;
                                    case "getType" -> EntityType.PLAYER;
                                    case "getScoreboardTags" -> Set.of();
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    default -> defaultValue(method.getReturnType());
                                });
    }

    private static LivingEntity stubLiving(
            UUID id, World world, EntityType type, String name, AtomicLong health) {
        Set<String> tags = type == EntityType.WARDEN ? Set.of("fugu_hunt_boss") : Set.of();
        return stubLivingTagged(id, world, type, name, health, tags);
    }

    private static LivingEntity stubLivingTagged(
            UUID id, World world, EntityType type, String name, AtomicLong health, Set<String> tags) {
        Location loc = new Location(world, 3.0, 64.0, 0.0);
        // isBossTarget は WARDEN 型でも true（タグに依存しない判定を併用する）
        return (LivingEntity)
                Proxy.newProxyInstance(
                        LivingEntity.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getWorld" -> world;
                                    case "getLocation" -> loc.clone();
                                    case "getType" -> type;
                                    case "getName", "getCustomName" -> name;
                                    case "getHealth" -> (double) health.get();
                                    case "getAbsorptionAmount" -> 0.0;
                                    case "getScoreboardTags" -> tags;
                                    case "isDead" -> health.get() <= 0L;
                                    case "isValid" -> true;
                                    case "getFireTicks", "getFreezeTicks" -> 0;
                                    case "getActivePotionEffects" -> List.of();
                                    case "getPersistentDataContainer" -> null;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    default -> defaultValue(method.getReturnType());
                                });
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
