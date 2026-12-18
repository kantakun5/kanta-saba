package dev.fugu.rpg.hunt;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * ハント残滓アイテムの生成（B-251 Slice 1・レーン A1 固定対応）。
 *
 * <p>PDC 名前空間は {@link BossResidueCatalog#PDC_NAMESPACE}（{@code fugu_bosslife}）。
 * {@code NamespacedKey(String, String)} で正確な名前空間を指定する（Plugin 名からのキーでは
 * 名前空間が {@code fugurpg} になってしまい仕様とずれるため）。</p>
 */
public final class HuntResidueItems {
    public static final String LORE_LINE_1 = "ボス残滓 — 生活職の加工素材（B-251）";
    public static final String LORE_LINE_2 = "取引不可・売却不可";

    private HuntResidueItems() {}

    /** レーン内で固定した Material 対応。未知ボスは空。 */
    public static Optional<Material> materialFor(String bossId) {
        if (bossId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(
                switch (bossId.trim().toLowerCase(java.util.Locale.ROOT)) {
                    case "nikillum" -> Material.IRON_INGOT;
                    case "chogath" -> Material.AMETHYST_SHARD;
                    case "ignis_rex" -> Material.BLAZE_POWDER;
                    case "glacies_mech" -> Material.BLUE_ICE;
                    case "ashvald" -> Material.NETHERITE_SCRAP;
                    default -> null;
                });
    }

    public static NamespacedKey key(String key) {
        return new NamespacedKey(BossResidueCatalog.PDC_NAMESPACE, key);
    }

    /** 残滓アイテム 1 個を生成する。対応 Material が無い場合は空。 */
    public static Optional<ItemStack> create(BossResidueCatalog.Residue residue) {
        if (residue == null) {
            return Optional.empty();
        }
        Optional<Material> material = materialFor(residue.bossId());
        if (material.isEmpty()) {
            return Optional.empty();
        }
        ItemStack stack = new ItemStack(material.get(), 1);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text(residue.displayName())
                        .decoration(TextDecoration.ITALIC, false));
        meta.lore(
                List.of(
                        Component.text(LORE_LINE_1, NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.text(LORE_LINE_2, NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false)));
        var pdc = meta.getPersistentDataContainer();
        pdc.set(key(BossResidueCatalog.PDC_BOSS_ID), PersistentDataType.STRING, residue.bossId());
        pdc.set(key(BossResidueCatalog.PDC_RESIDUE_ID), PersistentDataType.STRING, residue.residueId());
        pdc.set(key(BossResidueCatalog.PDC_TIER), PersistentDataType.INTEGER, residue.tier());
        pdc.set(key(BossResidueCatalog.PDC_BOSS_ONLY), PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return Optional.of(stack);
    }

    public static String encode(ItemStack stack) {
        return Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes());
    }

    /** アイテムのPDCから残滓IDを解決する（旧形式保留の移行用）。読めなければ空。例外は投げない。 */
    public static Optional<String> residueIdOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return Optional.empty();
        }
        try {
            if (!stack.hasItemMeta()) {
                return Optional.empty();
            }
            var pdc = stack.getItemMeta().getPersistentDataContainer();
            String residueId = pdc.get(key(BossResidueCatalog.PDC_RESIDUE_ID), PersistentDataType.STRING);
            if (residueId != null && !residueId.isBlank()) {
                return Optional.of(residueId.trim());
            }
            String bossId = pdc.get(key(BossResidueCatalog.PDC_BOSS_ID), PersistentDataType.STRING);
            if (bossId != null && !bossId.isBlank()) {
                return BossResidueCatalog.byBossId(bossId).map(BossResidueCatalog.Residue::residueId);
            }
        } catch (RuntimeException ignored) {
            // 移行判定用。読めなければ空を返す。
        }
        return Optional.empty();
    }

    /** デコード失敗時は呼び出し側で保留保全できるよう null を返す（例外は投げない）。 */
    public static ItemStack decode(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(Base64.getDecoder().decode(encoded.trim()));
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
