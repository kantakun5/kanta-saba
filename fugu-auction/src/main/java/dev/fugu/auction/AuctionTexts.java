package dev.fugu.auction;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Player-facing auction copy. Global lines wear a bold gold tag. Personal lines are white.
 * Names are yellow, amounts are bold white, the join control is aqua and underlined.
 *
 * <p>The join click runs {@code auction join} with no leading slash. Since 1.21.5 the client
 * strips one leading slash if present and sends the rest as an unsigned command, so both forms
 * reach the same command. This matches {@code FuguAiCommand}.
 */
final class AuctionTexts {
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
        int amount = stack == null ? 1 : Math.max(1, stack.getAmount());
        Component name = null;
        if (stack != null && stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasDisplayName()) {
                name = meta.displayName();
            }
        }
        if (name != null) {
            return name.decoration(TextDecoration.BOLD, false).append(white(" ×" + amount));
        }
        String key = stack == null ? "item.minecraft.air" : stack.getType().translationKey();
        return Component.translatable(key)
                .color(NamedTextColor.WHITE)
                .decoration(TextDecoration.BOLD, false)
                .append(white(" ×" + amount));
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
        return personalText("使い方: /auction sell <最低額> | join | cancel");
    }

    static String consoleOnly() {
        return "プレイヤー専用";
    }
}
