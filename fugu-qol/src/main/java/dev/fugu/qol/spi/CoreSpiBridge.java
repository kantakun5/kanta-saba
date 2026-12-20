package dev.fugu.qol.spi;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.DeployedPluginInventory;
import dev.fugu.api.qol.DurabilitySnapshot;
import dev.fugu.api.qol.EnchantDurabilityQuerySpi;
import dev.fugu.api.qol.InteractInputClaimService;
import dev.fugu.api.qol.MeleeDerivedReach;
import dev.fugu.api.qol.MendingMetricsSnapshot;
import dev.fugu.api.qol.HandKind;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.QolKnownProtectedPlugins;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import dev.fugu.qol.feature.concrete.ConcreteMixerPorts;
import dev.fugu.qol.feature.creeper.CreeperPorts;
import dev.fugu.qol.feature.dragon.DragonCorePort;
import dev.fugu.qol.feature.light.LightQolPorts;
import dev.fugu.qol.feature.loader.FuelChunkLoaderService;
import dev.fugu.qol.feature.loader.LoaderProtectionPort;
import java.net.URI;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;

/**
 * {@code fugu-qol} consumer bridge over the {@code FuguCore}-hosted QoL SPI contracts
 * (B-243a sections 1.6 and 3.1). This is the <b>only</b> class besides {@link CoreDragonPort}
 * and {@link QolOwnProtectionSpi} that references {@code dev.fugu.api.qol.*}; it is created
 * lazily by {@link QolSpiInstaller} exclusively when {@code FuguCore} is enabled, so Profile S
 * never loads it.
 *
 * <p>Every SPI answer passes the 6-layer verification of section 1.6 before a provider is
 * trusted: (1) deployed-JAR inventory x plugin manager x registration three-way collation
 * ({@link DeployedPluginInventory} with the Bukkit {@code YamlConfiguration#loadFromString}
 * wrapper parser and the 3-route {@code --add-plugin} extraction), (2) same-owner / enabled /
 * same-classloader / CodeSource-URI trust with exactly one registration per
 * (contract, plugin), (3) initial sync plus {@code spiDirectoryVersion} generation tracking
 * through service/plugin events, (4) {@code isReady() && loadGeneration() > 0} (explicitly
 * disabled providers are normal non-owners), (5) target cell + 6-face support chunks already
 * loaded (never forced), and (6) the 8 unintegrated plugins fail closed to {@code UNKNOWN}
 * whenever deployed or loaded - except healthy loaded WorldEdit/WorldGuard (B-243c-1 Q4-3),
 * which are integrated via the reflective {@link WorldGuardProbe} cell query.
 * Aggregation is deterministic (sorted owner order, first decisive non-clean verdict wins).
 */
public final class CoreSpiBridge implements Listener {

    // ---- seams (production defaults talk to Bukkit; tests inject fakes) ----

    @FunctionalInterface
    public interface PluginLookup {
        Plugin find(String pluginName);
    }

    public interface RegistrationSource {
        List<RegisteredServiceProvider<?>> registrations(Class<?> contract);

        /** Registers the provider; returns {@code true} only when the registration actually landed. */
        default boolean register(Class<?> contract, Object provider, Plugin owner) {
            return false;
        }

        default void unregister(Class<?> contract, Object provider) {}
    }

    @FunctionalInterface
    public interface TrustChecker {
        boolean isTrusted(RegisteredServiceProvider<?> registration, Plugin ownerPlugin);
    }

    @FunctionalInterface
    public interface ChunkProbe {
        boolean isChunkLoaded(UUID worldId, int chunkX, int chunkZ);
    }

    @FunctionalInterface
    public interface EntityCellLookup {
        int[] entityCell(UUID worldId, UUID entityId);
    }

    public static final String STATUS_REGISTERED_READY = "REGISTERED_READY";
    public static final String STATUS_REGISTERED_EXPLICIT_DISABLED = "REGISTERED_EXPLICIT_DISABLED";
    public static final String STATUS_NOT_INSTALLED = "NOT_INSTALLED";

    private static final String PLUGIN_NAME_OWN = "FuguQoL";

    private static final Logger LOGGER = Logger.getLogger(CoreSpiBridge.class.getName());
    private static final int[][] FACES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    private static final Map<String, String> DISPLAY_NAMES =
            Map.ofEntries(
                    Map.entry("fuguenchantbridge", "FuguEnchantBridge"),
                    Map.entry("fugupotions", "FuguPotions"),
                    Map.entry("fugusignshop", "FuguSignShop"),
                    Map.entry("fugumarket", "FuguMarket"),
                    Map.entry("fugugacha", "FuguGacha"),
                    Map.entry("fugucombat", "FuguCombat"),
                    Map.entry("fuguraid", "FuguRaid"),
                    Map.entry("fugufishing", "FuguFishing"),
                    Map.entry("fugujukebox", "FuguJukebox"),
                    Map.entry("fugulounge", "FuguLounge"),
                    Map.entry("fugucooking", "FuguCooking"),
                    Map.entry("fugurpg", "FuguRpg"),
                    Map.entry("fuguqol", "FuguQoL"),
                    Map.entry("fugucore", "FuguCore"),
                    Map.entry("fugublocks", "FuguBlocks"),
                    Map.entry("fugulife", "FuguLife"),
                    Map.entry("fugutv", "FuguTv"),
                    Map.entry("fuguhousing", "FuguHousing"),
                    Map.entry("fugufoundation", "FuguFoundation"),
                    Map.entry("worldguard", "WorldGuard"),
                    Map.entry("worldedit", "WorldEdit"),
                    Map.entry("fastasyncworldedit", "FastAsyncWorldEdit"));

    /** Canonical display name for a normalized plugin name (fallback: re-capitalized). */
    public static String displayName(String normalizedName) {
        String norm = QolKnownProtectedPlugins.normalize(normalizedName);
        String display = DISPLAY_NAMES.get(norm);
        if (display != null) {
            return display;
        }
        if (norm.startsWith("fugu") && norm.length() > 4) {
            String rest = norm.substring(4);
            return "Fugu" + rest.substring(0, 1).toUpperCase(Locale.ROOT) + rest.substring(1);
        }
        return norm;
    }

    private enum ResolutionKind {
        READY,
        EXPLICIT_DISABLED,
        NOT_INSTALLED,
        UNKNOWN
    }

    private record Resolution(ResolutionKind kind, Object provider, String status, String reason) {
        static Resolution ready(Object provider) {
            return new Resolution(ResolutionKind.READY, provider, STATUS_REGISTERED_READY, "");
        }

        static Resolution explicitDisabled(Object provider) {
            return new Resolution(
                    ResolutionKind.EXPLICIT_DISABLED, provider, STATUS_REGISTERED_EXPLICIT_DISABLED, "explicitly disabled");
        }

        static Resolution notInstalled() {
            return new Resolution(ResolutionKind.NOT_INSTALLED, null, STATUS_NOT_INSTALLED, "not installed");
        }

        static Resolution unknown(String status, String reason) {
            return new Resolution(ResolutionKind.UNKNOWN, null, status, reason);
        }

        /** UNKNOWN carrying the resolved provider so diag matrices keep provider/generation evidence. */
        static Resolution unknown(String status, String reason, Object provider) {
            return new Resolution(
                    ResolutionKind.UNKNOWN, provider, status, reason == null ? "" : reason);
        }
    }

