package dev.fugu.servershop;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

/** Config-backed backpack listings. Prices are provisional majors, sell = sell-bps of buy. */
public final class ShopBagCatalog {
    public static final String CATEGORY_ID = "bags";

    public record Listing(String rarity, long buyMinor, long sellMinor) {}

    private static final Map<String, Long> DEFAULT_BUY_MAJOR = new LinkedHashMap<>();

    static {
        DEFAULT_BUY_MAJOR.put("COMMON", 25_000L);
        DEFAULT_BUY_MAJOR.put("UNCOMMON", 80_000L);
        DEFAULT_BUY_MAJOR.put("RARE", 250_000L);
        DEFAULT_BUY_MAJOR.put("EPIC", 800_000L);
        DEFAULT_BUY_MAJOR.put("LEGENDARY", 2_500_000L);
    }

    private final boolean enabled;
    private final String title;
    private final Material icon;
    private final List<Listing> listings;
    private final Map<String, Listing> byRarity;

    public ShopBagCatalog(JavaPlugin plugin) {
        int scale = Math.max(0, plugin.getConfig().getInt("currency-scale", 2));
        int sellBps = Math.max(0, plugin.getConfig().getInt("sell-bps", 8_000));
        ConfigurationSection root = plugin.getConfig().getConfigurationSection("bags");
        boolean on = root == null || root.getBoolean("enabled", true);
        this.title = root == null ? "バックパック" : root.getString("title", "バックパック");
        this.icon = material(root == null ? null : root.getString("icon"), Material.BUNDLE);
        Map<String, Long> majors = new LinkedHashMap<>(DEFAULT_BUY_MAJOR);
        if (root != null) {
            ConfigurationSection prices = root.getConfigurationSection("prices");
            if (prices != null) {
                for (String key : prices.getKeys(false)) {
                    String rarity = key.trim().toUpperCase(Locale.ROOT);
                    long major = prices.getLong(key, -1L);
                    if (major > 0L) {
                        majors.put(rarity, major);
                    }
                }
            }
        }
        List<Listing> loaded = new ArrayList<>();
        Map<String, Listing> index = new LinkedHashMap<>();
        if (on) {
            for (Map.Entry<String, Long> e : majors.entrySet()) {
                long buyMinor = majorToMinor(e.getValue(), scale);
                long sellMinor = ShopSpread.listedSellMinor(buyMinor, sellBps);
                if (buyMinor < 1L || sellMinor < 1L) {
                    continue;
                }
                Listing listing = new Listing(e.getKey(), buyMinor, sellMinor);
                loaded.add(listing);
                index.put(e.getKey(), listing);
            }
        }
        this.enabled = on && !loaded.isEmpty();
        this.listings = List.copyOf(loaded);
        this.byRarity = Map.copyOf(index);
    }

    public boolean enabled() {
        return enabled;
    }

    public String title() {
        return title;
    }

    public Material icon() {
        return icon;
    }

    public List<Listing> listings() {
        return listings;
    }

    public Listing listing(String rarity) {
        if (rarity == null) {
            return null;
        }
        return byRarity.get(rarity.trim().toUpperCase(Locale.ROOT));
    }

    public boolean matches(String rarity, long buyMinor, long sellMinor) {
        Listing now = listing(rarity);
        return now != null && now.buyMinor() == buyMinor && now.sellMinor() == sellMinor;
    }

    static long majorToMinor(long major, int scale) {
        long v = major;
        for (int i = 0; i < scale; i++) {
            v = Math.multiplyExact(v, 10L);
        }
        return v;
    }

    private static Material material(String raw, Material fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Material.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
