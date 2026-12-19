package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.enchant.EnchantPdcIntegrityValidator.DiffContext;
import dev.fugu.enchant.EnchantPdcIntegrityValidator.NormalizedItemRecord;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

/**
 * Record-level validation/fingerprint tests. Live ItemStack construction requires a Paper
 * registry (offline tests cannot build one), so the canonical record and diff axes are exercised
 * directly — the same code paths BetterMending uses for live items and .dat-restored items.
 */
final class EnchantPdcIntegrityValidatorTest {
    private static NormalizedItemRecord sword(int damage, Integer maxCustom, Map<String, String> pdc) {
        return new NormalizedItemRecord(
                "minecraft:diamond_sword",
                1,
                damage,
                maxCustom,
                Map.of("minecraft:mending", 1),
                Map.of(),
                "",
                List.of("foreign line"),
                List.of(),
                pdc,
                false);
    }

    @Test
    void zeroDamageComponentIsNormalizedAway() {
        NormalizedItemRecord pristine = sword(0, null, Map.of());
        assertFalse(pristine.canonicalCore().contains("|damage="));
        NormalizedItemRecord damaged = sword(5, null, Map.of());
        assertTrue(damaged.canonicalCore().contains("|damage=5"));
        assertEquals(pristine.fingerprintCore(), sword(0, null, Map.of()).fingerprintCore());
        assertFalse(pristine.fingerprintCore().equals(damaged.fingerprintCore()));
    }

    @Test
    void datRestoredRecordSharesFingerprintWithLiveRecord() {
        Map<String, String> pdc = Map.of("fuguenchantbridge:unbreaking_base_max", "INTEGER:1561");
        NormalizedItemRecord live = sword(37, 32000, pdc);
        NormalizedItemRecord fromDat =
                EnchantPdcIntegrityValidator.recordFromDatComponents(
                        "minecraft:diamond_sword",
                        1,
                        37,
                        32000,
                        Map.of("minecraft:mending", 1),
                        Map.of(),
                        "",
                        List.of("foreign line"),
                        pdc,
                        false);
        assertEquals(live.fingerprintCore(), fromDat.fingerprintCore());
    }

    @Test
    void individualIdentityExcludesDamageAndBridgeDisplay() {
        Map<String, String> pdc =
                Map.of(
                        "fuguenchantbridge:stat_lore_sig", "STRING:abc",
                        "fuguenchantbridge:binding_deaths_left", "INTEGER:3",
                        "fugu:gacha_prize", "BYTE:1");
        NormalizedItemRecord original =
                new NormalizedItemRecord(
                        "minecraft:iron_chestplate",
                        1,
                        99,
                        null,
                        Map.of("minecraft:protection", 4),
                        Map.of(),
                        "name",
                        List.of(
                                EnchantPdcIntegrityValidator.encodeLoreLine(
                                        "bridge", "fuguenchantbridge/stat_lore"),
                                EnchantPdcIntegrityValidator.encodeLoreLine("foreign", "")),
                        List.of("HIDE_ENCHANTS"),
                        pdc,
                        false);
        NormalizedItemRecord identity = original.individualIdentity();
        assertEquals(0, identity.damage());
        assertFalse(identity.pdc().containsKey("fuguenchantbridge:stat_lore_sig"));
        assertFalse(identity.pdc().containsKey("fuguenchantbridge:binding_deaths_left"));
        assertEquals("BYTE:1", identity.pdc().get("fugu:gacha_prize"));
        assertEquals(1, identity.loreLines().size());
    }

    @Test
    void diffAllowsPureDamageRepairAxis() {
        NormalizedItemRecord before = sword(100, null, Map.of());
        NormalizedItemRecord after = sword(60, null, Map.of());
        List<String> violations =
                EnchantPdcIntegrityValidator.diffViolations(
                        before,
                        after,
                        new DiffContext(false, 100, 40L, false, 1561, false));
        assertTrue(violations.isEmpty(), violations::toString);
    }

    @Test
    void diffRejectsDamageMismatchAndProtectedChanges() {
        NormalizedItemRecord before = sword(100, null, Map.of("fugu:gacha_prize", "BYTE:1"));
        NormalizedItemRecord wrongDamage = sword(61, null, Map.of("fugu:gacha_prize", "BYTE:1"));
        assertFalse(
                EnchantPdcIntegrityValidator.diffViolations(
                                before,
                                wrongDamage,
                                new DiffContext(false, 100, 40L, false, 1561, false))
                        .isEmpty());
        NormalizedItemRecord pdcChanged = sword(60, null, Map.of());
        List<String> violations =
                EnchantPdcIntegrityValidator.diffViolations(
                        before,
                        pdcChanged,
                        new DiffContext(false, 100, 40L, false, 1561, false));
        assertEquals(1, violations.size());
        assertTrue(violations.get(0).contains("fugu:gacha_prize"));
    }

