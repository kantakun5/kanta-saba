package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPassiveTree;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.RuneTreeRegistry;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatRoll;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Unified /combat hub command plus backward-compatible /class, /loadout, /passives, /elite, /fuguskill, /skillforge. */
public final class CombatCommand implements CommandExecutor, TabCompleter {
    static final String STORE_DEGRADED_MESSAGE = "§c戦闘データの読み込み異常により保護中のため操作できません。";

    private final CombatGui gui;
    private final SkillService skills;
    private final CrazyEliteService crazy;
    private final ClassService classes;
    private final SkillItemFactory items;
    private final CooldownService cooldowns;
    private final SoulService souls;
    private final SkillForgeGui forge;
    private final SkillForgeService forgeService;
    private final CombatStatsService statsService;
    private final PassiveService passives;
    private final CombatModeService modeService;
    private final TrainingDummyService dummyService;
    private final PlayerCombatStore store;
    private ComboMacroService macroService;
    private CombatTreeService treeService;
    private CombatStudioService studioService;
    private RuneTreeBridge runeTreeBridge;
    private CombatCompanionBridge companionBridge;
    private CombatEquipmentProvider equipmentProvider;

    public CombatCommand(
            CombatGui gui,
            SkillService skills,
            CrazyEliteService crazy,
            ClassService classes,
            SkillItemFactory items,
            CooldownService cooldowns,
            SoulService souls,
            SkillForgeGui forge,
            SkillForgeService forgeService,
            CombatStatsService statsService,
            PassiveService passives,
            CombatModeService modeService,
            TrainingDummyService dummyService,
            PlayerCombatStore store) {
        this.gui = gui;
        this.skills = skills;
        this.crazy = crazy;
        this.classes = classes;
        this.items = items;
        this.cooldowns = cooldowns;
        this.souls = souls;
        this.forge = forge;
        this.forgeService = forgeService;
        this.statsService = statsService;
        this.passives = passives;
        this.modeService = modeService;
        this.dummyService = dummyService;
        this.store = store;
    }

    private boolean isStoreDegraded() {
        return store != null && !store.ensureHealthy();
    }

    private boolean rejectIfStoreDegraded(Player player) {
        if (!isStoreDegraded()) {
            return false;
        }
        player.sendMessage(STORE_DEGRADED_MESSAGE);
        return true;
    }

    public void setMacroService(ComboMacroService macroService) {
        this.macroService = macroService;
    }

    public void setTreeService(CombatTreeService treeService) {
        this.treeService = treeService;
    }

    public void setStudioService(CombatStudioService studioService) {
        this.studioService = studioService;
    }

    public void setRuneTreeBridge(RuneTreeBridge runeTreeBridge) {
        this.runeTreeBridge = runeTreeBridge;
    }

    public void setCompanionBridge(CombatCompanionBridge companionBridge) {
        this.companionBridge = companionBridge;
    }

    public void setEquipmentProvider(CombatEquipmentProvider equipmentProvider) {
        this.equipmentProvider = equipmentProvider;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // B-238 admin dummy commands are console/RCON capable and permission-gated inside.
        if ("combat".equalsIgnoreCase(command.getName())
                && args.length >= 1
                && "admin".equalsIgnoreCase(args[0])) {
            combatAdmin(sender, args);
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤーのみ実行できます");
            return true;
        }
        if (!player.hasPermission("fugu.combat.use")) {
            player.sendMessage("§c権限がありません (fugu.combat.use)");
            return true;
        }
        String name = command.getName().toLowerCase(Locale.ROOT);
        switch (name) {
            case "combat" -> combat(player, args);
            case "class" -> {
                if (args.length >= 1) {
                    if (!rejectIfStoreDegraded(player)) {
                        CombatJob.fromId(args[0])
                                .ifPresentOrElse(
                                        job -> classes.select(player, job),
                                        () ->
                                                player.sendMessage(
                                                        "§e/class <hunter|warrior|mage|assassin|priest|necromancer>"));
                    }
                } else {
                    gui.openClass(player);
                }
            }
            case "loadout" -> {
                if (args.length >= 3 && "set".equalsIgnoreCase(args[0])) {
                    if (rejectIfStoreDegraded(player)) {
                        break;
                    }
                    try {
                        int slot = Integer.parseInt(args[1]);
                        if (slot < 1 || slot > 6) {
                            player.sendMessage("§eスロットは 1〜6");
                        } else {
                            gui.setLoadoutSlot(player, slot - 1, args[2]);
                        }
                    } catch (NumberFormatException ex) {
                        player.sendMessage("§eスロットは 1〜6");
                    }
                } else {
                    gui.openLoadout(player);
                }
            }
            case "passives" -> passivesCmd(player, args);
            case "fuguskill" -> cast(player, args);
            case "skillforge" -> skillforge(player, args);
            case "elite" -> elite(player, args);
            default -> {
                return true;
            }
        }
        return true;
    }

