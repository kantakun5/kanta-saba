package dev.fugu.market;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class MarketCommand implements CommandExecutor, TabCompleter {
    private final MarketBroker broker;
    private final MarketGui gui;
    private final MarketSettings settings;
    private final Runnable tick;
    private final Runnable fetchFx;

    public MarketCommand(
            MarketBroker broker, MarketGui gui, MarketSettings settings, Runnable tick, Runnable fetchFx) {
        this.broker = broker;
        this.gui = gui;
        this.settings = settings;
        this.tick = tick;
        this.fetchFx = fetchFx;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(MarketTexts.playersOnly());
                return true;
            }
            if (!player.hasPermission("fugu.market.use")) {
                player.sendMessage(MarketTexts.noPerm());
                return true;
            }
            gui.openList(player);
            return true;
        }
        String head = args[0].toLowerCase(Locale.ROOT);
        if ("help".equals(head)) {
            sender.sendMessage(MarketTexts.help1());
            sender.sendMessage(MarketTexts.help2());
            sender.sendMessage(MarketTexts.help3());
            sender.sendMessage(MarketTexts.help4());
            sender.sendMessage(MarketTexts.help5());
            sender.sendMessage(MarketTexts.help6());
            return true;
        }
        if ("fx-resume".equals(head)) {
            if (!sender.hasPermission("fugu.market.admin")) {
                sender.sendMessage(MarketTexts.noPerm());
                return true;
            }
            if (args.length > 2) {
                sender.sendMessage(MarketTexts.adminFxResumeUsage());
                return true;
            }
            return fxResume(sender, args.length == 2 ? args[1] : null);
        }
        if ("admin".equals(head)) {
            return admin(sender, args);
        }
        if (!"buy".equals(head) && !"sell".equals(head)) {
            sender.sendMessage(MarketTexts.usage());
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MarketTexts.playersOnly());
            return true;
        }
        if (!player.hasPermission("fugu.market.use")) {
            player.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (args.length != 3) {
            player.sendMessage(MarketTexts.usage());
            return true;
        }
        Long coins = parseCoins(args[2]);
        if (coins == null) {
            player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.AMOUNT));
            return true;
        }
        MarketBook.Side side = "buy".equals(head) ? MarketBook.Side.BUY : MarketBook.Side.SELL;
        broker.trade(player, args[1], side, coins, null);
        return true;
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.market.admin")) {
            sender.sendMessage(MarketTexts.noPerm());
            return true;
        }
        if (args.length == 2 && "tick".equalsIgnoreCase(args[1])) {
            tick.run();
            sender.sendMessage(MarketTexts.adminTick());
            return true;
        }
        if (args.length == 2 && "fetch".equalsIgnoreCase(args[1])) {
            fetchFx.run();
            sender.sendMessage(MarketTexts.adminFetch());
            return true;
        }
        if (args.length == 2 && "status".equalsIgnoreCase(args[1])) {
            sender.sendMessage(MarketTexts.adminStatus(broker.book().escrowMinor(), broker.book().issuedMinor()));
            if (sender instanceof Player player) {
                sender.sendMessage(MarketTexts.profitCapStatus(broker.profitCapMinor(player.getUniqueId(), System.currentTimeMillis())));
            }
            return true;
        }
        if (args.length >= 2 && args.length <= 3 && "fx-resume".equalsIgnoreCase(args[1])) {
            return fxResume(sender, args.length == 3 ? args[2] : null);
        }
        if (args.length == 3 && "resume".equalsIgnoreCase(args[1])) {
            MarketCatalog.Def def = MarketCatalog.find(args[2]);
            if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
                sender.sendMessage(MarketTexts.adminFictionOnly());
                return true;
            }
            if (!broker.book().clearBandHalt(def.id(), System.currentTimeMillis())) {
                sender.sendMessage(MarketTexts.notHalted());
                return true;
            }
            broker.save();
            sender.sendMessage(MarketTexts.adminResumed(def.name()));
            return true;
        }
        if (args.length == 3 && "band".equalsIgnoreCase(args[1])) {
            MarketCatalog.Def def = MarketCatalog.find(args[2]);
            if (def == null || def.kind() != MarketCatalog.Kind.FICTION) {
                sender.sendMessage(MarketTexts.adminFictionOnly());
                return true;
            }
            long now = System.currentTimeMillis();
            broker.book().move(def.id(), 100_000, now, MarketDay.dayKey(now), broker.rules());
            MarketBook.Inst inst = broker.book().instrument(def.id());
            if (inst == null || inst.bandHaltUntilMs <= now) {
                sender.sendMessage(MarketTexts.adminBandMiss());
                return true;
            }
            broker.save();
            sender.sendMessage(MarketTexts.adminBand(def.name()));
            return true;
        }
        if (args.length == 3 && "clear".equalsIgnoreCase(args[1])) {
            if (!settings.allowAdminPrice()) {
                sender.sendMessage(MarketTexts.adminOff());
                return true;
            }
            MarketCatalog.Def def = MarketCatalog.find(args[2]);
            if (def == null || def.kind() == MarketCatalog.Kind.FICTION) {
                sender.sendMessage(MarketTexts.adminFxOnly());
                return true;
            }
            if (!broker.book().clearAdmin(def.id(), System.currentTimeMillis(), broker.rules())) {
                sender.sendMessage(MarketTexts.adminFxOnly());
                return true;
            }
            broker.save();
            sender.sendMessage(MarketTexts.adminClear(def.name()));
            return true;
        }
        if (args.length == 4 && "fx".equalsIgnoreCase(args[1])) {
            if (!settings.allowAdminPrice()) {
                sender.sendMessage(MarketTexts.adminOff());
                return true;
            }
            MarketCatalog.Def def = MarketCatalog.find(args[2]);
            if (def == null || def.kind() == MarketCatalog.Kind.FICTION) {
                sender.sendMessage(MarketTexts.adminFxOnly());
                return true;
            }
            String token = args[3];
            try {
                MarketMath.scaleRate(token);
            } catch (RuntimeException ex) {
                sender.sendMessage(MarketTexts.adminUsage());
                return true;
            }
            if (!broker.book().adminFx(def.id(), token, System.currentTimeMillis(), broker.rules())) {
                sender.sendMessage(MarketTexts.adminFxOnly());
                return true;
            }
            broker.save();
            sender.sendMessage(MarketTexts.adminSet(def.name(), token));
            return true;
        }
        sender.sendMessage(MarketTexts.adminUsage());
        sender.sendMessage(MarketTexts.adminResumeUsage());
        sender.sendMessage(MarketTexts.adminFxResumeUsage());
        sender.sendMessage(MarketTexts.adminBandUsage());
        return true;
    }

    private boolean fxResume(CommandSender sender, String rawTarget) {
        long now = System.currentTimeMillis();
        if (rawTarget != null) {
            MarketCatalog.Def def = MarketCatalog.find(rawTarget);
            if (def == null || def.kind() == MarketCatalog.Kind.FICTION) {
                sender.sendMessage(MarketTexts.adminFxOnly());
                return true;
            }
            if (!broker.book().clearFxHalt(def.id(), now, broker.rules())) {
                sender.sendMessage(MarketTexts.notHalted());
                return true;
            }
            broker.save();
            sender.sendMessage(MarketTexts.adminResumed(def.name()));
            return true;
        }
        boolean any = false;
        for (MarketCatalog.Def def : MarketCatalog.ALL) {
            if (def.kind() != MarketCatalog.Kind.FICTION
                    && broker.book().clearFxHalt(def.id(), now, broker.rules())) {
                any = true;
                sender.sendMessage(MarketTexts.adminResumed(def.name()));
            }
        }
        if (!any) {
            sender.sendMessage(MarketTexts.notHalted());
        } else {
            broker.save();
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return complete(sender.hasPermission("fugu.market.admin"), args);
    }

    static List<String> complete(boolean admin, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            add(out, args[0], "help", "buy", "sell");
            if (admin) {
                add(out, args[0], "admin", "fx-resume");
            }
            return out;
        }
        if (args.length == 2 && "fx-resume".equalsIgnoreCase(args[0]) && admin) {
            add(out, args[1], "USDJPY", "EURJPY");
            return out;
        }
        if (args.length == 2 && ("buy".equalsIgnoreCase(args[0]) || "sell".equalsIgnoreCase(args[0]))) {
            for (MarketCatalog.Def def : MarketCatalog.ALL) {
                add(out, args[1], def.id());
            }
            return out;
        }
        if (args.length == 2 && "admin".equalsIgnoreCase(args[0]) && admin) {
            add(out, args[1], "fx", "clear", "tick", "status", "fetch", "resume", "fx-resume", "band");
            return out;
        }
        if (args.length == 3
                && "admin".equalsIgnoreCase(args[0])
                && admin
                && ("fx".equalsIgnoreCase(args[1])
                        || "clear".equalsIgnoreCase(args[1])
                        || "fx-resume".equalsIgnoreCase(args[1]))) {
            add(out, args[2], "USDJPY", "EURJPY");
        }
        if (args.length == 3
                && "admin".equalsIgnoreCase(args[0])
                && ("resume".equalsIgnoreCase(args[1]) || "band".equalsIgnoreCase(args[1]))
                && admin) {
            for (MarketCatalog.Def def : MarketCatalog.ALL) {
                if (def.kind() == MarketCatalog.Kind.FICTION) {
                    add(out, args[2], def.id());
                }
            }
        }
        return out;
    }

    private static Long parseCoins(String raw) {
        if (raw == null || !raw.matches("[1-9][0-9]*")) {
            return null;
        }
        try {
            long coins = Long.parseLong(raw);
            return coins > 0 ? coins : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static void add(List<String> out, String typed, String... options) {
        String prefix = typed == null ? "" : typed.toLowerCase(Locale.ROOT);
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                out.add(option);
            }
        }
    }
}
