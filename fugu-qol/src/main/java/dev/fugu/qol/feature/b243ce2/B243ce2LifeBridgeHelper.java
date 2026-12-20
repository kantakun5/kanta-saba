package dev.fugu.qol.feature.b243ce2;

import dev.fugu.api.skill.LifeSkillService;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicesManager;

/**
 * Package-private live bridge to {@code LifeSkillService} (Profile S class-load isolation).
 *
 * <p>This is the only B-243c-e2 class that references {@code dev.fugu.api.skill.LifeSkillService}.
 * Callers must invoke it inside {@code try/catch (LinkageError | RuntimeException)} so a JVM
 * without FuguCore degrades to "no explorer boxes granted" instead of failing class loading at
 * the {@code FuguQolPlugin} call site. An unregistered service resolves to {@code -1}.
 */
final class B243ce2LifeBridgeHelper {

    private B243ce2LifeBridgeHelper() {}

    /** Live explorer level for one player, or {@code -1} when no provider is registered. */
    static int liveExplorerLevel(UUID playerId) {
        if (playerId == null) {
            return -1;
        }
        LifeSkillService service;
        try {
            ServicesManager manager = Bukkit.getServicesManager();
            service = manager == null ? null : manager.load(LifeSkillService.class);
        } catch (RuntimeException ex) {
            return -1;
        }
        return resolveLevel(service, playerId);
    }

    /** Pure core: level from an already-resolved service ({@code -1} when absent). */
    static int resolveLevel(LifeSkillService service, UUID playerId) {
        if (service == null || playerId == null) {
            return -1;
        }
        return service.getJobLevel(playerId, LifeSkillService.LifeJobKey.EXPLORER);
    }
}
