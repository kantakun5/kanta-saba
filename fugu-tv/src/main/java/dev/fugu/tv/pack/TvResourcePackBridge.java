package dev.fugu.tv.pack;

import dev.fugu.api.pack.UnifiedResourcePackService;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.Bukkit;

/**
 * Resource-pack delegation bridge (design section 6.2, B-219). Fugu TV never
 * starts its own HTTP host; every operation delegates to the unified pack
 * service from {@code fugu-core-api} when present and fails closed otherwise.
 * No external plugin implementation type is referenced.
 */
public final class TvResourcePackBridge {

    private final Supplier<UnifiedResourcePackService> serviceSupplier;

    public TvResourcePackBridge(Supplier<UnifiedResourcePackService> serviceSupplier) {
        this.serviceSupplier = serviceSupplier;
    }

    /** Production lookup through the Bukkit services manager (core-api SPI only). */
    public static TvResourcePackBridge fromBukkit() {
        return new TvResourcePackBridge(() -> {
            try {
                var registration = Bukkit.getServicesManager().getRegistration(UnifiedResourcePackService.class);
                return registration == null ? null : registration.getProvider();
            } catch (Throwable e) {
                return null;
            }
        });
    }

    private UnifiedResourcePackService service() {
        try {
            return serviceSupplier == null ? null : serviceSupplier.get();
        } catch (Throwable e) {
            return null;
        }
    }

    public boolean isActive() {
        var s = service();
        return s != null && s.isActive();
    }

    /** @return false when the unified service is absent (fail-closed, Wave 2A default). */
    public boolean delegateSendToPlayer(UUID playerId) {
        var s = service();
        return s != null && playerId != null && s.sendToPlayer(playerId);
    }

    public String downloadUrlOrEmpty() {
        var s = service();
        if (s == null || s.downloadUrl() == null) {
            return "";
        }
        return s.downloadUrl();
    }

    public String sha1OrEmpty() {
        var s = service();
        return s == null || s.sha1Hex() == null ? "" : s.sha1Hex();
    }

    public int boundPortOrMinusOne() {
        var s = service();
        return s == null ? -1 : s.boundPort();
    }
}
