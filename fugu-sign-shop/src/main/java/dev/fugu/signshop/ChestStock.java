package dev.fugu.signshop;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

public final class ChestStock {
    static final NamespacedKey STAT_LORE_SIG_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.BRIDGE_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.STAT_LORE_SIG_KEY);
    private static final List<PersistentDataType<?, ?>> SCALAR_PDC_TYPES =
            List.of(
                    PersistentDataType.INTEGER,
                    PersistentDataType.STRING,
                    PersistentDataType.BYTE,
                    PersistentDataType.LONG,
                    PersistentDataType.DOUBLE,
                    PersistentDataType.FLOAT,
                    PersistentDataType.SHORT,
                    PersistentDataType.BOOLEAN,
                    PersistentDataType.BYTE_ARRAY,
                    PersistentDataType.INTEGER_ARRAY,
                    PersistentDataType.LONG_ARRAY);
    private static final List<PersistentDataType<?, ?>> LIST_PDC_TYPES =
            List.of(
                    PersistentDataType.LIST.strings(),
                    PersistentDataType.LIST.integers(),
                    PersistentDataType.LIST.bytes(),
                    PersistentDataType.LIST.shorts(),
                    PersistentDataType.LIST.longs(),
                    PersistentDataType.LIST.floats(),
                    PersistentDataType.LIST.doubles(),
                    PersistentDataType.LIST.booleans(),
                    PersistentDataType.LIST.byteArrays(),
                    PersistentDataType.LIST.integerArrays(),
                    PersistentDataType.LIST.longArrays());

    private ChestStock() {}

    static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    public static boolean isAllowedShopContainer(BlockState state) {
        return state instanceof Chest || state instanceof Barrel;
    }

    static boolean isAllowedStorageMaterialName(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return false;
        }
        return "CHEST".equals(materialName)
                || "TRAPPED_CHEST".equals(materialName)
                || "BARREL".equals(materialName);
    }

    public static Inventory inventoryOf(Block chestBlock) {
        if (chestBlock == null) {
            return null;
        }
        BlockState state = chestBlock.getState();
        if (!isAllowedShopContainer(state) || !(state instanceof Container container)) {
            return null;
        }
        return container.getInventory();
    }

    /**
     * Matches {@code candidate} against {@code template}, using exact {@link ItemStack#isSimilar}
     * first and only tolerating transient {@code FuguEnchantBridge} stat-lore / {@code
     * fuguenchantbridge:stat_lore_sig} refreshes when all identity fields and other PDC entries
     * are identical.
     */
    public static boolean matches(ItemStack candidate, ItemStack template) {
        if (candidate == null || template == null) {
            return false;
        }
        if (candidate.getType() != template.getType() || isAir(candidate.getType())) {
            return false;
        }
        if (candidate.isSimilar(template)) {
            return true;
        }
        ItemMeta cm = candidate.hasItemMeta() ? candidate.getItemMeta() : null;
        ItemMeta tm = template.hasItemMeta() ? template.getItemMeta() : null;
        if (cm == null || tm == null) {
            return false;
        }
        if (!hasStatLoreOrSig(cm) && !hasStatLoreOrSig(tm)) {
            return false;
        }
        if (Bukkit.getServer() != null) {
            ItemStack normCandidate = normalizeForStatMatch(candidate);
            ItemStack normTemplate = normalizeForStatMatch(template);
            return normCandidate != null && normTemplate != null && normCandidate.isSimilar(normTemplate);
        }
        if ((cm instanceof EnchantmentStorageMeta) != (tm instanceof EnchantmentStorageMeta)) {
            return false;
        }
        Map<String, Integer> cStored =
                cm instanceof EnchantmentStorageMeta cs
                        ? enchantKeyMap(safeStoredEnchants(cs))
                        : Map.of();
        Map<String, Integer> tStored =
                tm instanceof EnchantmentStorageMeta ts
                        ? enchantKeyMap(safeStoredEnchants(ts))
                        : Map.of();
        return matchesMetaParts(
                cm,
                tm,
                enchantKeyMap(safeEnchants(cm)),
                enchantKeyMap(safeEnchants(tm)),
                cStored,
                tStored);
    }

    /**
     * Clones {@code stack} and strips only transient {@code FuguEnchantBridge} {@code
     * stat_lore_sig} PDC, stat-lore lines, and {@link ItemFlag#HIDE_ENCHANTS} so Paper's native
     * {@link ItemStack#isSimilar} compares every other meta/component/PDC field accurately.
     */
    static ItemStack normalizeForStatMatch(ItemStack stack) {
        if (stack == null) {
            return null;
        }
        ItemStack copy = stack.clone();
        ItemMeta meta = copy.hasItemMeta() ? copy.getItemMeta() : null;
        if (meta != null) {
            if (STAT_LORE_SIG_KEY != null) {
                meta.getPersistentDataContainer().remove(STAT_LORE_SIG_KEY);
            }
            if (meta.hasLore()) {
                List<Component> stripped = stripStatLore(meta.lore());
                meta.lore(stripped.isEmpty() ? null : stripped);
            }
            meta.removeItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_STORED_ENCHANTS);
            copy.setItemMeta(meta);
        }
        return copy;
    }

    static boolean matchesMetaParts(
            ItemMeta cm,
            ItemMeta tm,
            Map<String, Integer> candEnchants,
            Map<String, Integer> tmplEnchants,
            Map<String, Integer> candStoredEnchants,
            Map<String, Integer> tmplStoredEnchants) {
        if (cm == null || tm == null) {
            return false;
        }
        if (!hasStatLoreOrSig(cm) && !hasStatLoreOrSig(tm)) {
            return false;
        }
        if (cm.hasDisplayName() != tm.hasDisplayName()) {
            return false;
        }
        if (cm.hasDisplayName() && !Objects.equals(cm.displayName(), tm.displayName())) {
            return false;
        }
        if (cm.hasItemName() != tm.hasItemName()) {
            return false;
        }
        if (cm.hasItemName() && !Objects.equals(cm.itemName(), tm.itemName())) {
            return false;
        }
        if (!Objects.equals(candEnchants, tmplEnchants)) {
            return false;
        }
        if (!Objects.equals(candStoredEnchants, tmplStoredEnchants)) {
            return false;
        }
        if ((cm instanceof Damageable) != (tm instanceof Damageable)) {
            return false;
        }
        if (cm instanceof Damageable cd && tm instanceof Damageable td) {
            int cDmg = cd.hasDamage() ? cd.getDamage() : 0;
            int tDmg = td.hasDamage() ? td.getDamage() : 0;
            if (cd.hasDamage() != td.hasDamage() || cDmg != tDmg) {
                return false;
            }
            if (cd.hasMaxDamage() != td.hasMaxDamage()) {
                return false;
            }
            if (cd.hasMaxDamage() && cd.getMaxDamage() != td.getMaxDamage()) {
                return false;
            }
        }
        if (cm.isUnbreakable() != tm.isUnbreakable()) {
            return false;
        }
        if (cm.hasCustomModelData() != tm.hasCustomModelData()) {
            return false;
        }
        if (cm.hasCustomModelData() && cm.getCustomModelData() != tm.getCustomModelData()) {
            return false;
        }
        if (!Objects.equals(cm.getAttributeModifiers(), tm.getAttributeModifiers())) {
            return false;
        }
        if (!nonStatFlagsEqual(cm.getItemFlags(), tm.getItemFlags())) {
            return false;
        }
        if (!Objects.equals(stripStatLore(cm.lore()), stripStatLore(tm.lore()))) {
            return false;
        }
        return nonStatPdcEquals(cm.getPersistentDataContainer(), tm.getPersistentDataContainer(), true);
    }

    private static Map<String, Integer> enchantKeyMap(Map<Enchantment, Integer> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> e : raw.entrySet()) {
            if (e.getKey() != null && e.getKey().getKey() != null && e.getValue() != null) {
                out.put(e.getKey().getKey().toString(), e.getValue());
            }
        }
        return out;
    }

    static boolean hasStatLoreOrSig(ItemMeta meta) {
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc != null
                && STAT_LORE_SIG_KEY != null
                && (pdc.has(STAT_LORE_SIG_KEY, PersistentDataType.STRING)
                        || pdc.has(STAT_LORE_SIG_KEY)
                        || pdc.getKeys().contains(STAT_LORE_SIG_KEY))) {
            return true;
        }
        if (!meta.hasLore()) {
            return false;
        }
        List<Component> lore = meta.lore();
        if (lore == null) {
            return false;
        }
        for (Component line : lore) {
            if (isBridgeLoreLine(line) || isStatLoreHeader(line)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBridgeLoreLine(Component line) {
        return line != null && EnchantBridgeContract.isBridgeLoreInsertion(line.insertion());
    }

    private static boolean isStatLoreHeader(Component line) {
        if (line == null) {
            return false;
        }
        String plain = PlainTextComponentSerializer.plainText().serialize(line);
        return EnchantBridgeContract.isLegacyBridgeHeader(plain);
    }

    static List<Component> stripStatLore(List<Component> lore) {
        if (lore == null || lore.isEmpty()) {
            return List.of();
        }
        boolean hasBridgeInsertion = false;
        for (Component line : lore) {
            if (isBridgeLoreLine(line)) {
                hasBridgeInsertion = true;
                break;
            }
        }
        if (hasBridgeInsertion) {
            List<Component> kept = new ArrayList<>(lore.size());
            for (Component line : lore) {
                if (!isBridgeLoreLine(line)) {
                    kept.add(line);
                }
            }
            return kept;
        }
        boolean inLegacyBridge = false;
        List<Component> kept = new ArrayList<>(lore.size());
        for (Component line : lore) {
            if (line == null) {
                if (!inLegacyBridge) {
                    kept.add(null);
                }
                continue;
            }
            String insertion = line.insertion();
            if (EnchantBridgeContract.isAffixLoreInsertion(insertion)
                    || EnchantBridgeContract.isBagLoreInsertion(insertion)) {
                inLegacyBridge = false;
                kept.add(line);
                continue;
            }
            String plain = PlainTextComponentSerializer.plainText().serialize(line);
            if (!inLegacyBridge) {
                if (EnchantBridgeContract.isLegacyBridgeHeader(plain)) {
                    inLegacyBridge = true;
                    continue;
                }
                kept.add(line);
                continue;
            }
            if (EnchantBridgeContract.isLegacyBridgeFooter(plain)) {
                inLegacyBridge = false;
            }
        }
        return kept;
    }

    private static Map<Enchantment, Integer> safeEnchants(ItemMeta meta) {
        Map<Enchantment, Integer> map = meta.getEnchants();
        return map == null ? Map.of() : map;
    }

    private static Map<Enchantment, Integer> safeStoredEnchants(EnchantmentStorageMeta meta) {
        Map<Enchantment, Integer> map = meta.getStoredEnchants();
        return map == null ? Map.of() : map;
    }

    static boolean nonStatFlagsEqual(Set<ItemFlag> a, Set<ItemFlag> b) {
        EnumSet<ItemFlag> fa = EnumSet.noneOf(ItemFlag.class);
        EnumSet<ItemFlag> fb = EnumSet.noneOf(ItemFlag.class);
        if (a != null) {
            fa.addAll(a);
        }
        if (b != null) {
            fb.addAll(b);
        }
        fa.remove(ItemFlag.HIDE_ENCHANTS);
        fa.remove(ItemFlag.HIDE_STORED_ENCHANTS);
        fb.remove(ItemFlag.HIDE_ENCHANTS);
        fb.remove(ItemFlag.HIDE_STORED_ENCHANTS);
        return fa.equals(fb);
    }

    private static boolean nonStatPdcEquals(
            PersistentDataContainer a, PersistentDataContainer b, boolean ignoreStatSig) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            PersistentDataContainer nonNull = a != null ? a : b;
            Set<NamespacedKey> keys = nonNull.getKeys();
            if (keys == null || keys.isEmpty()) {
                return true;
            }
            if (ignoreStatSig && keys.size() == 1 && keys.contains(STAT_LORE_SIG_KEY)) {
                return true;
            }
            return false;
        }
        Set<NamespacedKey> keysA = filteredPdcKeys(a.getKeys(), ignoreStatSig);
        Set<NamespacedKey> keysB = filteredPdcKeys(b.getKeys(), ignoreStatSig);
        if (!keysA.equals(keysB)) {
            return false;
        }
        for (NamespacedKey key : keysA) {
            if (!pdcValueEquals(a, b, key)) {
                return false;
            }
        }
        return true;
    }

    private static Set<NamespacedKey> filteredPdcKeys(
            Set<NamespacedKey> raw, boolean ignoreStatSig) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<NamespacedKey> out = new java.util.LinkedHashSet<>(raw);
        if (ignoreStatSig && STAT_LORE_SIG_KEY != null) {
            out.remove(STAT_LORE_SIG_KEY);
        }
        return out;
    }

    private static boolean pdcValueEquals(
            PersistentDataContainer a, PersistentDataContainer b, NamespacedKey key) {
        for (PersistentDataType<?, ?> type : SCALAR_PDC_TYPES) {
            boolean ha = a.has(key, type);
            boolean hb = b.has(key, type);
            if (!ha && !hb) {
                continue;
            }
            if (ha != hb) {
                return false;
            }
            Object va = a.get(key, type);
            Object vb = b.get(key, type);
            if (!type.getComplexType().isInstance(va) || !type.getComplexType().isInstance(vb)) {
                continue;
            }
            return Objects.deepEquals(va, vb);
        }
        for (PersistentDataType<?, ?> listType : LIST_PDC_TYPES) {
            boolean ha = a.has(key, listType);
            boolean hb = b.has(key, listType);
            if (!ha && !hb) {
                continue;
            }
            if (ha != hb) {
                return false;
            }
            Object va = a.get(key, listType);
            Object vb = b.get(key, listType);
            if (va instanceof List<?> la && vb instanceof List<?> lb) {
                return listDeepEquals(la, lb);
            }
        }
        var containerListType = PersistentDataType.LIST.dataContainers();
        boolean hasContainerListA = a.has(key, containerListType);
        boolean hasContainerListB = b.has(key, containerListType);
        if (hasContainerListA || hasContainerListB) {
            if (hasContainerListA != hasContainerListB) {
                return false;
            }
            List<PersistentDataContainer> la = a.get(key, containerListType);
            List<PersistentDataContainer> lb = b.get(key, containerListType);
            if (la == null || lb == null || la.size() != lb.size()) {
                return la == lb;
            }
            for (int i = 0; i < la.size(); i++) {
                if (!nonStatPdcEquals(la.get(i), lb.get(i), false)) {
                    return false;
                }
            }
            return true;
        }
        boolean hasContainerA = a.has(key, PersistentDataType.TAG_CONTAINER);
        boolean hasContainerB = b.has(key, PersistentDataType.TAG_CONTAINER);
        if (hasContainerA || hasContainerB) {
            if (hasContainerA != hasContainerB) {
                return false;
            }
            return nonStatPdcEquals(
                    a.get(key, PersistentDataType.TAG_CONTAINER),
                    b.get(key, PersistentDataType.TAG_CONTAINER),
                    false);
        }
        return false;
    }

    private static boolean listDeepEquals(List<?> la, List<?> lb) {
        if (la.size() != lb.size()) {
            return false;
        }
        for (int i = 0; i < la.size(); i++) {
            if (!Objects.deepEquals(la.get(i), lb.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static ItemStack[] scanContents(Inventory inv) {
        if (inv == null) {
            return null;
        }
        if (inv instanceof PlayerInventory) {
            // Storage slots 0..35 only: never read or pull from equipped armor (36..39) or offhand (40).
            ItemStack[] storage = inv.getStorageContents();
            if (storage != null) {
                return storage;
            }
        }
        return inv.getContents();
    }

    public static int countSimilar(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return 0;
        }
        ItemStack[] contents = scanContents(inv);
        if (contents == null) {
            return 0;
        }
        int total = 0;
        for (ItemStack stack : contents) {
            if (stack != null && matches(stack, template)) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    /**
     * Removes one matching item from {@code inv} and returns a 1-amount clone of the actual
     * pulled {@link ItemStack} (preserving real durability, PDC, and enchantments), or {@code null}.
     */
    public static ItemStack removeOneMatching(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return null;
        }
        ItemStack[] contents = scanContents(inv);
        if (contents == null) {
            return null;
        }
        for (int i = 0; i < contents.length; i++) {
            ItemStack stack = contents[i];
            if (stack == null || stack.getAmount() <= 0 || !matches(stack, template)) {
                continue;
            }
            ItemStack pulled = stack.clone();
            pulled.setAmount(1);
            int left = stack.getAmount() - 1;
            if (left <= 0) {
                inv.setItem(i, null);
            } else {
                stack.setAmount(left);
                inv.setItem(i, stack);
            }
            return pulled;
        }
        return null;
    }

    /** Removes up to {@code amount} matching items. Returns how many were removed. */
    public static int removeSimilar(Inventory inv, ItemStack template, int amount) {
        if (inv == null || template == null || amount <= 0) {
            return 0;
        }
        int remaining = amount;
        ItemStack[] contents = scanContents(inv);
        if (contents == null) {
            return 0;
        }
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack stack = contents[i];
            if (stack == null || !matches(stack, template)) {
                continue;
            }
            int take = Math.min(remaining, stack.getAmount());
            int left = stack.getAmount() - take;
            if (left <= 0) {
                inv.setItem(i, null);
            } else {
                stack.setAmount(left);
                inv.setItem(i, stack);
            }
            remaining -= take;
        }
        return amount - remaining;
    }

    /** Non-destructive check whether one unit of {@code template} fits in {@code inv}. */
    public static boolean canAddOne(Inventory inv, ItemStack template) {
        return freeSpaceFor(inv, template) >= 1;
    }

    public static boolean addOne(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return false;
        }
        ItemStack one = template.clone();
        one.setAmount(1);
        return inv.addItem(one).isEmpty();
    }

    /** How many more of {@code template} fit in the inventory without mutating it. */
    public static int freeSpaceFor(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return 0;
        }
        int max = Math.max(1, template.getMaxStackSize());
        ItemStack[] contents = inv.getStorageContents();
        if (contents == null) {
            contents = inv.getContents();
        }
        if (contents == null) {
            return 0;
        }
        int free = 0;
        for (ItemStack stack : contents) {
            if (stack == null || isAir(stack.getType())) {
                free += max;
            } else if (stack.isSimilar(template)) {
                free += Math.max(0, max - stack.getAmount());
            }
        }
        return free;
    }

    /** Pure capacity calculation helper for unit tests without Bukkit ItemStack initialization. */
    static int freeSpaceUnits(
            int maxStackSize, int[] amounts, boolean[] empty, boolean[] similar) {
        if (amounts == null || empty == null || similar == null) {
            return 0;
        }
        int max = Math.max(1, maxStackSize);
        int n = Math.min(amounts.length, Math.min(empty.length, similar.length));
        int free = 0;
        for (int i = 0; i < n; i++) {
            if (empty[i]) {
                free += max;
            } else if (similar[i]) {
                free += Math.max(0, max - amounts[i]);
            }
        }
        return free;
    }
}
