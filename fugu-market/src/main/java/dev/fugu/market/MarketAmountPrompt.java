package dev.fugu.market;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Asks for a coin count in chat, then opens the same confirm screen as the fixed buttons. */
public final class MarketAmountPrompt {
    private static final long TIMEOUT_MS = 30_000L;

    private final JavaPlugin plugin;
    private final MarketBroker broker;
    private final MarketGui gui;
    private final ConcurrentHashMap<UUID, Pending> waiting = new ConcurrentHashMap<>();
    private volatile String recentTake = "";

    public MarketAmountPrompt(JavaPlugin plugin, MarketBroker broker, MarketGui gui) {
        this.plugin = plugin;
        this.broker = broker;
        this.gui = gui;
    }

    public void begin(Player player, String instrumentId, MarketBook.Side side) {
        if (player == null || MarketCatalog.find(instrumentId) == null || broker.book().instrument(instrumentId) == null) {
            return;
        }
        long until = System.currentTimeMillis() + TIMEOUT_MS;
        UUID playerId = player.getUniqueId();
        waiting.put(playerId, new Pending(instrumentId, side, until));
        player.closeInventory();
        player.sendMessage(MarketTexts.amountPrompt());
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> expire(playerId, until), 20L * 30L);
    }

    public boolean waiting(UUID playerId) {
        Pending pending = waiting.get(playerId);
        return pending != null && pending.untilMs >= System.currentTimeMillis();
    }

    public void clear(UUID playerId) {
        waiting.remove(playerId);
    }

    /**
     * Called from both chat events. Cancels the line when this player is being asked. One typed
     * line is applied once.
     */
    public boolean consider(Player player, String text) {
        if (player == null || !waiting(player.getUniqueId())) {
            return false;
        }
        if (!markOnce(player.getUniqueId(), text)) {
            return true;
        }
        UUID playerId = player.getUniqueId();
        plugin.getServer().getScheduler().runTask(plugin, () -> handle(playerId, text));
        return true;
    }

    void handle(UUID playerId, String raw) {
        Pending pending = waiting.get(playerId);
        if (pending == null) {
            return;
        }
        waiting.remove(playerId);
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return;
        }
        if (pending.untilMs < System.currentTimeMillis()) {
            player.sendMessage(MarketTexts.amountTimeout());
            gui.openDetail(player, pending.instrumentId);
            return;
        }
        long capCoins = broker.rules().capOrderMinor() / MarketMath.MINOR_PER_COIN;
        MarketAmount.Parsed parsed = MarketAmount.parse(raw, capCoins);
        switch (parsed.kind()) {
            case CANCEL -> {
                player.sendMessage(MarketTexts.amountCancel());
                gui.openDetail(player, pending.instrumentId);
            }
            case BAD -> {
                player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.AMOUNT));
                gui.openDetail(player, pending.instrumentId);
            }
            case OVER_ORDER -> {
                player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.CAP_ORDER));
                gui.openDetail(player, pending.instrumentId);
            }
            case OK -> gui.openConfirm(player, pending.instrumentId, pending.side, parsed.coins());
        }
    }

    private void expire(UUID playerId, long until) {
        Pending pending = waiting.get(playerId);
        if (pending == null || pending.untilMs != until) {
            return;
        }
        waiting.remove(playerId);
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return;
        }
        player.sendMessage(MarketTexts.amountTimeout());
        gui.openDetail(player, pending.instrumentId);
    }

    private boolean markOnce(UUID playerId, String text) {
        String key = playerId + "|" + text + "|" + (System.currentTimeMillis() / 200L);
        if (key.equals(recentTake)) {
            return false;
        }
        recentTake = key;
        return true;
    }

    private record Pending(String instrumentId, MarketBook.Side side, long untilMs) {}
}
