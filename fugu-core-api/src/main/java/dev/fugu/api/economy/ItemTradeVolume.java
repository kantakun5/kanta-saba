package dev.fugu.api.economy;

/** Summed coin minor for one item id. No player identity. */
public record ItemTradeVolume(String targetId, long amountMinor) {}
