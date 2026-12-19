package dev.fugu.auction;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Player-facing auction copy. Global lines wear a bold gold tag. Personal lines are white.
 * Names are yellow, amounts are bold white, the join control is aqua and underlined.
 *
 * <p>The join click runs {@code auction join} with no leading slash. Since 1.21.5 the client
 * strips one leading slash if present and sends the rest as an unsigned command, so both forms
 * reach the same command. This matches {@code FuguAiCommand}.
 */
final class AuctionTexts {
    private static final NamespacedKey TRUE_LEVEL_KEY =
            NamespacedKey.fromString("fugu:enchant_true_level");
    private static final NamespacedKey TRUE_KEY_KEY =
            NamespacedKey.fromString("fugu:enchant_true_key");
    private static final NamespacedKey GACHA_PRIZE_KEY =
            NamespacedKey.fromString("fugu:gacha_prize");
    private static final String TRUE_PREFIX = "enchant_true_";

    record ItemInspection(
            Material material,
            int amount,
            Component displayName,
            Map<String, Integer> enchants,
            int remainingDurability,
            int maxDurability,
            boolean gachaPrize) {}

    private AuctionTexts() {}

    static Component personalText(String text) {
        return white(text);
    }

    static Component white(String text) {
        return Component.text(text == null ? "" : text, NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false);
    }

    static Component who(String name) {
        return Component.text(name == null ? "" : name, NamedTextColor.YELLOW).decoration(TextDecoration.BOLD, false);
    }

    static Component coins(String formatted) {
        return Component.text(formatted == null ? "" : formatted, NamedTextColor.WHITE, TextDecoration.BOLD);
    }

    static Component global(Component body) {
        return Component.text("[オークション] ", NamedTextColor.GOLD, TextDecoration.BOLD).append(body);
    }

