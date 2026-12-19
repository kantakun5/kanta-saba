package dev.fugu.trade;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.money.MoneyParser;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

final class TradeService {
    private static final long INVITE_TTL_MS = 60_000L;
    private static final long DENY_COOLDOWN_MS = 15_000L;
    private static final long CANCEL_COOLDOWN_MS = 3_000L;

    private record Invite(UUID initiatorId, String initiatorName, long expiresAtMs) {}

    private final JavaPlugin plugin;
    private final TradeEconomy economy;
    private final TradePersistence persistence;
    private final TradePendingStore pending;
    private final TradeSettlementEngine settlementEngine;
    private final int taxPercent;
    private final long finalWindowMs;
    private final long maxOfferMinor;
    private final long debounceMs;
    private final long chatTimeoutMs;
    private final Map<UUID, TradeSession> byPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, TradeSession> byId = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastClickMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> waitingChatUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, Invite>> invitesByTarget = new ConcurrentHashMap<>();
    private final Map<String, Long> inviteCooldownUntil = new ConcurrentHashMap<>();
    private TradeGui gui;

    TradeService(
            JavaPlugin plugin,
            TradeEconomy economy,
            TradePersistence persistence,
            TradePendingStore pending) {
        this.plugin = plugin;
        this.economy = economy;
        this.persistence = persistence;
        this.pending = pending;
        this.taxPercent =
                TradeLogic.clampTaxPercent(
                        plugin.getConfig().getInt("tax-percent", TradeLogic.DEFAULT_TAX_PERCENT));
        this.finalWindowMs =
                Math.max(
                        0L,
                        plugin.getConfig()
                                .getLong("final-window-ms", TradeLogic.DEFAULT_FINAL_WINDOW_MS));
        this.maxOfferMinor =
                Math.max(1L, plugin.getConfig().getLong("max-offer-minor", 1_000_000_000L));
        this.debounceMs = Math.max(50L, plugin.getConfig().getLong("debounce-ms", 250L));
        this.chatTimeoutMs =
                Math.max(5_000L, plugin.getConfig().getLong("amount-chat-timeout-ms", 30_000L));
        this.settlementEngine =
                new TradeSettlementEngine(
                        economy,
                        task -> plugin.getServer().getScheduler().runTask(plugin, task),
                        task -> plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task),
                        plugin.getLogger(),
                        new SettlementPort());
    }

    void setGui(TradeGui gui) {
        this.gui = gui;
    }

    TradeEconomy economy() {
        return economy;
    }

    int taxPercent() {
        return taxPercent;
    }

    long finalWindowMs() {
        return finalWindowMs;
    }

    boolean waitingForAmount(UUID playerId) {
        Long until = waitingChatUntil.get(playerId);
        return until != null && until >= System.currentTimeMillis();
    }

    TradeSession sessionOf(UUID playerId) {
        return byPlayer.get(playerId);
    }

    TradeSession sessionById(UUID sessionId) {
        return byId.get(sessionId);
    }

    void recoverOnEnable() {
        for (TradeSession session : persistence.loadAll()) {
            if (session.phase() == TradeSession.Phase.DONE) {
                persistence.remove(session.id());
                continue;
            }
            register(session);
        }
        processPendingRecoveries(true);
        for (Player player : Bukkit.getOnlinePlayers()) {
            deliverPending(player);
        }
    }

    void tick() {
        refreshOpenCountdowns();
        processPendingRecoveries(false);
        expireInvites();
    }

    private void processPendingRecoveries(boolean initialBoot) {
        if (byId.isEmpty()) {
            return;
        }
        Optional<ControlContext> ctxOpt = economy.activeContext();
        for (TradeSession session : List.copyOf(byId.values())) {
            if (session.isSettlementRunning()) {
                continue;
            }
            TradeLogic.RecoveryAction action =
                    TradeLogic.decideRecovery(
                            session.phase(),
                            session.leftCaptured(),
                            session.rightCaptured(),
                            session.leftTaxDone(),
                            session.rightTaxDone(),
                            session.capturePhaseStarted());
            if (action == TradeLogic.RecoveryAction.NONE) {
                unregister(session);
                persistence.remove(session.id());
                continue;
            }
            if (action == TradeLogic.RecoveryAction.MIGRATE_CAPTURED_TO_PENDING) {
                migrateCapturedToPending(session);
                continue;
            }
            if (!initialBoot && session.phase() == TradeSession.Phase.OFFERING) {
                continue;
            }
            boolean needsCore =
                    session.rollbackPending()
                            || session.capturePhaseStarted()
                            || TradeLogic.recoveryRequiresCoreActive(
                                    session.phase(),
                                    session.hasAnyHold(),
                                    session.leftTaxDone(),
                                    session.rightTaxDone(),
                                    session.leftTaxTreasuryPaid(),
                                    session.leftTaxBurned(),
                                    session.rightTaxTreasuryPaid(),
                                    session.rightTaxBurned());
            if (!needsCore) {
                returnOffersToOwners(session, "再起動のため取引をキャンセルしました");
                unregister(session);
                persistence.remove(session.id());
                continue;
            }
            if (ctxOpt.isEmpty()) {
                if (initialBoot) {
                    plugin.getLogger()
                            .warning(
                                    "deferring trade recovery (Core not ACTIVE): "
                                            + session.id()
                                            + " phase="
                                            + session.phase());
                }
                continue;
            }
            boolean bootCancel =
                    action == TradeLogic.RecoveryAction.ROLLBACK_AND_CANCEL
                            && (initialBoot
                                    || session.cancelAfterRollback()
                                    || session.loadedFromBoot());
            settlementEngine.run(session, ctxOpt.get(), bootCancel);
        }
    }

    void start(Player initiator, Player target) {
        if (initiator.getUniqueId().equals(target.getUniqueId())) {
            initiator.sendMessage("自分自身とは取引できません");
            return;
        }
        TradeSession existing = byPlayer.get(initiator.getUniqueId());
        boolean sameExisting = existing != null && existing.isParticipant(target.getUniqueId());
        String targetTopType =
                target.isOnline() ? target.getOpenInventory().getTopInventory().getType().name() : null;
        TradeLogic.OpenAction action =
                TradeLogic.decideTradeStart(
                        initiator.isDead(),
                        target.isOnline(),
                        target.isDead(),
                        existing != null && !sameExisting,
                        byPlayer.containsKey(target.getUniqueId()) && !sameExisting,
                        sameExisting,
                        isOnCooldown(initiator.getUniqueId(), target.getUniqueId()),
                        targetTopType);
        switch (action) {
            case REJECT_DEAD_SELF -> initiator.sendMessage("死亡中は取引できません");
            case REJECT_OFFLINE -> initiator.sendMessage("相手がオフラインです");
            case REJECT_DEAD_TARGET -> initiator.sendMessage("相手は死亡中です");
            case REJECT_BUSY_SELF -> initiator.sendMessage("すでに別の取引中です（/trade cancel）");
            case REJECT_BUSY_TARGET -> initiator.sendMessage("相手は別の取引中です");
            case REJECT_COOLDOWN -> initiator.sendMessage("少し待ってから取引リクエストを送ってください");
            case SEND_INVITE -> sendInvite(initiator, target);
            case OPEN_NOW -> {
                if (sameExisting) {
                    if (existing.isLeft(initiator.getUniqueId())) {
                        existing.updateNames(initiator.getName(), target.getName());
                    } else {
                        existing.updateNames(target.getName(), initiator.getName());
                    }
                    openBoth(existing);
                } else {
                    beginNewSession(initiator, target);
                }
            }
            case REJECT_SELF -> initiator.sendMessage("自分自身とは取引できません");
        }
    }

    void requestTrade(Player initiator, Player target) {
        if (initiator.getUniqueId().equals(target.getUniqueId())) {
            initiator.sendMessage("自分自身とは取引できません");
            return;
        }
        if (initiator.isDead()) {
            initiator.sendMessage("死亡中は取引できません");
            return;
        }
        if (!target.isOnline()) {
            initiator.sendMessage("相手がオフラインです");
            return;
        }
        if (target.isDead()) {
            initiator.sendMessage("相手は死亡中です");
            return;
        }
        if (byPlayer.containsKey(initiator.getUniqueId())) {
            initiator.sendMessage("すでに別の取引中です（/trade cancel）");
            return;
        }
        if (byPlayer.containsKey(target.getUniqueId())) {
            initiator.sendMessage("相手は別の取引中です");
            return;
        }
        if (isOnCooldown(initiator.getUniqueId(), target.getUniqueId())) {
            initiator.sendMessage("少し待ってから取引リクエストを送ってください");
            return;
        }
        sendInvite(initiator, target);
    }

    void acceptInvite(Player target, String initiatorNameOpt) {
        if (target.isDead()) {
            target.sendMessage("死亡中は取引できません");
            return;
        }
        if (byPlayer.containsKey(target.getUniqueId())) {
            target.sendMessage("すでに別の取引中です（/trade cancel）");
            return;
        }
        Invite invite = popMatchingInvite(target.getUniqueId(), initiatorNameOpt);
        if (invite == null) {
            target.sendMessage("有効な取引リクエストがありません");
            return;
        }
        Player initiator = Bukkit.getPlayer(invite.initiatorId());
        if (initiator == null || !initiator.isOnline()) {
            target.sendMessage("相手がオフラインです");
            return;
        }
        if (initiator.isDead()) {
            target.sendMessage("相手は死亡中です");
            return;
        }
        if (byPlayer.containsKey(initiator.getUniqueId())) {
            target.sendMessage("相手はすでに別の取引中です");
            return;
        }
        beginNewSession(initiator, target);
    }

    void denyInvite(Player target, String initiatorNameOpt) {
        Invite invite = popMatchingInvite(target.getUniqueId(), initiatorNameOpt);
        if (invite == null) {
            target.sendMessage("取引リクエストがありません");
            return;
        }
        setCooldown(invite.initiatorId(), target.getUniqueId(), DENY_COOLDOWN_MS);
        target.sendMessage(invite.initiatorName() + " の取引リクエストを拒否しました");
        Player initiator = Bukkit.getPlayer(invite.initiatorId());
        if (initiator != null && initiator.isOnline()) {
            initiator.sendMessage(target.getName() + " が取引リクエストを拒否しました");
        }
    }

    private void sendInvite(Player initiator, Player target) {
        Invite invite =
                new Invite(
                        initiator.getUniqueId(),
                        initiator.getName(),
                        System.currentTimeMillis() + INVITE_TTL_MS);
        invitesByTarget
                .computeIfAbsent(target.getUniqueId(), ignored -> new ConcurrentHashMap<>())
                .put(initiator.getUniqueId(), invite);
        initiator.sendMessage(
                target.getName() + " に取引リクエストを送りました（/trade accept 待ち）");
        target.sendMessage(
                initiator.getName()
                        + " から取引リクエストが届いています。/trade accept "
                        + initiator.getName()
                        + " で承諾、/trade deny "
                        + initiator.getName()
                        + " で拒否");
    }

    private Invite popMatchingInvite(UUID targetId, String initiatorNameOpt) {
        Map<UUID, Invite> map = invitesByTarget.get(targetId);
        if (map == null || map.isEmpty()) {
            return null;
        }
        long now = System.currentTimeMillis();
        Invite best = null;
        for (Iterator<Map.Entry<UUID, Invite>> it = map.entrySet().iterator(); it.hasNext(); ) {
            Invite inv = it.next().getValue();
            if (inv.expiresAtMs() < now) {
                it.remove();
                continue;
            }
            if (initiatorNameOpt != null && !initiatorNameOpt.isBlank()) {
                if (inv.initiatorName().equalsIgnoreCase(initiatorNameOpt.trim())) {
                    best = inv;
                    break;
                }
            } else if (best == null || inv.expiresAtMs() > best.expiresAtMs()) {
                best = inv;
            }
        }
        if (best != null) {
            map.remove(best.initiatorId());
        }
        return best;
    }

    private void beginNewSession(Player initiator, Player target) {
        TradeSession session =
                new TradeSession(
                        UUID.randomUUID(),
                        initiator.getUniqueId(),
                        initiator.getName(),
                        target.getUniqueId(),
                        target.getName());
        register(session);
        persistence.save(session);
        initiator.sendMessage("取引を開始: " + target.getName() + "（距離・戦闘制限なし）");
        target.sendMessage(initiator.getName() + " が取引を開きました。キャンセルは GUI から。");
        openBoth(session);
    }

    void openPickerOrResume(Player player) {
        if (player.isDead()) {
            player.sendMessage("死亡中は取引できません");
            return;
        }
        deliverPending(player);
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session != null) {
            if (gui != null) {
                gui.open(player, session);
            }
            return;
        }
        new TradePickerGui(plugin).open(player);
    }

    void cancelByPlayer(Player player) {
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null) {
            player.sendMessage("取引中ではありません");
            return;
        }
        if (!TradeLogic.canCancel(session.phase())) {
            player.sendMessage("精算中はキャンセルできません");
            return;
        }
        UUID partnerId = session.partnerId(player.getUniqueId());
        setCooldown(partnerId, player.getUniqueId(), CANCEL_COOLDOWN_MS);
        cancel(session, player.getName() + " がキャンセルしました");
    }

    void cancel(TradeSession session, String reason) {
        if (session.phase() == TradeSession.Phase.DONE) {
            return;
        }
        if (session.phase() == TradeSession.Phase.CAPTURED) {
            migrateCapturedToPending(session);
            return;
        }
        if (!TradeLogic.canCancel(session.phase())) {
            return;
        }
        economy.activeContext()
                .ifPresent(
                        ctx -> {
                            economy.releaseQuiet(
                                    session.id(), "cancel-rel-left", session.leftHoldOp(), ctx);
                            economy.releaseQuiet(
                                    session.id(), "cancel-rel-right", session.rightHoldOp(), ctx);
                            economy.releaseQuiet(
                                    session.id(),
                                    "cancel-rel-left-tax",
                                    session.leftTaxHoldOp(),
                                    ctx);
                            economy.releaseQuiet(
                                    session.id(),
                                    "cancel-rel-right-tax",
                                    session.rightTaxHoldOp(),
                                    ctx);
                        });
        returnOffersToOwners(session, reason);
        unregister(session);
        persistence.remove(session.id());
    }

    void onDeath(PlayerDeathEvent event) {
        Player dead = event.getEntity();
        UUID deadId = dead.getUniqueId();
        waitingChatUntil.remove(deadId);
        invitesByTarget.remove(deadId);
        for (Map<UUID, Invite> map : invitesByTarget.values()) {
            map.remove(deadId);
        }
        TradeSession session = byPlayer.get(deadId);
        if (session == null || !TradeLogic.canCancel(session.phase())) {
            return;
        }
        UUID partnerId = session.partnerId(deadId);
        List<ItemStack> deadItems = session.takeAll(deadId);
        List<ItemStack> partnerItems = session.takeAll(partnerId);
        if (!event.getKeepInventory()) {
            for (ItemStack stack : deadItems) {
                if (!TradeSession.isEmpty(stack)) {
                    event.getDrops().add(stack);
                }
            }
        } else {
            List<ItemStack> keptDeadItems = filterNonVanishing(deadItems);
            if (!keptDeadItems.isEmpty() && !pending.enqueueAll(deadId, keptDeadItems)) {
                plugin.getLogger()
                        .severe(
                                "failed to persist keepInventory trade return items; dropping safely player="
                                        + deadId);
                for (ItemStack stack : keptDeadItems) {
                    if (!TradeSession.isEmpty(stack)) {
                        event.getDrops().add(stack);
                    }
                }
            }
        }
        giveBack(partnerId, partnerItems);
        closeGuis(session);
        messageBoth(session, dead.getName() + " が死亡したため取引をキャンセルしました");
        unregister(session);
        persistence.remove(session.id());
    }

    void onQuit(Player player) {
        waitingChatUntil.remove(player.getUniqueId());
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null || session.phase() == TradeSession.Phase.DONE) {
            return;
        }
        Player partner = Bukkit.getPlayer(session.partnerId(player.getUniqueId()));
        if (partner != null && partner.isOnline()) {
            partner.sendMessage(player.getName() + " が切断しました。取引は残っています。キャンセル可。");
            refresh(session);
        }
    }

    void onJoin(Player player) {
        deliverPending(player);
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        if (session.phase() == TradeSession.Phase.CAPTURED) {
            migrateCapturedToPending(session);
            return;
        }
        if (player.isDead()) {
            return;
        }
        player.sendMessage("未完了の取引があります。/trade で再開、キャンセルは GUI から。");
        if (gui != null) {
            plugin.getServer()
                    .getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (player.isOnline()
                                        && !player.isDead()
                                        && byId.containsKey(session.id())
                                        && session.phase() != TradeSession.Phase.DONE) {
                                    gui.open(player, session);
                                }
                            });
        }
    }

    boolean beginChatAmount(Player player) {
        if (player.isDead()) {
            player.sendMessage("死亡中は操作できません");
            return false;
        }
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null || !session.offering()) {
            return false;
        }
        waitingChatUntil.put(player.getUniqueId(), System.currentTimeMillis() + chatTimeoutMs);
        player.closeInventory();
        player.sendMessage("出すコインの金額をチャットに入力（例 12.50）。cancel で戻る。");
        return true;
    }

    boolean handleChat(Player player, String raw) {
        Long until = waitingChatUntil.get(player.getUniqueId());
        if (until == null) {
            return false;
        }
        waitingChatUntil.remove(player.getUniqueId());
        if (player.isDead()) {
            player.sendMessage("死亡中は操作できません");
            return true;
        }
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null) {
            return true;
        }
        String text = raw == null ? "" : raw.trim();
        if (text.equalsIgnoreCase("cancel") || text.equalsIgnoreCase("キャンセル")) {
            player.sendMessage("金額入力をキャンセルしました");
            reopenLater(player, session);
            return true;
        }
        try {
            long minor =
                    MoneyParser.parseMajorExact(economy.currencyId(), text, economy.scale())
                            .amountMinor();
            applyCoinAmount(player, session, minor);
        } catch (RuntimeException ex) {
            player.sendMessage("金額が不正です: " + text);
        }
        reopenLater(player, session);
        return true;
    }

    void addCoins(Player player, long deltaMinor) {
        if (player.isDead()) {
            player.sendMessage("死亡中は操作できません");
            return;
        }
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null || !session.offering()) {
            return;
        }
        long next = session.coins(player.getUniqueId()) + deltaMinor;
        applyCoinAmount(player, session, next);
    }

    void clearCoins(Player player) {
        if (player.isDead()) {
            player.sendMessage("死亡中は操作できません");
            return;
        }
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        applyCoinAmount(player, session, 0L);
    }

    private void applyCoinAmount(Player player, TradeSession session, long minor) {
        long clamped = Math.max(0L, minor);
        if (clamped > maxOfferMinor) {
            player.sendMessage("上限超過");
            return;
        }
        if (clamped > 0) {
            Optional<Long> bal = economy.balanceMinor(player.getUniqueId());
            if (bal.isEmpty()) {
                player.sendMessage("残高を確認できません（Core 未ACTIVE）");
                return;
            }
            if (bal.get() < clamped) {
                player.sendMessage(
                        "残高不足（残高 " + TradeLogic.formatMinor(bal.get(), economy.scale()) + "）");
                return;
            }
        }
        if (session.setCoins(player.getUniqueId(), clamped)) {
            persistence.save(session);
            refresh(session);
            Player partner = Bukkit.getPlayer(session.partnerId(player.getUniqueId()));
            if (partner != null) {
                partner.sendMessage("内容が変わったので確認を解除しました");
            }
            player.sendMessage("出すコイン: " + TradeLogic.formatMinor(clamped, economy.scale()));
        }
    }

    String tryPlace(Player player, ItemStack incoming) {
        if (player != null && player.isDead()) {
            return "死亡中は操作できません";
        }
        if (TradeSession.isEmpty(incoming)) {
            return null;
        }
        return offerRejectReason(incoming);
    }

    /**
     * B-257: the single existing ban judgement (binding curse, boss residue, filled
     * bag / filled container) shared by deposit and final confirmation. Fail-closed:
     * if the item state cannot be judged at all, the deposit/settle is refused with
     * {@link TradeItemRules#UNDECIDABLE_REASON} instead of letting the item through.
     */
    static String offerRejectReason(ItemStack stack) {
        try {
            if (TradeEnchantInspector.hasBindingCurse(stack)) {
                return rejectBindingMessage();
            }
            return BagSoftDep.rejectReason(stack);
        } catch (RuntimeException | LinkageError ex) {
            return TradeItemRules.UNDECIDABLE_REASON;
        }
    }

    /** First banned item reason across a side's escrowed offers, or {@code null} when all pass. */
    static String firstBannedOfferReason(List<ItemStack> items) {
        if (items == null) {
            return TradeItemRules.UNDECIDABLE_REASON;
        }
        for (ItemStack stack : items) {
            if (TradeSession.isEmpty(stack)) {
                continue;
            }
            String reason = offerRejectReason(stack);
            if (reason != null) {
                return reason;
            }
        }
        return null;
    }

    /** Re-checks both sides' escrowed items in a session (B-257 final-confirmation gate). */
    static String firstBannedOfferReason(TradeSession session) {
        if (session == null) {
            return TradeItemRules.UNDECIDABLE_REASON;
        }
        String left = firstBannedOfferReason(session.itemsPresent(session.leftId()));
        if (left != null) {
            return left;
        }
        return firstBannedOfferReason(session.itemsPresent(session.rightId()));
    }

    static String rejectBindingMessage() {
        return "束縛の呪い付きアイテムは取引に出せません";
    }

    static String rejectPlaceReason(boolean hasBindingCurse, String bagRejectReason) {
        if (hasBindingCurse) {
            return rejectBindingMessage();
        }
        return bagRejectReason;
    }

    static List<ItemStack> filterNonVanishing(List<ItemStack> items) {
        return filterNonVanishing(
                items,
                stack ->
                        TradeSession.isEmpty(stack)
                                || TradeEnchantInspector.hasVanishingCurse(stack));
    }

    static <T> List<T> filterNonVanishing(
            List<T> items, java.util.function.Predicate<T> isVanishing) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<T> kept = new ArrayList<>(items.size());
        for (T item : items) {
            if (item != null && !isVanishing.test(item)) {
                kept.add(item);
            }
        }
        return kept;
    }

    void onOfferMutated(TradeSession session) {
        persistence.save(session);
        refresh(session);
        messageBoth(session, "内容が変わったので確認を解除しました");
    }

    void confirmOrFinal(Player player) {
        if (player.isDead()) {
            player.sendMessage("死亡中は確定できません");
            return;
        }
        if (!debounced(player.getUniqueId())) {
            return;
        }
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        if (session.phase() == TradeSession.Phase.SETTLING
                || session.phase() == TradeSession.Phase.PARTIAL_CAPTURED) {
            player.sendMessage("精算中です");
            return;
        }
        if (session.phase() == TradeSession.Phase.CAPTURED) {
            migrateCapturedToPending(session);
            return;
        }
        if (!session.offering()) {
            return;
        }
        if (session.bothSidesEmpty()) {
            player.sendMessage("何も出していません");
            return;
        }
        // B-257: re-run the existing ban judgement on the escrowed items before any
        // confirm/final is recorded, so a state change since deposit cannot settle.
        String banned = firstBannedOfferReason(session);
        if (banned != null) {
            player.sendMessage(
                    "取引を確定できません: " + banned + "（該当アイテムを取り除くかキャンセルしてください）");
            return;
        }
        long myCoins = session.coins(player.getUniqueId());
        if (myCoins > 0) {
            Optional<Long> bal = economy.balanceMinor(player.getUniqueId());
            if (bal.isEmpty() || bal.get() < myCoins) {
                player.sendMessage("残高不足です");
                return;
            }
        }
        long now = System.currentTimeMillis();
        TradeLogic.ConfirmState st = session.confirm();
        if (!st.bothConfirmed()) {
            session.confirmFrom(player.getUniqueId(), now);
            persistence.save(session);
            refresh(session);
            if (session.confirm().bothConfirmed()) {
                messageBoth(session, "双方確認。3秒後に最終確認できます");
            } else {
                player.sendMessage("確認しました。相手の確認待ち");
            }
            return;
        }
        if (!TradeLogic.finalUnlocked(st.bothConfirmedAtMs(), now, finalWindowMs)) {
            long wait = TradeLogic.remainingWindowMs(st.bothConfirmedAtMs(), now, finalWindowMs);
            player.sendMessage("最終確認まで " + ((wait + 99L) / 100L) / 10.0 + " 秒");
            refresh(session);
            return;
        }
        boolean bothFinal = session.finalFrom(player.getUniqueId(), now, finalWindowMs);
        persistence.save(session);
        refresh(session);
        if (!bothFinal) {
            player.sendMessage("最終確認しました。相手待ち");
            return;
        }
        beginSettle(session);
    }

    void refreshOpenCountdowns() {
        for (TradeSession session : byId.values()) {
            if (!session.offering()) {
                continue;
            }
            TradeLogic.ConfirmState st = session.confirm();
            if (st.bothConfirmed() && !st.bothFinal()) {
                refresh(session);
            }
        }
    }

    void saveAll() {
        for (TradeSession session : byId.values()) {
            if (session.phase() != TradeSession.Phase.DONE) {
                persistence.save(session);
            }
        }
    }

    private void beginSettle(TradeSession session) {
        // B-257 final gate: re-check the same items once more immediately before any
        // hold/capture. On rejection the escrowed items stay with their owners in the
        // session (nothing is taken/returned here), so no double return or loss can
        // occur; the owner may remove the item or cancel from OFFERING.
        String banned = firstBannedOfferReason(session);
        if (banned != null) {
            session.resetConfirms();
            persistence.save(session);
            messageBoth(
                    session,
                    "取引を確定できません: "
                            + banned
                            + "（アイテムは提示したまま。取り除くかキャンセルしてください）");
            refresh(session);
            return;
        }
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty() || economy.currency().isEmpty()) {
            session.resetConfirms();
            persistence.save(session);
            messageBoth(session, "取引失敗: FuguCore が利用できません（アイテムは提示したまま）");
            refresh(session);
            return;
        }
        Player leftP = Bukkit.getPlayer(session.leftId());
        Player rightP = Bukkit.getPlayer(session.rightId());
        if ((leftP != null && leftP.isDead()) || (rightP != null && rightP.isDead())) {
            session.resetConfirms();
            persistence.save(session);
            messageBoth(session, "取引失敗: 死亡中は精算できません");
            refresh(session);
            return;
        }
        ControlContext ctx = ctxOpt.get();
        TradeLogic.SettlePlan plan;
        synchronized (session) {
            if (session.phase() != TradeSession.Phase.OFFERING) {
                return;
            }
            if (session.isSettlementRunning()) {
                return;
            }
            session.beginSettleAttempt(taxPercent, ctx.controlEpoch());
            plan =
                    TradeLogic.SettlePlan.of(
                            session.settleLeftOffered(),
                            session.settleRightOffered(),
                            session.settleTaxPercent());
        }
        if (!persistence.save(session)) {
            session.resetToOfferingAfterRollback();
            messageBoth(session, "取引失敗: セッション保存エラー");
            refresh(session);
            return;
        }
        messageBoth(session, "精算を開始します…");
        refresh(session);
        if (plan.leftOffered() > 0L) {
            Optional<Long> bal = economy.balanceMinor(session.leftId());
            if (bal.isEmpty() || bal.get() < plan.leftOffered()) {
                session.resetToOfferingAfterRollback();
                persistence.save(session);
                messageBoth(session, "取引失敗: " + session.leftName() + " の残高不足（アイテムは提示したまま）");
                refresh(session);
                return;
            }
        }
        if (plan.rightOffered() > 0L) {
            Optional<Long> bal = economy.balanceMinor(session.rightId());
            if (bal.isEmpty() || bal.get() < plan.rightOffered()) {
                session.resetToOfferingAfterRollback();
                persistence.save(session);
                messageBoth(session, "取引失敗: " + session.rightName() + " の残高不足（アイテムは提示したまま）");
                refresh(session);
                return;
            }
        }
        settlementEngine.run(session, ctx, false);
    }

    /**
     * H-20: Immediately move both sides' captured items into durable {@link TradePendingStore}
     * and release active session locks so neither player blocks the other.
     */
    private boolean migrateCapturedToPending(TradeSession session) {
        List<ItemStack> toLeft = session.deliverSnapshot(session.leftId());
        List<ItemStack> toRight = session.deliverSnapshot(session.rightId());
        if (!pending.enqueueBoth(session.leftId(), toLeft, session.rightId(), toRight)) {
            persistence.save(session);
            return false;
        }
        session.clearDeliverBoth();
        unregister(session);
        persistence.remove(session.id());
        Player left = Bukkit.getPlayer(session.leftId());
        Player right = Bukkit.getPlayer(session.rightId());
        if (left != null) {
            deliverPending(left);
        }
        if (right != null) {
            deliverPending(right);
        }
        return true;
    }

    private void returnOffersToOwners(TradeSession session, String reason) {
        giveBack(session.leftId(), session.takeAll(session.leftId()));
        giveBack(session.rightId(), session.takeAll(session.rightId()));
        closeGuis(session);
        messageBoth(session, reason);
    }

    private void giveBack(UUID playerId, List<ItemStack> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        List<ItemStack> leftover = new ArrayList<>();
        if (player != null && player.isOnline() && !player.isDead()) {
            for (ItemStack stack : items) {
                if (TradeSession.isEmpty(stack)) {
                    continue;
                }
                var left = player.getInventory().addItem(stack);
                leftover.addAll(left.values());
            }
        } else {
            for (ItemStack stack : items) {
                if (!TradeSession.isEmpty(stack)) {
                    leftover.add(stack);
                }
            }
        }
        pending.enqueueAll(playerId, leftover);
        if (player != null && player.isOnline() && !player.isDead() && !leftover.isEmpty()) {
            player.sendMessage("入りきらなかった分はログイン時に再試行します");
        }
    }

    void deliverPending(Player player) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return;
        }
        int n = pending.deliver(player);
        if (n > 0) {
            player.sendMessage("未受取の取引アイテムを " + n + " 個受け取りました");
        }
        TradeSession session = byPlayer.get(player.getUniqueId());
        if (session != null && session.phase() == TradeSession.Phase.CAPTURED) {
            migrateCapturedToPending(session);
        }
    }

    private void register(TradeSession session) {
        byId.put(session.id(), session);
        byPlayer.put(session.leftId(), session);
        byPlayer.put(session.rightId(), session);
    }

    private void unregister(TradeSession session) {
        session.setPhase(TradeSession.Phase.DONE);
        byId.remove(session.id());
        byPlayer.remove(session.leftId(), session);
        byPlayer.remove(session.rightId(), session);
    }

    private void openBoth(TradeSession session) {
        if (gui == null) {
            return;
        }
        Player left = Bukkit.getPlayer(session.leftId());
        Player right = Bukkit.getPlayer(session.rightId());
        if (left != null && !left.isDead()) {
            gui.open(left, session);
        }
        if (right != null && !right.isDead()) {
            gui.open(right, session);
        }
    }

    void refresh(TradeSession session) {
        if (gui == null) {
            return;
        }
        Player left = Bukkit.getPlayer(session.leftId());
        Player right = Bukkit.getPlayer(session.rightId());
        if (left != null) {
            gui.refresh(left, session);
        }
        if (right != null) {
            gui.refresh(right, session);
        }
    }

    private void closeGuis(TradeSession session) {
        for (UUID id : List.of(session.leftId(), session.rightId())) {
            Player player = Bukkit.getPlayer(id);
            if (player != null
                    && player.getOpenInventory().getTopInventory().getHolder()
                            instanceof TradeGui.Holder holder
                    && holder.sessionId.equals(session.id())) {
                player.closeInventory();
            }
        }
    }

    private void messageBoth(TradeSession session, String message) {
        Player left = Bukkit.getPlayer(session.leftId());
        Player right = Bukkit.getPlayer(session.rightId());
        if (left != null) {
            left.sendMessage(message);
        }
        if (right != null) {
            right.sendMessage(message);
        }
    }

    private void reopenLater(Player player, TradeSession session) {
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (player.isOnline()
                                    && !player.isDead()
                                    && gui != null
                                    && byId.containsKey(session.id())) {
                                gui.open(player, session);
                            }
                        });
    }

    private boolean debounced(UUID playerId) {
        long now = System.currentTimeMillis();
        Long prev = lastClickMs.put(playerId, now);
        return prev == null || now - prev >= debounceMs;
    }

    private boolean isOnCooldown(UUID initiator, UUID target) {
        Long until = inviteCooldownUntil.get(initiator + "|" + target);
        return until != null && until > System.currentTimeMillis();
    }

    private void setCooldown(UUID initiator, UUID target, long ms) {
        inviteCooldownUntil.put(initiator + "|" + target, System.currentTimeMillis() + ms);
    }

    private void expireInvites() {
        long now = System.currentTimeMillis();
        invitesByTarget
                .values()
                .removeIf(
                        map -> {
                            map.values().removeIf(inv -> inv.expiresAtMs() < now);
                            return map.isEmpty();
                        });
        inviteCooldownUntil.entrySet().removeIf(e -> e.getValue() < now);
    }

    private final class SettlementPort implements TradeSettlementEngine.Port {
        @Override
        public void save(TradeSession session) {
            persistence.save(session);
        }

        @Override
        public void onCaptured(TradeSession session, TradeLogic.SettlePlan plan) {
            session.markCapturedMoveOffers();
            persistence.save(session);
            String taxLine =
                    TradeLogic.settlementTaxLine(
                            plan.leftTax(), plan.rightTax(), economy.scale());
            messageBoth(session, "取引成立。 " + taxLine);
            closeGuis(session);
            migrateCapturedToPending(session);
        }

        @Override
        public void onAbortedToOffering(TradeSession session, String reason) {
            messageBoth(session, "取引失敗: " + reason + "（アイテムは提示したまま）");
            refresh(session);
        }

        @Override
        public void onBootCancelled(TradeSession session, String reason) {
            returnOffersToOwners(session, reason);
            unregister(session);
            persistence.remove(session.id());
        }

        @Override
        public void onPartialCaptured(TradeSession session, String reason) {
            messageBoth(session, "精算の一部が完了しました。残りの確定を自動再試行します（" + reason + "）");
            refresh(session);
        }

        @Override
        public void onRetryNeeded(TradeSession session, String reason) {
            refresh(session);
        }
    }
}
