package dev.fugu.rpg.jobskill;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Vein / timber extras go through {@link Player#breakBlock(Block)} on the next tick after the
 * origin block finishes breaking, re-checking tool presence and durability before every extra
 * break so the origin drop and remaining blocks are never lost bare-handed (BUG-040).
 */
public final class JobSkillVeinListener implements Listener {
    private static final BlockFace[] FACES = {
        BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
    };
    static final int TREE_CAP = 96;
    static final int ORE_CAP = 24;
    static final int DIRT_CAP = 16;

    private final JavaPlugin plugin;
    private final JobSkillModes modes;
    private final EncounterGate encounter;
    private final Set<UUID> breaking = new HashSet<>();

    public JobSkillVeinListener(JavaPlugin plugin, JobSkillModes modes, EncounterGate encounter) {
        this.plugin = plugin;
        this.modes = modes;
        this.encounter = encounter;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        if (breaking.contains(player.getUniqueId())) {
            return;
        }
        if (encounter.isInEncounter(player.getUniqueId())) {
            return;
        }
        JobSkillType mode = modes.active(player.getUniqueId()).orElse(null);
        if (mode == null) {
            return;
        }
        Block origin = event.getBlock();
        Material originType = origin.getType();
        List<Block> extras =
                switch (mode) {
                    case WOODCUTTER -> collectTree(origin);
                    case MINER -> collectSame(origin, JobSkillMaterials::isOre, ORE_CAP);
                    case DIGGER -> collectSame(origin, JobSkillMaterials::isDiggable, DIRT_CAP);
                    default -> List.of();
                };
        List<Block> pending = new ArrayList<>();
        for (Block b : extras) {
            if (!b.equals(origin) && !b.getType().isAir()) {
                pending.add(b);
            }
        }
        if (pending.isEmpty()) {
            return;
        }
        ItemStack initialTool = player.getInventory().getItemInMainHand();
        Material expectedTool =
                initialTool == null || initialTool.getType().isAir() ? null : initialTool.getType();
        UUID playerId = player.getUniqueId();
        Runnable breakExtras =
                () -> {
                    if (!player.isOnline() || encounter.isInEncounter(playerId)) {
                        return;
                    }
                    if (!breaking.add(playerId)) {
                        return;
                    }
                    try {
                        for (Block extra : pending) {
                            if (!player.isOnline() || encounter.isInEncounter(playerId)) {
                                break;
                            }
                            if (!canContinueWithTool(expectedTool, player.getInventory().getItemInMainHand())) {
                                break;
                            }
                            Material curType = extra.getType();
                            if (curType.isAir()) {
                                continue;
                            }
                            if (mode != JobSkillType.WOODCUTTER && curType != originType) {
                                continue;
                            }
                            if (mode == JobSkillType.WOODCUTTER && !JobSkillMaterials.isLog(curType)) {
                                continue;
                            }
                            player.breakBlock(extra);
                        }
                    } finally {
                        breaking.remove(playerId);
                    }
                };
        if (plugin != null) {
            plugin.getServer().getScheduler().runTask(plugin, breakExtras);
        } else {
            breakExtras.run();
        }
    }

    /** Pure durability/hand check executed before every extra vein break (BUG-040). */
    public static boolean canContinueTool(
            String expectedToolName,
            String currentToolName,
            int currentDamage,
            int maxDurability) {
        if (expectedToolName == null || expectedToolName.isEmpty()) {
            return true;
        }
        if (currentToolName == null || !expectedToolName.equals(currentToolName)) {
            return false;
        }
        if (maxDurability > 0 && currentDamage >= maxDurability) {
            return false;
        }
        return true;
    }

    private static boolean canContinueWithTool(Material expectedTool, ItemStack current) {
        if (expectedTool == null) {
            return true;
        }
        if (current == null || current.getType().isAir()) {
            return false;
        }
        int maxDurability = current.getType().getMaxDurability();
        int damage = 0;
        if (maxDurability > 0 && current.getItemMeta() instanceof Damageable damageable) {
            damage = damageable.getDamage();
        }
        return canContinueTool(expectedTool.name(), current.getType().name(), damage, maxDurability);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        breaking.remove(event.getPlayer().getUniqueId());
    }

    static List<Block> collectTree(Block origin) {
        if (!JobSkillMaterials.isLog(origin.getType())) {
            return List.of();
        }
        String family = JobSkillMaterials.woodFamily(origin.getType());
        List<Block> logs = new ArrayList<>();
        ArrayDeque<Block> q = new ArrayDeque<>();
        Set<Block> seen = new HashSet<>();
        q.add(origin);
        seen.add(origin);
        boolean leaves = false;
        while (!q.isEmpty() && logs.size() < TREE_CAP) {
            Block cur = q.poll();
            if (!JobSkillMaterials.isLog(cur.getType())
                    || !JobSkillMaterials.woodFamily(cur.getType()).equals(family)) {
                continue;
            }
            logs.add(cur);
            for (BlockFace face : FACES) {
                Block n = cur.getRelative(face);
                if (JobSkillMaterials.isLeaf(n.getType())) {
                    leaves = true;
                }
                if (seen.add(n)
                        && JobSkillMaterials.isLog(n.getType())
                        && JobSkillMaterials.woodFamily(n.getType()).equals(family)) {
                    q.add(n);
                }
            }
        }
        if (!leaves) {
            return List.of();
        }
        return logs;
    }

    static List<Block> collectSame(Block origin, java.util.function.Predicate<Material> match, int cap) {
        if (!match.test(origin.getType())) {
            return List.of();
        }
        Material type = origin.getType();
        List<Block> out = new ArrayList<>();
        ArrayDeque<Block> q = new ArrayDeque<>();
        Set<Block> seen = new HashSet<>();
        q.add(origin);
        seen.add(origin);
        while (!q.isEmpty() && out.size() < cap) {
            Block cur = q.poll();
            if (cur.getType() != type) {
                continue;
            }
            out.add(cur);
            for (BlockFace face : FACES) {
                Block n = cur.getRelative(face);
                if (seen.add(n) && n.getType() == type) {
                    q.add(n);
                }
            }
        }
        return out;
    }
}
