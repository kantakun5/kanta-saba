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
 * B-268 精錬残滓の PDC 読み書きとマトリクス変換のテスト。
 *
 * <p>単体テスト環境には Bukkit サーバーが無く実 {@code ItemStack} は生成できないため
 * （{@code BossToolItemsTest} と同事情）、フェイク PDC で同経路（{@link BossRefineItems#stampRefined} /
 * {@code slot} / 読み取りヘルパ）を検証する。</p>
 */
class BossRefineItemsTest {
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
                        BossRefineItemsTest.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        handler);
    }

    @Test
    void pdcKeysLiveInBossLifeNamespaceWithLockedNames() {
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
        assertEquals("fugu_bosslife", BossRefineItems.RESIDUE_ID_KEY.getNamespace());
        assertEquals("residue_id", BossRefineItems.RESIDUE_ID_KEY.getKey());
        assertEquals(
                BossResidueCatalog.PDC_RESIDUE_ID, BossRefineItems.RESIDUE_ID_KEY.getKey());
        assertEquals("fugu_bosslife", BossRefineItems.REFINED_ID_KEY.getNamespace());
        assertEquals("refined_id", BossRefineItems.REFINED_ID_KEY.getKey());
        assertEquals(BossToolItems.REFINED_ID_KEY, BossRefineItems.REFINED_ID_KEY);
    }

    @Test
    void stampRefinedSetsRefinedIdAndBossOnlyWithoutResidueId() {
        HashMap<NamespacedKey, Object> backing = new HashMap<>();
        PersistentDataContainer pdc = fakePdc(backing);
        BossResidueCatalog.Residue residue =
                BossResidueCatalog.byBossId("forge_titan").orElseThrow();
        BossRefineItems.stampRefined(pdc, residue);

        assertEquals("forge_titan_refined", backing.get(BossRefineItems.REFINED_ID_KEY));
        assertEquals(Byte.valueOf((byte) 1), backing.get(BossRefineItems.BOSS_ONLY_KEY));
        // 生残滓と区別するため residue_id は付けない。boss_id も付けない。
        assertFalse(backing.containsKey(BossRefineItems.RESIDUE_ID_KEY));
        assertFalse(
                backing.containsKey(
                        BossToolItems.key(BossResidueCatalog.PDC_BOSS_ID)));
        assertTrue(BossToolItems.hasBossLifePdc(pdc));

        assertEquals("forge_titan_refined", BossRefineItems.readRefinedId(pdc));
        assertNull(BossRefineItems.readResidueId(pdc));
        assertEquals(
                "forge_titan",
                BossRefineItems.refinedDefinitionOf(pdc).orElseThrow().bossId());

        // null 耐性。
        BossRefineItems.stampRefined(null, residue);
        BossRefineItems.stampRefined(pdc, null);
        assertNull(BossRefineItems.readResidueId((PersistentDataContainer) null));
        assertTrue(BossRefineItems.refinedDefinitionOf(fakePdc(new HashMap<>())).isEmpty());
    }

    @Test
    void readResidueIdNormalizesRawResiduePdc() {
        HashMap<NamespacedKey, Object> backing = new HashMap<>();
        backing.put(BossRefineItems.RESIDUE_ID_KEY, " ASHVALD_ASH_RESIDUE ");
        PersistentDataContainer rawPdc = fakePdc(backing);
        assertEquals("ashvald_ash_residue", BossRefineItems.readResidueId(rawPdc));
        assertNull(BossRefineItems.readRefinedId(rawPdc));
        assertTrue(BossRefineItems.refinedDefinitionOf(rawPdc).isEmpty());
    }

    @Test
    void slotFromPdcMatchesRefineOnlyForRawResiduePlusPlainCoal() {
        // 生残滓 PDC（ashvald）+ 素の石炭 → 精錬マッチ。
        HashMap<NamespacedKey, Object> rawBacking = new HashMap<>();
        rawBacking.put(BossRefineItems.RESIDUE_ID_KEY, "ashvald_ash_residue");
        rawBacking.put(BossToolItems.BOSS_ONLY_KEY, (byte) 1);
        BossRefineCatalog.MatrixSlot rawSlot =
                BossRefineItems.slot("NETHERITE_SCRAP", fakePdc(rawBacking), 1);
        BossRefineCatalog.MatrixSlot coalSlot =
                new BossRefineCatalog.MatrixSlot("COAL", null, null, 1);
        assertEquals(
                "ashvald_refined",
                BossRefineCatalog.matchesMatrix(java.util.List.of(rawSlot, coalSlot))
                        .orElseThrow()
                        .refinedId());

        // 素の同素材（PDC なし）+ 石炭は拒否。
        BossRefineCatalog.MatrixSlot plainSlot =
                BossRefineItems.slot("NETHERITE_SCRAP", fakePdc(new HashMap<>()), 1);
        assertTrue(
                BossRefineCatalog.matchesMatrix(java.util.List.of(plainSlot, coalSlot))
                        .isEmpty());

        // 精錬残滓 PDC のスロット + 石炭は拒否（精錬残滓は入力にできない）。
        HashMap<NamespacedKey, Object> refinedBacking = new HashMap<>();
        BossRefineItems.stampRefined(
                fakePdc(refinedBacking), BossResidueCatalog.byBossId("ashvald").orElseThrow());
        BossRefineCatalog.MatrixSlot refinedSlot =
                BossRefineItems.slot("NETHERITE_SCRAP", fakePdc(refinedBacking), 1);
        assertEquals("ashvald_refined", refinedSlot.refinedId());
        assertNull(refinedSlot.residueId());
        assertTrue(
                BossRefineCatalog.matchesMatrix(java.util.List.of(refinedSlot, coalSlot))
                        .isEmpty());

        // 別ボスの生残滓（Material 不一致）は拒否。
        HashMap<NamespacedKey, Object> wrongBacking = new HashMap<>();
        wrongBacking.put(BossRefineItems.RESIDUE_ID_KEY, "nikillum_blade_residue");
        BossRefineCatalog.MatrixSlot wrongSlot =
                BossRefineItems.slot("NETHERITE_SCRAP", fakePdc(wrongBacking), 1);
        assertTrue(
                BossRefineCatalog.matchesMatrix(java.util.List.of(wrongSlot, coalSlot))
                        .isEmpty());
    }

    @Test
    void loreLinesFollowExistingTradeBanSystem() {
        assertEquals("取引不可・売却不可", BossRefineItems.LORE_LINE_2);
        assertEquals(BossToolItems.LORE_TRADE_LINE, BossRefineItems.LORE_LINE_2);
        assertTrue(BossRefineItems.LORE_LINE_1.contains("加工素材"));
        assertEquals(2, BossRefineItems.refinedLoreLines().size());
    }

    @Test
    void refinedDisplayNamesComeFromResidueCatalog() {
        for (BossRefineCatalog.RefineDefinition definition : BossRefineCatalog.all()) {
            assertEquals(
                    definition.residue().refinedName(),
                    BossResidueCatalog.byRefinedId(definition.refinedId())
                            .orElseThrow()
                            .refinedName(),
                    definition.bossId());
            assertTrue(definition.residue().refinedName().startsWith("精錬・"));
        }
    }
}