    private void combat(Player player, String[] args) {
        if (args.length == 0) {
            gui.openHub(player);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "class" -> {
                if (args.length >= 2) {
                    if (!rejectIfStoreDegraded(player)) {
                        CombatJob.fromId(args[1])
                                .ifPresentOrElse(
                                        job -> classes.select(player, job),
                                        () ->
                                                player.sendMessage(
                                                        "§e/combat class <hunter|warrior|mage|assassin|priest|necromancer>"));
                    }
                } else {
                    gui.openClass(player);
                }
            }
            case "skill" -> {
                if (args.length != 2) {
                    player.sendMessage("§e/combat skill <1-6>");
                } else {
                    cast(player, new String[] {args[1]});
                }
            }
            case "loadout" -> {
                if (args.length >= 4 && "set".equalsIgnoreCase(args[1])) {
                    if (rejectIfStoreDegraded(player)) {
                        break;
                    }
                    try {
                        int slot = Integer.parseInt(args[2]);
                        if (slot < 1 || slot > 6) {
                            player.sendMessage("§eスロットは 1〜6");
                        } else {
                            gui.setLoadoutSlot(player, slot - 1, args[3]);
                        }
                    } catch (NumberFormatException ex) {
                        player.sendMessage("§eスロットは 1〜6");
                    }
                } else {
                    gui.openLoadout(player);
                }
            }
            case "give" -> {
                if (!player.hasPermission("fugu.combat.admin")) {
                    player.sendMessage("§cOPのみ (fugu.combat.admin)");
                } else {
                    giveSkill(player, args);
                }
            }
            case "mode" -> {
                if (rejectIfStoreDegraded(player)) {
                    break;
                }
                if (args.length < 2 || "toggle".equalsIgnoreCase(args[1])) {
                    modeService.toggleMode(player);
                } else if ("combat".equalsIgnoreCase(args[1])) {
                    modeService.setMode(player, CombatMode.COMBAT);
                } else if ("life".equalsIgnoreCase(args[1])) {
                    modeService.setMode(player, CombatMode.LIFE);
                } else {
                    player.sendMessage("§e/combat mode [combat|life|toggle]");
                }
            }
            case "migrate" -> {
                if (rejectIfStoreDegraded(player)) {
                    break;
                }
                int migrated = statsService.migratePaperSkills(player);
                passives.apply(player);
                player.sendMessage(
                        migrated > 0
                                ? "§a紙スキル " + migrated + "個を仮想倉庫へ取り込みました"
                                : "§eインベントリに取り込める紙スキルがありません");
            }
            case "dummy" -> combatDummy(player, args);
            case "admin" -> combatAdmin(player, args);
            case "autoequip" -> {
                if (rejectIfStoreDegraded(player)) {
                    break;
                }
                int count = statsService.autoEquipBest(player);
                passives.apply(player);
                player.sendMessage("§a最適スキル " + count + "枠を自動装備しました");
            }
            case "macro" -> combatMacro(player, args);
            case "xp" -> combatXp(player, args);
            case "runexp" -> combatRunexp(player, args);
            case "rune" -> combatRune(player, args);
            case "studio" -> combatStudio(player, args);
            case "status" -> {
                CombatPlayer data = store.getOrCreate(player);
                String jobName = data.job() == null ? "未選択" : data.job().display();
                player.sendMessage(
                        "§e[Combat] ジョブ:"
                                + jobName
                                + " / モード:"
                                + data.mode().display()
                                + " / ソウル:"
                                + souls.souls(player)
                                + "/"
                                + souls.cap(player)
                                + " / 証:"
                                + data.proofs()
                                + " / 仮想倉庫:"
                                + data.storage().size()
                                + " / 紙:"
                                + statsService.countPaperSkills(player));
            }
            default ->
                    player.sendMessage(
                            player.hasPermission("fugu.combat.admin")
                                    ? "§e/combat [class|mode|migrate|dummy|autoequip|macro|skill|loadout|rune|runexp|xp|studio|give|status]"
                                    : "§e/combat [class|mode|migrate|dummy|autoequip|macro|skill|loadout|rune|status]");
        }
    }

    /** B-238 two-step dummy purchase: {@code /combat dummy [confirm <quoteId>]}. */
    private void combatDummy(Player player, String[] args) {
        if (equipmentProvider == null) {
            player.sendMessage("§c共通購入サービスが利用できません");
            return;
        }
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        if (args.length == 1) {
            equipmentProvider.requestDummyQuoteFromCommand(player);
            return;
        }
        if (args.length == 3 && "confirm".equalsIgnoreCase(args[1])) {
            equipmentProvider.confirmDummyQuoteFromCommand(player, args[2]);
            return;
        }
        player.sendMessage("§e/combat dummy [confirm <見積ID>]");
    }

    /**
     * Strict admin gate (design §2.2, Gate-3 P2): only the console/RCON sender or an explicit
     * {@code fugu.combat.admin} holder passes — other non-player senders (and players without
     * the permission, OP or not) never pass by type alone. Pure sender predicate for tests.
     */
    static boolean isCombatAdminAllowed(CommandSender sender) {
        return (sender instanceof org.bukkit.command.ConsoleCommandSender)
                || sender.hasPermission("fugu.combat.admin");
    }

