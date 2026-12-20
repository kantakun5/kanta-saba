package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Q-23 InspectStickBridge (B-243a §3.1): issues a CoreProtect inspection stick only when
 * CoreProtect is present, enabled, and its API answers a probe (reflection only, no compile-time
 * dependency; {@code LinkageError}/exceptions isolate to UNKNOWN and issue nothing). Authorization
 * is checked at both issuance and use: permission, feature enabled, non-excluded world, live
 * CoreProtect API, and an SPI {@code PROVEN_UNOWNED} answer for the target cell. When CoreProtect
 * is not installed the player gets guidance only and no item is ever created.
 */
public final class InspectStickBridgeFeature implements Listener {

    public static final String PERMISSION = "fugu.qol.inspectstick";
    public static final String INSPECT_PDC_VALUE = "1";

    public enum Availability {
        AVAILABLE,
        NOT_INSTALLED,
        UNKNOWN
    }

    /** Pure availability decision from the three probe facts. */
    public static Availability evaluate(boolean pluginPresent, boolean pluginEnabled, boolean apiReachable) {
        if (!pluginPresent) {
            return Availability.NOT_INSTALLED;
        }
        if (pluginEnabled && apiReachable) {
            return Availability.AVAILABLE;
        }
        return Availability.UNKNOWN;
    }

    /** Pure authorization: AVAILABLE + permission + feature/world gates must all hold. */
    public static boolean isAuthorized(
            Availability availability, boolean hasPermission, boolean featureActive, boolean spiProvenUnowned) {
        return availability == Availability.AVAILABLE && hasPermission && featureActive && spiProvenUnowned;
    }

    /** True when the PDC snapshot carries our inspect-stick marker. */
    public static boolean isInspectStick(Map<String, String> pdcValues) {
        return pdcValues != null && INSPECT_PDC_VALUE.equals(pdcValues.get("fuguqol:inspect_stick"));
    }

    /** Maximum history lines displayed for one lookup (chat-flood guard). */
    public static final int MAX_LOOKUP_LINES = 20;

    /**
     * Pure renderer for a reflective CoreProtect lookup result: {@code null} -> empty, a List /
     * array is flattened row-wise (String[] rows join with {@code " | "}), scalars stringify.
     * Capped at {@code maxLines}.
     */
    public static List<String> summarizeLookupResult(Object result, int maxLines) {
        List<String> out = new ArrayList<>();
        if (result == null || maxLines <= 0) {
            return out;
        }
        collectLookupLines(result, out, maxLines);
        return out;
    }

    private static final DateTimeFormatter LOOKUP_TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

    /**
     * CoreProtect 25.0 aware renderer: when {@code api} exposes {@code parseResult(String[])},
     * each {@code String[]} row is parsed reflectively and rendered as
     * {@code "<yyyy-MM-dd HH:mm:ss> | <player> | <action> | <type>"} (rolled-back rows gain a
     * trailing {@code " [RB]"}). Any reflective failure, a missing parsed getter value, or a
     * non-{@code String[]} element falls back to the legacy {@link #summarizeLookupResult(Object,
     * int)} flattening for that element. Capped at {@code maxLines}.
     */
    static List<String> summarizeLookupResult(Object api, Object result, int maxLines) {
        List<String> out = new ArrayList<>();
        if (result == null || maxLines <= 0) {
            return out;
        }
        Method parseResult = null;
        if (api != null) {
            try {
                parseResult = api.getClass().getMethod("parseResult", String[].class);
            } catch (Throwable ex) {
                parseResult = null;
            }
        }
        if (parseResult == null) {
            return summarizeLookupResult(result, maxLines);
        }
        collectParsedLookupLines(api, parseResult, result, out, maxLines);
        return out;
    }

