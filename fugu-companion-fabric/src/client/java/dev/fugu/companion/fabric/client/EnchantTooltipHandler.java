package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.enchant.EnchantTooltipPlanner.LinePatch;
import dev.fugu.companion.client.enchant.EnchantTooltipPlanner.Plan;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
                EnchantTooltipFilter.planForTooltip(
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
            String key = EnchantTooltipFilter.extractKeyFromTranslationKey(tc.getKey());
            if (key != null) {
                return key;
            }
        }
        for (Component sibling : line.getSiblings()) {
            if (sibling.getContents() instanceof TranslatableContents tc) {
                String key = EnchantTooltipFilter.extractKeyFromTranslationKey(tc.getKey());
                if (key != null) {
                    return key;
                }
            }
        }
        return null;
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
