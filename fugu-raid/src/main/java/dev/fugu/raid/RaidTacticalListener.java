package dev.fugu.raid;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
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
import org.bukkit.potion.PotionEffectType;

/** Handles in-raid right-click activation of tactical utilities ({@code medkit}, {@code extract_flare}). */
public final class RaidTacticalListener implements Listener {
    public static final long MEDKIT_COOLDOWN_NANOS = 5_000_000_000L;
    public static final double MEDKIT_HEAL_AMOUNT = 8.0;

    private final RaidWorldService worldService;
    private final RaidRunService runService;
    private final RaidGimmickService gimmickService;
    private final RaidDownedService downedService;
    private final LongSupplier nanoClock;
    private final Map<UUID, Long> medkitCooldownUntilNanos = new ConcurrentHashMap<>();

    public RaidTacticalListener(
            RaidWorldService worldService,
            RaidRunService runService,
            RaidGimmickService gimmickService,
            RaidDownedService downedService) {
        this(worldService, runService, gimmickService, downedService, System::nanoTime);
    }

    RaidTacticalListener(
            RaidWorldService worldService,
            RaidRunService runService,
            RaidGimmickService gimmickService,
            RaidDownedService downedService,
            LongSupplier nanoClock) {
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.runService = Objects.requireNonNull(runService, "runService");
        this.gimmickService = Objects.requireNonNull(gimmickService, "gimmickService");
        this.downedService = downedService;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    }

    public void clearCooldowns() {
        medkitCooldownUntilNanos.clear();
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
        String kind = RaidTacticalItems.tacticalKind(item);
        if (kind == null) {
            return;
        }
        event.setUseInteractedBlock(Event.Result.DENY);
        event.setUseItemInHand(Event.Result.DENY);
        event.setCancelled(true);

        Player player = event.getPlayer();
        PlayerInventory inv = player.getInventory();
        if (hand == EquipmentSlot.OFF_HAND
                && inv != null
                && RaidTacticalItems.isTacticalItem(inv.getItemInMainHand())) {
            return;
        }
        if (downedService != null && downedService.isDowned(player.getUniqueId())) {
            return;
        }
        ItemStack liveSlot = inv != null
                ? (hand == EquipmentSlot.OFF_HAND ? inv.getItemInOffHand() : inv.getItemInMainHand())
                : item;
        String liveKind = RaidTacticalItems.tacticalKind(liveSlot);
        if (liveKind == null || liveSlot.getAmount() < 1) {
            return;
        }
        String activeRunId = runService.activeRunId();
        if (!runService.isRunActive()
                || activeRunId == null
                || activeRunId.isBlank()
                || !worldService.isInRaid(player)
                || !RaidLootTag.isCurrentRunLoot(liveSlot, activeRunId)) {
            player.sendMessage("§c戦術アイテムは稼働中のレイド内でのみ使用できます。");
            return;
        }

        if (RaidTacticalItems.KIND_MEDKIT.equals(liveKind)) {
            useMedkit(player, hand);
        } else if (RaidTacticalItems.KIND_EXTRACT_FLARE.equals(liveKind)) {
            useExtractFlare(player, hand);
        }
    }

    private void useMedkit(Player player, EquipmentSlot hand) {
        long now = nanoClock.getAsLong();
        long cdUntil = medkitCooldownUntilNanos.getOrDefault(player.getUniqueId(), 0L);
        if (now < cdUntil) {
            long remSec = Math.max(1L, ((cdUntil - now) + 999_999_999L) / 1_000_000_000L);
            player.sendActionBar(Component.text("応急回復キット CD: " + remSec + "秒", NamedTextColor.YELLOW));
            return;
        }
        if (!consumeOneFromHand(player, hand, RaidTacticalItems.KIND_MEDKIT)) {
            return;
        }
        medkitCooldownUntilNanos.put(player.getUniqueId(), now + MEDKIT_COOLDOWN_NANOS);
        AttributeInstance maxHpAttr = player.getAttribute(Attribute.MAX_HEALTH);
        double maxHp =
                (maxHpAttr != null && Double.isFinite(maxHpAttr.getValue()) && maxHpAttr.getValue() >= 1.0)
                        ? maxHpAttr.getValue()
                        : 20.0;
        player.setHealth(Math.min(maxHp, Math.max(0.0, player.getHealth()) + MEDKIT_HEAL_AMOUNT));
        try {
            player.removePotionEffect(PotionEffectType.POISON);
            player.removePotionEffect(PotionEffectType.WITHER);
            player.removePotionEffect(PotionEffectType.SLOWNESS);
        } catch (Throwable ignored) {
            // Mock safety
        }
        Location loc = player.getLocation();
        if (loc != null && loc.getWorld() != null && Bukkit.getServer() != null) {
            try {
                loc.getWorld().spawnParticle(Particle.HEART, loc.clone().add(0, 1.2, 0), 8, 0.3, 0.3, 0.3, 0.02);
                loc.getWorld().playSound(loc, Sound.ITEM_HONEY_BOTTLE_DRINK, 0.8f, 1.2f);
            } catch (Throwable ignored) {}
        }
        player.sendActionBar(Component.text("応急処置完了！HP +8.0 / 状態異常解除", NamedTextColor.GREEN));
    }

    private void useExtractFlare(Player player, EquipmentSlot hand) {
        if (!gimmickService.hasLockedSecondaryExtract()) {
            player.sendMessage("§e全ての予備脱出は既に開放されています。");
            return;
        }
        if (!consumeOneFromHand(player, hand, RaidTacticalItems.KIND_EXTRACT_FLARE)) {
            return;
        }
        gimmickService.unlockAllSecondaryExtractsByFlare(player);
    }

    private static boolean consumeOneFromHand(
            Player player, EquipmentSlot hand, String expectedKind) {
        PlayerInventory inv = player.getInventory();
        if (inv == null) {
            return false;
        }
        ItemStack target =
                hand == EquipmentSlot.OFF_HAND ? inv.getItemInOffHand() : inv.getItemInMainHand();
        if (!expectedKind.equals(RaidTacticalItems.tacticalKind(target)) || target.getAmount() < 1) {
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
