package dev.fugu.gacha;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 手持ちチケット開封演出（B-292）: チェストUIは開かず、目の前に浮かぶ大きな3Dアイテム
 * （{@link ItemDisplay}・ゆっくり上下にふわふわ）と大きな文字の3段階開示（アイテム→
 * エンチャント→レベル溜め→レベル確定）で結果を見せる。受取/再抽選はチャット下部の
 * クリックボタン（{@code /gacha accept}・{@code /gacha reroll}）で行う。
 * 抽選結果はサーバーで確定済みで、このクラスは表示と1回の有料再抽選の入口だけを扱う。
 */
public final class GachaReelGui {
    private final JavaPlugin plugin;
    private final GachaPullService pullService;
    private final Map<UUID, ActiveReveal> active = new ConcurrentHashMap<>();

    public GachaReelGui(JavaPlugin plugin, GachaPullService pullService) {
        this.plugin = plugin;
        this.pullService = pullService;
    }

    public void open(Player player, GachaSessionStore.Session session) {
        if (player == null || session == null || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        cleanupActive(playerId, player);
        ActiveReveal state = new ActiveReveal(playerId, session);
        active.put(playerId, state);
        startPresentation(player, state);
    }

    /** After a paid reroll mutates the session — replay the floating reveal for the new result. */
    public void replayAfterReroll(Player player, GachaSessionStore.Session session) {
        if (player == null || session == null || !player.isOnline()) {
            return;
        }
        open(player, session);
    }

    public void sendResultActions(Player player, GachaSessionStore.Session session) {
        if (player == null || session == null) {
            return;
        }
        Component message =
                Component.text("操作: ", NamedTextColor.GRAY)
                        .append(
                                chatButton(
                                        "[ 受け取る ]",
                                        NamedTextColor.GREEN,
                                        GachaReelCeremony.CMD_ACCEPT,
                                        "クリックで確定付与"));
        boolean rerollable = false;
        try {
            rerollable =
                    pullService != null
                            && pullService.rerollEnabled()
                            && !session.rerollUsed();
        } catch (RuntimeException ignored) {
            rerollable = false;
        }
        if (rerollable) {
            message =
                    message.append(Component.text("  "))
                            .append(
                                    chatButton(
                                            "[ 再抽選 ]",
                                            NamedTextColor.LIGHT_PURPLE,
                                            GachaReelCeremony.CMD_REROLL,
                                            "全部 or 1本を引き直す（この開封で1回のみ）"));
        }
        try {
            player.sendMessage(message);
        } catch (RuntimeException ignored) {
            // Chat buttons are the durable action surface; a failed send has no fallback.
        }
    }

    public void showRerollMenu(Player player) {
        if (player == null || pullService == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        GachaSessionStore.Session session = pullService.sessions().get(playerId);
        if (session == null) {
            sendGray(player, "再抽選できる結果がありません");
            return;
        }
        ActiveReveal state = active.get(playerId);
        if (state != null && state.phase == Phase.SPINNING) {
            sendGray(player, "抽選中です…お待ちください");
            return;
        }
        if (!session.revealed()) {
            sendGray(player, "再抽選できる結果がありません");
            return;
        }
        if (!pullService.rerollEnabled()) {
            sendGray(player, "再抽選は無効です");
            return;
        }
        if (session.rerollUsed()) {
            sendGray(player, "この開封ではもう再抽選できません");
            return;
        }
        if (pullService.isRerolling(playerId)) {
            sendGray(player, "再抽選を処理中です…お待ちください");
            return;
        }
        if (state == null) {
            state = new ActiveReveal(playerId, session);
            active.put(playerId, state);
        }
        state.phase = Phase.REROLL_PICK;
        try {
            GachaTicketItems.Rarity rarity = rarityOf(session);
            String costFull =
                    pullService
                            .rerollCosts()
                            .formatCoin(pullService.rerollCostMinor(rarity, GachaRerollMode.FULL));
            String costItem =
                    pullService
                            .rerollCosts()
                            .formatCoin(pullService.rerollCostMinor(rarity, GachaRerollMode.ITEM));
            String costEnchant =
                    pullService
                            .rerollCosts()
                            .formatCoin(
                                    pullService.rerollCostMinor(rarity, GachaRerollMode.ENCHANT));
            String costLevel =
                    pullService
                            .rerollCosts()
                            .formatCoin(pullService.rerollCostMinor(rarity, GachaRerollMode.LEVEL));
            player.sendMessage(
                    Component.text("再抽選する項目を選択（この開封で1回のみ）", NamedTextColor.GOLD));
            Component buttons =
                    chatButton(
                                    "[ 全部 ]",
                                    NamedTextColor.LIGHT_PURPLE,
                                    GachaReelCeremony.rerollCommand(GachaRerollMode.FULL),
                                    "全部を引き直す（アイテム・エンチャ・レベル全部） 費用 " + costFull)
                            .append(Component.text(" "))
                            .append(
                                    chatButton(
                                            "[ アイテム ]",
                                            NamedTextColor.WHITE,
                                            GachaReelCeremony.rerollCommand(GachaRerollMode.ITEM),
                                            "アイテムだけを引き直す 費用 " + costItem))
                            .append(Component.text(" "))
                            .append(
                                    chatButton(
                                            "[ エンチャ ]",
                                            NamedTextColor.AQUA,
                                            GachaReelCeremony.rerollCommand(
                                                    GachaRerollMode.ENCHANT),
                                            "エンチャだけを引き直す 費用 " + costEnchant))
                            .append(Component.text(" "))
                            .append(
                                    chatButton(
                                            "[ レベル ]",
                                            NamedTextColor.GOLD,
                                            GachaReelCeremony.rerollCommand(GachaRerollMode.LEVEL),
                                            "レベルだけを引き直す 費用 " + costLevel))
                            .append(Component.text(" "))
                            .append(
                                    chatButton(
                                            "[ やめる ]",
                                            NamedTextColor.RED,
                                            GachaReelCeremony.CMD_REROLL_CANCEL,
                                            "再抽選せず結果に戻る"));
            player.sendMessage(buttons);
            player.sendMessage(
                    Component.text(
                            "費用: 全部 "
                                    + costFull
                                    + " ／ アイテム "
                                    + costItem
                                    + " ／ エンチャ "
                                    + costEnchant
                                    + " ／ レベル "
                                    + costLevel,
                            NamedTextColor.GRAY));
        } catch (RuntimeException ignored) {
            // The menu is chat-only; a send failure leaves the revealed result untouched.
        }
    }

    /** {@code /gacha accept}: finish the presentation, then hand over to the durable finalize. */
    public void accept(Player player) {
        if (player == null || pullService == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        ActiveReveal state = active.get(playerId);
        if (state != null && state.phase == Phase.SPINNING) {
            sendGray(player, "まだ抽選中です…お待ちください");
            return;
        }
        if (pullService.isRerolling(playerId)) {
            sendGray(player, "再抽選を処理中です…お待ちください");
            return;
        }
        GachaSessionStore.Session session = pullService.sessions().get(playerId);
        if (session == null || !session.revealed()) {
            sendGray(player, "受け取れる結果がありません");
            return;
        }
        cleanupActive(playerId, player);
        pullService.finalizeSession(player);
    }

    public void cancelReroll(Player player) {
        if (player == null || pullService == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        ActiveReveal state = active.get(playerId);
        if (state == null || state.phase != Phase.REROLL_PICK) {
            sendGray(player, "再抽選メニューは開いていません");
            return;
        }
        if (pullService.isRerolling(playerId)) {
            sendGray(player, "再抽選を処理中です…お待ちください");
            return;
        }
        state.phase = Phase.REVEALED;
        hideBossBar(player, state);
        GachaSessionStore.Session session = pullService.sessions().get(playerId);
        if (session != null && session.revealed()) {
            sendResultActions(player, session);
        }
        sendGray(player, "再抽選をやめました");
    }

    public void selectReroll(Player player, GachaRerollMode mode) {
        if (player == null || mode == null || pullService == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        GachaSessionStore.Session session = pullService.sessions().get(playerId);
        if (session == null || !session.revealed()) {
            sendGray(player, "再抽選できる結果がありません");
            return;
        }
        if (pullService.isRerolling(playerId)) {
            sendGray(player, "再抽選を処理中です…お待ちください");
            return;
        }
        ActiveReveal state = active.get(playerId);
        if (state == null || state.phase != Phase.REROLL_PICK) {
            sendGray(player, "先に /gacha reroll で再抽選メニューを開いてください");
            return;
        }
        if (!pullService.rerollEnabled()) {
            sendGray(player, "再抽選は無効です");
            backToReveal(player);
            return;
        }
        if (session.rerollUsed()) {
            sendGray(player, "この開封ではもう再抽選できません");
            backToReveal(player);
            return;
        }
        pullService.requestReroll(player, mode);
    }

    public void backToReveal(Player player) {
        if (player == null || pullService == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        ActiveReveal state = active.get(playerId);
        if (state != null && state.phase == Phase.SPINNING) {
            return;
        }
        if (state != null) {
            state.phase = Phase.REVEALED;
            hideBossBar(player, state);
        }
        GachaSessionStore.Session session = pullService.sessions().get(playerId);
        if (session != null && session.revealed()) {
            sendResultActions(player, session);
        }
    }

    /** Player quit: drop only the presentation state; the durable session is kept for resume. */
    public void onPlayerQuit(Player player) {
        if (player == null) {
            return;
        }
        cleanupActive(player.getUniqueId(), player);
    }

    /** Plugin disable: cancel every task, hide every boss bar and remove every floating display. */
    public void cleanupAll() {
        for (Map.Entry<UUID, ActiveReveal> entry : new ArrayList<>(active.entrySet())) {
            active.remove(entry.getKey(), entry.getValue());
            ActiveReveal state = entry.getValue();
            stopTask(state);
            Player player = null;
            try {
                player = Bukkit.getPlayer(entry.getKey());
            } catch (RuntimeException ignored) {
                player = null;
            }
            hideBossBar(player, state);
            removeDisplay(state);
        }
    }

    private void startPresentation(Player player, ActiveReveal state) {
        state.phase = Phase.SPINNING;
        state.itemRevealed = false;
        state.enchantRevealed = false;
        state.levelTeased = false;
        state.levelRevealed = false;
        state.finished = false;
        state.actionsSent = false;
        state.finishAtTick = -1;
        state.tick = 0;
        if (state.timeline == null) {
            state.timeline = timelineOf(state.session);
        }
        if (state.rarity == null) {
            state.rarity = rarityOf(state.session);
        }
        showOpening(player, state);
        state.task =
                Bukkit.getScheduler()
                        .runTaskTimer(plugin, () -> tick(player, state), 0L, 1L);
    }

    private void tick(Player player, ActiveReveal state) {
        if (active.get(state.playerId) != state) {
            stopTask(state);
            hideBossBar(player, state);
            removeDisplay(state);
            return;
        }
        if (player == null || !player.isOnline()) {
            cleanupActive(state.playerId, player);
            return;
        }
        int t = state.tick++;
        if (state.phase == Phase.SPINNING) {
            GachaReelCeremony.Timeline timeline = state.timeline;
            if (timeline == null) {
                timeline = timelineOf(state.session);
                state.timeline = timeline;
            }
            try {
                updateBarProgress(player, state, t + 1, timeline.totalTicks());
                if (t % 2 == 0) {
                    GachaFx.tickSpin(player, t, timeline.totalTicks());
                }
                if (t >= timeline.itemReveal() && !state.itemRevealed) {
                    state.itemRevealed = true;
                    setDisplayStack(player, state, prizeStack(state.session));
                    GachaFx.stopReel(player, 0, timeline.dramatic());
                    showStepTitle(
                            player,
                            GachaReelCeremony.Step.ITEM,
                            state.itemName,
                            state.enchantName,
                            state.level,
                            80,
                            280,
                            90);
                    applyStageBar(state, GachaReelCeremony.Step.ITEM);
                }
                if (t >= timeline.enchantReveal() && !state.enchantRevealed) {
                    state.enchantRevealed = true;
                    setDisplayStack(player, state, new ItemStack(Material.ENCHANTED_BOOK));
                    GachaFx.stopReel(player, 1, timeline.dramatic());
                    showStepTitle(
                            player,
                            GachaReelCeremony.Step.ENCHANT,
                            state.itemName,
                            state.enchantName,
                            state.level,
                            80,
                            280,
                            90);
                    applyStageBar(state, GachaReelCeremony.Step.ENCHANT);
                }
                if (t >= timeline.levelTease() && !state.levelTeased) {
                    state.levelTeased = true;
                    setDisplayStack(player, state, new ItemStack(Material.EXPERIENCE_BOTTLE));
                    GachaFx.heldLevelTease(player, state.rarity);
                    showLevelTeaseTitle(player);
                    applyBossBarText(state, GachaReelCeremony.LEVEL_TEASE_BAR);
                }
                if (t >= timeline.levelReveal() && !state.levelRevealed) {
                    state.levelRevealed = true;
                    GachaFx.stopReel(player, 2, timeline.dramatic());
                    showStepTitle(
                            player,
                            GachaReelCeremony.Step.LEVEL,
                            state.itemName,
                            state.enchantName,
                            state.level,
                            100,
                            280,
                            100);
                    applyStageBar(state, GachaReelCeremony.Step.LEVEL);
                }
                if (t >= timeline.finishTick() && !state.finished) {
                    state.finished = true;
                    state.finishAtTick = t;
                    finishReveal(player, state, state.session);
                    if (state.display == null) {
                        stopTask(state);
                    }
                }
                if (!state.finished) {
                    followDisplay(player, state, t);
                }
            } catch (RuntimeException ex) {
                if (plugin != null) {
                    plugin.getLogger().warning("gacha reel tick failed: " + ex.getMessage());
                }
                if (!state.finished) {
                    state.finished = true;
                    state.finishAtTick = t;
                    try {
                        finishReveal(player, state, state.session);
                    } catch (RuntimeException ignored) {
                        state.phase = Phase.REVEALED;
                    }
                } else {
                    state.phase = Phase.REVEALED;
                    hideBossBar(player, state);
                }
                // Both fallback branches: never lose the result buttons to a tick failure.
                resendResultActionsIfNeeded(player, state);
                if (state.display == null) {
                    stopTask(state);
                }
            }
        } else {
            followDisplay(player, state, t);
            if (state.finishAtTick >= 0 && t >= state.finishAtTick + 300) {
                removeDisplay(state);
                stopTask(state);
            }
        }
    }

    /** Re-send the result buttons after a tick failure, unless they already went out. */
    private void resendResultActionsIfNeeded(Player player, ActiveReveal state) {
        if (pullService == null || state == null || state.actionsSent) {
            return;
        }
        try {
            GachaSessionStore.Session latest = pullService.sessions().get(state.playerId);
            if (latest != null && latest.revealed()) {
                sendResultActions(player, latest);
                state.actionsSent = true;
            }
        } catch (RuntimeException ignored) {
            // Best-effort resend; the tick fallback above already logged the failure.
        }
    }

    private void finishReveal(
            Player player, ActiveReveal state, GachaSessionStore.Session session) {
        if (pullService == null) {
            return;
        }
        state.phase = Phase.REVEALED;
        hideBossBar(player, state);
        pullService.sessions().markRevealed(state.playerId);
        GachaSessionStore.Session latest = pullService.sessions().get(state.playerId);
        if (latest == null && session != null) {
            latest = session.withRevealed(true);
        }
        if (latest != null) {
            state.session = latest;
            setDisplayStack(player, state, prizeStack(latest));
        }
        try {
            GachaFx.revealHeldTicket(player, latest, plugin);
        } catch (RuntimeException ignored) {
            // The result buttons below are the durable action surface; send them regardless.
        }
        if (latest != null) {
            sendResultActions(player, latest);
            state.actionsSent = true;
        }
    }

    private void showOpening(Player player, ActiveReveal state) {
        if (player == null || !player.isOnline()) {
            return;
        }
        GachaTicketItems.Rarity rarity =
                state.rarity != null ? state.rarity : GachaTicketItems.Rarity.DIRT;
        try {
            player.showTitle(
                    Title.title(
                            Component.text(GachaReelCeremony.OPENING_TITLE, NamedTextColor.GOLD),
                            Component.text(
                                    GachaReelCeremony.openingSubtitle(
                                            GachaReelCeremony.rarityLabelPlain(rarity)),
                                    NamedTextColor.WHITE),
                            Title.Times.times(
                                    Duration.ofMillis(100),
                                    Duration.ofMillis(200),
                                    Duration.ofMillis(100))));
        } catch (RuntimeException ignored) {
            // Title is decorative; the floating reveal itself still runs.
        }
        hideBossBar(player, state);
        try {
            BossBar bar =
                    BossBar.bossBar(
                            Component.text(
                                    GachaReelCeremony.SPINNING_BAR_TEXT,
                                    GachaReelCeremony.titleColor(rarity)),
                            0f,
                            GachaReelCeremony.bossBarColor(rarity),
                            BossBar.Overlay.PROGRESS);
            state.bossBar = bar;
            player.showBossBar(bar);
        } catch (RuntimeException ignored) {
            state.bossBar = null;
        }
    }

    /** Big step title: the revealed value large, its step label as the subtitle. */
    private static void showStepTitle(
            Player player,
            GachaReelCeremony.Step step,
            String itemName,
            String enchantName,
            int level,
            long fadeInMs,
            long stayMs,
            long fadeOutMs) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            player.showTitle(
                    Title.title(
                            Component.text(
                                    GachaReelCeremony.stepTitle(step, itemName, enchantName, level),
                                    GachaReelCeremony.stepValueColor(step)),
                            Component.text(
                                    GachaReelCeremony.stepLabel(step),
                                    GachaReelCeremony.stepLabelColor(step)),
                            Title.Times.times(
                                    Duration.ofMillis(fadeInMs),
                                    Duration.ofMillis(stayMs),
                                    Duration.ofMillis(fadeOutMs))));
        } catch (RuntimeException ignored) {
            // Title is decorative; the floating display and boss bar still run.
        }
    }

    // Hold "…" through the level tease (0.4s normal / 0.6s high / 0.9s supreme);
    // the levelReveal title overwrites it, the supreme fade ends before the reveal.
    private static void showLevelTeaseTitle(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            player.showTitle(
                    Title.title(
                            Component.text(
                                    GachaReelCeremony.LEVEL_TEASE_TITLE, NamedTextColor.GOLD),
                            Component.text(
                                    GachaReelCeremony.stepLabel(GachaReelCeremony.Step.LEVEL),
                                    GachaReelCeremony.stepLabelColor(GachaReelCeremony.Step.LEVEL)),
                            Title.Times.times(
                                    Duration.ofMillis(100),
                                    Duration.ofMillis(500),
                                    Duration.ofMillis(150))));
        } catch (RuntimeException ignored) {
            // Title is decorative; the bottle display and boss bar still run.
        }
    }

    private static void updateBarProgress(
            Player player, ActiveReveal state, int tick, int totalTicks) {
        if (player == null || state == null || state.bossBar == null) {
            return;
        }
        try {
            state.bossBar.progress(GachaReelCeremony.progress(tick, totalTicks));
        } catch (RuntimeException ignored) {
            // Boss bar is decorative; never break the reveal for it.
        }
    }

    /** Boss-bar stage text for a revealed step; the bar colour stays {@code bossBarColor(rarity)}. */
    private static void applyStageBar(ActiveReveal state, GachaReelCeremony.Step step) {
        if (state == null || state.bossBar == null) {
            return;
        }
        try {
            state.bossBar.name(
                    Component.text(
                            GachaReelCeremony.stepBarText(step),
                            GachaReelCeremony.titleColor(state.rarity)));
        } catch (RuntimeException ignored) {
            // Boss bar is decorative; never break the reveal for it.
        }
    }

    private static void applyBossBarText(ActiveReveal state, String text) {
        if (state == null || state.bossBar == null || text == null) {
            return;
        }
        try {
            state.bossBar.name(
                    Component.text(text, GachaReelCeremony.titleColor(state.rarity)));
        } catch (RuntimeException ignored) {
            // Boss bar is decorative; never break the reveal for it.
        }
    }

    static void hideBossBar(Player player, ActiveReveal state) {
        if (state == null || state.bossBar == null) {
            return;
        }
        BossBar bar = state.bossBar;
        state.bossBar = null;
        if (player == null) {
            return;
        }
        try {
            player.hideBossBar(bar);
        } catch (RuntimeException ignored) {
            // Offline players drop boss bars server-side anyway.
        }
    }

    // ---- Floating ItemDisplay ----

    private void setDisplayStack(Player player, ActiveReveal state, ItemStack stack) {
        if (player == null || state == null || stack == null) {
            return;
        }
        state.displayStack = stack.clone();
        try {
            ItemDisplay display = state.display;
            if (display == null || !display.isValid() || display.getWorld() != player.getWorld()) {
                removeDisplay(state);
                state.display = spawnDisplay(player, state, stack);
            } else {
                display.setItemStack(stack.clone());
            }
        } catch (RuntimeException ignored) {
            try {
                if (state.display != null && !state.display.isValid()) {
                    state.display = null;
                }
            } catch (RuntimeException ignoredAgain) {
                state.display = null;
            }
        }
    }

    private ItemDisplay spawnDisplay(Player player, ActiveReveal state, ItemStack stack) {
        World world = player.getWorld();
        if (world == null || stack == null) {
            return null;
        }
        float scale = GachaReelCeremony.DISPLAY_SCALE;
        ItemStack copy = stack.clone();
        return world.spawn(
                displayLocation(player, state.tick),
                ItemDisplay.class,
                display -> {
                    display.setPersistent(false);
                    display.setInvulnerable(true);
                    display.setGravity(false);
                    display.setBillboard(Display.Billboard.CENTER);
                    display.setItemStack(copy);
                    display.setTransformation(
                            new Transformation(
                                    new Vector3f(),
                                    new Quaternionf(),
                                    new Vector3f(scale, scale, scale),
                                    new Quaternionf()));
                });
    }

    /** Keep the floating item in front of the player, bobbing gently; respawn when lost. */
    private void followDisplay(Player player, ActiveReveal state, int tick) {
        if (player == null || state == null) {
            return;
        }
        try {
            ItemDisplay display = state.display;
            if (display == null || !display.isValid() || display.getWorld() != player.getWorld()) {
                if (state.displayStack == null) {
                    return;
                }
                removeDisplay(state);
                state.display = spawnDisplay(player, state, state.displayStack);
                return;
            }
            display.teleport(displayLocation(player, tick));
        } catch (RuntimeException ignored) {
            // The floating item is decorative; titles and chat buttons still work without it.
        }
    }

    private static Location displayLocation(Player player, int tick) {
        Location eye = player.getEyeLocation();
        Vector direction = eye.getDirection();
        direction.setY(0);
        if (direction.lengthSquared() < 1.0E-6) {
            double yaw = Math.toRadians(eye.getYaw());
            direction = new Vector(-Math.sin(yaw), 0, Math.cos(yaw));
        } else {
            direction.normalize();
        }
        Location location = eye.clone().add(direction.multiply(2.1));
        location.setY(eye.getY() - 0.15 + GachaReelCeremony.displayBobOffset(tick));
        return location;
    }

    private static void removeDisplay(ActiveReveal state) {
        if (state == null) {
            return;
        }
        ItemDisplay display = state.display;
        state.display = null;
        if (display == null) {
            return;
        }
        try {
            if (display.isValid()) {
                display.remove();
            }
        } catch (RuntimeException ignored) {
            // Best-effort removal; non-persistent displays vanish with the state anyway.
        }
    }

    private static ItemStack prizeStack(GachaSessionStore.Session session) {
        if (session != null) {
            try {
                ItemStack prize = session.prize();
                if (prize != null) {
                    return prize.clone();
                }
            } catch (RuntimeException ignored) {
                // Fall through to the material-name stack below.
            }
            try {
                return new ItemStack(Material.valueOf(session.materialName()));
            } catch (RuntimeException ignored) {
                // Fall through to PAPER below.
            }
        }
        return new ItemStack(Material.PAPER);
    }

    // ---- Lifecycle helpers ----

    private void cleanupActive(UUID playerId, Player player) {
        if (playerId == null) {
            return;
        }
        ActiveReveal state = active.remove(playerId);
        if (state == null) {
            return;
        }
        stopTask(state);
        hideBossBar(player, state);
        removeDisplay(state);
    }

    private static void stopTask(ActiveReveal state) {
        if (state == null || state.task == null) {
            return;
        }
        try {
            state.task.cancel();
        } catch (RuntimeException ignored) {
            // Task may already be finished; clearing below is what matters.
        }
        state.task = null;
    }

    private static Component chatButton(
            String label, NamedTextColor color, String command, String hover) {
        return Component.text(label, color)
                .decorate(TextDecoration.BOLD)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover)));
    }

