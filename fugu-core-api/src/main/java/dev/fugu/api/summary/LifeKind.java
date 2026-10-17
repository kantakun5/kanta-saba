package dev.fugu.api.summary;

/** One kind of player event that can appear in an absence summary. */
public enum LifeKind {
    /** Received one or more gacha tickets. */
    TICKET,
    /** Gacha result at rare or above. Common is not included. */
    GACHA_RARE,
    /** Advancement that announces in chat. Recipe advancements are not included. */
    ACHIEVEMENT,
    /** Won an auction. */
    AUCTION_WON,
    /** Crafted an item whose affix rarity is epic or legendary. */
    CRAFT_EPIC
}
