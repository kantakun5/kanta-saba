package dev.fugu.qol;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Profile S safety decision (§1.6): the standalone (vanilla-fallback) behaviour is allowed only when
 * the deployed JAR inventory <em>and</em> the live plugin manager both prove every protected plugin
 * is {@code NOT_INSTALLED}. Any unreadable JAR, unknown {@code --add-plugin} arguments, deployed
 * plugin, or loaded plugin fails closed ({@code standaloneSafe=false}).
 */
public final class QolStandaloneGuard {

    /** The 17 {@code softdepend} plugins whose presence forbids the standalone fallback. */
    public static final Set<String> PROTECTED_SOFTDEPEND_NAMES =
            Set.of(
                    "FuguCore",
                    "FuguEnchantBridge",
                    "FuguPotions",
                    "FuguSignShop",
                    "FuguMarket",
                    "FuguGacha",
                    "FuguCombat",
                    "FuguRaid",
                    "FuguFishing",
                    "FuguJukebox",
                    "FuguLounge",
                    "FuguCooking",
                    "FuguRpg",
                    "FuguBags",
                    "FuguPlayerUx",
                    "FuguVillagerBridge",
                    "CoreProtect");

    /** Unintegrated plugins that always force UNKNOWN/fail-closed when deployed or loaded (§1.5). */
    public static final Set<String> UNINTEGRATED_NAMES =
            Set.of("FuguBlocks", "FuguLife", "FuguTv", "FuguHousing", "FuguFoundation", "WorldGuard", "WorldEdit", "FastAsyncWorldEdit");

    public record Decision(
            boolean standaloneSafe,
            boolean coreDeployedOrLoaded,
            boolean anyProtectedDeployedOrLoaded,
            boolean inventoryUnknown,
            String reason) {}

    private volatile Decision decision = new Decision(false, false, false, true, "not evaluated yet");

    public Decision evaluate(QolStandaloneInventoryScanner.Inventory inventory, Collection<String> loadedPluginNames) {
        Set<String> loadedNormalized = normalizeAll(loadedPluginNames);
        boolean inventoryUnknown =
                inventory == null || !inventory.addPluginArgsKnown() || inventory.hasUnreadableJars();
        boolean corePresent =
                loadedNormalized.contains(normalize("FuguCore"))
                        || (inventory != null && inventory.isDeployed("FuguCore"));
        boolean anyProtected = corePresent || containsAny(loadedNormalized, allGuardedNames());
        if (inventory != null) {
            anyProtected = anyProtected || containsAny(inventory.deployedNames(), allGuardedNames());
        }
        boolean safe;
        String reason;
        if (inventoryUnknown) {
            safe = false;
            reason = "deployed inventory unknown (unreadable JARs or unknown --add-plugin args): fail-closed";
        } else if (anyProtected) {
            safe = false;
            reason = "protected/unintegrated plugin deployed or loaded: standalone fallback forbidden";
        } else {
            safe = true;
            reason = "all protected plugins NOT_INSTALLED by inventory and plugin manager";
        }
        Decision result = new Decision(safe, corePresent, anyProtected, inventoryUnknown, reason);
        this.decision = result;
        return result;
    }

    public static Decision evaluateStatic(
            QolStandaloneInventoryScanner.Inventory inventory, Collection<String> loadedPluginNames) {
        return new QolStandaloneGuard().evaluate(inventory, loadedPluginNames);
    }

    public Decision decision() {
        return decision;
    }

    public boolean isStandaloneSafe() {
        return decision.standaloneSafe();
    }

    public boolean corePresent() {
        return decision.coreDeployedOrLoaded();
    }

    private static Set<String> allGuardedNames() {
        Set<String> all = new LinkedHashSet<>();
        for (String name : PROTECTED_SOFTDEPEND_NAMES) {
            all.add(normalize(name));
        }
        for (String name : UNINTEGRATED_NAMES) {
            all.add(normalize(name));
        }
        return all;
    }

    private static boolean containsAny(Set<String> haystackNormalized, Set<String> needlesNormalized) {
        for (String needle : needlesNormalized) {
            if (haystackNormalized.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> normalizeAll(Collection<String> names) {
        Set<String> out = new LinkedHashSet<>();
        if (names != null) {
            for (String name : names) {
                if (name != null && !name.isBlank()) {
                    out.add(normalize(name));
                }
            }
        }
        return out;
    }

    static String normalize(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }
}
