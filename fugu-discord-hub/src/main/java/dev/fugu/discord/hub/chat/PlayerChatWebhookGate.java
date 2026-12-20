package dev.fugu.discord.hub.chat;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * B-306 send-out gate for player-chat Webhook delivery.
 *
 * <p>Pure evaluation ({@link #evaluate}) plus a reflection adapter that reads the live
 * DiscordSRV/JDA environment per message. Fail-closed: anything unconfirmed denies, with no
 * fallback to bot mode or another destination. Decisions carry only fixed reason codes, so logs
 * built from them never contain ids, message bodies, or exception details.
 */
public final class PlayerChatWebhookGate {
    public static final String EXPECTED_FORMAT = "%message%";
    public static final String EXPECTED_USERNAME_FORMAT = "%username%";
    public static final String EXPECTED_AVATAR_URL = "https://crafthead.net/helm/{username}/{size}";

    private static final Pattern SNOWFLAKE = Pattern.compile("^[0-9]{17,20}$");
    private static final String ZWSP = "\u200B";
    private static final Pattern MENTION_OPEN = Pattern.compile("<@(?!" + ZWSP + ")");
    private static final Pattern MENTION_EVERYONE = Pattern.compile("@everyone");
    private static final Pattern MENTION_HERE = Pattern.compile("@here");

    /** Live inputs evaluated per message. */
    public record Settings(
            boolean webhookDelivery,
            String format,
            String usernameFormat,
            boolean usernameFromDiscord,
            boolean avatarFromDiscord,
            String avatarUrl,
            String approvedGuildId,
            String approvedChannelId,
            String resolvedChannelId,
            String resolvedGuildId,
            boolean canTalk,
            boolean canManageWebhooks) {}

    /** Fixed deny/non-intervention codes. Only these names are ever logged. */
    public enum DenyReason {
        NOT_WEBHOOK_MODE,
        APPROVAL_MISSING,
        APPROVAL_INVALID,
        DISCORD_CONFIG_MISMATCH,
        DESTINATION_UNRESOLVED,
        DESTINATION_MISMATCH,
        GUILD_MISMATCH,
        PERMISSION_DENIED,
        PERMISSION_UNKNOWN,
        GATE_UNCONFIRMED
    }

    /** Gate verdict. {@code reason} is {@code null} only when allowed while gate-active. */
    public record Decision(boolean allow, boolean gateActive, DenyReason reason) {
        /** Fixed log line for a denial; never contains ids, bodies, or exception detail. */
        public String denyLogLine() {
            return reason == null ? "" : "webhook chat gate denied: " + reason.name();
        }
    }

    private PlayerChatWebhookGate() {}

    private static Decision deny(DenyReason reason) {
        return new Decision(false, true, reason);
    }

    /**
     * Pure verdict. {@code webhookDelivery == false} is the only non-intervention case
     * ({@code allow=true, gateActive=false}); every other failure denies fail-closed.
     */
    public static Decision evaluate(Settings settings) {
        if (settings == null) {
            return deny(DenyReason.GATE_UNCONFIRMED);
        }
        if (!settings.webhookDelivery()) {
            return new Decision(true, false, DenyReason.NOT_WEBHOOK_MODE);
        }
        String guild = settings.approvedGuildId();
        String channel = settings.approvedChannelId();
        if (guild == null || guild.isBlank() || channel == null || channel.isBlank()) {
            return deny(DenyReason.APPROVAL_MISSING);
        }
        if (!SNOWFLAKE.matcher(guild).matches()
                || !SNOWFLAKE.matcher(channel).matches()
                || guild.equals(channel)) {
            return deny(DenyReason.APPROVAL_INVALID);
        }
        if (!EXPECTED_FORMAT.equals(settings.format())
                || !EXPECTED_USERNAME_FORMAT.equals(settings.usernameFormat())
                || settings.usernameFromDiscord()
                || settings.avatarFromDiscord()
                || !EXPECTED_AVATAR_URL.equals(settings.avatarUrl())) {
            return deny(DenyReason.DISCORD_CONFIG_MISMATCH);
        }
        String resolvedChannel = settings.resolvedChannelId();
        if (resolvedChannel == null || resolvedChannel.isBlank()) {
            return deny(DenyReason.DESTINATION_UNRESOLVED);
        }
        if (!channel.equals(resolvedChannel)) {
            return deny(DenyReason.DESTINATION_MISMATCH);
        }
        if (!guild.equals(settings.resolvedGuildId())) {
            return deny(DenyReason.GUILD_MISMATCH);
        }
        if (!settings.canTalk() || !settings.canManageWebhooks()) {
            return deny(DenyReason.PERMISSION_DENIED);
        }
        return new Decision(true, true, null);
    }

    /**
     * Neutralizes raw mass/user/role mentions for Webhook delivery by splitting them with a
     * zero-width space. Idempotent; plain text, unicode emoji, and custom emoji tags
     * ({@code <:name:id>}) are untouched.
     */
    public static String neutralizeMentions(String processed) {
        if (processed == null || processed.isBlank()) {
            return processed;
        }
        String result = MENTION_OPEN.matcher(processed).replaceAll(Matcher.quoteReplacement("<@" + ZWSP));
        result = MENTION_EVERYONE.matcher(result).replaceAll(Matcher.quoteReplacement("@" + ZWSP + "everyone"));
        result = MENTION_HERE.matcher(result).replaceAll(Matcher.quoteReplacement("@" + ZWSP + "here"));
        return result;
    }

    /**
     * Production adapter: loads DiscordSRV/JDA reflectively (live config read per message) and
     * delegates to {@link #evaluateResolved}. Any load/read failure is a fail-closed denial;
     * only an explicitly confirmed {@code Delivery=false} is non-intervention.
     */
    static Decision evaluateLive(
            String gameChannel,
            Supplier<String> approvedGuildId,
            Supplier<String> approvedChannelId) {
        Object config;
        Object plugin;
        try {
            Class<?> srv = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            config = srv.getMethod("config").invoke(null);
            plugin = srv.getMethod("getPlugin").invoke(null);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return deny(DenyReason.GATE_UNCONFIRMED);
        }
        Object permission = null;
        try {
            Class<?> permissionClass =
                    Class.forName("github.scarsz.discordsrv.dependencies.jda.api.Permission");
            permission = permissionClass.getField("MANAGE_WEBHOOKS").get(null);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            permission = null;
        }
        return evaluateResolved(
                config,
                plugin,
                gameChannel,
                safeGet(approvedGuildId),
                safeGet(approvedChannelId),
                permission);
    }

    private static String safeGet(Supplier<String> supplier) {
        if (supplier == null) {
            return null;
        }
        try {
            return supplier.get();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /**
     * Reflection seam over already-obtained DiscordSRV config/plugin objects (testable with
     * fakes; {@code manageWebhooksPermission} is the shaded-JDA Permission constant or a fake
     * sentinel). Unknown reads deny fail-closed.
     */
    static Decision evaluateResolved(
            Object config,
            Object plugin,
            String gameChannel,
            String approvedGuildId,
            String approvedChannelId,
            Object manageWebhooksPermission) {
        if (config == null) {
            return deny(DenyReason.GATE_UNCONFIRMED);
        }
        Boolean delivery = readBoolean(config, "Experiment_WebhookChatMessageDelivery");
        if (delivery == null) {
            return deny(DenyReason.GATE_UNCONFIRMED);
        }
        if (!delivery) {
            return new Decision(true, false, DenyReason.NOT_WEBHOOK_MODE);
        }
        Boolean usernameFromDiscord =
                readBoolean(config, "Experiment_WebhookChatMessageUsernameFromDiscord");
        Boolean avatarFromDiscord =
                readBoolean(config, "Experiment_WebhookChatMessageAvatarFromDiscord");
        if (usernameFromDiscord == null || avatarFromDiscord == null) {
            return deny(DenyReason.GATE_UNCONFIRMED);
        }
        String format = readString(config, "Experiment_WebhookChatMessageFormat");
        String usernameFormat = readString(config, "Experiment_WebhookChatMessageUsernameFormat");
        String avatarUrl = readString(config, "AvatarUrl");

        Object channel = resolveDestinationChannel(plugin, gameChannel);
        String resolvedChannelId = null;
        String resolvedGuildId = null;
        Boolean canTalk = null;
        Boolean canManage = null;
        boolean ready = false;
        if (channel != null) {
            resolvedChannelId = readStringNoArg(channel, "getId");
            Object guild = invokeNoArg(channel, "getGuild");
            if (guild != null) {
                resolvedGuildId = readStringNoArg(guild, "getId");
            }
            canTalk = invokeBooleanNoArg(channel, "canTalk");
            canManage = readCanManageWebhooks(guild, channel, manageWebhooksPermission);
            ready = isJdaReady(plugin);
        }
        Settings settings =
                new Settings(
                        true,
                        format,
                        usernameFormat,
                        usernameFromDiscord,
                        avatarFromDiscord,
                        avatarUrl,
                        approvedGuildId,
                        approvedChannelId,
                        resolvedChannelId,
                        resolvedGuildId,
                        Boolean.TRUE.equals(canTalk),
                        Boolean.TRUE.equals(canManage));
        Decision decision = evaluate(settings);
        boolean atPermissionStage =
                decision.allow()
                        ? decision.gateActive()
                        : decision.reason() == DenyReason.PERMISSION_DENIED;
        if (atPermissionStage) {
            if (!ready) {
                return deny(DenyReason.GATE_UNCONFIRMED);
            }
            if (canTalk == null || canManage == null) {
                return deny(DenyReason.PERMISSION_UNKNOWN);
            }
        }
        return decision;
    }

    private static Boolean readBoolean(Object config, String key) {
        Object result = invokeConfig(config, "getBoolean", key);
        return result instanceof Boolean b ? b : null;
    }

    private static String readString(Object config, String key) {
        Object result = invokeConfig(config, "getString", key);
        return result instanceof String s ? s : null;
    }

    private static Object invokeConfig(Object config, String method, String key) {
        try {
            return config.getClass().getMethod(method, String.class).invoke(config, key);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return null;
        }
    }

    private static Object resolveDestinationChannel(Object plugin, String gameChannel) {
        if (plugin == null || gameChannel == null) {
            return null;
        }
        try {
            return plugin.getClass()
                    .getMethod("getDestinationTextChannelForGameChannelName", String.class)
                    .invoke(plugin, gameChannel);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return null;
        }
    }

    private static Object invokeNoArg(Object target, String method) {
        if (target == null) {
            return null;
        }
        try {
            return target.getClass().getMethod(method).invoke(target);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return null;
        }
    }

    private static String readStringNoArg(Object target, String method) {
        Object result = invokeNoArg(target, method);
        if (result == null) {
            return null;
        }
        return result instanceof String s ? s : String.valueOf(result);
    }

    private static Boolean invokeBooleanNoArg(Object target, String method) {
        Object result = invokeNoArg(target, method);
        return result instanceof Boolean b ? b : null;
    }

    private static Boolean readCanManageWebhooks(Object guild, Object channel, Object permission) {
        if (guild == null || channel == null || permission == null) {
            return null;
        }
        Object member = invokeNoArg(guild, "getSelfMember");
        if (member == null) {
            return null;
        }
        // Prefer the channel-scoped overload (array varargs), then direct, then Collection.
        for (int rank = 0; rank < 3; rank++) {
            for (Method method : member.getClass().getMethods()) {
                if (!"hasPermission".equals(method.getName()) || method.getParameterCount() != 2) {
                    continue;
                }
                Class<?>[] types = method.getParameterTypes();
                if (!types[0].isInstance(channel)) {
                    continue;
                }
                Class<?> second = types[1];
                boolean arrayVariant = second.isArray() && second.getComponentType().isInstance(permission);
                boolean directVariant = !second.isArray() && second.isInstance(permission);
                boolean collectionVariant = Collection.class.isAssignableFrom(second);
                int candidateRank = arrayVariant ? 0 : directVariant ? 1 : collectionVariant ? 2 : -1;
                if (candidateRank != rank) {
                    continue;
                }
                try {
                    Object argument;
                    if (arrayVariant) {
                        argument = Array.newInstance(second.getComponentType(), 1);
                        Array.set((Object[]) argument, 0, permission);
                    } else if (collectionVariant) {
                        argument = List.of(permission);
                    } else {
                        argument = permission;
                    }
                    Object result = method.invoke(member, channel, argument);
                    return result instanceof Boolean b ? b : null;
                } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
                    // Try the next candidate overload before declaring the check unknown.
                }
            }
        }
        return null;
    }

    private static boolean isJdaReady(Object plugin) {
        if (plugin == null) {
            return false;
        }
        Object jda = invokeNoArg(plugin, "getJda");
        if (jda != null) {
            Object status = invokeNoArg(jda, "getStatus");
            if (status != null) {
                String name = status instanceof Enum<?> e ? e.name() : String.valueOf(status);
                if ("CONNECTED".equals(name)) {
                    return true;
                }
                if ("SHUTDOWN".equals(name) || "SHUTTING_DOWN".equals(name)) {
                    return false;
                }
            }
        }
        // Fallback mirroring DiscordSRV readiness (its own flag may precede the JDA status flip).
        try {
            Field field = findField(plugin.getClass(), "isReady");
            if (field != null) {
                Object value = field.get(plugin);
                return Boolean.TRUE.equals(value);
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return false;
        }
        return false;
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ex) {
                current = current.getSuperclass();
            } catch (RuntimeException | LinkageError ex) {
                return null;
            }
        }
        return null;
    }
}
