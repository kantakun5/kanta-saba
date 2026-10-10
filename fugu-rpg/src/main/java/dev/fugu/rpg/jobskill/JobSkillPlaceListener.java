package dev.fugu.rpg.jobskill;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;

/** Builder 速築: extra blocks in look direction, consuming inventory. */
public final class JobSkillPlaceListener implements Listener {
    static final int EXTRA = 2;

    private final JobSkillModes modes;
    private final EncounterGate encounter;
    private final Set<UUID> placing = new HashSet<>();

    public JobSkillPlaceListener(JobSkillModes modes, EncounterGate encounter) {
        this.modes = modes;
        this.encounter = encounter;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        if (placing.contains(player.getUniqueId())) {
            return;
        }
        if (encounter.isInEncounter(player.getUniqueId())) {
            return;
        }
        if (!modes.isActive(player.getUniqueId(), JobSkillType.BUILDER)) {
            return;
        }
        if (player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        Block origin = event.getBlockPlaced();
        Material type = origin.getType();
        if (type.isAir() || !type.isBlock()) {
            return;
        }
        Vector dir = player.getLocation().getDirection();
        if (dir.lengthSquared() < 1.0e-6) {
            return;
        }
        dir.normalize();
        placing.add(player.getUniqueId());
        try {
            Block against = origin;
            for (int i = 1; i <= EXTRA; i++) {
                Block next =
                        origin.getLocation()
                                .add(0.5, 0.5, 0.5)
                                .add(dir.clone().multiply(i))
                                .getBlock();
                if (!next.getType().isAir()) {
                    break;
                }
                if (!consumeOne(player, type, event.getHand())) {
                    break;
                }
                BlockState replaced = next.getState();
                next.setType(type, true);
                BlockPlaceEvent extra =
                        new BlockPlaceEvent(
                                next, replaced, against, event.getItemInHand(), player, true, event.getHand());
                player.getServer().getPluginManager().callEvent(extra);
                if (extra.isCancelled()) {
                    next.setType(replaced.getType(), false);
                    giveBack(player, type);
                    break;
                }
                against = next;
            }
        } finally {
            placing.remove(player.getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        placing.remove(event.getPlayer().getUniqueId());
    }

    private static boolean consumeOne(Player player, Material type, EquipmentSlot hand) {
        if (player.getGameMode() == GameMode.CREATIVE) {
            return true;
        }
        PlayerInventory inv = player.getInventory();
        ItemStack inHand = hand == EquipmentSlot.OFF_HAND ? inv.getItemInOffHand() : inv.getItemInMainHand();
        if (inHand.getType() == type && inHand.getAmount() > 0) {
            inHand.setAmount(inHand.getAmount() - 1);
            return true;
        }
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack != null && stack.getType() == type && stack.getAmount() > 0) {
                stack.setAmount(stack.getAmount() - 1);
                return true;
            }
        }
        return false;
    }

    private static void giveBack(Player player, Material type) {
        if (player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        player.getInventory().addItem(new ItemStack(type, 1));
    }
}
