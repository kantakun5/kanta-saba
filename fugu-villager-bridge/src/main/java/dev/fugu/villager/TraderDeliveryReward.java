package dev.fugu.villager;

/** Final delivery reward after applying the player's tier bonus. */
public record TraderDeliveryReward(long coinsMinor, int rep, TraderItem item) {}
