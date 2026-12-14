package dev.fugu.enchant;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Writes condensed Bridge-effective numbers into item lore (always on — no sneak toggle).
 */
public final class EnchantLoreService {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();
    private static final Set<String> BRIDGE_CATEGORY_HEADERS =
            Set.of(
                    "— 攻撃 —",
                    "— 防御 —",
                    "— 移動 —",
                    "— ツール —",
                    "— 汎用 —",
                    "— 呪い —",
                    "— その他 —");
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final NamespacedKey loreSigKey;
    private final boolean enabled;

    public EnchantLoreService(EnchantBridgeConfig config, JavaPlugin plugin, boolean enabled) {
        this.config = config;
        this.plugin = plugin;
        this.loreSigKey = new NamespacedKey(plugin, "stat_lore_sig");
        this.enabled = enabled;
    }

    public EnchantBridgeConfig config() {
        return config;
    }

    JavaPlugin plugin() {
        return plugin;
    }

    public boolean enabled() {
        return enabled && config.enabled();
    }

    public boolean refresh(ItemStack stack) {
        return refresh(stack, true);
    }

    /**
     * @param detailed ignored — always writes the condensed always-on lore (kept for call-site
     *     compatibility)
     */
    public boolean refresh(ItemStack stack, boolean detailed) {
        if (!enabled() || stack == null || stack.getType().isAir()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        boolean isStorageBook = meta instanceof EnchantmentStorageMeta;
        Map<Enchantment, Integer> enchants = EnchantStatLore.enchantsOf(stack);
        if (enchants.isEmpty()) {
            boolean cleaned = !isStorageBook && UnbreakingDurability.resetToBase(stack, plugin);
            cleaned |= removeIntPdc(stack, InfinityUses.key(plugin));
            cleaned |= removeIntPdc(stack, BindingDeaths.key(plugin));
            meta = stack.getItemMeta();
            if (meta == null) {
                return cleaned;
            }
            boolean hadSig =
                    meta.getPersistentDataContainer().has(loreSigKey, PersistentDataType.STRING);
            List<Component> existingLore = meta.lore();
            if (!hadSig && !hasBridgeLore(existingLore)) {
                return cleaned;
            }
            List<Component> merged = mergeLore(existingLore, List.of(), hadSig);
            meta.lore(merged.isEmpty() ? null : merged);
            meta.removeItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_STORED_ENCHANTS);
            meta.getPersistentDataContainer().remove(loreSigKey);
            stack.setItemMeta(meta);
            return true;
        }
        boolean stateChanged = false;
        int unbreakingSoft = 0;
        String durSig = "";
        String infinitySig = "";
        String bindingSig = "";
        if (!isStorageBook) {
            unbreakingSoft =
                    EnchantHands.soft(
                            EnchantLevels.level(stack, Enchantment.UNBREAKING),
                            config.softCap(Enchantment.UNBREAKING));
            if (unbreakingSoft > 0) {
                stateChanged |= UnbreakingDurability.apply(stack, unbreakingSoft, plugin);
            } else {
                stateChanged |= UnbreakingDurability.resetToBase(stack, plugin);
            }
            meta = stack.getItemMeta();
            if (meta == null) {
                return stateChanged;
            }
            if (config.durabilityLore()) {
                durSig =
                        DurabilityDisplay.read(stack)
                                .map(d -> "|dur:" + d.remaining() + "/" + d.max())
                                .orElse("");
            }
            int infinitySoft =
                    EnchantHands.soft(
                            EnchantLevels.level(stack, Enchantment.INFINITY),
                            config.softCap(Enchantment.INFINITY));
            if (infinitySoft > 0) {
                infinitySig =
                        InfinityDisplay.read(stack, infinitySoft, config.infinityUsesPerSoft(), plugin)
                                .map(s -> "|inf:" + s.remaining() + "/" + s.budget())
                                .orElse("");
            } else {
                stateChanged |= removeIntPdc(stack, InfinityUses.key(plugin));
            }
            int bindingSoft =
                    EnchantHands.soft(
                            EnchantLevels.level(stack, Enchantment.BINDING_CURSE),
                            config.softCap(Enchantment.BINDING_CURSE));
            if (bindingSoft > 0) {
                BindingDeaths.ensureInitialized(stack, bindingSoft, plugin);
                bindingSig = "|bind:" + BindingDeaths.remaining(stack, bindingSoft, plugin);
            } else {
                stateChanged |= removeIntPdc(stack, BindingDeaths.key(plugin));
            }
            meta = stack.getItemMeta();
            if (meta == null) {
                return stateChanged;
            }
        }
        String sig =
                signature(enchants)
                        + "|v13-merge|"
                        + isStorageBook
                        + "|"
                        + unbreakingSoft
                        + durSig
                        + infinitySig
                        + bindingSig;
        List<Component> existingLore = meta.lore();
        String existing =
                meta.getPersistentDataContainer().get(loreSigKey, PersistentDataType.STRING);
        if (sig.equals(existing) && hasBridgeLore(existingLore)) {
            return stateChanged;
        }
        boolean hadLegacySig = existing != null && !existing.isBlank();
        List<Component> built = EnchantStatLore.buildAlwaysOn(stack, config, plugin);
        List<Component> merged = mergeLore(existingLore, built, hadLegacySig);
        meta.lore(merged.isEmpty() ? null : merged);
        meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        if (meta instanceof EnchantmentStorageMeta) {
            meta.addItemFlags(ItemFlag.HIDE_STORED_ENCHANTS);
        }
        meta.getPersistentDataContainer().set(loreSigKey, PersistentDataType.STRING, sig);
        stack.setItemMeta(meta);
        return true;
    }

