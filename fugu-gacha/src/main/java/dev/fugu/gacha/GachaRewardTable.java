package dev.fugu.gacha;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Config-driven rarity weights + placeholder rewards (policy odds still deferred). */
public final class GachaRewardTable {
    public record Reward(String rarity, String materialName, String displayName, int amount) {
        ItemStack toItemStack() {
            Material material = resolveMaterial(materialName);
            ItemStack stack = new ItemStack(material, Math.max(1, amount));
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && displayName != null && !displayName.isBlank()) {
                meta.setDisplayName(displayName);
                stack.setItemMeta(meta);
            }
            return stack;
        }
    }

    private final Map<String, Integer> weights;
    private final Map<String, Reward> rewards;
    private final int totalWeight;

    public GachaRewardTable(FileConfiguration config) {
        Map<String, Integer> w = new LinkedHashMap<>();
        ConfigurationSection weightSec = config.getConfigurationSection("rarity-weights");
        if (weightSec != null) {
            for (String key : weightSec.getKeys(false)) {
                w.put(normalize(key), Math.max(0, weightSec.getInt(key)));
            }
        }
        if (w.isEmpty()) {
            w.put("Common", 70);
            w.put("Uncommon", 20);
            w.put("Rare", 8);
            w.put("Epic", 2);
        }
        this.weights = Map.copyOf(w);
        int sum = 0;
        for (int v : weights.values()) {
            sum += v;
        }
        this.totalWeight = Math.max(1, sum);

        Map<String, Reward> r = new LinkedHashMap<>();
        ConfigurationSection rewardSec = config.getConfigurationSection("rewards");
        if (rewardSec != null) {
            for (String key : rewardSec.getKeys(false)) {
                ConfigurationSection row = rewardSec.getConfigurationSection(key);
                if (row == null) {
                    continue;
                }
                String rarity = normalize(key);
                String matName = row.getString("material", "PAPER");
                if (matName == null || matName.isBlank()) {
                    matName = "PAPER";
                }
                String name = row.getString("display-name", "§eガチャ " + rarity);
                int amount = Math.max(1, row.getInt("amount", 1));
                r.put(rarity, new Reward(rarity, matName.toUpperCase(Locale.ROOT), name, amount));
            }
        }
        if (r.isEmpty()) {
            r.put("Common", new Reward("Common", "COAL", "§7ガチャ Common", 1));
            r.put("Uncommon", new Reward("Uncommon", "IRON_NUGGET", "§aガチャ Uncommon", 1));
            r.put("Rare", new Reward("Rare", "IRON_INGOT", "§bガチャ Rare", 1));
            r.put("Epic", new Reward("Epic", "DIAMOND", "§dガチャ Epic", 1));
        }
        this.rewards = Map.copyOf(r);
    }

    public String rollRarity() {
        int roll = ThreadLocalRandom.current().nextInt(totalWeight);
        int cursor = 0;
        for (Map.Entry<String, Integer> e : weights.entrySet()) {
            cursor += e.getValue();
            if (roll < cursor) {
                return e.getKey();
            }
        }
        return weights.keySet().iterator().next();
    }

    public Reward rewardFor(String rarity) {
        Reward found = rewards.get(normalize(rarity));
        if (found != null) {
            return found;
        }
        return rewards.values().iterator().next();
    }

    public List<String> rarities() {
        return List.copyOf(weights.keySet());
    }

    static Material resolveMaterial(String materialName) {
        try {
            Material mat = Material.valueOf(materialName.toUpperCase(Locale.ROOT));
            if (mat.isAir()) {
                return Material.PAPER;
            }
            return mat;
        } catch (IllegalArgumentException | ExceptionInInitializerError | NoClassDefFoundError ex) {
            return Material.PAPER;
        }
    }

    static String normalize(String rarity) {
        if (rarity == null || rarity.isBlank()) {
            return "Common";
        }
        String t = rarity.trim();
        return t.substring(0, 1).toUpperCase(Locale.ROOT) + t.substring(1).toLowerCase(Locale.ROOT);
    }
}
