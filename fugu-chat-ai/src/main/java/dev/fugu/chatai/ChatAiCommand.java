package dev.fugu.chatai;

import java.util.List;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

/**
 * Bukkit command surface for {@code /ai} / {@code /a}. All work is delegated to
 * {@link ChatAiService} off the main thread; this class only resolves sender/permission gates.
 * It references no Core API types, so a missing or old Core cannot break basic commands/chat.
 */
public final class ChatAiCommand implements CommandExecutor, TabCompleter {

    private final ChatAiService service;
    private final ChatAiCommandParser parser;

    public ChatAiCommand(ChatAiService service) {
        this(service, new ChatAiCommandParser());
    }

    public ChatAiCommand(ChatAiService service, ChatAiCommandParser parser) {
        this.service = service;
        this.parser = parser;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // L0 skeleton: L1 dispatches help/docs/persona/clear/consent/history/status/reload/question.
        return false;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        // L0 skeleton: L1 delegates to ChatAiCommandParser.complete.
        return List.of();
    }

    public ChatAiService service() {
        return service;
    }

    public ChatAiCommandParser parser() {
        return parser;
    }
}
