package dev.fugu.combat;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.HunterEvolutions;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillForgeRules;
import dev.fugu.combat.core.SkillItem;
import java.util.Optional;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Proof economy + skill leveling/evolution. All operations are main-thread only. */
public final class SkillForgeService {
    public record Result(boolean ok, String message) {}

    private final JavaPlugin plugin;
    private final PlayerCombatStore store;
    private final SkillItemFactory items;

    public SkillForgeService(
            JavaPlugin plugin, PlayerCombatStore store, SkillItemFactory items) {
        this.plugin = plugin;
        this.store = store;
        this.items = items;
    }

    public int proofs(Player player) {
        return store.getOrCreate(player).proofs();
    }

    public void setProofs(Player player, int amount) {
        dev.fugu.combat.core.CombatPlayer data = store.getOrCreate(player);
        data.proofs(amount);
        store.save(data);
    }

    public int countCopies(Player player, String skillId) {
        int count = 0;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (items.read(stack).map(SkillItem::skillId).filter(skillId::equals).isPresent()) {
                count++;
            }
        }
        return count;
    }

    public Result dismantle(Player player, int slot) {
        Optional<SkillItem> optional = readAt(player, slot);
        if (optional.isEmpty()) {
            return new Result(false, "スキルアイテムがありません");
        }
        SkillItem item = optional.get();
        int gain = SkillForgeRules.proofsFor(item.rarity());
        CombatPlayer data = store.getOrCreate(player);
        if ((long) data.proofs() + (long) gain > Integer.MAX_VALUE) {
            return new Result(false, "狩人の証が上限に達しているため分解できません");
        }
        String name = displayName(item);
        player.getInventory().setItem(slot, null);
        data.addProofs(gain);
        store.save(data);
        return new Result(
                true,
                "分解: "
                        + name
                        + " → 狩人の証 "
                        + gain
                        + "（所持 "
                        + data.proofs()
                        + "）");
    }

    public Result upgrade(Player player, int slot) {
        Optional<SkillItem> optional = readAt(player, slot);
        if (optional.isEmpty()) {
            return new Result(false, "スキルアイテムがありません");
        }
        SkillItem item = optional.get();
        if (item.level() >= SkillForgeRules.MAX_LEVEL) {
            return new Result(false, "Lv5が上限です");
        }
        int cost = SkillForgeRules.upgradeCost(item.level());
        CombatPlayer data = store.getOrCreate(player);
        if (data.proofs() < cost) {
            return new Result(
                    false,
                    "狩人の証が足りません（必要 "
                            + cost
                            + " / 所持 "
                            + data.proofs()
                            + "）");
        }
        SkillItem next =
                new SkillItem(
                        item.skillId(),
                        item.level() + 1,
                        item.rarity(),
                        item.uniqueTier(),
                        item.stats(),
                        item.evolved());
        ItemStack stack = items.create(next);
        if (stack == null) {
            return new Result(false, "スキルアイテムの生成に失敗しました");
        }
        player.getInventory().setItem(slot, stack);
        data.proofs(data.proofs() - cost);
        store.save(data);
        return new Result(
                true,
                "強化: "
                        + displayName(next)
                        + " Lv."
                        + next.level()
                        + "（証 -"
                        + cost
                        + " / 残り "
                        + data.proofs()
                        + "）");
    }

    public Result evolve(Player player, int slot) {
        Optional<SkillItem> optional = readAt(player, slot);
        if (optional.isEmpty()) {
            return new Result(false, "スキルアイテムがありません");
        }
        SkillItem item = optional.get();
        if (!HunterEvolutions.has(item.skillId())) {
            return new Result(false, "このスキルはまだ進化できません");
        }
        if (item.evolved()) {
            return new Result(false, "すでに進化済みです");
        }
        if (item.level() < SkillForgeRules.MAX_LEVEL) {
            return new Result(false, "Lv5まで強化してください");
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.proofs() < SkillForgeRules.EVOLUTION_COST) {
            return new Result(
                    false,
                    "狩人の証が足りません（必要 "
                            + SkillForgeRules.EVOLUTION_COST
                            + " / 所持 "
                            + data.proofs()
                            + "）");
        }
        SkillItem next =
                new SkillItem(
                        item.skillId(),
                        item.level(),
                        item.rarity(),
                        item.uniqueTier(),
                        item.stats(),
                        true);
        ItemStack stack = items.create(next);
        if (stack == null) {
            return new Result(false, "スキルアイテムの生成に失敗しました");
        }
        player.getInventory().setItem(slot, stack);
        data.proofs(data.proofs() - SkillForgeRules.EVOLUTION_COST);
        store.save(data);
        return new Result(
                true,
                "進化: "
                        + displayName(next)
                        + "（証 -"
                        + SkillForgeRules.EVOLUTION_COST
                        + " / 残り "
                        + data.proofs()
                        + "）");
    }

    public String status(Player player, int slot) {
        Optional<SkillItem> optional = readAt(player, slot);
        if (optional.isEmpty()) {
            return "held=none proofs=" + proofs(player);
        }
        SkillItem item = optional.get();
        return "held="
                + item.skillId()
                + " name="
                + displayName(item)
                + " level="
                + item.level()
                + " rarity="
                + item.rarity().id()
                + " unique="
                + item.uniqueTier()
                + " evolved="
                + item.evolved()
                + " proofs="
                + proofs(player);
    }

    public String displayName(SkillItem item) {
        if (item == null) {
            return "?";
        }
        if (item.evolved()) {
            String evolved = HunterEvolutions.name(item.skillId());
            if (evolved != null) {
                return evolved;
            }
        }
        SkillDefinition definition = HunterSkills.byId(item.skillId()).orElse(null);
        return definition == null ? item.skillId() : definition.name();
    }

    private Optional<SkillItem> readAt(Player player, int slot) {
        if (player == null || slot < 0 || slot >= 36) {
            return Optional.empty();
        }
        return items.read(player.getInventory().getItem(slot));
    }
}
