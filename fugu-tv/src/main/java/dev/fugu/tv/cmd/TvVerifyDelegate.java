package dev.fugu.tv.cmd;

/**
 * Verify-command delegation seam. The general JAR contains no implementation:
 * {@link TvCommand} rejects every {@code /tv verify ...} immediately (no charge,
 * no DB write) when no delegate is bound. The verify JAR binds
 * {@code dev.fugu.tv.verify.cmd.TvVerifyCommandHandler} (constant-pool isolated).
 */
@FunctionalInterface
public interface TvVerifyDelegate {
    /** Handles the arguments after {@code /tv verify}. */
    boolean handle(TvCommand.TvSender sender, String[] args);
}
