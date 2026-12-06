package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.enchant.EnchantTooltipPlanner;
import dev.fugu.companion.client.enchant.EnchantTooltipPlanner.LinePatch;
import dev.fugu.companion.client.enchant.EnchantTooltipPlanner.Plan;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;

/**
 * Rewrites clamped (>255) or unstamped Fugu enchantment tooltip lines using {@code
 * PublicBukkitValues} PDC true-level data when server Bridge lore is absent.
 */
public final class EnchantTooltipHandler {
    private static final String PUBLIC_BUKKIT_VALUES = "PublicBukkitValues";
    private static final String FUGU_PREFIX = EnchantBridgeContract.PDC_NAMESPACE + ":";

    private EnchantTooltipHandler() {}

    public static void register() {
        ItemTooltipCallback.EVENT.register(EnchantTooltipHandler::onTooltip);
    }

    public static void onTooltip(
            ItemStack stack,
            Item.TooltipContext ctx,
            TooltipFlag flag,
            List<Component> lines) {
        if (stack == null || stack.isEmpty() || lines == null || lines.isEmpty()) {
            return;
        }
        TooltipDisplay display =
                stack.getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT);
        if (display.hideTooltip()) {
            return;
        }

        CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
        if (customData == null || customData.isEmpty()) {
            return;
        }
        CompoundTag pbv = customData.copyTag().getCompoundOrEmpty(PUBLIC_BUKKIT_VALUES);
        if (pbv.isEmpty()) {
            return;
        }

        Map<String, Integer> pdcInts = new LinkedHashMap<>();
        Map<String, String> pdcStrings = new LinkedHashMap<>();
        for (String key : pbv.keySet()) {
            if (!key.startsWith(FUGU_PREFIX)
                    && !key.startsWith(EnchantBridgeContract.TRUE_ENCHANT_PREFIX)) {
                continue;
            }
            pbv.getInt(key).ifPresent(val -> pdcInts.put(key, val));
            pbv.getString(key).ifPresent(val -> pdcStrings.put(key, val));
        }
        if (pdcInts.isEmpty()) {
            return;
        }

        boolean hasBridgeLore = hasBridgeLore(stack, lines);
        boolean showApplied = display.shows(DataComponents.ENCHANTMENTS);
        boolean showStored = display.shows(DataComponents.STORED_ENCHANTMENTS);

        ItemEnchantments applied = stack.get(DataComponents.ENCHANTMENTS);
        ItemEnchantments stored = stack.get(DataComponents.STORED_ENCHANTMENTS);
        Map<String, Integer> appliedEnchants = new LinkedHashMap<>();
        if (applied != null && !applied.isEmpty()) {
            collectEnchantments(applied, appliedEnchants);
        }
        Map<String, Integer> storedEnchants = new LinkedHashMap<>();
        if (stored != null && !stored.isEmpty()) {
            collectEnchantments(stored, storedEnchants);
        }

        Plan plan =
                planForTooltip(
                        appliedEnchants,
                        storedEnchants,
                        showApplied,
                        showStored,
                        stack.is(Items.ENCHANTED_BOOK),
                        pdcInts,
                        pdcStrings,
                        hasBridgeLore);
        if (plan.isEmpty()) {
            return;
        }

        int lastEnchantLineIndex = -1;
        for (int i = 0; i < lines.size(); i++) {
            String enchKey = extractEnchantmentKey(lines.get(i));
            if (enchKey == null) {
                continue;
            }
            lastEnchantLineIndex = i;
            LinePatch patch = plan.replacements().get(enchKey);
            if (patch != null) {
                lines.set(i, formatPatchLine(patch));
            }
        }

