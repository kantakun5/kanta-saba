package dev.fugu.contracts.blocks;

/**
 * Blast-resistance tiers aligned to Paper 26.2-87 measured blast resistance:
 * FRAGILE (&lt; 1.5), NORMAL (1.5..5.0), STRONG (5.0 &lt; .. 100.0), BLAST_PROOF (&gt;= 100.0).
 */
public enum BlockBlastTier {
    FRAGILE,
    NORMAL,
    STRONG,
    BLAST_PROOF
}
