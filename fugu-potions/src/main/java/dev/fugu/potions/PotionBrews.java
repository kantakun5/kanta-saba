package dev.fugu.potions;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import io.papermc.paper.potion.PotionMix;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionBrewer;
import org.bukkit.potion.PotionType;

/** Awkward potion + one ingredient. Mixes are removed on disable. */
final class PotionBrews {
    private final JavaPlugin plugin;
    private final PotionCatalog catalog;
    private final PotionItems items;
    private final List<NamespacedKey> keys = new ArrayList<>();

    PotionBrews(JavaPlugin plugin, PotionCatalog catalog, PotionItems items) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.items = items;
    }

    void register() {
        PotionBrewer brewer = Bukkit.getPotionBrewer();
        Set<String> used = new HashSet<>();
        for (PotionOffers.Offer offer : catalog.offers()) {
            if (!offer.enabled()) {
                continue;
            }
            String ingredientKey = offer.ingredient();
            if (ingredientKey == null || ingredientKey.isEmpty()) {
                continue;
            }
            if (!used.add(ingredientKey)) {
                plugin.getLogger().warning(
                        "duplicate brew ingredient " + ingredientKey + " kind=" + offer.kindId() + " skipped");
                continue;
            }
            Material material;
            try {
                material = Material.valueOf(ingredientKey.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning(
                        "brew ingredient unknown kind=" + offer.kindId() + " raw=" + ingredientKey);
                continue;
            }
            if (!material.isItem() || material.isAir()) {
                plugin.getLogger().warning(
                        "brew ingredient not an item kind=" + offer.kindId() + " raw=" + ingredientKey);
                continue;
            }
            PotionKind kind = PotionKind.byId(offer.kindId());
            if (kind == null) {
                continue;
            }
            NamespacedKey key = new NamespacedKey(plugin, "brew_" + kind.id());
            ItemStack result = items.create(kind, 1);
            RecipeChoice input = PotionMix.createPredicateChoice(this::awkwardInput);
            try {
                brewer.removePotionMix(key);
            } catch (RuntimeException ignored) {
                // First boot has nothing to remove.
            }
            try {
                brewer.addPotionMix(new PotionMix(key, result, input, new RecipeChoice.MaterialChoice(material)));
                keys.add(key);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("brew mix failed kind=" + kind.id() + " " + ex.getMessage());
            }
        }
        // B-251 王殺し霊薬は醸造台では作らない（禁断の錬金炉専用）。
        // 精錬残滓を含む BrewEvent は中央ソウルバインドガードにキャンセルされ競合するため、
        // PredicateChoice の混合登録は行わない。
    }

    void clear() {
        PotionBrewer brewer = Bukkit.getPotionBrewer();
        for (NamespacedKey key : keys) {
            try {
                brewer.removePotionMix(key);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("brew mix remove failed " + key + " " + ex.getMessage());
            }
        }
        keys.clear();
    }

    int registered() {
        return keys.size();
    }

    private boolean awkwardInput(ItemStack stack) {
        if (stack == null || stack.getType() != Material.POTION) {
            return false;
        }
        if (!(stack.getItemMeta() instanceof PotionMeta meta)) {
            return false;
        }
        if (!meta.hasBasePotionType() || meta.getBasePotionType() != PotionType.AWKWARD) {
            return false;
        }
        return items.kindOf(stack) == null;
    }
}
