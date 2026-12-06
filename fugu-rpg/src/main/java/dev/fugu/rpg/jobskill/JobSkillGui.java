package dev.fugu.rpg.jobskill;

import dev.fugu.rpg.RpgGuiItems;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class JobSkillGui {
    public static final Component TITLE =
            Component.text("職スキル", NamedTextColor.GREEN).decoration(TextDecoration.BOLD, true);

    public static final String CLOSE = "close";
    public static final String USE1 = "use:1";
    public static final String USE2 = "use:2";
    public static final String BIND1 = "bindslot:1";
    public static final String BIND2 = "bindslot:2";
    public static final String TARGET_CYCLE = "target:cycle";
    public static final String JOB_PREFIX = "job:";
    public static final double ALLY_TARGET_RADIUS = 16.0d;

    private final JavaPlugin plugin;
    private final JobSkillService service;
    private final NamespacedKey actionKey;

    public JobSkillGui(JavaPlugin plugin, JobSkillService service) {
        this.plugin = plugin;
        this.service = service;
        this.actionKey = new NamespacedKey(plugin, "jobskill_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, holder, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player, Holder holder) {
        fill(player, holder, holder.inventory);
        player.updateInventory();
    }

    public static List<Player> nearbyAllies(Player caster) {
        if (caster == null || caster.getWorld() == null) {
            return List.of();
        }
        double maxDistSq = ALLY_TARGET_RADIUS * ALLY_TARGET_RADIUS;
        List<Player> allies = new ArrayList<>();
        for (Player other : caster.getWorld().getPlayers()) {
            if (other == null || !other.isOnline() || other.getUniqueId().equals(caster.getUniqueId())) {
                continue;
            }
            if (other.getLocation().distanceSquared(caster.getLocation()) <= maxDistSq) {
                allies.add(other);
            }
        }
        allies.sort(Comparator.comparingDouble(p -> p.getLocation().distanceSquared(caster.getLocation())));
        return List.copyOf(allies);
    }

    public static Player resolveTarget(Player caster, UUID targetPlayerId) {
        if (caster == null || targetPlayerId == null) {
            return null;
        }
        for (Player ally : nearbyAllies(caster)) {
            if (ally.getUniqueId().equals(targetPlayerId)) {
                return ally;
            }
        }
        return null;
    }

    void fill(Player player, Holder holder, Inventory inv) {
        ItemStack filler = RpgGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        List<JobSkillType> owned = service.listSkills(player);
        Player resolvedTarget = resolveTarget(player, holder.targetPlayerId);
        if (holder.targetPlayerId != null && resolvedTarget == null) {
            holder.targetPlayerId = null;
        }
        List<Player> nearby = nearbyAllies(player);
        inv.setItem(
                4,
                RpgGuiItems.button(
                        actionKey,
                        Material.BOOK,
                        "noop",
                        holder.bindSlot == 0 ? "スロットをクリックして割当" : "職をクリックしてスロット" + holder.bindSlot + "へ",
                        NamedTextColor.YELLOW,
                        List.of(
                                service.huntActive(player) ? "いまハント中 — 採取はレイド技" : "いつでも発動可",
                                "キーは Companion の R / G",
                                "/js1 /js2 でも発動")));
        inv.setItem(11, slotItem(player, 1, BIND1));
        inv.setItem(15, slotItem(player, 2, BIND2));
        inv.setItem(
                20,
                RpgGuiItems.button(
                        actionKey, Material.LIME_DYE, USE1, "スロット1 発動", NamedTextColor.GREEN, List.of("/js1")));
        inv.setItem(
                22,
                RpgGuiItems.button(
                        actionKey,
                        resolvedTarget != null ? Material.PLAYER_HEAD : Material.ENDER_EYE,
                        TARGET_CYCLE,
                        resolvedTarget != null
                                ? "味方ターゲット: " + resolvedTarget.getName()
                                : "味方ターゲット: 自分（指定なし）",
                        resolvedTarget != null ? NamedTextColor.AQUA : NamedTextColor.WHITE,
                        List.of(
                                resolvedTarget != null
                                        ? String.format(Locale.ROOT, "距離 %.1fm — 支援系スキルをこの味方へ", resolvedTarget.getLocation().distance(player.getLocation()))
                                        : "支援系スキルを自分中心で発動",
                                "周囲" + (int) ALLY_TARGET_RADIUS + "m 内の味方: " + nearby.size() + "人",
                                "クリックでターゲットを切替")));
        inv.setItem(
                24,
                RpgGuiItems.button(
                        actionKey, Material.LIME_DYE, USE2, "スロット2 発動", NamedTextColor.GREEN, List.of("/js2")));
        int slot = 27;
        for (JobSkillType type : JobSkillType.values()) {
            if (slot >= 53) {
                break;
            }
            boolean have = owned.contains(type);
            boolean hunt = service.huntActive(player);
            long rem = service.cooldownRemainingMs(player, type);
            List<String> lore = new ArrayList<>();
            lore.add(type.summaryJa(hunt));
            lore.add("CD " + type.cooldownSec(hunt) + "s");
            if (!hunt && type.timedMode()) {
                lore.add("モード " + type.modeDurationSec() + "s");
            }
            if (hunt && type.huntSwaps()) {
                lore.add("ハント専用（ブロックは出さない）");
            }
            lore.add(have ? "加入中" : "未加入");
            lore.add(rem <= 0 ? "ready" : "CD " + ((rem + 999) / 1000) + "s");
            lore.add(holder.bindSlot == 0 ? "クリックで発動" : "クリックでスロット" + holder.bindSlot + "へ");
            inv.setItem(
                    slot,
                    RpgGuiItems.button(
                            actionKey,
                            icon(type),
                            JOB_PREFIX + type.jobName(),
                            type.displayJa(hunt) + " / " + type.jobName(),
                            have ? NamedTextColor.AQUA : NamedTextColor.DARK_GRAY,
                            lore));
            slot++;
            if (slot % 9 == 8) {
                slot += 2;
            }
        }
        inv.setItem(
                53,
                RpgGuiItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    private ItemStack slotItem(Player player, int slot, String action) {
        Optional<JobSkillType> bound = service.binds().get(player.getUniqueId(), slot);
        boolean hunt = service.huntActive(player);
        String shown =
                bound.map(t -> t.displayJa(hunt) + " / " + t.jobName()).orElse("（未設定→デフォルト）");
        return RpgGuiItems.button(
                actionKey,
                slot == 1 ? Material.IRON_SWORD : Material.GOLDEN_SWORD,
                action,
                "スロット" + slot,
                NamedTextColor.GOLD,
                List.of(shown, "クリックでこのスロットに割当"));
    }

    static Material icon(JobSkillType type) {
        return switch (type) {
            case WOODCUTTER -> Material.IRON_AXE;
            case MINER -> Material.IRON_PICKAXE;
            case DIGGER -> Material.IRON_SHOVEL;
            case BUILDER -> Material.BRICKS;
            case FARMER -> Material.WHEAT;
            case FISHERMAN -> Material.FISHING_ROD;
            case HUNTER -> Material.BOW;
            case EXPLORER -> Material.COMPASS;
            case CRAFTER -> Material.CRAFTING_TABLE;
            case WEAPONSMITH -> Material.ANVIL;
            case ENCHANTER -> Material.ENCHANTING_TABLE;
            case BREWER -> Material.BREWING_STAND;
            case GENERIC -> Material.GOLDEN_APPLE;
        };
    }

    public JobSkillService service() {
        return service;
    }

    public String readAction(ItemStack stack) {
        return RpgGuiItems.read(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        public int bindSlot;
        public UUID targetPlayerId;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
