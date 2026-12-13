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
 * command map by string is never used. The target argument uses Brigadier {@code word()} so an
 * unquoted {@code @a} still parses and reaches the service's selector rejection message.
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
        return Commands.literal("w").then(Commands.argument("target", StringArgumentType.word())
                .suggests((context, builder) -> {
                    for (String name : suggestTargets(builder.getRemaining())) {
                        builder.suggest(name);
                    }
                    return builder.buildFuture();
                })
                .then(Commands.argument("message", StringArgumentType.greedyString())
                        .executes(this::executeWhisper)));
    }

    private com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> buildReplyCommand() {
        return Commands.literal("r").then(Commands.argument("message", StringArgumentType.greedyString())
                .executes(this::executeReply));
    }

    private int executeWhisper(CommandContext<CommandSourceStack> context) {
        CommandSender sender = context.getSource().getSender();
        String target = StringArgumentType.getString(context, "target");
        String message = StringArgumentType.getString(context, "message");
        UnifiedWhisperService.WhisperResult result = service.whisper(
                senderUuid(sender), sender.getName(), target, message, System.currentTimeMillis());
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
