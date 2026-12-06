package dev.fugu.servershop;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * B-133: gacha prizes must never be bought back by the server shop.
 *
 * <p>Canonical source of truth is the PDC tag {@code fugu:gacha_prize = BYTE 1}. Prizes paid out
 * before B-133 have no tag, so the legacy layout (display name starting with {@code "ガチャ "} and
 * a lore line containing {@code "（相性不問）"}) is refused as well.
 */
final class ShopGachaRules {
    static final NamespacedKey GACHA_PRIZE_KEY = NamespacedKey.fromString("fugu:gacha_prize");
    static final String LEGACY_NAME_PREFIX = "ガチャ ";
    static final String LEGACY_LORE_MARKER = "（相性不問）";
    static final String REFUSED_MESSAGE = "ガチャ景品はサーバーショップで買い取れません";

    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    private ShopGachaRules() {}

    static boolean isGachaPrize(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        if (!stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        boolean hasTag = false;
        if (GACHA_PRIZE_KEY != null) {
            Byte tag = meta.getPersistentDataContainer().get(GACHA_PRIZE_KEY, PersistentDataType.BYTE);
            hasTag = tag != null && tag == (byte) 1;
        }
        String plainName =
                meta.hasDisplayName() && meta.displayName() != null
                        ? PLAIN.serialize(meta.displayName())
                        : null;
        List<String> plainLore = new ArrayList<>();
        List<Component> lore = meta.hasLore() ? meta.lore() : null;
        if (lore != null) {
            for (Component line : lore) {
                if (line != null) {
                    plainLore.add(PLAIN.serialize(line));
                }
            }
        }
        return isGachaPrize(hasTag, plainName, plainLore);
    }

    /** Pure decision helper so the legacy + PDC rules stay unit-testable without a server. */
    static boolean isGachaPrize(boolean hasTag, String plainDisplayName, List<String> plainLore) {
        if (hasTag) {
            return true;
        }
        if (plainDisplayName == null || !plainDisplayName.startsWith(LEGACY_NAME_PREFIX)) {
            return false;
        }
        if (plainLore == null) {
            return false;
        }
        for (String line : plainLore) {
            if (line != null && line.contains(LEGACY_LORE_MARKER)) {
                return true;
            }
        }
        return false;
    }
}