    /** B-238 admin dummy commands (design §2.2), gated by {@link #isCombatAdminAllowed}. */
    private void combatAdmin(CommandSender sender, String[] args) {
        boolean allowed = isCombatAdminAllowed(sender);
        if (!allowed) {
            sender.sendMessage("§cOPのみ (fugu.combat.admin)");
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(
                    "§e/combat admin <dummy <player>|dummy-backfill-scan|dummy-resolve <uuid> <confirm-removed|confirm-active> --evidence-id <id>>");
            return;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "dummy" -> {
                if (args.length != 3) {
                    sender.sendMessage("§e/combat admin dummy <player>");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    target = Bukkit.getPlayer(args[2]);
                }
                if (target == null) {
                    sender.sendMessage("§cプレイヤーが見つかりません: " + args[2]);
                    return;
                }
                // 案A ownership cap (<= 2) is verified before any grant: placement ledger +
                // live inventory + Core AVAILABLE mail + non-terminal orders. Any unavailable
                // source refuses the grant fail-closed (see CombatEquipmentProvider).
                if (equipmentProvider == null) {
                    sender.sendMessage("§c所有数の確認サービスが利用できないため配布できません");
                    return;
                }
                equipmentProvider.grantAdminDummyIfWithinLimit(sender, target);
            }
            case "dummy-backfill-scan" -> {
                if (args.length != 2) {
                    sender.sendMessage("§e/combat admin dummy-backfill-scan");
                    return;
                }
                dummyService.startBackfillScan(sender);
            }
            case "dummy-resolve" -> {
                if (args.length != 6
                        || !"--evidence-id".equalsIgnoreCase(args[4])
                        || args[5].isBlank()) {
                    sender.sendMessage(
                            "§e/combat admin dummy-resolve <uuid> <confirm-removed|confirm-active> --evidence-id <id>");
                    return;
                }
                java.util.UUID entityUuid;
                try {
                    entityUuid = java.util.UUID.fromString(args[2]);
                } catch (IllegalArgumentException ex) {
                    sender.sendMessage("§cUUIDの形式が不正です: " + args[2]);
                    return;
                }
                boolean confirmRemoved;
                if ("confirm-removed".equalsIgnoreCase(args[3])) {
                    confirmRemoved = true;
                } else if ("confirm-active".equalsIgnoreCase(args[3])) {
                    confirmRemoved = false;
                } else {
                    sender.sendMessage(
                            "§e/combat admin dummy-resolve <uuid> <confirm-removed|confirm-active> --evidence-id <id>");
                    return;
                }
                dummyService.resolvePendingAdmin(entityUuid, confirmRemoved, args[5], sender);
            }
            default ->
                    sender.sendMessage(
                            "§e/combat admin <dummy <player>|dummy-backfill-scan|dummy-resolve <uuid> <confirm-removed|confirm-active> --evidence-id <id>>");
        }
    }

    private void combatMacro(Player player, String[] args) {
        if (args.length < 2) {
            gui.openMacro(player);
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "run" -> {
                if (macroService != null) {
                    macroService.trigger(player);
                }
            }
            case "show" -> {
                CombatPlayer data = store.getOrCreate(player);
                List<Integer> seq = data.effectiveMacro();
                player.sendMessage(
                        "§e[マクロ] "
                                + formatOneBased(seq)
                                + (data.macro().isEmpty() ? " (デフォルト)" : " (カスタム)"));
            }
            case "clear" -> {
                if (rejectIfStoreDegraded(player)) {
                    return;
                }
                CombatPlayer data = store.getOrCreate(player);
                data.macro(List.of());
                store.save(data);
                player.sendMessage("§eカスタムマクロをクリアしました（未設定時はデフォルト [3, 1, 2]）");
            }
            case "set" -> {
                if (rejectIfStoreDegraded(player)) {
                    return;
                }
                if (args.length < 3) {
                    player.sendMessage("§e/combat macro set <1-6> [1-6... 最大5枠]");
                    return;
                }
                List<Integer> slots = new ArrayList<>();
                for (int i = 2; i < args.length && slots.size() < ComboMacroService.MAX_STEPS; i++) {
                    try {
                        int oneBased = Integer.parseInt(args[i]);
                        if (oneBased < 1 || oneBased > 6) {
                            player.sendMessage("§cスロット番号は 1〜6 で指定してください: " + args[i]);
                            return;
                        }
                        slots.add(oneBased - 1);
                    } catch (NumberFormatException ex) {
                        player.sendMessage("§cスロット番号は数字 1〜6 で指定してください: " + args[i]);
                        return;
                    }
                }
                CombatPlayer data = store.getOrCreate(player);
                data.macro(slots);
                store.save(data);
                player.sendMessage("§aマクロを設定しました: " + formatOneBased(data.effectiveMacro()));
            }
            default -> player.sendMessage("§e/combat macro [run|show|clear|set <1-6>...]");
        }
    }

    private void combatXp(Player player, String[] args) {
        if (!player.hasPermission("fugu.combat.admin")) {
            player.sendMessage("§cOPのみ (fugu.combat.admin)");
            return;
        }
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        if (args.length < 3 || !"add".equalsIgnoreCase(args[1])) {
            player.sendMessage("§e/combat xp add <amount>");
            return;
        }
        long amount;
        try {
            amount = Long.parseLong(args[2]);
        } catch (NumberFormatException ex) {
            player.sendMessage("§c数値を指定してください");
            return;
        }
        if (amount <= 0L) {
            player.sendMessage("§c1以上の数値を指定してください");
            return;
        }
        if (treeService == null) {
            player.sendMessage("§cツリーサービスが利用できません");
            return;
        }
        int gainedSp = treeService.grantCombatXp(player, amount, "コマンド");
        CombatPlayer data = store.getOrCreate(player);
        player.sendMessage(
                "§a戦闘XP +"
                        + amount
                        + " (累計戦闘XP: "
                        + data.combatXp()
                        + " / 残SP: "
                        + treeService.availableSp(player)
                        + (gainedSp > 0 ? " / SP +" + gainedSp : "")
                        + ")");
    }

