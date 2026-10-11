package dev.fugu.media.bridge;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;

/** Click-to-load line. The command carries an id, never a CDN URL. */
public final class ImageChat {
    private ImageChat() {}

    public static String author(String raw) {
        if (raw == null) {
            return "Discord";
        }
        String cleaned = raw.replace('§', ' ').replace('\n', ' ').replace('\r', ' ').trim();
        if (cleaned.isEmpty()) {
            return "Discord";
        }
        if (cleaned.length() > 32) {
            cleaned = cleaned.substring(0, 32);
        }
        return cleaned;
    }

    public static String plain(String author, String id) {
        return "[画像] " + author(author) + " クリックで見る id=" + id;
    }

    public static Component component(String author, String id) {
        return Component.text(plain(author, id))
                .color(NamedTextColor.AQUA)
                .clickEvent(ClickEvent.runCommand("media show " + id))
                .hoverEvent(HoverEvent.showText(Component.text("検査済みの画像を自分の画面で開く（自動では開きません）")));
    }
}
