package dev.fugu.companion.fabric.client.jukebox;

import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.EqBand;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.NotionPalette;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EqPolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Notion White 4-tab Jukebox Settings & Control Screen (Requirements 1, 2, 3, 8, 12, 17).
 * Tabs: 再生・ライブラリ | アルバム | イコライザー | 設定・周囲.
 */
public final class JukeboxSettingsScreen extends Screen {
    private static final String[] TAB_NAMES = {"再生・ライブラリ", "アルバム", "イコライザー", "設定・周囲"};
    private static final String[] BAND_LABELS = {"32", "64", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"};

    private final String instanceId;
    private final boolean isOwner;
    private int activeTab;

    // Shared layout geometry
    private int px;
    private int py;
    private int pw;
    private int ph;
    private int bodyY;
    private int bodyH;

    // Tab 0 (Library) state
    private EditBox urlBox;
    private int libraryScroll;

    // Tab 1 (Album) state
    private EditBox albumNameBox;
    private String selectedAlbumId = "";
    private int albumListScroll;
    private int albumTrackScroll;
    private boolean showingAddTrackPicker;

    // Tab 2 (EQ) state
    private boolean editingOthersEq;
    private int selectedBandIndex;
    private int draggingBand = -1; // 0..9 for bands, 10 for preamp
    private int profileChipScroll;
    private EditBox profileNameBox;

    // Tab 3 (Settings & Nearby) state
    private int draggingVolumeSlider = -1; // 0 = own, 1 = others
    private int nearbyScroll;

    public JukeboxSettingsScreen(String instanceId, boolean isOwner, String initialTab) {
        super(Component.literal("Fugu Jukebox"));
        this.instanceId = instanceId == null ? "" : instanceId;
        this.isOwner = isOwner;
        this.activeTab = parseTab(initialTab);
    }

    public static int parseTab(String tab) {
        if (tab == null) {
            return 0;
        }
        return switch (tab.trim().toLowerCase(Locale.ROOT)) {
            case "library" -> 0;
            case "album", "albums" -> 1;
            case "eq", "equalizer" -> 2;
            case "settings", "nearby" -> 3;
            default -> 0;
        };
    }

    @Override
    protected void init() {
        super.init();
        pw = Math.min(460, Math.max(320, width - 20));
        ph = Math.min(300, Math.max(220, height - 20));
        px = (width - pw) / 2;
        py = (height - ph) / 2;
        bodyY = py + 52;
        bodyH = ph - 60;
        rebuildTabWidgets();
        if (activeTab == 0 || activeTab == 1) {
            JukeboxNetworking.sendRequestLibrary(JukeboxClientMod.state().library().page());
        }
    }

    private void switchTab(int tab) {
        if (tab < 0 || tab >= TAB_NAMES.length || tab == activeTab) {
            return;
        }
        activeTab = tab;
        draggingBand = -1;
        draggingVolumeSlider = -1;
        rebuildTabWidgets();
        if (activeTab == 0 || activeTab == 1) {
            JukeboxNetworking.sendRequestLibrary(JukeboxClientMod.state().library().page());
        }
    }

    private void rebuildTabWidgets() {
        clearWidgets();
        urlBox = null;
        albumNameBox = null;
        profileNameBox = null;

        // Close button top-right
        addRenderableWidget(
                Button.builder(Component.literal("✕"), b -> onClose())
                        .bounds(px + pw - 26, py + 7, 18, 16)
                        .build());

        if (activeTab == 0) {
            int boxW = pw - 146;
            urlBox = new EditBox(font, px + 10, bodyY + 4, boxW, 18, Component.literal("URL"));
            urlBox.setMaxLength(1024);
            urlBox.setHint(Component.literal("YouTube / 音楽 URL を貼り付け…"));
            addRenderableWidget(urlBox);

            addRenderableWidget(
                    Button.builder(Component.literal("単曲追加"), b -> submitIngest(false))
                            .bounds(px + 14 + boxW, bodyY + 4, 58, 18)
                            .build());
            addRenderableWidget(
                    Button.builder(Component.literal("リスト追加"), b -> submitIngest(true))
                            .bounds(px + 76 + boxW, bodyY + 4, 60, 18)
                            .build());

            int ctrlY = bodyY + 28;
            addRenderableWidget(
                    Button.builder(Component.literal("⏮"), b -> JukeboxNetworking.sendControl(instanceId, "PREV", -1L))
                            .bounds(px + 10, ctrlY, 24, 18)
                            .build());
            addRenderableWidget(
                    Button.builder(Component.literal("⏯ 再生/一時停止"), b -> JukeboxNetworking.sendControl(instanceId, "PLAY_PAUSE", -1L))
                            .bounds(px + 38, ctrlY, 92, 18)
                            .build());
            addRenderableWidget(
                    Button.builder(Component.literal("⏹ 停止"), b -> JukeboxNetworking.sendControl(instanceId, "STOP", -1L))
                            .bounds(px + 134, ctrlY, 46, 18)
                            .build());
            addRenderableWidget(
                    Button.builder(Component.literal("⏭"), b -> JukeboxNetworking.sendControl(instanceId, "NEXT", -1L))
                            .bounds(px + 184, ctrlY, 24, 18)
                            .build());
            addRenderableWidget(
                    Button.builder(Component.literal("更新"), b -> JukeboxNetworking.sendRequestLibrary(JukeboxClientMod.state().library().page()))
                            .bounds(px + pw - 48, ctrlY, 38, 18)
                            .build());
        } else if (activeTab == 1) {
            int boxW = pw - 168;
            albumNameBox = new EditBox(font, px + 10, bodyY + 4, boxW, 18, Component.literal("アルバム名"));
            albumNameBox.setMaxLength(64);
            albumNameBox.setHint(Component.literal("新しいアルバム名 / 改名…"));
            addRenderableWidget(albumNameBox);

            addRenderableWidget(
                    Button.builder(Component.literal("作成"), b -> createAlbum())
                            .bounds(px + 14 + boxW, bodyY + 4, 44, 18)
                            .build());
            addRenderableWidget(
                    Button.builder(Component.literal("改名"), b -> renameSelectedAlbum())
                            .bounds(px + 62 + boxW, bodyY + 4, 44, 18)
                            .build());
            addRenderableWidget(
                    Button.builder(
                                    Component.literal(showingAddTrackPicker ? "曲一覧へ" : "+ 曲追加"),
                                    b -> {
                                        showingAddTrackPicker = !showingAddTrackPicker;
                                        rebuildTabWidgets();
                                    })
                            .bounds(px + 110 + boxW, bodyY + 4, 48, 18)
                            .build());
        } else if (activeTab == 2) {
            int rowY = bodyY + 24;
            profileNameBox = new EditBox(font, px + pw - 148, rowY, 84, 16, Component.literal("名前"));
            profileNameBox.setMaxLength(40);
            profileNameBox.setHint(Component.literal("プロファイル名"));
            addRenderableWidget(profileNameBox);
            addRenderableWidget(
                    Button.builder(Component.literal("改名"), b -> renameActiveEqProfile())
                            .bounds(px + pw - 60, rowY, 50, 16)
                            .build());
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        // Soft dim behind Notion white card
        g.fill(0, 0, width, height, 0x55000000);
        NotionDraw.drawCard(g, px, py, pw, ph, NotionPalette.CARD_RADIUS, NotionPalette.CANVAS, NotionPalette.HAIRLINE);

        // Header
        g.text(font, "♪ Fugu Jukebox", px + 12, py + 10, NotionPalette.INK, false);
        String roleBadge = isOwner ? "所有者" : "ゲスト聴取";
        int roleW = font.width(roleBadge) + 10;
        NotionDraw.drawPill(
                g,
                font,
                px + pw - 34 - roleW,
                py + 8,
                roleW,
                14,
                roleBadge,
                isOwner ? NotionPalette.SKY_TINT : NotionPalette.CARD,
                NotionPalette.HAIRLINE,
                isOwnColor());

        // 4 Notion Tabs
        int tabW = (pw - 24 - 12) / TAB_NAMES.length;
        int tabY = py + 28;
        for (int i = 0; i < TAB_NAMES.length; i++) {
            int tx = px + 12 + i * (tabW + 4);
            boolean active = i == activeTab;
            NotionDraw.drawPill(
                    g,
                    font,
                    tx,
                    tabY,
                    tabW,
                    18,
                    TAB_NAMES[i],
                    active ? NotionPalette.SKY_TINT : NotionPalette.CARD,
                    active ? NotionPalette.ACCENT_BLUE : NotionPalette.HAIRLINE,
                    active ? NotionPalette.ACCENT_BLUE : NotionPalette.INK);
        }
        // Divider hairline
        g.fill(px + 8, py + 49, px + pw - 8, py + 50, NotionPalette.HAIRLINE);

        switch (activeTab) {
            case 0 -> renderLibraryTab(g, mouseX, mouseY);
            case 1 -> renderAlbumTab(g, mouseX, mouseY);
            case 2 -> renderEqTab(g, mouseX, mouseY);
            case 3 -> renderSettingsNearbyTab(g, mouseX, mouseY);
            default -> {}
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private int isOwnColor() {
        return isOwner ? NotionPalette.ACCENT_BLUE : NotionPalette.MUTED;
    }

    // ======================== TAB 0: LIBRARY ========================

    private void renderLibraryTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        JukeboxClientState state = JukeboxClientMod.state();
        // Live ingest status badge
        JukeboxClientState.IngestStatus st = state.ingestStatus();
        if (st != null && !"IDLE".equalsIgnoreCase(st.state()) && !st.state().isBlank()) {
            int stColor =
                    switch (st.state().toUpperCase(Locale.ROOT)) {
                        case "DONE" -> NotionPalette.SUCCESS;
                        case "ERROR" -> NotionPalette.DANGER;
                        default -> NotionPalette.ACCENT_BLUE;
                    };
            String text = st.state() + (st.trackTitle().isBlank() ? "" : ": " + st.trackTitle())
                    + (st.message().isBlank() ? "" : " — " + st.message());
            NotionDraw.drawPill(
                    g, font, px + 214, bodyY + 28, pw - 266, 18, text, NotionPalette.CARD, stColor, stColor);
        }

        int listX = px + 10;
        int listY = bodyY + 52;
        int listW = pw - 20;
        int listH = bodyH - 72;
        NotionDraw.drawCard(g, listX, listY, listW, listH, 8, NotionPalette.CARD, NotionPalette.HAIRLINE);

        JukeboxClientState.LibrarySnapshot lib = state.library();
        List<TrackMeta> tracks = lib.tracks();
        int rowH = 30;
        int visibleRows = Math.max(1, (listH - 8) / rowH);
        int maxScroll = Math.max(0, tracks.size() - visibleRows);
        libraryScroll = Math.max(0, Math.min(maxScroll, libraryScroll));

        if (tracks.isEmpty()) {
            g.centeredText(
                    font,
                    Component.literal("曲がありません。上のURL欄から追加してください"),
                    listX + listW / 2,
                    listY + listH / 2 - 4,
                    NotionPalette.MUTED);
        } else {
            g.enableScissor(listX + 2, listY + 2, listX + listW - 2, listY + listH - 2);
            try {
                for (int i = 0; i < visibleRows; i++) {
                    int idx = libraryScroll + i;
                    if (idx >= tracks.size()) {
                        break;
                    }
                    TrackMeta t = tracks.get(idx);
                    int ry = listY + 4 + i * rowH;
                    boolean hover = mouseX >= listX + 4 && mouseX <= listX + listW - 4 && mouseY >= ry && mouseY < ry + rowH - 2;
                    if (hover) {
                        g.fill(listX + 4, ry, listX + listW - 4, ry + rowH - 2, NotionPalette.SKY_TINT);
                    } else if (i > 0) {
                        g.fill(listX + 8, ry - 1, listX + listW - 8, ry, NotionPalette.HAIRLINE);
                    }
                    Identifier cov = JukeboxClientMod.coverCache().getOrLoad(t.coverHash());
                    NotionDraw.drawCover(g, font, cov, listX + 8, ry + 3, 22);

                    int btnPlayX = listX + listW - 102;
                    int btnCoverX = listX + listW - 56;
                    int textMaxW = Math.max(40, btnPlayX - (listX + 38));
                    g.text(font, NotionDraw.trim(font, t.title(), textMaxW), listX + 36, ry + 4, NotionPalette.INK, false);
                    String sub = (t.artist().isBlank() ? "Unknown" : t.artist()) + " · " + NotionDraw.formatDuration(t.durationMs());
                    g.text(font, NotionDraw.trim(font, sub, textMaxW), listX + 36, ry + 15, NotionPalette.MUTED, false);

                    NotionDraw.drawPill(
                            g, font, btnPlayX, ry + 6, 42, 16, "▶ 再生", NotionPalette.ACCENT_BLUE, NotionPalette.ACCENT_BLUE, 0xFFFFFFFF);
                    NotionDraw.drawPill(
                            g, font, btnCoverX, ry + 6, 48, 16, "ジャケ再", NotionPalette.CANVAS, NotionPalette.HAIRLINE, NotionPalette.INK);
                }
            } finally {
                g.disableScissor();
            }
        }

        // Page footer
        int footY = listY + listH + 4;
        String pageLabel = "ページ " + (lib.page() + 1) + " / " + lib.totalPages() + "（" + tracks.size() + " 曲）";
        g.text(font, pageLabel, listX + 2, footY + 3, NotionPalette.MUTED, false);
        if (lib.totalPages() > 1) {
            NotionDraw.drawPill(g, font, listX + listW - 86, footY, 40, 14, "◀ 前", NotionPalette.CARD, NotionPalette.HAIRLINE, NotionPalette.INK);
            NotionDraw.drawPill(g, font, listX + listW - 42, footY, 40, 14, "次 ▶", NotionPalette.CARD, NotionPalette.HAIRLINE, NotionPalette.INK);
        }
    }

    // ======================== TAB 1: ALBUMS ========================

    private void renderAlbumTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        JukeboxClientState.LibrarySnapshot lib = JukeboxClientMod.state().library();
        List<Album> albums = lib.albums();
        if (selectedAlbumId.isBlank() && !albums.isEmpty()) {
            selectedAlbumId = albums.get(0).albumId();
        }
        Album selected = null;
        for (Album a : albums) {
            if (a.albumId().equals(selectedAlbumId)) {
                selected = a;
                break;
            }
        }

        int paneY = bodyY + 28;
        int paneH = bodyH - 34;
        int leftW = (pw - 26) * 42 / 100;
        int rightX = px + 14 + leftW;
        int rightW = pw - 24 - leftW;

        NotionDraw.drawCard(g, px + 10, paneY, leftW, paneH, 8, NotionPalette.CARD, NotionPalette.HAIRLINE);
        NotionDraw.drawCard(g, rightX, paneY, rightW, paneH, 8, NotionPalette.CARD, NotionPalette.HAIRLINE);

        g.text(font, "アルバム一覧 (" + albums.size() + ")", px + 16, paneY + 6, NotionPalette.MUTED, false);
        int rowH = 24;
        int visAlbums = Math.max(1, (paneH - 22) / rowH);
        albumListScroll = Math.max(0, Math.min(Math.max(0, albums.size() - visAlbums), albumListScroll));
        for (int i = 0; i < visAlbums; i++) {
            int idx = albumListScroll + i;
            if (idx >= albums.size()) {
                break;
            }
            Album a = albums.get(idx);
            int ry = paneY + 20 + i * rowH;
            boolean isSel = a.albumId().equals(selectedAlbumId);
            if (isSel) {
                g.fill(px + 13, ry, px + 7 + leftW, ry + rowH - 2, NotionPalette.SKY_TINT);
            }
            g.text(
                    font,
                    NotionDraw.trim(font, a.name() + " (" + a.trackIds().size() + ")", leftW - 68),
                    px + 16,
                    ry + 6,
                    isSel ? NotionPalette.ACCENT_BLUE : NotionPalette.INK,
                    false);
            NotionDraw.drawPill(g, font, px + leftW - 48, ry + 3, 24, 15, "▶", NotionPalette.ACCENT_BLUE, NotionPalette.ACCENT_BLUE, 0xFFFFFFFF);
            NotionDraw.drawPill(g, font, px + leftW - 20, ry + 3, 22, 15, "削除", NotionPalette.CARD, NotionPalette.DANGER, NotionPalette.DANGER);
        }

        if (selected == null) {
            g.centeredText(font, Component.literal("アルバムを選択または作成"), rightX + rightW / 2, paneY + paneH / 2 - 4, NotionPalette.MUTED);
            return;
        }

        Map<String, TrackMeta> byId = new LinkedHashMap<>();
        for (TrackMeta t : lib.tracks()) {
            byId.put(t.trackId(), t);
        }

        if (showingAddTrackPicker) {
            g.text(font, "「" + selected.name() + "」に追加する曲を選択", rightX + 8, paneY + 6, NotionPalette.ACCENT_BLUE, false);
            List<TrackMeta> tracks = lib.tracks();
            int vis = Math.max(1, (paneH - 22) / 22);
            albumTrackScroll = Math.max(0, Math.min(Math.max(0, tracks.size() - vis), albumTrackScroll));
            for (int i = 0; i < vis; i++) {
                int idx = albumTrackScroll + i;
                if (idx >= tracks.size()) {
                    break;
                }
                TrackMeta t = tracks.get(idx);
                int ry = paneY + 20 + i * 22;
                g.text(font, NotionDraw.trim(font, t.title(), rightW - 56), rightX + 8, ry + 5, NotionPalette.INK, false);
                NotionDraw.drawPill(g, font, rightX + rightW - 44, ry + 2, 38, 15, "+ 追加", NotionPalette.SKY_TINT, NotionPalette.ACCENT_BLUE, NotionPalette.ACCENT_BLUE);
            }
        } else {
            g.text(font, "収録曲: " + selected.name(), rightX + 8, paneY + 6, NotionPalette.MUTED, false);
            List<String> ids = selected.trackIds();
            int vis = Math.max(1, (paneH - 22) / 22);
            albumTrackScroll = Math.max(0, Math.min(Math.max(0, ids.size() - vis), albumTrackScroll));
            for (int i = 0; i < vis; i++) {
                int idx = albumTrackScroll + i;
                if (idx >= ids.size()) {
                    break;
                }
                String tid = ids.get(idx);
                TrackMeta t = byId.get(tid);
                String label = (idx + 1) + ". " + (t == null ? tid : t.title());
                int ry = paneY + 20 + i * 22;
                g.text(font, NotionDraw.trim(font, label, rightW - 68), rightX + 8, ry + 5, NotionPalette.INK, false);
                NotionDraw.drawPill(g, font, rightX + rightW - 58, ry + 2, 16, 15, "▲", NotionPalette.CANVAS, NotionPalette.HAIRLINE, NotionPalette.INK);
                NotionDraw.drawPill(g, font, rightX + rightW - 40, ry + 2, 16, 15, "▼", NotionPalette.CANVAS, NotionPalette.HAIRLINE, NotionPalette.INK);
                NotionDraw.drawPill(g, font, rightX + rightW - 22, ry + 2, 16, 15, "✕", NotionPalette.CARD, NotionPalette.DANGER, NotionPalette.DANGER);
            }
        }
    }

    // ======================== TAB 2: 10-BAND EQ ========================

    private void renderEqTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        PlayerEqState eqState = JukeboxClientMod.state().settings().eq();
        EqProfile currentProfile =
                editingOthersEq ? EqPolicy.resolveListenerEq(eqState, false) : eqState.activeOwnProfile();

        // Target switcher row
        int topY = bodyY + 2;
        NotionDraw.drawPill(
                g, font, px + 10, topY, 96, 17, "自分の EQ",
                !editingOthersEq ? NotionPalette.SKY_TINT : NotionPalette.CARD,
                !editingOthersEq ? NotionPalette.ACCENT_BLUE : NotionPalette.HAIRLINE,
                !editingOthersEq ? NotionPalette.ACCENT_BLUE : NotionPalette.INK);
        String othersTitle = eqState.othersOverrideEnabled() ? "他人用 EQ (独自)" : "他人用 EQ (継承)";
        NotionDraw.drawPill(
                g, font, px + 110, topY, 114, 17, othersTitle,
                editingOthersEq ? NotionPalette.SKY_TINT : NotionPalette.CARD,
                editingOthersEq ? NotionPalette.ACCENT_BLUE : NotionPalette.HAIRLINE,
                editingOthersEq ? NotionPalette.ACCENT_BLUE : NotionPalette.INK);

        // Emitter EQ bypass toggle (Requirement 3, JB-08)
        boolean bypass = eqState.bypassEmitterEq();
        NotionDraw.drawPill(
                g, font, px + pw - 150, topY, 140, 17,
                bypass ? "再生者 EQ バイパス: ON" : "再生者 EQ バイパス: OFF",
                bypass ? NotionPalette.SKY_TINT : NotionPalette.CARD,
                bypass ? NotionPalette.ACCENT_BLUE : NotionPalette.HAIRLINE,
                bypass ? NotionPalette.ACCENT_BLUE : NotionPalette.MUTED);

        // Profile chips + pagination arrows so all 8 built-in + custom profiles are reachable
        int chipRowY = bodyY + 24;
        List<EqProfile> allProfiles = collectAllProfiles(eqState);
        profileChipScroll = Math.max(0, Math.min(Math.max(0, allProfiles.size() - 1), profileChipScroll));
        NotionDraw.drawPill(g, font, px + 10, chipRowY, 14, 16, "◀", NotionPalette.CARD, NotionPalette.HAIRLINE, NotionPalette.INK);
        int maxChipRight = px + pw - 170;
        NotionDraw.drawPill(g, font, maxChipRight + 2, chipRowY, 14, 16, "▶", NotionPalette.CARD, NotionPalette.HAIRLINE, NotionPalette.INK);
        int cx = px + 27;
        for (int i = profileChipScroll; i < allProfiles.size(); i++) {
            EqProfile p = allProfiles.get(i);
            boolean active = !editingOthersEq && p.id().equals(eqState.activeProfileId());
            String label = p.name();
            int cw = Math.min(76, font.width(label) + 10);
            if (cx + cw > maxChipRight) {
                break;
            }
            NotionDraw.drawPill(
                    g, font, cx, chipRowY, cw, 16, label,
                    active ? NotionPalette.ACCENT_BLUE : NotionPalette.CARD,
                    active ? NotionPalette.ACCENT_BLUE : NotionPalette.HAIRLINE,
                    active ? 0xFFFFFFFF : NotionPalette.INK);
            cx += cw + 3;
        }

        // Second profile row: action chips (新規 / 複製 / 削除 / 他人リセット / COW info)
        int actY = bodyY + 44;
        NotionDraw.drawPill(g, font, px + 10, actY, 44, 15, "+ 新規", NotionPalette.CARD, NotionPalette.HAIRLINE, NotionPalette.INK);
        NotionDraw.drawPill(g, font, px + 58, actY, 44, 15, "複製", NotionPalette.CARD, NotionPalette.HAIRLINE, NotionPalette.INK);
        boolean canDelete = !editingOthersEq && !currentProfile.builtIn();
        NotionDraw.drawPill(
                g, font, px + 106, actY, 44, 15, "削除",
                NotionPalette.CARD,
                canDelete ? NotionPalette.DANGER : NotionPalette.HAIRLINE,
                canDelete ? NotionPalette.DANGER : NotionPalette.MUTED);
        if (eqState.othersOverrideEnabled()) {
            NotionDraw.drawPill(
                    g, font, px + 154, actY, 96, 15, "他人EQリセット",
                    NotionPalette.CARD, NotionPalette.WARNING, NotionPalette.WARNING);
        }
        String cowBadge =
                editingOthersEq
                        ? (eqState.othersOverrideEnabled() ? "他人独自適用中" : "編集で他人専用化")
                        : (currentProfile.builtIn() ? "既定(編集で自動コピー)" : "カスタム: " + currentProfile.name());
        g.text(
                font,
                NotionDraw.trim(font, cowBadge, Math.max(40, px + pw - 10 - (px + 256))),
                px + 256,
                actY + 4,
                NotionPalette.MUTED,
                false);

        // 10-band + Preamp vertical sliders card
        int eqX = px + 10;
        int eqY = bodyY + 64;
        int eqW = pw - 20;
        int eqH = bodyH - 96;
        NotionDraw.drawCard(g, eqX, eqY, eqW, eqH, 8, NotionPalette.CARD, NotionPalette.HAIRLINE);

        int sliderTop = eqY + 14;
        int sliderH = Math.max(36, eqH - 36);
        int zeroY = sliderTop + sliderH / 2;
        g.fill(eqX + 8, zeroY, eqX + eqW - 8, zeroY + 1, NotionPalette.HAIRLINE);

        int colCount = 11; // Preamp + 10 bands
        int colW = (eqW - 16) / colCount;
        // Preamp column (index 10) at column 0
        drawEqSliderColumn(
                g,
                eqX + 8,
                sliderTop,
                colW,
                sliderH,
                "PRE",
                currentProfile.preampDb(),
                EqProfile.MIN_PREAMP_DB,
                EqProfile.MAX_PREAMP_DB,
                false);

        for (int b = 0; b < EqProfile.BAND_COUNT; b++) {
            EqBand band = currentProfile.bands().get(b);
            drawEqSliderColumn(
                    g,
                    eqX + 8 + (b + 1) * colW,
                    sliderTop,
                    colW,
                    sliderH,
                    BAND_LABELS[b],
                    band.gainDb(),
                    EqBand.MIN_GAIN_DB,
                    EqBand.MAX_GAIN_DB,
                    b == selectedBandIndex);
        }

        // Selected band fine Q + FilterType bar
        EqBand selBand = currentProfile.bands().get(Math.max(0, Math.min(9, selectedBandIndex)));
        int footY = eqY + eqH + 5;
        String info =
                "選択: " + BAND_LABELS[selectedBandIndex] + "Hz  "
                        + String.format(Locale.ROOT, "%+.1fdB  Q=%.2f", selBand.gainDb(), selBand.q());
        g.text(font, info, eqX + 2, footY + 4, NotionPalette.INK, false);
        NotionDraw.drawPill(g, font, px + pw - 196, footY, 26, 16, "Q-", NotionPalette.CARD, NotionPalette.HAIRLINE, NotionPalette.INK);
        NotionDraw.drawPill(g, font, px + pw - 166, footY, 26, 16, "Q+", NotionPalette.CARD, NotionPalette.HAIRLINE, NotionPalette.INK);
        NotionDraw.drawPill(
                g, font, px + pw - 134, footY, 124, 16, "フィルタ: " + selBand.type().name(),
                NotionPalette.SKY_TINT, NotionPalette.ACCENT_BLUE, NotionPalette.ACCENT_BLUE);
    }

    private void drawEqSliderColumn(
            GuiGraphicsExtractor g,
            int colX,
            int sliderTop,
            int colW,
            int sliderH,
            String label,
            double valueDb,
            double minDb,
            double maxDb,
            boolean selected) {
        int cx = colX + colW / 2;
        int zeroY = sliderTop + sliderH / 2;
        double norm = (valueDb - minDb) / (maxDb - minDb);
        int knobY = sliderTop + sliderH - (int) Math.round(norm * sliderH);
        // Track
        g.fill(cx - 1, sliderTop, cx + 1, sliderTop + sliderH, NotionPalette.HAIRLINE);
        // Active fill from 0dB line to knob
        int top = Math.min(zeroY, knobY);
        int bot = Math.max(zeroY, knobY);
        g.fill(cx - 2, top, cx + 2, bot + 1, selected ? NotionPalette.ACCENT_BLUE_HOVER : NotionPalette.ACCENT_BLUE);
        // Handle
        g.fill(cx - 5, knobY - 3, cx + 5, knobY + 3, selected ? NotionPalette.ACCENT_BLUE : NotionPalette.INK);
        // Value & frequency label
        String dbStr = String.format(Locale.ROOT, "%+.0f", valueDb);
        var pose = g.pose();
        pose.pushMatrix();
        pose.translate(cx - font.width(dbStr) * 0.375f, sliderTop - 10);
        pose.scale(0.75f, 0.75f);
        g.text(font, dbStr, 0, 0, NotionPalette.MUTED, false);
        pose.popMatrix();

        pose.pushMatrix();
        pose.translate(cx - font.width(label) * 0.375f, sliderTop + sliderH + 5);
        pose.scale(0.75f, 0.75f);
        g.text(font, label, 0, 0, selected ? NotionPalette.ACCENT_BLUE : NotionPalette.INK, false);
        pose.popMatrix();
    }

    // ======================== TAB 3: SETTINGS & NEARBY ========================

    private void renderSettingsNearbyTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        JukeboxClientState state = JukeboxClientMod.state();
        PlayerJukeboxSettings settings = state.settings();
        int x = px + 10;
        int w = pw - 20;
        int volCardH = 72;
        NotionDraw.drawCard(g, x, bodyY + 4, w, volCardH, 8, NotionPalette.CARD, NotionPalette.HAIRLINE);

        g.text(font, "音量設定（Minecraft オーディオ設定と双方向同期）", x + 8, bodyY + 10, NotionPalette.MUTED, false);
        drawHorizontalVolumeBar(
                g, x + 8, bodyY + 24, w - 16, "自分のジュークボックス", JukeboxVolumeSync.ownVolume());
        drawHorizontalVolumeBar(
                g, x + 8, bodyY + 46, w - 16, "他人のジュークボックス", JukeboxVolumeSync.othersVolume());

        int toggleY = bodyY + volCardH + 10;
        boolean hb = settings.mobHeadbangEnabled();
        NotionDraw.drawPill(
                g, font, x, toggleY, (w - 8) / 2, 18,
                hb ? "モブのヘドバン: ON" : "モブのヘドバン: OFF",
                hb ? NotionPalette.SKY_TINT : NotionPalette.CARD,
                hb ? NotionPalette.ACCENT_BLUE : NotionPalette.HAIRLINE,
                hb ? NotionPalette.ACCENT_BLUE : NotionPalette.MUTED);
        NotionDraw.drawPill(
                g, font, x + (w - 8) / 2 + 8, toggleY, (w - 8) / 2, 18,
                "背負いジュークボックス 装備/降ろす",
                NotionPalette.CARD, NotionPalette.HAIRLINE, NotionPalette.INK);

        // Nearby playing list with 1-click Grab (Requirement 17)
        int nearY = toggleY + 24;
        int nearH = bodyY + bodyH - nearY - 2;
        NotionDraw.drawCard(g, x, nearY, w, nearH, 8, NotionPalette.CARD, NotionPalette.HAIRLINE);
        g.text(font, "周囲で再生中の曲（1クリック取得）", x + 8, nearY + 6, NotionPalette.MUTED, false);

        List<JukeboxClientState.NearbyPlayingEntry> nearby = state.nearbyPlaying();
        int rowH = 26;
        int vis = Math.max(1, (nearH - 22) / rowH);
        nearbyScroll = Math.max(0, Math.min(Math.max(0, nearby.size() - vis), nearbyScroll));
        if (nearby.isEmpty()) {
            g.centeredText(
                    font,
                    Component.literal("周囲に他のプレイヤーが再生中の曲はありません"),
                    x + w / 2,
                    nearY + nearH / 2,
                    NotionPalette.MUTED);
        } else {
            for (int i = 0; i < vis; i++) {
                int idx = nearbyScroll + i;
                if (idx >= nearby.size()) {
                    break;
                }
                JukeboxClientState.NearbyPlayingEntry e = nearby.get(idx);
                int ry = nearY + 20 + i * rowH;
                Identifier cov = JukeboxClientMod.coverCache().getOrLoad(e.coverHash());
                NotionDraw.drawCover(g, font, cov, x + 8, ry + 2, 20);
                int btnGrabX = x + w - 154;
                int btnGrabPlayX = x + w - 76;
                int maxW = Math.max(30, btnGrabX - (x + 36));
                g.text(font, NotionDraw.trim(font, e.title(), maxW), x + 34, ry + 3, NotionPalette.INK, false);
                String meta = e.ownerName() + " · " + String.format(Locale.ROOT, "%.1fm", e.distance());
                g.text(font, NotionDraw.trim(font, meta, maxW), x + 34, ry + 13, NotionPalette.MUTED, false);
                NotionDraw.drawPill(
                        g, font, btnGrabX, ry + 4, 74, 16, "ライブラリ取得", NotionPalette.SKY_TINT, NotionPalette.ACCENT_BLUE, NotionPalette.ACCENT_BLUE);
                NotionDraw.drawPill(
                        g, font, btnGrabPlayX, ry + 4, 70, 16, "取得して再生", NotionPalette.ACCENT_BLUE, NotionPalette.ACCENT_BLUE, 0xFFFFFFFF);
            }
        }
    }

