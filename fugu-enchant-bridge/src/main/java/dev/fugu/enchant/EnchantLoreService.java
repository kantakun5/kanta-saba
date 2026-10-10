package dev.fugu.enchant;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Writes condensed Bridge-effective numbers into item lore (always on — no sneak toggle).
 */
public final class EnchantLoreService {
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
        Map<Enchantment, Integer> enchants = EnchantStatLore.enchantsOf(stack);
        if (enchants.isEmpty()) {
            if (!meta.getPersistentDataContainer().has(loreSigKey, PersistentDataType.STRING)) {
                return false;
            }
            meta.lore(null);
            meta.removeItemFlags(ItemFlag.HIDE_ENCHANTS);
            meta.getPersistentDataContainer().remove(loreSigKey);
            stack.setItemMeta(meta);
            return true;
        }
        int unbreakingSoft =
                EnchantHands.soft(
                        EnchantLevels.level(stack, Enchantment.UNBREAKING),
                        config.softCap(Enchantment.UNBREAKING));
        if (unbreakingSoft > 0) {
            UnbreakingDurability.apply(stack, unbreakingSoft, plugin);
            meta = stack.getItemMeta();
            if (meta == null) {
                return false;
            }
        }
        String durSig = "";
        if (config.durabilityLore()) {
            durSig =
                    DurabilityDisplay.read(stack)
                            .map(d -> "|dur:" + d.remaining() + "/" + d.max())
                            .orElse("");
        }
        String infinitySig = "";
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
        String bindingSig = "";
        int bindingSoft =
                EnchantHands.soft(
                        EnchantLevels.level(stack, Enchantment.BINDING_CURSE),
                        config.softCap(Enchantment.BINDING_CURSE));
        if (bindingSoft > 0) {
            BindingDeaths.ensureInitialized(stack, bindingSoft, plugin);
            bindingSig = "|bind:" + BindingDeaths.remaining(stack, bindingSoft, plugin);
        }
        String sig =
                signature(enchants)
                        + "|v11-bind|"
                        + unbreakingSoft
                        + durSig
                        + infinitySig
                        + bindingSig;
        String existing =
                meta.getPersistentDataContainer().get(loreSigKey, PersistentDataType.STRING);
        if (sig.equals(existing)) {
            return false;
        }
        List<Component> built = EnchantStatLore.buildAlwaysOn(stack, config, plugin);
        meta.lore(built);
        meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        meta.getPersistentDataContainer().set(loreSigKey, PersistentDataType.STRING, sig);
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
