package dev.fugu.discord.hub.presence;

import dev.fugu.discord.hub.chat.JdaEmojiCatalogLoader;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Best-effort Discord online status, username, roles, and link lookup via DiscordSRV/JDA reflection. */
public final class DiscordSrvPresenceLookup {
    private static final Pattern SNOWFLAKE_PATTERN = Pattern.compile("^\\d{17,20}$");

    @FunctionalInterface
    interface PluginSupplier {
        Object get() throws ReflectiveOperationException;
    }

    private final Logger logger;
    private final PluginSupplier pluginSupplier;

    public DiscordSrvPresenceLookup(Logger logger) {
        this(logger, DiscordSrvPresenceLookup::resolveDiscordSrvPlugin);
    }

    DiscordSrvPresenceLookup(Logger logger, PluginSupplier pluginSupplier) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.pluginSupplier = Objects.requireNonNull(pluginSupplier, "pluginSupplier");
    }

    public Optional<PresenceBridge.DiscordPresence> lookup(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        String id = discordUserId.strip();
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Optional.empty();
            }
            Object jda = invokeNoArg(plugin, "getJda");
            if (jda == null) {
                return Optional.empty();
            }
            Object user = userById(jda, id);
            Object guild = invokeNoArg(plugin, "getMainGuild");
            if (guild == null) {
                if (user == null) {
                    return Optional.empty();
                }
                Object mutual = invokeNoArg(user, "getMutualGuilds");
                if (!(mutual instanceof java.util.List<?> list) || list.isEmpty()) {
                    return Optional.of(PresenceBridge.DiscordPresence.OFFLINE);
                }
                guild = list.get(0);
            }
            Object member = findMember(guild, user, id);
            if (member == null) {
                return Optional.of(PresenceBridge.DiscordPresence.OFFLINE);
            }
            Object status = invokeNoArg(member, "getOnlineStatus");
            String name = String.valueOf(status);
            // JDA OnlineStatus enum names: ONLINE, IDLE, DO_NOT_DISTURB, INVISIBLE, OFFLINE
            if ("INVISIBLE".equalsIgnoreCase(name) || "OFFLINE".equalsIgnoreCase(name)) {
                return Optional.of(PresenceBridge.DiscordPresence.OFFLINE);
            }
            if ("DO_NOT_DISTURB".equalsIgnoreCase(name)) {
                return Optional.of(PresenceBridge.DiscordPresence.DND);
            }
            return Optional.of(PresenceBridge.parse(name));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("presence lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public Optional<String> lookupUsername(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        String id = discordUserId.strip();
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Optional.empty();
            }
            Object jda = invokeNoArg(plugin, "getJda");
            if (jda == null) {
                return Optional.empty();
            }
            Object user = userById(jda, id);
            if (user == null) {
                return Optional.empty();
            }
            return extractNonSnowflakeName(invokeNoArgOptional(user, "getName"));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("username lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public Optional<String> lookupDisplayName(String discordUserId) {
        return lookupDisplayName(discordUserId, "");
    }

    public Optional<String> lookupDisplayName(String discordUserId, String targetGuildId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        String id = discordUserId.strip();
        String pinned = targetGuildId == null ? "" : targetGuildId.strip();
        if (!pinned.isEmpty() && !isValidGuildSnowflake(pinned)) {
            return Optional.empty();
        }
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Optional.empty();
            }
            Object jda = invokeNoArg(plugin, "getJda");
            if (jda == null) {
                return Optional.empty();
            }
            Object user = userById(jda, id);
            Object guild = resolveTargetGuild(plugin, jda, pinned);
            if (guild != null) {
                Object member = findMember(guild, user, id);
                if (member != null) {
                    Optional<String> effective =
                            extractNonSnowflakeName(invokeNoArgOptional(member, "getEffectiveName"));
                    if (effective.isPresent()) {
                        return effective;
                    }
                }
            }
            if (user == null) {
                return Optional.empty();
            }
            Optional<String> userEffective =
                    extractNonSnowflakeName(invokeNoArgOptional(user, "getEffectiveName"));
            if (userEffective.isPresent()) {
                return userEffective;
            }
            Optional<String> userDisplay =
                    extractNonSnowflakeName(invokeNoArgOptional(user, "getDisplayName"));
            if (userDisplay.isPresent()) {
                return userDisplay;
            }
            return extractNonSnowflakeName(invokeNoArgOptional(user, "getName"));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("display name lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /**
     * Checks whether {@code discordUserId} is currently a member of {@code targetGuildId} (or
     * DiscordSRV's main guild when blank).
     *
     * @return {@code Optional.empty()} when DiscordSRV/JDA/target guild is unavailable or malformed
     *     (fail-closed {@code UNAVAILABLE}), {@code Optional.of(true)} when present in guild, or
     *     {@code Optional.of(false)} when not a member
     */
    public Optional<Boolean> checkGuildMembership(String discordUserId, String targetGuildId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        String id = discordUserId.strip();
        if (!isSnowflake(id)) {
            return Optional.empty();
        }
        String pinned = targetGuildId == null ? "" : targetGuildId.strip();
        if (!pinned.isEmpty() && !isValidGuildSnowflake(pinned)) {
            return Optional.empty();
        }
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Optional.empty();
            }
            Object jda = invokeNoArg(plugin, "getJda");
            if (!isJdaReady(jda)) {
                return Optional.empty();
            }
            Object guild = resolveTargetGuild(plugin, jda, pinned);
            if (!isGuildLoaded(guild)) {
                return Optional.empty();
            }
            Object user = userById(jda, id);
            Object member = findMember(guild, user, id);
            return Optional.of(member != null);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("guild membership lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /**
     * Checks whether {@code discordUserId} is currently timed out in {@code targetGuildId} (or
     * DiscordSRV's main guild when blank).
     *
     * <p>Prefers JDA {@code Member#isTimedOut()} and falls back to comparing {@code
     * getTimeOutEnd()} against the current instant. Never logs the raw snowflake.
     *
     * @return {@code Optional.empty()} when DiscordSRV/JDA/the target guild is unavailable or
     *     malformed (fail-closed {@code UNAVAILABLE}), {@code Optional.of(true)} when the member
     *     is currently timed out, or {@code Optional.of(false)} when not timed out (including a
     *     loaded guild where the user is not a member)
     */
    public Optional<Boolean> checkMemberTimedOut(String discordUserId, String targetGuildId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        String id = discordUserId.strip();
        if (!isSnowflake(id)) {
            return Optional.empty();
        }
        String pinned = targetGuildId == null ? "" : targetGuildId.strip();
        if (!pinned.isEmpty() && !isValidGuildSnowflake(pinned)) {
            return Optional.empty();
        }
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Optional.empty();
            }
            Object jda = invokeNoArg(plugin, "getJda");
            if (!isJdaReady(jda)) {
                return Optional.empty();
            }
            Object guild = resolveTargetGuild(plugin, jda, pinned);
            if (!isGuildLoaded(guild)) {
                return Optional.empty();
            }
            Object user = userById(jda, id);
            Object member = findMember(guild, user, id);
            if (member == null) {
                return Optional.of(false);
            }
            boolean hasIsTimedOut = hasNoArgMethod(member, "isTimedOut");
            if (hasIsTimedOut) {
                Object timedOut = invokeNoArgOptional(member, "isTimedOut");
                if (timedOut instanceof Boolean timedOutFlag) {
                    return Optional.of(timedOutFlag);
                }
            }
            boolean hasTimeOutEnd = hasNoArgMethod(member, "getTimeOutEnd");
            boolean hasTimeoutEnd = hasNoArgMethod(member, "getTimeoutEnd");
            if (!hasTimeOutEnd && !hasTimeoutEnd) {
                // isTimedOut() was absent, or present but returned null/a non-Boolean above:
                // no usable timeout API remains, so this is UNAVAILABLE (empty), distinct from
                // a present-but-null timeout end (interpreted as "not timed out" below).
                return Optional.empty();
            }
            Object timeoutEnd =
                    hasTimeOutEnd
                            ? invokeNoArgOptional(member, "getTimeOutEnd")
                            : invokeNoArgOptional(member, "getTimeoutEnd");
            return interpretTimeoutEnd(timeoutEnd);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("member timeout check failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static Optional<Boolean> interpretTimeoutEnd(Object timeoutEnd) {
        if (timeoutEnd == null) {
            return Optional.of(false);
        }
        java.time.Instant now = java.time.Instant.now();
        if (timeoutEnd instanceof java.time.OffsetDateTime offsetEnd) {
            return Optional.of(offsetEnd.toInstant().isAfter(now));
        }
        if (timeoutEnd instanceof java.time.Instant instantEnd) {
            return Optional.of(instantEnd.isAfter(now));
        }
        if (timeoutEnd instanceof java.util.Date dateEnd) {
            return Optional.of(dateEnd.getTime() > System.currentTimeMillis());
        }
        if (timeoutEnd instanceof Number epochMillis) {
            return Optional.of(epochMillis.longValue() > System.currentTimeMillis());
        }
        try {
            return Optional.of(
                    java.time.OffsetDateTime.parse(timeoutEnd.toString().strip())
                            .toInstant()
                            .isAfter(now));
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    public Optional<String> lookupMainGuildId() {
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Optional.empty();
            }
            Object guild = invokeNoArg(plugin, "getMainGuild");
            if (guild == null) {
                return Optional.empty();
            }
            Object rawId = invokeNoArgOptional(guild, "getId");
            if (rawId instanceof String id && isValidGuildSnowflake(id.strip())) {
                return Optional.of(id.strip());
            }
            return Optional.empty();
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("main guild id lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public Set<String> lookupMemberRoleIds(String discordUserId) {
        return lookupMemberRoleIds(discordUserId, "");
    }

    public Set<String> lookupMemberRoleIds(String discordUserId, String targetGuildId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Set.of();
        }
        String id = discordUserId.strip();
        String pinned = targetGuildId == null ? "" : targetGuildId.strip();
        if (!pinned.isEmpty() && !isValidGuildSnowflake(pinned)) {
            return Set.of();
        }
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Set.of();
            }
            Object jda = invokeNoArg(plugin, "getJda");
            Object guild = resolveTargetGuild(plugin, jda, pinned);
            if (guild == null) {
                return Set.of();
            }
            Object user = jda == null ? null : userById(jda, id);
            Object member = findMember(guild, user, id);
            if (member == null) {
                return Set.of();
            }
            Object rolesObj = invokeNoArg(member, "getRoles");
            if (!(rolesObj instanceof Iterable<?> roles)) {
                return Set.of();
            }
            LinkedHashSet<String> ids = new LinkedHashSet<>();
            for (Object role : roles) {
                if (role == null) {
                    continue;
                }
                Object roleId = invokeNoArg(role, "getId");
                if (roleId instanceof String str && !str.isBlank()) {
                    ids.add(str.strip());
                }
            }
            return Set.copyOf(ids);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("role lookup failed: " + ex.getClass().getSimpleName());
            return Set.of();
        }
    }

    public Optional<UUID> lookupMinecraftUuid(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        String id = discordUserId.strip();
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Optional.empty();
            }
            Object alm = invokeNoArg(plugin, "getAccountLinkManager");
            if (alm == null) {
                return Optional.empty();
            }
            Object uuidObj = alm.getClass().getMethod("getUuid", String.class).invoke(alm, id);
            if (uuidObj instanceof UUID uuid) {
                return Optional.of(uuid);
            }
            if (uuidObj instanceof String raw && !raw.isBlank()) {
                try {
                    return Optional.of(UUID.fromString(raw.strip()));
                } catch (IllegalArgumentException ignored) {
                    return Optional.empty();
                }
            }
            return Optional.empty();
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("minecraft uuid lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static Object resolveDiscordSrvPlugin() throws ReflectiveOperationException {
        Class<?> api = Class.forName("github.scarsz.discordsrv.DiscordSRV");
        return api.getMethod("getPlugin").invoke(null);
    }

    private static Object invokeNoArg(Object target, String methodName)
            throws ReflectiveOperationException {
        return target.getClass().getMethod(methodName).invoke(target);
    }

    private static boolean hasNoArgMethod(Object target, String methodName) {
        try {
            target.getClass().getMethod(methodName);
            return true;
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }

    private static Object invokeNoArgOptional(Object target, String methodName)
            throws ReflectiveOperationException {
        try {
            return target.getClass().getMethod(methodName).invoke(target);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static Object resolveTargetGuild(Object plugin, Object jda, String pinnedGuildId)
            throws ReflectiveOperationException {
        if (!pinnedGuildId.isEmpty()) {
            if (jda == null) {
                return null;
            }
            return JdaEmojiCatalogLoader.resolveGuildById(jda, pinnedGuildId);
        }
        return invokeNoArg(plugin, "getMainGuild");
    }

    private static boolean isJdaReady(Object jda) throws ReflectiveOperationException {
        if (jda == null) {
            return false;
        }
        try {
            Object status = jda.getClass().getMethod("getStatus").invoke(jda);
            if (status == null) {
                return false;
            }
            return "CONNECTED".equalsIgnoreCase(String.valueOf(status));
        } catch (NoSuchMethodException ignored) {
            return true;
        }
    }

    private static boolean isGuildLoaded(Object guild) throws ReflectiveOperationException {
        if (guild == null) {
            return false;
        }
        Object loaded = invokeNoArgOptional(guild, "isLoaded");
        return !(loaded instanceof Boolean b) || b;
    }

    private static Optional<String> extractNonSnowflakeName(Object rawName) {
        if (!(rawName instanceof String name)) {
            return Optional.empty();
        }
        String trimmed = name.strip();
        if (trimmed.isEmpty() || isSnowflake(trimmed)) {
            return Optional.empty();
        }
        return Optional.of(trimmed);
    }

    private static Object userById(Object jda, String discordUserId)
            throws ReflectiveOperationException {
        try {
            Object user =
                    jda.getClass()
                            .getMethod("getUserById", String.class)
                            .invoke(jda, discordUserId);
            if (user != null) {
                return user;
            }
        } catch (NoSuchMethodException ignored) {
            // Try long overload below.
        }
        try {
            return jda.getClass()
                    .getMethod("getUserById", long.class)
                    .invoke(jda, Long.parseLong(discordUserId));
        } catch (NoSuchMethodException | NumberFormatException ignored) {
            return null;
        }
    }

    private static Object findMember(Object guild, Object user, String discordUserId)
            throws ReflectiveOperationException {
        if (user != null) {
            Method byUser = findSingleArgMethod(guild.getClass(), "getMember", user.getClass());
            if (byUser != null) {
                Object member = byUser.invoke(guild, user);
                if (member != null) {
                    return member;
                }
            }
        }
        try {
            Object member =
                    guild.getClass()
                            .getMethod("getMemberById", String.class)
                            .invoke(guild, discordUserId);
            if (member != null) {
                return member;
            }
        } catch (NoSuchMethodException ignored) {
            // Try long overload below.
        }
        try {
            return guild.getClass()
                    .getMethod("getMemberById", long.class)
                    .invoke(guild, Long.parseLong(discordUserId));
        } catch (NoSuchMethodException | NumberFormatException ignored) {
            return null;
        }
    }

    private static Method findSingleArgMethod(Class<?> target, String name, Class<?> argType) {
        for (Method method : target.getMethods()) {
            if (method.getName().equals(name)
                    && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].isAssignableFrom(argType)) {
                return method;
            }
        }
        return null;
    }

    static boolean isValidGuildSnowflake(String id) {
        return JdaEmojiCatalogLoader.isValidGuildSnowflake(id);
    }

    static boolean isSnowflake(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.strip();
        if (!SNOWFLAKE_PATTERN.matcher(trimmed).matches()) {
            return false;
        }
        try {
            Long.parseUnsignedLong(trimmed);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }
}
