package dev.fugu.companion.fabric.client;

import java.nio.file.Path;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

/** Isolated so a missing tinyfd class does not keep the in-game picker from loading. */
final class TinyFdImageDialog {
    private TinyFdImageDialog() {}

    static Path choose(String defaultPath) {
        String start = defaultPath == null ? "" : defaultPath;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer patterns = stack.mallocPointer(5);
            patterns.put(stack.UTF8("*.png"));
            patterns.put(stack.UTF8("*.jpg"));
            patterns.put(stack.UTF8("*.jpeg"));
            patterns.put(stack.UTF8("*.gif"));
            patterns.put(stack.UTF8("*.webp"));
            patterns.flip();
            String chosen =
                    TinyFileDialogs.tinyfd_openFileDialog(
                            "送る画像を選ぶ", start, patterns, "画像", false);
            if (chosen == null || chosen.isBlank()) {
                return null;
            }
            int bar = chosen.indexOf('|');
            String first = (bar < 0 ? chosen : chosen.substring(0, bar)).trim();
            if (first.isEmpty()) {
                return null;
            }
            return Path.of(first);
        }
    }
}
