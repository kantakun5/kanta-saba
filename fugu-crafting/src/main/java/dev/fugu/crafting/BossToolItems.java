package dev.fugu.crafting;

import dev.fugu.api.combat.BossPrepService;
import dev.fugu.api.item.BossResidueCatalog;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * 王殺しの道具アイテムの生成と PDC 読み書き（B-251）。
 *
 * <p>精錬残滓 ID（{@code refined_id}）と道具 ID（{@code tool_id}）は名前空間
 * {@code fugu_bosslife}。適用目印は通常装備を中央保護ガードの対象にしないため
 * 名前空間 {@code fugucrafting} の {@code boss_prep_whetstone} /
 * {@code boss_prep_reinforce}（期限の epoch ミリ秒 LONG）とし、旧
 * {@code fugu_bosslife:prep_*} 目印は読み取り互換（検出時に新名前空間へ移行して除去）を持つ。
 * コアロジックは {@link PersistentDataContainer} を直接受けるため、
 * 単体テストではフェイク PDC で検証できる。</p>
 */
final class BossToolItems {
    static final String TOOL_ID_NAME = "tool_id";
    static final String PREP_WHETSTONE_NAME = "boss_prep_whetstone";
    static final String PREP_REINFORCE_NAME = "boss_prep_reinforce";
    static final String LEGACY_PREP_WHETSTONE_NAME = "prep_whetstone";
    static final String LEGACY_PREP_REINFORCE_NAME = "prep_reinforce";
    static final String LORE_TRADE_LINE = "取引不可・売却不可";

    static final NamespacedKey REFINED_ID_KEY =
            key(BossResidueCatalog.PDC_REFINED_ID);
    static final NamespacedKey TOOL_ID_KEY = key(TOOL_ID_NAME);
    static final NamespacedKey PREP_WHETSTONE_KEY = craftingKey(PREP_WHETSTONE_NAME);
    static final NamespacedKey PREP_REINFORCE_KEY = craftingKey(PREP_REINFORCE_NAME);
    static final NamespacedKey LEGACY_PREP_WHETSTONE_KEY = key(LEGACY_PREP_WHETSTONE_NAME);
    static final NamespacedKey LEGACY_PREP_REINFORCE_KEY = key(LEGACY_PREP_REINFORCE_NAME);
    static final NamespacedKey BOSS_ONLY_KEY = key(BossResidueCatalog.PDC_BOSS_ONLY);

    private BossToolItems() {}

    static NamespacedKey key(String name) {
        return Objects.requireNonNull(
                NamespacedKey.fromString(BossResidueCatalog.PDC_NAMESPACE + ":" + name));
    }

    static NamespacedKey craftingKey(String name) {
        return Objects.requireNonNull(
                NamespacedKey.fromString(CraftKeys.NAMESPACE + ":" + name));
    }

    static NamespacedKey prepKey(BossToolCatalog.Definition definition) {
        return definition.kind() == BossPrepService.Kind.WHETSTONE
                ? PREP_WHETSTONE_KEY
                : PREP_REINFORCE_KEY;
    }

    static NamespacedKey legacyPrepKey(BossToolCatalog.Definition definition) {
        return definition.kind() == BossPrepService.Kind.WHETSTONE
                ? LEGACY_PREP_WHETSTONE_KEY
                : LEGACY_PREP_REINFORCE_KEY;
    }