    /**
     * Display-only refresh (B-243a E-01): updates Bridge lore / {@code HIDE_ENCHANTS} / {@code
     * stat_lore_sig} only. Never calls {@code UnbreakingDurability.apply}/{@code resetToBase},
     * {@code BindingDeaths.ensureInitialized}/{@code remaining}, or any hidden-PDC removal;
     * build and binding reads go through the read-only variants.
     */
    public boolean refreshDisplayOnly(ItemStack stack) {
        if (!enabled() || stack == null || stack.getType().isAir()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        boolean isStorageBook = meta instanceof EnchantmentStorageMeta;
        Map<Enchantment, Integer> enchants = EnchantStatLore.enchantsOf(stack);
        if (enchants.isEmpty()) {
            boolean hadSig =
                    meta.getPersistentDataContainer().has(loreSigKey, PersistentDataType.STRING);
            List<Component> existingLore = meta.lore();
            if (!hadSig && !hasBridgeLore(existingLore)) {
                return false;
            }
            List<Component> merged = mergeLore(existingLore, List.of(), hadSig);
            meta.lore(merged.isEmpty() ? null : merged);
            meta.removeItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_STORED_ENCHANTS);
            meta.getPersistentDataContainer().remove(loreSigKey);
            stack.setItemMeta(meta);
            return true;
        }
        int unbreakingSoft = 0;
        String durSig = "";
        String infinitySig = "";
        String bindingSig = "";
        if (!isStorageBook) {
            unbreakingSoft =
                    EnchantHands.soft(
                            EnchantLevels.level(stack, Enchantment.UNBREAKING),
                            config.softCap(Enchantment.UNBREAKING));
            if (config.durabilityLore()) {
                durSig =
                        DurabilityDisplay.read(stack)
                                .map(d -> "|dur:" + d.remaining() + "/" + d.max())
                                .orElse("");
            }
            int infinitySoft =
                    EnchantHands.soft(
                            EnchantLevels.level(stack, Enchantment.INFINITY),
                            config.softCap(Enchantment.INFINITY));
            if (infinitySoft > 0) {
                infinitySig =
                        InfinityDisplay.read(stack, infinitySoft, config.infinityUsesPerSoft(), plugin)
                                .map(s -> "|inf:" + s.remaining() + "/" + s.budget())
                                .orElse("");
            }
            int bindingSoft =
                    EnchantHands.soft(
                            EnchantLevels.level(stack, Enchantment.BINDING_CURSE),
                            config.softCap(Enchantment.BINDING_CURSE));
            if (bindingSoft > 0) {
                bindingSig =
                        "|bind:" + BindingDeaths.remainingReadOnly(stack, bindingSoft, plugin);
            }
        }
        String sig =
                signature(enchants)
                        + "|v13-merge|"
                        + isStorageBook
                        + "|"
                        + unbreakingSoft
                        + durSig
                        + infinitySig
                        + bindingSig;
        List<Component> existingLore = meta.lore();
        String existing =
                meta.getPersistentDataContainer().get(loreSigKey, PersistentDataType.STRING);
        if (sig.equals(existing) && hasBridgeLore(existingLore)) {
            return false;
        }
        boolean hadLegacySig = existing != null && !existing.isBlank();
        List<Component> built = EnchantStatLore.buildAlwaysOnReadOnly(stack, config, plugin);
        List<Component> merged = mergeLore(existingLore, built, hadLegacySig);
        meta.lore(merged.isEmpty() ? null : merged);
        meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        if (meta instanceof EnchantmentStorageMeta) {
            meta.addItemFlags(ItemFlag.HIDE_STORED_ENCHANTS);
        }
        meta.getPersistentDataContainer().set(loreSigKey, PersistentDataType.STRING, sig);
        stack.setItemMeta(meta);
        return true;
    }

    /**
     * Pure read: true when the stack carries Bridge-managed display state ({@code stat_lore_sig}
     * or a Bridge/legacy lore line). Never mutates the stack.
     */
    public boolean hasManagedBridgeDisplay(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        String sig = meta.getPersistentDataContainer().get(loreSigKey, PersistentDataType.STRING);
        if (sig != null && !sig.isBlank()) {
            return true;
        }
        List<Component> lore = meta.lore();
        if (lore == null) {
            return false;
        }
        for (Component line : lore) {
            if (line == null) {
                continue;
            }
            if (EnchantBridgeContract.isBridgeLoreInsertion(line.insertion())) {
                return true;
            }
            String plain = PLAIN.serialize(line);
            if (EnchantBridgeContract.isLegacyBridgeHeader(plain)
                    || EnchantBridgeContract.isLegacyBridgeFooter(plain)) {
                return true;
            }
        }
        return false;
    }