    static Component item(ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR) {
            int amount = stack == null ? 1 : Math.max(1, stack.getAmount());
            return Component.translatable("item.minecraft.air")
                    .color(NamedTextColor.WHITE)
                    .decoration(TextDecoration.BOLD, false)
                    .append(white(" ×" + amount));
        }
        return itemFromInspection(inspect(stack));
    }

    static Component itemFromInspection(ItemInspection info) {
        if (info == null || info.material() == null || info.material() == Material.AIR) {
            int amount = info == null ? 1 : Math.max(1, info.amount());
            return Component.translatable("item.minecraft.air")
                    .color(NamedTextColor.WHITE)
                    .decoration(TextDecoration.BOLD, false)
                    .append(white(" ×" + amount));
        }
        Component label;
        if (info.displayName() != null) {
            label =
                    white("\"")
                            .append(info.displayName().decoration(TextDecoration.BOLD, false))
                            .append(white("\" (" + info.material().name() + ") ×" + info.amount()));
        } else {
            label =
                    Component.translatable(safeTranslationKey(info.material()))
                            .color(NamedTextColor.WHITE)
                            .decoration(TextDecoration.BOLD, false)
                            .append(white(" ×" + info.amount()));
        }
        if (info.gachaPrize()) {
            label =
                    label.append(
                            Component.text(" [ガチャ景品]", NamedTextColor.GOLD)
                                    .decoration(TextDecoration.BOLD, false));
        }
        return label;
    }

    static Component itemComponent(ItemStack stack) {
        return item(stack).hoverEvent(HoverEvent.showText(itemHoverDetail(stack)));
    }

    static Component itemComponentFromInspection(ItemInspection info) {
        return itemFromInspection(info)
                .hoverEvent(HoverEvent.showText(Component.join(JoinConfiguration.newlines(), itemDetailLines(info))));
    }

    static Component itemHoverDetail(ItemStack stack) {
        List<Component> lines = itemDetailLines(inspect(stack));
        return Component.join(JoinConfiguration.newlines(), lines);
    }

    static ItemInspection inspectParts(
            Material material,
            int amount,
            Component displayName,
            Map<String, Integer> baseFullKeyEnchants,
            PersistentDataContainerView pdc,
            int remainingDurability,
            int maxDurability) {
        Material mat = material == null ? Material.AIR : material;
        Map<String, Integer> trueEnchants = resolveTrueEnchants(baseFullKeyEnchants, pdc);
        return new ItemInspection(
                mat,
                Math.max(1, amount),
                displayName,
                trueEnchants,
                remainingDurability,
                maxDurability,
                hasGachaPrize(pdc));
    }

    static List<Component> itemInfoLines(ItemStack stack) {
        return itemDetailLines(inspect(stack));
    }

    static List<Component> itemDetailLines(ItemInspection info) {
        List<Component> lines = new ArrayList<>();
        lines.add(
                Component.text("実素材: " + info.material().name(), NamedTextColor.GRAY)
                        .decoration(TextDecoration.BOLD, false));
        if (info.displayName() != null) {
            lines.add(
                    Component.text("表示名: ", NamedTextColor.GRAY)
                            .append(info.displayName())
                            .decoration(TextDecoration.BOLD, false));
        }
        if (!info.enchants().isEmpty()) {
            lines.add(
                    Component.text("エンチャント:", NamedTextColor.AQUA)
                            .decoration(TextDecoration.BOLD, false));
            for (Map.Entry<String, Integer> entry : info.enchants().entrySet()) {
                lines.add(
                        Component.text(
                                        "  " + entry.getKey() + " Lv" + entry.getValue(),
                                        NamedTextColor.AQUA)
                                .decoration(TextDecoration.BOLD, false));
            }
        }
        if (info.maxDurability() > 0) {
            lines.add(
                    Component.text(
                                    "耐久: "
                                            + info.remainingDurability()
                                            + "/"
                                            + info.maxDurability(),
                                    NamedTextColor.YELLOW)
                            .decoration(TextDecoration.BOLD, false));
        }
        if (info.gachaPrize()) {
            lines.add(
                    Component.text("[ガチャ景品・査定ボーナス対象外]", NamedTextColor.GOLD)
                            .decoration(TextDecoration.BOLD, false));
        }
        return lines;
    }

    static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    private static String safeTranslationKey(Material material) {
        if (isAir(material)) {
            return "item.minecraft.air";
        }
        try {
            return material.translationKey();
        } catch (Throwable ignored) {
            return "item.minecraft." + material.name().toLowerCase(Locale.ROOT);
        }
    }

    static ItemInspection inspect(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return new ItemInspection(
                    Material.AIR, 1, null, Map.of(), -1, -1, false);
        }
        Material material = stack.getType();
        int amount = Math.max(1, stack.getAmount());
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        Component displayName = (meta != null && meta.hasDisplayName()) ? meta.displayName() : null;
        Map<String, Integer> baseEnchants = new LinkedHashMap<>();
        if (meta != null) {
            mergeEnchants(baseEnchants, meta.getEnchants());
            if (meta instanceof EnchantmentStorageMeta storage) {
                mergeEnchants(baseEnchants, storage.getStoredEnchants());
            }
        }
        PersistentDataContainerView pdc = meta == null ? null : meta.getPersistentDataContainer();
        Map<String, Integer> trueEnchants = resolveTrueEnchants(baseEnchants, pdc);
        int remaining = -1;
        int max = -1;
        if (meta instanceof Damageable dmg) {
            int resolvedMax = resolveMaxDamage(material, dmg);
            if (resolvedMax > 0) {
                int damage = dmg.hasDamage() ? Math.max(0, dmg.getDamage()) : 0;
                max = resolvedMax;
                remaining = Math.max(0, max - damage);
            }
        }
        boolean gachaPrize = hasGachaPrize(pdc);
        return new ItemInspection(
                material, amount, displayName, trueEnchants, remaining, max, gachaPrize);
    }

    private static void mergeEnchants(Map<String, Integer> out, Map<Enchantment, Integer> src) {
        if (src == null || src.isEmpty()) {
            return;
        }
        for (Map.Entry<Enchantment, Integer> e : src.entrySet()) {
            Enchantment enchant = e.getKey();
            Integer level = e.getValue();
            if (enchant == null || enchant.getKey() == null || level == null || level <= 0) {
                continue;
            }
            NamespacedKey nk = enchant.getKey();
            String fullKey = nk.toString();
            out.merge(fullKey, level, Math::max);
        }
    }

    static Map<String, Integer> resolveTrueEnchants(
            Map<String, Integer> baseFullKeyEnchants, PersistentDataContainerView pdc) {
        Map<String, Integer> resolved = new LinkedHashMap<>();
        if (baseFullKeyEnchants == null || baseFullKeyEnchants.isEmpty()) {
            return resolved;
        }
        String legacyKey = null;
        int legacyLevel = 0;
        if (pdc != null
                && TRUE_KEY_KEY != null
                && TRUE_LEVEL_KEY != null
                && pdc.has(TRUE_KEY_KEY, PersistentDataType.STRING)
                && pdc.has(TRUE_LEVEL_KEY, PersistentDataType.INTEGER)) {
            String lk = pdc.get(TRUE_KEY_KEY, PersistentDataType.STRING);
            Integer ll = pdc.get(TRUE_LEVEL_KEY, PersistentDataType.INTEGER);
            if (lk != null && !lk.isBlank() && ll != null && ll > 0) {
                legacyKey = lk;
                legacyLevel = ll;
            }
        }
        for (Map.Entry<String, Integer> e : baseFullKeyEnchants.entrySet()) {
            String rawKey = e.getKey();
            if (rawKey == null || rawKey.isBlank() || e.getValue() == null || e.getValue() <= 0) {
                continue;
            }
            int level = e.getValue();
            if (pdc != null) {
                NamespacedKey perKey = perEnchantKey(rawKey);
                if (perKey != null && pdc.has(perKey, PersistentDataType.INTEGER)) {
                    Integer trueLv = pdc.get(perKey, PersistentDataType.INTEGER);
                    if (trueLv != null && trueLv > 0) {
                        level = Math.max(level, trueLv);
                    }
                }
                if (legacyLevel > 0 && enchantKeyMatches(rawKey, legacyKey)) {
                    level = Math.max(level, legacyLevel);
                }
            }
            resolved.merge(displayEnchantKey(rawKey), level, Math::max);
        }
        return resolved;
    }

    static boolean hasGachaPrize(PersistentDataContainerView pdc) {
        if (pdc == null || GACHA_PRIZE_KEY == null) {
            return false;
        }
        if (pdc.has(GACHA_PRIZE_KEY, PersistentDataType.BYTE)) {
            Byte val = pdc.get(GACHA_PRIZE_KEY, PersistentDataType.BYTE);
            return val == null || val != 0;
        }
        return pdc.has(GACHA_PRIZE_KEY) || pdc.getKeys().contains(GACHA_PRIZE_KEY);
    }

    private static NamespacedKey perEnchantKey(String rawKey) {
        int colon = rawKey.indexOf(':');
        String bare = (colon >= 0 ? rawKey.substring(colon + 1) : rawKey).toLowerCase(Locale.ROOT);
        if (bare.isEmpty()) {
            return null;
        }
        StringBuilder safe = new StringBuilder(TRUE_PREFIX);
        for (int i = 0; i < bare.length(); i++) {
            char c = bare.charAt(i);
            safe.append(Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-' ? c : '_');
        }
        return NamespacedKey.fromString("fugu:" + safe);
    }

    private static boolean enchantKeyMatches(String rawKey, String storedKey) {
        String left = normalizeBareEnchantKey(rawKey);
        String right = normalizeBareEnchantKey(storedKey);
        return !left.isEmpty() && left.equals(right);
    }

    private static String normalizeBareEnchantKey(String key) {
        if (key == null) {
            return "";
        }
        String trimmed = key.trim();
        int colon = trimmed.indexOf(':');
        String bare = colon >= 0 ? trimmed.substring(colon + 1).trim() : trimmed;
        return bare.toLowerCase(Locale.ROOT);
    }

    private static String displayEnchantKey(String rawKey) {
        int colon = rawKey.indexOf(':');
        if (colon >= 0 && "minecraft".equalsIgnoreCase(rawKey.substring(0, colon))) {
            return rawKey.substring(colon + 1);
        }
        return rawKey;
    }

    private static int resolveMaxDamage(Material material, Damageable dmg) {
        if (dmg.hasMaxDamage()) {
            return Math.max(1, dmg.getMaxDamage());
        }
        if (material != null) {
            try {
                Integer max = material.getDefaultData(DataComponentTypes.MAX_DAMAGE);
                if (max != null && max > 0) {
                    return max;
                }
            } catch (Throwable ignored) {
                // Offline unit tests without Paper registry initialization fall back to getMaxDurability().
            }
            try {
                short legacy = material.getMaxDurability();
                if (legacy > 0) {
                    return legacy;
                }
            } catch (Throwable ignored) {
                // Offline unit tests without Paper registry initialization.
            }
        }
        return 0;
    }

    static Component joinButton() {
        return Component.text("[参加する]", NamedTextColor.AQUA)
                .decorate(TextDecoration.UNDERLINED)
                .decoration(TextDecoration.BOLD, false)
                .clickEvent(ClickEvent.runCommand("auction join"))
                .hoverEvent(HoverEvent.showText(white("クリックで参加。開始後は半角数字で入札")));
    }

    static Component announced(String seller, Component item, String minCoins) {
        return global(
                who(seller)
                        .append(white(" が出品："))
                        .append(item)
                        .append(white("（最低 "))
                        .append(coins(minCoins))
                        .append(white("）")));
    }

    static Component announceStart(String lead) {
        return global(white(lead + "後に入札開始 ").append(joinButton()));
    }

    static Component joined(String name, int count) {
        return global(who(name).append(white(" が参加（" + count + "人）")));
    }

    static Component personalJoined() {
        return personalText("参加しました。開始後、半角数字（例 25）で入札");
    }

    static Component biddingStarted(String clock) {
        return global(white("入札開始（残り " + clock + "）。参加者は半角数字（例 25）で入札"));
    }

    static Component high(String name, String bidCoins, String clock, boolean extended, long extendSec) {
        Component line =
                who(name)
                        .append(white(" が"))
                        .append(coins(bidCoins))
                        .append(white("で最高値（残り " + clock + "）"));
        if (extended) {
            line = line.append(white(" +" + extendSec + "秒延長"));
        }
        return global(line);
    }

    static Component remain(String head, String highCoins, String highName) {
        Component body = white(head + "。最高 ");
        if (highCoins == null) {
            body = body.append(white("なし"));
        } else {
            body = body.append(coins(highCoins)).append(white("（")).append(who(highName)).append(white("）"));
        }
        return global(body);
    }

    static Component won(String winner, Component item, String bidCoins) {
        return global(
                white("落札 ")
                        .append(who(winner))
                        .append(white(" ／ "))
                        .append(item)
                        .append(white(" ／ "))
                        .append(coins(bidCoins)));
    }

    static Component tax(String taxCoins, int percent, String seller, String netCoins) {
        return global(
                white("税 ")
                        .append(coins(taxCoins))
                        .append(white("（" + percent + "%）→ 出品者 "))
                        .append(who(seller))
                        .append(white(" へ "))
                        .append(coins(netCoins))
                        .append(Component.newline())
                        .append(white(AuctionLogic.TAX_DESTINATION)));
    }

    static Component delivered(Component item) {
        return item.append(white(" をインベントリに入れました"));
    }

    static Component inventoryFull() {
        return personalText("持ち物がいっぱい。次回ログインで受け取れます");
    }

    static Component noBid(Component item, String seller) {
        return global(white("入札なし。").append(item).append(white(" は ")).append(who(seller)).append(white(" に返却")));
    }

    static Component restarted() {
        return global(white("再起動で中止。入札は全額戻しました"));
    }

    static Component personalRestarted() {
        return personalText("再起動で中止。入札は全額戻しました");
    }

    static Component personalCancelled() {
        return personalText("出品が中止されました。入札は全額戻しました");
    }

    static Component cancelled(String seller) {
        return global(who(seller).append(white(" が出品を取り消しました")));
    }

    static Component outbid(String name, String returnedCoins) {
        return who(name).append(white(" に抜かれました。")).append(coins(returnedCoins)).append(white("を残高に戻しました"));
    }

    static Component outsider() {
        return personalText("入札は参加者だけです（参加は締め切りました）");
    }

    static Component badFormat() {
        return personalText("半角数字だけで入札（例 25）");
    }

    static Component overMax(String maxCoins) {
        return white("上限は ").append(coins(maxCoins));
    }

    static Component belowMin(String minCoins) {
        return coins(minCoins).append(white("以上で入札してください"));
    }

    static Component notHigher(String highCoins) {
        return white("最高 ").append(coins(highCoins)).append(white("より大きい数で"));
    }

    static Component sellerBid() {
        return personalText("出品者は入札できません");
    }

    static Component debounced() {
        return personalText("連打は無視しました");
    }

    static Component broke(String balanceCoins) {
        if (balanceCoins == null || balanceCoins.isBlank()) {
            return personalText("残高不足");
        }
        return white("残高不足（残高 ").append(coins(balanceCoins)).append(white("）"));
    }

    static Component inProgress(Component item, String clock) {
        return white("オークション進行中：").append(item).append(white("（残り " + clock + "）"));
    }

    static Component coreDown() {
        return personalText("いまは使えません。少し待ってからもう一度");
    }

    static Component statusBidding(Component item, String minNumber, String highCoins, String highName, String clock) {
        Component line = white("入札中 ").append(item).append(white("｜最低 ")).append(coins(minNumber)).append(white("｜最高 "));
        if (highCoins == null) {
            line = line.append(white("なし"));
        } else {
            line = line.append(coins(highCoins)).append(white("（")).append(who(highName)).append(white("）"));
        }
        return line.append(white("｜残り " + clock));
    }

    static Component statusAnnounce(Component item, String minNumber, String clock) {
        return white("告知中 ")
                .append(item)
                .append(white("｜最低 "))
                .append(coins(minNumber))
                .append(white("｜開始まで " + clock));
    }

    static Component statusSettling(Component item) {
        return white("精算中 ").append(item);
    }

    static Component joinClosed(String clock) {
        return personalText("入札中（残り " + clock + "）。参加は締め切りました");
    }

    static Component bossBar(String clock, String highCoins, String highName) {
        Component line = white("残り " + clock + " ｜ 最高 ");
        if (highCoins == null) {
            return line.append(white("なし"));
        }
        return line.append(coins(highCoins)).append(white("（")).append(who(highName)).append(white("）"));
    }

    static Component actionLead(String highCoins) {
        return white("最高 ").append(coins(highCoins)).append(white("（あなた）"));
    }

    static Component brokenStore() {
        return personalText("出品データを読めないので止めました");
    }

    static Component recovering() {
        return personalText("起動復旧中です。少し待ってからもう一度");
    }

    static Component cancelling() {
        return personalText("前回のオークションを取り消し中です。少し待ってからもう一度");
    }

    static Component deadAction() {
        return personalText("死亡中はオークション操作ができません");
    }

    static Component sellNotInteger() {
        return personalText("最低額は半角数字です（例 10）");
    }

    static Component cannotBid() {
        return personalText("入札できません");
    }

    static Component noItem() {
        return personalText("手に出すアイテムがありません");
    }

    static Component noListing() {
        return personalText("参加できるオークションがありません");
    }

    static Component sellerCannotJoin() {
        return personalText("出品者は参加できません");
    }

    static Component biddingOver() {
        return personalText("入札は終わっています");
    }

    static Component alreadyJoined() {
        return personalText("参加済みです");
    }

    static Component cannotCancel() {
        return personalText("キャンセルできません");
    }

    static Component cancelClosed() {
        return personalText("入札開始後はキャンセルできません");
    }

    static Component busy() {
        return personalText("処理中です");
    }

    static Component itemNotReturned() {
        return personalText("アイテムを戻せませんでした");
    }

    static Component idleStatus() {
        return personalText("進行中の出品はありません。/auction sell <最低額>");
    }

    static Component stillBidding() {
        return personalText("入札中です。半角数字（例 25）で入札");
    }

    static Component claimed(int count) {
        return personalText("未受取のオークション品を " + count + " 個受け取りました");
    }

    static Component releasePreviousFailed() {
        return personalText("前の入札を戻せませんでした");
    }

    static Component noPermission() {
        return personalText("権限がありません");
    }

    static Component usageSell() {
        return personalText("使い方: /auction sell <最低額>");
    }

    static Component usage() {
        return personalText("使い方: /auction sell <最低額> | join | cancel | info");
    }

    static String consoleOnly() {
        return "プレイヤー専用";
    }
}
