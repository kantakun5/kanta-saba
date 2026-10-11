package dev.fugu.crafting;

enum Rarity {
    COMMON,
    UNCOMMON,
    RARE,
    EPIC,
    LEGENDARY;

    String id() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    static Rarity byId(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (Rarity rarity : values()) {
            if (rarity.id().equalsIgnoreCase(id) || rarity.name().equalsIgnoreCase(id)) {
                return rarity;
            }
        }
        return null;
    }
}
