package dev.fugu.cooking.buff;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.CookingItems.StoredDishMeta;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * Handles eating custom standard/AI dishes, restoring full hunger on ★3 or big-catch dishes,
 * applying 1-slot buffs via {@link CookingBuffManager}, mitigating hunger drain when Satiety is active,
 * and cleaning up buff state on milk/death/quit.
 */
public final class DishConsumeListener implements Listener {
    private final Plugin plugin;
    private final CookingBuffManager buffManager;

    public DishConsumeListener(Plugin plugin, CookingBuffManager buffManager) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.buffManager = Objects.requireNonNull(buffManager, "buffManager");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        Player player = event.getPlayer();
        ItemStack item = event.getItem();
        if (item.getType() == Material.MILK_BUCKET) {
            buffManager.onMilkConsume(player);
            // B-251: 牛乳は料理バフと同様に対ボス効果（DISH系のみ）も解除する。POTION等は保持する。
            BossDishPrepApplier.clearDishFamily(player.getUniqueId());
            return;
        }
        Optional<StoredDishMeta> dishOpt = CookingItems.readDishMeta(item);
        if (dishOpt.isEmpty()) {
            return;
        }
        StoredDishMeta meta = dishOpt.get();
        CookingBuffManager.ApplyResult result = buffManager.applyDishBuff(player, meta);

        boolean fullRestore = !meta.bizarre()
                && (meta.stars() >= 3 || "LEGENDARY".equals(meta.fishHabitat()) || FishBonusLogic.isBigCatchCredit(meta.fishCredit()));
        if (fullRestore && plugin.isEnabled()) {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (plugin.isEnabled() && player.isOnline() && !player.isDead()) {
                    player.setFoodLevel(20);
                    player.setSaturation(20.0f);
                }
            });
        }

        playTasteEffects(player, meta);
        sendConsumeFeedback(player, meta, result);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFoodLevelChange(FoodLevelChangeEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (event.getFoodLevel() < player.getFoodLevel() && buffManager.onFoodDrain(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        buffManager.restorePlayer(event.getPlayer());
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        buffManager.onPlayerQuit(event.getPlayer());
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        buffManager.clearPlayer(event.getEntity());
    }

    private static void playTasteEffects(Player player, StoredDishMeta meta) {
        Location fxLoc = player.getLocation().add(0.0, 1.35, 0.0);
        if (meta.bizarre()) {
            player.getWorld().playSound(fxLoc, Sound.ENTITY_SLIME_SQUISH, 0.8f, 0.75f);
            player.getWorld().spawnParticle(Particle.SMOKE, fxLoc, 10, 0.3, 0.25, 0.3, 0.02);
            return;
        }
        player.getWorld().playSound(fxLoc, Sound.ENTITY_PLAYER_BURP, 0.7f, 1.15f);
        if (meta.stars() >= 3) {
            player.getWorld().playSound(fxLoc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.3f);
            player.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 12, 0.35, 0.3, 0.35, 0.0);
            player.getWorld().spawnParticle(Particle.HEART, fxLoc, 4, 0.3, 0.2, 0.3, 0.0);
        } else {
            player.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 6, 0.25, 0.2, 0.25, 0.0);
        }
    }

    private void sendConsumeFeedback(
            Player player, StoredDishMeta meta, CookingBuffManager.ApplyResult result) {
        if (meta.bizarre()) {
            ActionBarOutbox.show("FuguCooking", player, Component.text(
                    "珍味「" + meta.displayName() + "」を味わった…", NamedTextColor.DARK_PURPLE));
            if (!meta.aiComment().isEmpty()) {
                player.sendMessage(Component.text("[AI食レポ] " + meta.aiComment(), NamedTextColor.GRAY));
            }
            return;
        }

        List<String> parts = new ArrayList<>();
        for (BuffSpec spec : result.applied()) {
            parts.add(CookingItems.formatBuffLine(spec));
        }
        if (result.satietyEnabled()) {
            parts.add("腹持ち");
        }
        String summary = parts.isEmpty() ? "満腹回復" : String.join(" / ", parts);
        String prefix = meta.displayName() + " " + "★".repeat(meta.stars()) + " → ";
        ActionBarOutbox.show("FuguCooking", player, Component.text(prefix + summary, NamedTextColor.GOLD));

        // B-251: ボス料理の対ボス効果（適用自体は CookingBuffManager 側）をプレイヤーへ明示する。
        // ゲートOFF時は適用されないため、表示もしない（P2-2）。
        String bossPrep = buffManager.bossDishesEnabled()
                ? BossDishPrepApplier.formatBossPrep(
                        BossDishPrepApplier.bossPrepForDishId(meta.dishId()))
                : "";
        if (!bossPrep.isEmpty()) {
            player.sendMessage(Component.text("対ボス効果 (10分): " + bossPrep, NamedTextColor.AQUA));
        }

        if (!result.protectedEffects().isEmpty()) {
            List<String> protectedJp = new ArrayList<>();
            for (String eff : result.protectedEffects()) {
                protectedJp.add(CookingItems.effectDisplayName(eff));
            }
            player.sendMessage(Component.text(
                    "上位効果保護: " + String.join("・", protectedJp) + " は既存の強い効果を維持しました",
                    NamedTextColor.AQUA));
        }
        if (meta.isAiDish() && !meta.aiComment().isEmpty()) {
            player.sendMessage(Component.text("[AI食レポ] " + meta.aiComment(), NamedTextColor.GRAY));
        }
    }
}
