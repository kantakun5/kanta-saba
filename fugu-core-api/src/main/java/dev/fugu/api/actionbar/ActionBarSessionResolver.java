package dev.fugu.api.actionbar;

import java.util.Optional;
import org.bukkit.entity.Player;

/**
 * Bukkit-side bridge from a live {@link Player} to its current {@link SessionRef} (B-272).
 *
 * <p>{@code fugu-core-api} cannot reference the plugin-side connection tracker, so the canonical
 * {@link ActionBarService} implementation registered by FuguCore also implements this interface.
 * {@link ActionBarOutbox} requires it (verified by {@link ActionBarProviderVerifier}) and fails
 * closed when the player has no current connection, when the supplied {@code Player} instance is
 * not the tracked instance for its UUID, or when the service stopped accepting leases.
 * {@link #enableGeneration()} identifies the FuguCore enable cycle that minted sessions/tokens;
 * references from older cycles are rejected.
 */
public interface ActionBarSessionResolver {
    Optional<SessionRef> resolveSession(Player player);

    long enableGeneration();

    /** False once the owning service was invalidated (plugin disable); verification then fails. */
    boolean isAccepting();
}
