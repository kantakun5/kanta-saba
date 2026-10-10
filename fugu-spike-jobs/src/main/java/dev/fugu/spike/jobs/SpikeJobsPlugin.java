package dev.fugu.spike.jobs;

import com.gamingmesh.jobs.api.JobsPaymentEvent;
import com.gamingmesh.jobs.container.CurrencyType;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.logging.Logger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * S5-1 smoke helper: records JobsPaymentEvent amounts. Does not zero MONEY (that is S5-3 Bridge).
 */
public final class SpikeJobsPlugin extends JavaPlugin implements Listener {
    private final Deque<String> recent = new ArrayDeque<>();
    private static final int LIMIT = 32;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("FuguSpikeJobs enabled — logging JobsPaymentEvent (observe only)");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPay(JobsPaymentEvent event) {
        String line =
                "JobsPayment player="
                        + (event.getPlayer() == null ? "?" : event.getPlayer().getName())
                        + " money="
                        + event.get(CurrencyType.MONEY)
                        + " exp="
                        + event.get(CurrencyType.EXP)
                        + " points="
                        + event.get(CurrencyType.POINTS)
                        + " cancelled="
                        + event.isCancelled();
        getLogger().info(line);
        recent.addLast(line);
        while (recent.size() > LIMIT) {
            recent.removeFirst();
        }
    }

    @Override
    public boolean onCommand(
            org.bukkit.command.CommandSender sender,
            org.bukkit.command.Command command,
            String label,
            String[] args) {
        if (!command.getName().equalsIgnoreCase("fuguspikejobs")) {
            return false;
        }
        if (recent.isEmpty()) {
            sender.sendMessage("no JobsPaymentEvent captured yet — join a job and do work");
            return true;
        }
        for (String line : recent) {
            sender.sendMessage(line);
        }
        return true;
    }

    Logger logger() {
        return getLogger();
    }
}
