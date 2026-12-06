package dev.fugu.raid;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** P5 content, P4 raid loop, and P3 map test commands. */
public final class RaidCommand implements CommandExecutor, TabCompleter {
    private final RaidWorldService world;
    private final RaidRunService runService;
    private final RaidMobService mobService;

    public RaidCommand(RaidWorldService world) {
        this(world, null, null);
    }

    public RaidCommand(RaidWorldService world, RaidRunService runService) {
        this(world, runService, null);
    }

    public RaidCommand(
            RaidWorldService world, RaidRunService runService, RaidMobService mobService) {
        this.world = world;
        this.runService = runService;
        this.mobService = mobService;
    }

    static String formatP5StatusSuffix(int uniqueTemplates, int aliveMobs, int plannedMobs) {
        return "templates="
                + Math.max(0, uniqueTemplates)
                + "/"
                + RaidRoomCatalog.CATALOG_SIZE
                + " mobs="
                + Math.max(0, aliveMobs)
                + "/"
                + Math.max(0, plannedMobs);
    }

    static String formatCellLine(
            RaidCell cell, RaidModuleType type, RaidRoomSize roomSize, String links) {
        StringBuilder sb = new StringBuilder();
        sb.append("floor=")
                .append(cell.floor())
                .append(" cell=")
                .append(cell.x())
                .append(',')
                .append(cell.z())
                .append(" type=")
                .append(type.name())
                .append(" size=")
                .append(roomSize.width())
                .append('x')
                .append(roomSize.depth())
                .append(" links=")
                .append(links);
        if (cell.theme() != null) {
            sb.append(" theme=").append(cell.theme().name());
        }
        if (cell.templateId() != null && !cell.templateId().isBlank()) {
            sb.append(" template=").append(cell.templateId());
        }
        return sb.toString();
    }

    static String formatChestLine(RaidChestSpec chest) {
        StringBuilder sb = new StringBuilder();
        sb.append("chest=")
                .append(chest.x())
                .append(',')
                .append(chest.y())
                .append(',')
                .append(chest.z())
                .append(" floor=")
                .append(chest.cell().floor());
        if (chest.lootTier() != null && chest.lootTier() != RaidLootTier.NONE) {
            sb.append(" tier=").append(chest.lootTier().name());
        }
        return sb.toString();
    }

    static String formatMobLine(RaidMobSpec mob) {
        return "mob="
                + mob.x()
                + ","
                + mob.y()
                + ","
                + mob.z()
                + " floor="
                + mob.floor()
                + " archetype="
                + mob.archetype().id();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "test" : args[0].toLowerCase(Locale.ROOT);
        if ("end".equals(sub)) {
            if (!sender.hasPermission("fugu.raid.admin")) {
                sender.sendMessage("§cOPのみ");
                return true;
            }
            if (runService == null) {
                sender.sendMessage("§cレイドラン機能が有効ではありません。");
                return true;
            }
            runService.endRunByAdmin(sender);
            return true;
        }
        if ("status".equals(sub)) {
            if (!sender.hasPermission("fugu.raid.use")) {
                sender.sendMessage("§cpermission denied");
                return true;
            }
            String statusLine = world.status();
            if (!statusLine.contains("templates=")) {
                int aliveMobs =
                        mobService != null ? mobService.aliveCount() : world.aliveMobCount();
                statusLine =
                        statusLine
                                + " "
                                + formatP5StatusSuffix(
                                        world.uniqueTemplateCount(),
                                        aliveMobs,
                                        world.plannedMobCount());
            }
            sender.sendMessage("§e" + statusLine);
            return true;
        }
        if ("metrics".equals(sub)) {
            if (!sender.hasPermission("fugu.raid.use")) {
                sender.sendMessage("§cpermission denied");
                return true;
            }
            sender.sendMessage("§e" + world.metricsLine());
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only");
            return true;
        }
        if (!player.hasPermission("fugu.raid.use")) {
            player.sendMessage("§cpermission denied");
            return true;
        }
        switch (sub) {
            case "start" -> {
                if (runService == null) {
                    player.sendMessage("§cレイドラン機能が有効ではありません。");
                    return true;
                }
                switch (parseSeed(args)) {
                    case SeedParseResult.Absent() -> runService.startRun(player, null);
                    case SeedParseResult.Valid(long seed) -> {
                        if (!canStartWithSeed(player)) {
                            player.sendMessage("§cseed指定開始はOPのみ使用できます（/raid start で開始）");
                            return true;
                        }
                        runService.startRun(player, seed);
                    }
                    case SeedParseResult.Invalid() -> player.sendMessage("§eseedは数字で指定");
                }
            }
            case "join" -> {
                if (runService == null) {
                    player.sendMessage("§cレイドラン機能が有効ではありません。");
                    return true;
                }
                runService.joinRun(player);
            }
            case "test" -> {
                switch (parseSeed(args)) {
                    case SeedParseResult.Absent() -> {
                        if (!player.hasPermission("fugu.raid.admin")
                                && !world.isReadyLayoutAvailable()) {
                            player.sendMessage("§cテストレイドの生成・再生成はOPのみ実行できます。");
                            return true;
                        }
                        world.join(player, null);
                    }
                    case SeedParseResult.Valid(long seed) -> {
                        if (!player.hasPermission("fugu.raid.admin")) {
                            player.sendMessage("§cseed指定テストはOPのみ使用できます（/raid test で参加）");
                            return true;
                        }
                        world.join(player, seed);
                    }
                    case SeedParseResult.Invalid() -> player.sendMessage("§eseedは数字で指定");
                }
            }
            case "leave" -> {
                if (runService != null && runService.handleLeave(player)) {
                    return true;
                }
                world.leave(player);
            }
            case "map" -> {
                int floors = world.floorCount();
                switch (parseFloorFilter(args, floors)) {
                    case FloorFilterResult.All() -> {
                        for (String line : world.mapLines(null)) {
                            player.sendMessage("§7" + line);
                        }
                    }
                    case FloorFilterResult.Selected(int floorIndex) -> {
                        for (String line : world.mapLines(floorIndex)) {
                            player.sendMessage("§7" + line);
                        }
                    }
                    case FloorFilterResult.Invalid() ->
                            player.sendMessage("§e階層は 1〜" + floors + " の数字で指定");
                }
            }
            case "rebuild" -> {
                if (!player.hasPermission("fugu.raid.admin")) {
                    player.sendMessage("§cOPのみ");
                    return true;
                }
                if (runService != null && runService.isRunActiveOrStarting()) {
                    player.sendMessage("§cレイドラン進行中は再生成できません。先に /raid end を実行してください。");
                    return true;
                }
                switch (parseSeed(args)) {
                    case SeedParseResult.Absent() -> {
                        long seed = world.rebuildAsync(null, player.getUniqueId());
                        player.sendMessage("§eレイドP5の再生成を開始しました。seed=" + seed);
                    }
                    case SeedParseResult.Valid(long requested) -> {
                        long seed = world.rebuildAsync(requested, player.getUniqueId());
                        player.sendMessage("§eレイドP5の再生成を開始しました。seed=" + seed);
                    }
                    case SeedParseResult.Invalid() -> player.sendMessage("§eseedは数字で指定");
                }
            }
            default ->
                    player.sendMessage(
                            "§e/raid <start|join|end|test|leave|status|map|rebuild|metrics>"
                                    + " [seed|floor]");
        }
        return true;
    }

