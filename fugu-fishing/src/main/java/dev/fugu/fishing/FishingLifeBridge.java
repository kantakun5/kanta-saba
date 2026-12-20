package dev.fugu.fishing;

import dev.fugu.api.skill.LifeSkillService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Bridge from FuguFishing custom catches and sell bonuses to the optional FuguLife
 * {@link LifeSkillService} SPI (B-245b Slice 4).
 *
 * <p>Every lookup fails closed: when FuguLife is absent, disabled, or throws, sell bonus is
 * {@code 0} bps and catch recording is a no-op. Recording never blocks the caller thread; the
 * activity is handed to the configured asynchronous runner.
 */
public class FishingLifeBridge {
    public static final String SOURCE_ID = "fugu_fishing";

    private final Supplier<LifeSkillService> serviceSupplier;
    private final Consumer<Runnable> asyncRunner;
    private final Logger logger;

    public FishingLifeBridge(JavaPlugin plugin) {
        this(
                () -> resolveRegisteredService(),
                task -> runAsync(plugin, task),
                Objects.requireNonNull(plugin, "plugin").getLogger());
    }

    FishingLifeBridge(
            Supplier<LifeSkillService> serviceSupplier,
            Consumer<Runnable> asyncRunner,
            Logger logger) {
        this.serviceSupplier = serviceSupplier;
        this.asyncRunner = asyncRunner != null ? asyncRunner : Runnable::run;
        this.logger = logger != null ? logger : Logger.getLogger(FishingLifeBridge.class.getName());
    }

    private static LifeSkillService resolveRegisteredService() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            var registration = Bukkit.getServicesManager().getRegistration(LifeSkillService.class);
            if (registration == null) {
                return null;
            }
            return registration.getProvider();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static void runAsync(JavaPlugin plugin, Runnable task) {
        Logger log = plugin != null ? plugin.getLogger() : Logger.getLogger(FishingLifeBridge.class.getName());
        try {
            if (plugin == null || plugin.getServer() == null) {
                return;
            }
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task);
        } catch (RuntimeException | LinkageError ex) {
            log.log(Level.FINE, "Failed to schedule FuguLife activity recording", ex);
        }
    }

    public boolean isConnected() {
        try {
            return resolve() != null;
        } catch (RuntimeException | LinkageError ex) {
            logFine("Failed to resolve FuguLife LifeSkillService", ex);
            return false;
        }
    }

    public int sellBonusBps(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        try {
            LifeSkillService service = resolve();
            if (service == null) {
                return 0;
            }
            int level = service.getJobLevel(playerId, LifeSkillService.LifeJobKey.ANGLER);
            if (level <= 0) {
                return 0;
            }
            return FishingSellBonus.sellBonusBps(level);
        } catch (RuntimeException | LinkageError ex) {
            logFine("Failed to read ANGLER level for sell bonus", ex);
            return 0;
        }
    }

    public static String actionKeyFor(FishRarity rarity) {
        if (rarity == null) {
            throw new IllegalArgumentException("rarity must not be null");
        }
        return switch (rarity) {
            case COMMON -> "fish_species_common";
            case UNCOMMON -> "fish_species_uncommon";
            case RARE -> "fish_species_rare";
            case EPIC -> "fish_species_epic";
            case LEGENDARY -> "fish_species_legendary";
        };
    }

    public void recordCustomCatch(
            UUID playerId, UUID castId, String speciesId, FishRarity rarity, Instant completedAt) {
        if (playerId == null || castId == null || speciesId == null || rarity == null || completedAt == null) {
            return;
        }
        final LifeSkillService.LifeActivityEvent event;
        try {
            Set<LifeSkillService.RewardBranch> branches =
                    EnumSet.of(
                            LifeSkillService.RewardBranch.COIN_PAYOUT,
                            LifeSkillService.RewardBranch.JOB_XP,
                            LifeSkillService.RewardBranch.QUEST_PROGRESS);
            event =
                    new LifeSkillService.LifeActivityEvent(
                            SOURCE_ID,
                            "fish:" + playerId + ":" + castId,
                            new LifeSkillService.CanonicalParentId(
                                    "fishing", "cast", List.of(castId.toString())),
                            branches,
                            playerId,
                            LifeSkillService.LifeJobKey.ANGLER,
                            actionKeyFor(rarity),
                            1,
                            completedAt,
                            1,
                            evidenceDigest(playerId, speciesId, rarity, castId));
        } catch (RuntimeException | LinkageError ex) {
            logFine("Failed to build FuguLife fishing activity event", ex);
            return;
        }
        try {
            asyncRunner.accept(
                    () -> {
                        try {
                            LifeSkillService service = resolve();
                            if (service == null) {
                                return;
                            }
                            LifeSkillService.ActivityRecordResult result = service.recordActivity(event);
                            if (result == null
                                    || (result.status() != LifeSkillService.ActivityRecordStatus.ACCEPTED
                                            && result.status() != LifeSkillService.ActivityRecordStatus.DUPLICATE
                                            && result.status()
                                                    != LifeSkillService.ActivityRecordStatus.DUPLICATE_CROSS_SOURCE)) {
                                logger.log(
                                        Level.FINE,
                                        "FuguLife fishing activity not accepted: status="
                                                + (result == null ? "null" : result.status())
                                                + ", reason="
                                                + (result == null ? "null" : result.reasonCode()));
                            }
                        } catch (RuntimeException | LinkageError ex) {
                            logFine("Failed to record FuguLife fishing activity", ex);
                        }
                    });
        } catch (RuntimeException | LinkageError ex) {
            logFine("Failed to dispatch FuguLife fishing activity recording", ex);
        }
    }

    static String evidenceDigest(UUID playerId, String speciesId, FishRarity rarity, UUID castId) {
        String material = "fishing:catch:v1:" + playerId + ":" + speciesId + ":" + rarity.name() + ":" + castId;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private LifeSkillService resolve() {
        if (serviceSupplier == null) {
            return null;
        }
        try {
            return serviceSupplier.get();
        } catch (RuntimeException | LinkageError ex) {
            logFine("Failed to resolve FuguLife LifeSkillService", ex);
            return null;
        }
    }

    private void logFine(String message, Throwable ex) {
        try {
            logger.log(Level.FINE, message, ex);
        } catch (RuntimeException | LinkageError ignored) {
            // Logging must never break fishing gameplay.
        }
    }
}
