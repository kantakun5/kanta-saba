package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.media.ClipboardImageReader;
import java.nio.file.Path;
import java.util.function.Consumer;
import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import net.minecraft.client.Minecraft;

/** OS file dialog. The chosen path stays on this machine and is never sent to Paper. */
public final class LocalImagePicker {
    private LocalImagePicker() {}

    public static void choose(Minecraft client, Consumer<Path> chosen, Runnable cancelled) {
        ClipboardImageReader.ensureAwtClipboardAllowed();
        try {
            SwingUtilities.invokeLater(
                    () -> {
                        try {
                            JFileChooser chooser = new JFileChooser();
                            chooser.setDialogTitle("送る画像を選ぶ");
                            chooser.setAcceptAllFileFilterUsed(false);
                            chooser.setFileFilter(
                                    new FileNameExtensionFilter(
                                            "png, jpg, gif, webp", "png", "jpg", "jpeg", "gif", "webp"));
                            int result = chooser.showOpenDialog(null);
                            Path path =
                                    result == JFileChooser.APPROVE_OPTION && chooser.getSelectedFile() != null
                                            ? chooser.getSelectedFile().toPath()
                                            : null;
                            client.execute(
                                    () -> {
                                        if (path == null) {
                                            cancelled.run();
                                        } else {
                                            chosen.accept(path);
                                        }
                                    });
                        } catch (Throwable t) {
                            client.execute(cancelled);
                        }
                    });
        } catch (Throwable t) {
            client.execute(cancelled);
        }
    }
}
