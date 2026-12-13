package dev.fugu.map.command;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * {@code /map} command (B-242b): {@code pin add|list|remove}, {@code nav death|player|pin|stop},
 * {@code event add|remove|list} (permission {@code fugumap.admin}), {@code status}, {@code reload}
 * (admin), plus tab completion.
 *
 * <p>Execution is split into a transport-free core ({@link #executeCommand(Ctx, String[], long)})
 * over port interfaces so the whole surface is unit-testable without a Bukkit server; the
 * {@link BasicCommand} adapter only translates Paper's stack into a {@link Ctx}. All output is
 * {@link Component#text(String)}.</p>
 */
public final class MapCommand implements BasicCommand, CommandExecutor, TabCompleter {
    public static final String ADMIN_PERMISSION = "fugumap.admin";
    /** Unified message for non-visible and offline navigation targets (existence hiding). */
    public static final String NAV_PLAYER_UNAVAILABLE = "そのプレイヤーへの案内はできません（非公開かオフラインです）。";

    /** Transport-free execution context built from a Paper sender (or a test fake). */
    public record Ctx(UUID playerUuid, String playerName, boolean isPlayer, boolean isAdmin,
            String world, double x, double y, double z, Consumer<Component> send) {
        public Ctx {
            Objects.requireNonNull(send, "send");
            playerName = playerName == null ? "" : playerName;
            world = world == null ? "" : world;
        }

        public void message(String text) {
            send.accept(Component.text(text));
        }
    }

    public record PinView(UUID pinId, String name, String world, double x, double y, double z) {
    }

    public record DeathView(UUID deathId, String world, double x, double y, double z, String state) {
    }

    public record EventView(String eventId, String title, String world,
            double x, double y, double z, double radius) {
    }

    public record PlayerRef(UUID uuid, String name, String world, double x, double y, double z) {
    }

    public record OpResult(boolean ok, String message, UUID pinId) {
        public static OpResult ok(String message) {
            return new OpResult(true, message == null ? "" : message, null);
        }

        public static OpResult ok(String message, UUID pinId) {
            return new OpResult(true, message == null ? "" : message, pinId);
        }

        public static OpResult fail(String message) {
            return new OpResult(false, message == null ? "" : message, null);
        }
    }

    @FunctionalInterface
    public interface PinActions {
        OpResult createQuickPersonalPin(UUID owner, String world, double x, double y, double z, long nowMs);

        default OpResult createPersonalPin(UUID owner, String world, double x, double y, double z,
                String name, String icon, String dyeColorId, long nowMs) {
            return createQuickPersonalPin(owner, world, x, y, z, nowMs);
        }

        default boolean deletePersonalPin(UUID owner, UUID pinId) {
            return false;
        }

        default List<PinView> listPersonalPins(UUID owner) {
            return List.of();
        }
    }

    public interface NavActions {
        Optional<DeathView> mostUrgentDeath(UUID playerUuid);

        boolean startDeathNavigation(UUID viewer, DeathView death);

        boolean startPlayerNavigation(UUID viewer, PlayerRef target);

        /** Navigation permission probe used for completion filtering and existence hiding. */
        default boolean canNavigateToPlayer(UUID viewer, PlayerRef target) {
            return true;
        }

        boolean startPinNavigation(UUID viewer, PinView pin);

        void stopNavigation(UUID viewer);
    }

    @FunctionalInterface
    public interface PlayerDirectory {
        Optional<PlayerRef> findOnlineByName(String name);
    }

    public interface EventActions {
        EventView createAdminEvent(String title, String world, double x, double y, double z,
                double radius, long startsAtMs, long expiresAtMs, String createdBy);

        boolean removeAdminEvent(String eventId);

        List<EventView> listEvents(long nowMs);
    }

    private final PinActions pinActions;
    private final NavActions navActions;
    private final PlayerDirectory playerDirectory;
    private final EventActions eventActions;
    private final Supplier<String> statusSupplier;
    private final Supplier<Collection<PlayerRef>> onlinePlayersSupplier;
    private final Runnable reloadAction;

    public MapCommand(PinActions pinActions, NavActions navActions, PlayerDirectory playerDirectory,
            EventActions eventActions, Supplier<String> statusSupplier,
            Supplier<Collection<PlayerRef>> onlinePlayersSupplier, Runnable reloadAction) {
        this.pinActions = pinActions;
        this.navActions = navActions;
        this.playerDirectory = playerDirectory;
        this.eventActions = eventActions;
        this.statusSupplier = statusSupplier;
        this.onlinePlayersSupplier = onlinePlayersSupplier == null ? List::of : onlinePlayersSupplier;
        this.reloadAction = reloadAction == null ? () -> { } : reloadAction;
    }

    // ------------------------------------------------------------------ core

    public void executeCommand(Ctx ctx, String[] args, long nowMs) {
        Objects.requireNonNull(ctx, "ctx");
        String[] safeArgs = args == null ? new String[0] : args;
        if (safeArgs.length == 0) {
            help(ctx);
            return;
        }
        String root = safeArgs[0].toLowerCase(Locale.ROOT);
        switch (root) {
            case "pin" -> executePin(ctx, safeArgs, nowMs);
            case "nav" -> executeNav(ctx, safeArgs, nowMs);
            case "event" -> executeEvent(ctx, safeArgs, nowMs);
            case "status" -> {
                String status = statusSupplier == null ? "FuguMap: (status unavailable)" : statusSupplier.get();
                if (status == null) {
                    status = "FuguMap: (status unavailable)";
                }
                // Internal listen port is admin-only information.
                ctx.message(ctx.isAdmin() ? status : redactStatusPorts(status));
            }
            case "reload" -> {
                if (!requireAdmin(ctx)) {
                    return;
                }
                reloadAction.run();
                ctx.message("FuguMap をリロードしました。");
            }
            default -> help(ctx);
        }
    }

    /** Strips internal port numbers from a status line for non-admin senders. */
    public static String redactStatusPorts(String status) {
        if (status == null) {
            return "";
        }
        return status
                .replaceAll("(?i)(gateway|port)=(\\d+)", "$1=****")
                .replaceAll(":\\d{2,5}\\b", ":****");
    }

    /** Core completion (also used by the BasicCommand adapter). */
    public List<String> suggestFor(boolean isAdmin, String[] args) {
        return suggestFor(null, isAdmin, args);
    }

    /** Viewer-aware completion: {@code nav player} only suggests navigable players. */
    public List<String> suggestFor(UUID viewerUuid, boolean isAdmin, String[] args) {
        String[] safeArgs = args == null ? new String[0] : args;
        if (safeArgs.length <= 1) {
            List<String> roots = new ArrayList<>(List.of("pin", "nav", "status"));
            if (isAdmin) {
                roots.add("event");
                roots.add("reload");
            }
            return startingWith(roots, safeArgs.length == 0 ? "" : safeArgs[0]);
        }
        String root = safeArgs[0].toLowerCase(Locale.ROOT);
        if (safeArgs.length == 2) {
            return switch (root) {
                case "pin" -> startingWith(List.of("add", "list", "remove"), safeArgs[1]);
                case "nav" -> startingWith(List.of("death", "player", "pin", "stop"), safeArgs[1]);
                case "event" -> isAdmin
                        ? startingWith(List.of("add", "remove", "list"), safeArgs[1]) : List.of();
                default -> List.of();
            };
        }
        if (safeArgs.length == 3 && root.equals("nav") && safeArgs[1].equalsIgnoreCase("player")) {
            Collection<PlayerRef> players;
            try {
                players = onlinePlayersSupplier.get();
            } catch (RuntimeException ex) {
                players = List.of();
            }
            List<String> names = new ArrayList<>();
            if (players != null && navActions != null) {
                for (PlayerRef ref : players) {
                    if (ref != null && navActions.canNavigateToPlayer(viewerUuid, ref)) {
                        names.add(ref.name());
                    }
                }
            }
            return startingWith(names, safeArgs[2]);
        }
        return List.of();
    }

    private void executePin(Ctx ctx, String[] args, long nowMs) {
        if (args.length < 2) {
            ctx.message("使い方: /map pin add|list|remove");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "add" -> {
                if (!requirePlayer(ctx)) {
                    return;
                }
                if (pinActions == null) {
                    ctx.message("ピン機能は現在利用できません。");
                    return;
                }
                OpResult result;
                if (args.length >= 3) {
                    String name = join(args, 2);
                    result = pinActions.createPersonalPin(ctx.playerUuid(), ctx.world(), ctx.x(), ctx.y(), ctx.z(),
                            name, "pin", "forest_green", nowMs);
                } else {
                    result = pinActions.createQuickPersonalPin(ctx.playerUuid(), ctx.world(), ctx.x(), ctx.y(), ctx.z(), nowMs);
                }
                ctx.message(result != null && result.ok() ? "ピンを作成しました。" : failText(result));
            }
            case "list" -> {
                if (!requirePlayer(ctx)) {
                    return;
                }
                List<PinView> pins = pinActions == null ? List.of() : pinActions.listPersonalPins(ctx.playerUuid());
                if (pins == null || pins.isEmpty()) {
                    ctx.message("ピンはありません。");
                    return;
                }
                for (int i = 0; i < pins.size(); i++) {
                    PinView pin = pins.get(i);
                    ctx.message((i + 1) + ". " + pin.name() + " (" + pin.world() + " "
                            + format(pin.x()) + ", " + format(pin.z()) + ")");
                }
            }
            case "remove" -> {
                if (!requirePlayer(ctx)) {
                    return;
                }
                if (args.length < 3 || pinActions == null) {
                    ctx.message("使い方: /map pin remove <番号|UUID>");
                    return;
                }
                Optional<PinView> target = resolvePin(ctx, args[2]);
                if (target.isEmpty()) {
                    ctx.message("ピンが見つかりません: " + args[2]);
                    return;
                }
                boolean removed = pinActions.deletePersonalPin(ctx.playerUuid(), target.get().pinId());
                ctx.message(removed ? "ピンを削除しました: " + target.get().name() : "ピンを削除できませんでした。");
            }
            default -> ctx.message("使い方: /map pin add|list|remove");
        }
    }

    private void executeNav(Ctx ctx, String[] args, long nowMs) {
        if (!requirePlayer(ctx)) {
            return;
        }
        if (args.length < 2 || navActions == null) {
            ctx.message("使い方: /map nav death|player <名前>|pin <番号|UUID>|stop");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "death" -> {
                Optional<DeathView> death = navActions.mostUrgentDeath(ctx.playerUuid());
                if (death.isEmpty()) {
                    ctx.message("アクティブな死亡記録はありません。");
                    return;
                }
                boolean started = navActions.startDeathNavigation(ctx.playerUuid(), death.get());
                ctx.message(started ? "死亡地点へ案内を開始しました。" : "死亡地点への案内を開始できませんでした。");
            }
            case "player" -> {
                if (args.length < 3) {
                    ctx.message("使い方: /map nav player <プレイヤー名>");
                    return;
                }
                Optional<PlayerRef> target = playerDirectory == null
                        ? Optional.empty() : playerDirectory.findOnlineByName(args[2]);
                // Existence hiding: unknown, offline and non-navigable targets share one message.
                if (target.isEmpty() || !navActions.canNavigateToPlayer(ctx.playerUuid(), target.get())) {
                    ctx.message(NAV_PLAYER_UNAVAILABLE);
                    return;
                }
                boolean started = navActions.startPlayerNavigation(ctx.playerUuid(), target.get());
                ctx.message(started ? target.get().name() + " への案内を開始しました。"
                        : NAV_PLAYER_UNAVAILABLE);
            }
            case "pin" -> {
                if (args.length < 3) {
                    ctx.message("使い方: /map nav pin <番号|UUID>");
                    return;
                }
                Optional<PinView> pin = resolvePin(ctx, args[2]);
                if (pin.isEmpty()) {
                    ctx.message("ピンが見つかりません: " + args[2]);
                    return;
                }
                boolean started = navActions.startPinNavigation(ctx.playerUuid(), pin.get());
                ctx.message(started ? "ピン「" + pin.get().name() + "」へ案内を開始しました。"
                        : "案内を開始できませんでした。");
            }
            case "stop" -> {
                navActions.stopNavigation(ctx.playerUuid());
                ctx.message("案内を終了しました。");
            }
            default -> ctx.message("使い方: /map nav death|player <名前>|pin <番号|UUID>|stop");
        }
    }

    private void executeEvent(Ctx ctx, String[] args, long nowMs) {
        if (!requireAdmin(ctx)) {
            return;
        }
        if (args.length < 2) {
            ctx.message("使い方: /map event add <半径> <タイトル...>|remove <ID>|list");
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "add" -> {
                if (!requirePlayer(ctx)) {
                    return;
                }
                if (args.length < 4 || eventActions == null) {
                    ctx.message("使い方: /map event add <半径> <タイトル...>");
                    return;
                }
                double radius;
                try {
                    radius = Double.parseDouble(args[2]);
                } catch (NumberFormatException ex) {
                    ctx.message("半径が不正です: " + args[2]);
                    return;
                }
                if (!Double.isFinite(radius) || radius < 0) {
                    ctx.message("半径が不正です: " + args[2]);
                    return;
                }
                String title = join(args, 3);
                EventView created = eventActions.createAdminEvent(title, ctx.world(), ctx.x(), ctx.y(), ctx.z(),
                        radius, nowMs, nowMs + 24L * 60L * 60L * 1000L, ctx.playerName());
                ctx.message(created == null ? "イベントを作成できませんでした。"
                        : "イベントを作成しました: " + created.eventId());
            }
            case "remove" -> {
                if (args.length < 3 || eventActions == null) {
                    ctx.message("使い方: /map event remove <ID>");
                    return;
                }
                boolean removed = eventActions.removeAdminEvent(args[2]);
                ctx.message(removed ? "イベントを削除しました: " + args[2] : "イベントが見つかりません: " + args[2]);
            }
            case "list" -> {
                List<EventView> events = eventActions == null ? List.of() : eventActions.listEvents(nowMs);
                if (events == null || events.isEmpty()) {
                    ctx.message("イベントはありません。");
                    return;
                }
                for (EventView e : events) {
                    ctx.message(e.eventId() + " " + e.title() + " (" + e.world() + " "
                            + format(e.x()) + ", " + format(e.z()) + ")");
                }
            }
            default -> ctx.message("使い方: /map event add <半径> <タイトル...>|remove <ID>|list");
        }
    }

    private Optional<PinView> resolvePin(Ctx ctx, String token) {
        if (pinActions == null || token == null) {
            return Optional.empty();
        }
        try {
            UUID uuid = UUID.fromString(token);
            return pinActions.listPersonalPins(ctx.playerUuid()).stream()
                    .filter(p -> uuid.equals(p.pinId())).findFirst();
        } catch (IllegalArgumentException notUuid) {
            // fall through to index resolution
        }
        try {
            int index = Integer.parseInt(token);
            List<PinView> pins = pinActions.listPersonalPins(ctx.playerUuid());
            if (index >= 1 && pins != null && index <= pins.size()) {
                return Optional.of(pins.get(index - 1));
            }
        } catch (NumberFormatException ignored) {
            // not a number either
        }
        return Optional.empty();
    }

    private void help(Ctx ctx) {
        ctx.message("FuguMap コマンド:");
        ctx.message("/map pin add [名前] / list / remove <番号|UUID>");
        ctx.message("/map nav death|player <名前>|pin <番号|UUID>|stop");
        if (ctx.isAdmin()) {
            ctx.message("/map event add <半径> <タイトル>|remove <ID>|list");
        }
        ctx.message("/map status" + (ctx.isAdmin() ? " / reload" : ""));
    }

    private static boolean requirePlayer(Ctx ctx) {
        if (!ctx.isPlayer()) {
            ctx.message("このコマンドはプレイヤーのみ使用できます。");
            return false;
        }
        return true;
    }

    private static boolean requireAdmin(Ctx ctx) {
        if (!ctx.isAdmin()) {
            ctx.message("権限がありません (" + ADMIN_PERMISSION + ")。");
            return false;
        }
        return true;
    }

    private static String failText(OpResult result) {
        return result == null || result.message() == null || result.message().isBlank()
                ? "操作に失敗しました。" : result.message();
    }

    private static String join(String[] args, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(args[i]);
        }
        return sb.toString();
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.0f", value);
    }

    private static List<String> startingWith(Collection<String> options, String prefix) {
        String needle = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String option : options) {
            if (option != null && option.toLowerCase(Locale.ROOT).startsWith(needle)) {
                out.add(option);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ BasicCommand adapter

    @Override
    public void execute(CommandSourceStack stack, String[] args) {
        executeCommand(toCtx(stack.getSender()), args, System.currentTimeMillis());
    }

    @Override
    public Collection<String> suggest(CommandSourceStack stack, String[] args) {
        CommandSender sender = stack.getSender();
        UUID viewer = sender instanceof Player player ? player.getUniqueId() : null;
        return suggestFor(viewer, sender.hasPermission(ADMIN_PERMISSION), args);
    }

    // ------------------------------------------------------------------ PluginCommand adapter

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        executeCommand(toCtx(sender), args, System.currentTimeMillis());
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        UUID viewer = sender instanceof Player player ? player.getUniqueId() : null;
        return new ArrayList<>(suggestFor(viewer, sender.hasPermission(ADMIN_PERMISSION), args));
    }

    @Override
    public boolean canUse(CommandSender sender) {
        // Defensive gate for the BasicCommand route (plugin.yml also gates fugumap.use).
        return sender != null && sender.hasPermission("fugumap.use");
    }

    public static Ctx toCtx(CommandSender sender) {
        boolean isAdmin = sender.hasPermission(ADMIN_PERMISSION);
        if (sender instanceof Player player) {
            var loc = player.getLocation();
            String world = loc.getWorld() == null ? "" : loc.getWorld().getName();
            return new Ctx(player.getUniqueId(), player.getName(), true, isAdmin, world,
                    loc.getX(), loc.getY(), loc.getZ(), component -> player.sendMessage(component));
        }
        return new Ctx(new UUID(0L, 0L), sender.getName(), false, isAdmin, "", 0, 0, 0,
                component -> sender.sendMessage(component));
    }
}
