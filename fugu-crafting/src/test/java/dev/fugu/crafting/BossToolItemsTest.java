package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

/**
 * B-251 道具 PDC 読み書きのテスト。
 *
 * <p>単体テスト環境には Bukkit サーバーが無く実 {@code ItemStack} は生成できない
 * （{@code RegistryAccess} 必須のため {@code ExceptionInInitializerError}）。
 * 本番コードは {@link PersistentDataContainer} 抽象で検証するため、フェイク PDC に
 * 精錬残滓・道具・目印を組み立てて同経路を検証する。</p>
 */
class BossToolItemsTest {
    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> backing) {
        InvocationHandler handler =
                (proxy, method, args) -> {
                    try {
                        return switch (method.getName()) {
                            case "get" -> backing.get(args[0]);
                            case "set" -> {
                                backing.put((NamespacedKey) args[0], args[2]);
                                yield null;
                            }
                            case "has" -> backing.containsKey(args[0]);
                            case "remove" -> backing.remove(args[0]);
                            case "getKeys" -> Set.copyOf(backing.keySet());
                            case "isEmpty" -> backing.isEmpty();
                            case "getOrDefault" -> backing.getOrDefault(args[0], args[2]);
                            case "copyTo" -> {
                                PersistentDataContainer target = (PersistentDataContainer) args[0];
                                backing.forEach(
                                        (key, value) -> {
                                            if (value instanceof String s) {
                                                target.set(key, PersistentDataType.STRING, s);
                                            } else if (value instanceof Long l) {
                                                target.set(key, PersistentDataType.LONG, l);
                                            } else if (value instanceof Integer i) {
                                                target.set(key, PersistentDataType.INTEGER, i);
                                            } else if (value instanceof Byte b) {
                                                target.set(key, PersistentDataType.BYTE, b);
                                            }
                                        });
                                yield null;
                            }
                            case "toString" -> "FakePdc" + backing;
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    } catch (ClassCastException e) {
                        throw new InvocationTargetException(e);
                    }
                };
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        BossToolItemsTest.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        handler);
    }

    private static Map<NamespacedKey, Object> backingWithRefined(String refinedId) {
        HashMap<NamespacedKey, Object> map = new HashMap<>();
        if (refinedId != null) {
            map.put(BossToolItems.REFINED_ID_KEY, refinedId);
        }
        return map;
    }

    @Test
    void pdcKeysLiveInBossLifeNamespaceWithLockedNames() {
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
        assertEquals("fugu_bosslife", BossToolItems.REFINED_ID_KEY.getNamespace());
        assertEquals("refined_id", BossToolItems.REFINED_ID_KEY.getKey());
        assertEquals(
                BossResidueCatalog.PDC_REFINED_ID, BossToolItems.REFINED_ID_KEY.getKey());
        assertEquals("tool_id", BossToolItems.TOOL_ID_KEY.getKey());
        assertEquals("fugu_bosslife", BossToolItems.TOOL_ID_KEY.getNamespace());
        // 目印は通常装備が中央保護ガードの対象にならない fugucrafting 名前空間。
        assertEquals("boss_prep_whetstone", BossToolItems.PREP_WHETSTONE_KEY.getKey());
        assertEquals("boss_prep_reinforce", BossToolItems.PREP_REINFORCE_KEY.getKey());
        assertEquals("fugucrafting", BossToolItems.PREP_WHETSTONE_KEY.getNamespace());
        assertEquals("fugucrafting", BossToolItems.PREP_REINFORCE_KEY.getNamespace());
        assertFalse(
                "fugu_bosslife".equals(BossToolItems.PREP_WHETSTONE_KEY.getNamespace()));
        assertFalse(
                "fugu_bosslife".equals(BossToolItems.PREP_REINFORCE_KEY.getNamespace()));
        assertEquals(
                BossToolItems.PREP_WHETSTONE_KEY,
                BossToolItems.prepKey(BossToolCatalog.WHETSTONE));
        assertEquals(
                BossToolItems.PREP_REINFORCE_KEY,
                BossToolItems.prepKey(BossToolCatalog.REINFORCE));
        // 旧キーは読み取り互換用に残す。
        assertEquals("prep_whetstone", BossToolItems.LEGACY_PREP_WHETSTONE_KEY.getKey());
        assertEquals("fugu_bosslife", BossToolItems.LEGACY_PREP_WHETSTONE_KEY.getNamespace());
        assertEquals(
                BossToolItems.LEGACY_PREP_WHETSTONE_KEY,
                BossToolItems.legacyPrepKey(BossToolCatalog.WHETSTONE));
        assertEquals(
                BossToolItems.LEGACY_PREP_REINFORCE_KEY,
                BossToolItems.legacyPrepKey(BossToolCatalog.REINFORCE));
    }

    @Test
    void refinedIdReadingNormalizesAndRejectsMissingOrForeignValues() {
        PersistentDataContainer correct =
                fakePdc(backingWithRefined("nikillum_refined"));
        assertEquals("nikillum_refined", BossToolItems.readRefinedId(correct));
        assertTrue(
                BossToolCatalog.acceptsRefined(
                        BossToolCatalog.WHETSTONE, BossToolItems.readRefinedId(correct)));

        PersistentDataContainer upper = fakePdc(backingWithRefined(" IRON_WARDEN_REFINED "));
        assertEquals("iron_warden_refined", BossToolItems.readRefinedId(upper));
        assertTrue(BossToolCatalog.acceptsRefined(BossToolCatalog.WHETSTONE, BossToolItems.readRefinedId(upper)));

        PersistentDataContainer wrongBoss = fakePdc(backingWithRefined("chogath_refined"));
        assertEquals("chogath_refined", BossToolItems.readRefinedId(wrongBoss));
        assertFalse(
                BossToolCatalog.acceptsRefined(
                        BossToolCatalog.WHETSTONE, BossToolItems.readRefinedId(wrongBoss)));

        PersistentDataContainer missing = fakePdc(new HashMap<>());
        assertNull(BossToolItems.readRefinedId(missing));
        assertFalse(
                BossToolCatalog.acceptsRefined(
                        BossToolCatalog.WHETSTONE, BossToolItems.readRefinedId(missing)));
        assertNull(BossToolItems.readRefinedId((PersistentDataContainer) null));
    }

    @Test
    void slotFromPdcMatchesMatrixOnlyWithCorrectRefinedAndPlainIron() {
        PersistentDataContainer refined = fakePdc(backingWithRefined("forge_titan_refined"));
        PersistentDataContainer plain = fakePdc(new HashMap<>());
        assertEquals(
                "boss_reinforce_kit",
                BossToolCatalog.matchesMatrix(
                                java.util.List.of(
                                        BossToolItems.slot("MAGMA_CREAM", refined, 1),
                                        BossToolItems.slot("IRON_INGOT", plain, 1)))
                        .orElseThrow()
                        .id());

        PersistentDataContainer wrong = fakePdc(backingWithRefined("chogath_refined"));
        assertTrue(
                BossToolCatalog.matchesMatrix(
                                java.util.List.of(
                                        BossToolItems.slot("MAGMA_CREAM", wrong, 1),
                                        BossToolItems.slot("IRON_INGOT", plain, 1)))
                        .isEmpty());
    }

    @Test
    void toolDefinitionReadingUsesToolIdPdcOnly() {
        HashMap<NamespacedKey, Object> map = new HashMap<>();
        map.put(BossToolItems.TOOL_ID_KEY, "boss_whetstone");
        map.put(BossToolItems.BOSS_ONLY_KEY, (byte) 1);
        assertEquals(
                "boss_whetstone",
                BossToolItems.toolDefinitionOf(fakePdc(map)).orElseThrow().id());

        map.put(BossToolItems.TOOL_ID_KEY, "unknown_tool");
        assertTrue(BossToolItems.toolDefinitionOf(fakePdc(map)).isEmpty());

        assertTrue(BossToolItems.toolDefinitionOf(fakePdc(new HashMap<>())).isEmpty());
        assertTrue(BossToolItems.toolDefinitionOf((PersistentDataContainer) null).isEmpty());
    }

    @Test
    void prepMarkLifecycleBlocksDoubleApplyUntilExpiryThenStrips() {
        HashMap<NamespacedKey, Object> map = new HashMap<>();
        PersistentDataContainer pdc = fakePdc(map);
        BossToolCatalog.Definition whetstone = BossToolCatalog.WHETSTONE;
        long now = 1_000_000L;

        assertNull(BossToolItems.prepExpiry(pdc, whetstone));
        assertFalse(BossToolItems.isPrepActive(pdc, whetstone, now));
        assertFalse(BossToolItems.stripExpiredPrep(pdc, whetstone, now));

        long expiry = BossToolCatalog.expiryAt(now, whetstone);
        BossToolItems.markPrep(pdc, whetstone, expiry);
        assertEquals(Long.valueOf(expiry), BossToolItems.prepExpiry(pdc, whetstone));
        assertEquals(Long.valueOf(expiry), map.get(BossToolItems.PREP_WHETSTONE_KEY));
        assertTrue(BossToolItems.isPrepActive(pdc, whetstone, now));
        assertTrue(BossToolItems.isPrepActive(pdc, whetstone, expiry - 1));
        assertFalse(BossToolItems.isPrepActive(pdc, whetstone, expiry));
        // 有効中は期限切れ除去もできない（二重適用拒否の根拠）。
        assertFalse(BossToolItems.stripExpiredPrep(pdc, whetstone, now));
        assertEquals(Long.valueOf(expiry), BossToolItems.prepExpiry(pdc, whetstone));

        // 期限到達で除去でき、再適用可能になる。
        assertTrue(BossToolItems.stripExpiredPrep(pdc, whetstone, expiry));
        assertNull(BossToolItems.prepExpiry(pdc, whetstone));
        assertFalse(map.containsKey(BossToolItems.PREP_WHETSTONE_KEY));
    }

    @Test
    void stripAllPrepRemovesBothMarksButKeepsToolAndRefinedIds() {
        HashMap<NamespacedKey, Object> map = new HashMap<>();
        PersistentDataContainer pdc = fakePdc(map);
        map.put(BossToolItems.TOOL_ID_KEY, "boss_reinforce_kit");
        map.put(BossToolItems.REFINED_ID_KEY, "ashvald_refined");
        BossToolItems.markPrep(pdc, BossToolCatalog.WHETSTONE, 42L);
        BossToolItems.markPrep(pdc, BossToolCatalog.REINFORCE, 43L);
        BossToolItems.stripAllPrep(pdc);
        assertFalse(map.containsKey(BossToolItems.PREP_WHETSTONE_KEY));
        assertFalse(map.containsKey(BossToolItems.PREP_REINFORCE_KEY));
        assertEquals("boss_reinforce_kit", map.get(BossToolItems.TOOL_ID_KEY));
        assertEquals("ashvald_refined", map.get(BossToolItems.REFINED_ID_KEY));

        BossToolItems.markPrep(pdc, BossToolCatalog.REINFORCE, 99L);
        BossToolItems.stripPrep(pdc, BossToolCatalog.REINFORCE);
        assertNull(BossToolItems.prepExpiry(pdc, BossToolCatalog.REINFORCE));
    }

    @Test
    void legacyBossLifePrepMarkIsReadAndMigratedToCraftingNamespace() {
        HashMap<NamespacedKey, Object> map = new HashMap<>();
        PersistentDataContainer pdc = fakePdc(map);
        BossToolCatalog.Definition whetstone = BossToolCatalog.WHETSTONE;
        map.put(BossToolItems.LEGACY_PREP_WHETSTONE_KEY, 55_000L);

        // 旧目印も期限として読める（読み取り互換）。
        assertEquals(Long.valueOf(55_000L), BossToolItems.prepExpiry(pdc, whetstone));
        assertTrue(BossToolItems.hasLegacyPrep(pdc, whetstone));
        assertTrue(BossToolCatalog.isPrepActive(BossToolItems.prepExpiry(pdc, whetstone), 1_000L));

        assertTrue(BossToolItems.migratePrep(pdc, whetstone));
        assertFalse(map.containsKey(BossToolItems.LEGACY_PREP_WHETSTONE_KEY));
        assertEquals(Long.valueOf(55_000L), map.get(BossToolItems.PREP_WHETSTONE_KEY));
        assertEquals(Long.valueOf(55_000L), BossToolItems.prepExpiry(pdc, whetstone));
        assertFalse(BossToolItems.hasLegacyPrep(pdc, whetstone));
        // 再移行は対象なし。
        assertFalse(BossToolItems.migratePrep(pdc, whetstone));

        // 新旧両方ある場合は新を優先し旧だけ除去する。
        map.put(BossToolItems.LEGACY_PREP_WHETSTONE_KEY, 1L);
        assertTrue(BossToolItems.migratePrep(pdc, whetstone));
        assertEquals(Long.valueOf(55_000L), BossToolItems.prepExpiry(pdc, whetstone));
        assertFalse(map.containsKey(BossToolItems.LEGACY_PREP_WHETSTONE_KEY));

        // stripExpired / stripPrep も旧目印を除去する。
        map.put(BossToolItems.LEGACY_PREP_REINFORCE_KEY, 10L);
        assertTrue(BossToolItems.stripExpiredPrep(pdc, BossToolCatalog.REINFORCE, 100L));
        assertFalse(map.containsKey(BossToolItems.LEGACY_PREP_REINFORCE_KEY));
        BossToolItems.stripAllPrep(pdc);
        assertFalse(map.containsKey(BossToolItems.PREP_WHETSTONE_KEY));
        assertFalse(map.containsKey(BossToolItems.LEGACY_PREP_WHETSTONE_KEY));
    }

    @Test
    void markPrepWritesOnlyCraftingNamespaceAndRemovesLegacy() {
        HashMap<NamespacedKey, Object> map = new HashMap<>();
        PersistentDataContainer pdc = fakePdc(map);
        map.put(BossToolItems.TOOL_ID_KEY, "boss_whetstone");
        map.put(BossToolItems.LEGACY_PREP_WHETSTONE_KEY, 1L);
        BossToolItems.markPrep(pdc, BossToolCatalog.WHETSTONE, 9_999L);
        assertEquals(Long.valueOf(9_999L), map.get(BossToolItems.PREP_WHETSTONE_KEY));
        assertFalse(map.containsKey(BossToolItems.LEGACY_PREP_WHETSTONE_KEY));
        // 新目印キーは fugu_bosslife を含まないため通常装備は保護対象にならない。
        for (NamespacedKey key : map.keySet()) {
            if (key.getKey().contains("prep")) {
                assertEquals("fugucrafting", key.getNamespace(), key.toString());
            }
        }
        // 道具本体の識別（tool_id）は fugu_bosslife のまま。
        assertEquals("fugu_bosslife", BossToolItems.TOOL_ID_KEY.getNamespace());
    }

    @Test
    void slotFlagsBossLifePdcSoRawResidueIronIsNotPlainCommon() {
        // F4: 生残滓（residue_id 付き IRON_INGOT）は共通素材として拒否される。
        HashMap<NamespacedKey, Object> rawBacking = new HashMap<>();
        rawBacking.put(
                BossToolItems.key(BossResidueCatalog.PDC_RESIDUE_ID), "nikillum_blade_residue");
        PersistentDataContainer rawPdc = fakePdc(rawBacking);
        assertTrue(BossToolItems.hasBossLifePdc(rawPdc));
        BossToolCatalog.MatrixSlot rawSlot = BossToolItems.slot("IRON_INGOT", rawPdc, 1);
        assertNull(rawSlot.refinedId());
        assertTrue(rawSlot.hasBossLifePdc());
        assertFalse(rawSlot.isPlainCommon());

        // PDC なし通常 IRON_INGOT は従来どおり共通素材として許可される。
        PersistentDataContainer plainPdc = fakePdc(new HashMap<>());
        assertFalse(BossToolItems.hasBossLifePdc(plainPdc));
        assertFalse(BossToolItems.hasBossLifePdc(null));
        BossToolCatalog.MatrixSlot plainSlot = BossToolItems.slot("IRON_INGOT", plainPdc, 1);
        assertFalse(plainSlot.hasBossLifePdc());
        assertTrue(plainSlot.isPlainCommon());

        // 精錬残滓枠は不変: refined_id 付きは共通素材にはならず精錬として受理される。
        PersistentDataContainer refinedPdc = fakePdc(backingWithRefined("nikillum_refined"));
        BossToolCatalog.MatrixSlot refinedSlot = BossToolItems.slot("IRON_INGOT", refinedPdc, 1);
        assertTrue(refinedSlot.hasBossLifePdc());
        assertFalse(refinedSlot.isPlainCommon());
        assertEquals(
                "boss_whetstone",
                BossToolCatalog.matchesMatrix(
                                java.util.List.of(refinedSlot, plainSlot))
                        .orElseThrow()
                        .id());
        assertTrue(
                BossToolCatalog.matchesMatrix(
                                java.util.List.of(refinedSlot, rawSlot))
                        .isEmpty());
    }

    @Test
    void staleMarkStripsWhenServiceInactiveThenReapplySucceeds() {
        // P1-2: サービス非活性（討伐 clear 等）＋目印有効 = 陳腐化として strip → 再適用できる。
        HashMap<NamespacedKey, Object> map = new HashMap<>();
        PersistentDataContainer pdc = fakePdc(map);
        BossToolCatalog.Definition whetstone = BossToolCatalog.WHETSTONE;
        long now = 2_000_000L;
        BossToolItems.markPrep(pdc, whetstone, now + 600_000L);
        Long expiry = BossToolItems.prepExpiry(pdc, whetstone);
        assertEquals(
                BossToolUseListener.ApplyGate.STRIP_STALE_MARK,
                BossToolUseListener.decideApply(false, expiry, now));
        BossToolItems.stripPrep(pdc, whetstone);
        assertNull(BossToolItems.prepExpiry(pdc, whetstone));
        long newExpiry = BossToolCatalog.expiryAt(now, whetstone);
        BossToolItems.markPrep(pdc, whetstone, newExpiry);
        assertEquals(Long.valueOf(newExpiry), BossToolItems.prepExpiry(pdc, whetstone));
        assertTrue(BossToolItems.isPrepActive(pdc, whetstone, now));
    }
}