    private static void collectParsedLookupLines(
            Object api, Method parseResult, Object value, List<String> out, int maxLines) {
        if (value == null || out.size() >= maxLines) {
            return;
        }
        if (value instanceof String[] row) {
            String formatted = formatParsedLookupRow(api, parseResult, row);
            if (formatted != null) {
                out.add(formatted);
            } else {
                // Fallback for this row only: legacy scalar flattening joins with " | ".
                collectLookupLines(row, out, maxLines);
            }
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            for (Object element : iterable) {
                collectParsedLookupLines(api, parseResult, element, out, maxLines);
                if (out.size() >= maxLines) {
                    return;
                }
            }
            return;
        }
        Class<?> type = value.getClass();
        if (type.isArray()) {
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                collectParsedLookupLines(api, parseResult, Array.get(value, i), out, maxLines);
                if (out.size() >= maxLines) {
                    return;
                }
            }
            return;
        }
        collectLookupLines(value, out, maxLines);
    }

    private static String formatParsedLookupRow(Object api, Method parseResult, String[] row) {
        try {
            Object parsed = parseResult.invoke(api, new Object[] {row});
            if (parsed == null) {
                return null;
            }
            if (parsed instanceof String text) {
                return text;
            }
            if (parsed instanceof String[] parts) {
                return String.join(" | ", Arrays.copyOf(parts, parts.length));
            }
            Object timestamp = invokeParsedGetter(parsed, "getTimestamp");
            if (timestamp == null && !hasParsedGetter(parsed, "getTimestamp")) {
                timestamp = invokeParsedGetter(parsed, "getTime");
            }
            String player = stringOrEmpty(invokeParsedGetter(parsed, "getPlayer"));
            String action = stringOrEmpty(invokeParsedGetter(parsed, "getActionString"));
            String type = stringOrEmpty(invokeParsedGetter(parsed, "getType"));
            boolean rolledBack = Boolean.TRUE.equals(invokeParsedGetter(parsed, "isRolledBack"));
            StringBuilder sb = new StringBuilder();
            sb.append(formatLookupTimestamp(timestamp));
            sb.append(" | ").append(player);
            sb.append(" | ").append(action);
            sb.append(" | ").append(type);
            if (rolledBack) {
                sb.append(" [RB]");
            }
            return sb.toString();
        } catch (Throwable ex) {
            return null;
        }
    }

    private static boolean hasParsedGetter(Object parsed, String name) {
        try {
            parsed.getClass().getMethod(name);
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    private static Object invokeParsedGetter(Object parsed, String name) {
        try {
            Method method = parsed.getClass().getMethod(name);
            return method.invoke(parsed);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static String stringOrEmpty(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String formatLookupTimestamp(Object timestamp) {
        if (timestamp == null) {
            return "";
        }
        if (timestamp instanceof String text) {
            String trimmed = text.strip();
            if (trimmed.isEmpty()) {
                return "";
            }
            try {
                long numeric = Long.parseLong(trimmed);
                return formatLookupTimestamp(numeric);
            } catch (NumberFormatException ex) {
                return trimmed;
            }
        }
        if (timestamp instanceof Number number) {
            long value = number.longValue();
            // CoreProtect ParseResult#getTimestamp() is epoch-millis; getTime()/raw rows are
            // epoch-seconds. Values below 1e11 are seconds (millis for current dates are ~1e12).
            long millis = Math.abs(value) < 100_000_000_000L ? value * 1000L : value;
            try {
                LocalDateTime dateTime =
                        LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault());
                return LOOKUP_TIMESTAMP_FORMAT.format(dateTime);
            } catch (Throwable ex) {
                return String.valueOf(timestamp);
            }
        }
        if (timestamp instanceof Date date) {
            try {
                LocalDateTime dateTime =
                        LocalDateTime.ofInstant(date.toInstant(), ZoneId.systemDefault());
                return LOOKUP_TIMESTAMP_FORMAT.format(dateTime);
            } catch (Throwable ex) {
                return String.valueOf(timestamp);
            }
        }
        if (timestamp instanceof java.time.temporal.TemporalAccessor temporal) {
            try {
                return LOOKUP_TIMESTAMP_FORMAT.format(temporal);
            } catch (Throwable ex) {
                return String.valueOf(timestamp);
            }
        }
        return String.valueOf(timestamp);
    }

    private static void collectLookupLines(Object value, List<String> out, int maxLines) {
        if (value == null || out.size() >= maxLines) {
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            for (Object element : iterable) {
                collectLookupLines(element, out, maxLines);
                if (out.size() >= maxLines) {
                    return;
                }
            }
            return;
        }
        Class<?> type = value.getClass();
        if (type.isArray()) {
            int length = Array.getLength(value);
            boolean scalarRow = true;
            for (int i = 0; i < length; i++) {
                Object element = Array.get(value, i);
                if (element != null && !(element instanceof String)
                        && !(element instanceof Number) && !(element instanceof Boolean)) {
                    scalarRow = false;
                    break;
                }
            }
            if (scalarRow) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < length; i++) {
                    if (i > 0) {
                        sb.append(" | ");
                    }
                    Object element = Array.get(value, i);
                    sb.append(element == null ? "" : String.valueOf(element));
                }
                out.add(sb.toString());
            } else {
                for (int i = 0; i < length; i++) {
                    collectLookupLines(Array.get(value, i), out, maxLines);
                    if (out.size() >= maxLines) {
                        return;
                    }
                }
            }
            return;
        }
        out.add(String.valueOf(value));
    }

    private final Plugin plugin;
    private final Supplier<QolConfig> configSupplier;
    private final LightQolPorts.Ports ports;
    private final BooleanSupplier intakeOpenSupplier;
    private final NamespacedKey inspectKey;

    public InspectStickBridgeFeature(
            Plugin plugin, Supplier<QolConfig> configSupplier, LightQolPorts.Ports ports) {
        this(plugin, configSupplier, ports, () -> true);
    }

    /** Intake-supplying variant: issuance and use both require an open intake. */
    public InspectStickBridgeFeature(
            Plugin plugin,
            Supplier<QolConfig> configSupplier,
            LightQolPorts.Ports ports,
            BooleanSupplier intakeOpenSupplier) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.ports = ports == null ? LightQolPorts.Ports.FAIL_CLOSED : ports;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
        this.inspectKey = new NamespacedKey(plugin, "inspect_stick");
    }

    /** Live CoreProtect probe via reflection; never throws (LinkageError isolated). */
    public Availability probeCoreProtect() {
        Plugin coreProtect;
        try {
            coreProtect = Bukkit.getPluginManager().getPlugin("CoreProtect");
        } catch (RuntimeException | LinkageError ex) {
            return Availability.UNKNOWN;
        }
        if (coreProtect == null) {
            return Availability.NOT_INSTALLED;
        }
        boolean enabled;
        try {
            enabled = coreProtect.isEnabled();
        } catch (RuntimeException | LinkageError ex) {
            return Availability.UNKNOWN;
        }
        if (!enabled) {
            return Availability.UNKNOWN;
        }
        return evaluate(true, true, apiReachable(coreProtect));
    }

    private boolean apiReachable(Plugin coreProtect) {
        return probeApiObject(coreProtectApi(coreProtect));
    }

    /**
     * CoreProtect 25.0 probe: {@code boolean isEnabled()} is preferred. Only when it is absent
     * is {@code testAPI()} considered, and only when it returns {@code boolean}/{@code Boolean}
     * (CoreProtect 25.0's {@code void testAPI()} must never be invoked - it only prints to the
     * console - so a void-only API fails closed to {@code false}).
     */
    static boolean probeApiObject(Object api) {
        if (api == null) {
            return false;
        }
        try {
            Method isEnabled;
            try {
                isEnabled = api.getClass().getMethod("isEnabled");
            } catch (NoSuchMethodException ex) {
                isEnabled = null;
            }
            if (isEnabled != null) {
                Class<?> returnType = isEnabled.getReturnType();
                if (returnType == boolean.class || returnType == Boolean.class) {
                    return Boolean.TRUE.equals(isEnabled.invoke(api));
                }
                return false;
            }
            Method testApi;
            try {
                testApi = api.getClass().getMethod("testAPI");
            } catch (NoSuchMethodException ex) {
                return false;
            }
            Class<?> returnType = testApi.getReturnType();
            if (returnType == boolean.class || returnType == Boolean.class) {
                return Boolean.TRUE.equals(testApi.invoke(api));
            }
            return false;
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Reflective CoreProtect API handle (null when unavailable; LinkageError isolated). */
    private Object coreProtectApi(Plugin coreProtect) {
        try {
            Class<?> apiClass =
                    Class.forName("net.coreprotect.CoreProtectAPI", true, coreProtect.getClass().getClassLoader());
            Method getApi = coreProtect.getClass().getMethod("getAPI");
            Object api = getApi.invoke(coreProtect);
            if (api == null) {
                return null;
            }
            if (!apiClass.isInstance(api)) {
                // Fall back to the concrete API type returned by getAPI (same as probing).
                return api;
            }
            return api;
        } catch (LinkageError | ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * Real CoreProtect block-history lookup via reflection ({@code blockLookup}).
     *
     * @return rendered history lines (possibly empty), or {@code null} when CoreProtect is
     *     absent/unreachable or the reflective call fails — callers guide the player and
     *     isolate the failure instead of throwing.
     */
    List<String> lookupBlock(Block block) {
        if (block == null) {
            return null;
        }
        Plugin coreProtect;
        try {
            coreProtect = Bukkit.getPluginManager().getPlugin("CoreProtect");
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
        if (coreProtect == null) {
            return null;
        }
        boolean enabled;
        try {
            enabled = coreProtect.isEnabled();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
        if (!enabled) {
            return null;
        }
        Object api = coreProtectApi(coreProtect);
        if (api == null) {
            return null;
        }
        Method method = findBlockLookupMethod(api.getClass());
        if (method == null) {
            return null;
        }
        Object[] args = buildLookupArgs(method.getParameterTypes(), block);
        if (args == null) {
            return null;
        }
        Object result;
        try {
            result = method.invoke(api, args);
        } catch (LinkageError | ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
        return summarizeLookupResult(api, result, MAX_LOOKUP_LINES);
    }

    /**
     * CoreProtect 25.0 has both {@code blockLookup(Block, LookupOptions)} and
     * {@code blockLookup(Block, int)}; {@link Class#getMethods()} order must never let the
     * {@code LookupOptions} overload win (its args cannot be built here and would silently
     * null the lookup). The {@code (Block, int)} overload is therefore tried explicitly first.
     * Otherwise only overloads whose parameter types {@link #buildLookupArgs} supports are
     * considered, in {@code Block}-first/2-arg, {@code Block}-first, {@code Location}-first
     * priority.
     */
    static Method findBlockLookupMethod(Class<?> apiClass) {
        if (apiClass == null) {
            return null;
        }
        try {
            return apiClass.getMethod("blockLookup", Block.class, int.class);
        } catch (Throwable ex) {
            // Fall through to the prioritized scan below.
        }
        Method blockTwoArgs = null;
        Method blockFirst = null;
        Method locationFirst = null;
        for (Method method : apiClass.getMethods()) {
            if (!"blockLookup".equals(method.getName()) || method.getParameterCount() == 0) {
                continue;
            }
            if (!supportsLookupArgs(method.getParameterTypes())) {
                continue;
            }
            Class<?> first = method.getParameterTypes()[0];
            if (first == Block.class) {
                if (method.getParameterCount() == 2 && blockTwoArgs == null) {
                    blockTwoArgs = method;
                } else if (blockFirst == null) {
                    blockFirst = method;
                }
            } else if (first == org.bukkit.Location.class && locationFirst == null) {
                locationFirst = method;
            }
        }
        if (blockTwoArgs != null) {
            return blockTwoArgs;
        }
        if (blockFirst != null) {
            return blockFirst;
        }
        return locationFirst;
    }

    private static boolean supportsLookupArgs(Class<?>[] parameterTypes) {
        for (Class<?> type : parameterTypes) {
            if (type != Block.class
                    && type != org.bukkit.Location.class
                    && type != int.class
                    && type != Integer.class
                    && type != long.class
                    && type != Long.class
                    && type != boolean.class
                    && type != Boolean.class) {
                return false;
            }
        }
        return true;
    }

    static Object[] buildLookupArgs(Class<?>[] parameterTypes, Block block) {
        Object[] args = new Object[parameterTypes.length];
        for (int i = 0; i < parameterTypes.length; i++) {
            Class<?> type = parameterTypes[i];
            if (type == Block.class) {
                args[i] = block;
            } else if (type == org.bukkit.Location.class) {
                args[i] = block.getLocation();
            } else if (type == long.class || type == Long.class) {
                args[i] = 0L; // lookup time window start (API-specific overload semantics)
            } else if (type == int.class || type == Integer.class) {
                args[i] = 0;
            } else if (type == boolean.class || type == Boolean.class) {
                args[i] = Boolean.FALSE;
            } else {
                return null; // unsupported overload shape: refuse rather than guess
            }
        }
        return args;
    }

    /**
     * Issuance-time authorization plus item creation. Returns {@code true} when a stick was given
     * to the player; otherwise sends guidance and gives nothing.
     */
    public boolean issueStick(Player player) {
        if (player == null) {
            return false;
        }
        boolean featureActive = LightFeatureSupport.isActive(
                configSupplier, null, QolConfig.Feature.Q23_INSPECT_STICK_BRIDGE, null,
                player.getWorld().getName(), intakeOpenSupplier);
        boolean hasPermission = player.isOp() || player.hasPermission(PERMISSION);
        Availability availability = probeCoreProtect();
        if (availability == Availability.NOT_INSTALLED) {
            player.sendMessage("§cCoreProtect が導入されていないため、調査棒を発行できません。");
            return false;
        }
        boolean spiOk = isSpiProvenUnowned(player.getLocation().getBlock());
        if (!isAuthorized(availability, hasPermission, featureActive, spiOk)) {
            player.sendMessage("§c調査棒の発行条件を満たしていません (権限/CoreProtect/SPI 確認)。");
            return false;
        }
        ItemStack stick = new ItemStack(Material.STICK);
        try {
            stick.editMeta(
                    meta -> {
                        meta.setDisplayName("§e調査ログ棒");
                        meta.getPersistentDataContainer().set(inspectKey, PersistentDataType.STRING, INSPECT_PDC_VALUE);
                    });
        } catch (RuntimeException ex) {
            player.sendMessage("§c調査棒の作成に失敗しました。");
            return false;
        }
        try {
            java.util.Map<Integer, ItemStack> leftover = player.getInventory().addItem(stick);
            for (ItemStack drop : leftover.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), drop);
            }
        } catch (RuntimeException ex) {
            return false;
        }
        player.sendMessage("§a調査棒を発行しました。ブロックを左クリックすると履歴を確認できます (CoreProtect)。");
        return true;
    }

    /** Use-time authorization: our stick in hand + left-click; re-probes everything live. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.LEFT_CLICK_BLOCK && event.getAction() != Action.LEFT_CLICK_AIR) {
            return;
        }
        ItemStack held = event.getItem();
        if (!hasInspectMarker(held)) {
            return;
        }
        Player player = event.getPlayer();
        Block clicked = event.hasBlock() ? event.getClickedBlock() : null;
        if (!currentlyAuthorized(player, clicked)) {
            event.setCancelled(true);
            player.sendMessage("§c現在この調査棒を使用する権限・条件がありません。");
            return;
        }
        // Authorized click: perform the real CoreProtect lookup ourselves and display it.
        // (Our marker stick is not a CoreProtect inspect stick, so leaving the event to
        // CoreProtect would inspect nothing.) Any failure is guided + isolated, never thrown.
        event.setCancelled(true);
        if (clicked == null) {
            player.sendMessage("§eブロックを左クリックすると履歴を確認できます。");
            return;
        }
        List<String> lines;
        try {
            lines = lookupBlock(clicked);
        } catch (RuntimeException | LinkageError ex) {
            lines = null;
        }
        if (lines == null) {
            player.sendMessage("§cCoreProtect の履歴照会に失敗しました (未導入/利用不可)。管理者へ連絡してください。");
        } else if (lines.isEmpty()) {
            player.sendMessage("§eこのブロックの履歴はありませんでした。");
        } else {
            player.sendMessage("§aCoreProtect 履歴 (" + lines.size() + "件):");
            for (String line : lines) {
                player.sendMessage("§7" + line);
            }
        }
    }

    private boolean currentlyAuthorized(Player player, Block clicked) {
        boolean featureActive = LightFeatureSupport.isActive(
                configSupplier, null, QolConfig.Feature.Q23_INSPECT_STICK_BRIDGE, null,
                player.getWorld().getName(), intakeOpenSupplier);
        boolean hasPermission = player.isOp() || player.hasPermission(PERMISSION);
        Block target = clicked == null ? player.getLocation().getBlock() : clicked;
        return isAuthorized(probeCoreProtect(), hasPermission, featureActive, isSpiProvenUnowned(target));
    }

    private boolean isSpiProvenUnowned(Block block) {
        if (block == null) {
            return false;
        }
        try {
            return ports
                    .protection()
                    .queryBlock(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ())
                    .isProvenUnowned();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private boolean hasInspectMarker(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return false;
        }
        try {
            ItemMeta meta = item.getItemMeta();
            return meta != null
                    && INSPECT_PDC_VALUE.equals(
                            meta.getPersistentDataContainer().get(inspectKey, PersistentDataType.STRING));
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