    @Test
    void diffAllowsUnbreakingNormalizationAxisOnly() {
        NormalizedItemRecord before = sword(50, null, Map.of());
        NormalizedItemRecord after =
                sword(400, 32022, Map.of("fuguenchantbridge:unbreaking_base_max", "INTEGER:1561"));
        List<String> violations =
                EnchantPdcIntegrityValidator.diffViolations(
                        before,
                        after,
                        new DiffContext(true, 500, 100L, true, 32022, true));
        assertTrue(violations.isEmpty(), violations::toString);
        // Same normalization without the unbreaking allowance must be rejected.
        assertFalse(
                EnchantPdcIntegrityValidator.diffViolations(
                                before,
                                after,
                                new DiffContext(true, 500, 100L, true, 32022, false))
                        .isEmpty());
    }

    @Test
    void diffProtectsForeignLoreAndBridgeLoreWithoutRefresh() {
        String bridgeLine =
                EnchantPdcIntegrityValidator.encodeLoreLine("bridge old", "fuguenchantbridge/stat_lore");
        String bridgeNew =
                EnchantPdcIntegrityValidator.encodeLoreLine("bridge new", "fuguenchantbridge/stat_lore");
        NormalizedItemRecord before =
                new NormalizedItemRecord(
                        "minecraft:diamond_sword", 1, 100, null, Map.of(), Map.of(), "",
                        List.of(bridgeLine, "foreign"), List.of(), Map.of(), false);
        NormalizedItemRecord bridgeChanged =
                new NormalizedItemRecord(
                        "minecraft:diamond_sword", 1, 60, null, Map.of(), Map.of(), "",
                        List.of(bridgeNew, "foreign"), List.of("HIDE_ENCHANTS"), Map.of(), false);
        assertTrue(
                EnchantPdcIntegrityValidator.diffViolations(
                                before,
                                bridgeChanged,
                                new DiffContext(false, 100, 40L, true, 0, false))
                        .isEmpty());
        assertFalse(
                EnchantPdcIntegrityValidator.diffViolations(
                                before,
                                bridgeChanged,
                                new DiffContext(false, 100, 40L, false, 0, false))
                        .isEmpty());
        NormalizedItemRecord foreignChanged =
                new NormalizedItemRecord(
                        "minecraft:diamond_sword", 1, 60, null, Map.of(), Map.of(), "",
                        List.of(bridgeLine, "tampered"), List.of(), Map.of(), false);
        assertFalse(
                EnchantPdcIntegrityValidator.diffViolations(
                                before,
                                foreignChanged,
                                new DiffContext(false, 100, 40L, true, 0, false))
                        .isEmpty());
    }

    @Test
    void plainTextForFingerprintDoesNotResolveTranslations() {
        // Live lore lines may carry translatable enchantment names; the fingerprint must use
        // the translation key verbatim (matching the .dat NBT "translate" value), never a
        // locale-resolved rendering, regardless of GlobalTranslator registration.
        assertEquals(
                "enchantment.minecraft.mending Lv1  修練+6/XP",
                EnchantPdcIntegrityValidator.plainTextForFingerprint(
                        Component.translatable("enchantment.minecraft.mending")
                                .append(Component.text(" Lv1"))
                                .append(Component.text("  "))
                                .append(Component.text("修練+6/XP"))));
        assertEquals(
                "✦ 実効 ×1",
                EnchantPdcIntegrityValidator.plainTextForFingerprint(
                        Component.text("✦ 実効").append(Component.text(" ×1"))));
    }

    @Test
    void bridgeLoreLineDetection() {
        assertTrue(
                EnchantPdcIntegrityValidator.isBridgeLoreLine(
                        EnchantPdcIntegrityValidator.encodeLoreLine("x", "fuguenchantbridge/stat_lore")));
        assertFalse(
                EnchantPdcIntegrityValidator.isBridgeLoreLine(
                        EnchantPdcIntegrityValidator.encodeLoreLine("plain foreign", "")));
    }
}
