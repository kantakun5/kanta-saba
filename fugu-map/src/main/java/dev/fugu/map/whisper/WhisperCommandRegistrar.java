package dev.fugu.map.whisper;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Registers the unified whisper commands with priority through Paper's Lifecycle API
 * ({@code LifecycleEvents.COMMANDS} / Brigadier): {@code w} (aliases {@code msg}, {@code tell})
 * and {@code r} (alias {@code reply}). Target completion merges MC-online names with
 * authenticated web viewers; selectors are rejected by {@link UnifiedWhisperService}.
 *
 * <p>Messages are only ever {@link Component#text(String)}; command dispatch to the server
 * command map by string is never used. The whisper target/message pair is taken as a single
 * Brigadier {@code greedyString()} argument ({@code args}) and split by
 * {@link #parseWhisperArgs(String)}: Brigadier's {@code word()} refuses an unquoted {@code @},
 * which would surface as an English parse error before the service's Japanese
 * selector-rejection message could ever run.
 */
public final class WhisperCommandRegistrar {
    public static final String ADMIN_PERMISSION = "fugumap.admin";
    private static final Logger LOG = Logger.getLogger(WhisperCommandRegistrar.class.getName());
    private static final UUID CONSOLE_UUID = new UUID(0L, 0L);

    private final UnifiedWhisperService service;
    private final Supplier<Collection<String>> onlineNamesSupplier;

    public WhisperCommandRegistrar(UnifiedWhisperService service,
            Supplier<Collection<String>> onlineNamesSupplier) {
        this.service = java.util.Objects.requireNonNull(service, "service");
        this.onlineNamesSupplier = onlineNamesSupplier == null ? List::of : onlineNamesSupplier;
    }

    /** Installs the commands on the plugin (call from {@code onLoad}). */
    public void register(Plugin plugin) {
        java.util.Objects.requireNonNull(plugin, "plugin");
        try {
            plugin.getLifecycleManager().registerEventHandler(
                    LifecycleEvents.COMMANDS.newHandler(event -> {
                        Commands commands = event.registrar();
                        commands.register(buildWhisperCommand().build(),
                                "FuguMap unified whisper (MC + Web)", List.of("msg", "tell"));
                        commands.register(buildReplyCommand().build(),
                                "FuguMap whisper reply", List.of("reply"));
                    }).priority(100));
            return;
        } catch (Throwable ex) {
            // No registerCommand fallback: Paper commands must go through the lifecycle
            // registrar; a duplicate registration would shadow vanilla whisper handling.
            LOG.warning("LifecycleEvents.COMMANDS whisper registration failed: " + ex.getMessage());
        }
    }

    private com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> buildWhisperCommand() {
        // Single greedyString "args" (never word()): an unquoted "@a" must reach
        // parseWhisperArgs/service intact so the selector rejection stays the Japanese
        // service message instead of a Brigadier English parse error.
        return Commands.literal("w").then(Commands.argument("args", StringArgumentType.greedyString())
                .suggests((context, builder) -> {
                    String remaining = builder.getRemaining();
                    if (shouldSuggestTarget(remaining)) {
                        for (String name : suggestTargets(remaining)) {
                            builder.suggest(name);
                        }
                    }
                    return builder.buildFuture();
                })
                .executes(this::executeWhisper));
    }

    /** Parsed {@code /w} arguments: first token = target, remainder = message. */
    public record WhisperArgs(String target, String message) {
        public WhisperArgs {
            target = target == null ? "" : target;
            message = message == null ? "" : message;
        }
    }

    /**
     * Splits raw {@code /w} arguments: leading whitespace is skipped, the first
     * whitespace-delimited token is the target, and the message is the remainder with the
     * separator whitespace run (and any trailing whitespace) removed — internal whitespace is
     * preserved. {@code null}/blank input and target-only input yield an empty message.
     * Pure and static so the selector path ({@code "@a"}) is unit-testable without Brigadier.
     */
    public static WhisperArgs parseWhisperArgs(String raw) {
        if (raw == null) {
            return new WhisperArgs("", "");
        }
        int len = raw.length();
        int start = 0;
        while (start < len && Character.isWhitespace(raw.charAt(start))) {
            start++;
        }
        if (start >= len) {
            return new WhisperArgs("", "");
        }
        int end = start;
        while (end < len && !Character.isWhitespace(raw.charAt(end))) {
            end++;
        }
        String target = raw.substring(start, end);
        int messageStart = end;
        while (messageStart < len && Character.isWhitespace(raw.charAt(messageStart))) {
            messageStart++;
        }
        int messageEnd = len;
        while (messageEnd > messageStart && Character.isWhitespace(raw.charAt(messageEnd - 1))) {
            messageEnd--;
        }
        String message = messageStart >= messageEnd ? "" : raw.substring(messageStart, messageEnd);
        return new WhisperArgs(target, message);
    }

    /** Target completion only applies while typing the first token (no whitespace yet). */
    static boolean shouldSuggestTarget(String remaining) {
        if (remaining == null) {
            return false;
        }
        for (int i = 0; i < remaining.length(); i++) {
            if (Character.isWhitespace(remaining.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> buildReplyCommand() {
        return Commands.literal("r").then(Commands.argument("message", StringArgumentType.greedyString())
                .executes(this::executeReply));
    }

    private int executeWhisper(CommandContext<CommandSourceStack> context) {
        CommandSender sender = context.getSource().getSender();
        WhisperArgs args = parseWhisperArgs(StringArgumentType.getString(context, "args"));
        UnifiedWhisperService.WhisperResult result = service.whisper(
                senderUuid(sender), sender.getName(), args.target(), args.message(), System.currentTimeMillis());
        report(sender, result);
        return result.delivered() ? 1 : 0;
    }

    private int executeReply(CommandContext<CommandSourceStack> context) {
        CommandSender sender = context.getSource().getSender();
        String message = StringArgumentType.getString(context, "message");
        UnifiedWhisperService.WhisperResult result = service.reply(
                senderUuid(sender), sender.getName(), message, System.currentTimeMillis());
        report(sender, result);
        return result.delivered() ? 1 : 0;
    }

    /** Maps a service result to sender-facing feedback (Component.text only). */
    public static void report(CommandSender sender, UnifiedWhisperService.WhisperResult result) {
        if (result == null) {
            sender.sendMessage(Component.text("送信できませんでした。"));
            return;
        }
        switch (result.status()) {
            case DELIVERED -> {
                if (result.webOnlyNotice()) {
                    sender.sendMessage(Component.text(UnifiedWhisperService.WEB_ONLY_NOTICE));
                }
            }
            case TARGET_NOT_FOUND -> sender.sendMessage(
                    Component.text("そのプレイヤーは見つかりませんでした: " + result.targetName()));
            case SELECTOR_REJECTED -> sender.sendMessage(
                    Component.text("ターゲットセレクタは使用できません。プレイヤー名を指定してください。"));
            case RATE_LIMITED -> sender.sendMessage(
                    Component.text("送信間隔が短すぎます。少し待ってください。"));
            case EMPTY_MESSAGE -> sender.sendMessage(Component.text("メッセージが空です。"));
            case NO_RECENT_CONVERSATION -> sender.sendMessage(
                    Component.text("返信相手がいません。先に /w でメッセージを送ってください。"));
            case INVALID_TARGET -> sender.sendMessage(Component.text("宛先が不正です。"));
            case SENDER_BANNED -> sender.sendMessage(Component.text("BANされているため送信できません。"));
            case SENDER_MUTED -> sender.sendMessage(Component.text("ミュートされているため送信できません。"));
        }
    }

    /** Completion merge used by the Brigadier suggestions. */
    public List<String> suggestTargets(String prefix) {
        Collection<String> online;
        try {
            online = onlineNamesSupplier.get();
        } catch (RuntimeException ex) {
            online = List.of();
        }
        return UnifiedWhisperService.suggestTargets(prefix, online, service.webViewers().names());
    }

    static UUID senderUuid(CommandSender sender) {
        return sender instanceof Player player ? player.getUniqueId() : CONSOLE_UUID;
    }
}
