package dev.fugu.villager;

import java.util.List;

/** A named fixed trader loaded from traders.yml. */
public record TraderDefinition(
        String id,
        String name,
        String genre,
        String profession,
        String type,
        String model,
        double priceMultiplier,
        boolean buybackAll,
        boolean includeFuguPotions,
        List<TraderItem> items,
        List<TraderBuyback> buyback,
        List<TraderDelivery> deliveries) {

    public TraderDefinition(
            String id,
            String name,
            String genre,
            String profession,
            String type,
            String model,
            double priceMultiplier,
            boolean buybackAll,
            List<TraderItem> items,
            List<TraderBuyback> buyback,
            List<TraderDelivery> deliveries) {
        this(
                id,
                name,
                genre,
                profession,
                type,
                model,
                priceMultiplier,
                buybackAll,
                false,
                items,
                buyback,
                deliveries);
    }

    public TraderDefinition {
        items = List.copyOf(items);
        buyback = List.copyOf(buyback);
        deliveries = List.copyOf(deliveries);
    }

    public String displayName() {
        return genre + " " + name;
    }

    public boolean hasBags() {
        for (TraderItem item : items) {
            if (item.isBag()) {
                return true;
            }
        }
        return false;
    }

    public TraderItem findItem(org.bukkit.inventory.ItemStack result) {
        for (TraderItem item : items) {
            if (item.matches(result)) {
                return item;
            }
        }
        return null;
    }

    public TraderBuyback findBuyback(org.bukkit.Material material) {
        for (TraderBuyback entry : buyback) {
            if (entry.material() == material) {
                return entry;
            }
        }
        return null;
    }
}
