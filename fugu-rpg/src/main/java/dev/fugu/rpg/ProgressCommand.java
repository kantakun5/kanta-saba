package dev.fugu.rpg;

import dev.fugu.rpg.catchup.CatchUpBonus;
import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import dev.fugu.rpg.tab.AfkTracker;
import dev.fugu.rpg.tab.JobsSummary;
import dev.fugu.rpg.tab.TabRpgControl;
import dev.fugu.rpg.tab.TabRpgPreferences;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class ProgressCommand implements CommandExecutor {
    private final LifetimeXpStore xpStore;
    private final SkillPointService skillPoints;
    private final AttackTreeService attackTree;
    private final CatchUpBonus catchUp;
    private final TabRpgControl tabControl;

    public ProgressCommand(
            LifetimeXpStore xpStore,
            SkillPointService skillPoints,
            AttackTreeService attackTree,
            CatchUpBonus catchUp,
            TabRpgControl tabControl) {
        this.xpStore = xpStore;
        this.skillPoints = skillPoints;
        this.attackTree = attackTree;
        this.catchUp = catchUp;
        this.tabControl = tabControl;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length >= 1 && args[0].equalsIgnoreCase("grant")) {
            return grant(sender, args);
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("set")) {
            return setXp(sender, args);
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("tab")) {
            return tab(sender, args);
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("jobs")) {
            return jobs(sender, args);
        }
        if (args.length == 0 && sender instanceof Player player) {
            return show(player, player);
        }
        if (args.length == 1) {
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                sender.sendMessage("プレイヤーが見つかりません: " + args[0]);
                return true;
            }
            return show(sender, target);
        }
        sender.sendMessage("/progress [grant <amount>|set <amount>|<player>|tab|jobs]");
        return true;
    }

    private boolean show(CommandSender sender, Player target) {
        int spent = attackTree.spentSp(target.getUniqueId());
        int earned = skillPoints.totalSpEarned(target.getUniqueId());
        sender.sendMessage(
                "生涯XP="
                        + xpStore.get(target.getUniqueId())
                        + " SP="
                        + earned
                        + " (使用 "
                        + spent
                        + " / 残 "
                        + Math.max(0, earned - spent)
                        + ")");
        sender.sendMessage("攻撃ノード: " + attackTree.unlocked(target.getUniqueId()));
        for (String line : catchUp.lines(target.getUniqueId())) {
            sender.sendMessage(line);
        }
        return true;
    }

    /** TAB visibility and the current AFK/Jobs view of the sender. */
    private boolean tab(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤーのみ");
            return true;
        }
        TabRpgPreferences preferences = tabControl.preferences();
        if (args.length == 1) {
            showTabStatus(player, preferences);
            return true;
        }
        if (args.length == 3 && "xp".equalsIgnoreCase(args[1])) {
            Boolean visible = parseVisibility(args[2]);
            if (visible == null) {
                sender.sendMessage("/progress tab xp public|hidden");
                return true;
            }
            preferences.setLifetimeXpPublic(player.getUniqueId(), visible);
            sender.sendMessage("TABの生涯XP: " + (visible ? "公開" : "非公開"));
            return true;
        }
        if (args.length == 3 && "afk".equalsIgnoreCase(args[1])) {
            Boolean visible = parseVisibility(args[2]);
            if (visible == null) {
                sender.sendMessage("/progress tab afk public|hidden");
                return true;
            }
            preferences.setAfkPublic(player.getUniqueId(), visible);
            sender.sendMessage("TABのAFK: " + (visible ? "公開" : "非公開"));
            return true;
        }
        sender.sendMessage("/progress tab | /progress tab xp public|hidden | /progress tab afk public|hidden");
        return true;
    }

    private void showTabStatus(Player player, TabRpgPreferences preferences) {
        TabRpgPreferences.PlayerPreferences prefs = preferences.effective(player.getUniqueId());
        if (preferences.corrupt()) {
            player.sendMessage("TAB設定ファイルが壊れているため、生涯XPとAFKは非公開で扱っています。");
        }
        player.sendMessage(
                "TAB: 生涯XP="
                        + (prefs.lifetimeXpPublic() ? "公開" : "非公開")
                        + " AFK="
                        + (prefs.afkPublic() ? "公開" : "非公開"));
        AfkTracker.Status status = tabControl.afk().status(player.getUniqueId());
        String afkNow =
                switch (status) {
                    case ACTIVE -> "活動中";
                    case AFK -> "AFK";
                    case UNKNOWN -> "未定";
                };
        player.sendMessage("TAB: いま " + afkNow + " (" + afkThresholdText() + ")");
        player.sendMessage("TAB: Jobs=" + jobsLine(player, prefs));
        player.sendMessage("/progress tab xp public|hidden | /progress tab afk public|hidden");
        player.sendMessage("/progress jobs で職一覧と代表の選択");
    }

    private String jobsLine(Player player, TabRpgPreferences.PlayerPreferences prefs) {
        if (!tabControl.jobsPresent()) {
            return "取得不可 ?";
        }
        Optional<List<JoinedJob>> read = tabControl.joinedJobs(player);
        if (read.isEmpty()) {
            return "取得不可 ?";
        }
        List<JoinedJob> joined = read.get();
        if (joined.isEmpty()) {
            return "未加入 —";
        }
        Optional<JoinedJob> representative =
                JobsSummary.representative(joined, prefs.representativeJob());
        if (representative.isEmpty()) {
            return "未定";
        }
        String source = prefs.representativeJob().isBlank() ? "先頭" : "選択";
        return JobsSummary.summaryWithSource(joined, representative.get(), source);
    }

    /** Detail list of all joined jobs, plus the one representative choice. */
    private boolean jobs(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤーのみ");
            return true;
        }
        if (args.length >= 2 && "clear".equalsIgnoreCase(args[1])) {
            tabControl.clearRepresentative(player);
            sender.sendMessage("代表Jobsの選択を解除しました（次は先頭の職）");
            return true;
        }
        if (args.length >= 2) {
            String raw = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
            TabRpgControl.SelectResult result = tabControl.selectRepresentative(player, raw);
            switch (result) {
                case SELECTED ->
                        sender.sendMessage("代表Jobsを「" + raw + "」にしました");
                case UNKNOWN_JOB ->
                        sender.sendMessage("加入していない職です: " + raw + " (/progress jobs で一覧)");
                case NO_JOBS ->
                        sender.sendMessage("Jobs未加入（—）のため代表を選べません");
                case UNAVAILABLE ->
                        sender.sendMessage("Jobsから取得できません（?）。Jobsの導入/起動を確認してください。");
            }
            return true;
        }
        Optional<List<JoinedJob>> read = tabControl.joinedJobs(player);
        if (read.isEmpty()) {
            sender.sendMessage("Jobsから取得できません（?）。Jobsの導入/起動を確認してください。");
            return true;
        }
        List<JoinedJob> joined = read.get();
        if (joined.isEmpty()) {
            sender.sendMessage("Jobs未加入（—）");
            return true;
        }
        String saved = tabControl.preferences().representativeJob(player.getUniqueId());
        Optional<JoinedJob> representative = JobsSummary.representative(joined, saved);
        sender.sendMessage("加入中 Jobs: " + joined.size() + "件");
        for (int i = 0; i < joined.size(); i++) {
            JoinedJob job = joined.get(i);
            boolean isRepresentative =
                    representative.isPresent() && representative.get().name().equals(job.name());
            sender.sendMessage(
                    " "
                            + (i + 1)
                            + ". "
                            + job.name()
                            + (job.hasLevel() ? " Lv" + job.level() : "")
                            + (isRepresentative ? " [代表]" : ""));
        }
        if (representative.isPresent()) {
            sender.sendMessage(
                    "TAB表示: "
                            + JobsSummary.summaryWithSource(
                                    joined,
                                    representative.get(),
                                    saved.isBlank() ? "先頭" : "選択"));
        }
        tabControl
                .papiAgrees(player, joined)
                .ifPresent(
                        agrees ->
                                sender.sendMessage(
                                        "jobsr確認: "
                                                + (agrees ? "一致" : "不一致（TABは未定）")));
        sender.sendMessage("/progress jobs <職名> で代表を選択 / /progress jobs clear で解除");
        return true;
    }

    /** AFK threshold text following the configured {@code tab.afk-seconds} (via the tracker). */
    private String afkThresholdText() {
        long afkMillis = tabControl.afk().afkMillis();
        if (afkMillis <= 0L) {
            return "AFK判定なし";
        }
        long seconds = afkMillis / 1000L;
        return seconds % 60L == 0L
                ? "無操作" + (seconds / 60L) + "分でAFK"
                : "無操作" + seconds + "秒でAFK";
    }

    private static Boolean parseVisibility(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "public", "公開" -> Boolean.TRUE;
            case "hidden", "非公開" -> Boolean.FALSE;
            default -> null;
        };
    }

    private boolean grant(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.progress.grant")) {
            sender.sendMessage("権限がありません (fugu.progress.grant)");
            return true;
        }
        Subject subject = subject(sender, args, "/progress grant <amount> または /progress grant <player> <amount>");
        if (subject == null) {
            return true;
        }
        if (subject.amount <= 0) {
            sender.sendMessage("amount は正の整数");
            return true;
        }
        if (!xpStore.tryAddAndSave(subject.player.getUniqueId(), subject.amount)) {
            sender.sendMessage("生涯XPデータの読み込み・保存異常により保護中のため付与できません");
            return true;
        }
        long total = xpStore.get(subject.player.getUniqueId());
        int earned = skillPoints.totalSpEarned(subject.player.getUniqueId());
        sender.sendMessage("生涯XP付与 +" + subject.amount + " → 合計=" + total + " SP=" + earned);
        return true;
    }

    private boolean setXp(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.progress.grant")) {
            sender.sendMessage("権限がありません (fugu.progress.grant)");
            return true;
        }
        Subject subject = subject(sender, args, "/progress set <amount> または /progress set <player> <amount>");
        if (subject == null) {
            return true;
        }
        if (subject.amount < 0) {
            sender.sendMessage("amount は 0 以上");
            return true;
        }
        if (!catchUp.trySetProgress(subject.player.getUniqueId(), subject.amount)) {
            sender.sendMessage("成長データの読み込み・保存異常により保護中のため変更できません");
            return true;
        }
        int earned = skillPoints.totalSpEarned(subject.player.getUniqueId());
        sender.sendMessage(
                "生涯XPを "
                        + subject.amount
                        + " にした → 合計="
                        + xpStore.get(subject.player.getUniqueId())
                        + " SP="
                        + earned
                        + " (追いつきの進捗も "
                        + subject.amount
                        + ")");
        return true;
    }

    private Subject subject(CommandSender sender, String[] args, String usage) {
        if (args.length == 2 && sender instanceof Player player) {
            Long amount = parseAmount(sender, args[1]);
            if (amount == null) {
                return null;
            }
            return new Subject(player, amount);
        }
        if (args.length == 3) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage("プレイヤーが見つかりません: " + args[1]);
                return null;
            }
            Long amount = parseAmount(sender, args[2]);
            if (amount == null) {
                return null;
            }
            return new Subject(target, amount);
        }
        sender.sendMessage(usage);
        return null;
    }

    private static Long parseAmount(CommandSender sender, String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            sender.sendMessage("数値が不正: " + text);
            return null;
        }
    }

    private static final class Subject {
        private final Player player;
        private final long amount;

        private Subject(Player player, long amount) {
            this.player = player;
            this.amount = amount;
        }
    }
}