    private final PluginLookup pluginLookup;
    private final RegistrationSource registrationSource;
    private final TrustChecker trustChecker;
    private final ChunkProbe chunkProbe;
    private final EntityCellLookup entityCellLookup;
    private final Supplier<DeployedPluginInventory> inventorySupplier;
    private final QolOwnProtectionSpi ownSpi;
    private final DragonCorePort dragonPort;
    private final WorldGuardProbe worldGuardProbe;
    private final AtomicLong spiDirectoryVersion = new AtomicLong(0L);
    private final AtomicBoolean eventsRegistered = new AtomicBoolean(false);
    private volatile DeployedPluginInventory currentInventory;
    private volatile boolean ownRegistered;

    public CoreSpiBridge(
            PluginLookup pluginLookup,
            RegistrationSource registrationSource,
            TrustChecker trustChecker,
            ChunkProbe chunkProbe,
            EntityCellLookup entityCellLookup,
            Supplier<DeployedPluginInventory> inventorySupplier,
            QolOwnProtectionSpi ownSpi,
            Supplier<DragonCorePort> dragonPortSupplier) {
        this(
                pluginLookup,
                registrationSource,
                trustChecker,
                chunkProbe,
                entityCellLookup,
                inventorySupplier,
                ownSpi,
                dragonPortSupplier,
                WorldGuardProbe.reflective());
    }

    /** Testable variant: {@code worldGuardProbe} replaces the reflective WorldGuard query. */
    public CoreSpiBridge(
            PluginLookup pluginLookup,
            RegistrationSource registrationSource,
            TrustChecker trustChecker,
            ChunkProbe chunkProbe,
            EntityCellLookup entityCellLookup,
            Supplier<DeployedPluginInventory> inventorySupplier,
            QolOwnProtectionSpi ownSpi,
            Supplier<DragonCorePort> dragonPortSupplier,
            WorldGuardProbe worldGuardProbe) {
        this.pluginLookup = pluginLookup != null ? pluginLookup : name -> null;
        this.registrationSource = registrationSource != null ? registrationSource : new BukkitRegistrationSource();
        this.trustChecker = trustChecker != null ? trustChecker : CoreSpiBridge::defaultTrustCheck;
        this.chunkProbe = chunkProbe != null ? chunkProbe : QolOwnProtectionSpi::defaultChunkLoaded;
        this.entityCellLookup =
                entityCellLookup != null ? entityCellLookup : QolOwnProtectionSpi::defaultEntityCell;
        this.inventorySupplier = inventorySupplier;
        this.ownSpi = ownSpi != null ? ownSpi : new QolOwnProtectionSpi(() -> List.of());
        DragonCorePort dragon = null;
        if (dragonPortSupplier != null) {
            try {
                dragon = dragonPortSupplier.get();
            } catch (Throwable ignored) {
                dragon = null;
            }
        }
        this.dragonPort = dragon != null ? dragon : DragonCorePort.failClosed();
        this.worldGuardProbe =
                worldGuardProbe != null ? worldGuardProbe : WorldGuardProbe.reflective();
    }

    /** Production bridge: Bukkit-backed seams plus the own {@link QolOwnProtectionSpi}. */
    public static CoreSpiBridge createDefault(Supplier<List<FuelChunkLoaderService.LoaderRow>> loaderRows) {
        return new CoreSpiBridge(
                name -> {
                    try {
                        var manager = Bukkit.getPluginManager();
                        return manager == null ? null : manager.getPlugin(name);
                    } catch (Throwable ex) {
                        return null;
                    }
                },
                new BukkitRegistrationSource(),
                CoreSpiBridge::defaultTrustCheck,
                QolOwnProtectionSpi::defaultChunkLoaded,
                QolOwnProtectionSpi::defaultEntityCell,
                null,
                new QolOwnProtectionSpi(loaderRows),
                CoreDragonPort::new);
    }

    /** Bukkit {@code ServicesManager} source used in production. */
    static final class BukkitRegistrationSource implements RegistrationSource {
        @Override
        public List<RegisteredServiceProvider<?>> registrations(Class<?> contract) {
            try {
                ServicesManager manager = Bukkit.getServicesManager();
                if (manager == null || contract == null) {
                    return List.of();
                }
                java.util.Collection<?> raw = manager.getRegistrations((Class) contract);
                List<RegisteredServiceProvider<?>> out = new ArrayList<>();
                if (raw != null) {
                    for (Object entry : raw) {
                        if (entry instanceof RegisteredServiceProvider<?> reg) {
                            out.add(reg);
                        }
                    }
                }
                return List.copyOf(out);
            } catch (Throwable ex) {
                return List.of();
            }
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public boolean register(Class<?> contract, Object provider, Plugin owner) {
            try {
                ServicesManager manager = Bukkit.getServicesManager();
                if (manager == null || contract == null || provider == null || owner == null) {
                    return false;
                }
                manager.register((Class) contract, provider, owner, ServicePriority.Normal);
                return true;
            } catch (Throwable ignored) {
                // Registration failure surfaces as REGISTERED_MISSING/UNKNOWN at resolution time.
                return false;
            }
        }

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public void unregister(Class<?> contract, Object provider) {
            try {
                ServicesManager manager = Bukkit.getServicesManager();
                if (manager != null && contract != null && provider != null) {
                    manager.unregister((Class) contract, provider);
                }
            } catch (Throwable ignored) {
                // Best-effort: shutdown proceeds regardless.
            }
        }
    }

    /**
     * Layer-2 trust check: registration plugin is the owner instance, the owner is enabled,
     * provider and owner share a classloader, and both CodeSource URIs (normalized) match.
     */
    public static boolean defaultTrustCheck(RegisteredServiceProvider<?> registration, Plugin ownerPlugin) {
        try {
            if (registration == null || ownerPlugin == null || registration.getPlugin() != ownerPlugin) {
                return false;
            }
            if (!ownerPlugin.isEnabled()) {
                return false;
            }
            Object provider = registration.getProvider();
            if (provider == null) {
                return false;
            }
            if (provider.getClass().getClassLoader() != ownerPlugin.getClass().getClassLoader()) {
                return false;
            }
            URI providerUri = codeSourceUri(provider.getClass());
            URI ownerUri = codeSourceUri(ownerPlugin.getClass());
            return providerUri != null && providerUri.equals(ownerUri);
        } catch (Throwable ex) {
            return false;
        }
    }

    private static URI codeSourceUri(Class<?> type) {
        try {
            ProtectionDomain domain = type.getProtectionDomain();
            CodeSource source = domain == null ? null : domain.getCodeSource();
            if (source == null || source.getLocation() == null) {
                return null;
            }
            return source.getLocation().toURI().normalize();
        } catch (Throwable ex) {
            return null;
        }
    }

    // ---- layer 1: inventory scan (3-route extraction + YamlConfiguration wrapper) ----

    /**
     * 3-route {@code --add-plugin} extraction (section 1.6 layer 1), delegated to the single
     * canonical implementation in {@link DeployedPluginInventory#extractAddPluginArgs()} so the
     * Profile S scanner and this bridge can never diverge (@argfile / attached {@code -P} /
     * unrecognized {@code --add-plugin*} all fail closed to unknown there).
     */
    public static DeployedPluginInventory.AddPluginArgs resolveAddPluginArgs() {
        return DeployedPluginInventory.extractAddPluginArgs();
    }

    /**
     * The one Bukkit {@code YamlConfiguration#loadFromString} descriptor parser instance.
     * Held {@code static final} so every scan reuses the same parser identity — a fresh lambda
     * per call would miss the {@link DeployedPluginInventory} descriptor cache every time.
     */
    private static final Function<String, Optional<DeployedPluginInventory.PluginDescriptorMeta>>
            YAML_DESCRIPTOR_PARSER = CoreSpiBridge::parseYamlDescriptor;

