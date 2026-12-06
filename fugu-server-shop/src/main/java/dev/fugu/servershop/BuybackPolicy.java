package dev.fugu.servershop;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * B-132 buyback gate (EC-01). One policy for the server shop (GUI list, GUI inventory and
 * {@code /shop sell}) and the black market.
 *
 * <p>The policy is the jar resource {@link #RESOURCE}, which is copied from
 * {@code distribution/config/buyback-policy.yml} at build time (single source of truth).
 *
 * <p>Fail-closed: a missing, empty, unreadable or unknown-mode policy denies every sale. A valid
 * denylist denies only the listed materials, so unrelated items keep their current behaviour.
 *
 * <p>This class is duplicated in {@code fugu-villager-bridge} (same body, different package)
 * because the two plugins do not share a code module. Both unit tests read the same resource and
 * the same {@code conformance:} table, so a behaviour drift in one copy fails that module's test.
 */
public final class BuybackPolicy {
    public static final String RESOURCE = "buyback-policy.yml";

    private enum Mode {
        DENY,
        ALLOW
    }

    private final boolean failClosed;
    private final Mode mode;
    private final Set<String> denyExact;
    private final List<String> denySuffix;
    private final Set<String> allowExact;
    private final List<String> allowSuffix;

    private BuybackPolicy(
            boolean failClosed,
            Mode mode,
            Set<String> denyExact,
            List<String> denySuffix,
            Set<String> allowExact,
            List<String> allowSuffix) {
        this.failClosed = failClosed;
        this.mode = mode;
        this.denyExact = denyExact;
        this.denySuffix = denySuffix;
        this.allowExact = allowExact;
        this.allowSuffix = allowSuffix;
    }

    /** Denies every sale. Used for missing / empty / invalid policy. */
    public static BuybackPolicy failClosed() {
        return new BuybackPolicy(
                true, Mode.DENY, Set.of(), List.of(), Set.of(), List.of());
    }

    /** Reads {@link #RESOURCE} from the plugin jar. Null stream -> fail-closed. */
    public static BuybackPolicy load(InputStream in, Consumer<String> warn) {
        Consumer<String> log = warn == null ? message -> {} : warn;
        if (in == null) {
            log.accept("resource " + RESOURCE + " is missing; buyback is denied (fail-closed)");
            return failClosed();
        }
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return from(YamlConfiguration.loadConfiguration(reader), log);
        } catch (RuntimeException | java.io.IOException ex) {
            log.accept("cannot read " + RESOURCE + ": " + ex + "; buyback is denied (fail-closed)");
            return failClosed();
        }
    }

    /** Reads the policy from YAML text. Used by tests and by {@link #load(InputStream, Consumer)}. */
    public static BuybackPolicy parse(String yaml, Consumer<String> warn) {
        Consumer<String> log = warn == null ? message -> {} : warn;
        if (yaml == null || yaml.isBlank()) {
            log.accept("policy text is empty; buyback is denied (fail-closed)");
            return failClosed();
        }
        try {
            return from(YamlConfiguration.loadConfiguration(new StringReader(yaml)), log);
        } catch (RuntimeException ex) {
            log.accept("cannot parse policy: " + ex + "; buyback is denied (fail-closed)");
            return failClosed();
        }
    }

    private static BuybackPolicy from(YamlConfiguration yaml, Consumer<String> log) {
        String rawMode = yaml.getString("mode", "").trim().toLowerCase(Locale.ROOT);
        Mode mode;
        if ("denylist".equals(rawMode) || "deny".equals(rawMode)) {
            mode = Mode.DENY;
        } else if ("allowlist".equals(rawMode) || "allow".equals(rawMode)) {
            mode = Mode.ALLOW;
        } else {
            log.accept(
                    "mode must be denylist or allowlist but was '"
                            + rawMode
                            + "'; buyback is denied (fail-closed)");
            return failClosed();
        }

        Set<String> denyExact = normalizeAll(yaml.getStringList("deny-exact"));
        List<String> denySuffix = normalizeSuffixes(yaml.getStringList("deny-suffix"));
        Set<String> allowExact = normalizeAll(yaml.getStringList("allow-exact"));
        List<String> allowSuffix = normalizeSuffixes(yaml.getStringList("allow-suffix"));

        if (mode == Mode.DENY && denyExact.isEmpty() && denySuffix.isEmpty()) {
            log.accept("denylist is empty; buyback is denied (fail-closed)");
            return failClosed();
        }
        if (mode == Mode.ALLOW && allowExact.isEmpty() && allowSuffix.isEmpty()) {
            log.accept("allowlist is empty; buyback is denied (fail-closed)");
            return failClosed();
        }
        return new BuybackPolicy(
                false,
                mode,
                Set.copyOf(denyExact),
                List.copyOf(denySuffix),
                Set.copyOf(allowExact),
                List.copyOf(allowSuffix));
    }

    /**
     * True when the player may sell this material. Unknown / blank names are refused so a bug at
     * the call site cannot turn into a fail-open sale.
     */
    public boolean allows(String materialName) {
        if (failClosed || materialName == null) {
            return false;
        }
        String key = normalize(materialName);
        if (key.isEmpty()) {
            return false;
        }
        if (denyExact.contains(key) || endsWithAny(key, denySuffix)) {
            return false;
        }
        if (mode == Mode.ALLOW) {
            return allowExact.contains(key) || endsWithAny(key, allowSuffix);
        }
        return true;
    }

    public boolean denies(String materialName) {
        return !allows(materialName);
    }

    public boolean isFailClosed() {
        return failClosed;
    }

    /** Exact materials denied by the policy (empty when fail-closed). */
    public Set<String> denyExact() {
        return denyExact;
    }

    /** Suffix rules denied by the policy (empty when fail-closed). */
    public List<String> denySuffix() {
        return denySuffix;
    }

    /** One-line summary for the enable log. */
    public String describe() {
        if (failClosed) {
            return "mode=fail-closed (all buyback refused)";
        }
        return "mode="
                + (mode == Mode.DENY ? "denylist" : "allowlist")
                + " deny-exact="
                + denyExact.size()
                + " deny-suffix="
                + denySuffix.size()
                + " source=jar";
    }

    private static boolean endsWithAny(String key, List<String> suffixes) {
        for (String suffix : suffixes) {
            if (key.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> normalizeAll(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null) {
            return out;
        }
        for (String value : raw) {
            String normalized = normalize(value);
            if (!normalized.isEmpty()) {
                out.add(normalized);
            }
        }
        return out;
    }

    private static List<String> normalizeSuffixes(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String value : raw) {
            String normalized = normalize(value);
            if (!normalized.isEmpty()) {
                out.add(normalized);
            }
        }
        return out;
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }
}
