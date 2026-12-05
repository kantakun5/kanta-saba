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
        ItemStack inHand = event.getItemInHand();
        if (!canFastPlace(inHand, type)) {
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
                ItemStack consumed = consumeOne(player, inHand, event.getHand());
                if (consumed == null) {
                    break;
                }
                BlockState replaced = next.getState();
                next.setType(type, true);
                BlockPlaceEvent extra =
                        new BlockPlaceEvent(
                                next,
                                replaced,
                                against,
                                consumed.clone(),
                                player,
                                true,
                                event.getHand());
                player.getServer().getPluginManager().callEvent(extra);
                if (extra.isCancelled()) {
                    next.setType(replaced.getType(), false);
                    giveBack(player, consumed);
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

    static boolean canFastPlace(ItemStack inHand, Material placedType) {
        if (inHand == null || inHand.getType().isAir() || !inHand.getType().isBlock()) {
            return false;
        }
        return canFastPlaceAttributes(inHand.getType(), placedType, inHand.hasItemMeta());
    }

    /** Pure eligibility check for fast-place (ECO-C07): rejects items with any ItemMeta. */
    static boolean canFastPlaceAttributes(
            Material handType, Material placedType, boolean hasItemMeta) {
        if (handType == null || placedType == null || hasItemMeta) {
            return false;
        }
        String name = handType.name();
        if ("AIR".equals(name) || "CAVE_AIR".equals(name) || "VOID_AIR".equals(name)) {
            return false;
        }
        return handType == placedType;
    }

    static boolean isConsumableMatch(ItemStack candidate, ItemStack template) {
        if (candidate == null || template == null) {
            return false;
        }
        if (candidate.getType().isAir() || template.getType().isAir()) {
            return false;
        }
        if (candidate.getAmount() <= 0) {
            return false;
        }
        if (candidate.hasItemMeta() || template.hasItemMeta()) {
            return false;
        }
        return candidate.isSimilar(template);
    }

    static boolean canConsumeAttributes(
            Material candidateType,
            Material templateType,
            int amount,
            boolean candidateHasMeta,
            boolean templateHasMeta) {
        if (candidateType == null || templateType == null || amount <= 0) {
            return false;
        }
        if (candidateHasMeta || templateHasMeta) {
            return false;
        }
        String name = candidateType.name();
        if ("AIR".equals(name) || "CAVE_AIR".equals(name) || "VOID_AIR".equals(name)) {
            return false;
        }
        return candidateType == templateType;
    }

    private static ItemStack consumeOne(Player player, ItemStack template, EquipmentSlot hand) {
        if (player.getGameMode() == GameMode.CREATIVE) {
            ItemStack one = template.clone();
            one.setAmount(1);
            return one;
        }
        PlayerInventory inv = player.getInventory();
        ItemStack inHand =
                hand == EquipmentSlot.OFF_HAND ? inv.getItemInOffHand() : inv.getItemInMainHand();
        if (isConsumableMatch(inHand, template)) {
            ItemStack consumed = inHand.clone();
            consumed.setAmount(1);
            inHand.setAmount(inHand.getAmount() - 1);
            return consumed;
        }
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (isConsumableMatch(stack, template)) {
                ItemStack consumed = stack.clone();
                consumed.setAmount(1);
                stack.setAmount(stack.getAmount() - 1);
                return consumed;
            }
        }
        return null;
    }

    private static void giveBack(Player player, ItemStack consumed) {
        if (player.getGameMode() == GameMode.CREATIVE || consumed == null) {
            return;
        }
        ItemStack back = consumed.clone();
        back.setAmount(1);
        player.getInventory().addItem(back);
    }
}