    private void combatRunexp(Player player, String[] args) {
        if (!player.hasPermission("fugu.combat.admin")) {
            player.sendMessage("§cOPのみ (fugu.combat.admin)");
            return;
        }
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        if (args.length < 3) {
            player.sendMessage("§e/combat runexp <combat|life|job> <amount>");
            return;
        }
        String poolArg = args[1].toLowerCase(Locale.ROOT);
        long amount;
        try {
            amount = Long.parseLong(args[2]);
        } catch (NumberFormatException ex) {
            player.sendMessage("§c数値を指定してください");
            return;
        }
        if (amount <= 0L) {
            player.sendMessage("§c1以上の数値を指定してください");
            return;
        }
        if (treeService == null) {
            player.sendMessage("§cツリーサービスが利用できません");
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        java.util.UUID id = player.getUniqueId();
        switch (poolArg) {
            case "combat" -> {
                treeService.grantCombatXp(player, amount, "コマンド");
                player.sendMessage(
                        "§a[戦闘ルーンXP] +"
                                + amount
                                + " (累計XP: "
                                + data.combatXp()
                                + " / 戦闘SP: "
                                + treeService.combatPoolAvailableSp(id)
                                + "/"
                                + treeService.combatPoolTotalSp(id)
                                + ")");
            }
            case "life" -> {
                treeService.grantLifeXp(player, amount);
                player.sendMessage(
                        "§a[生活ルーンXP] +"
                                + amount
                                + " (累計XP: "
                                + data.lifeXp()
                                + " / 生活SP: "
                                + treeService.lifePoolAvailableSp(id)
                                + "/"
                                + treeService.lifePoolTotalSp(id)
                                + ")");
            }
            case "job" -> {
                if (data.job() == null) {
                    player.sendMessage("§cジョブが未選択です。/combat class で選択してください");
                    return;
                }
                treeService.grantJobXp(player, data.job(), amount);
                player.sendMessage(
                        "§a["
                                + data.job().display()
                                + "ルーンXP] +"
                                + amount
                                + " (累計XP: "
                                + data.jobXp(data.job())
                                + " / 職SP: "
                                + treeService.jobPoolAvailableSp(id, data.job())
                                + "/"
                                + treeService.jobPoolTotalSp(id, data.job())
                                + ")");
            }
            default -> {
                player.sendMessage("§e/combat runexp <combat|life|job> <amount>");
                return;
            }
        }
        if (runeTreeBridge != null) {
            runeTreeBridge.pushSummarySilent(player);
        }
    }

    private void combatRune(Player player, String[] args) {
        if (treeService == null) {
            player.sendMessage("§cツリーサービスが利用できません");
            return;
        }
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        if (args.length < 3) {
            player.sendMessage("§e/combat rune <unlock|toggle|respec> <arg>");
            return;
        }
        String op = args[1].toLowerCase(Locale.ROOT);
        String arg = args[2];
        boolean inCombat = modeService != null && modeService.inCombat(player);
        CombatTreeService.ActionResult result;
        switch (op) {
            case "unlock" -> result = treeService.unlockRune(player, arg);
            case "toggle" -> result = treeService.toggleRuneEquip(player, arg, inCombat);
            case "respec" -> {
                String target = arg.toLowerCase(Locale.ROOT);
                if ("combat".equals(target)) {
                    result = treeService.respecRunePool(player, RuneTreeRegistry.Pool.COMBAT, null, inCombat);
                } else if ("life".equals(target)) {
                    result = treeService.respecRunePool(player, RuneTreeRegistry.Pool.LIFE, null, inCombat);
                } else if ("job".equals(target)) {
                    result =
                            treeService.respecRunePool(
                                    player,
                                    RuneTreeRegistry.Pool.JOB,
                                    store.getOrCreate(player).job(),
                                    inCombat);
                } else if (target.startsWith("job:")) {
                    CombatJob j = CombatJob.fromId(target.substring(4)).orElse(null);
                    result = treeService.respecRunePool(player, RuneTreeRegistry.Pool.JOB, j, inCombat);
                } else {
                    player.sendMessage("§e/combat rune respec <combat|life|job|job:<jobId>>");
                    return;
                }
            }
            default -> {
                player.sendMessage("§e/combat rune <unlock|toggle|respec> <arg>");
                return;
            }
        }
        player.sendMessage((result.ok() ? "§a" : "§c") + result.message());
        if (result.ok()) {
            if (runeTreeBridge != null) {
                runeTreeBridge.pushSummarySilent(player);
            }
            if (companionBridge != null) {
                companionBridge.pushImmediate(player, result.message());
            }
        }
    }

    private void combatStudio(Player player, String[] args) {
        if (!player.hasPermission("fugu.combat.admin")) {
            player.sendMessage("§cOPのみ (fugu.combat.admin)");
            return;
        }
        if (studioService == null) {
            player.sendMessage("§cスタジオサービスが利用できません");
            return;
        }
        if (args.length < 2 || "list".equalsIgnoreCase(args[1])) {
            boolean inStudio = studioService.isInStudio(player.getUniqueId());
            boolean companionReady = studioService.isCompanionListening(player);
            player.sendMessage(
                    "§e[Studio] 状態: "
                            + (inStudio ? "稼働中" : "停止")
                            + " / 全体稼働: "
                            + studioService.activeStudioCount()
                            + " / Companion: "
                            + (companionReady ? "接続済み" : "未接続"));
            player.sendMessage(
                    "§7代表モーションID: "
                            + String.join(", ", CombatStudioService.CANONICAL_CLIPS)
                            + " (任意 ^[a-z0-9_-]{1,48}$ 可)");
            player.sendMessage(
                    "§e/combat studio <enter|exit|play <id> [speed]|pause|stop|frame <N>|speed <0.05-2.0>|reload|capture <id> [tag]|list>");
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "enter" -> studioService.enter(player);
            case "exit" -> studioService.exit(player);
            case "play" -> {
                if (args.length < 3) {
                    player.sendMessage("§e/combat studio play <motionId> [speed]");
                    return;
                }
                float speed = 1.0f;
                if (args.length >= 4) {
                    try {
                        speed = Float.parseFloat(args[3]);
                    } catch (NumberFormatException ex) {
                        player.sendMessage("§c再生速度は数値で指定してください (例: 0.25, 1.0)");
                        return;
                    }
                }
                studioService.play(player, args[2], speed);
            }
            case "pause" -> studioService.pause(player);
            case "stop" -> studioService.stopPlayback(player);
            case "frame" -> {
                if (args.length < 3) {
                    player.sendMessage("§e/combat studio frame <N>");
                    return;
                }
                int frame;
                try {
                    frame = Integer.parseInt(args[2]);
                } catch (NumberFormatException ex) {
                    player.sendMessage("§cフレーム番号は整数で指定してください (0〜10000)");
                    return;
                }
                studioService.frame(player, frame);
            }
            case "speed" -> {
                if (args.length < 3) {
                    player.sendMessage("§e/combat studio speed <0.05-2.0>");
                    return;
                }
                float speed;
                try {
                    speed = Float.parseFloat(args[2]);
                } catch (NumberFormatException ex) {
                    player.sendMessage("§c再生速度は数値で指定してください (0.05〜2.0)");
                    return;
                }
                studioService.speed(player, speed);
            }
            case "reload" -> studioService.reload(player);
            case "capture" -> {
                if (args.length < 3) {
                    player.sendMessage("§e/combat studio capture <motionId> [tag]");
                    return;
                }
                StringBuilder tagBuilder = new StringBuilder();
                for (int i = 3; i < args.length; i++) {
                    if (i > 3) {
                        tagBuilder.append(' ');
                    }
                    tagBuilder.append(args[i]);
                }
                studioService.capture(player, args[2], tagBuilder.toString());
            }
            default ->
                    player.sendMessage(
                            "§e/combat studio <enter|exit|play <id> [speed]|pause|stop|frame <N>|speed <0.05-2.0>|reload|capture <id> [tag]|list>");
        }
    }

    private void passivesCmd(Player player, String[] args) {
        if (args.length == 0) {
            if (runeTreeBridge != null && runeTreeBridge.openTree(player, "combat")) {
                return;
            }
            gui.openPassives(player);
            return;
        }
        if (treeService == null) {
            gui.openPassives(player);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reset" -> {
                if (rejectIfStoreDegraded(player)) {
                    return;
                }
                boolean inCombat = modeService != null && modeService.inCombat(player);
                CombatTreeService.ActionResult result = treeService.respec(player, inCombat);
                player.sendMessage((result.ok() ? "§a" : "§c") + result.message());
            }
            case "unlock" -> {
                if (rejectIfStoreDegraded(player)) {
                    return;
                }
                if (args.length < 2) {
                    player.sendMessage("§e/passives unlock <nodeId>");
                    return;
                }
                CombatTreeService.ActionResult result = treeService.unlock(player, args[1]);
                player.sendMessage((result.ok() ? "§a" : "§c") + result.message());
            }
            case "status" -> {
                treeService.syncAndMigrate(player);
                CombatPlayer data = store.getOrCreate(player);
                int total = treeService.totalSp(player);
                int spent = treeService.spentSp(player);
                int avail = treeService.availableSp(player);
                player.sendMessage(
                        "§e[パッシブ] SP: "
                                + avail
                                + "/"
                                + total
                                + " (消費 " + spent + ") / 戦闘XP: "
                                + data.combatXp()
                                + " / 生涯XP: "
                                + data.migratedLifetimeXp()
                                + " / 習得: "
                                + data.passives().size()
                                + "/"
                                + CombatPassiveTree.all().size());
                if (!data.passives().isEmpty()) {
                    player.sendMessage("§7習得ノード: " + String.join(", ", data.passives()));
                }
            }
            default -> player.sendMessage("§e/passives [reset|unlock <nodeId>|status]");
        }
    }

