package dev.fugu.tv.purchase;

/**
 * Pure-Java SPI present in BOTH JARs (Paper/Bukkit-free signatures only).
 * The general JAR contains this interface only (no implementation, no
 * META-INF/services registration). The verify JAR registers exactly one
 * implementation ({@code dev.fugu.tv.verify.cmd.TvVerifyExtensionImpl}, Lane B3-Code)
 * via {@code META-INF/services/dev.fugu.tv.purchase.TvVerifyExtension}.
 */
public interface TvVerifyExtension {

    /** Implementation identifier (simple name expected: TvVerifyExtensionImpl). */
    String extensionId();

    /** True only in the verify JAR implementation; general JAR has no implementation at all. */
    boolean isVerifyExtensionPresent();

    /** Current gate phase: "main", "restart-check", or "" when invalid/unknown. */
    String gatePhase();

    /** Fresh gate check for the given phase; implementations must not reuse stale results. */
    boolean gateValidForPhase(String phase);

    /** Fresh VALID && phase=="main" check. */
    boolean gateValidMain();
}
