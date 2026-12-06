package dev.fugu.paper.companion;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.core.api.EnchantBridgeQuery;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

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
            out.addAll(prioritizeCurses(bodyLines));
        }
        return utf8Truncate(String.join("\n", out), MAX_BYTES);
    }

    public static List<String> prioritizeCurses(List<String> bodyLines) {
        if (bodyLines == null || bodyLines.isEmpty()) {
            return List.of();
        }
        List<String> curseLines = new ArrayList<>();
        List<String> otherLines = new ArrayList<>();
        boolean inCurseSection = false;
        for (String line : bodyLines) {
            if (line == null) {
                continue;
            }
            if (isSectionHeader(line)) {
                inCurseSection = "— 呪い —".equals(line.trim());
                if (inCurseSection) {
                    curseLines.add(line);
                } else {
                    otherLines.add(line);
                }
                continue;
            }
            if (inCurseSection || isCurseLine(line)) {
                curseLines.add(line);
            } else {
                otherLines.add(line);
            }
        }
        if (curseLines.isEmpty()) {
            return List.copyOf(otherLines);
        }
        List<String> reordered = new ArrayList<>(curseLines.size() + otherLines.size());
        reordered.addAll(curseLines);
        reordered.addAll(otherLines);
        return List.copyOf(reordered);
    }

    private static boolean isSectionHeader(String line) {
        String trimmed = line.trim();
        return trimmed.startsWith("— ") && trimmed.endsWith(" —");
    }

    private static boolean isCurseLine(String line) {
        return line.contains("束縛の呪い") || line.contains("消滅の呪い");
    }

    static List<String> bodyLines(Player player) {
        if (player == null) {
            return List.of();
        }
        try {
            EnchantBridgeQuery query =
                    player.getServer().getServicesManager().load(EnchantBridgeQuery.class);
            if (query != null) {
                List<String> lines = query.loadoutLines(player.getUniqueId());
                if (lines != null) {
                    return lines;
                }
            }
        } catch (NoClassDefFoundError | RuntimeException ignored) {
            // Fall back to local PDC/vanilla resolution below.
        }
        return vanillaCombined(player);
    }

    static List<String> vanillaCombined(Player player) {
        if (player == null || player.getInventory() == null) {
            return List.of();
        }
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
            out.add(EnchantBridgeContract.formatDisplayNameJa(e.getKey()) + "  合計Lv" + e.getValue());
        }
        return out;
    }

    static void addVanilla(Map<String, Integer> levels, ItemStack stack) {
        if (stack == null
                || isAir(stack.getType())
                || stack.getType() == Material.ENCHANTED_BOOK
                || !stack.hasItemMeta()) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || meta instanceof EnchantmentStorageMeta) {
            return;
        }
        Map<String, Integer> baseEnchants = new LinkedHashMap<>();
        Map<Enchantment, Integer> enchants = meta.getEnchants();
        if (enchants != null) {
            for (Map.Entry<Enchantment, Integer> e : enchants.entrySet()) {
                if (e.getKey() != null && e.getKey().getKey() != null && e.getValue() != null) {
                    baseEnchants.put(e.getKey().getKey().toString(), e.getValue());
                }
            }
        }
        Map<String, Integer> effective =
                resolveEffectiveEnchants(baseEnchants, meta.getPersistentDataContainer());
        for (Map.Entry<String, Integer> e : effective.entrySet()) {
            levels.merge(e.getKey(), e.getValue(), Integer::sum);
        }
    }

    static Map<String, Integer> resolveEffectiveEnchants(
            Map<String, Integer> baseEnchants, PersistentDataContainer pdc) {
        Map<String, Integer> perEnchantTrue = new LinkedHashMap<>();
        String legacyKey = null;
        Integer legacyLevel = null;
        if (pdc != null) {
            for (NamespacedKey key : pdc.getKeys()) {
                if (key == null || !EnchantBridgeContract.PDC_NAMESPACE.equals(key.getNamespace())) {
                    continue;
                }
                String keyName = key.getKey();
                if (EnchantBridgeContract.LEGACY_TRUE_KEY_KEY.equals(keyName)) {
                    if (pdc.has(key, PersistentDataType.STRING)) {
                        legacyKey = pdc.get(key, PersistentDataType.STRING);
                    }
                    continue;
                }
                if (EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY.equals(keyName)) {
                    if (pdc.has(key, PersistentDataType.INTEGER)) {
                        legacyLevel = pdc.get(key, PersistentDataType.INTEGER);
                    }
                    continue;
                }
                String enchantKey = EnchantBridgeContract.extractEnchantKeyFromTruePdc(keyName);
                if (enchantKey != null && pdc.has(key, PersistentDataType.INTEGER)) {
                    Integer value = pdc.get(key, PersistentDataType.INTEGER);
                    if (value != null && value > 0) {
                        perEnchantTrue.merge(enchantKey, value, Math::max);
                    }
                }
            }
        }
        return EnchantBridgeContract.resolveEffectiveEnchants(
                baseEnchants, perEnchantTrue, legacyKey, legacyLevel);
    }

    private static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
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