    private void drawHorizontalVolumeBar(GuiGraphicsExtractor g, int x, int y, int w, String label, double value) {
        int pct = (int) Math.round(Math.max(0.0, Math.min(1.0, value)) * 100.0);
        g.text(font, label + ": " + pct + "%", x, y + 3, NotionPalette.INK, false);
        int barX = x + 150;
        int barW = Math.max(60, w - 154);
        int barY = y + 6;
        NotionDraw.drawProgressBar(
                g, barX, barY, barW, 6, (float) value, NotionPalette.HAIRLINE, NotionPalette.ACCENT_BLUE);
        int knobX = barX + (int) Math.round(barW * Math.max(0.0, Math.min(1.0, value)));
        g.fill(knobX - 3, barY - 2, knobX + 3, barY + 8, NotionPalette.INK);
    }

    // ======================== INPUT HANDLING ========================

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() != 0) {
            return false;
        }
        double mx = event.x();
        double my = event.y();

        // Top tab bar clicks
        int tabW = (pw - 24 - 12) / TAB_NAMES.length;
        int tabY = py + 28;
        if (my >= tabY && my <= tabY + 18) {
            for (int i = 0; i < TAB_NAMES.length; i++) {
                int tx = px + 12 + i * (tabW + 4);
                if (mx >= tx && mx <= tx + tabW) {
                    switchTab(i);
                    return true;
                }
            }
        }

        return switch (activeTab) {
            case 0 -> handleLibraryClick(mx, my);
            case 1 -> handleAlbumClick(mx, my);
            case 2 -> handleEqClick(mx, my);
            case 3 -> handleSettingsNearbyClick(mx, my);
            default -> false;
        };
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (activeTab == 2 && draggingBand >= 0) {
            applyEqSliderAt(draggingBand, event.y());
            return true;
        }
        if (activeTab == 3 && draggingVolumeSlider >= 0) {
            applyVolumeSliderAt(draggingVolumeSlider, event.x());
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        draggingBand = -1;
        if (draggingVolumeSlider >= 0) {
            draggingVolumeSlider = -1;
            JukeboxVolumeSync.forceFlush();
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        int step = vertical > 0 ? -1 : 1;
        if (activeTab == 0) {
            libraryScroll = Math.max(0, libraryScroll + step);
            return true;
        }
        if (activeTab == 1) {
            int leftW = (pw - 26) * 42 / 100;
            if (mouseX < px + 14 + leftW) {
                albumListScroll = Math.max(0, albumListScroll + step);
            } else {
                albumTrackScroll = Math.max(0, albumTrackScroll + step);
            }
            return true;
        }
        if (activeTab == 3) {
            nearbyScroll = Math.max(0, nearbyScroll + step);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    private boolean handleLibraryClick(double mx, double my) {
        int listX = px + 10;
        int listY = bodyY + 52;
        int listW = pw - 20;
        int listH = bodyH - 72;
        JukeboxClientState.LibrarySnapshot lib = JukeboxClientMod.state().library();
        int footY = listY + listH + 4;
        if (lib.totalPages() > 1 && my >= footY && my <= footY + 14) {
            if (mx >= listX + listW - 86 && mx <= listX + listW - 46 && lib.page() > 0) {
                JukeboxNetworking.sendRequestLibrary(lib.page() - 1);
                return true;
            }
            if (mx >= listX + listW - 42 && mx <= listX + listW - 2 && lib.page() + 1 < lib.totalPages()) {
                JukeboxNetworking.sendRequestLibrary(lib.page() + 1);
                return true;
            }
        }
        if (mx < listX || mx > listX + listW || my < listY + 4 || my > listY + listH - 4) {
            return false;
        }
        int rowH = 30;
        int idx = libraryScroll + (int) ((my - (listY + 4)) / rowH);
        if (idx < 0 || idx >= lib.tracks().size()) {
            return false;
        }
        TrackMeta track = lib.tracks().get(idx);
        int btnPlayX = listX + listW - 102;
        int btnCoverX = listX + listW - 56;
        if (mx >= btnCoverX && mx <= btnCoverX + 48) {
            JukeboxNetworking.sendCoverRefetch(track.trackId());
            return true;
        }
        if (mx >= btnPlayX || mx >= listX + 4) {
            JukeboxNetworking.sendPlayTrack(instanceId, track.trackId());
            return true;
        }
        return false;
    }

    private boolean handleAlbumClick(double mx, double my) {
        JukeboxClientState.LibrarySnapshot lib = JukeboxClientMod.state().library();
        List<Album> albums = lib.albums();
        int paneY = bodyY + 28;
        int paneH = bodyH - 34;
        int leftW = (pw - 26) * 42 / 100;
        int rightX = px + 14 + leftW;
        int rightW = pw - 24 - leftW;

        if (mx >= px + 10 && mx <= px + 10 + leftW && my >= paneY + 20 && my <= paneY + paneH) {
            int idx = albumListScroll + (int) ((my - (paneY + 20)) / 24);
            if (idx >= 0 && idx < albums.size()) {
                Album a = albums.get(idx);
                if (mx >= px + leftW - 20) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("action", "DELETE");
                    m.put("albumId", a.albumId());
                    JukeboxNetworking.sendAlbumMutate(m);
                    return true;
                }
                if (mx >= px + leftW - 48) {
                    JukeboxNetworking.sendPlayAlbum(instanceId, a.albumId());
                    return true;
                }
                selectedAlbumId = a.albumId();
                albumTrackScroll = 0;
                return true;
            }
        }
        if (mx >= rightX && mx <= rightX + rightW && my >= paneY + 20 && my <= paneY + paneH && !selectedAlbumId.isBlank()) {
            int idx = albumTrackScroll + (int) ((my - (paneY + 20)) / 22);
            if (showingAddTrackPicker) {
                if (idx >= 0 && idx < lib.tracks().size()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("action", "ADD_TRACK");
                    m.put("albumId", selectedAlbumId);
                    m.put("trackId", lib.tracks().get(idx).trackId());
                    JukeboxNetworking.sendAlbumMutate(m);
                    return true;
                }
            } else {
                Album sel = null;
                for (Album a : albums) {
                    if (a.albumId().equals(selectedAlbumId)) {
                        sel = a;
                        break;
                    }
                }
                if (sel != null && idx >= 0 && idx < sel.trackIds().size()) {
                    if (mx >= rightX + rightW - 22) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("action", "REMOVE_TRACK");
                        m.put("albumId", selectedAlbumId);
                        m.put("index", idx);
                        m.put("trackId", sel.trackIds().get(idx));
                        JukeboxNetworking.sendAlbumMutate(m);
                        return true;
                    }
                    if (mx >= rightX + rightW - 40 && idx + 1 < sel.trackIds().size()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("action", "REORDER");
                        m.put("albumId", selectedAlbumId);
                        m.put("fromIndex", idx);
                        m.put("toIndex", idx + 1);
                        JukeboxNetworking.sendAlbumMutate(m);
                        return true;
                    }
                    if (mx >= rightX + rightW - 58 && idx > 0) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("action", "REORDER");
                        m.put("albumId", selectedAlbumId);
                        m.put("fromIndex", idx);
                        m.put("toIndex", idx - 1);
                        JukeboxNetworking.sendAlbumMutate(m);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean handleEqClick(double mx, double my) {
        PlayerEqState eqState = JukeboxClientMod.state().settings().eq();
        int topY = bodyY + 2;
        if (my >= topY && my <= topY + 17) {
            if (mx >= px + 10 && mx <= px + 106) {
                editingOthersEq = false;
                return true;
            }
            if (mx >= px + 110 && mx <= px + 224) {
                editingOthersEq = true;
                return true;
            }
            if (mx >= px + pw - 150 && mx <= px + pw - 10) {
                boolean nextBypass = !eqState.bypassEmitterEq();
                applyAndSendEq(EqPolicy.setBypassEmitterEq(eqState, nextBypass), "SET_BYPASS", Map.of("bypass", nextBypass));
                return true;
            }
        }

        // Profile chip row with ◀ / ▶ pagination
        int chipRowY = bodyY + 24;
        if (my >= chipRowY && my <= chipRowY + 16) {
            List<EqProfile> allProfiles = collectAllProfiles(eqState);
            int maxChipRight = px + pw - 170;
            if (mx >= px + 10 && mx <= px + 24) {
                profileChipScroll = Math.max(0, profileChipScroll - 1);
                return true;
            }
            if (mx >= maxChipRight + 2 && mx <= maxChipRight + 16) {
                profileChipScroll = Math.min(Math.max(0, allProfiles.size() - 1), profileChipScroll + 1);
                return true;
            }
            int cx = px + 27;
            for (int i = profileChipScroll; i < allProfiles.size(); i++) {
                EqProfile p = allProfiles.get(i);
                int cw = Math.min(76, font.width(p.name()) + 10);
                if (cx + cw > maxChipRight) {
                    break;
                }
                if (mx >= cx && mx <= cx + cw) {
                    if (editingOthersEq) {
                        applyAndSendEq(EqPolicy.selectOthersProfile(eqState, p.id()), "SELECT_OTHERS", Map.of("profileId", p.id()));
                    } else {
                        applyAndSendEq(EqPolicy.selectOwnProfile(eqState, p.id()), "SELECT_OWN", Map.of("profileId", p.id()));
                    }
                    return true;
                }
                cx += cw + 3;
            }
        }

        // Action chips row
        int actY = bodyY + 44;
        if (my >= actY && my <= actY + 15) {
            if (mx >= px + 10 && mx <= px + 54) {
                String newId = "custom_" + UUID.randomUUID().toString().substring(0, 8);
                String name = (profileNameBox != null && !profileNameBox.getValue().isBlank()) ? profileNameBox.getValue().trim() : "Custom EQ";
                editingOthersEq = false;
                applyAndSendEq(
                        EqPolicy.createCustomProfile(eqState, newId, name, DefaultEqProfiles.FLAT.id()),
                        "CREATE_PROFILE",
                        Map.of("profileId", newId, "name", name, "baseProfileId", DefaultEqProfiles.FLAT.id()));
                return true;
            }
            if (mx >= px + 58 && mx <= px + 102) {
                String newId = "custom_" + UUID.randomUUID().toString().substring(0, 8);
                String srcId = eqState.activeProfileId();
                editingOthersEq = false;
                applyAndSendEq(
                        EqPolicy.duplicateProfile(eqState, newId, srcId),
                        "DUPLICATE_PROFILE",
                        Map.of("profileId", newId, "sourceId", srcId));
                return true;
            }
            if (mx >= px + 106 && mx <= px + 150 && !editingOthersEq && !eqState.activeOwnProfile().builtIn()) {
                String delId = eqState.activeProfileId();
                applyAndSendEq(
                        EqPolicy.deleteCustomProfile(eqState, delId),
                        "DELETE_PROFILE",
                        Map.of("profileId", delId));
                return true;
            }
            if (eqState.othersOverrideEnabled() && mx >= px + 154 && mx <= px + 250) {
                applyAndSendEq(EqPolicy.resetOthersOverride(eqState), "RESET_OTHERS", Map.of());
                return true;
            }
        }

        // 10-band + Preamp sliders
        int eqX = px + 10;
        int eqY = bodyY + 64;
        int eqW = pw - 20;
        int eqH = bodyH - 96;
        if (mx >= eqX + 8 && mx <= eqX + eqW - 8 && my >= eqY && my <= eqY + eqH) {
            int colW = (eqW - 16) / 11;
            int col = (int) ((mx - (eqX + 8)) / colW);
            if (col == 0) {
                draggingBand = 10;
                applyEqSliderAt(10, my);
                return true;
            } else if (col >= 1 && col <= 10) {
                selectedBandIndex = col - 1;
                draggingBand = selectedBandIndex;
                applyEqSliderAt(selectedBandIndex, my);
                return true;
            }
        }

        // Fine Q & FilterType bar
        int footY = eqY + eqH + 5;
        if (my >= footY && my <= footY + 16) {
            EqProfile cur = editingOthersEq ? EqPolicy.resolveListenerEq(eqState, false) : eqState.activeOwnProfile();
            EqBand band = cur.bands().get(selectedBandIndex);
            if (mx >= px + pw - 196 && mx <= px + pw - 170) {
                mutateSelectedBand(eqState, band.gainDb(), Math.max(EqBand.MIN_Q, band.q() - 0.1), band.type());
                return true;
            }
            if (mx >= px + pw - 166 && mx <= px + pw - 140) {
                mutateSelectedBand(eqState, band.gainDb(), Math.min(EqBand.MAX_Q, band.q() + 0.1), band.type());
                return true;
            }
            if (mx >= px + pw - 134 && mx <= px + pw - 10) {
                EqBand.FilterType nextType =
                        switch (band.type()) {
                            case LOW_SHELF -> EqBand.FilterType.PEAKING;
                            case PEAKING -> EqBand.FilterType.HIGH_SHELF;
                            case HIGH_SHELF -> EqBand.FilterType.LOW_SHELF;
                        };
                mutateSelectedBand(eqState, band.gainDb(), band.q(), nextType);
                return true;
            }
        }
        return false;
    }

    private void applyEqSliderAt(int sliderIndex, double mouseY) {
        int eqY = bodyY + 64;
        int eqH = bodyH - 96;
        int sliderTop = eqY + 14;
        int sliderH = Math.max(36, eqH - 36);
        double norm = Math.max(0.0, Math.min(1.0, (sliderTop + sliderH - mouseY) / (double) sliderH));
        PlayerEqState eqState = JukeboxClientMod.state().settings().eq();
        if (sliderIndex == 10) {
            double rawDb = EqProfile.MIN_PREAMP_DB + norm * (EqProfile.MAX_PREAMP_DB - EqProfile.MIN_PREAMP_DB);
            double stepped = Math.round(rawDb * 2.0) / 2.0;
            PlayerEqState next =
                    editingOthersEq
                            ? EqPolicy.editOthersPreamp(eqState, stepped)
                            : EqPolicy.editOwnPreamp(eqState, stepped);
            applyAndSendEq(
                    next,
                    editingOthersEq ? "EDIT_OTHERS_PREAMP" : "EDIT_OWN_PREAMP",
                    Map.of("preampDb", stepped));
        } else if (sliderIndex >= 0 && sliderIndex < EqProfile.BAND_COUNT) {
            double rawDb = EqBand.MIN_GAIN_DB + norm * (EqBand.MAX_GAIN_DB - EqBand.MIN_GAIN_DB);
            double stepped = Math.round(rawDb * 2.0) / 2.0;
            EqProfile cur = editingOthersEq ? EqPolicy.resolveListenerEq(eqState, false) : eqState.activeOwnProfile();
            EqBand band = cur.bands().get(sliderIndex);
            mutateSelectedBand(eqState, stepped, band.q(), band.type());
        }
    }

    private void mutateSelectedBand(PlayerEqState eqState, double gainDb, double q, EqBand.FilterType type) {
        PlayerEqState next =
                editingOthersEq
                        ? EqPolicy.editOthersBand(eqState, selectedBandIndex, gainDb, q, type)
                        : EqPolicy.editOwnBand(eqState, selectedBandIndex, gainDb, q, type);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("bandIndex", selectedBandIndex);
        extra.put("gainDb", gainDb);
        extra.put("q", q);
        extra.put("filterType", type.name());
        applyAndSendEq(next, editingOthersEq ? "EDIT_OTHERS_BAND" : "EDIT_OWN_BAND", extra);
    }

    private void applyAndSendEq(PlayerEqState next, String action, Map<String, Object> extra) {
        JukeboxClientMod.state().applyOptimisticEqState(next);
        JukeboxClientMod.audioEngine().refreshAllEq();
        JukeboxNetworking.sendEqUpdate(buildEqUpdatePayload(next, action, extra));
    }

    public static Map<String, Object> buildEqUpdatePayload(
            PlayerEqState next, String action, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", action);
        payload.put("revision", next.revision());
        if (extra != null) {
            payload.putAll(extra);
        }
        return payload;
    }

    private boolean handleSettingsNearbyClick(double mx, double my) {
        int x = px + 10;
        int w = pw - 20;
        int barX = x + 8 + 150;
        int barW = Math.max(60, w - 16 - 154);
        if (mx >= barX - 6 && mx <= barX + barW + 6) {
            if (my >= bodyY + 22 && my <= bodyY + 42) {
                draggingVolumeSlider = 0;
                applyVolumeSliderAt(0, mx);
                return true;
            }
            if (my >= bodyY + 44 && my <= bodyY + 64) {
                draggingVolumeSlider = 1;
                applyVolumeSliderAt(1, mx);
                return true;
            }
        }
        int toggleY = bodyY + 72 + 10;
        int halfW = (w - 8) / 2;
        if (my >= toggleY && my <= toggleY + 18) {
            if (mx >= x && mx <= x + halfW) {
                boolean next = !JukeboxClientMod.state().settings().mobHeadbangEnabled();
                JukeboxClientMod.state().applyOptimisticHeadbang(next);
                JukeboxNetworking.sendHeadbangToggle(next);
                return true;
            }
            if (mx >= x + halfW + 8 && mx <= x + w) {
                JukeboxNetworking.sendControl(instanceId, "TOGGLE_BACKPACK", -1L);
                return true;
            }
        }
        int nearY = toggleY + 24;
        int nearH = bodyY + bodyH - nearY - 2;
        List<JukeboxClientState.NearbyPlayingEntry> nearby = JukeboxClientMod.state().nearbyPlaying();
        if (mx >= x && mx <= x + w && my >= nearY + 20 && my <= nearY + nearH) {
            int idx = nearbyScroll + (int) ((my - (nearY + 20)) / 26);
            if (idx >= 0 && idx < nearby.size()) {
                JukeboxClientState.NearbyPlayingEntry e = nearby.get(idx);
                int btnGrabX = x + w - 154;
                int btnGrabPlayX = x + w - 76;
                if (mx >= btnGrabPlayX) {
                    JukeboxNetworking.sendGrabTrack(e.sessionId(), e.trackId(), true);
                    return true;
                }
                if (mx >= btnGrabX) {
                    JukeboxNetworking.sendGrabTrack(e.sessionId(), e.trackId(), false);
                    return true;
                }
            }
        }
        return false;
    }

    private void applyVolumeSliderAt(int which, double mouseX) {
        int x = px + 10;
        int w = pw - 20;
        int barX = x + 8 + 150;
        int barW = Math.max(60, w - 16 - 154);
        double val = Math.max(0.0, Math.min(1.0, (mouseX - barX) / (double) barW));
        if (which == 0) {
            JukeboxVolumeSync.setOwnVolumeFromUi(val);
        } else {
            JukeboxVolumeSync.setOthersVolumeFromUi(val);
        }
    }

    private void submitIngest(boolean playlist) {
        if (urlBox == null) {
            return;
        }
        String url = urlBox.getValue().trim();
        if (url.isBlank()) {
            return;
        }
        JukeboxNetworking.sendIngestUrl(url, playlist, instanceId);
        urlBox.setValue("");
    }

    private void createAlbum() {
        if (albumNameBox == null) {
            return;
        }
        String name = albumNameBox.getValue().trim();
        if (name.isBlank()) {
            return;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", "CREATE");
        m.put("name", name);
        JukeboxNetworking.sendAlbumMutate(m);
        albumNameBox.setValue("");
    }

    private void renameSelectedAlbum() {
        if (albumNameBox == null || selectedAlbumId.isBlank()) {
            return;
        }
        String name = albumNameBox.getValue().trim();
        if (name.isBlank()) {
            return;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", "RENAME");
        m.put("albumId", selectedAlbumId);
        m.put("name", name);
        JukeboxNetworking.sendAlbumMutate(m);
        albumNameBox.setValue("");
    }

    private void renameActiveEqProfile() {
        if (profileNameBox == null || editingOthersEq) {
            return;
        }
        String name = profileNameBox.getValue().trim();
        if (name.isBlank()) {
            return;
        }
        PlayerEqState eqState = JukeboxClientMod.state().settings().eq();
        EqProfile active = eqState.activeOwnProfile();
        if (active.builtIn()) {
            return;
        }
        applyAndSendEq(
                EqPolicy.renameCustomProfile(eqState, active.id(), name),
                "RENAME_PROFILE",
                Map.of("profileId", active.id(), "name", name));
        profileNameBox.setValue("");
    }

    private static List<EqProfile> collectAllProfiles(PlayerEqState state) {
        List<EqProfile> list = new ArrayList<>(DefaultEqProfiles.ALL);
        list.addAll(state.customProfiles().values());
        return list;
    }

    @Override
    public void removed() {
        JukeboxVolumeSync.forceFlush();
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