    /** Bukkit {@code YamlConfiguration#loadFromString} descriptor parser injected into the scan. */
    public static Function<String, Optional<DeployedPluginInventory.PluginDescriptorMeta>> yamlDescriptorParser() {
        return YAML_DESCRIPTOR_PARSER;
    }

    private static Optional<DeployedPluginInventory.PluginDescriptorMeta> parseYamlDescriptor(String text) {
        try {
            if (text == null || text.isBlank()) {
                return Optional.empty();
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(text);
            Object nameValue = yaml.get("name");
            if (!(nameValue instanceof String name) || name.isBlank()) {
                return Optional.empty();
            }
            Object providesValue = yaml.get("provides");
            List<String> provides = new ArrayList<>();
            if (providesValue != null) {
                if (!(providesValue instanceof List<?> list)) {
                    return Optional.empty();
                }
                for (Object item : list) {
                    if (!(item instanceof String provided) || provided.isBlank()) {
                        return Optional.empty();
                    }
                    provides.add(provided);
                }
            }
            return Optional.of(new DeployedPluginInventory.PluginDescriptorMeta(name, provides));
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    /** Full inventory rescan (plugins folder + extracted {@code --add-plugin} paths). */
    public DeployedPluginInventory scanInventory() {
        Path pluginsDir = null;
        try {
            if (Bukkit.getServer() != null && Bukkit.getServer().getPluginsFolder() != null) {
                pluginsDir = Bukkit.getServer().getPluginsFolder().toPath();
            }
        } catch (Throwable ignored) {
            pluginsDir = null;
        }
        DeployedPluginInventory.AddPluginArgs args = resolveAddPluginArgs();
        return DeployedPluginInventory.scan(pluginsDir, args.paths(), args.known(), yamlDescriptorParser());
    }

    /**
     * Real Core DB path (section 4.4): the live {@code FuguCore} plugin data folder
     * ({@code fugu-core.db}, as opened by {@code FuguCorePlugin}) when the plugin object is
     * present, otherwise the standard {@code plugins/FuguCore/fugu-core.db} fallback.
     */
    public static Path resolveCoreDbPath(Plugin ownerPlugin, Path fallback) {
        try {
            if (ownerPlugin != null && ownerPlugin.getServer() != null) {
                Plugin core = ownerPlugin.getServer().getPluginManager().getPlugin("FuguCore");
                if (core != null && core.getDataFolder() != null) {
                    return core.getDataFolder().toPath().toAbsolutePath().normalize().resolve("fugu-core.db");
                }
            }
        } catch (Throwable ignored) {
            // Fall through to the standard path below.
        }
        return fallback;
    }

    // ---- layer 3: initial sync + generation tracking ----

    /** Full resync: refresh the inventory snapshot and bump the directory generation. */
    public void sync() {
        DeployedPluginInventory inventory = null;
        try {
            inventory = inventorySupplier != null ? inventorySupplier.get() : scanInventory();
        } catch (Throwable ex) {
            LOGGER.log(Level.WARNING, "FuguQoL SPI inventory scan failed (fail-closed UNKNOWN)", ex);
            inventory = null;
        }
        currentInventory = inventory;
        spiDirectoryVersion.incrementAndGet();
        if (inventory != null) {
            for (String norm : QolKnownProtectedPlugins.KNOWN_PROTECTED_PLUGINS) {
                if (inventory.isDeployed(norm) && findPluginByAnyName(norm) == null) {
                    LOGGER.warning(
                            "deployed_but_not_loaded plugin="
                                    + displayName(norm)
                                    + " jar="
                                    + inventory.jarPathFor(norm).map(Path::toString).orElse("unknown"));
                }
            }
            if (isUnintegratedPresent(inventory)) {
                LOGGER.warning("unintegrated plugin deployed or loaded: all QoL SPI queries fail closed to UNKNOWN");
            }
        }
    }

    private void touchServiceDirectory() {
        spiDirectoryVersion.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServiceRegister(ServiceRegisterEvent event) {
        touchServiceDirectory();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServiceUnregister(ServiceUnregisterEvent event) {
        touchServiceDirectory();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        sync();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        sync();
    }

    /** Registers this bridge as an event listener exactly once (provider plugins may re-enable). */
    public boolean registerEventListenerOnce(Plugin ownerPlugin) {
        if (ownerPlugin == null || !eventsRegistered.compareAndSet(false, true)) {
            return false;
        }
        try {
            ownerPlugin.getServer().getPluginManager().registerEvents(this, ownerPlugin);
            return true;
        } catch (Throwable ex) {
            eventsRegistered.set(false);
            return false;
        }
    }

    public long spiDirectoryVersion() {
        return spiDirectoryVersion.get();
    }

    public DeployedPluginInventory currentInventory() {
        return currentInventory;
    }

    /** Layer 6 predicate: any unintegrated plugin deployed (inventory) or loaded (manager). */
    public boolean isUnintegratedPresent() {
        DeployedPluginInventory inventory = currentInventory;
        return inventory != null && isUnintegratedPresent(inventory);
    }

    private boolean isUnintegratedPresent(DeployedPluginInventory inventory) {
        for (String norm : QolKnownProtectedPlugins.UNINTEGRATED_FAIL_CLOSED_PLUGINS) {
            boolean present =
                    inventory.isDeployed(norm) || findPluginByAnyName(norm) != null;
            if (!present) {
                continue;
            }
            // B-243c-1 Q4-3: WorldEdit/WorldGuard are integrated only when loaded, enabled,
            // and (for WorldGuard) the reflective platform probe is healthy. Deployed-only,
            // disabled, or probe-unhealthy instances stay fail-closed UNKNOWN (this keeps the
            // plain StubPlugin("WorldGuard") case UNKNOWN_UNINTEGRATED_PRESENT).
            if ("worldedit".equals(norm) && isWorldEditIntegrated()) {
                continue;
            }
            if ("worldguard".equals(norm) && isWorldGuardIntegrated()) {
                continue;
            }
            return true;
        }
        return false;
    }

    private boolean isWorldEditIntegrated() {
        Plugin we = findPluginByAnyName("worldedit");
        return we != null && isPluginEnabledQuietly(we);
    }

    private boolean isWorldGuardIntegrated() {
        Plugin wg = findPluginByAnyName("worldguard");
        if (wg == null || !isPluginEnabledQuietly(wg)) {
            return false;
        }
        try {
            return worldGuardProbe != null && worldGuardProbe.isHealthy(wg);
        } catch (Throwable ex) {
            return false;
        }
    }

    private boolean isWorldGuardPresent(DeployedPluginInventory inventory) {
        if (findPluginByAnyName("worldguard") != null) {
            return true;
        }
        return inventory != null && inventory.isDeployed("worldguard");
    }

    private static boolean isPluginEnabledQuietly(Plugin plugin) {
        try {
            return plugin != null && plugin.isEnabled();
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Tries both the display name ({@code "WorldGuard"}) and the normalized name. */
    private Plugin findPluginByAnyName(String normalizedName) {
        String display = displayName(normalizedName);
        Plugin found = findPluginQuietly(display);
        if (found == null && !display.equals(normalizedName)) {
            found = findPluginQuietly(normalizedName);
        }
        return found;
    }

    private Plugin findPluginQuietly(String displayName) {
        try {
            return pluginLookup.find(displayName);
        } catch (Throwable ex) {
            return null;
        }
    }

    // ---- owner resolution (layers 1, 2, 4, 6; layer 3 re-reads live registrations) ----

    private Map<String, Resolution> resolveAll(Class<?> contract, Set<String> ownersNormalized) {
        Map<String, Resolution> out = new LinkedHashMap<>();
        DeployedPluginInventory inventory = currentInventory;
        boolean unintegrated = inventory != null && isUnintegratedPresent(inventory);
        List<RegisteredServiceProvider<?>> registrations = null;
        if (!unintegrated && inventory != null && !inventory.hasUnreadableJars()) {
            try {
                List<RegisteredServiceProvider<?>> raw = registrationSource.registrations(contract);
                registrations = raw == null ? List.of() : raw;
            } catch (Throwable ex) {
                registrations = null;
            }
        }
        for (String ownerNorm : ownersNormalized) {
            out.put(ownerNorm, resolveOwner(contract, ownerNorm, inventory, registrations, unintegrated));
        }
        return out;
    }

    private Resolution resolveOwner(
            Class<?> contract,
            String ownerNorm,
            DeployedPluginInventory inventory,
            List<RegisteredServiceProvider<?>> registrations,
            boolean unintegrated) {
        String display = displayName(ownerNorm);
        if (unintegrated) {
            return Resolution.unknown("UNKNOWN_UNINTEGRATED_PRESENT", "unintegrated plugin deployed or loaded");
        }
        if (inventory == null) {
            return Resolution.unknown("UNKNOWN_INVENTORY_UNAVAILABLE", "deployed inventory unavailable");
        }
        if (inventory.hasUnreadableJars()) {
            return Resolution.unknown("UNKNOWN_UNREADABLE_JARS", "unreadable deployed JARs present");
        }
        Plugin owner = findPluginQuietly(display);
        if (owner == null) {
            if (inventory.isDeployed(ownerNorm)) {
                return Resolution.unknown("DEPLOYED_NOT_LOADED", "deployed but not loaded: " + display);
            }
            if (!inventory.addPluginArgsKnown()) {
                return Resolution.unknown("UNKNOWN_ARGS_UNKNOWN", "add-plugin args unknown for: " + display);
            }
            return Resolution.notInstalled();
        }
        if (registrations == null) {
            return Resolution.unknown("UNKNOWN_REGISTRATIONS_UNAVAILABLE", "service registrations unavailable");
        }
        List<RegisteredServiceProvider<?>> matched = new ArrayList<>();
        for (RegisteredServiceProvider<?> registration : registrations) {
            if (registration == null) {
                continue;
            }
            String providerPlugin = providerPluginName(registration.getProvider());
            String effective = providerPlugin == null || providerPlugin.isBlank()
                    ? (registration.getPlugin() == null ? "" : registration.getPlugin().getName())
                    : providerPlugin;
            if (QolKnownProtectedPlugins.normalize(effective).equals(ownerNorm)) {
                matched.add(registration);
            }
        }
        if (matched.isEmpty()) {
            return Resolution.unknown("REGISTERED_MISSING", "no SPI registration for: " + display);
        }
        if (matched.size() > 1) {
            return Resolution.unknown("REGISTERED_DUPLICATE", "duplicate SPI registrations for: " + display);
        }
        RegisteredServiceProvider<?> registration = matched.get(0);
        Object provider = registration.getProvider();
        if (provider == null) {
            return Resolution.unknown("REGISTERED_MISSING", "null SPI provider for: " + display);
        }
        boolean trusted;
        try {
            trusted = trustChecker.isTrusted(registration, owner);
        } catch (Throwable ex) {
            trusted = false;
        }
        if (!trusted) {
            return Resolution.unknown(
                    "REGISTERED_UNTRUSTED", "SPI provider failed trust check for: " + display, provider);
        }
        if (providerIsExplicitlyDisabled(provider)) {
            return Resolution.explicitDisabled(provider);
        }
        if (!providerIsReady(provider) || providerLoadGeneration(provider) <= 0L) {
            return Resolution.unknown(
                    "REGISTERED_NOT_READY", "SPI provider not ready for: " + display, provider);
        }
        return Resolution.ready(provider);
    }

    // ---- provider metadata helpers (null/exception tolerant) ----

    private static String providerPluginName(Object provider) {
        try {
            if (provider instanceof ProtectedBlockQuerySpi spi) {
                return spi.pluginName();
            }
            if (provider instanceof PlayerActionGuardSpi spi) {
                return spi.pluginName();
            }
            if (provider instanceof EnchantDurabilityQuerySpi spi) {
                return spi.pluginName();
            }
        } catch (Throwable ignored) {
            return null;
        }
        return null;
    }

    private static String providerIdOf(Object provider) {
        try {
            if (provider instanceof ProtectedBlockQuerySpi spi) {
                return spi.providerId();
            }
            if (provider instanceof PlayerActionGuardSpi spi) {
                return spi.providerId();
            }
            if (provider instanceof EnchantDurabilityQuerySpi spi) {
                return spi.providerId();
            }
        } catch (Throwable ignored) {
            return null;
        }
        return null;
    }

    private static long providerRegistrationGeneration(Object provider) {
        try {
            if (provider instanceof ProtectedBlockQuerySpi spi) {
                return spi.registrationGeneration();
            }
            if (provider instanceof PlayerActionGuardSpi spi) {
                return spi.registrationGeneration();
            }
            if (provider instanceof EnchantDurabilityQuerySpi spi) {
                return spi.registrationGeneration();
            }
        } catch (Throwable ignored) {
            return 0L;
        }
        return 0L;
    }

    private static long providerLoadGeneration(Object provider) {
        try {
            if (provider instanceof ProtectedBlockQuerySpi spi) {
                return spi.loadGeneration();
            }
            if (provider instanceof PlayerActionGuardSpi spi) {
                return spi.loadGeneration();
            }
            if (provider instanceof EnchantDurabilityQuerySpi spi) {
                return spi.loadGeneration();
            }
        } catch (Throwable ignored) {
            return 0L;
        }
        return 0L;
    }

    private static boolean providerIsReady(Object provider) {
        try {
            if (provider instanceof ProtectedBlockQuerySpi spi) {
                return spi.isReady();
            }
            if (provider instanceof PlayerActionGuardSpi spi) {
                return spi.isReady();
            }
            if (provider instanceof EnchantDurabilityQuerySpi spi) {
                return spi.isReady();
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    private static boolean providerIsExplicitlyDisabled(Object provider) {
        try {
            if (provider instanceof ProtectedBlockQuerySpi spi) {
                return spi.isExplicitlyDisabled();
            }
            if (provider instanceof PlayerActionGuardSpi spi) {
                return spi.isExplicitlyDisabled();
            }
            if (provider instanceof EnchantDurabilityQuerySpi spi) {
                return spi.isExplicitlyDisabled();
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    // ---- layer 5: pre-loaded chunk proof (never forces a load) ----

    private boolean allChunksLoadedForBlock(UUID worldId, int x, int y, int z) {
        if (worldId == null) {
            return false;
        }
        Set<Long> seen = new LinkedHashSet<>();
        if (!chunkLoadedOnce(worldId, x, z, seen)) {
            return false;
        }
        for (int[] face : FACES) {
            if (!chunkLoadedOnce(worldId, x + face[0], z + face[2], seen)) {
                return false;
            }
        }
        return true;
    }

    private boolean chunkLoadedOnce(UUID worldId, int blockX, int blockZ, Set<Long> seen) {
        int cx = blockX >> 4;
        int cz = blockZ >> 4;
        long key = ((long) cx << 32) | (cz & 0xffffffffL);
        if (!seen.add(key)) {
            return true;
        }
        try {
            return chunkProbe.isChunkLoaded(worldId, cx, cz);
        } catch (Throwable ex) {
            return false;
        }
    }

    // ---- contract 1: ProtectedBlockQuerySpi aggregation ----

    public BlockOwnershipQueryResult queryBlock(UUID worldId, int x, int y, int z) {
        if (worldId == null) {
            return BlockOwnershipQueryResult.unknown("world id required");
        }
        if (!allChunksLoadedForBlock(worldId, x, y, z)) {
            return BlockOwnershipQueryResult.unknown("chunk not loaded");
        }
        Map<String, Resolution> resolutions =
                resolveAll(ProtectedBlockQuerySpi.class, QolKnownProtectedPlugins.PROTECTED_BLOCK_OWNERS);
        for (Resolution resolution : resolutions.values()) {
            switch (resolution.kind()) {
                case READY -> {
                    BlockOwnershipQueryResult result;
                    try {
                        result = ((ProtectedBlockQuerySpi) resolution.provider()).queryBlock(worldId, x, y, z);
                    } catch (Throwable ex) {
                        return BlockOwnershipQueryResult.unknown("provider query failed");
                    }
                    if (result == null || result.kind() == null) {
                        return BlockOwnershipQueryResult.unknown("provider returned null");
                    }
                    if (result.kind() == OwnershipKind.OWNED || result.kind() == OwnershipKind.UNKNOWN) {
                        return result;
                    }
                }
                case UNKNOWN -> {
                    return BlockOwnershipQueryResult.unknown(resolution.reason());
                }
                default -> {
                    // EXPLICIT_DISABLED / NOT_INSTALLED: proven non-owner, does not block.
                }
            }
        }
        return queryWorldGuardCell(
                worldId, x, y, z, "no protected-block owner claims the cell");
    }

    /**
     * Post-loop WorldGuard cell query (B-243c-1 Q4-3): runs only after every Fugu SPI
     * provider proved the cell unowned. A deployed/loaded WorldGuard answers
     * {@code OWNED("WorldGuard", regionId)} / {@code UNKNOWN(reason)} / proven-unowned;
     * absent WorldGuard leaves the Fugu verdict untouched.
     */
    private BlockOwnershipQueryResult queryWorldGuardCell(
            UUID worldId, int x, int y, int z, String unownedReason) {
        Plugin wg = findPluginByAnyName("worldguard");
        if (!isWorldGuardPresent(currentInventory)) {
            return BlockOwnershipQueryResult.provenUnowned(unownedReason);
        }
        if (wg == null) {
            return BlockOwnershipQueryResult.unknown(
                    "unintegrated plugin deployed or loaded: WorldGuard");
        }
        WorldGuardProbe.CellResult cell;
        try {
            cell = worldGuardProbe == null ? null : worldGuardProbe.queryCell(wg, worldId, x, y, z);
        } catch (Throwable ex) {
            return BlockOwnershipQueryResult.unknown("worldguard query failed");
        }
        if (cell == null || cell.kind() == null) {
            return BlockOwnershipQueryResult.unknown("worldguard query failed");
        }
        return switch (cell.kind()) {
            case OWNED -> BlockOwnershipQueryResult.owned("WorldGuard", cell.regionId());
            case UNKNOWN -> BlockOwnershipQueryResult.unknown(
                    cell.reason().isBlank() ? "worldguard query unknown" : cell.reason());
            case UNOWNED -> BlockOwnershipQueryResult.provenUnowned(unownedReason);
        };
    }

    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        if (worldId == null || entityId == null) {
            return BlockOwnershipQueryResult.unknown("world/entity id required");
        }
        int[] cell;
        try {
            cell = entityCellLookup.entityCell(worldId, entityId);
        } catch (Throwable ex) {
            return BlockOwnershipQueryResult.unknown("entity resolution failed");
        }
        if (cell == null || cell.length < 3) {
            return BlockOwnershipQueryResult.unknown("entity not loaded");
        }
        if (!allChunksLoadedForBlock(worldId, cell[0], cell[1], cell[2])) {
            return BlockOwnershipQueryResult.unknown("chunk not loaded");
        }
        Map<String, Resolution> resolutions =
                resolveAll(ProtectedBlockQuerySpi.class, QolKnownProtectedPlugins.PROTECTED_BLOCK_OWNERS);
        for (Resolution resolution : resolutions.values()) {
            switch (resolution.kind()) {
                case READY -> {
                    BlockOwnershipQueryResult result;
                    try {
                        result = ((ProtectedBlockQuerySpi) resolution.provider()).queryEntity(worldId, entityId);
                    } catch (Throwable ex) {
                        return BlockOwnershipQueryResult.unknown("provider query failed");
                    }
                    if (result == null || result.kind() == null) {
                        return BlockOwnershipQueryResult.unknown("provider returned null");
                    }
                    if (result.kind() == OwnershipKind.OWNED || result.kind() == OwnershipKind.UNKNOWN) {
                        return result;
                    }
                }
                case UNKNOWN -> {
                    return BlockOwnershipQueryResult.unknown(resolution.reason());
                }
                default -> {
                    // skip proven non-owners
                }
            }
        }
        return queryWorldGuardCell(
                worldId, cell[0], cell[1], cell[2], "no protected-block owner claims the entity");
    }

    // ---- contract 2: PlayerActionGuardSpi aggregation ----

    public ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId) {
        if (playerId == null || actionKind == null) {
            return ActionGuardDecision.UNKNOWN;
        }
        Map<String, Resolution> resolutions =
                resolveAll(PlayerActionGuardSpi.class, QolKnownProtectedPlugins.PLAYER_ACTION_GUARD_OWNERS);
        for (Resolution resolution : resolutions.values()) {
            switch (resolution.kind()) {
                case READY -> {
                    ActionGuardDecision decision;
                    try {
                        decision = ((PlayerActionGuardSpi) resolution.provider())
                                .evaluateAction(playerId, actionKind, worldId);
                    } catch (Throwable ex) {
                        return ActionGuardDecision.UNKNOWN;
                    }
                    if (decision == null) {
                        return ActionGuardDecision.UNKNOWN;
                    }
                    if (decision == ActionGuardDecision.DENIED || decision == ActionGuardDecision.UNKNOWN) {
                        return decision;
                    }
                }
                case UNKNOWN -> {
                    return ActionGuardDecision.UNKNOWN;
                }
                default -> {
                    // skip proven non-owners
                }
            }
        }
        return ActionGuardDecision.ALLOWED;
    }

    public RespawnRightDecision evaluateRespawnRight(UUID playerId, RespawnContext context) {
        if (playerId == null || context == null) {
            return RespawnRightDecision.UNKNOWN;
        }
        Map<String, Resolution> resolutions =
                resolveAll(PlayerActionGuardSpi.class, QolKnownProtectedPlugins.PLAYER_ACTION_GUARD_OWNERS);
        for (Resolution resolution : resolutions.values()) {
            switch (resolution.kind()) {
                case READY -> {
                    RespawnRightDecision decision;
                    try {
                        decision = ((PlayerActionGuardSpi) resolution.provider())
                                .evaluateRespawnRight(playerId, context);
                    } catch (Throwable ex) {
                        return RespawnRightDecision.UNKNOWN;
                    }
                    if (decision == null) {
                        return RespawnRightDecision.UNKNOWN;
                    }
                    if (decision == RespawnRightDecision.WILL_OVERRIDE || decision == RespawnRightDecision.UNKNOWN) {
                        return decision;
                    }
                }
                case UNKNOWN -> {
                    return RespawnRightDecision.UNKNOWN;
                }
                default -> {
                    // skip proven non-owners
                }
            }
        }
        return RespawnRightDecision.NOT_OVERRIDDEN;
    }

    /**
     * Respawn-right query for callers that only know the player (Light respawn port): builds a
     * best-effort {@link RespawnContext} with the death world/coords from the live player and
     * the respawn world set to the default spawn world (the would-be vanilla destination Q-17
     * gates on), then delegates to {@link #evaluateRespawnRight(UUID, RespawnContext)}.
     */
    public RespawnRightDecision evaluateRespawnRightForPlayer(UUID playerId) {
        if (playerId == null) {
            return RespawnRightDecision.UNKNOWN;
        }
        UUID deathWorldId = null;
        int deathX = 0;
        int deathY = 0;
        int deathZ = 0;
        try {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null) {
                Location location = player.getLocation();
                if (location != null && location.getWorld() != null) {
                    deathWorldId = location.getWorld().getUID();
                    deathX = location.getBlockX();
                    deathY = location.getBlockY();
                    deathZ = location.getBlockZ();
                }
            }
        } catch (Throwable ignored) {
            // Unknown death world stays null; providers fail closed on it.
        }
        UUID respawnWorldId = null;
        try {
            var worlds = Bukkit.getWorlds();
            if (worlds != null && !worlds.isEmpty() && worlds.getFirst() != null) {
                respawnWorldId = worlds.getFirst().getUID();
            }
        } catch (Throwable ignored) {
            respawnWorldId = null;
        }
        RespawnContext context =
                new RespawnContext(deathWorldId, deathX, deathY, deathZ, respawnWorldId, false, false);
        return evaluateRespawnRight(playerId, context);
    }

    public RetaliationExposure inspectDamageRetaliation(UUID entityOrPlayerId) {
        if (entityOrPlayerId == null) {
            return RetaliationExposure.UNKNOWN;
        }
        Map<String, Resolution> resolutions =
                resolveAll(PlayerActionGuardSpi.class, QolKnownProtectedPlugins.PLAYER_ACTION_GUARD_OWNERS);
        for (Resolution resolution : resolutions.values()) {
            switch (resolution.kind()) {
                case READY -> {
                    RetaliationExposure exposure;
                    try {
                        exposure = ((PlayerActionGuardSpi) resolution.provider())
                                .inspectDamageRetaliation(entityOrPlayerId);
                    } catch (Throwable ex) {
                        return RetaliationExposure.UNKNOWN;
                    }
                    if (exposure == null) {
                        return RetaliationExposure.UNKNOWN;
                    }
                    if (exposure == RetaliationExposure.ACTIVE || exposure == RetaliationExposure.UNKNOWN) {
                        return exposure;
                    }
                }
                case UNKNOWN -> {
                    return RetaliationExposure.UNKNOWN;
                }
                default -> {
                    // skip proven non-owners
                }
            }
        }
        return RetaliationExposure.NONE;
    }

    // ---- contract 3: EnchantDurabilityQuerySpi (sole provider) ----

    private Resolution durabilityResolution() {
        Map<String, Resolution> resolutions =
                resolveAll(EnchantDurabilityQuerySpi.class, QolKnownProtectedPlugins.ENCHANT_DURABILITY_OWNERS);
        Resolution first = resolutions.values().iterator().next();
        return first == null
                ? Resolution.unknown("UNKNOWN", "durability provider missing")
                : first;
    }

    public DurabilitySnapshot inspectPlayerSlot(UUID playerId, int invSlot) {
        if (playerId == null) {
            return DurabilitySnapshot.unknown("player id required");
        }
        Resolution resolution = durabilityResolution();
        if (resolution.kind() != ResolutionKind.READY) {
            return DurabilitySnapshot.unknown(resolution.reason());
        }
        try {
            DurabilitySnapshot snapshot =
                    ((EnchantDurabilityQuerySpi) resolution.provider()).inspectPlayerSlot(playerId, invSlot);
            return snapshot == null ? DurabilitySnapshot.unknown("provider returned null") : snapshot;
        } catch (Throwable ex) {
            return DurabilitySnapshot.unknown("provider query failed");
        }
    }

    public MeleeDerivedReach inspectMeleeDerivedReach(UUID attackerId) {
        if (attackerId == null) {
            return MeleeDerivedReach.unknown("attacker id required");
        }
        Resolution resolution = durabilityResolution();
        if (resolution.kind() != ResolutionKind.READY) {
            return MeleeDerivedReach.unknown(resolution.reason());
        }
        try {
            MeleeDerivedReach reach =
                    ((EnchantDurabilityQuerySpi) resolution.provider()).inspectMeleeDerivedReach(attackerId);
            return reach == null ? MeleeDerivedReach.unknown("provider returned null") : reach;
        } catch (Throwable ex) {
            return MeleeDerivedReach.unknown("provider query failed");
        }
    }

    public RetaliationExposure hasThornsReflection(UUID attackerId) {
        if (attackerId == null) {
            return RetaliationExposure.UNKNOWN;
        }
        Resolution resolution = durabilityResolution();
        if (resolution.kind() != ResolutionKind.READY) {
            return RetaliationExposure.UNKNOWN;
        }
        try {
            RetaliationExposure exposure =
                    ((EnchantDurabilityQuerySpi) resolution.provider()).hasThornsReflection(attackerId);
            return exposure == null ? RetaliationExposure.UNKNOWN : exposure;
        } catch (Throwable ex) {
            return RetaliationExposure.UNKNOWN;
        }
    }

    public MendingMetricsSnapshot mendingMetrics() {
        Resolution resolution = durabilityResolution();
        if (resolution.kind() != ResolutionKind.READY) {
            return MendingMetricsSnapshot.empty();
        }
        try {
            MendingMetricsSnapshot metrics =
                    ((EnchantDurabilityQuerySpi) resolution.provider()).mendingMetrics();
            return metrics == null ? MendingMetricsSnapshot.empty() : metrics;
        } catch (Throwable ex) {
            return MendingMetricsSnapshot.empty();
        }
    }

    /** {@code /qol diag metrics} fragment carrying the {@code mending-ops.db} metrics (section 4.1). */
    public String mendingMetricsFragment() {
        MendingMetricsSnapshot metrics = mendingMetrics();
        if (metrics == null) {
            return "";
        }
        return ",\"mending_total_ops\":" + metrics.totalOps()
                + ",\"mending_committed_ops\":" + metrics.committedOps()
                + ",\"mending_review_required_ops\":" + metrics.reviewRequiredOps()
                + ",\"mending_rolled_back_ops\":" + metrics.rolledBackOps()
                + ",\"mending_tx_count\":" + metrics.txCount()
                + ",\"mending_queue_depth\":" + metrics.queueDepth()
                + ",\"mending_tx_p95_ms\":" + formatMs(metrics.txWriteP95Ms())
                + ",\"mending_tx_max_ms\":" + formatMs(metrics.txWriteMaxMs())
                + ",\"mending_dat_save_write_p95_ms\":" + formatMs(metrics.datSaveWriteP95Ms())
                + ",\"mending_dat_save_write_max_ms\":" + formatMs(metrics.datSaveWriteMaxMs())
                + ",\"mending_dat_snapshot_read_p95_ms\":" + formatMs(metrics.datSnapshotReadP95Ms())
                + ",\"mending_dat_snapshot_read_max_ms\":" + formatMs(metrics.datSnapshotReadMaxMs())
                + ",\"mending_db_healthy\":" + metrics.dbHealthy();
    }

    private static String formatMs(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.3f", value) : "0";
    }

    /** Q-05 combat exclusion: guard denial/unknown, unknown reach, channeling, or wind-burst all exclude. */
    public boolean isPrimaryAttackExcluded(UUID playerId) {
        if (playerId == null) {
            return true;
        }
        ActionGuardDecision guard = evaluateAction(playerId, ActionKind.ATTACK_THROUGH, worldIdOfPlayer(playerId));
        if (guard != ActionGuardDecision.ALLOWED) {
            return true;
        }
        MeleeDerivedReach reach = inspectMeleeDerivedReach(playerId);
        if (reach == null || !reach.known()) {
            return true;
        }
        return reach.channelingActive() || reach.windBurstLevel() > 0;
    }

    private UUID worldIdOfPlayer(UUID playerId) {
        try {
            Player player = playerId == null ? null : Bukkit.getPlayer(playerId);
            return player != null && player.getWorld() != null ? player.getWorld().getUID() : null;
        } catch (Throwable ex) {
            return null;
        }
    }

    // ---- own ProtectedBlockQuerySpi registration (Stage B) ----

    public QolOwnProtectionSpi ownSpi() {
        return ownSpi;
    }

    /** Unregisters the previous own registration first, then registers the current provider. */
    public boolean registerOwnSpi() {
        Plugin owner = findPluginQuietly(PLUGIN_NAME_OWN);
        if (owner == null) {
            return false;
        }
        try {
            registrationSource.unregister(ProtectedBlockQuerySpi.class, ownSpi);
        } catch (Throwable ignored) {
            // No previous registration: nothing to clear.
        }
        ownSpi.bumpRegistrationGeneration();
        boolean registered = false;
        try {
            registered = registrationSource.register(ProtectedBlockQuerySpi.class, ownSpi, owner);
        } catch (Throwable ex) {
            registered = false;
        }
        // Only a registration that actually landed counts as registered.
        ownRegistered = registered;
        if (registered) {
            spiDirectoryVersion.incrementAndGet();
        }
        return registered;
    }

    /** Unregisters the own provider (onDisable / reinstall); idempotent once unregistered. */
    public boolean unregisterOwnSpi() {
        if (!ownRegistered) {
            return false;
        }
        try {
            registrationSource.unregister(ProtectedBlockQuerySpi.class, ownSpi);
            spiDirectoryVersion.incrementAndGet();
            boolean was = ownRegistered;
            ownRegistered = false;
            return was;
        } catch (Throwable ex) {
            ownRegistered = false;
            return false;
        }
    }

    public boolean ownSpiRegistered() {
        return ownRegistered;
    }

    /** Stage B loader-index priming completed on the own provider. */
    public void markOwnSpiReady() {
        ownSpi.markReady();
    }

    // ---- 3-contract matrix (22 records, deterministic order) ----

    /**
     * The 22-record SPI matrix in deterministic order: {@code ProtectedBlockQuerySpi} owners
     * (13, sorted) then {@code PlayerActionGuardSpi} owners (8, sorted) then
     * {@code EnchantDurabilityQuerySpi} owner (1). Each entry is one JSON object with the exact
     * diag schema {@code {"contract":...,"plugin":...,"state":...,"provider":...,"reg_gen":N,
     * "load_gen":N,"reason":...}} shared with {@code /enchantbridge diag identity}; joining the
     * entries in an array yields that command's {@code spi_matrix} value verbatim.
     */
    public List<String> spiMatrixEntries() {
        List<String> out = new ArrayList<>(22);
        appendMatrixEntries(
                out,
                "ProtectedBlockQuerySpi",
                resolveAll(ProtectedBlockQuerySpi.class, QolKnownProtectedPlugins.PROTECTED_BLOCK_OWNERS));
        appendMatrixEntries(
                out,
                "PlayerActionGuardSpi",
                resolveAll(PlayerActionGuardSpi.class, QolKnownProtectedPlugins.PLAYER_ACTION_GUARD_OWNERS));
        appendMatrixEntries(
                out,
                "EnchantDurabilityQuerySpi",
                resolveAll(EnchantDurabilityQuerySpi.class, QolKnownProtectedPlugins.ENCHANT_DURABILITY_OWNERS));
        return List.copyOf(out);
    }

    private void appendMatrixEntries(
            List<String> out, String contractName, Map<String, Resolution> resolutions) {
        for (Map.Entry<String, Resolution> entry : resolutions.entrySet()) {
            Resolution resolution = entry.getValue();
            Object provider = resolution.provider();
            String providerId = provider == null ? "" : Objects.toString(providerIdOf(provider), "");
            long regGen = provider == null ? 0L : providerRegistrationGeneration(provider);
            long loadGen = provider == null ? 0L : providerLoadGeneration(provider);
            out.add("{\"contract\":"
                    + jsonString(contractName)
                    + ",\"plugin\":"
                    + jsonString(displayName(entry.getKey()))
                    + ",\"state\":"
                    + jsonString(resolution.status())
                    + ",\"provider\":"
                    + jsonString(providerId)
                    + ",\"reg_gen\":"
                    + regGen
                    + ",\"load_gen\":"
                    + loadGen
                    + ",\"reason\":"
                    + jsonString(resolution.reason())
                    + "}");
        }
    }

    /** The full {@code spi_matrix} JSON array (22 objects, deterministic order). */
    public String spiMatrixJson() {
        return "[" + String.join(",", spiMatrixEntries()) + "]";
    }

    private static String jsonString(String value) {
        if (value == null) {
            return "\"\"";
        }
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    // ---- port bundle for SpiPortHolder ----

    /** Builds the full {@link SpiPortHolder.Bundle} delegating to this bridge's verified queries. */
    public SpiPortHolder.Bundle portBundle() {
        LightQolPorts.Ports light =
                new LightQolPorts.Ports(
                        playerId -> mapGuard(evaluateAction(playerId, ActionKind.GENERIC_QOL, worldIdOfPlayer(playerId))),
                        new LightQolPorts.ProtectedBlockPort() {
                            @Override
                            public LightQolPorts.ProtectionVerdict queryBlock(UUID worldId, int x, int y, int z) {
                                return mapLightProtection(CoreSpiBridge.this.queryBlock(worldId, x, y, z));
                            }

                            @Override
                            public LightQolPorts.ProtectionVerdict queryEntity(UUID entityId, String entityTypeName) {
                                return mapLightProtection(
                                        CoreSpiBridge.this.queryEntity(worldIdOfEntity(entityId), entityId));
                            }
                        },
                        new LightQolPorts.DurabilityPort() {
                            @Override
                            public Inspection inspectPlayerSlot(UUID playerId, int invSlot) {
                                DurabilitySnapshot snapshot =
                                        CoreSpiBridge.this.inspectPlayerSlot(playerId, invSlot);
                                if (snapshot == null || !snapshot.known() || !snapshot.damageable()) {
                                    return Inspection.unknown();
                                }
                                return Inspection.ok(snapshot.remainingRatio());
                            }

                            @Override
                            public Reach inspectMeleeDerivedReach(UUID playerId) {
                                MeleeDerivedReach reach =
                                        CoreSpiBridge.this.inspectMeleeDerivedReach(playerId);
                                if (reach == null || !reach.known()) {
                                    return Reach.unknown();
                                }
                                return Reach.ok(reach.sweepingRadiusMeters(), reach.piercingMeters());
                            }

                            @Override
                            public LightQolPorts.TriState hasThornsReflection(UUID playerId) {
                                return mapThorns(CoreSpiBridge.this.hasThornsReflection(playerId));
                            }
                        },
                        this::isPrimaryAttackExcluded,
                        playerId -> mapRespawn(evaluateRespawnRightForPlayer(playerId)),
                        entityId -> mapRetaliation(inspectDamageRetaliation(entityId)),
                        this::spiDirectoryVersion);

        ConcreteMixerPorts.Ports concrete =
                new ConcreteMixerPorts.Ports(
                        new ConcreteMixerPorts.ProtectionPort() {
                            @Override
                            public ConcreteMixerPorts.ProtectionVerdict queryBlock(UUID worldUuid, int x, int y, int z) {
                                return mapConcreteProtection(
                                        CoreSpiBridge.this.queryBlock(worldUuid, x, y, z));
                            }

                            @Override
                            public ConcreteMixerPorts.ProtectionVerdict queryEntity(UUID worldUuid, UUID entityUuid) {
                                return mapConcreteProtection(
                                        CoreSpiBridge.this.queryEntity(worldUuid, entityUuid));
                            }
                        },
                        playerUuid -> mapConcreteGuard(
                                evaluateAction(playerUuid, ActionKind.GENERIC_QOL, worldIdOfPlayer(playerUuid))),
                        (playerUuid, tick) -> InteractInputClaimService.shared()
                                .claimEntityInteract(playerUuid, tick, HandKind.MAIN_HAND),
                        ConcreteMixerPorts.BagContentsPort.unavailable());

        CreeperPorts.Ports creeper =
                new CreeperPorts.Ports(
                        new CreeperPorts.ProtectionPort() {
                            @Override
                            public CreeperPorts.ProtectionVerdict queryBlock(UUID worldUuid, int x, int y, int z) {
                                return mapCreeperProtection(
                                        CoreSpiBridge.this.queryBlock(worldUuid, x, y, z));
                            }

                            @Override
                            public CreeperPorts.ProtectionVerdict queryEntity(UUID worldUuid, UUID entityUuid) {
                                return mapCreeperProtection(
                                        CoreSpiBridge.this.queryEntity(worldUuid, entityUuid));
                            }
                        },
                        VanillaWorldChecker.port(),
                        VanillaWorldChecker.conflictPort());

        LoaderProtectionPort loaderProtection = (worldUuid, blockX, blockY, blockZ) -> {
            BlockOwnershipQueryResult result = queryBlock(worldUuid, blockX, blockY, blockZ);
            return result != null && result.kind() == OwnershipKind.PROVEN_UNOWNED
                    ? LoaderProtectionPort.Verdict.PROVEN_UNOWNED
                    : LoaderProtectionPort.Verdict.DENIED_OR_UNKNOWN;
        };

        return new SpiPortHolder.Bundle(
                light,
                concrete,
                creeper,
                loaderProtection,
                dragonPort,
                this::spiMatrixEntries,
                this::mendingMetricsFragment,
                this::spiDirectoryVersion,
                playerId -> {
                    try {
                        InteractInputClaimService.shared().clearPlayer(playerId);
                    } catch (Throwable ignored) {
                        // Claim cleanup is best-effort (PlayerQuit path).
                    }
                });
    }

    private UUID worldIdOfEntity(UUID entityId) {
        try {
            if (entityId == null) {
                return null;
            }
            org.bukkit.entity.Entity entity = Bukkit.getEntity(entityId);
            return entity != null && entity.getLocation() != null && entity.getLocation().getWorld() != null
                    ? entity.getLocation().getWorld().getUID()
                    : null;
        } catch (Throwable ex) {
            return null;
        }
    }

    // ---- verdict mapping helpers ----

    static LightQolPorts.GuardVerdict mapGuard(ActionGuardDecision decision) {
        if (decision == null) {
            return LightQolPorts.GuardVerdict.UNKNOWN;
        }
        return switch (decision) {
            case ALLOWED -> LightQolPorts.GuardVerdict.ALLOWED;
            case DENIED -> LightQolPorts.GuardVerdict.DENIED;
            case UNKNOWN -> LightQolPorts.GuardVerdict.UNKNOWN;
        };
    }

    static ConcreteMixerPorts.GuardDecision mapConcreteGuard(ActionGuardDecision decision) {
        if (decision == null) {
            return ConcreteMixerPorts.GuardDecision.UNKNOWN;
        }
        return switch (decision) {
            case ALLOWED -> ConcreteMixerPorts.GuardDecision.ALLOWED;
            case DENIED -> ConcreteMixerPorts.GuardDecision.DENIED;
            case UNKNOWN -> ConcreteMixerPorts.GuardDecision.UNKNOWN;
        };
    }

    static LightQolPorts.GuardVerdict mapRespawn(RespawnRightDecision decision) {
        if (decision == null) {
            return LightQolPorts.GuardVerdict.UNKNOWN;
        }
        return switch (decision) {
            case NOT_OVERRIDDEN -> LightQolPorts.GuardVerdict.ALLOWED;
            case WILL_OVERRIDE -> LightQolPorts.GuardVerdict.DENIED;
            case UNKNOWN -> LightQolPorts.GuardVerdict.UNKNOWN;
        };
    }

    static LightQolPorts.TriState mapRetaliation(RetaliationExposure exposure) {
        if (exposure == null) {
            return LightQolPorts.TriState.UNKNOWN;
        }
        return switch (exposure) {
            case NONE -> LightQolPorts.TriState.NO;
            case ACTIVE -> LightQolPorts.TriState.YES;
            case UNKNOWN -> LightQolPorts.TriState.UNKNOWN;
        };
    }

    static LightQolPorts.TriState mapThorns(RetaliationExposure exposure) {
        return mapRetaliation(exposure);
    }

    static LightQolPorts.ProtectionVerdict mapLightProtection(BlockOwnershipQueryResult result) {
        if (result == null || result.kind() == null) {
            return LightQolPorts.ProtectionVerdict.UNKNOWN;
        }
        return switch (result.kind()) {
            case PROVEN_UNOWNED -> LightQolPorts.ProtectionVerdict.PROVEN_UNOWNED;
            case OWNED -> LightQolPorts.ProtectionVerdict.OWNED;
            case UNKNOWN -> LightQolPorts.ProtectionVerdict.UNKNOWN;
        };
    }

    static ConcreteMixerPorts.ProtectionVerdict mapConcreteProtection(BlockOwnershipQueryResult result) {
        if (result == null || result.kind() == null) {
            return ConcreteMixerPorts.ProtectionVerdict.UNKNOWN;
        }
        return switch (result.kind()) {
            case PROVEN_UNOWNED -> ConcreteMixerPorts.ProtectionVerdict.PROVEN_UNOWNED;
            case OWNED -> ConcreteMixerPorts.ProtectionVerdict.OWNED;
            case UNKNOWN -> ConcreteMixerPorts.ProtectionVerdict.UNKNOWN;
        };
    }

    static CreeperPorts.ProtectionVerdict mapCreeperProtection(BlockOwnershipQueryResult result) {
        if (result == null || result.kind() == null) {
            return CreeperPorts.ProtectionVerdict.UNKNOWN;
        }
        return switch (result.kind()) {
            case PROVEN_UNOWNED -> CreeperPorts.ProtectionVerdict.PROVEN_UNOWNED;
            case OWNED -> CreeperPorts.ProtectionVerdict.OWNED;
            case UNKNOWN -> CreeperPorts.ProtectionVerdict.UNKNOWN;
        };
    }
}
