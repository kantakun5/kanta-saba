package dev.fugu.contracts.blocks;

/**
 * Hardness tiers aligned to Paper 26.2-87 measured hardness:
 * SOFT (&lt; 1.0), NORMAL (1.0..2.5), HARD (2.5 &lt; .. 20.0), REINFORCED (&gt;= 20.0).
 */
public enum BlockHardnessTier {
    SOFT,
    NORMAL,
    HARD,
    REINFORCED
}
