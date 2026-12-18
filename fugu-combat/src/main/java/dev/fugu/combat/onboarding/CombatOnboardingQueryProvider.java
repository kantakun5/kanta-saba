package dev.fugu.combat.onboarding;

import dev.fugu.api.combat.CombatOnboardingQuerySpi;
import dev.fugu.combat.CombatModeService;
import dev.fugu.combat.PlayerCombatStore;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Read-only {@link CombatOnboardingQuerySpi} backed by the in-memory combat store (B-239).
 *
 * <p>Callers invoke this on the main thread (onboarding polling / quick-action validation).
 * Every query is a plain in-memory read: no I/O, and crucially no {@code getOrCreate} — an
 * unknown UUID stays unknown and reports {@code false}. Any failure inside a query is caught
 * and reported as {@code false} (fail-closed).
 */
public final class CombatOnboardingQueryProvider implements CombatOnboardingQuerySpi {
    public static final String PROVIDER_ID = "fugu-combat";

    private final PlayerCombatStore store;
    private final Predicate<UUID> inCombatProbe;
    private volatile long generation = 1L;

    /** Production wiring: the recent-combat window lives in {@link CombatModeService}. */
    public CombatOnboardingQueryProvider(PlayerCombatStore store, CombatModeService modeService) {
        this(
                store,
                playerId -> {
                    if (playerId == null || modeService == null) {
                        return false;
                    }
                    Player player = Bukkit.getPlayer(playerId);
                    return player != null && modeService.inCombat(player);
                });
    }

    /** Probe-based wiring (used by tests to drive the recent-combat window directly). */
    public CombatOnboardingQueryProvider(PlayerCombatStore store, Predicate<UUID> inCombatProbe) {
        this.store = store;
        this.inCombatProbe = inCombatProbe;
    }

    /** Drops the generation to {@code 0}; called when the owning plugin disables. */
    public void invalidate() {
        generation = 0L;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public long providerGeneration() {
        return generation;
    }

    @Override
    public boolean hasSelectedClass(UUID playerId) {
        try {
            CombatPlayer data = peek(playerId);
            return data != null && data.job() != null;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    @Override
    public boolean isCombatMode(UUID playerId) {
        try {
            CombatPlayer data = peek(playerId);
            return data != null && data.mode() == CombatMode.COMBAT;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    @Override
    public boolean isInCombat(UUID playerId) {
        try {
            if (playerId == null || inCombatProbe == null) {
                return false;
            }
            return Boolean.TRUE.equals(inCombatProbe.test(playerId));
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** Store read that never creates a row for unknown players. */
    private CombatPlayer peek(UUID playerId) {
        if (playerId == null || store == null) {
            return null;
        }
        return store.get(playerId);
    }
}
