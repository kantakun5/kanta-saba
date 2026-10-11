package dev.fugu.market;

/** One official observation. {@code token} is the digits as published, not a reformatted double. */
public record FxPrint(String token, long rateScaled, long quotedAtMs, String observationDate) {}
