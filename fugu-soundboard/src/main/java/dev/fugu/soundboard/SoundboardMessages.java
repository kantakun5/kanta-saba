package dev.fugu.soundboard;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

final class SoundboardMessages {
    private SoundboardMessages() {}

    static Component guiTitle() {
        return line(SoundboardTexts.guiTitle(), NamedTextColor.WHITE);
    }

    static Component success(String text) {
        return line(text, NamedTextColor.GREEN);
    }

    static Component failure(String text) {
        return line(text, NamedTextColor.RED);
    }

    static Component warning(String text) {
        return line(text, NamedTextColor.YELLOW);
    }

    static Component info(String text) {
        return line(text, NamedTextColor.WHITE);
    }

    static Component gray(String text) {
        return line(text, NamedTextColor.GRAY);
    }

    static Component aqua(String text) {
        return line(text, NamedTextColor.AQUA);
    }

    static Component darkAqua(String text) {
        return line(text, NamedTextColor.DARK_AQUA);
    }

    static Component blankLine() {
        return line(" ", NamedTextColor.WHITE);
    }

    static Component itemName(String text) {
        return line(text, NamedTextColor.WHITE);
    }

    static Component hornLore(String displayName) {
        return line(SoundboardTexts.hornLore(displayName), NamedTextColor.YELLOW);
    }

    static Component marker() {
        return line(SoundboardTexts.assignedMarker(), NamedTextColor.GREEN);
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }
}
