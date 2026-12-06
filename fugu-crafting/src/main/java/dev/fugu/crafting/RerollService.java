package dev.fugu.crafting;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Handles affix reroll validation, 2-click high-rarity confirmation, SINK billing, and snapshot-safe item updates. */
final class RerollService {
    static final long MIN_CONFIRM_DELAY_MS = 300L;

    static final String TONE_INFO = "info";
    static final String TONE_OK = "ok";
    static final String TONE_WARN = "warn";
    static final String TONE_DANGER = "danger";

    record ConfirmState(int playerSlot, RerollMode mode, long createdAtMs, long expiresAtMs) {}

    record RerollFeedback(
            boolean success,
            boolean confirmPrompted,
            boolean refunded,
            String message,
            String tone) {}

    enum CandidateStatus {
        OK,
        DISABLED,
        IN_FLIGHT,
        NO_ITEM,
        NOT_TARGET_GEAR,
        NO_AFFIX,
        STACKED_ITEM,
        ECONOMY_UNAVAILABLE
    }

    enum ConfirmDecision {
        NOT_REQUIRED,
        PROMPT_CONFIRM,
        CONFIRMED
    }

    private final JavaPlugin plugin;
    private final CraftTables tables;
    private final RerollConfig config;
    private final AffixItems items;
    private final PlayerCraftProgress progress;
    private final CraftEconomy economy;
    private final AffixRoller roller;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private final Map<UUID, ConfirmState> confirmStates = new ConcurrentHashMap<>();
    private final AtomicLong idemSeq = new AtomicLong();

