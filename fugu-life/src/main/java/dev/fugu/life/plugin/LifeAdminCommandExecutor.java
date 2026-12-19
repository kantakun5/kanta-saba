package dev.fugu.life.plugin;

import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.api.skill.LifeSkillService.LifeProfileSnapshot;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.core.LifeMasteryCatalog;
import dev.fugu.life.core.LifeXpCurve;
import dev.fugu.life.mastery.LifeBossProcessedItems;
import dev.fugu.life.mastery.LifeMasteryRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Verification-only admin conduit for {@code /lifeadmin} (B-268 2-Bot live
 * tests; permission {@code fugu.life.admin}, default OP). There is no
 * pre-existing life-level admin command, so this minimal executor exposes
 * the original three subcommands plus the B-283 Wave C verification
 * additions ({@code mastery} / {@code setmasteryxp} / {@code grantxp} /
 * {@code resetmastery} / {@code setmain} / {@code giveprep}):
 *
 * <ul>
 *   <li>{@code status <player>} — one parseable line with every job's level
 *       and total XP plus the main-job list (read through the shared
 *       {@link LifeSkillService}). Offline-but-cached players are reported
 *       safely; unknown names get an explicit error.</li>
 *   <li>{@code setlevel <player> <JOBKEY> <1..100>} — sets an online player's
 *       job level through the single-writer engine
 *       ({@link dev.fugu.life.activity.LifeActivityService#adminSetJobLevel})
 *       on the DB executor, so the stored level/total are consistent for the
 *       unlock/XP checks of the other plugins. Offline or unknown players
 *       are rejected.</li>
 *   <li>{@code giveboss <player> <bossId> <raw|refined> [count]} — grants
 *       B-251 boss residue items (raw residue / refined residue) with the
 *       exact {@code fugu_bosslife} PDC the production creators stamp, so
 *       live tests can exercise the real crafting-table/ station paths
 *       without hunting. Online players only, count clamped to 1..64.</li>
 *   <li>B-283 additions — {@code mastery <player>} (one parseable mastery /
 *       weekly-trial line), {@code setmasteryxp <player> <JOB> <0..250000>}
 *       and {@code grantxp <player> <JOB> <1..25000>} (Lv100 only, ledgered
 *       verification grants), {@code resetmastery <player>} (deletes the
 *       player's four Wave C table rows; cached offline players allowed),
 *       {@code setmain <player> <JOB> [JOB2]} and
 *       {@code giveprep <player> <tool|potion|dish> [count]} (production-PDC
 *       boss-processed items, count clamped to 1..64).</li>
 * </ul>
 *
 * No user-name bypass exists: every path is gated by the
 * {@code fugu.life.admin} permission (OP by default), never by player name.
 */
public final class LifeAdminCommandExecutor implements CommandExecutor {

    public static final String PERMISSION = "fugu.life.admin";

    private static final String USAGE =
            "使い方: /lifeadmin status <player> | setlevel <player> <JOB> <level> "
                    + "| giveboss <player> <bossId> <raw|refined> [count] | mastery <player> "
                    + "| setmasteryxp <player> <JOB> <xp> | grantxp <player> <JOB> <xp> "
                    + "| resetmastery <player> | setmain <player> <JOB> [JOB2] "
                    + "| giveprep <player> <tool|potion|dish> [count]";

    private final JavaPlugin plugin;
    private final LifeCompanionUiService service;
    private final LifePluginRuntime runtime;

    public LifeAdminCommandExecutor(JavaPlugin plugin, LifeCompanionUiService service,
                                    LifePluginRuntime runtime) {
        this.plugin = plugin;
        this.service = Objects.requireNonNull(service, "service");
        this.runtime = runtime != null ? runtime
                : (plugin == null ? new DirectLifePluginRuntime()
                        : new BukkitLifePluginRuntime(plugin));
    }

    Logger logger() {
        return plugin != null ? plugin.getLogger()
                : Logger.getLogger(LifeAdminCommandExecutor.class.getName());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender == null) {
            return true;
        }
        try {
            if (!sender.hasPermission(PERMISSION)) {
                sender.sendMessage("このコマンドは管理者専用です");
                return true;
            }
            if (args == null || args.length == 0 || args[0] == null) {
                sender.sendMessage(USAGE);
                return true;
            }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "status" -> handleStatus(sender, args);
                case "setlevel" -> handleSetLevel(sender, args);
                case "giveboss" -> handleGiveBoss(sender, args);
                case "mastery" -> handleMastery(sender, args);
                case "setmasteryxp" -> handleSetMasteryXp(sender, args);
                case "grantxp" -> handleGrantXp(sender, args);
                case "resetmastery" -> handleResetMastery(sender, args);
                case "setmain" -> handleSetMain(sender, args);
                case "giveprep" -> handleGivePrep(sender, args);
                default -> sender.sendMessage(USAGE);
            }
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "lifeadmin command failed", ex);
            try {
                sender.sendMessage("lifeadmin コマンドの処理に失敗しました");
            } catch (RuntimeException ignored) {
                // Never crash command dispatch.
            }
        }
        return true;
    }

    private void handleStatus(CommandSender sender, String[] args) {
        if (args.length < 2 || args[1] == null || args[1].isBlank()) {
            sender.sendMessage("使い方: /lifeadmin status <player>");
            return;
        }
        String name = args[1].trim();
        UUID uuid = resolveKnownUuid(name);
        if (uuid == null) {
            sender.sendMessage("プレイヤーが見つかりません: " + name);
            return;
        }
        String displayName = name;
        Player online = onlinePlayerExact(name);
        if (online != null) {
            displayName = online.getName();
        }
        LifeProfileSnapshot profile = service.lifeSkillService().getProfile(uuid);
        StringJoiner main = new StringJoiner(",");
        if (profile.mainJobs().isEmpty()) {
            main.add("none");
        } else {
            for (LifeJobKey job : profile.mainJobs()) {
                main.add(job.name());
            }
        }
        StringBuilder out = new StringBuilder();
        out.append("lifeadmin status player=").append(displayName)
                .append(" uuid=").append(uuid)
                .append(" main=").append(main);
        for (LifeJobKey job : LifeJobKey.values()) {
            Integer level = profile.levels().get(job);
            Long xp = profile.totalXp().get(job);
            out.append(' ').append(job.name())
                    .append(" lv=").append(level == null ? 1 : level)
                    .append(" xp=").append(xp == null ? 0L : xp);
        }
        sender.sendMessage(out.toString());
    }

    private void handleSetLevel(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage("使い方: /lifeadmin setlevel <player> <JOB> <level>");
            return;
        }
        Player target = onlinePlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("対象プレイヤーがオンラインではありません: " + args[1]);
            return;
        }
        LifeJobKey job;
        try {
            job = LifeJobKey.valueOf(args[2].trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException ex) {
            sender.sendMessage("不明な職です: " + args[2]
                    + "（使えるのは MINER/HARVESTER_CHEF/ANGLER/BLACKSMITH/ALCHEMIST/ARCHITECT/EXPLORER）");
            return;
        }
        int level;
        try {
            level = Integer.parseInt(args[3].trim());
            LifeXpCurve.requireLevel(level);
        } catch (RuntimeException ex) {
            sender.sendMessage("レベルは 1..100 の整数で指定してください: " + args[3]);
            return;
        }
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        boolean accepted = submitDbTask(() -> {
            boolean ok = service.activityService().adminSetJobLevel(targetId, job, level);
            runtime.runOnMain(() -> sender.sendMessage(ok
                    ? "lifeadmin setlevel player=" + targetName + " job=" + job.name()
                            + " level=" + level + " 完了"
                    : "lifeadmin setlevel 失敗 player=" + targetName + " job=" + job.name()));
        });
        if (!accepted) {
            sender.sendMessage(LifeCommandLogic.BUSY_MESSAGE);
        }
    }

    private void handleGiveBoss(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage("使い方: /lifeadmin giveboss <player> <bossId> <raw|refined> [count]");
            return;
        }
        Player target = onlinePlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("対象プレイヤーがオンラインではありません: " + args[1]);
            return;
        }
        String bossId = args[2].trim().toLowerCase(Locale.ROOT);
        BossResidueCatalog.Residue residue = BossResidueCatalog.byBossId(bossId).orElse(null);
        if (residue == null) {
            sender.sendMessage("不明なボスIDです: " + args[2]);
            return;
        }
        String kind = args[3].trim().toLowerCase(Locale.ROOT);
        if (!"raw".equals(kind) && !"refined".equals(kind)) {
            sender.sendMessage("種別は raw または refined で指定してください: " + args[3]);
            return;
        }
        int count = 1;
        if (args.length >= 5) {
            try {
                count = Integer.parseInt(args[4].trim());
            } catch (RuntimeException ex) {
                sender.sendMessage("個数は整数で指定してください: " + args[4]);
                return;
            }
            count = Math.max(1, Math.min(64, count));
        }
        ItemStack stack = "raw".equals(kind) ? createRawResidue(residue, count)
                : createRefinedResidue(residue, count);
        if (stack == null) {
            sender.sendMessage("残滓アイテムを作成できませんでした: " + bossId);
            return;
        }
        var leftover = target.getInventory().addItem(stack);
        for (ItemStack extra : leftover.values()) {
            if (extra != null && !extra.getType().isAir()) {
                target.getWorld().dropItemNaturally(target.getLocation(), extra);
            }
        }
        sender.sendMessage("lifeadmin giveboss player=" + target.getName()
                + " boss=" + residue.bossId() + " kind=" + kind + " count=" + count + " 付与しました");
    }

    private void handleMastery(CommandSender sender, String[] args) {
        if (args.length < 2 || args[1] == null || args[1].isBlank()) {
            sender.sendMessage("使い方: /lifeadmin mastery <player>");
            return;
        }
        String name = args[1].trim();
        UUID uuid = resolveKnownUuid(name);
        if (uuid == null) {
            sender.sendMessage("プレイヤーが見つかりません: " + name);
            return;
        }
        String displayName = name;
        Player online = onlinePlayerExact(name);
        if (online != null) {
            displayName = online.getName();
        }
        String weekKey = service.currentWeekKey();
        String playerUuid = uuid.toString();
        String line;
        final String displayNameFinal = displayName;
        try {
            line = service.engine().read(conn -> formatMasteryLine(displayNameFinal, uuid, weekKey,
                    LifeMasteryRepository.loadMasteryRows(conn, playerUuid),
                    LifeMasteryRepository.loadTrialsForWeek(conn, playerUuid, weekKey))).get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            sender.sendMessage("lifeadmin mastery 取得に失敗しました player=" + displayName);
            return;
        } catch (Exception ex) {
            sender.sendMessage("lifeadmin mastery 取得に失敗しました player=" + displayName);
            return;
        }
        sender.sendMessage(line);
    }

    /** Pure one-line formatter for {@code /lifeadmin mastery} (unit-tested). */
    static String formatMasteryLine(String displayName, UUID uuid, String weekKey,
                                    List<LifeMasteryRepository.MasteryState> masteryRows,
                                    List<LifeMasteryRepository.TrialRow> trials) {
        Map<Integer, LifeMasteryRepository.MasteryState> byJob = new HashMap<>();
        if (masteryRows != null) {
            for (LifeMasteryRepository.MasteryState row : masteryRows) {
                byJob.put(row.jobId(), row);
            }
        }
        StringBuilder out = new StringBuilder();
        out.append("lifeadmin mastery player=").append(displayName)
                .append(" uuid=").append(uuid)
                .append(" week=").append(weekKey);
        for (LifeJobKey job : LifeJobKey.values()) {
            LifeMasteryRepository.MasteryState state = byJob.get(job.stableId());
            out.append(' ').append(job.name())
                    .append(" m=").append(state == null ? 0 : state.rank())
                    .append(" xp=").append(state == null ? 0L : state.masteryXp())
                    .append(" proof=").append(state == null ? 0 : state.proofCount());
        }
        out.append(" trials=");
        if (trials == null || trials.isEmpty()) {
            out.append("none");
        } else {
            List<LifeMasteryRepository.TrialRow> sorted = new ArrayList<>(trials);
            sorted.sort(Comparator.comparingInt(LifeMasteryRepository.TrialRow::jobId));
            StringJoiner joiner = new StringJoiner(",");
            for (LifeMasteryRepository.TrialRow trial : sorted) {
                joiner.add(LifeJobKey.fromStableId(trial.jobId()).name() + ":" + trial.choice()
                        + ":" + trial.status() + ":" + trial.progressXp());
            }
            out.append(joiner);
        }
        return out.toString();
    }

    private void handleSetMasteryXp(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage("使い方: /lifeadmin setmasteryxp <player> <JOB> <xp>");
            return;
        }
        Player target = onlinePlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("対象プレイヤーがオンラインではありません: " + args[1]);
            return;
        }
        LifeJobKey job = parseJobKey(args[2]);
        if (job == null) {
            sender.sendMessage("不明な職です: " + args[2]
                    + "（使えるのは MINER/HARVESTER_CHEF/ANGLER/BLACKSMITH/ALCHEMIST/ARCHITECT/EXPLORER）");
            return;
        }
        Long xpParsed = parseBoundedLong(args[3], 0L, LifeMasteryCatalog.MAX_XP);
        if (xpParsed == null) {
            sender.sendMessage("マスタリーXPは 0..250000 の整数で指定してください: " + args[3]);
            return;
        }
        long xp = xpParsed.longValue();
        int rank = LifeMasteryCatalog.rankForXp(xp);
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        boolean accepted = submitDbTask(() -> {
            boolean ok = service.adminSetMasteryXp(targetId, job, xp);
            runtime.runOnMain(() -> sender.sendMessage(ok
                    ? "lifeadmin setmasteryxp player=" + targetName + " job=" + job.name()
                            + " xp=" + xp + " rank=" + rank + " 完了"
                    : "lifeadmin setmasteryxp 失敗 player=" + targetName + " job=" + job.name()
                            + " xp=" + xp));
        });
        if (!accepted) {
            sender.sendMessage(LifeCommandLogic.BUSY_MESSAGE);
        }
    }

    private void handleGrantXp(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage("使い方: /lifeadmin grantxp <player> <JOB> <xp>");
            return;
        }
        Player target = onlinePlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("対象プレイヤーがオンラインではありません: " + args[1]);
            return;
        }
        LifeJobKey job = parseJobKey(args[2]);
        if (job == null) {
            sender.sendMessage("不明な職です: " + args[2]
                    + "（使えるのは MINER/HARVESTER_CHEF/ANGLER/BLACKSMITH/ALCHEMIST/ARCHITECT/EXPLORER）");
            return;
        }
        Long amountParsed = parseBoundedLong(args[3], 1L, 25_000L);
        if (amountParsed == null) {
            sender.sendMessage("XPは 1..25000 の整数で指定してください: " + args[3]);
            return;
        }
        long amount = amountParsed.longValue();
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        if (service.lifeSkillService().getJobLevel(targetId, job) < 100) {
            sender.sendMessage("lifeadmin grantxp 拒否 player=" + targetName + " job=" + job.name()
                    + " xp=" + amount + " Lv100 が必要です");
            return;
        }
        boolean accepted = submitDbTask(() -> {
            boolean ok = service.adminGrantMasteryXp(targetId, job, amount);
            runtime.runOnMain(() -> sender.sendMessage(ok
                    ? "lifeadmin grantxp player=" + targetName + " job=" + job.name()
                            + " xp=" + amount + " 完了"
                    : "lifeadmin grantxp 失敗 player=" + targetName + " job=" + job.name()
                            + " xp=" + amount));
        });
        if (!accepted) {
            sender.sendMessage(LifeCommandLogic.BUSY_MESSAGE);
        }
    }

    private void handleResetMastery(CommandSender sender, String[] args) {
        if (args.length < 2 || args[1] == null || args[1].isBlank()) {
            sender.sendMessage("使い方: /lifeadmin resetmastery <player>");
            return;
        }
        String name = args[1].trim();
        UUID uuid = resolveKnownUuid(name);
        if (uuid == null) {
            sender.sendMessage("プレイヤーが見つかりません: " + name);
            return;
        }
        String displayName = name;
        Player online = onlinePlayerExact(name);
        if (online != null) {
            displayName = online.getName();
        }
        final String displayNameFinal = displayName;
        boolean accepted = submitDbTask(() -> {
            boolean ok = service.adminResetMastery(uuid);
            runtime.runOnMain(() -> sender.sendMessage(ok
                    ? "lifeadmin resetmastery player=" + displayNameFinal + " 完了"
                    : "lifeadmin resetmastery 失敗 player=" + displayNameFinal));
        });
        if (!accepted) {
            sender.sendMessage(LifeCommandLogic.BUSY_MESSAGE);
        }
    }

    private void handleSetMain(CommandSender sender, String[] args) {
        if (args.length < 3 || args.length > 4) {
            sender.sendMessage("使い方: /lifeadmin setmain <player> <JOB> [JOB2]");
            return;
        }
        Player target = onlinePlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("対象プレイヤーがオンラインではありません: " + args[1]);
            return;
        }
        MainJobsParse parsed = parseMainJobs(List.of(args).subList(2, args.length));
        if (parsed.unknownRaw() != null) {
            sender.sendMessage("不明な職です: " + parsed.unknownRaw()
                    + "（使えるのは MINER/HARVESTER_CHEF/ANGLER/BLACKSMITH/ALCHEMIST/ARCHITECT/EXPLORER）");
            return;
        }
        if (parsed.duplicateJob() != null) {
            sender.sendMessage("メイン職が重複しています: " + parsed.duplicateJob().name());
            return;
        }
        if (!parsed.ok()) {
            sender.sendMessage("使い方: /lifeadmin setmain <player> <JOB> [JOB2]");
            return;
        }
        List<LifeJobKey> jobs = parsed.jobs();
        StringJoiner mains = new StringJoiner(",");
        for (LifeJobKey job : jobs) {
            mains.add(job.name());
        }
        UUID targetId = target.getUniqueId();
        String targetName = target.getName();
        List<LifeJobKey> sortedJobs = List.copyOf(jobs);
        boolean accepted = submitDbTask(() -> {
            boolean ok = service.adminSetMainJobs(targetId, sortedJobs);
            runtime.runOnMain(() -> sender.sendMessage(ok
                    ? "lifeadmin setmain player=" + targetName + " mains=" + mains + " 完了"
                    : "lifeadmin setmain 失敗 player=" + targetName + " mains=" + mains));
        });
        if (!accepted) {
            sender.sendMessage(LifeCommandLogic.BUSY_MESSAGE);
        }
    }

    private void handleGivePrep(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("使い方: /lifeadmin giveprep <player> <tool|potion|dish> [count]");
            return;
        }
        Player target = onlinePlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("対象プレイヤーがオンラインではありません: " + args[1]);
            return;
        }
        String kind = normalizePrepKind(args[2]);
        if (kind == null) {
            sender.sendMessage("種別は tool または potion または dish で指定してください: " + args[2]);
            return;
        }
        int count = 1;
        if (args.length >= 4) {
            Integer parsedCount = parseClampedCount(args[3]);
            if (parsedCount == null) {
                sender.sendMessage("個数は整数で指定してください: " + args[3]);
                return;
            }
            count = parsedCount.intValue();
        }
        ItemStack stack = LifeBossProcessedItems.createVerificationItem(kind, count);
        var leftover = target.getInventory().addItem(stack);
        for (ItemStack extra : leftover.values()) {
            if (extra != null && !extra.getType().isAir()) {
                target.getWorld().dropItemNaturally(target.getLocation(), extra);
            }
        }
        sender.sendMessage("lifeadmin giveprep player=" + target.getName()
                + " kind=" + kind + " count=" + count + " 付与しました");
    }

    static LifeJobKey parseJobKey(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return LifeJobKey.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Pure bounded-long parse for admin numeric arguments; null when invalid or out of range. */
    static Long parseBoundedLong(String raw, long minInclusive, long maxInclusive) {
        if (raw == null) {
            return null;
        }
        try {
            long value = Long.parseLong(raw.trim());
            return value < minInclusive || value > maxInclusive ? null : value;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Pure prep-kind normalisation; null when not tool/potion/dish. */
    static String normalizePrepKind(String raw) {
        if (raw == null) {
            return null;
        }
        String kind = raw.trim().toLowerCase(Locale.ROOT);
        return "tool".equals(kind) || "potion".equals(kind) || "dish".equals(kind) ? kind : null;
    }

    /** Pure give-count parse: null when non-numeric, otherwise clamped to 1..64. */
    static Integer parseClampedCount(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return Math.max(1, Math.min(64, value));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Pure {@code setmain} job-arg parse outcome (1..2 distinct jobs, sorted ascending). */
    record MainJobsParse(boolean ok, List<LifeJobKey> jobs, String unknownRaw,
                         LifeJobKey duplicateJob) {
    }

    static MainJobsParse parseMainJobs(List<String> raws) {
        if (raws == null || raws.isEmpty() || raws.size() > 2) {
            return new MainJobsParse(false, List.of(), null, null);
        }
        List<LifeJobKey> jobs = new ArrayList<>(raws.size());
        for (String raw : raws) {
            LifeJobKey job = parseJobKey(raw);
            if (job == null) {
                return new MainJobsParse(false, List.of(), raw, null);
            }
            if (jobs.contains(job)) {
                return new MainJobsParse(false, List.of(), null, job);
            }
            jobs.add(job);
        }
        jobs.sort(Comparator.comparingInt(LifeJobKey::stableId));
        return new MainJobsParse(true, List.copyOf(jobs), null, null);
    }

    private boolean submitDbTask(Runnable task) {
        try {
            return runtime.submitDbTask(task);
        } catch (RuntimeException ex) {
            logger().log(Level.FINE, "lifeadmin db submit failed", ex);
            return false;
        }
    }

    private Server server() {
        try {
            if (plugin != null && plugin.getServer() != null) {
                return plugin.getServer();
            }
        } catch (RuntimeException ignored) {
            // Fall through to the static lookup below.
        }
        try {
            return org.bukkit.Bukkit.getServer();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private Player onlinePlayerExact(String name) {
        Server server = server();
        if (server == null || name == null) {
            return null;
        }
        try {
            return server.getPlayerExact(name);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private UUID resolveKnownUuid(String name) {
        Player online = onlinePlayerExact(name);
        if (online != null) {
            return online.getUniqueId();
        }
        Server server = server();
        if (server == null) {
            return null;
        }
        try {
            OfflinePlayer cached = server.getOfflinePlayerIfCached(name);
            return cached == null ? null : cached.getUniqueId();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static NamespacedKey bossKey(String key) {
        return new NamespacedKey(BossResidueCatalog.PDC_NAMESPACE, key);
    }

    /** Same boss-to-base-material mapping the production creators use. */
    static Material baseMaterialFor(String bossId) {
        return switch (bossId.trim().toLowerCase(Locale.ROOT)) {
            case "nikillum" -> Material.IRON_INGOT;
            case "chogath" -> Material.AMETHYST_SHARD;
            case "ignis_rex" -> Material.BLAZE_POWDER;
            case "glacies_mech" -> Material.BLUE_ICE;
            case "ashvald" -> Material.NETHERITE_SCRAP;
            case "iron_warden" -> Material.NETHERITE_INGOT;
            case "arch_lich" -> Material.BONE;
            case "forge_titan" -> Material.MAGMA_CREAM;
            case "void_sovereign" -> Material.ENDER_EYE;
            default -> null;
        };
    }

    /** Mirrors the hunt/raid raw-residue creators (display name, lore, PDC set). */
    static ItemStack createRawResidue(BossResidueCatalog.Residue residue, int count) {
        Material material = baseMaterialFor(residue.bossId());
        if (material == null) {
            return null;
        }
        ItemStack stack = new ItemStack(material, Math.max(1, count));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(residue.displayName())
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(java.util.List.of(
                    Component.text("ボス残滓 — 生活職の加工素材（B-251）", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("取引不可・売却不可", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false)));
            var pdc = meta.getPersistentDataContainer();
            pdc.set(bossKey(BossResidueCatalog.PDC_BOSS_ID), PersistentDataType.STRING, residue.bossId());
            pdc.set(bossKey(BossResidueCatalog.PDC_RESIDUE_ID), PersistentDataType.STRING, residue.residueId());
            pdc.set(bossKey(BossResidueCatalog.PDC_TIER), PersistentDataType.INTEGER, residue.tier());
            pdc.set(bossKey(BossResidueCatalog.PDC_BOSS_ONLY), PersistentDataType.BYTE, (byte) 1);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** Mirrors the refined-residue creator (display name, lore, PDC set). */
    static ItemStack createRefinedResidue(BossResidueCatalog.Residue residue, int count) {
        Material material = baseMaterialFor(residue.bossId());
        if (material == null) {
            return null;
        }
        ItemStack stack = new ItemStack(material, Math.max(1, count));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(residue.refinedName(), NamedTextColor.GOLD)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(java.util.List.of(
                    Component.text("ボス残滓（精錬） — 生活職の加工素材（B-251）", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("取引不可・売却不可", NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false)));
            var pdc = meta.getPersistentDataContainer();
            pdc.set(bossKey(BossResidueCatalog.PDC_REFINED_ID), PersistentDataType.STRING, residue.refinedId());
            pdc.set(bossKey(BossResidueCatalog.PDC_BOSS_ONLY), PersistentDataType.BYTE, (byte) 1);
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
