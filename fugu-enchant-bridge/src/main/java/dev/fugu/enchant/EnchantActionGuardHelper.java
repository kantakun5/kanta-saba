package dev.fugu.enchant;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.DeployedPluginInventory;
import dev.fugu.api.qol.EnchantDurabilityQuerySpi;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.QolKnownProtectedPlugins;
import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Six-layer SPI verification for QoL guard queries (B-243a section 1.6): deployed-JAR inventory
 * x loaded plugins x registrations triple-match (layer 1), trusted same-classloader single
 * registration (layer 2), registration-generation tracking (layer 3), ready/load-generation
 * (layer 4; chunk-loaded gating is the caller's layer 5), and fail-closed handling of the 8
 * unintegrated plugins (layer 6).
 *
 * <p>All {@code dev.fugu.api.qol.*} references stay inside this class; callers use the nested
 * verdict enums and must still guard invocations with {@code catch (LinkageError)}.
 */
public final class EnchantActionGuardHelper implements Listener {
    public enum GuardVerdict {
        ALLOWED,
        DENIED,
        UNKNOWN
    }

    public enum BlockVerdict {
        UNOWNED,
        OWNED,
        UNKNOWN
    }

    public enum ProviderState {
        REGISTERED_READY,
        REGISTERED_EXPLICIT_DISABLED,
        NOT_INSTALLED,
        UNKNOWN
    }

    /** Deployed-JAR layer classification for one plugin name. */
    public enum DeployedState {
        LOADED,
        DEPLOYED_NOT_LOADED,
        NOT_DEPLOYED,
        UNKNOWN
    }

    /** One cell of the SPI 3-contract matrix (diag JSON keys mirror these components). */
    public record ProviderCheck(
            String contract,
            String plugin,
            ProviderState state,
            String provider,
            long regGen,
            long loadGen,
            String reason) {}

    private static final Map<String, String> DISPLAY_NAMES =
            Map.ofEntries(
                    Map.entry("fugucombat", "FuguCombat"),
                    Map.entry("fugucooking", "FuguCooking"),
                    Map.entry("fuguenchantbridge", "FuguEnchantBridge"),
                    Map.entry("fugufishing", "FuguFishing"),
                    Map.entry("fugugacha", "FuguGacha"),
                    Map.entry("fugujukebox", "FuguJukebox"),
                    Map.entry("fugulounge", "FuguLounge"),
                    Map.entry("fugumarket", "FuguMarket"),
                    Map.entry("fugupotions", "FuguPotions"),
                    Map.entry("fuguqol", "FuguQoL"),
                    Map.entry("fuguraid", "FuguRaid"),
                    Map.entry("fugurpg", "FuguRpg"),
                    Map.entry("fugusignshop", "FuguSignShop"),
                    Map.entry("fugublocks", "FuguBlocks"),
                    Map.entry("fugulife", "FuguLife"),
                    Map.entry("fugutv", "FuguTv"),
                    Map.entry("fuguhousing", "FuguHousing"),
                    Map.entry("fugufoundation", "FuguFoundation"),
                    Map.entry("worldguard", "WorldGuard"),
                    Map.entry("worldedit", "WorldEdit"),
                    Map.entry("fastasyncworldedit", "FastAsyncWorldEdit"));

    private final JavaPlugin plugin;
    private final Supplier<DeployedPluginInventory> inventorySupplier;
    private final Function<Class<?>, Collection<RegisteredServiceProvider<?>>> registrationsSupplier;
    private final Function<String, Plugin> pluginLookup;
    private final String ownPluginName;
    private final WorldGuardProbe worldGuardProbe;
    private final AtomicLong spiDirectoryVersion = new AtomicLong(0L);
    private final ConcurrentHashMap<String, long[]> lastGenerations = new ConcurrentHashMap<>();
    private volatile DeployedPluginInventory inventory;
    private volatile boolean inventoryDirty = true;
    private volatile boolean started = false;

    public EnchantActionGuardHelper(JavaPlugin plugin) {
        this.plugin = plugin;
        this.worldGuardProbe = WorldGuardProbe.reflective();
        this.ownPluginName = QolKnownProtectedPlugins.normalize(plugin.getName());
        this.inventorySupplier = EnchantActionGuardHelper::scanNow;
        this.registrationsSupplier =
                contract -> {
                    try {
                        @SuppressWarnings("unchecked")
                        Collection<RegisteredServiceProvider<?>> regs =
                                (Collection<RegisteredServiceProvider<?>>)
                                        Bukkit.getServicesManager().getRegistrations((Class) contract);
                        return regs == null ? List.of() : regs;
                    } catch (Throwable e) {
                        return List.of();
                    }
                };
        this.pluginLookup =
                name -> {
                    try {
                        Plugin found = Bukkit.getPluginManager().getPlugin(name);
                        if (found == null) {
                            for (Plugin candidate : Bukkit.getPluginManager().getPlugins()) {
                                if (QolKnownProtectedPlugins.normalize(candidate.getName()).equals(name)) {
                                    found = candidate;
                                    break;
                                }
                            }
                        }
                        return found;
                    } catch (Throwable e) {
                        return null;
                    }
                };
    }

    /** Test/offline constructor with injected lookups (no Bukkit server required). */
    EnchantActionGuardHelper(
            Supplier<DeployedPluginInventory> inventorySupplier,
            Function<Class<?>, Collection<RegisteredServiceProvider<?>>> registrationsSupplier,
            Function<String, Plugin> pluginLookup,
            String ownPluginName) {
        this(inventorySupplier, registrationsSupplier, pluginLookup, ownPluginName,
                WorldGuardProbe.reflective());
    }

    /** Test/offline variant with an injected WorldGuard probe (B-243c-1 Q4-3). */
    EnchantActionGuardHelper(
            Supplier<DeployedPluginInventory> inventorySupplier,
            Function<Class<?>, Collection<RegisteredServiceProvider<?>>> registrationsSupplier,
            Function<String, Plugin> pluginLookup,
            String ownPluginName,
            WorldGuardProbe worldGuardProbe) {
        this.plugin = null;
        this.inventorySupplier = inventorySupplier;
        this.registrationsSupplier = registrationsSupplier;
        this.pluginLookup = pluginLookup;
        this.ownPluginName = QolKnownProtectedPlugins.normalize(ownPluginName);
        this.worldGuardProbe =
                worldGuardProbe != null ? worldGuardProbe : WorldGuardProbe.reflective();
    }

    public void start() {
        if (started) {
            return;
        }
        started = true;
        if (plugin != null) {
            try {
                Bukkit.getPluginManager().registerEvents(this, plugin);
            } catch (Throwable ignored) {
                // offline/test contexts have no plugin manager
            }
        }
        refreshInventory();
    }

    @EventHandler
    public void onServiceRegister(ServiceRegisterEvent event) {
        onDirectoryChanged();
    }

    @EventHandler
    public void onServiceUnregister(ServiceUnregisterEvent event) {
        onDirectoryChanged();
    }

    @EventHandler
    public void onPluginEnable(org.bukkit.event.server.PluginEnableEvent event) {
        onDirectoryChanged();
    }

    @EventHandler
    public void onPluginDisable(org.bukkit.event.server.PluginDisableEvent event) {
        onDirectoryChanged();
    }

    private void onDirectoryChanged() {
        spiDirectoryVersion.incrementAndGet();
        inventoryDirty = true;
    }

    /** Monotonic process-local SPI directory version (bumped on register/unregister/enable/disable). */
    public long spiDirectoryVersion() {
        return spiDirectoryVersion.get();
    }

    /** Rescans the deployed-plugin inventory now and bumps the directory version. */
    public DeployedPluginInventory refreshInventory() {
        DeployedPluginInventory scanned;
        try {
            scanned = inventorySupplier.get();
        } catch (Throwable e) {
            scanned = null;
        }
        if (scanned == null) {
            scanned = DeployedPluginInventory.scan(null, List.of(), false);
        }
        inventory = scanned;
        inventoryDirty = false;
        spiDirectoryVersion.incrementAndGet();
        return scanned;
    }

    DeployedPluginInventory inventory() {
        DeployedPluginInventory current = inventory;
        if (current == null || inventoryDirty) {
            return refreshInventory();
        }
        return current;
    }

    /**
     * True when any of the 8 unintegrated fail-closed plugins is deployed or loaded, except
     * healthy loaded WorldEdit/WorldGuard (B-243c-1 Q4-3): WorldEdit counts as integrated
     * when loaded and enabled, WorldGuard only when also {@link WorldGuardProbe#isHealthy}.
     * Deployed-only, disabled, or probe-unhealthy instances stay fail-closed.
     */
    public boolean hasUnintegratedDeployed() {
        DeployedPluginInventory inv = inventory();
        for (String name : QolKnownProtectedPlugins.UNINTEGRATED_FAIL_CLOSED_PLUGINS) {
            boolean present = inv.isDeployed(name) || findPluginByAnyName(name) != null;
            if (!present) {
                continue;
            }
            if ("worldedit".equals(name) && isWorldEditIntegrated()) {
                continue;
            }
            if ("worldguard".equals(name) && isWorldGuardIntegrated()) {
                continue;
            }
            return true;
        }
        return false;
    }

    private boolean loaded(String pluginName) {
        try {
            return pluginLookup.apply(pluginName) != null;
        } catch (Throwable e) {
            return false;
        }
    }

    private Plugin lookupQuietly(String name) {
        try {
            return pluginLookup.apply(name);
        } catch (Throwable e) {
            return null;
        }
    }

    /** Tries both {@code "worldguard"} and {@code "WorldGuard"} (likewise WorldEdit). */
    private Plugin findPluginByAnyName(String normalizedName) {
        Plugin found = lookupQuietly(normalizedName);
        if (found == null) {
            String display = DISPLAY_NAMES.getOrDefault(normalizedName, normalizedName);
            if (!display.equals(normalizedName)) {
                found = lookupQuietly(display);
            }
        }
        return found;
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

    private static boolean isPluginEnabledQuietly(Plugin plugin) {
        try {
            return plugin != null && plugin.isEnabled();
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Full 3-contract matrix (all expected owners, deterministic sorted order). */
    public List<ProviderCheck> spiMatrix() {
        List<ProviderCheck> out = new ArrayList<>();
        out.addAll(checkProviders(ProtectedBlockQuerySpi.class));
        out.addAll(checkProviders(PlayerActionGuardSpi.class));
        out.addAll(checkProviders(EnchantDurabilityQuerySpi.class));
        return List.copyOf(out);
    }

    /** JSON array rendering of {@link #spiMatrix()} for the diag commands. */
    public String spiMatrixJson() {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (ProviderCheck check : spiMatrix()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('{');
            sb.append("\"contract\":").append(jsonString(check.contract()));
            sb.append(",\"plugin\":").append(jsonString(check.plugin()));
            sb.append(",\"state\":").append(jsonString(check.state().name()));
            sb.append(",\"provider\":").append(jsonString(check.provider()));
            sb.append(",\"reg_gen\":").append(check.regGen());
            sb.append(",\"load_gen\":").append(check.loadGen());
            sb.append(",\"reason\":").append(jsonString(check.reason()));
            sb.append('}');
        }
        return sb.append(']').toString();
    }

    public List<ProviderCheck> checkProviders(Class<?> contractClass) {
        Set<String> owners = expectedOwners(contractClass);
        List<ProviderCheck> out = new ArrayList<>();
        for (String owner : owners) {
            out.add(checkProvider(contractClass, owner));
        }
        return List.copyOf(out);
    }

    private ProviderCheck checkProvider(Class<?> contractClass, String normalizedOwner) {
        String contract = contractClass.getSimpleName();
        String display = DISPLAY_NAMES.getOrDefault(normalizedOwner, normalizedOwner);
        String reasonPrefix = "";
        DeployedPluginInventory inv = inventory();
        if (inv.hasUnreadableJars()) {
            return new ProviderCheck(
                    contract, display, ProviderState.UNKNOWN, "", 0L, 0L, "unreadable deployed jars");
        }
        // Layer 6 precedes any NOT_INSTALLED verdict: an unintegrated plugin anywhere in the
        // deployment makes every owner UNKNOWN (fail-closed), even owners that are absent.
        if (hasUnintegratedDeployed()) {
            return new ProviderCheck(
                    contract,
                    display,
                    ProviderState.UNKNOWN,
                    "",
                    0L,
                    0L,
                    "unintegrated fail-closed plugin deployed");
        }
        DeployedState deployed = classifyDeployed(inv, normalizedOwner, loaded(normalizedOwner));
        if (deployed == DeployedState.DEPLOYED_NOT_LOADED) {
            Optional<Path> jar = inv.jarPathFor(normalizedOwner);
            return new ProviderCheck(
                    contract,
                    display,
                    ProviderState.UNKNOWN,
                    "",
                    0L,
                    0L,
                    "deployed_but_not_loaded plugin=" + display + " jar=" + jar.map(Path::toString).orElse("unknown"));
        }
        if (deployed == DeployedState.UNKNOWN) {
            return new ProviderCheck(
                    contract, display, ProviderState.UNKNOWN, "", 0L, 0L, "add-plugin args unknown");
        }
        if (deployed == DeployedState.NOT_DEPLOYED) {
            return new ProviderCheck(
                    contract, display, ProviderState.NOT_INSTALLED, "", 0L, 0L, "not deployed");
        }
        Plugin loadedPlugin;
        try {
            loadedPlugin = pluginLookup.apply(normalizedOwner);
        } catch (Throwable e) {
            loadedPlugin = null;
        }
        if (loadedPlugin == null) {
            return new ProviderCheck(contract, display, ProviderState.UNKNOWN, "", 0L, 0L, "plugin vanished");
        }
        RegisteredServiceProvider<?> registration = findSingleRegistration(contractClass, normalizedOwner);
        if (registration == null) {
            return new ProviderCheck(
                    contract, display, ProviderState.UNKNOWN, "", 0L, 0L, "registration count != 1");
        }
        Object provider = registration.getProvider();
        String providerId = providerIdOf(provider);
        if (registration.getPlugin() != loadedPlugin) {
            return new ProviderCheck(
                    contract, display, ProviderState.UNKNOWN, providerId, 0L, 0L, "registration plugin mismatch");
        }
        if (!loadedPlugin.isEnabled()) {
            return new ProviderCheck(
                    contract, display, ProviderState.UNKNOWN, providerId, 0L, 0L, "owner plugin not enabled");
        }
        if (provider.getClass().getClassLoader() != loadedPlugin.getClass().getClassLoader()) {
            return new ProviderCheck(
                    contract, display, ProviderState.UNKNOWN, providerId, 0L, 0L, "classloader mismatch");
        }
        var protectionDomain = provider.getClass().getProtectionDomain();
        var codeSource = protectionDomain == null ? null : protectionDomain.getCodeSource();
        if (codeSource == null || codeSource.getLocation() == null) {
            return new ProviderCheck(
                    contract, display, ProviderState.UNKNOWN, providerId, 0L, 0L, "code source missing");
        }
        Optional<Path> jar = inv.jarPathFor(normalizedOwner);
        if (jar.isEmpty()) {
            // No deployed-jar evidence for a loaded owner: never skip the CodeSource match.
            return new ProviderCheck(
                    contract, display, ProviderState.UNKNOWN, providerId, 0L, 0L, "deployed jar unknown");
        }
        {
            try {
                URI codeUri = codeSource.getLocation().toURI().normalize();
                URI jarUri = jar.get().toUri().normalize();
                if (!codeUri.equals(jarUri)) {
                    return new ProviderCheck(
                            contract, display, ProviderState.UNKNOWN, providerId, 0L, 0L, "code source jar mismatch");
                }
            } catch (Throwable e) {
                return new ProviderCheck(
                        contract, display, ProviderState.UNKNOWN, providerId, 0L, 0L, "code source unreadable");
            }
        }
        if (providerExplicitlyDisabled(provider)) {
            return new ProviderCheck(
                    contract,
                    display,
                    ProviderState.REGISTERED_EXPLICIT_DISABLED,
                    providerId,
                    providerRegistrationGeneration(provider),
                    providerLoadGeneration(provider),
                    "explicitly disabled");
        }
        if (!providerReady(provider)) {
            return new ProviderCheck(contract, display, ProviderState.UNKNOWN, providerId, 0L, 0L, "not ready");
        }
        long loadGen = providerLoadGeneration(provider);
        long regGen = providerRegistrationGeneration(provider);
        if (loadGen <= 0) {
            return new ProviderCheck(
                    contract, display, ProviderState.UNKNOWN, providerId, regGen, loadGen, "load generation <= 0");
        }
        String genKey = providerId + "|" + normalizedOwner + "|" + contract;
        long[] prev = lastGenerations.get(genKey);
        if (prev != null && (regGen < prev[0] || loadGen < prev[1])) {
            return new ProviderCheck(
                    contract, display, ProviderState.UNKNOWN, providerId, regGen, loadGen, "generation regressed");
        }
        lastGenerations.put(genKey, new long[] {regGen, loadGen});
        return new ProviderCheck(
                contract, display, ProviderState.REGISTERED_READY, providerId, regGen, loadGen, reasonPrefix);
    }

    /**
     * Evaluates every ready external {@code PlayerActionGuardSpi} for BetterMending. The bridge's
     * own provider is excluded (forge-busy is checked separately by the caller).
     */
    public GuardVerdict evaluateBetterMendingGuards(UUID playerId, UUID worldId) {
        if (playerId == null) {
            return GuardVerdict.UNKNOWN;
        }
        DeployedPluginInventory inv = inventory();
        if (inv.hasUnreadableJars() || hasUnintegratedDeployed()) {
            return GuardVerdict.UNKNOWN;
        }
        boolean sawUnknown = false;
        for (ProviderCheck check : checkProviders(PlayerActionGuardSpi.class)) {
            if (check.state() == ProviderState.UNKNOWN) {
                // Fail-closed: any UNKNOWN provider that cannot be proven NOT_INSTALLED blocks.
                sawUnknown = true;
                continue;
            }
            if (check.state() != ProviderState.REGISTERED_READY) {
                continue;
            }
            String normalized = QolKnownProtectedPlugins.normalize(check.plugin());
            if (normalized.equals(ownPluginName)) {
                continue;
            }
            Object provider = findProviderInstance(PlayerActionGuardSpi.class, normalized);
            if (!(provider instanceof PlayerActionGuardSpi guard)) {
                sawUnknown = true;
                continue;
            }
            ActionGuardDecision decision;
            try {
                decision = guard.evaluateAction(playerId, ActionKind.BETTER_MENDING, worldId);
            } catch (Throwable e) {
                return GuardVerdict.UNKNOWN;
            }
            if (decision == null || decision == ActionGuardDecision.UNKNOWN) {
                sawUnknown = true;
            } else if (decision == ActionGuardDecision.DENIED) {
                return GuardVerdict.DENIED;
            }
        }
        return sawUnknown ? GuardVerdict.UNKNOWN : GuardVerdict.ALLOWED;
    }

    /** Aggregates every {@code ProtectedBlockQuerySpi} verdict for one cell (self included). */
    public BlockVerdict aggregateProtectedBlock(UUID worldId, int x, int y, int z) {
        if (worldId == null) {
            return BlockVerdict.UNKNOWN;
        }
        DeployedPluginInventory inv = inventory();
        if (inv.hasUnreadableJars() || hasUnintegratedDeployed()) {
            return BlockVerdict.UNKNOWN;
        }
        boolean sawUnknown = false;
        for (ProviderCheck check : checkProviders(ProtectedBlockQuerySpi.class)) {
            if (check.state() == ProviderState.UNKNOWN) {
                sawUnknown = true;
                continue;
            }
            if (check.state() != ProviderState.REGISTERED_READY) {
                continue;
            }
            String normalized = QolKnownProtectedPlugins.normalize(check.plugin());
            Object provider = findProviderInstance(ProtectedBlockQuerySpi.class, normalized);
            if (!(provider instanceof ProtectedBlockQuerySpi query)) {
                sawUnknown = true;
                continue;
            }
            BlockOwnershipQueryResult result;
            try {
                result = query.queryBlock(worldId, x, y, z);
            } catch (Throwable e) {
                return BlockVerdict.UNKNOWN;
            }
            if (result == null || result.kind() == null) {
                sawUnknown = true;
                continue;
            }
            if (result.kind() == OwnershipKind.OWNED) {
                return BlockVerdict.OWNED;
            }
            if (result.kind() == OwnershipKind.UNKNOWN) {
                sawUnknown = true;
            }
        }
        // WorldGuard cell query (B-243c-1 Q4-3): only when deployed or loaded. OWNED wins,
        // UNKNOWN marks the aggregate unknown, UNOWNED passes through.
        Plugin wg = findPluginByAnyName("worldguard");
        boolean wgPresent = wg != null || inv.isDeployed("worldguard");
        if (wgPresent) {
            if (wg == null) {
                sawUnknown = true;
            } else {
                WorldGuardProbe.CellResult cell = null;
                try {
                    cell = worldGuardProbe == null
                            ? null
                            : worldGuardProbe.queryCell(wg, worldId, x, y, z);
                } catch (Throwable ex) {
                    cell = null;
                }
                if (cell == null || cell.kind() == null) {
                    sawUnknown = true;
                } else if (cell.kind() == WorldGuardProbe.Kind.OWNED) {
                    return BlockVerdict.OWNED;
                } else if (cell.kind() == WorldGuardProbe.Kind.UNKNOWN) {
                    sawUnknown = true;
                }
            }
        }
        return sawUnknown ? BlockVerdict.UNKNOWN : BlockVerdict.UNOWNED;
    }

    private RegisteredServiceProvider<?> findSingleRegistration(Class<?> contractClass, String normalizedOwner) {
        List<RegisteredServiceProvider<?>> matches = findRegistrations(contractClass, normalizedOwner);
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private Object findProviderInstance(Class<?> contractClass, String normalizedOwner) {
        RegisteredServiceProvider<?> reg = findSingleRegistration(contractClass, normalizedOwner);
        return reg == null ? null : reg.getProvider();
    }

    private List<RegisteredServiceProvider<?>> findRegistrations(Class<?> contractClass, String normalizedOwner) {
        List<RegisteredServiceProvider<?>> out = new ArrayList<>();
        Collection<RegisteredServiceProvider<?>> regs;
        try {
            regs = registrationsSupplier.apply(contractClass);
        } catch (Throwable e) {
            return out;
        }
        if (regs == null) {
            return out;
        }
        for (RegisteredServiceProvider<?> reg : regs) {
            Object provider = reg.getProvider();
            String pname = providerPluginName(provider);
            if (pname != null
                    && QolKnownProtectedPlugins.normalize(pname).equals(normalizedOwner)) {
                out.add(reg);
            }
        }
        return out;
    }

    private static Set<String> expectedOwners(Class<?> contractClass) {
        if (contractClass == ProtectedBlockQuerySpi.class) {
            return QolKnownProtectedPlugins.PROTECTED_BLOCK_OWNERS;
        }
        if (contractClass == PlayerActionGuardSpi.class) {
            return QolKnownProtectedPlugins.PLAYER_ACTION_GUARD_OWNERS;
        }
        if (contractClass == EnchantDurabilityQuerySpi.class) {
            return QolKnownProtectedPlugins.ENCHANT_DURABILITY_OWNERS;
        }
        return Set.of();
    }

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
        } catch (Throwable e) {
            return null;
        }
        return null;
    }

    private static String providerIdOf(Object provider) {
        try {
            if (provider instanceof ProtectedBlockQuerySpi spi) {
                return spi.providerId() == null ? "" : spi.providerId();
            }
            if (provider instanceof PlayerActionGuardSpi spi) {
                return spi.providerId() == null ? "" : spi.providerId();
            }
            if (provider instanceof EnchantDurabilityQuerySpi spi) {
                return spi.providerId() == null ? "" : spi.providerId();
            }
        } catch (Throwable e) {
            return "";
        }
        return "";
    }

    private static boolean providerReady(Object provider) {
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
        } catch (Throwable e) {
            return false;
        }
        return false;
    }

    private static boolean providerExplicitlyDisabled(Object provider) {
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
        } catch (Throwable e) {
            return false;
        }
        return false;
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
        } catch (Throwable e) {
            return 0L;
        }
        return 0L;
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
        } catch (Throwable e) {
            return 0L;
        }
        return 0L;
    }

    // ------------------------------------------------------------------ deployed layer

    /** Layer-1 classification; fail-closed ({@code UNKNOWN}) whenever evidence is incomplete. */
    public static DeployedState classifyDeployed(
            DeployedPluginInventory inventory, String pluginName, boolean loaded) {
        if (inventory == null || inventory.hasUnreadableJars()) {
            return DeployedState.UNKNOWN;
        }
        if (loaded) {
            return DeployedState.LOADED;
        }
        if (inventory.isDeployed(pluginName)) {
            return DeployedState.DEPLOYED_NOT_LOADED;
        }
        if (!inventory.addPluginArgsKnown()) {
            return DeployedState.UNKNOWN;
        }
        return DeployedState.NOT_DEPLOYED;
    }

    /** Scans the plugins folder plus {@code --add-plugin} JARs from the three argument routes. */
    public static DeployedPluginInventory scanNow() {
        try {
            File pluginsFolder = Bukkit.getPluginsFolder();
            Path pluginsDir = pluginsFolder == null ? null : pluginsFolder.toPath();
            DeployedPluginInventory.AddPluginArgs extracted = extractAddPluginArgsFromProcess();
            return DeployedPluginInventory.scan(
                    pluginsDir,
                    extracted.paths(),
                    extracted.known(),
                    EnchantActionGuardHelper::parseYamlDescriptor);
        } catch (Throwable e) {
            return DeployedPluginInventory.scan(null, List.of(), false);
        }
    }

    private static DeployedPluginInventory.AddPluginArgs extractAddPluginArgsFromProcess() {
        // Route 1: structured arguments.
        try {
            Optional<String[]> args = ProcessHandle.current().info().arguments();
            if (args.isPresent()) {
                return extractAddPluginArgs(List.of(args.get()));
            }
        } catch (Throwable ignored) {
            // fall through to route 2
        }
        // Route 2: raw command line (Windows CommandLineToArgvW tokenization).
        try {
            Optional<String> commandLine = ProcessHandle.current().info().commandLine();
            if (commandLine.isPresent()) {
                List<String> tokens = tokenizeCommandLine(commandLine.get());
                if (tokens != null) {
                    return extractAddPluginArgs(tokens);
                }
                return DeployedPluginInventory.AddPluginArgs.unknown();
            }
        } catch (Throwable ignored) {
            // fall through to route 3
        }
        // Route 3: sun.java.command (space-joined; paths with spaces split and then fail closed).
        try {
            String sunCommand = System.getProperty("sun.java.command");
            if (sunCommand != null && !sunCommand.isBlank()) {
                List<String> tokens = tokenizeCommandLine(sunCommand);
                if (tokens != null) {
                    return extractAddPluginArgs(tokens);
                }
            }
        } catch (Throwable ignored) {
            // fall through to unknown
        }
        return DeployedPluginInventory.AddPluginArgs.unknown();
    }

    /**
     * Extracts {@code -P}/{@code --add-plugin}/{@code --add-plugin=}/{@code --add-plugins=} JAR
     * paths from argv. Options end at {@code --}. Any malformed form (missing value, empty value,
     * nonexistent path) yields {@code known=false}.
     */
    public static DeployedPluginInventory.AddPluginArgs extractAddPluginArgs(List<String> argv) {
        if (argv == null) {
            return DeployedPluginInventory.AddPluginArgs.unknown();
        }
        List<Path> paths = new ArrayList<>();
        boolean known = true;
        for (int i = 0; i < argv.size(); i++) {
            String token = argv.get(i);
            if (token == null || "--".equals(token)) {
                break;
            }
            if ("-P".equals(token) || "--add-plugin".equals(token) || "--add-plugins".equals(token)) {
                if (i + 1 >= argv.size() || argv.get(i + 1) == null || argv.get(i + 1).isBlank()) {
                    return new DeployedPluginInventory.AddPluginArgs(false, List.copyOf(paths));
                }
                known &= addExtracted(paths, argv.get(++i));
                continue;
            }
            if (token.startsWith("--add-plugin=") || token.startsWith("--add-plugins=")) {
                String value = token.substring(token.indexOf('=') + 1);
                if (value.isBlank()) {
                    return new DeployedPluginInventory.AddPluginArgs(false, List.copyOf(paths));
                }
                for (String part : value.split(",")) {
                    if (part.isBlank()) {
                        known = false;
                        continue;
                    }
                    known &= addExtracted(paths, part.trim());
                }
                continue;
            }
            if (token.startsWith("-P") && token.length() > 2) {
                known &= addExtracted(paths, token.substring(2));
            }
        }
        return new DeployedPluginInventory.AddPluginArgs(known, List.copyOf(paths));
    }

    private static boolean addExtracted(List<Path> paths, String raw) {
        try {
            Path path = Path.of(raw);
            paths.add(path);
            return Files.isRegularFile(path);
        } catch (InvalidPathException e) {
            return false;
        }
    }

    /**
     * Windows {@code CommandLineToArgvW}-style tokenizer: whitespace separates arguments outside
     * quotes; backslashes before a quote collapse in pairs and a quote preceded by an even
     * backslash run delimits. Returns {@code null} when a quote is never closed.
     */
    public static List<String> tokenizeCommandLine(String commandLine) {
        if (commandLine == null) {
            return null;
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        boolean hasToken = false;
        int i = 0;
        int n = commandLine.length();
        while (i < n) {
            char c = commandLine.charAt(i);
            if (c == '\\') {
                int runStart = i;
                while (i < n && commandLine.charAt(i) == '\\') {
                    i++;
                }
                int run = i - runStart;
                if (i < n && commandLine.charAt(i) == '"') {
                    current.append("\\".repeat(run / 2));
                    if (run % 2 == 1) {
                        current.append('"');
                    } else {
                        inQuotes = !inQuotes;
                    }
                    hasToken = true;
                    i++;
                } else {
                    current.append("\\".repeat(run));
                    hasToken = true;
                }
                continue;
            }
            if (c == '"') {
                inQuotes = !inQuotes;
                hasToken = true;
                i++;
                continue;
            }
            if ((c == ' ' || c == '\t') && !inQuotes) {
                if (hasToken) {
                    tokens.add(current.toString());
                    current.setLength(0);
                    hasToken = false;
                }
                i++;
                continue;
            }
            current.append(c);
            hasToken = true;
            i++;
        }
        if (inQuotes) {
            return null;
        }
        if (hasToken) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    /** Bukkit-backed descriptor parser for {@link DeployedPluginInventory#scan}. */
    private static Optional<DeployedPluginInventory.PluginDescriptorMeta> parseYamlDescriptor(String text) {
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(text);
            Object nameObj = yaml.get("name");
            if (!(nameObj instanceof String name) || name.isBlank()) {
                return Optional.empty();
            }
            List<String> provides = new ArrayList<>();
            if (yaml.contains("provides")) {
                Object raw = yaml.get("provides");
                if (!(raw instanceof List<?> list)) {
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
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static String jsonString(String value) {
        if (value == null) {
            return "\"\"";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    /** Display-name lookup for tests/diagnostics; normalized input. */
    public static String displayName(String normalizedName) {
        return DISPLAY_NAMES.getOrDefault(
                QolKnownProtectedPlugins.normalize(normalizedName), normalizedName);
    }
}
