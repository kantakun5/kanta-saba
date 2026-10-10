package dev.fugu.signshop;

import org.bukkit.NamespacedKey;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShopKeys {
    public static NamespacedKey SHOP_ID;

    private ShopKeys() {}

    public static void init(JavaPlugin plugin) {
        SHOP_ID = new NamespacedKey(plugin, "shop_id");
    }
}