    static ItemStack createTool(BossToolCatalog.Definition definition) {
        ItemStack stack = new ItemStack(Material.valueOf(definition.baseMaterialName()), 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text(definition.displayName(), NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false));
            ArrayList<Component> lore = new ArrayList<>();
            lore.add(loreLine(definition.effectDescription(), NamedTextColor.GRAY));
            lore.add(loreLine(BossToolCatalog.recipeDescription(definition), NamedTextColor.DARK_GRAY));
            lore.add(loreLine(definition.targetDescription(), NamedTextColor.DARK_GRAY));
            lore.add(loreLine(LORE_TRADE_LINE, NamedTextColor.DARK_GRAY));
            meta.lore(lore);
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(TOOL_ID_KEY, PersistentDataType.STRING, definition.id());
            pdc.set(BOSS_ONLY_KEY, PersistentDataType.BYTE, (byte) 1);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static Component loreLine(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    static Optional<BossToolCatalog.Definition> toolDefinitionOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        return toolDefinitionOf(stack.getItemMeta().getPersistentDataContainer());
    }

    static Optional<BossToolCatalog.Definition> toolDefinitionOf(PersistentDataContainer pdc) {
        if (pdc == null) {
            return Optional.empty();
        }
        String toolId = pdc.get(TOOL_ID_KEY, PersistentDataType.STRING);
        return BossToolCatalog.byId(toolId);
    }

    /** 精錬残滓 ID を正規化して返す。PDC が無い・未知形式なら null。 */
    static String readRefinedId(PersistentDataContainer pdc) {
        if (pdc == null) {
            return null;
        }
        return BossToolCatalog.normalizeRefinedId(
                pdc.get(REFINED_ID_KEY, PersistentDataType.STRING));
    }

    static String readRefinedId(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        return readRefinedId(stack.getItemMeta().getPersistentDataContainer());
    }

    static BossToolCatalog.MatrixSlot slot(
            String materialName, PersistentDataContainer pdc, int amount) {
        return new BossToolCatalog.MatrixSlot(
                materialName, readRefinedId(pdc), amount, hasBossLifePdc(pdc));
    }

    static BossToolCatalog.MatrixSlot slotOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return new BossToolCatalog.MatrixSlot("", null, 0, false);
        }
        PersistentDataContainer pdc =
                stack.hasItemMeta() ? stack.getItemMeta().getPersistentDataContainer() : null;
        return new BossToolCatalog.MatrixSlot(
                stack.getType().name(), readRefinedId(pdc), stack.getAmount(), hasBossLifePdc(pdc));
    }

    /** `fugu_bosslife` 名前空間の PDC キーを 1 つでも持つか（生残滓などの保護判別）。 */
    static boolean hasBossLifePdc(PersistentDataContainer pdc) {
        if (pdc == null) {
            return false;
        }
        try {
            for (NamespacedKey key : pdc.getKeys()) {
                if (key != null && BossResidueCatalog.PDC_NAMESPACE.equals(key.getNamespace())) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            return false;
        }
        return false;
    }

    static Long prepExpiry(PersistentDataContainer pdc, BossToolCatalog.Definition definition) {
        if (pdc == null || definition == null) {
            return null;
        }
        NamespacedKey key = prepKey(definition);
        if (pdc.has(key, PersistentDataType.LONG)) {
            return pdc.get(key, PersistentDataType.LONG);
        }
        NamespacedKey legacyKey = legacyPrepKey(definition);
        if (pdc.has(legacyKey, PersistentDataType.LONG)) {
            return pdc.get(legacyKey, PersistentDataType.LONG);
        }
        return null;
    }

    static boolean hasLegacyPrep(PersistentDataContainer pdc, BossToolCatalog.Definition definition) {
        return pdc != null
                && definition != null
                && pdc.has(legacyPrepKey(definition), PersistentDataType.LONG);
    }

    /**
     * 旧目印（{@code fugu_bosslife:prep_*}）を新名前空間へ移行する。
     * 新目印が無ければ旧の期限を引き継ぎ、旧キーは常に除去する。移行した場合は true。
     */
    static boolean migratePrep(PersistentDataContainer pdc, BossToolCatalog.Definition definition) {
        if (pdc == null || definition == null) {
            return false;
        }
        NamespacedKey legacyKey = legacyPrepKey(definition);
        if (!pdc.has(legacyKey, PersistentDataType.LONG)) {
            return false;
        }
        Long legacyExpiry = pdc.get(legacyKey, PersistentDataType.LONG);
        NamespacedKey newKey = prepKey(definition);
        if (!pdc.has(newKey, PersistentDataType.LONG) && legacyExpiry != null) {
            pdc.set(newKey, PersistentDataType.LONG, legacyExpiry);
        }
        pdc.remove(legacyKey);
        return true;
    }

    static boolean migratePrep(ItemStack stack, BossToolCatalog.Definition definition) {
        ItemMeta meta = metaOf(stack);
        if (meta == null) {
            return false;
        }
        boolean migrated = migratePrep(meta.getPersistentDataContainer(), definition);
        if (migrated) {
            stack.setItemMeta(meta);
        }
        return migrated;
    }

    static Long prepExpiry(ItemStack stack, BossToolCatalog.Definition definition) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        return prepExpiry(stack.getItemMeta().getPersistentDataContainer(), definition);
    }

    static boolean isPrepActive(
            PersistentDataContainer pdc, BossToolCatalog.Definition definition, long nowMillis) {
        return BossToolCatalog.isPrepActive(prepExpiry(pdc, definition), nowMillis);
    }

    static void markPrep(
            PersistentDataContainer pdc, BossToolCatalog.Definition definition, long expiryMillis) {
        if (pdc == null || definition == null) {
            return;
        }
        pdc.set(prepKey(definition), PersistentDataType.LONG, expiryMillis);
        pdc.remove(legacyPrepKey(definition));
    }

    static void markPrep(ItemStack stack, BossToolCatalog.Definition definition, long expiryMillis) {
        ItemMeta meta = metaOf(stack);
        if (meta == null) {
            return;
        }
        markPrep(meta.getPersistentDataContainer(), definition, expiryMillis);
        stack.setItemMeta(meta);
    }

    static void stripPrep(PersistentDataContainer pdc, BossToolCatalog.Definition definition) {
        if (pdc == null || definition == null) {
            return;
        }
        pdc.remove(prepKey(definition));
        pdc.remove(legacyPrepKey(definition));
    }

    static void stripPrep(ItemStack stack, BossToolCatalog.Definition definition) {
        ItemMeta meta = metaOf(stack);
        if (meta == null) {
            return;
        }
        stripPrep(meta.getPersistentDataContainer(), definition);
        stack.setItemMeta(meta);
    }

    /** 期限切れの目印だけを除去する。実際に除去したら true。 */
    static boolean stripExpiredPrep(
            PersistentDataContainer pdc, BossToolCatalog.Definition definition, long nowMillis) {
        Long expiry = prepExpiry(pdc, definition);
        if (expiry == null || expiry > nowMillis) {
            return false;
        }
        stripPrep(pdc, definition);
        return true;
    }

    static boolean stripExpiredPrep(ItemStack stack, BossToolCatalog.Definition definition, long nowMillis) {
        Long expiry = prepExpiry(stack, definition);
        if (expiry == null || expiry > nowMillis) {
            return false;
        }
        stripPrep(stack, definition);
        return true;
    }

    static void stripAllPrep(PersistentDataContainer pdc) {
        if (pdc == null) {
            return;
        }
        pdc.remove(PREP_WHETSTONE_KEY);
        pdc.remove(PREP_REINFORCE_KEY);
        pdc.remove(LEGACY_PREP_WHETSTONE_KEY);
        pdc.remove(LEGACY_PREP_REINFORCE_KEY);
    }

    static void stripAllPrep(ItemStack stack) {
        ItemMeta meta = metaOf(stack);
        if (meta == null) {
            return;
        }
        stripAllPrep(meta.getPersistentDataContainer());
        stack.setItemMeta(meta);
    }

    static List<Component> toolLoreLines(BossToolCatalog.Definition definition) {
        ArrayList<Component> lore = new ArrayList<>();
        lore.add(loreLine(definition.effectDescription(), NamedTextColor.GRAY));
        lore.add(loreLine(BossToolCatalog.recipeDescription(definition), NamedTextColor.DARK_GRAY));
        lore.add(loreLine(definition.targetDescription(), NamedTextColor.DARK_GRAY));
        lore.add(loreLine(LORE_TRADE_LINE, NamedTextColor.DARK_GRAY));
        return List.copyOf(lore);
    }

    private static ItemMeta metaOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta();
    }
}
