package dev.fugu.playerux.onboarding;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;

/** Adventure message for the return digest: one line, clickable links only. */
final class ReturnDigestMessages {

    private ReturnDigestMessages() {}

    static Component build(List<ReturnDigestService.DigestLink> links) {
        Component line = Component.text("おかえりなさい！", NamedTextColor.GOLD);
        for (ReturnDigestService.DigestLink link : links) {
            String bracketed = "[" + link.label() + "]";
            Component clickable =
                    Component.text(bracketed, NamedTextColor.AQUA)
                            .clickEvent(ClickEvent.runCommand(link.command()))
                            .hoverEvent(
                                    HoverEvent.showText(
                                            Component.text(
                                                    "クリックで実行: " + link.command(),
                                                    NamedTextColor.WHITE)));
            line = line.append(Component.space()).append(clickable);
        }
        return line;
    }
}
