package dev.fugu.gacha;

import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;

/**
 * Fishing ticket supply: base 1/50 gate; Luck of the Sea scales up to 10× (20%) at level 2048. On
 * hit, one ticket is rolled with D-030 chest rarity weights.
 */
public final class GachaFishingListener implements Listener {
    private final GachaPullService pullService;
    private final org.bukkit.plugin.java.JavaPlugin plugin;

    public GachaFishingListener(GachaPullService pullService) {
        this(null, pullService);
    }

    public GachaFishingListener(
            org.bukkit.plugin.java.JavaPlugin plugin, GachaPullService pullService) {
        this.plugin = plugin;
        this.pullService = pullService;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH) {
            return;
        }
        if (!(event.getCaught() instanceof Item caughtItem)) {
            return;
        }
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        boolean openWater = event.getHook() != null && event.getHook().isInOpenWater();
        if (plugin instanceof FuguGachaPlugin gacha) {
            // B-248: authoritative rod dedup fish-rod:<caughtEntityUuid> through the pity resolver.
            gacha.rollFishingCatchTickets(player, openWater, caughtItem.getUniqueId());
            return;
        }
        roll(pullService, player, openWater);
    }

    static void roll(GachaPullService pullService, Player player, boolean openWater) {
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        World.Environment env = player.getWorld().getEnvironment();
        boolean endLike = env == World.Environment.THE_END || env == World.Environment.NETHER;
        int luck = GachaFishingOdds.effectiveLuck(player, openWater);
        double gate = GachaFishingOdds.ticketChance(luck);
        if (ThreadLocalRandom.current().nextDouble() >= gate) {
            return;
        }
        GachaTicketItems.Rarity rarity = GachaFishingOdds.rollRarity(endLike);
        pullService.deliverTicket(player, rarity, 1);
        double absolute =
                GachaFishingOdds.rarityAbsoluteChance(luck, endLike, rarity);
        player.sendMessage(
                "§e釣りチケット§r "
                        + GachaJaNames.ticketRarity(rarity)
                        + "（"
                        + formatPct(absolute)
                        + "% / 宝釣り"
                        + luck
                        + (openWater ? "" : "・閉水域")
                        + "）");
    }

    private static String formatPct(double chance01) {
        double pct = chance01 * 100.0;
        return String.format(Locale.ROOT, pct < 0.1 ? "%.4f" : "%.2f", pct);
    }
}
