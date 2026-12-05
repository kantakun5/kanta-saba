package dev.fugu.raid;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/** Handles right-click opening of extracted Sealed Skill Tomes in the overworld. */
public final class RaidTomeListener implements Listener {
    private final RaidWorldService worldService;
    private final RaidCombatSoftDep combatSoftDep;
    private final AtomicLong openSeq = new AtomicLong(0L);

    public RaidTomeListener(RaidWorldService worldService, RaidCombatSoftDep combatSoftDep) {
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.combatSoftDep = Objects.requireNonNull(combatSoftDep, "combatSoftDep");
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.useItemInHand() == Event.Result.DENY) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        EquipmentSlot hand = event.getHand();
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) {
            return;
        }
        ItemStack item = event.getItem();
        if (!RaidSealedTomeItems.isSealedTome(item)) {
            return;
        }
        event.setUseInteractedBlock(Event.Result.DENY);
        event.setUseItemInHand(Event.Result.DENY);
        event.setCancelled(true);

        Player player = event.getPlayer();
        PlayerInventory inv = player.getInventory();
        if (hand == EquipmentSlot.OFF_HAND
                && inv != null
                && RaidSealedTomeItems.isSealedTome(inv.getItemInMainHand())) {
            return;
        }
        ItemStack liveSlot = liveHandItem(inv, hand, item);
        if (!RaidSealedTomeItems.isSealedTome(liveSlot) || liveSlot.getAmount() < 1) {
            return;
        }
        if (RaidLootTag.isRaidLoot(liveSlot) || worldService.isInRaid(player)) {
            player.sendMessage("§e脱出成功後に開封できます！");
            return;
        }
        int tier = RaidSealedTomeItems.sealedTier(liveSlot);
        boolean fromBoss = RaidSealedTomeItems.isFromBoss(liveSlot);
        String idempotencyKey =
                "raid:tome:"
                        + player.getUniqueId()
                        + ":"
                        + openSeq.incrementAndGet()
                        + "-"
                        + UUID.randomUUID();

        RaidCombatSoftDep.TomeOpenOutcome outcome =
                combatSoftDep.openSealedSkillTome(player, tier, fromBoss, idempotencyKey);
        if (!outcome.ok()) {
            String msg =
                    outcome.message() != null && !outcome.message().isBlank()
                            ? outcome.message()
                            : "スキル封印書の開封に失敗しました（アイテムは消費されませんでした）。";
            player.sendMessage("§c" + msg);
            return;
        }

        if (!consumeOneTome(player, hand, tier, fromBoss)) {
            return;
        }
        Location loc = player.getLocation();
        if (loc != null && loc.getWorld() != null && Bukkit.getServer() != null) {
            try {
                loc.getWorld().spawnParticle(Particle.ENCHANT, loc.clone().add(0, 1.2, 0), 24, 0.5, 0.5, 0.5, 0.2);
                loc.getWorld().playSound(loc, Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.3f);
            } catch (Throwable ignored) {
                // Test safety
            }
        }
        String ult = outcome.ultimate() ? " §d[奥義]" : "";
        String placement =
                outcome.placement() != null && !outcome.placement().isBlank()
                        ? " §7[" + outcome.placement() + "]"
                        : "";
        player.sendMessage(
                "§a[スキル封印書 開封] §f"
                        + outcome.skillName()
                        + " §7("
                        + outcome.rarityDisplay()
                        + " / Lv."
                        + outcome.level()
                        + ")"
                        + ult
                        + placement);
    }

    private static ItemStack liveHandItem(PlayerInventory inv, EquipmentSlot hand, ItemStack eventItem) {
        if (inv == null) {
            return eventItem;
        }
        return hand == EquipmentSlot.OFF_HAND ? inv.getItemInOffHand() : inv.getItemInMainHand();
    }

    private static boolean consumeOneTome(
            Player player, EquipmentSlot hand, int expectedTier, boolean expectedFromBoss) {
        PlayerInventory inv = player.getInventory();
        if (inv == null) {
            return false;
        }
        ItemStack target =
                hand == EquipmentSlot.OFF_HAND ? inv.getItemInOffHand() : inv.getItemInMainHand();
        if (!RaidSealedTomeItems.isSealedTome(target)
                || target.getAmount() < 1
                || RaidSealedTomeItems.sealedTier(target) != expectedTier
                || RaidSealedTomeItems.isFromBoss(target) != expectedFromBoss) {
            return false;
        }
        int amount = target.getAmount();
        if (amount <= 1) {
            if (hand == EquipmentSlot.OFF_HAND) {
                inv.setItemInOffHand(null);
            } else {
                inv.setItemInMainHand(null);
            }
        } else {
            target.setAmount(amount - 1);
            if (hand == EquipmentSlot.OFF_HAND) {
                inv.setItemInOffHand(target);
            } else {
                inv.setItemInMainHand(target);
            }
        }
        return true;
    }
}
