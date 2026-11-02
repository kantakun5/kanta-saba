package dev.fugu.combat;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.SkillItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Aggregates artifact stats from the player's loadout skill items. */
public final class CombatStatsService {
    private final PlayerCombatStore store;
    private final SkillItemFactory itemFactory;

    public CombatStatsService(PlayerCombatStore store, SkillItemFactory itemFactory) {
        this.store = store;
        this.itemFactory = itemFactory;
    }

    public CombatStats stats(Player player) {
        return CombatStats.of(equipped(player));
    }

    public List<SkillItem> equipped(Player player) {
        List<SkillItem> out = new ArrayList<>();
        if (player == null) {
            return out;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        for (String skillId : data.loadout()) {
            if (skillId == null || skillId.isBlank()) {
                continue;
            }
            findItem(player, skillId).flatMap(itemFactory::read).ifPresent(out::add);
        }
        return out;
    }

    public Optional<ItemStack> findItem(Player player, String skillId) {
        if (player == null || skillId == null || skillId.isBlank()) {
            return Optional.empty();
        }
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            if (itemFactory.read(stack).map(SkillItem::skillId).filter(skillId::equals).isPresent()) {
                return Optional.of(stack);
            }
        }
        return Optional.empty();
    }

    public boolean owns(Player player, String skillId) {
        return findItem(player, skillId).isPresent();
    }
}
