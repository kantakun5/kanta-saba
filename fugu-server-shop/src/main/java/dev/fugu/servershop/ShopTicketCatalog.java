package dev.fugu.servershop;

import org.bukkit.Material;
import org.bukkit.plugin.java.JavaPlugin;

/** Common gacha ticket listing in `/shop`. Price/cap live on FuguGacha. */
public final class ShopTicketCatalog {
    public static final String CATEGORY_ID = "tickets";

    private final boolean enabled;
    private final String title;
    private final Material icon;

    public ShopTicketCatalog(JavaPlugin plugin) {
        this.enabled = plugin.getConfig().getBoolean("tickets.enabled", true);
        this.title = plugin.getConfig().getString("tickets.title", "ガチャチケット");
        Material parsed = Material.PAPER;
        String raw = plugin.getConfig().getString("tickets.icon", "PAPER");
        if (raw != null && !raw.isBlank()) {
            try {
                parsed = Material.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                parsed = Material.PAPER;
            }
        }
        this.icon = parsed;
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
}
