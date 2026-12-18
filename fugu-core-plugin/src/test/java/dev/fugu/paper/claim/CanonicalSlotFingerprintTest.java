package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.codec.Sha256;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class CanonicalSlotFingerprintTest {

    @Test
    void fingerprintIsDeterministicAndSlotSensitive() {
        var tuple = new CanonicalSlotFingerprint.SlotTuple(
                3, "minecraft:diamond", 2, "claim-1", "EQ:fugu-lounge:darts", "", "", "",
                Sha256.hexOfUtf8("x"));
        String first = CanonicalSlotFingerprint.fingerprintHex(tuple);
        String second = CanonicalSlotFingerprint.fingerprintHex(tuple);
        assertEquals(first, second);
        assertEquals(64, first.length());

        var otherSlot = new CanonicalSlotFingerprint.SlotTuple(
                4, "minecraft:diamond", 2, "claim-1", "EQ:fugu-lounge:darts", "", "", "",
                Sha256.hexOfUtf8("x"));
        assertFalse(first.equals(CanonicalSlotFingerprint.fingerprintHex(otherSlot)));
    }

    private static void assertFalse(boolean value) {
        assertTrue(!value);
    }

    @Test
    void emptySlotHasStableFingerprint() {
        assertEquals(
                CanonicalSlotFingerprint.fingerprintHex(CanonicalSlotFingerprint.SlotTuple.empty(7)),
                CanonicalSlotFingerprint.emptyFingerprint(7));
    }

    @Test
    void deltasContainOnlyChangedSlotsSortedWithRoundTrippableAfterImages() {
        Map<Integer, String> before = Map.of(
                0, CanonicalSlotFingerprint.emptyFingerprint(0),
                1, "fp-keep",
                2, "fp-old");
        Map<Integer, String> after = Map.of(
                0, "fp-new",
                1, "fp-keep",
                2, CanonicalSlotFingerprint.emptyFingerprint(2));
        String json = CanonicalSlotFingerprint.deltasJson(before, after);
        assertEquals(Sha256.hexOfUtf8(json), CanonicalSlotFingerprint.deltasSha256(json));
        Map<Integer, String> parsed = CanonicalSlotFingerprint.parseDeltasAfter(json);
        assertEquals(2, parsed.size());
        assertEquals("fp-new", parsed.get(0));
        assertEquals(CanonicalSlotFingerprint.emptyFingerprint(2), parsed.get(2));
        assertTrue(json.indexOf("\"slot\":0") < json.indexOf("\"slot\":2"));
    }

    @Test
    void canonicalSlotFingerprintsStringIsSlotOrdered() {
        String text = CanonicalSlotFingerprint.canonicalSlotFingerprintsString(
                Map.of(5, "b", 1, "a", 3, "c"));
        assertEquals("1=a;3=c;5=b", text);
    }

    @Test
    void fromItemStackHandlesByteTagOnStrictCraftBukkitPdc() {
        NamespacedKey cauldronKey = Objects.requireNonNull(NamespacedKey.fromString("fugu_potions:alchemy_cauldron"));
        NamespacedKey equipKey = Objects.requireNonNull(NamespacedKey.fromString("fugu:trader_equipment"));
        NamespacedKey attemptKey = Objects.requireNonNull(NamespacedKey.fromString("fugu:claim_attempt_id"));

        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(cauldronKey, (byte) 1);
        store.put(equipKey, "EQ:fugu-potions:alchemy_cauldron");
        store.put(attemptKey, "attempt-cauldron-1");

        PersistentDataContainer pdc = strictPdc(store);
        assertThrows(IllegalArgumentException.class, () -> pdc.get(cauldronKey, PersistentDataType.STRING));

        ItemStack stack = new FakeItemStack(Material.CAULDRON, 1, fakeMeta(pdc));
        CanonicalSlotFingerprint.SlotTuple tuple = CanonicalSlotFingerprint.fromItemStack(2, stack);

        assertEquals(2, tuple.slotIndex());
        assertEquals("minecraft:cauldron", tuple.materialKey());
        assertEquals(1, tuple.amount());
        assertEquals("attempt-cauldron-1", tuple.fuguClaimAttemptId());
        assertEquals("EQ:fugu-potions:alchemy_cauldron", tuple.traderEquipmentKey());
        assertEquals("", tuple.boardSize());
        assertEquals("", tuple.boardInstrument());
        assertEquals("", tuple.dummyOriginId());
        assertEquals(
                CanonicalSlotFingerprint.customPdcFingerprintSha256(Map.of(
                        "fugu:claim_attempt_id", "attempt-cauldron-1",
                        "fugu:trader_equipment", "EQ:fugu-potions:alchemy_cauldron",
                        "fugu_potions:alchemy_cauldron", "1")),
                tuple.customPdcFingerprintSha256());
        assertEquals(64, CanonicalSlotFingerprint.fingerprintHex(tuple).length());
    }

    @Test
    void snapshotScalarsHandlesAllPrimitiveTypesOnStrictCraftBukkitPdc() {
        Map<NamespacedKey, Object> store = new LinkedHashMap<>();
        store.put(Objects.requireNonNull(NamespacedKey.fromString("fugu:s")), "hello");
        store.put(Objects.requireNonNull(NamespacedKey.fromString("fugu:b")), (byte) 1);
        store.put(Objects.requireNonNull(NamespacedKey.fromString("fugu:sh")), (short) 12);
        store.put(Objects.requireNonNull(NamespacedKey.fromString("fugu:i")), 345);
        store.put(Objects.requireNonNull(NamespacedKey.fromString("fugu:l")), 6789L);
        store.put(Objects.requireNonNull(NamespacedKey.fromString("fugu:f")), 1.25f);
        store.put(Objects.requireNonNull(NamespacedKey.fromString("fugu:d")), 3.5d);

        PersistentDataContainer pdc = strictPdc(store);
        Map<String, String> strings = CanonicalSlotFingerprint.snapshotStrings(pdc);
        assertEquals(Map.of("fugu:s", "hello"), strings);

        Map<String, String> scalars = CanonicalSlotFingerprint.snapshotScalars(pdc);
        assertEquals("hello", scalars.get("fugu:s"));
        assertEquals("1", scalars.get("fugu:b"));
        assertEquals("12", scalars.get("fugu:sh"));
        assertEquals("345", scalars.get("fugu:i"));
        assertEquals("6789", scalars.get("fugu:l"));
        assertEquals("1.25", scalars.get("fugu:f"));
        assertEquals("3.5", scalars.get("fugu:d"));
    }

    private static final class FakeItemStack extends ItemStack {
        private final Material type;
        private final int amount;
        private final ItemMeta meta;

        FakeItemStack(Material type, int amount, ItemMeta meta) {
            this.type = type;
            this.amount = amount;
            this.meta = meta;
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }
    }

    private static ItemMeta fakeMeta(PersistentDataContainer pdc) {
        return (ItemMeta) Proxy.newProxyInstance(
                ItemMeta.class.getClassLoader(),
                new Class<?>[] {ItemMeta.class},
                (proxy, method, args) -> {
                    if ("getPersistentDataContainer".equals(method.getName())) {
                        return pdc;
                    }
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) {
                        return false;
                    }
                    if (ret.isPrimitive()) {
                        return 0;
                    }
                    return null;
                });
    }

    private static PersistentDataContainer strictPdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("has".equals(name) && args != null && args.length >= 1) {
                        Object val = store.get((NamespacedKey) args[0]);
                        if (val == null) {
                            return false;
                        }
                        if (args.length >= 2 && args[1] instanceof PersistentDataType<?, ?> type) {
                            return type.getComplexType().isInstance(val);
                        }
                        return true;
                    }
                    if ("get".equals(name) && args != null && args.length >= 2) {
                        Object val = store.get((NamespacedKey) args[0]);
                        if (val == null) {
                            return null;
                        }
                        if (args[1] instanceof PersistentDataType<?, ?> type
                                && !type.getComplexType().isInstance(val)) {
                            throw new IllegalArgumentException(
                                    "The found tag instance ("
                                            + val.getClass().getSimpleName()
                                            + ") cannot store "
                                            + type.getComplexType().getSimpleName());
                        }
                        return val;
                    }
                    if ("getKeys".equals(name)) {
                        return Set.copyOf(store.keySet());
                    }
                    if ("isEmpty".equals(name)) {
                        return store.isEmpty();
                    }
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) {
                        return false;
                    }
                    if (ret.isPrimitive()) {
                        return 0;
                    }
                    return null;
                });
    }
}
