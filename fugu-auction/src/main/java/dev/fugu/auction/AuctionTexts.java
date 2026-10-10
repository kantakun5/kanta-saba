package dev.fugu.auction;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;

final class AuctionTexts {
    private AuctionTexts() {}

    static Component line(String body) {
        return Component.text("オークション ", NamedTextColor.GOLD)
                .append(Component.text(body, NamedTextColor.WHITE));
    }

    static Component announce(String body) {
        return line(body)
                .append(Component.space())
                .append(
                        Component.text("[参加]", NamedTextColor.GREEN)
                                .clickEvent(ClickEvent.runCommand("auction join"))
                                .hoverEvent(HoverEvent.showText(Component.text("/auction join"))));
    }

    static String bidReason(String code) {
        return switch (code) {
            case "seller" -> "出品者は入札できません";
            case "debounce" -> "連打は無視しました";
            case "min" -> "最低額以上だけ入札できます";
            case "low" -> "今の最高額より大きくしてください";
            case "closed" -> "入札は終わっています";
            default -> "入札できません";
        };
    }
}