    private static String formatOneBased(List<Integer> zeroBased) {
        List<String> parts = new ArrayList<>();
        for (Integer slot : zeroBased) {
            if (slot != null) {
                parts.add(String.valueOf(slot + 1));
            }
        }
        return "[" + String.join(", ", parts) + "]";
    }

    private void cast(Player player, String[] args) {
        if (args.length != 1) {
            player.sendMessage("§e/fuguskill <1-6>");
            return;
        }
        try {
            int slot = Integer.parseInt(args[0]);
            if (slot < 1 || slot > 6) {
                player.sendMessage("§e1〜6");
                return;
            }
            skills.castFromSlot(player, slot - 1);
        } catch (NumberFormatException ex) {
            player.sendMessage("§e数字で指定");
        }
    }

    private void skillforge(Player player, String[] args) {
        if (args.length == 0) {
            forge.openList(player);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (!"status".equals(sub) && rejectIfStoreDegraded(player)) {
            return;
        }
        if ("craftult".equals(sub)) {
            report(player, forgeService.craftEpicUlt(player));
            return;
        }
        if ("bulk".equals(sub)) {
            if (args.length < 2) {
                player.sendMessage("§e/skillforge bulk <common|rare>");
                return;
            }
            Rarity max =
                    "common".equalsIgnoreCase(args[1])
                            ? Rarity.COMMON
                            : ("rare".equalsIgnoreCase(args[1]) ? Rarity.RARE : null);
            if (max == null) {
                player.sendMessage("§e/skillforge bulk <common|rare>");
                return;
            }
            SkillForgeService.BulkDismantleResult res = forgeService.bulkDismantle(player, max);
            player.sendMessage((res.ok() ? "§a" : "§c") + res.message());
            return;
        }
        if ("reroll".equals(sub)) {
            if (args.length < 3) {
                player.sendMessage("§e/skillforge reroll <uid> <index>");
                return;
            }
            int index;
            try {
                index = Integer.parseInt(args[2]);
            } catch (NumberFormatException ex) {
                player.sendMessage("§cインデックスは数字で指定してください (0〜3)");
                return;
            }
            report(player, forgeService.rerollStatByUid(player, args[1], index));
            return;
        }
        if (args.length >= 2) {
            String uid = args[1];
            switch (sub) {
                case "upgrade" -> report(player, forgeService.upgradeByUid(player, uid));
                case "evolve" -> report(player, forgeService.evolveByUid(player, uid));
                case "dismantle" -> report(player, forgeService.dismantleByUid(player, uid));
                case "promote" -> report(player, forgeService.promoteRarityByUid(player, uid));
                case "lock" -> report(player, forgeService.toggleLockByUid(player, uid));
                default ->
                        player.sendMessage(
                                "§e/skillforge [upgrade|evolve|dismantle|bulk|reroll|promote|lock|craftult|status]");
            }
            return;
        }
        int slot = player.getInventory().getHeldItemSlot();
        switch (sub) {
            case "upgrade" -> report(player, forgeService.upgrade(player, slot));
            case "evolve" -> report(player, forgeService.evolve(player, slot));
            case "dismantle" -> report(player, forgeService.dismantle(player, slot));
            case "status" -> player.sendMessage("§e" + forgeService.status(player, slot));
            default ->
                    player.sendMessage(
                            "§e/skillforge [upgrade|evolve|dismantle|bulk|reroll|promote|lock|craftult|status]");
        }
    }

    private static void report(Player player, SkillForgeService.Result result) {
        player.sendMessage((result.ok() ? "§a" : "§c") + result.message());
    }

    private void elite(Player player, String[] args) {
        if (args.length == 0) {
            gui.openElite(player);
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("status".equals(sub)) {
            player.sendMessage("§e" + crazy.describe());
            return;
        }
        if (!player.hasPermission("fugu.combat.admin")) {
            player.sendMessage("§cOPのみ");
            return;
        }
        if ("spawn".equals(sub)) {
            crazy.spawnTest(player);
            return;
        }
        if ("give".equals(sub)) {
            giveSkill(player, args);
            return;
        }
        if ("cd".equals(sub)) {
            cooldown(player, args);
            return;
        }
        if ("souls".equals(sub)) {
            setSouls(player, args);
            return;
        }
        if ("proofs".equals(sub)) {
            setProofs(player, args);
            return;
        }
        player.sendMessage("§e/elite [spawn|give|cd|souls|proofs|status]");
    }

    private void setProofs(Player player, String[] args) {
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        if (args.length < 2) {
            player.sendMessage("§e/elite proofs <0-999>");
            return;
        }
        try {
            int amount = Integer.parseInt(args[1]);
            forgeService.setProofs(player, amount);
            player.sendMessage("§a狩人の証 = " + forgeService.proofs(player));
        } catch (NumberFormatException ex) {
            player.sendMessage("§e数字で指定");
        }
    }

    private void setSouls(Player player, String[] args) {
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        if (args.length < 2) {
            player.sendMessage("§e/elite souls <0-100>");
            return;
        }
        try {
            int amount = Integer.parseInt(args[1]);
            souls.set(player, amount);
            player.sendMessage("§aソウル = " + souls.souls(player) + "/" + souls.cap(player));
        } catch (NumberFormatException ex) {
            player.sendMessage("§e数字で指定");
        }
    }

    private void cooldown(Player player, String[] args) {
        if (args.length < 2) {
            CombatJob job = store.getOrCreate(player).job();
            List<SkillDefinition> list = job == null ? CombatSkills.all() : CombatSkills.forJob(job);
            for (SkillDefinition definition : list) {
                long remaining =
                        cooldowns.remainingMillis(player.getUniqueId(), definition.id());
                player.sendMessage(
                        "§e"
                                + definition.name()
                                + " CD "
                                + String.format(Locale.ROOT, "%.1fs", remaining / 1000.0));
            }
            return;
        }
        SkillDefinition definition =
                CombatSkills.all().stream()
                        .filter(d -> d.id().equalsIgnoreCase(args[1]) || d.name().equalsIgnoreCase(args[1]))
                        .findFirst()
                        .orElse(null);
        if (definition == null) {
            player.sendMessage("§c未知のスキル: " + args[1]);
            return;
        }
        long remaining = cooldowns.remainingMillis(player.getUniqueId(), definition.id());
        player.sendMessage(
                "§e"
                        + definition.name()
                        + " CD "
                        + String.format(Locale.ROOT, "%.1fs", remaining / 1000.0));
    }

    private void giveSkill(Player player, String[] args) {
        if (args.length < 2) {
            player.sendMessage("§e/combat give <skill> [level] [rarity]");
            return;
        }
        String skillId = args[1];
        SkillDefinition definition =
                CombatSkills.byId(skillId)
                        .orElseGet(
                                () ->
                                        CombatSkills.all().stream()
                                                .filter(d -> d.name().equalsIgnoreCase(skillId))
                                                .findFirst()
                                                .orElse(null));
        if (definition == null) {
            player.sendMessage("§c未知のスキル: " + skillId);
            return;
        }
        int level = 1;
        if (args.length >= 3) {
            try {
                level = Math.max(1, Math.min(5, Integer.parseInt(args[2])));
            } catch (NumberFormatException ex) {
                player.sendMessage("§eレベルは1〜5");
                return;
            }
        }
        Rarity rarity = args.length >= 4 ? Rarity.fromId(args[3]) : Rarity.COMMON;
        boolean noStats = args.length >= 5 && "nostats".equalsIgnoreCase(args[4]);
        SkillItem item =
                new SkillItem(
                        definition.id(),
                        level,
                        rarity,
                        rarity.uniqueTier(),
                        noStats
                                ? Map.of()
                                : StatRoll.roll(rarity, ThreadLocalRandom.current()));
        ItemStack stack = items.create(item);
        if (stack == null) {
            player.sendMessage("§cスキルアイテムの生成に失敗しました");
            return;
        }
        if (!player.getInventory().addItem(stack).isEmpty()) {
            player.getWorld().dropItemNaturally(player.getLocation(), stack);
        }
        player.sendMessage(
                "§aスキルを付与: "
                        + rarity.display()
                        + " "
                        + definition.name()
                        + " Lv."
                        + level);
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if ("combat".equals(name)) {
            if (args.length == 1) {
                List<String> subs =
                        new ArrayList<>(
                                List.of(
                                        "class",
                                        "mode",
                                        "migrate",
                                        "dummy",
                                        "autoequip",
                                        "macro",
                                        "skill",
                                        "loadout",
                                        "rune",
                                        "status"));
                if (sender.hasPermission("fugu.combat.admin")) {
                    subs.add("xp");
                    subs.add("runexp");
                    subs.add("studio");
                    subs.add("give");
                    subs.add("admin");
                }
                return filter(subs, args[0]);
            }
            if (args.length == 2 && "dummy".equalsIgnoreCase(args[0])) {
                return filter(List.of("confirm"), args[1]);
            }
            if (args.length == 2
                    && "admin".equalsIgnoreCase(args[0])
                    && sender.hasPermission("fugu.combat.admin")) {
                return filter(List.of("dummy", "dummy-backfill-scan", "dummy-resolve"), args[1]);
            }
            if (args.length == 3
                    && "admin".equalsIgnoreCase(args[0])
                    && "dummy".equalsIgnoreCase(args[1])
                    && sender.hasPermission("fugu.combat.admin")) {
                return filter(
                        Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[2]);
            }
            if (args.length == 4
                    && "admin".equalsIgnoreCase(args[0])
                    && "dummy-resolve".equalsIgnoreCase(args[1])
                    && sender.hasPermission("fugu.combat.admin")) {
                return filter(List.of("confirm-removed", "confirm-active"), args[3]);
            }
            if (args.length == 5
                    && "admin".equalsIgnoreCase(args[0])
                    && "dummy-resolve".equalsIgnoreCase(args[1])
                    && sender.hasPermission("fugu.combat.admin")) {
                return filter(List.of("--evidence-id"), args[4]);
            }
            if (args.length == 2 && "class".equalsIgnoreCase(args[0])) {
                return filter(CombatJob.all().stream().map(CombatJob::id).toList(), args[1]);
            }
            if (args.length == 2 && "skill".equalsIgnoreCase(args[0])) {
                return filter(List.of("1", "2", "3", "4", "5", "6"), args[1]);
            }
            if ("loadout".equalsIgnoreCase(args[0])) {
                if (args.length == 2) {
                    return filter(List.of("set"), args[1]);
                }
                if (args.length == 3 && "set".equalsIgnoreCase(args[1])) {
                    return filter(List.of("1", "2", "3", "4", "5", "6"), args[2]);
                }
                if (args.length == 4 && "set".equalsIgnoreCase(args[1])) {
                    return filter(loadoutSkillOptions(sender), args[3]);
                }
            }
            if ("give".equalsIgnoreCase(args[0]) && sender.hasPermission("fugu.combat.admin")) {
                if (args.length == 2) {
                    return filter(CombatSkills.all().stream().map(SkillDefinition::id).toList(), args[1]);
                }
                if (args.length == 3) {
                    return filter(List.of("1", "2", "3", "4", "5"), args[2]);
                }
                if (args.length == 4) {
                    return filter(List.of("common", "rare", "epic", "legendary"), args[3]);
                }
                if (args.length == 5) {
                    return filter(List.of("nostats", "stats"), args[4]);
                }
            }
            if (args.length == 2 && "mode".equalsIgnoreCase(args[0])) {
                return filter(List.of("combat", "life", "toggle"), args[1]);
            }
            if (args.length == 2 && "macro".equalsIgnoreCase(args[0])) {
                return filter(List.of("run", "show", "clear", "set"), args[1]);
            }
            if (args.length >= 3 && "macro".equalsIgnoreCase(args[0]) && "set".equalsIgnoreCase(args[1])) {
                return filter(List.of("1", "2", "3", "4", "5", "6"), args[args.length - 1]);
            }
            if (args.length == 2 && "xp".equalsIgnoreCase(args[0]) && sender.hasPermission("fugu.combat.admin")) {
                return filter(List.of("add"), args[1]);
            }
            if (args.length == 3 && "xp".equalsIgnoreCase(args[0]) && "add".equalsIgnoreCase(args[1]) && sender.hasPermission("fugu.combat.admin")) {
                return filter(List.of("200", "600", "1000"), args[2]);
            }
            if ("runexp".equalsIgnoreCase(args[0]) && sender.hasPermission("fugu.combat.admin")) {
                if (args.length == 2) {
                    return filter(List.of("combat", "life", "job"), args[1]);
                }
                if (args.length == 3) {
                    return filter(List.of("200", "600", "1000", "3000"), args[2]);
                }
            }
            if ("rune".equalsIgnoreCase(args[0])) {
                if (args.length == 2) {
                    return filter(List.of("unlock", "toggle", "respec"), args[1]);
                }
                if (args.length == 3) {
                    if ("respec".equalsIgnoreCase(args[1])) {
                        return filter(List.of("combat", "life", "job"), args[2]);
                    }
                    if ("unlock".equalsIgnoreCase(args[1]) || "toggle".equalsIgnoreCase(args[1])) {
                        return filter(
                                RuneTreeRegistry.all().stream()
                                        .map(RuneTreeRegistry.RuneNode::id)
                                        .toList(),
                                args[2]);
                    }
                }
            }
            if ("studio".equalsIgnoreCase(args[0]) && sender.hasPermission("fugu.combat.admin")) {
                if (args.length == 2) {
                    return filter(
                            List.of(
                                    "enter",
                                    "exit",
                                    "play",
                                    "pause",
                                    "stop",
                                    "frame",
                                    "speed",
                                    "reload",
                                    "capture",
                                    "list"),
                            args[1]);
                }
                if (args.length == 3) {
                    if ("play".equalsIgnoreCase(args[1]) || "capture".equalsIgnoreCase(args[1])) {
                        return filter(CombatStudioService.CANONICAL_CLIPS, args[2]);
                    }
                    if ("frame".equalsIgnoreCase(args[1])) {
                        return filter(List.of("0", "10", "20", "30", "60"), args[2]);
                    }
                    if ("speed".equalsIgnoreCase(args[1])) {
                        return filter(List.of("0.1", "0.25", "0.5", "1.0", "2.0"), args[2]);
                    }
                }
                if (args.length == 4) {
                    if ("play".equalsIgnoreCase(args[1])) {
                        return filter(List.of("0.1", "0.25", "0.5", "1.0", "2.0"), args[3]);
                    }
                    if ("capture".equalsIgnoreCase(args[1])) {
                        return filter(List.of("start", "peak", "hit", "cutin"), args[3]);
                    }
                }
            }
        }
        if ("passives".equals(name)) {
            if (args.length == 1) {
                return filter(List.of("reset", "unlock", "status"), args[0]);
            }
            if (args.length == 2 && "unlock".equalsIgnoreCase(args[0])) {
                return filter(CombatPassiveTree.all().stream().map(CombatPassiveTree.Node::id).toList(), args[1]);
            }
        }
        if ("class".equals(name) && args.length == 1) {
            return filter(CombatJob.all().stream().map(CombatJob::id).toList(), args[0]);
        }
        if ("loadout".equals(name) && args.length == 1) {
            return filter(List.of("set"), args[0]);
        }
        if ("loadout".equals(name) && args.length == 2 && "set".equalsIgnoreCase(args[0])) {
            return filter(List.of("1", "2", "3", "4", "5", "6"), args[1]);
        }
        if ("loadout".equals(name) && args.length == 3 && "set".equalsIgnoreCase(args[0])) {
            return filter(loadoutSkillOptions(sender), args[2]);
        }
        if ("fuguskill".equals(name) && args.length == 1) {
            return filter(List.of("1", "2", "3", "4", "5", "6"), args[0]);
        }
        if ("skillforge".equals(name)) {
            if (args.length == 1) {
                return filter(
                        List.of(
                                "upgrade",
                                "evolve",
                                "dismantle",
                                "bulk",
                                "reroll",
                                "promote",
                                "lock",
                                "craftult",
                                "status"),
                        args[0]);
            }
            if (args.length == 2 && "bulk".equalsIgnoreCase(args[0])) {
                return filter(List.of("common", "rare"), args[1]);
            }
            if (args.length == 3 && "reroll".equalsIgnoreCase(args[0])) {
                return filter(List.of("0", "1", "2", "3"), args[2]);
            }
        }
        if ("elite".equals(name)) {
            if (args.length == 1) {
                return filter(List.of("spawn", "give", "cd", "souls", "proofs", "status"), args[0]);
            }
            if (args.length == 2 && "give".equalsIgnoreCase(args[0])) {
                return filter(CombatSkills.all().stream().map(SkillDefinition::id).toList(), args[1]);
            }
            if (args.length == 2 && "cd".equalsIgnoreCase(args[0])) {
                return filter(CombatSkills.all().stream().map(SkillDefinition::id).toList(), args[1]);
            }
            if (args.length == 2 && "souls".equalsIgnoreCase(args[0])) {
                return filter(List.of("100"), args[1]);
            }
            if (args.length == 2 && "proofs".equalsIgnoreCase(args[0])) {
                return filter(List.of("0", "12", "100"), args[1]);
            }
            if (args.length == 3 && "give".equalsIgnoreCase(args[0])) {
                return filter(List.of("1", "2", "3", "4", "5"), args[2]);
            }
            if (args.length == 4 && "give".equalsIgnoreCase(args[0])) {
                return filter(List.of("common", "rare", "epic", "legendary"), args[3]);
            }
            if (args.length == 5 && "give".equalsIgnoreCase(args[0])) {
                return filter(List.of("nostats", "stats"), args[4]);
            }
        }
        return List.of();
    }

    private List<String> loadoutSkillOptions(CommandSender sender) {
        CombatJob job =
                (sender instanceof Player player) ? store.getOrCreate(player).job() : null;
        List<SkillDefinition> defs =
                job == null ? CombatSkills.all() : CombatSkills.forJob(job);
        return defs.stream().map(SkillDefinition::id).toList();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(p)) {
                out.add(option);
            }
        }
        return out;
    }
}