    static boolean hasBridgeLore(List<Component> lore) {
        if (lore == null || lore.isEmpty()) {
            return false;
        }
        for (Component line : lore) {
            if (line != null && EnchantBridgeContract.isBridgeLoreInsertion(line.insertion())) {
                return true;
            }
        }
        return false;
    }

    static List<Component> mergeLore(
            List<Component> existingLore, List<Component> bridgeLines, boolean hadLegacySig) {
        List<Component> foreign = stripBridgeLore(existingLore, hadLegacySig);
        if (bridgeLines == null || bridgeLines.isEmpty()) {
            return List.copyOf(foreign);
        }
        int insertAt = foreign.size();
        for (int i = 0; i < foreign.size(); i++) {
            Component line = foreign.get(i);
            if (line != null && EnchantBridgeContract.isAffixLoreInsertion(line.insertion())) {
                insertAt = i;
                break;
            }
        }
        List<Component> merged = new ArrayList<>(foreign.size() + bridgeLines.size());
        merged.addAll(foreign.subList(0, insertAt));
        for (Component bridgeLine : bridgeLines) {
            if (bridgeLine != null) {
                merged.add(bridgeLine);
            }
        }
        merged.addAll(foreign.subList(insertAt, foreign.size()));
        return List.copyOf(merged);
    }

    private static List<Component> stripBridgeLore(
            List<Component> existingLore, boolean hadLegacySig) {
        if (existingLore == null || existingLore.isEmpty()) {
            return List.of();
        }
        boolean hasMarkedBridge = hasBridgeLore(existingLore);
        List<Component> foreign = new ArrayList<>(existingLore.size());
        if (hasMarkedBridge) {
            for (Component line : existingLore) {
                if (line != null && !EnchantBridgeContract.isBridgeLoreInsertion(line.insertion())) {
                    foreign.add(line);
                }
            }
            return foreign;
        }
        if (!hadLegacySig) {
            for (Component line : existingLore) {
                if (line != null) {
                    foreign.add(line);
                }
            }
            return foreign;
        }
        int size = existingLore.size();
        for (int i = 0; i < size; i++) {
            Component line = existingLore.get(i);
            if (line == null) {
                continue;
            }
            if (!hasForeignInsertion(line) && EnchantBridgeContract.isLegacyBridgeHeader(plain(line))) {
                int footerIdx = findLegacyFooter(existingLore, i);
                if (footerIdx >= i) {
                    i = footerIdx;
                    continue;
                }
                while (i + 1 < size) {
                    Component next = existingLore.get(i + 1);
                    if (next == null || hasForeignInsertion(next) || !isLegacyBridgeBodyLine(plain(next))) {
                        break;
                    }
                    i++;
                }
                continue;
            }
            foreign.add(line);
        }
        return foreign;
    }

    private static int findLegacyFooter(List<Component> lore, int start) {
        for (int j = start; j < lore.size(); j++) {
            Component candidate = lore.get(j);
            if (candidate == null) {
                continue;
            }
            if (hasForeignInsertion(candidate)) {
                return -1;
            }
            if (EnchantBridgeContract.isLegacyBridgeFooter(plain(candidate))) {
                return j;
            }
        }
        return -1;
    }

    private static boolean hasForeignInsertion(Component line) {
        String ins = line.insertion();
        return ins != null && !ins.isBlank();
    }

    private static boolean isLegacyBridgeBodyLine(String plain) {
        if (plain == null || plain.isBlank()) {
            return false;
        }
        String trimmed = plain.trim();
        if (trimmed.startsWith("耐久 ")
                || BRIDGE_CATEGORY_HEADERS.contains(trimmed)
                || "* 高Lvは計算側で頭打ち".equals(trimmed)
                || EnchantBridgeContract.isLegacyBridgeFooter(trimmed)) {
            return true;
        }
        return containsLvNumber(trimmed);
    }

    private static boolean containsLvNumber(String text) {
        int idx = text.indexOf("Lv");
        while (idx >= 0 && idx + 2 < text.length()) {
            if (Character.isDigit(text.charAt(idx + 2))) {
                return true;
            }
            idx = text.indexOf("Lv", idx + 2);
        }
        return false;
    }

    private static String plain(Component component) {
        return component == null ? "" : PLAIN.serialize(component);
    }

    private static boolean removeIntPdc(ItemStack stack, NamespacedKey key) {
        if (stack == null || key == null || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null
                || !meta.getPersistentDataContainer().has(key, PersistentDataType.INTEGER)) {
            return false;
        }
        meta.getPersistentDataContainer().remove(key);
        stack.setItemMeta(meta);
        return true;
    }

    private static String signature(Map<Enchantment, Integer> enchants) {
        return enchants.entrySet().stream()
                .sorted((a, b) -> a.getKey().getKey().compareTo(b.getKey().getKey()))
                .map(e -> e.getKey().getKey().getKey() + ":" + e.getValue())
                .collect(Collectors.joining(";"));
    }
}
