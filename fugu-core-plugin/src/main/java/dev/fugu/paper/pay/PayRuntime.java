package dev.fugu.paper.pay;

import dev.fugu.core.pay.PayIntent;
import dev.fugu.core.pay.PayNotification;
import dev.fugu.core.pay.PayNotificationStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Paper glue for B-136: async command work, the 3-second confirmation window, the final-confirm
 * GUI, chat replies on the main thread, and notification delivery.
 *
 * <p>No database or currency call runs on the main thread. Every reply and GUI touch is scheduled
 * with {@code Bukkit.getScheduler().runTask}. The 3-second timer only opens the confirmation screen;
 * it never transfers money.
 */
public final class PayRuntime implements Listener {
    /** Lines ready to send plus the underlying result (used by the GUI). */
    public record Reply(List<String> lines, PayResult result) {}

    private static final long CONFIRMATION_DELAY_TICKS = 60L;

    private final JavaPlugin plugin;
    private final PayService service;
    private final PayNotificationStore notifications;
    private final PayConfirmGui gui = new PayConfirmGui();
    private final PayConfirmationArmer armer = new PayConfirmationArmer();
    private final Executor executor;
    private final Logger logger;

    public PayRuntime(
            JavaPlugin plugin,
            PayService service,
            PayNotificationStore notifications,
            Executor executor,
            Logger logger) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.service = Objects.requireNonNull(service, "service");
        this.notifications = Objects.requireNonNull(notifications, "notifications");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.logger = logger == null ? plugin.getLogger() : logger;
    }

    public PayService service() {
        return service;
    }

    // --------------------------------------------------------------- commands

    public CompletableFuture<Reply> start(Player player, String target, String amountRaw) {
        UUID sender = player.getUniqueId();
        return CompletableFuture.supplyAsync(
                        () -> {
                            PayResult result = service.start(sender, target, amountRaw);
                            List<String> lines = new ArrayList<>();
                            lines.add(
                                    PayText.message(
                                            result,
                                            service.currencyScale(),
                                            service::displayName));
                            if ((result.code() == PayResultCode.CREATED
                                            || result.code() == PayResultCode.REUSED)
                                    && result.intent() != null) {
                                scheduleConfirmation(sender, result.intent().intentId());
                            }
                            return new Reply(lines, result);
                        },
                        executor);
    }

    public CompletableFuture<Reply> confirm(Player player, UUID intentId) {
        UUID sender = player.getUniqueId();
        return CompletableFuture.supplyAsync(
                        () -> service.confirm(sender, intentId), executor)
                .thenCompose(future -> future)
                .thenApply(
                        result -> {
                            armer.release(intentId);
                            return new Reply(
                                    List.of(
                                            PayText.message(
                                                    result,
                                                    service.currencyScale(),
                                                    service::displayName)),
                                    result);
                        });
    }

    public CompletableFuture<Reply> cancel(Player player, UUID intentId) {
        UUID sender = player.getUniqueId();
        return CompletableFuture.supplyAsync(
                () -> {
                    if (intentId == null) {
                        List<PayIntent> inFlight = service.inFlight(sender);
                        int count = service.cancelAll(sender);
                        for (PayIntent intent : inFlight) {
                            armer.release(intent.intentId());
                        }
                        String line =
                                count > 0
                                        ? "送金を中止しました（" + count + "件）。"
                                        : "中止する送金はありません。";
                        return new Reply(List.of(line), null);
                    }
                    armer.release(intentId);
                    PayResult result = service.cancel(sender, intentId);
                    return new Reply(
                            List.of(
                                    PayText.message(
                                            result,
                                            service.currencyScale(),
                                            service::displayName)),
                            result);
                },
                executor);
    }

    public CompletableFuture<Reply> status(Player player, UUID intentId) {
        UUID sender = player.getUniqueId();
        return CompletableFuture.supplyAsync(
                () -> {
                    if (intentId != null) {
                        PayResult result = service.status(sender, intentId);
                        return new Reply(
                                List.of(
                                        PayText.message(
                                                result,
                                                service.currencyScale(),
                                                service::displayName)),
                                result);
                    }
                    List<PayIntent> inFlight = service.inFlight(sender);
                    List<String> lines = new ArrayList<>();
                    if (inFlight.isEmpty()) {
                        lines.add("進行中の送金はありません。");
                        return new Reply(lines, null);
                    }
                    lines.add("進行中の送金 (" + inFlight.size() + "件):");
                    for (PayIntent intent : inFlight) {
                        lines.add(
                                PayText.historyLine(
                                        intent,
                                        sender,
                                        service.currencyScale(),
                                        service::displayName));
                    }
                    return new Reply(lines, null);
                },
                executor);
    }

    public CompletableFuture<Reply> history(Player player, int page) {
        UUID viewer = player.getUniqueId();
        return CompletableFuture.supplyAsync(
                () -> {
                    List<PayIntent> rows = service.history(viewer, page, 10);
                    List<String> lines = new ArrayList<>();
                    if (rows.isEmpty()) {
                        lines.add("送金の履歴はありません（" + page + "ページ）。");
                        return new Reply(lines, null);
                    }
                    lines.add("送金の履歴 (" + page + "ページ, " + rows.size() + "件):");
                    for (PayIntent intent : rows) {
                        lines.add(
                                PayText.historyLine(
                                        intent, viewer, service.currencyScale(), service::displayName));
                    }
                    return new Reply(lines, null);
                },
                executor);
    }

    // ------------------------------------------------------------ lifecycle

    public void onJoin(Player player) {
        UUID id = player.getUniqueId();
        CompletableFuture.runAsync(() -> service.expireForSender(id), executor)
                .thenCompose(ignored -> service.recoverForSender(id))
                .whenComplete(
                        (settled, error) -> {
                            if (error != null) {
                                logger.log(Level.FINE, "pay join recovery failed for " + id, error);
                            }
                            deliverPending(player, "LOGIN");
                        });
    }

    public void onQuit(Player player) {
        UUID id = player.getUniqueId();
        CompletableFuture.runAsync(
                () -> {
                    for (PayIntent intent : service.inFlight(id)) {
                        armer.release(intent.intentId());
                    }
                    int expired = service.expireForSender(id);
                    if (expired > 0) {
                        logger.info("pay expired " + expired + " waiting intent(s) on quit");
                    }
                },
                executor);
    }

    /** Called after a receipt row is inserted, so an online recipient sees it once, right away. */
    public void poke(UUID recipient) {
        Runnable task =
                () -> {
                    Player online = Bukkit.getPlayer(recipient);
                    if (online != null) {
                        deliverPending(online, "CHAT");
                    }
                };
        runOnMain(task);
    }

    public void recoverOnStartup() {
        service.recoverOnStartup()
                .whenComplete(
                        (settled, error) -> {
                            if (error != null) {
                                logger.log(Level.WARNING, "pay startup recovery failed", error);
                            }
                        });
    }

    public void deliverPending(Player player, String channel) {
        deliverBatch(player.getUniqueId(), channel);
    }

    /**
     * Claims one batch and, when it was full, schedules the next batch on the next tick. The loop
     * continues until the player has no undelivered rows, so a backlog never waits for next login.
     */
    private void deliverBatch(UUID recipient, String channel) {
        CompletableFuture.supplyAsync(
                        () -> {
                            List<PayNotification> claimed =
                                    notifications.claimPending(
                                            recipient,
                                            channel,
                                            System.currentTimeMillis(),
                                            PayDeliveryLoop.BATCH_SIZE);
                            List<String> lines = new ArrayList<>(claimed.size());
                            for (PayNotification notification : claimed) {
                                lines.add(
                                        PayText.notification(
                                                notification,
                                                service.currencyScale(),
                                                service::displayName));
                            }
                            return new DeliveryBatch(lines, claimed.size());
                        },
                        executor)
                .thenAccept(
                        batch -> {
                            if (batch == null || batch.lines().isEmpty()) {
                                return;
                            }
                            sendLines(recipient, batch.lines());
                            if (PayDeliveryLoop.more(
                                    batch.claimed(), PayDeliveryLoop.BATCH_SIZE)) {
                                runOnMain(
                                        () ->
                                                Bukkit.getScheduler()
                                                        .runTask(
                                                                plugin,
                                                                () -> {
                                                                    Player online =
                                                                            Bukkit.getPlayer(
                                                                                    recipient);
                                                                    if (online != null) {
                                                                        deliverBatch(
                                                                                recipient,
                                                                                channel);
                                                                    }
                                                                }));
                            }
                        });
    }

    private record DeliveryBatch(List<String> lines, int claimed) {}

    // ------------------------------------------------------------------- GUI

    private void scheduleConfirmation(UUID sender, UUID intentId) {
        if (!armer.arm(intentId)) {
            return;
        }
        Runnable arm =
                () ->
                        Bukkit.getScheduler()
                                .runTaskLater(
                                        plugin,
                                        () -> attemptConfirmation(sender, intentId, 0),
                                        CONFIRMATION_DELAY_TICKS);
        runOnMain(arm);
    }

    private record ConfirmationView(PayResult result, String targetName) {}

    private void attemptConfirmation(UUID sender, UUID intentId, int attempt) {
        Player player = Bukkit.getPlayer(sender);
        if (player == null) {
            // Logged out: the quit hook expires the intent, so nothing can be confirmed later.
            armer.release(intentId);
            return;
        }
        CompletableFuture.supplyAsync(
                        () -> {
                            PayResult result =
                                    service.advance(
                                            sender, intentId, System.currentTimeMillis());
                            String targetName =
                                    result.intent() == null
                                            ? null
                                            : service.displayName(result.intent().to());
                            return new ConfirmationView(result, targetName);
                        },
                        executor)
                .whenComplete(
                        (view, error) ->
                                runOnMain(
                                        () -> {
                                            Player online = Bukkit.getPlayer(sender);
                                            if (online == null) {
                                                armer.release(intentId);
                                                return;
                                            }
                                            if (error != null || view == null) {
                                                armer.release(intentId);
                                                online.sendMessage(
                                                        "確認画面を開けませんでした。/pay cancel で中止できます。");
                                                logger.log(
                                                        Level.WARNING,
                                                        "pay confirmation timer failed intent="
                                                                + intentId,
                                                        error);
                                                return;
                                            }
                                            PayResult result = view.result();
                                            if (result.code() == PayResultCode.AWAITING_CONFIRM
                                                    && result.intent() != null) {
                                                armer.release(intentId);
                                                gui.open(
                                                        online,
                                                        result.intent(),
                                                        view.targetName(),
                                                        service.currencyScale());
                                                online.sendMessage(
                                                        PayText.message(
                                                                result,
                                                                service.currencyScale(),
                                                                service::displayName));
                                            } else if (result.code()
                                                            == PayResultCode.REJECTED_TOO_EARLY
                                                    && attempt < 20) {
                                                Bukkit.getScheduler()
                                                        .runTaskLater(
                                                                plugin,
                                                                () ->
                                                                        attemptConfirmation(
                                                                                sender,
                                                                                intentId,
                                                                                attempt + 1),
                                                                1L);
                                            } else if (result.code()
                                                            == PayResultCode.REJECTED_UNAVAILABLE
                                                    || result.code() == PayResultCode.PENDING) {
                                                armer.release(intentId);
                                                online.sendMessage(
                                                        "確認画面を開けませんでした。/pay cancel で中止できます。");
                                            } else {
                                                armer.release(intentId);
                                                online.sendMessage(
                                                        PayText.message(
                                                                result,
                                                                service.currencyScale(),
                                                                service::displayName));
                                            }
                                        }));
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder()
                instanceof PayConfirmGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        Inventory top = event.getView().getTopInventory();
        if (event.getClickedInventory() == null || event.getClickedInventory() != top) {
            return;
        }
        if (!holder.senderId().equals(player.getUniqueId()) || holder.finished()) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot == PayConfirmGui.SLOT_CONFIRM) {
            holder.markFinished();
            confirm(player, holder.intentId())
                    .whenComplete(
                            (reply, error) ->
                                    runOnMain(
                                            () -> {
                                                if (error != null) {
                                                    player.sendMessage(
                                                            "送金の確認に失敗しました。もう一度 /pay status で確認してください。");
                                                    logger.log(
                                                            Level.WARNING,
                                                            "pay gui confirm failed",
                                                            error);
                                                    return;
                                                }
                                                sendLines(player, reply.lines());
                                                refreshIfOpen(player, top, holder, reply.result());
                                            }));
        } else if (slot == PayConfirmGui.SLOT_CANCEL) {
            holder.markFinished();
            cancel(player, holder.intentId())
                    .whenComplete(
                            (reply, error) ->
                                    runOnMain(
                                            () -> {
                                                if (error != null) {
                                                    logger.log(
                                                            Level.WARNING,
                                                            "pay gui cancel failed",
                                                            error);
                                                    return;
                                                }
                                                sendLines(player, reply.lines());
                                                player.closeInventory();
                                            }));
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof PayConfirmGui.Holder) {
            event.setCancelled(true);
        }
    }

    private void refreshIfOpen(
            Player player, Inventory top, PayConfirmGui.Holder holder, PayResult result) {
        if (player.getOpenInventory().getTopInventory() != top
                || top.getHolder() != holder
                || result == null) {
            return;
        }
        gui.showResult(top, result, service.currencyScale());
    }

    // ---------------------------------------------------------------- helpers

    private void sendLines(Player player, List<String> lines) {
        if (player == null) {
            return;
        }
        sendLines(player.getUniqueId(), lines);
    }

    private void sendLines(UUID recipient, List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        runOnMain(
                () -> {
                    Player online = Bukkit.getPlayer(recipient);
                    if (online == null) {
                        return;
                    }
                    for (String line : lines) {
                        if (line != null && !line.isBlank()) {
                            online.sendMessage(line);
                        }
                    }
                });
    }

    private void runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }
}
