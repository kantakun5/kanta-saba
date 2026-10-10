package dev.fugu.paper.companion;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;

/** Companion inventory panel: combined enchant catalog + last hit. */
public final class EquipEnchantSummary {
    static final int MAX_BYTES = 2000;

    private EquipEnchantSummary() {}

    public record LastHit(double amount, boolean crit, boolean fatal) {}

    public static String format(Player player, LastHit lastHit) {
        return render(lastHit, bodyLines(player));
    }

    public static String render(LastHit lastHit, List<String> bodyLines) {
        List<String> out = new ArrayList<>();
        if (lastHit != null && lastHit.amount() > 0) {
            out.add(
                    "直前 "
                            + DamageNumbers.formatHit(
                                    new DamageNumbers.Hit(
                                            lastHit.amount(), lastHit.crit(), lastHit.fatal()))
                            + "ダメ");
        }
        out.add("実効エンチャ");
        if (bodyLines == null || bodyLines.isEmpty()) {
            out.add("（エンチャ付き装備なし）");
        } else {
            out.addAll(bodyLines);
        }
        return utf8Truncate(String.join("\n", out), MAX_BYTES);
    }

    static List<String> bodyLines(Player player) {
        try {
            Plugin plugin = player.getServer().getPluginManager().getPlugin("FuguEnchantBridge");
            if (plugin instanceof dev.fugu.enchant.FuguEnchantBridgePlugin enchant
                    && enchant.isEnabled()) {
                var cfg = enchant.bridgeConfig();
                if (cfg != null && cfg.enabled()) {
                    return dev.fugu.enchant.EnchantLoadoutCatalog.lines(player, cfg);
                }
            }
        } catch (NoClassDefFoundError | RuntimeException ignored) {
            // vanilla names below
        }
        return vanillaCombined(player);
    }

    private static List<String> vanillaCombined(Player player) {
        LinkedHashMap<String, Integer> levels = new LinkedHashMap<>();
        PlayerInventory inv = player.getInventory();
        addVanilla(levels, inv.getHelmet());
        addVanilla(levels, inv.getChestplate());
        addVanilla(levels, inv.getLeggings());
        addVanilla(levels, inv.getBoots());
        addVanilla(levels, inv.getItemInMainHand());
        addVanilla(levels, inv.getItemInOffHand());
        if (levels.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : levels.entrySet()) {
            out.add(e.getKey().replace('_', ' ') + "  合計Lv" + e.getValue());
        }
        return out;
    }

    private static void addVanilla(Map<String, Integer> levels, ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || !stack.hasItemMeta()) {
            return;
        }
        for (Map.Entry<Enchantment, Integer> e : stack.getItemMeta().getEnchants().entrySet()) {
            String key = e.getKey().getKey().getKey();
            levels.merge(key, e.getValue(), Integer::sum);
        }
    }

    static String utf8Truncate(String text, int maxBytes) {
        if (text == null) {
            return "";
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return text;
        }
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int n = ch.getBytes(StandardCharsets.UTF_8).length;
            if (used + n > maxBytes - 3) {
                sb.append("…");
                break;
            }
            sb.append(ch);
            used += n;
            i += Character.charCount(cp);
        }
        return sb.toString();
    }
}
