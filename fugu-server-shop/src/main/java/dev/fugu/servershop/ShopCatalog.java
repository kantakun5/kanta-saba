package dev.fugu.servershop;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

/** Config-backed category list for the server shop GUI. */
public final class ShopCatalog {
    public record Category(String id, String title, Material icon, List<Material> items) {}

    private final List<Category> categories;

    public ShopCatalog(JavaPlugin plugin) {
        List<Category> loaded = new ArrayList<>();
        ConfigurationSection root = plugin.getConfig().getConfigurationSection("categories");
        if (root != null) {
            for (String id : root.getKeys(false)) {
                ConfigurationSection sec = root.getConfigurationSection(id);
                if (sec == null) {
                    continue;
                }
                String title = sec.getString("title", id);
                Material icon = material(sec.getString("icon"), Material.CHEST);
                List<Material> items = new ArrayList<>();
                for (String raw : sec.getStringList("items")) {
                    Material m = material(raw, null);
                    if (m != null && m.isItem() && !m.isAir()) {
                        items.add(m);
                    }
                }
                if (!items.isEmpty()) {
                    loaded.add(new Category(id, title, icon, List.copyOf(items)));
                }
            }
        }
        this.categories = List.copyOf(loaded);
    }

    public List<Category> categories() {
        return categories;
    }

    public Category byId(String id) {
        if (id == null) {
            return null;
        }
        for (Category c : categories) {
            if (c.id().equals(id)) {
                return c;
            }
        }
        return null;
    }

    private static Material material(String raw, Material fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Material.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