    private static final List<String> PLAYER_SUBS =
            List.of("start", "join", "leave", "status", "map", "metrics");
    private static final List<String> ADMIN_SUBS = List.of("end", "test", "rebuild");

    static boolean isAdmin(CommandSender sender) {
        return sender != null && (sender.hasPermission("fugu.raid.admin") || sender.isOp());
    }

    static boolean canStartWithSeed(CommandSender sender) {
        return isAdmin(sender);
    }

    public static SeedParseResult parseSeed(String[] args) {
        if (args == null || args.length < 2) {
            return new SeedParseResult.Absent();
        }
        String raw = args[1];
        if (raw == null || raw.isBlank()) {
            return new SeedParseResult.Invalid();
        }
        try {
            return new SeedParseResult.Valid(Long.parseLong(raw));
        } catch (NumberFormatException ex) {
            return new SeedParseResult.Invalid();
        }
    }

    public static FloorFilterResult parseFloorFilter(String[] args, int floorCount) {
        if (args == null || args.length < 2) {
            return new FloorFilterResult.All();
        }
        if (floorCount < 1) {
            return new FloorFilterResult.Invalid();
        }
        String raw = args[1];
        if (raw == null || raw.isBlank()) {
            return new FloorFilterResult.Invalid();
        }
        try {
            int oneBased = Integer.parseInt(raw);
            if (oneBased < 1 || oneBased > floorCount) {
                return new FloorFilterResult.Invalid();
            }
            return new FloorFilterResult.Selected(oneBased - 1);
        } catch (NumberFormatException ex) {
            return new FloorFilterResult.Invalid();
        }
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            String prefix = args[0] == null ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> candidates = new ArrayList<>(PLAYER_SUBS);
            if (isAdmin(sender)) {
                candidates.addAll(ADMIN_SUBS);
            }
            List<String> out = new ArrayList<>();
            for (String option : candidates) {
                if (option.startsWith(prefix)) {
                    out.add(option);
                }
            }
            return out;
        }
        if (args.length == 2 && "map".equalsIgnoreCase(args[0]) && world != null) {
            String prefix = args[1] == null ? "" : args[1];
            int floors = world.floorCount();
            List<String> out = new ArrayList<>(floors);
            for (int f = 1; f <= floors; f++) {
                String label = Integer.toString(f);
                if (label.startsWith(prefix)) {
                    out.add(label);
                }
            }
            return out;
        }
        return List.of();
    }

    public sealed interface SeedParseResult
            permits SeedParseResult.Absent, SeedParseResult.Valid, SeedParseResult.Invalid {
        enum Status {
            ABSENT,
            VALID,
            INVALID
        }

        Status status();

        record Absent() implements SeedParseResult {
            @Override
            public Status status() {
                return Status.ABSENT;
            }
        }

        record Valid(long seed) implements SeedParseResult {
            @Override
            public Status status() {
                return Status.VALID;
            }
        }

        record Invalid() implements SeedParseResult {
            @Override
            public Status status() {
                return Status.INVALID;
            }
        }
    }

    public sealed interface FloorFilterResult
            permits FloorFilterResult.All, FloorFilterResult.Selected, FloorFilterResult.Invalid {
        enum Status {
            ALL,
            SELECTED,
            INVALID
        }

        Status status();

        record All() implements FloorFilterResult {
            @Override
            public Status status() {
                return Status.ALL;
            }
        }

        record Selected(int floorIndex) implements FloorFilterResult {
            @Override
            public Status status() {
                return Status.SELECTED;
            }
        }

        record Invalid() implements FloorFilterResult {
            @Override
            public Status status() {
                return Status.INVALID;
            }
        }
    }
}