    private static void sendGray(Player player, String text) {
        if (player == null) {
            return;
        }
        try {
            player.sendMessage(Component.text(text, NamedTextColor.GRAY));
        } catch (RuntimeException ignored) {
            // Best-effort guidance only.
        }
    }

    /** Plain item name for the big step titles; null when the session cannot provide one. */
    private static String stepItemName(GachaSessionStore.Session session) {
        if (session == null) {
            return null;
        }
        try {
            PlainTextComponentSerializer plain = PlainTextComponentSerializer.plainText();
            return plain.serialize(GachaJaNames.materialFromName(session.materialName()));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Plain enchant name for the big step titles; null when the session cannot provide one. */
    private static String stepEnchantName(GachaSessionStore.Session session) {
        if (session == null) {
            return null;
        }
        try {
            PlainTextComponentSerializer plain = PlainTextComponentSerializer.plainText();
            return plain.serialize(GachaPullService.enchantComponent(session));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static GachaTicketItems.Rarity rarityOf(GachaSessionStore.Session session) {
        if (session == null) {
            return GachaTicketItems.Rarity.DIRT;
        }
        return GachaTicketItems.Rarity.parse(session.ticketRarity())
                .orElse(GachaTicketItems.Rarity.DIRT);
    }

    private static GachaReelCeremony.Timeline timelineOf(GachaSessionStore.Session session) {
        if (session == null) {
            return GachaReelCeremony.timelineFor(GachaTicketItems.Rarity.DIRT, false, false, false);
        }
        return GachaReelCeremony.timelineFor(
                rarityOf(session), session.upside(), session.pityForced(), session.freeSpin());
    }

    enum Phase {
        SPINNING,
        REVEALED,
        REROLL_PICK
    }

    /** Per-player presentation state. The durable result lives in {@code pullService.sessions()}. */
    final class ActiveReveal {
        final UUID playerId;
        Phase phase = Phase.SPINNING;
        GachaSessionStore.Session session;
        GachaTicketItems.Rarity rarity = GachaTicketItems.Rarity.DIRT;
        GachaReelCeremony.Timeline timeline;
        BossBar bossBar;
        ItemDisplay display;
        ItemStack displayStack;
        BukkitTask task;
        int tick;
        boolean itemRevealed;
        boolean enchantRevealed;
        boolean levelTeased;
        boolean levelRevealed;
        boolean finished;
        boolean actionsSent;
        int finishAtTick = -1;
        String itemName;
        String enchantName;
        int level;

        ActiveReveal(UUID playerId, GachaSessionStore.Session session) {
            this.playerId = playerId;
            this.session = session;
            this.rarity = rarityOf(session);
            this.timeline = timelineOf(session);
            this.itemName = stepItemName(session);
            this.enchantName = stepEnchantName(session);
            this.level = session == null ? 0 : session.level();
        }
    }
}