        if (!plan.extras().isEmpty()) {
            int insertAt =
                    lastEnchantLineIndex >= 0
                            ? lastEnchantLineIndex + 1
                            : Math.min(1, lines.size());
            for (LinePatch extra : plan.extras()) {
                lines.add(insertAt++, formatPatchLine(extra));
            }
        }
    }

    private static boolean hasBridgeLore(ItemStack stack, List<Component> lines) {
        ItemLore lore = stack.get(DataComponents.LORE);
        if (lore != null) {
            for (Component c : lore.lines()) {
                if (isBridgeLoreComponent(c)) {
                    return true;
                }
            }
        }
        for (Component c : lines) {
            if (isBridgeLoreComponent(c)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBridgeLoreComponent(Component c) {
        if (c == null) {
            return false;
        }
        if (EnchantBridgeContract.isBridgeLoreInsertion(c.getStyle().getInsertion())) {
            return true;
        }
        for (Component sibling : c.getSiblings()) {
            if (EnchantBridgeContract.isBridgeLoreInsertion(sibling.getStyle().getInsertion())) {
                return true;
            }
        }
        return EnchantBridgeContract.isLegacyBridgeHeader(c.getString());
    }

    private static void collectEnchantments(
            ItemEnchantments enchants, Map<String, Integer> out) {
        for (Object2IntMap.Entry<Holder<Enchantment>> entry : enchants.entrySet()) {
            int level = entry.getIntValue();
            if (level <= 0) {
                continue;
            }
            entry.getKey()
                    .unwrapKey()
                    .ifPresent(
                            rk -> {
                                String norm =
                                        EnchantBridgeContract.normalizeEnchantKey(
                                                rk.identifier().toString());
                                if (norm != null) {
                                    out.merge(norm, level, Math::max);
                                }
                            });
        }
    }

    private static String extractEnchantmentKey(Component line) {
        if (line == null) {
            return null;
        }
        if (line.getContents() instanceof TranslatableContents tc) {
            String key = extractKeyFromTranslationKey(tc.getKey());
            if (key != null) {
                return key;
            }
        }
        for (Component sibling : line.getSiblings()) {
            if (sibling.getContents() instanceof TranslatableContents tc) {
                String key = extractKeyFromTranslationKey(tc.getKey());
                if (key != null) {
                    return key;
                }
            }
        }
        return null;
    }

    static Plan planForTooltip(
            Map<String, Integer> appliedEnchants,
            Map<String, Integer> storedEnchants,
            boolean showApplied,
            boolean showStored,
            boolean isEnchantedBook,
            Map<String, Integer> pdcInts,
            Map<String, String> pdcStrings,
            boolean hasBridgeLore) {
        boolean hasApplied = appliedEnchants != null && !appliedEnchants.isEmpty();
        boolean hasStored = storedEnchants != null && !storedEnchants.isEmpty();

        Map<String, Integer> visibleVanillaEnchants = new LinkedHashMap<>();
        if (showApplied && hasApplied) {
            mergeNormalized(appliedEnchants, visibleVanillaEnchants);
        }
        if (showStored && hasStored) {
            mergeNormalized(storedEnchants, visibleVanillaEnchants);
        }

        boolean showAnyEnchants;
        if (hasStored && !hasApplied) {
            showAnyEnchants = showStored;
        } else if (hasApplied && !hasStored) {
            showAnyEnchants = showApplied;
        } else if (hasApplied && hasStored) {
            showAnyEnchants = showApplied || showStored;
        } else {
            showAnyEnchants = isEnchantedBook ? showStored : showApplied;
        }

        Map<String, Integer> filteredPdcInts = pdcInts;
        Map<String, String> filteredPdcStrings = pdcStrings;
        if (hasApplied && hasStored && showApplied != showStored) {
            Map<String, Integer> hiddenComponent = showApplied ? storedEnchants : appliedEnchants;
            Set<String> hiddenKeys = collectHiddenKeys(hiddenComponent, visibleVanillaEnchants);
            if (!hiddenKeys.isEmpty()) {
                filteredPdcInts = filterHiddenPdcInts(pdcInts, hiddenKeys);
                filteredPdcStrings = filterHiddenPdcStrings(pdcStrings, hiddenKeys);
            }
        }

        return EnchantTooltipPlanner.plan(
                visibleVanillaEnchants,
                filteredPdcInts,
                filteredPdcStrings,
                hasBridgeLore,
                showAnyEnchants);
    }

    private static void mergeNormalized(
            Map<String, Integer> source, Map<String, Integer> target) {
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String norm = EnchantBridgeContract.normalizeEnchantKey(entry.getKey());
            Integer value = entry.getValue();
            if (norm != null && value != null && value > 0) {
                target.merge(norm, value, Math::max);
            }
        }
    }

    static Set<String> collectHiddenKeys(
            Map<String, Integer> hiddenComponent, Map<String, Integer> visibleVanillaEnchants) {
        Set<String> hiddenKeys = new LinkedHashSet<>();
        if (hiddenComponent == null || hiddenComponent.isEmpty()) {
            return hiddenKeys;
        }
        for (Map.Entry<String, Integer> entry : hiddenComponent.entrySet()) {
            Integer level = entry.getValue();
            if (level == null || level <= 0) {
                continue;
            }
            String norm = EnchantBridgeContract.normalizeEnchantKey(entry.getKey());
            if (norm != null && !visibleVanillaEnchants.containsKey(norm)) {
                hiddenKeys.add(norm);
            }
        }
        return hiddenKeys;
    }

    static Map<String, Integer> filterHiddenPdcInts(
            Map<String, Integer> pdcInts, Set<String> hiddenKeys) {
        if (pdcInts == null || pdcInts.isEmpty() || hiddenKeys == null || hiddenKeys.isEmpty()) {
            return pdcInts;
        }
        Map<String, Integer> filtered = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : pdcInts.entrySet()) {
            String localKey = stripFuguNamespace(entry.getKey());
            if (localKey != null
                    && !EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY.equalsIgnoreCase(localKey)) {
                String enchKey = EnchantBridgeContract.extractEnchantKeyFromTruePdc(localKey);
                if (enchKey != null && hiddenKeys.contains(enchKey)) {
                    continue;
                }
            }
            filtered.put(entry.getKey(), entry.getValue());
        }
        return filtered;
    }

    static Map<String, String> filterHiddenPdcStrings(
            Map<String, String> pdcStrings, Set<String> hiddenKeys) {
        if (pdcStrings == null
                || pdcStrings.isEmpty()
                || hiddenKeys == null
                || hiddenKeys.isEmpty()) {
            return pdcStrings;
        }
        Map<String, String> filtered = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : pdcStrings.entrySet()) {
            String localKey = stripFuguNamespace(entry.getKey());
            if (localKey != null
                    && EnchantBridgeContract.LEGACY_TRUE_KEY_KEY.equalsIgnoreCase(localKey)) {
                String legacyKey = EnchantBridgeContract.normalizeEnchantKey(entry.getValue());
                if (legacyKey != null && hiddenKeys.contains(legacyKey)) {
                    continue;
                }
            }
            filtered.put(entry.getKey(), entry.getValue());
        }
        return filtered;
    }

    private static String stripFuguNamespace(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        int colon = trimmed.indexOf(':');
        if (colon >= 0) {
            String ns = trimmed.substring(0, colon).toLowerCase(Locale.ROOT);
            if (!EnchantBridgeContract.PDC_NAMESPACE.equals(ns)) {
                return null;
            }
            trimmed = trimmed.substring(colon + 1).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String extractKeyFromTranslationKey(String translationKey) {
        if (translationKey == null || !translationKey.startsWith("enchantment.")) {
            return null;
        }
        String rest = translationKey.substring("enchantment.".length());
        int dot = rest.indexOf('.');
        if (dot <= 0 || dot >= rest.length() - 1) {
            return null;
        }
        String ns = rest.substring(0, dot);
        if ("level".equals(ns)) {
            return null;
        }
        String path = rest.substring(dot + 1);
        return EnchantBridgeContract.normalizeEnchantKey(ns + ":" + path);
    }

    private static Component formatPatchLine(LinePatch patch) {
        ChatFormatting color;
        if (patch.curse()) {
            color = ChatFormatting.RED;
        } else if (patch.trueLevel() > 255) {
            color = ChatFormatting.AQUA;
        } else {
            color = ChatFormatting.GRAY;
        }
        return Component.literal(patch.displayNameJa() + " Lv" + patch.trueLevel())
                .withStyle(color);
    }
}
