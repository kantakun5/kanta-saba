package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import dev.fugu.companion.fabric.media.ImageFolderList;
import dev.fugu.companion.fabric.media.UploadMessages;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * In-game image list. No OS window is required. A drop onto this screen uploads too.
 * Paths stay on this machine.
 */
public final class ImagePickScreen extends Screen
        implements HubMenuReturnGuard.LockAwareScreen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final String HINT = "クリックで送信。2MB超は自動圧縮。画像をドロップしても送れます";
    private static final String LOADING = "読み込み中…";
    private static final String EMPTY = "このフォルダに画像がありません";
    private static final String MISSING = "フォルダがありません";
    private static final String BAD_TYPE = "png / jpg / gif / webp だけ送れます";
    private static final String UNREADABLE = "ファイルを読めません";
    private static final String OS_OPENING = "OSのファイル選択を開いています…";
    private static final String OS_CANCELLED = "OSのファイル選択をキャンセルしました";
    private static final String OS_BUSY = "OSのファイル選択が開いたままです";
    private static final String OS_FAILED = "OSのファイル選択を開けませんでした";
    private static final String TIMEOUT = "読み込みがタイムアウトしました";
    private static final String CUT_SHORT = "読み込みを打ち切りました";
    private static final String CAPPED = "新しい順に500件まで表示しています";
    private static final String CLOUD = "クラウド上だけのファイルは送れません";
    private static final String RENDER_FAIL = "一覧を描画できません";
    private static final long LOAD_TIMEOUT_MS = 3_000L;

    private final Path gameDirectory;
    private final Consumer<Path> onChosen;
    private final Runnable onCancel;
    private final Consumer<String> onProblem;
    private final List<Button> folderButtons = new ArrayList<>();
    private List<ImageFolderList.Folder> folders = List.of();
    private List<ImageFolderList.Entry> entries = List.of();
    private Button osButton;
    private Button backToMenuBtn;
    private int selected;
    private int scroll;
    private int listTop = 48;
    private int loadTicket;
    private int osTicket;
    private int pickTicket;
    private long osStartedAt;
    private long loadStartedAt;
    private boolean opened;
    private boolean loading;
    private boolean loadTimedOut;
    private boolean checking;
    private boolean finished;
    private boolean osBusy;
    private boolean osTimedOut;
    private boolean renderFailed;
    private String status = "";

    public ImagePickScreen(
            Path gameDirectory,
            Consumer<Path> onChosen,
            Runnable onCancel,
            Consumer<String> onProblem) {
        super(Component.literal("送る画像を選ぶ"));
        this.gameDirectory = gameDirectory == null ? Path.of(".") : gameDirectory;
        this.onChosen = onChosen == null ? path -> {} : onChosen;
        this.onCancel = onCancel == null ? () -> {} : onCancel;
        this.onProblem = onProblem == null ? message -> {} : onProblem;
    }

    @Override
    public boolean fuguCanReturnToMenu() {
        return !osBusy && !checking;
    }

    @Override
    public String fuguReturnToMenuLockReason() {
        return fuguCanReturnToMenu() ? "" : "ファイル処理中はメニューへ戻れません";
    }

    @Override
    protected void init() {
        backToMenuBtn =
                addRenderableWidget(
                        HubBackButtons.create(
                                this,
                                new BackToMenuButtonMath.Rect(8, 2, 72, 18),
                                null,
                                this::cancelAndInvalidateForMenuExit));
        folderButtons.clear();
        int x = 8;
        int y = 22;
        int columns = Math.min(4, Math.max(1, folders.size()));
        int tabW = Math.min(140, Math.max(72, (width - 16) / columns));
        for (int i = 0; i < folders.size(); i++) {
            if (x > 8 && x + tabW > width - 8) {
                x = 8;
                y += 22;
            }
            int index = i;
            Button button =
                    Button.builder(tabLabel(i), pressed -> select(index))
                            .bounds(x, y, tabW - 4, 20)
                            .build();
            folderButtons.add(addRenderableWidget(button));
            x += tabW;
        }
        listTop = folders.isEmpty() ? 40 : y + 26;
        int closeW = 60;
        int closeX = Math.max(8, width - closeW - 8);
        int barY = Math.max(0, height - 28);
        addRenderableWidget(
                Button.builder(Component.literal("閉じる"), pressed -> onClose())
                        .bounds(closeX, barY, closeW, 20)
                        .build());
        int osW = Math.min(188, closeX - 12);
        if (OsImageDialog.available() && osW >= 96) {
            osButton =
                    addRenderableWidget(
                            Button.builder(Component.literal("OSのファイル選択を開く"), pressed -> openOs())
                                    .bounds(8, barY, osW, 20)
                                    .build());
            osButton.active = !osBusy;
        } else {
            osButton = null;
        }
        if (!opened) {
            opened = true;
            beginLoad();
        }
    }

    @Override
    public void tick() {
        if (backToMenuBtn != null) {
            boolean locked = !fuguCanReturnToMenu() || HubMenuReturnGuard.isRaidLocked();
            backToMenuBtn.active = !locked;
        }
        if (loading && !loadTimedOut && System.currentTimeMillis() - loadStartedAt >= LOAD_TIMEOUT_MS) {
            loadTimedOut = true;
            loading = false;
            loadTicket++;
            status = TIMEOUT;
        }
        if (!osBusy || osTimedOut) {
            return;
        }
        if (System.currentTimeMillis() - osStartedAt >= UploadMessages.PICK_TIMEOUT_MS) {
            osTimedOut = true;
            osBusy = false;
            osTicket++;
            if (osButton != null) {
                osButton.active = true;
            }
            problem(UploadMessages.PICK_TIMEOUT);
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        try {
            int max = maxScroll();
            if (scroll > max) {
                scroll = max;
            }
            if (width < 260) {
                int titleX = 84;
                graphics.text(
                        font,
                        trim(getTitle().getString(), Math.max(8, width - 8 - titleX)),
                        titleX,
                        6,
                        0xFFFFFFFF);
            } else {
                graphics.centeredText(font, getTitle(), width / 2, 6, 0xFFFFFFFF);
            }
            drawList(graphics, mouseX, mouseY);
            String line = status.isEmpty() && !loading ? HINT : status;
            int color = status.isEmpty() && !loading ? 0xFFDDDDDD : 0xFFFFCCAA;
            int textWidth = Math.max(0, width - 16);
            graphics.text(font, trim(line, textWidth), 8, Math.max(0, height - 46), color);
            super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            if (!renderFailed) {
                renderFailed = true;
                Throwable cause = t.getCause();
                LOG.warn(
                        "image list render failed: {} cause={}",
                        t.getClass().getSimpleName(),
                        cause == null ? "-" : cause.getClass().getSimpleName());
            }
            status = RENDER_FAIL;
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() != 0 || loading || checking || finished) {
            return false;
        }
        int index = rowAt(event.x(), event.y());
        if (index < 0 || index >= entries.size()) {
            return false;
        }
        pick(entries.get(index).path());
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        double delta = vertical != 0 ? vertical : horizontal;
        int max = maxScroll();
        if (max == 0 || delta == 0) {
            return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
        }
        int step = delta > 0 ? -3 : 3;
        scroll = Math.max(0, Math.min(max, scroll + step));
        return true;
    }

    @Override
    public void onFilesDrop(List<Path> files) {
        if (finished || checking || files == null || files.isEmpty()) {
            return;
        }
        Path image = null;
        for (Path path : files) {
            if (path != null && ImageFolderList.isImageName(fileName(path))) {
                image = path;
                break;
            }
        }
        if (image == null) {
            problem(BAD_TYPE);
            return;
        }
        pick(image);
    }

    @Override
    public void onClose() {
        if (!finished) {
            finished = true;
            onCancel.run();
        }
        super.onClose();
    }

    @Override
    public void removed() {
        cancelAndInvalidateForMenuExit();
        super.removed();
    }

    private void cancelAndInvalidateForMenuExit() {
        loadTicket++;
        osTicket++;
        pickTicket++;
        loading = false;
        checking = false;
        osBusy = false;
        if (!finished) {
            finished = true;
            onCancel.run();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void select(int index) {
        if (index < 0 || index >= folders.size() || finished) {
            return;
        }
        selected = index;
        for (int i = 0; i < folderButtons.size(); i++) {
            folderButtons.get(i).setMessage(tabLabel(i));
        }
        loadSelected();
    }

    private void beginLoad() {
        int ticket = ++loadTicket;
        entries = List.of();
        scroll = 0;
        loading = true;
        loadTimedOut = false;
        loadStartedAt = System.currentTimeMillis();
        status = LOADING;
        Thread thread =
                new Thread(
                        () -> {
                            List<ImageFolderList.Folder> loaded;
                            ImageFolderList.Listing listing;
                            try {
                                loaded = ImageFolderList.load(gameDirectory);
                                listing =
                                        loaded.isEmpty()
                                                ? new ImageFolderList.Listing(List.of(), true)
                                                : ImageFolderList.list(loaded.get(0).directory());
                            } catch (Throwable t) {
                                LOG.warn("image list failed: {}", t.getClass().getSimpleName());
                                loaded = List.of();
                                listing = new ImageFolderList.Listing(List.of(), false);
                            }
                            List<ImageFolderList.Folder> foldersResult = loaded;
                            ImageFolderList.Listing listed = listing;
                            minecraft.execute(
                                    () -> {
                                        if (finished || ticket != loadTicket) {
                                            return;
                                        }
                                        folders = foldersResult;
                                        selected = 0;
                                        rebuildWidgets();
                                        showListing(listed);
                                    });
                        },
                        "fugu-image-list");
        thread.setDaemon(true);
        thread.start();
    }

    private void loadSelected() {
        int ticket = ++loadTicket;
        ImageFolderList.Folder folder = folders.get(selected);
        entries = List.of();
        scroll = 0;
        loading = true;
        loadTimedOut = false;
        loadStartedAt = System.currentTimeMillis();
        status = LOADING;
        Thread thread =
                new Thread(
                        () -> {
                            ImageFolderList.Listing listing;
                            try {
                                listing = ImageFolderList.list(folder.directory());
                            } catch (Throwable t) {
                                LOG.warn("image list failed: {}", t.getClass().getSimpleName());
                                listing = new ImageFolderList.Listing(List.of(), false);
                            }
                            ImageFolderList.Listing listed = listing;
                            minecraft.execute(
                                    () -> {
                                        if (finished || ticket != loadTicket) {
                                            return;
                                        }
                                        showListing(listed);
                                    });
                        },
                        "fugu-image-list");
        thread.setDaemon(true);
        thread.start();
    }

    private void showListing(ImageFolderList.Listing listing) {
        entries = listing.entries();
        scroll = 0;
        loading = false;
        if (folders.isEmpty()) {
            status = "表示できるフォルダがありません";
        } else if (listing.missing()) {
            status = MISSING;
        } else if (entries.isEmpty() && listing.truncated()) {
            status = CUT_SHORT;
        } else if (entries.isEmpty()) {
            status = EMPTY;
        } else if (listing.truncated()) {
            status = CAPPED;
        } else {
            status = "";
        }
    }

    private void openOs() {
        if (!OsImageDialog.available() || osBusy || finished) {
            return;
        }
        osBusy = true;
        osTimedOut = false;
        osStartedAt = System.currentTimeMillis();
        if (osButton != null) {
            osButton.active = false;
        }
        status = OS_OPENING;
        int ticket = ++osTicket;
        Path start = folders.isEmpty() ? null : folders.get(selected).directory();
        Thread thread =
                new Thread(
                        () -> {
                            OsImageDialog.Choice choice;
                            try {
                                choice = OsImageDialog.choose(start);
                            } catch (Throwable t) {
                                LOG.warn("os file dialog failed: {}", t.getClass().getSimpleName());
                                choice = OsImageDialog.Choice.of(OsImageDialog.Status.FAILED);
                            }
                            OsImageDialog.Choice result = choice;
                            minecraft.execute(
                                    () -> {
                                        if (finished || ticket != osTicket) {
                                            return;
                                        }
                                        osBusy = false;
                                        if (osButton != null) {
                                            osButton.active = true;
                                        }
                                        switch (result.status()) {
                                            case OK -> pick(result.path());
                                            case BUSY -> status = OS_BUSY;
                                            case FAILED, UNAVAILABLE -> {
                                                LOG.warn("os file dialog unavailable");
                                                status = OS_FAILED;
                                            }
                                            default -> status = OS_CANCELLED;
                                        }
                                    });
                        },
                        "fugu-os-dialog");
        thread.setDaemon(true);
        thread.start();
    }

    private void pick(Path path) {
        if (finished || checking || path == null) {
            return;
        }
        if (!ImageFolderList.isImageName(fileName(path))) {
            problem(BAD_TYPE);
            return;
        }
        checking = true;
        int ticket = ++pickTicket;
        Thread thread =
                new Thread(
                        () -> {
                            String message = inspect(path);
                            minecraft.execute(
                                    () -> {
                                        if (finished || ticket != pickTicket) {
                                            return;
                                        }
                                        checking = false;
                                        if (message != null) {
                                            problem(message);
                                            return;
                                        }
                                        finished = true;
                                        onChosen.accept(path);
                                        super.onClose();
                                    });
                        },
                        "fugu-image-stat");
        thread.setDaemon(true);
        thread.start();
    }

    private static String inspect(Path path) {
        try {
            if (ImageFolderList.cloudOnlyFile(path)) {
                return CLOUD;
            }
            if (!Files.isRegularFile(path)) {
                return UNREADABLE;
            }
            return ImageFolderList.inputSizeProblem(Files.size(path));
        } catch (IOException ex) {
            return UNREADABLE;
        }
    }

    private void problem(String message) {
        status = message;
        onProblem.accept(message);
    }

    private void drawList(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int bottom = listBottom();
        graphics.fill(8, listTop - 2, width - 8, bottom, 0xC0101010);
        graphics.text(font, "ファイル名", 12, listTop, 0xFFB0B0B0);
        int dateW = font.width("0000/00/00 00:00");
        int sizeW = font.width("000.0 MB");
        int right = width - 18;
        graphics.text(font, "更新日時", right - dateW, listTop, 0xFFB0B0B0);
        graphics.text(font, "サイズ", right - dateW - 8 - sizeW, listTop, 0xFFB0B0B0);
        int top = rowsTop();
        int rowH = rowHeight();
        int visible = visibleRows();
        int hover = rowAt(mouseX, mouseY);
        int clipLeft = 8;
        int clipRight = width - 8;
        boolean clipped = false;
        if (clipRight > clipLeft && bottom > top) {
            graphics.enableScissor(clipLeft, top, clipRight, bottom);
            clipped = true;
        }
        try {
            for (int i = 0; i < visible; i++) {
                int index = scroll + i;
                if (index >= entries.size()) {
                    break;
                }
                ImageFolderList.Entry entry = entries.get(index);
                int rowY = top + i * rowH;
                if (index == hover) {
                    graphics.fill(8, rowY, width - 14, rowY + rowH - 1, 0x805A5A8A);
                } else if ((index & 1) == 1) {
                    graphics.fill(8, rowY, width - 14, rowY + rowH - 1, 0x40202020);
                }
                boolean huge = ImageFolderList.inputSizeProblem(entry.size()) != null;
                boolean compress = ImageFolderList.needsCompression(entry.size());
                int color = huge ? 0xFFFF8080 : compress ? 0xFFFFCC66 : 0xFFF2F2F2;
                int nameMax = Math.max(8, right - dateW - 8 - sizeW - 16);
                graphics.text(font, trim(entry.name(), nameMax), 12, rowY + 1, color);
                graphics.text(
                        font, ImageFolderList.formatSize(entry.size()), right - dateW - 8 - sizeW, rowY + 1, color);
                graphics.text(
                        font,
                        ImageFolderList.formatDate(entry.modifiedMillis()),
                        right - dateW,
                        rowY + 1,
                        0xFFCCCCCC);
            }
        } finally {
            if (clipped) {
                graphics.disableScissor();
            }
        }
        int max = maxScroll();
        if (max > 0 && visible > 0) {
            int trackH = Math.max(1, visible * rowH);
            int thumbH = Math.max(8, trackH * visible / Math.max(1, entries.size()));
            int travel = Math.max(1, trackH - thumbH);
            int thumbY = top + travel * scroll / max;
            graphics.fill(width - 12, top, width - 8, top + trackH, 0x80303030);
            graphics.fill(width - 12, thumbY, width - 8, thumbY + thumbH, 0xFFBBBBBB);
        }
    }

    private int rowAt(double mouseX, double mouseY) {
        int top = rowsTop();
        int bottom = listBottom();
        if (mouseY < top || mouseY >= bottom || mouseX < 8 || mouseX > width - 16) {
            return -1;
        }
        int rowH = rowHeight();
        if (rowH <= 0) {
            return -1;
        }
        int row = (int) ((mouseY - top) / rowH);
        if (row < 0 || row >= visibleRows()) {
            return -1;
        }
        int index = scroll + row;
        return index < entries.size() ? index : -1;
    }

    private int rowsTop() {
        return listTop + font.lineHeight + 3;
    }

    private int rowHeight() {
        return Math.max(1, font.lineHeight + 3);
    }

    private int listBottom() {
        return Math.max(listTop + font.lineHeight + 4, height - 50);
    }

    private int visibleRows() {
        int rowH = rowHeight();
        return Math.max(0, (listBottom() - rowsTop()) / rowH);
    }

    private int maxScroll() {
        return Math.max(0, entries.size() - visibleRows());
    }

    private Component tabLabel(int index) {
        String label = ImageFolderList.shortLabel(folders.get(index).label());
        if (index == selected) {
            return Component.literal("[" + label + "]");
        }
        return Component.literal(label);
    }

    private String trim(String text, int maxWidth) {
        if (text == null || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return ellipsis;
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }

    private static String fileName(Path path) {
        return path.getFileName() == null ? "" : path.getFileName().toString();
    }
}