    RerollService(
            JavaPlugin plugin,
            CraftTables tables,
            RerollConfig config,
            AffixItems items,
            PlayerCraftProgress progress,
            CraftEconomy economy,
            AffixRoller roller) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.tables = Objects.requireNonNull(tables, "tables");
        this.config = config == null ? RerollConfig.defaults() : config;
        this.items = Objects.requireNonNull(items, "items");
        this.progress = Objects.requireNonNull(progress, "progress");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.roller = roller == null ? new AffixRoller() : roller;
    }

    void attemptReroll(Player player, int playerSlot, RerollMode mode, Runnable refreshGui) {
        if (player == null || mode == null || !plugin.isEnabled()) {
            return;
        }
        attemptRerollWithOutcome(
                player,
                playerSlot,
                mode,
                refreshGui == null
                        ? null
                        : feedback -> {
                            if (player.isOnline() && shouldRefreshGui(feedback)) {
                                refreshGui.run();
                            }
                        });
    }

    void attemptRerollWithOutcome(
            Player player,
            int playerSlot,
            RerollMode mode,
            Consumer<RerollFeedback> onComplete) {
        if (player == null || mode == null || !plugin.isEnabled()) {
            complete(
                    onComplete,
                    new RerollFeedback(false, false, false, "現在リロール機能は利用できません", TONE_WARN));
            return;
        }
        UUID playerId = player.getUniqueId();
        int storageSize = player.getInventory().getStorageContents().length;
        ItemStack target =
                CraftGui.isStorageSlot(playerSlot, storageSize)
                        ? player.getInventory().getItem(playerSlot)
                        : null;
        String materialName =
                (target == null || target.getType().isAir()) ? null : target.getType().name();
        int amount = target == null ? 0 : target.getAmount();
        AffixRecord before = items.read(target);

        CandidateStatus status =
                validateCandidate(
                        config.enabled(),
                        inFlight.contains(playerId),
                        economy.isAvailable(),
                        materialName,
                        amount,
                        before);
        if (status != CandidateStatus.OK) {
            String message = validationMessage(status);
            player.sendMessage(Component.text(message, validationColor(status)));
            complete(
                    onComplete,
                    new RerollFeedback(false, false, false, message, TONE_WARN));
            return;
        }

        long nowMs = System.currentTimeMillis();
        ConfirmState existingConfirm = confirmStates.get(playerId);
        ConfirmDecision confirm =
                evaluateConfirm(existingConfirm, playerSlot, mode, before.rarity(), nowMs);
        if (confirm == ConfirmDecision.PROMPT_CONFIRM) {
            String prompt = highRarityConfirmPrompt(before.rarity(), config.confirmHighRaritySeconds());
            if (isConfirmDebounced(existingConfirm, playerSlot, mode, nowMs)) {
                complete(
                        onComplete,
                        new RerollFeedback(false, true, false, prompt, TONE_DANGER));
                return;
            }
            confirmStates.put(
                    playerId,
                    nextConfirmState(playerSlot, mode, nowMs, config.confirmHighRaritySeconds()));
            player.sendMessage(Component.text(prompt, NamedTextColor.RED));
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.8f);
            complete(
                    onComplete,
                    new RerollFeedback(false, true, false, prompt, TONE_DANGER));
            return;
        }
        confirmStates.remove(playerId);

        if (!inFlight.add(playerId)) {
            String message = validationMessage(CandidateStatus.IN_FLIGHT);
            player.sendMessage(Component.text(message, NamedTextColor.YELLOW));
            complete(
                    onComplete,
                    new RerollFeedback(false, false, false, message, TONE_WARN));
            return;
        }

        ItemStack snapshot = target.clone();
        GearKind gear = GearKind.fromMaterialName(target.getType().name());
        int rerollsBefore = items.readRerolls(target);
        long costMinor = RerollPricing.costMinor(mode, before.rarity(), rerollsBefore, config);
        int craftCount = progress.count(player);
        int level = CraftLevel.level(craftCount, tables.thresholds());
        String reason = "craft_reroll_" + mode.name().toLowerCase(Locale.ROOT);
        String idemSuffix = nowMs + "-" + idemSeq.incrementAndGet();

        try {
            economy.chargeSinkAsync(
                    playerId,
                    costMinor,
                    reason,
                    idemSuffix,
                    outcome -> {
                        RerollFeedback feedback;
                        try {
                            feedback =
                                    handleChargeOutcome(
                                            player,
                                            playerId,
                                            playerSlot,
                                            mode,
                                            gear,
                                            level,
                                            snapshot,
                                            before,
                                            rerollsBefore,
                                            costMinor,
                                            idemSuffix,
                                            outcome);
                        } catch (Throwable t) {
                            plugin.getLogger()
                                    .log(
                                            Level.WARNING,
                                            "Unexpected error in crafting reroll callback for " + playerId,
                                            t);
                            feedback =
                                    new RerollFeedback(
                                            false,
                                            false,
                                            false,
                                            "リロール処理中にエラーが発生しました",
                                            TONE_DANGER);
                        } finally {
                            inFlight.remove(playerId);
                        }
                        complete(onComplete, feedback);
                    });
        } catch (Throwable ex) {
            inFlight.remove(playerId);
            plugin.getLogger()
                    .log(Level.WARNING, "Failed to start crafting reroll charge for " + playerId, ex);
            String message = "リロール処理の開始に失敗しました";
            player.sendMessage(Component.text(message, NamedTextColor.RED));
            complete(
                    onComplete,
                    new RerollFeedback(false, false, false, message, TONE_DANGER));
        }
    }

    private RerollFeedback handleChargeOutcome(
            Player player,
            UUID playerId,
            int playerSlot,
            RerollMode mode,
            GearKind gear,
            int level,
            ItemStack snapshot,
            AffixRecord before,
            int rerollsBefore,
            long costMinor,
            String idemSuffix,
            CraftEconomyClient.ChargeOutcome outcome) {
        if (outcome != CraftEconomyClient.ChargeOutcome.CHARGED) {
            String message = chargeFailureMessage(outcome, costMinor, config.currencyScale());
            if (player.isOnline()) {
                player.sendMessage(Component.text(message, NamedTextColor.RED));
            }
            return new RerollFeedback(false, false, false, message, TONE_DANGER);
        }

        ItemStack live =
                (player.isOnline()
                                && CraftGui.isStorageSlot(
                                        playerSlot, player.getInventory().getStorageContents().length))
                        ? player.getInventory().getItem(playerSlot)
                        : null;
        if (!player.isOnline() || !matchesSnapshot(snapshot, live)) {
            economy.refundSinkAsync(
                    playerId, costMinor, "craft_reroll_refund", "refund-" + idemSuffix);
            String message = "対象装備が移動または変更されたためリロールを中断し、コインを返金しました";
            if (player.isOnline()) {
                player.sendMessage(Component.text(message, NamedTextColor.YELLOW));
            }
            return new RerollFeedback(false, false, true, message, TONE_WARN);
        }

        String[] resultMessage = new String[1];
        boolean applied =
                runPostChargeApply(
                        () -> {
                            RollSource random = RollSource.of(ThreadLocalRandom.current());
                            AffixRecord rolled =
                                    mode == RerollMode.FULL
                                            ? roller.roll(gear, level, random, tables)
                                            : roller.rollKeepRarity(gear, before, random, tables);
                            ItemStack updated = live.clone();
                            items.apply(updated, rolled, nextRerollCount(rerollsBefore));
                            player.getInventory().setItem(playerSlot, updated);
                            CraftFeedback.playReroll(
                                    player, rolled.rarity(), mode, tables.feedbackEnabled());
                            if (mode == RerollMode.FULL
                                    && (rolled.rarity() == Rarity.EPIC
                                            || rolled.rarity() == Rarity.LEGENDARY)) {
                                CraftLife.note(player, rolled.rarity());
                            }
                            String message =
                                    formatResultMessage(
                                            mode,
                                            before,
                                            rolled,
                                            costMinor,
                                            config.currencyScale());
                            resultMessage[0] = message;
                            player.sendMessage(Component.text(message, NamedTextColor.GREEN));
                        },
                        economy,
                        playerId,
                        costMinor,
                        idemSuffix,
                        plugin.getLogger());
        if (applied) {
            String message = resultMessage[0] == null ? "付け直しが完了しました" : resultMessage[0];
            return new RerollFeedback(true, false, false, message, TONE_OK);
        }
        String failMessage = "リロール結果の反映中にエラーが発生したため、コインを返金しました";
        if (player.isOnline()) {
            player.sendMessage(Component.text(failMessage, NamedTextColor.YELLOW));
        }
        return new RerollFeedback(false, false, true, failMessage, TONE_WARN);
    }

    private static boolean shouldRefreshGui(RerollFeedback feedback) {
        return feedback != null
                && (feedback.success()
                        || feedback.confirmPrompted()
                        || feedback.refunded()
                        || TONE_DANGER.equals(feedback.tone()));
    }

    private static void complete(Consumer<RerollFeedback> onComplete, RerollFeedback feedback) {
        if (onComplete != null) {
            onComplete.accept(feedback);
        }
    }

    boolean isInFlight(UUID playerId) {
        return playerId != null && inFlight.contains(playerId);
    }

    boolean isConfirmPending(UUID playerId, int playerSlot, RerollMode mode) {
        return isConfirmPending(playerId, playerSlot, mode, System.currentTimeMillis());
    }

    boolean isConfirmPending(UUID playerId, int playerSlot, RerollMode mode, long nowMs) {
        if (playerId == null || mode == null) {
            return false;
        }
        ConfirmState state = confirmStates.get(playerId);
        return state != null
                && state.playerSlot() == playerSlot
                && state.mode() == mode
                && nowMs <= state.expiresAtMs();
    }

    void clearConfirmIfSlotChanged(UUID playerId, int newSlot) {
        if (playerId == null) {
            return;
        }
        ConfirmState state = confirmStates.get(playerId);
        if (state != null && state.playerSlot() != newSlot) {
            confirmStates.remove(playerId);
        }
    }

    void clearConfirm(UUID playerId) {
        if (playerId != null) {
            confirmStates.remove(playerId);
        }
    }

    void shutdown() {
        inFlight.clear();
        confirmStates.clear();
    }

    static boolean isSelectableTarget(ItemStack stack, AffixItems items) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() != 1 || items == null) {
            return false;
        }
        return GearKind.fromMaterialName(stack.getType().name()).craftTarget() && items.read(stack) != null;
    }

    static CandidateStatus validateCandidate(
            boolean rerollEnabled,
            boolean isInFlight,
            boolean economyAvailable,
            String materialName,
            int amount,
            AffixRecord record) {
        if (!rerollEnabled) {
            return CandidateStatus.DISABLED;
        }
        if (isInFlight) {
            return CandidateStatus.IN_FLIGHT;
        }
        if (materialName == null || materialName.isBlank() || amount <= 0) {
            return CandidateStatus.NO_ITEM;
        }
        if (!GearKind.fromMaterialName(materialName).craftTarget()) {
            return CandidateStatus.NOT_TARGET_GEAR;
        }
        if (record == null) {
            return CandidateStatus.NO_AFFIX;
        }
        if (amount != 1) {
            return CandidateStatus.STACKED_ITEM;
        }
        if (!economyAvailable) {
            return CandidateStatus.ECONOMY_UNAVAILABLE;
        }
        return CandidateStatus.OK;
    }

    static ConfirmDecision evaluateConfirm(
            ConfirmState existing, int playerSlot, RerollMode mode, Rarity currentRarity, long nowMs) {
        if (!RerollPricing.requiresHighRarityConfirm(mode, currentRarity)) {
            return ConfirmDecision.NOT_REQUIRED;
        }
        if (existing != null
                && existing.playerSlot() == playerSlot
                && existing.mode() == mode
                && (nowMs - existing.createdAtMs()) >= MIN_CONFIRM_DELAY_MS
                && nowMs <= existing.expiresAtMs()) {
            return ConfirmDecision.CONFIRMED;
        }
        return ConfirmDecision.PROMPT_CONFIRM;
    }

    static boolean isConfirmDebounced(
            ConfirmState existing, int playerSlot, RerollMode mode, long nowMs) {
        return existing != null
                && existing.playerSlot() == playerSlot
                && existing.mode() == mode
                && nowMs <= existing.expiresAtMs()
                && (nowMs - existing.createdAtMs()) < MIN_CONFIRM_DELAY_MS;
    }

    static ConfirmState nextConfirmState(int playerSlot, RerollMode mode, long nowMs, int confirmSeconds) {
        int clampedSeconds = Math.max(1, confirmSeconds);
        return new ConfirmState(playerSlot, mode, nowMs, nowMs + clampedSeconds * 1000L);
    }

    static int nextRerollCount(int rerollsBefore) {
        if (rerollsBefore < 0) {
            return 1;
        }
        return rerollsBefore >= Integer.MAX_VALUE ? Integer.MAX_VALUE : rerollsBefore + 1;
    }

    static boolean runPostChargeApply(
            Runnable applyTask,
            CraftEconomy economy,
            UUID playerId,
            long costMinor,
            String idemSuffix,
            Logger logger) {
        try {
            applyTask.run();
            return true;
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "Crafting reroll apply failed after charge; refunding player="
                                + playerId
                                + " minor="
                                + costMinor,
                        ex);
            }
            if (economy != null) {
                economy.refundSinkAsync(
                        playerId, costMinor, "craft_reroll_refund", "refund-" + idemSuffix);
            }
            return false;
        }
    }

    static <T> boolean matchesSnapshot(T snapshot, T live) {
        return snapshot != null && live != null && snapshot.equals(live);
    }

    static String highRarityConfirmPrompt(Rarity rarity, int confirmSeconds) {
        return "警告: "
                + CraftTexts.rarityName(rarity)
                + " の装備に全体リロールを行うとレアリティが下がる可能性があります。確定するには "
                + confirmSeconds
                + " 秒以内にもう一度クリックしてください。";
    }

    static String validationMessage(CandidateStatus status) {
        return switch (status) {
            case DISABLED -> "現在リロール機能は無効です";
            case IN_FLIGHT -> "現在リロール処理中です。完了までお待ちください";
            case NO_ITEM, NOT_TARGET_GEAR, NO_AFFIX -> "付加効果のある対象装備を選択してください";
            case STACKED_ITEM -> "スタックされた装備（1個以外）はリロールできません";
            case ECONOMY_UNAVAILABLE -> "現在経済システム停止中のためリロールできません";
            case OK -> "";
        };
    }

    static String chargeFailureMessage(CraftEconomyClient.ChargeOutcome outcome, long costMinor, int scale) {
        if (outcome == null) {
            return "リロールの課金に失敗しました。時間をおいて再試行してください";
        }
        return switch (outcome) {
            case INSUFFICIENT_FUNDS -> "所持金が不足しています（必要: "
                    + RerollPricing.formatMinor(costMinor, scale)
                    + "）";
            case CORE_INACTIVE -> "現在経済システム停止中のためリロールできません";
            default -> "リロールの課金に失敗しました。時間をおいて再試行してください";
        };
    }

    static String formatResultMessage(
            RerollMode mode, AffixRecord before, AffixRecord rolled, long costMinor, int scale) {
        String modeLabel = mode == RerollMode.KEEP_RARITY ? "効果だけリロール" : "全体リロール";
        StringBuilder affixesText = new StringBuilder();
        for (RolledAffix affix : rolled.affixes()) {
            if (!affixesText.isEmpty()) {
                affixesText.append(" / ");
            }
            affixesText.append(CraftTexts.affixName(affix.kind())).append(" ").append(affix.percent()).append("%");
        }
        return "[付け直し] "
                + modeLabel
                + ": "
                + CraftTexts.rarityName(before.rarity())
                + " → "
                + CraftTexts.rarityName(rolled.rarity())
                + "（"
                + affixesText
                + " / 消費: "
                + RerollPricing.formatMinor(costMinor, scale)
                + "）";
    }

    private static NamedTextColor validationColor(CandidateStatus status) {
        return status == CandidateStatus.IN_FLIGHT ? NamedTextColor.YELLOW : NamedTextColor.RED;
    }
}
