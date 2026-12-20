package dev.fugu.minion;

import dev.fugu.api.companion.CompanionSessionService;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.life.LifeActivityAcceptanceQuery;
import dev.fugu.api.life.LifeStoreGenerationQuery;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.state.CoreLocalState;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/** Fresh ServicesManager lookups for Core/Life APIs (registrations may appear after enable). */
final class CoreServiceAccess {

    private final Plugin plugin;

    CoreServiceAccess(Plugin plugin) {
        this.plugin = plugin;
    }

    @SuppressWarnings("unchecked")
    private <T> T load(Class<T> type) {
        try {
            return Bukkit.getServicesManager().load(type);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    CurrencyService currency() {
        return load(CurrencyService.class);
    }

    OperationService operations() {
        return load(OperationService.class);
    }

    EntitlementService entitlements() {
        return load(EntitlementService.class);
    }

    LifeSkillService life() {
        LifeSkillService service = load(LifeSkillService.class);
        return service != null ? service : LifeSkillService.NOOP;
    }

    LifeActivityAcceptanceQuery acceptanceQuery() {
        LifeActivityAcceptanceQuery query = load(LifeActivityAcceptanceQuery.class);
        return query != null ? query : LifeActivityAcceptanceQuery.NOOP;
    }

    LifeStoreGenerationQuery lifeGeneration() {
        LifeStoreGenerationQuery query = load(LifeStoreGenerationQuery.class);
        return query != null ? query : LifeStoreGenerationQuery.NOOP;
    }

    CompanionSessionService companions() {
        return load(CompanionSessionService.class);
    }

    /** Adopted control context only while Core is ACTIVE (same gate as the autosell ledger). */
    ControlContext controlContext() {
        try {
            ControlPlaneService plane = load(ControlPlaneService.class);
            if (plane == null) {
                return null;
            }
            ControlPlaneService.StatusResult status = plane.status();
            if (status == null || status.localState() != CoreLocalState.ACTIVE || status.adoptedContext().isEmpty()) {
                return null;
            }
            return status.adoptedContext().get();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    Plugin plugin() {
        return plugin;
    }
}
