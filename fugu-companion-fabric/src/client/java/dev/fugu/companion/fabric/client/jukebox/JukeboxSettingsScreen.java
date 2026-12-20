package dev.fugu.companion.fabric.client.jukebox;

import dev.fugu.companion.client.jukebox.JukeboxLayoutMath;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.AlbumTabLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.DiscoverTabLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.EqualizerTabLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Layout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.LeftDockLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.LibraryTabLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Rect;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.SyncSettingsTabLayout;
import dev.fugu.companion.client.jukebox.JukeboxUiLabels;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionClient;
import dev.fugu.companion.fabric.jukebox.JukeboxSubscriptionStore;
import dev.fugu.jukebox.core.dsp.ParametricEqProcessor;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.CatalogSearchItem;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.PlaylistSummary;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.PlaylistTrackItem;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SearchSource;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SubscriptionProvider;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.EqBand;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EffectiveEq;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.viz.VisualizerLookaheadBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import java.net.URI;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import org.lwjgl.glfw.GLFW;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plan C Minecraft-native 2-container stone UI v2 ({@code 442x256}) for FuguJukebox:
 * slim left dock (cover stage, parchment now-playing card, 16-bar warm visualizer, transport)
 * + right stone chest tray with 5 top-attached Creative tabs (ライブラリ / アルバム / イコライザ / 同期・設定 / 探す・連携).
 */
public final class JukeboxSettingsScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-jukebox");
    private static final String[] BAND_LABELS = {"32", "64", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"};
    private static ItemStack jukeboxStack;
    private static ItemStack discStack;

    private static ItemStack jukeboxStack() {
        if (jukeboxStack == null) jukeboxStack = new ItemStack(Items.JUKEBOX);
        return jukeboxStack;
    }

    private static ItemStack discStack() {
        if (discStack == null) discStack = new ItemStack(Items.MUSIC_DISC_CAT);
        return discStack;
    }
    private static final int LIST_HEADER_H = 13;
    private static final int LIBRARY_VISIBLE_ROWS = 6;
    private static final int ALBUM_LIST_VISIBLE_ROWS = 5;
    private static final int ALBUM_TRACK_VISIBLE_ROWS = 6;
    private static final int SYNC_VISIBLE_ROWS = 4;
    private static final int DISCOVER_VISIBLE_ROWS = 5;

    private final String instanceId;
    private final boolean isOwner;
    private int activeTab;
    private Layout layout;
    private boolean renderWarned;

    // Top-attached Creative tabs & back-to-menu button
    private StoneActionButton backToMenuBtn;
    private McCreativeTabButton tabLibraryBtn;
    private McCreativeTabButton tabAlbumBtn;
    private McCreativeTabButton tabEqBtn;
    private McCreativeTabButton tabSyncBtn;
    private McCreativeTabButton tabDiscoverBtn;

    // Left dock transport widgets
    private McLightDisabledButton prevTrackBtn;
    private McLightDisabledButton playPauseBtn;
    private McLightDisabledButton stopTrackBtn;
    private McLightDisabledButton nextTrackBtn;
    private Button syncStopBtn;

    // Tab 0 (Library) widgets & state
    private EditBox urlBox;
    private McLightDisabledButton addSingleBtn;
    private McLightDisabledButton addPlaylistBtn;
    private McLightDisabledButton prevPageBtn;
    private McLightDisabledButton nextPageBtn;
    private int libraryScroll;

    // Tab 1 (Album) widgets & state
    private EditBox albumNameBox;
    private McLightDisabledButton createAlbumBtn;
    private McLightDisabledButton renameAlbumBtn;
    private McLightDisabledButton addTrackToggleBtn;
    private String selectedAlbumId = "";
    private int albumListScroll;
    private int albumTrackScroll;
    private boolean showingAddTrackPicker;

    // Tab 2 (EQ) widgets & state
    private EditBox profileNameBox;
    private McLightDisabledButton profileRenameBtn;
    private McLightDisabledButton profileResetBtn;
    private McLightDisabledButton qMinusBtn;
    private McLightDisabledButton qPlusBtn;
    private McLightDisabledButton filterTypeBtn;
    private boolean editingOthersEq;
    private int selectedBandIndex;
    private int draggingBand = -1; // 0..9 for bands, 10 for preamp

    // Tab 3 (Sync & Settings) widgets & state
    private McLightDisabledButton headbangToggleBtn;
    private McLightDisabledButton syncAllowToggleBtn;
    private McLightDisabledButton backpackToggleBtn;
    private McLightDisabledButton hudEditBtn;
    private int draggingVolumeSlider = -1; // 0 = own, 1 = others
    private int syncListScroll;

    // Tab 4 (Discover: In-Game Search & Per-User Subscriptions) widgets & state
    private EditBox discoverSearchBox;
    private McLightDisabledButton discoverSearchBtn;
    private McLightDisabledButton discoverAuthPrimaryBtn;
    private McLightDisabledButton discoverAuthSecondaryBtn;
    private EditBox discoverSubInputBox;
    private McLightDisabledButton discoverSubActionBtn;
    private McLightDisabledButton discoverBackPlaylistsBtn;
    private McLightDisabledButton discoverImportAllBtn;
    private boolean discoverSubsMode;
    private boolean discoverConfigMode;
    private SearchSource discoverSearchSource = SearchSource.APPLE;
    private SubscriptionProvider discoverSubProvider = SubscriptionProvider.APPLE_MUSIC;
    private int discoverSearchScroll;
    private int discoverSubsScroll;
    private static final AtomicLong SEARCH_REQUEST_COUNTER = new AtomicLong(0L);

    private final float[] vizScratch = new float[VisualizerLookaheadBuffer.BAND_COUNT];
    private long lastFrameNanos;

    private record UnifiedSyncRow(
            String targetPlayerUuid,
            String targetPlayerName,
            String sessionId,
            String ownerUuid,
            String ownerName,
            String trackId,
            String title,
            String artist,
            String coverHash,
            double distance,
            boolean sameWorld,
            int syncedCount) {}

    public JukeboxSettingsScreen(String instanceId, boolean isOwner, String initialTab) {
        super(Component.literal("ジュークボックス"));
        this.instanceId = instanceId == null ? "" : instanceId;
        this.isOwner = isOwner;
        this.activeTab = parseTab(initialTab);
    }

    public static int parseTab(String tab) {
        return dev.fugu.companion.fabric.jukebox.JukeboxWireHelpers.parseTab(tab);
    }

    public int activeTabForTest() {
        return activeTab;
    }

    public void selectTabForTest(int tab) {
        switchTab(tab);
    }

    public Layout layoutForTest() {
        return layout;
    }

    public Rect backToMenuButtonRect() {
        return layout != null ? layout.backToMenuButton() : new Rect(0, 0, 0, 0);
    }

    public void setDiscoverModeForTest(boolean subsMode) {
        this.discoverSubsMode = subsMode;
        this.discoverConfigMode = false;
        syncWidgets();
    }

    public void selectSearchSourceForTest(SearchSource source) {
        this.discoverSearchSource = source == null ? SearchSource.APPLE : source;
        this.discoverSearchScroll = 0;
        syncWidgets();
    }

    public void triggerSearchForTest(String query) {
        if (discoverSearchBox != null) {
            discoverSearchBox.setValue(query == null ? "" : query);
        }
        submitCatalogSearch();
    }

    public void selectSubProviderForTest(SubscriptionProvider provider) {
        this.discoverSubProvider = provider == null ? SubscriptionProvider.APPLE_MUSIC : provider;
        this.discoverConfigMode = false;
        this.discoverSubsScroll = 0;
        syncWidgets();
    }

    public void submitBookmarkUrlForTest(String url) {
        this.discoverConfigMode = false;
        if (discoverSubInputBox != null) {
            discoverSubInputBox.setValue(url == null ? "" : url);
        }
        submitSubInputAction();
    }

    public void openFirstPlaylistForTest() {
        JukeboxSubscriptionClient.ProviderUiState st =
                JukeboxClientMod.subscriptionClient().state(discoverSubProvider);
        if (!st.playlists().isEmpty()) {
            discoverSubsScroll = 0;
            JukeboxClientMod.subscriptionClient().openPlaylist(discoverSubProvider, st.playlists().get(0));
            syncWidgets();
        }
    }

    public boolean triggerSearchItemActionForTest(int index, boolean autoPlay) {
        List<CatalogSearchItem> items = activeSearchItems();
        if (index < 0 || index >= items.size()) {
            return false;
        }
        ingestCatalogItem(items.get(index), autoPlay);
        return true;
    }

    @Override
    protected void init() {
        super.init();
        layout = JukeboxLayoutMath.compute(width, height);

        String prevUrl = urlBox != null ? urlBox.getValue() : "";
        String prevAlbumName = albumNameBox != null ? albumNameBox.getValue() : "";
        String prevProfileName = profileNameBox != null ? profileNameBox.getValue() : "";
        String prevDiscoverSearch = discoverSearchBox != null ? discoverSearchBox.getValue() : "";
        String prevDiscoverSubInput = discoverSubInputBox != null ? discoverSubInputBox.getValue() : "";
        if (discoverSearchBox == null) {
            discoverSubProvider = JukeboxClientMod.subscriptionStore().preferredProvider();
            JukeboxClientState.SearchResultSnapshot existingSr = JukeboxClientMod.state().searchResults();
            if (existingSr != null && (existingSr.searching() || !existingSr.items().isEmpty())) {
                discoverSearchSource = existingSr.source();
                if (prevDiscoverSearch.isBlank() && !existingSr.query().isBlank()) {
                    prevDiscoverSearch = existingSr.query();
                }
            }
        }

        backToMenuBtn = addRenderableWidget(
                new StoneActionButton(
                        layout.backToMenuButton(),
                        JukeboxUiLabels.BTN_BACK_TO_MENU,
                        McUiPalette.TEXT_PRIMARY,
                        McUiPalette.ACCENT_NONE,
                        b ->
                                HubBackButtons.triggerReturn(
                                        this, "jukebox_ui", () -> true, () -> setFocused(null))));

        // 5 Top-attached Creative Tabs
        Rect t0 = layout.tabRect(0);
        Rect t1 = layout.tabRect(1);
        Rect t2 = layout.tabRect(2);
        Rect t3 = layout.tabRect(3);
        Rect t4 = layout.tabRect(4);
        tabLibraryBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t0.x(), t0.y(), t0.width(), t0.height(),
                                Component.literal(JukeboxUiLabels.TAB_LIBRARY),
                                b -> switchTab(0),
                                () -> activeTab == 0));
        tabAlbumBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t1.x(), t1.y(), t1.width(), t1.height(),
                                Component.literal(JukeboxUiLabels.TAB_ALBUM),
                                b -> switchTab(1),
                                () -> activeTab == 1));
        tabEqBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t2.x(), t2.y(), t2.width(), t2.height(),
                                Component.literal(JukeboxUiLabels.TAB_EQ),
                                b -> switchTab(2),
                                () -> activeTab == 2));
        tabSyncBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t3.x(), t3.y(), t3.width(), t3.height(),
                                Component.literal(JukeboxUiLabels.TAB_SYNC_SETTINGS),
                                b -> switchTab(3),
                                () -> activeTab == 3));
        tabDiscoverBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t4.x(), t4.y(), t4.width(), t4.height(),
                                Component.literal(JukeboxUiLabels.TAB_DISCOVER),
                                b -> switchTab(4),
                                () -> activeTab == 4));

        // Left dock transport buttons
        LeftDockLayout left = layout.left();
        List<Rect> tb = left.transportButtons();
        prevTrackBtn = makeBtn(tb.get(0), "⏮", b -> JukeboxNetworking.sendControl(instanceId, "PREV", -1L));
        playPauseBtn = makeBtn(tb.get(1), "⏯", b -> JukeboxNetworking.sendControl(instanceId, "PLAY_PAUSE", -1L));
        stopTrackBtn = makeBtn(tb.get(2), "⏹", b -> JukeboxNetworking.sendControl(instanceId, "STOP", -1L));
        nextTrackBtn = makeBtn(tb.get(3), "⏭", b -> JukeboxNetworking.sendControl(instanceId, "NEXT", -1L));
        syncStopBtn = addRenderableWidget(
                new StoneActionButton(
                        left.syncStopButton(),
                        JukeboxUiLabels.BTN_SYNC_STOP,
                        McUiPalette.TEXT_DANGER,
                        b -> JukeboxNetworking.sendSyncStop()));

        // Tab 0 (Library)
        LibraryTabLayout lib = layout.library();
        urlBox = new EditBox(font, lib.urlBox().x(), lib.urlBox().y(), lib.urlBox().width(), lib.urlBox().height(), Component.literal("URL"));
        urlBox.setMaxLength(1024);
        urlBox.setHint(Component.literal("YouTube / Spotify / Apple Music URL…").withStyle(ChatFormatting.GRAY));
        urlBox.setValue(prevUrl);
        addRenderableWidget(urlBox);
        addSingleBtn = makeBtn(lib.addSingleBtn(), JukeboxUiLabels.BTN_ADD_SINGLE, b -> submitIngest(false));
        addPlaylistBtn = makeBtn(lib.addPlaylistBtn(), JukeboxUiLabels.BTN_ADD_PLAYLIST, b -> submitIngest(true));
        prevPageBtn = makeBtn(lib.prevPageBtn(), JukeboxUiLabels.BTN_PREV_PAGE, b -> stepLibraryPage(-1));
        nextPageBtn = makeBtn(lib.nextPageBtn(), JukeboxUiLabels.BTN_NEXT_PAGE, b -> stepLibraryPage(+1));

        // Tab 1 (Album)
        AlbumTabLayout alb = layout.album();
        albumNameBox =
                new EditBox(
                        font,
                        alb.albumNameBox().x(),
                        alb.albumNameBox().y(),
                        alb.albumNameBox().width(),
                        alb.albumNameBox().height(),
                        Component.literal("アルバム名"));
        albumNameBox.setMaxLength(64);
        albumNameBox.setHint(Component.literal("アルバム名…").withStyle(ChatFormatting.GRAY));
        albumNameBox.setValue(prevAlbumName);
        addRenderableWidget(albumNameBox);
        createAlbumBtn = makeBtn(alb.createBtn(), JukeboxUiLabels.BTN_CREATE, b -> createAlbum());
        renameAlbumBtn = makeBtn(alb.renameBtn(), JukeboxUiLabels.BTN_RENAME, b -> renameSelectedAlbum());
        addTrackToggleBtn =
                makeBtn(
                        alb.addTrackToggleBtn(),
                        JukeboxUiLabels.BTN_ADD_TRACK,
                        b -> showingAddTrackPicker = !showingAddTrackPicker);

        // Tab 2 (EQ)
        EqualizerTabLayout eq = layout.equalizer();
        profileNameBox =
                new EditBox(
                        font,
                        eq.profileNameBox().x(),
                        eq.profileNameBox().y(),
                        eq.profileNameBox().width(),
                        eq.profileNameBox().height(),
                        Component.literal("プロファイル名"));
        profileNameBox.setMaxLength(40);
        profileNameBox.setHint(Component.literal("プロファイル名…").withStyle(ChatFormatting.GRAY));
        profileNameBox.setValue(prevProfileName);
        addRenderableWidget(profileNameBox);
        profileRenameBtn = makeBtn(eq.profileRenameBtn(), JukeboxUiLabels.BTN_RENAME, b -> renameActiveEqProfile());
        profileResetBtn = makeBtn(eq.profileResetBtn(), JukeboxUiLabels.BTN_RESET, b -> resetEqTarget());
        qMinusBtn = makeBtn(eq.qMinusBtn(), "Q-", b -> stepSelectedBandQ(-0.1));
        qPlusBtn = makeBtn(eq.qPlusBtn(), "Q+", b -> stepSelectedBandQ(+0.1));
        filterTypeBtn = makeBtn(eq.filterTypeBtn(), "ピーキング", b -> cycleSelectedBandFilterType());

        // Tab 3 (Sync & Settings)
        SyncSettingsTabLayout sync = layout.syncSettings();
        headbangToggleBtn = makeBtn(sync.headbangToggleBtn(), JukeboxUiLabels.LABEL_HEADBANG_ON, b -> toggleHeadbang());
        syncAllowToggleBtn = makeBtn(sync.syncAllowToggleBtn(), JukeboxUiLabels.LABEL_SYNC_ALLOW_ON, b -> toggleAllowSync());
        backpackToggleBtn =
                makeBtn(
                        sync.backpackStatusRect(),
                        "背負い切替",
                        b -> JukeboxNetworking.sendControl(instanceId, "TOGGLE_BACKPACK", -1L));
        hudEditBtn =
                makeBtn(
                        sync.hudEditBtn(),
                        JukeboxUiLabels.BTN_HUD_EDIT,
                        b -> {
                            Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
                            if (mc != null && mc.gui != null) {
                                mc.gui.setScreen(new CombatHudLayoutScreen(this, CombatHudLayout.HudPart.JUKEBOX_HUD));
                            }
                        });

        // Tab 4 (Discover: In-Game Search & Per-User Subscriptions)
        DiscoverTabLayout disc = layout.discover();
        discoverSearchBox =
                new EditBox(
                        font,
                        disc.searchBox().x(),
                        disc.searchBox().y(),
                        disc.searchBox().width(),
                        disc.searchBox().height(),
                        Component.literal("楽曲検索"));
        discoverSearchBox.setMaxLength(100);
        discoverSearchBox.setHint(Component.literal("曲名・アーティスト名で検索…").withStyle(ChatFormatting.GRAY));
        discoverSearchBox.setValue(prevDiscoverSearch);
        addRenderableWidget(discoverSearchBox);
        discoverSearchBtn = makeBtn(disc.searchBtn(), JukeboxUiLabels.BTN_SEARCH, b -> submitCatalogSearch());

        discoverAuthPrimaryBtn = makeBtn(disc.authPrimaryBtn(), JukeboxUiLabels.BTN_OAUTH_LOGIN, b -> handleSubPrimaryAuthClick());
        discoverAuthSecondaryBtn = makeBtn(disc.authSecondaryBtn(), JukeboxUiLabels.BTN_OAUTH_CONFIG, b -> handleSubSecondaryAuthClick());

        discoverSubInputBox =
                new EditBox(
                        font,
                        disc.subInputBox().x(),
                        disc.subInputBox().y(),
                        disc.subInputBox().width(),
                        disc.subInputBox().height(),
                        Component.literal("サブスク入力"));
        discoverSubInputBox.setMaxLength(2048);
        discoverSubInputBox.setValue(prevDiscoverSubInput);
        addRenderableWidget(discoverSubInputBox);
        discoverSubActionBtn = makeBtn(disc.subActionBtn(), JukeboxUiLabels.BTN_BOOKMARK_ADD, b -> submitSubInputAction());

        discoverBackPlaylistsBtn = makeBtn(disc.backToPlaylistsBtn(), JukeboxUiLabels.BTN_BACK_LIST, b -> {
            discoverSubsScroll = 0;
            JukeboxClientMod.subscriptionClient().closeOpenedPlaylist(discoverSubProvider);
            syncWidgets();
        });
        discoverImportAllBtn = makeBtn(disc.importAllBtn(), JukeboxUiLabels.BTN_IMPORT_ALL, b -> importOpenedPlaylistAll());

        syncWidgets();
        if (activeTab == 0 || activeTab == 1) {
            JukeboxNetworking.sendRequestLibrary(JukeboxClientMod.state().library().page());
        }
    }

    private McLightDisabledButton makeBtn(Rect r, String label, net.minecraft.client.gui.components.Button.OnPress onPress) {
        return addRenderableWidget(
                new McLightDisabledButton(r.x(), r.y(), r.width(), r.height(), Component.literal(label), onPress));
    }

    private void switchTab(int tab) {
        if (tab < 0 || tab > 4 || tab == activeTab) {
            return;
        }
        activeTab = tab;
        draggingBand = -1;
        draggingVolumeSlider = -1;
        syncWidgets();
        if (activeTab == 0 || activeTab == 1) {
            JukeboxNetworking.sendRequestLibrary(JukeboxClientMod.state().library().page());
        }
    }

    private void syncWidgets() {
        if (layout == null) {
            return;
        }
        JukeboxClientState state = JukeboxClientMod.state();
        JukeboxClientState.ClientJukeboxSession primary = findDockSession(state);
        boolean syncActive = isSyncActive(state, primary);
        boolean canControlTransport = !syncActive && (isOwner || (primary != null && JukeboxClientMod.audioEngine().isOwn(primary)));

        if (prevTrackBtn != null) prevTrackBtn.active = canControlTransport;
        if (playPauseBtn != null) playPauseBtn.active = canControlTransport;
        if (stopTrackBtn != null) stopTrackBtn.active = canControlTransport;
        if (nextTrackBtn != null) nextTrackBtn.active = canControlTransport;
        if (syncStopBtn != null) {
            syncStopBtn.visible = syncActive;
            syncStopBtn.active = syncActive;
        }

        boolean inLib = activeTab == 0;
        JukeboxClientState.LibrarySnapshot lib = state.library();
        if (urlBox != null) {
            urlBox.visible = inLib;
            urlBox.active = inLib;
            urlBox.setEditable(inLib);
            if (!inLib) urlBox.setFocused(false);
        }
        if (addSingleBtn != null) {
            addSingleBtn.visible = inLib;
            addSingleBtn.active = inLib;
        }
        if (addPlaylistBtn != null) {
            addPlaylistBtn.visible = inLib;
            addPlaylistBtn.active = inLib;
        }
        if (prevPageBtn != null) {
            prevPageBtn.visible = inLib;
            prevPageBtn.active = inLib && lib.page() > 0;
        }
        if (nextPageBtn != null) {
            nextPageBtn.visible = inLib;
            nextPageBtn.active = inLib && lib.page() + 1 < lib.totalPages();
        }

        boolean inAlbum = activeTab == 1;
        boolean hasSelectedAlbum = !selectedAlbumId.isBlank();
        if (albumNameBox != null) {
            albumNameBox.visible = inAlbum;
            albumNameBox.active = inAlbum;
            albumNameBox.setEditable(inAlbum);
            if (!inAlbum) albumNameBox.setFocused(false);
        }
        if (createAlbumBtn != null) {
            createAlbumBtn.visible = inAlbum;
            createAlbumBtn.active = inAlbum;
        }
        if (renameAlbumBtn != null) {
            renameAlbumBtn.visible = inAlbum;
            renameAlbumBtn.active = inAlbum && hasSelectedAlbum;
        }
        if (addTrackToggleBtn != null) {
            addTrackToggleBtn.visible = inAlbum;
            addTrackToggleBtn.active = inAlbum && hasSelectedAlbum;
            addTrackToggleBtn.setMessage(Component.literal(showingAddTrackPicker ? "曲一覧へ" : JukeboxUiLabels.BTN_ADD_TRACK));
        }

        boolean inEq = activeTab == 2;
        PlayerEqState eqState = state.settings().eq();
        EqProfile curEq = editingOthersEq ? EqPolicy.resolveListenerEq(eqState, false) : eqState.activeOwnProfile();
        EqBand selBand = curEq.bands().get(Math.max(0, Math.min(9, selectedBandIndex)));
        if (profileNameBox != null) {
            boolean editableProfile = inEq && !editingOthersEq && !curEq.builtIn();
            profileNameBox.visible = inEq;
            profileNameBox.active = editableProfile;
            profileNameBox.setEditable(editableProfile);
            if (!editableProfile) profileNameBox.setFocused(false);
        }
        if (profileRenameBtn != null) {
            profileRenameBtn.visible = inEq;
            profileRenameBtn.active = inEq && !editingOthersEq && !curEq.builtIn();
        }
        if (profileResetBtn != null) {
            profileResetBtn.visible = inEq;
            profileResetBtn.active = inEq && (editingOthersEq ? eqState.othersOverrideEnabled() : !DefaultEqProfiles.FLAT.id().equals(eqState.activeProfileId()));
        }
        if (qMinusBtn != null) {
            qMinusBtn.visible = inEq;
            qMinusBtn.active = inEq && selBand.q() > EqBand.MIN_Q + 1e-4;
        }
        if (qPlusBtn != null) {
            qPlusBtn.visible = inEq;
            qPlusBtn.active = inEq && selBand.q() < EqBand.MAX_Q - 1e-4;
        }
        if (filterTypeBtn != null) {
            filterTypeBtn.visible = inEq;
            filterTypeBtn.active = inEq;
            filterTypeBtn.setMessage(Component.literal(JukeboxUiLabels.formatFilterType(selBand.type().name())));
        }

        boolean inSync = activeTab == 3;
        PlayerJukeboxSettings settings = state.settings();
        if (headbangToggleBtn != null) {
            headbangToggleBtn.visible = inSync;
            headbangToggleBtn.active = inSync;
            headbangToggleBtn.setMessage(
                    Component.literal(settings.mobHeadbangEnabled() ? JukeboxUiLabels.LABEL_HEADBANG_ON : JukeboxUiLabels.LABEL_HEADBANG_OFF));
        }
        if (syncAllowToggleBtn != null) {
            syncAllowToggleBtn.visible = inSync;
            syncAllowToggleBtn.active = inSync;
            syncAllowToggleBtn.setMessage(
                    Component.literal(settings.allowSyncListen() ? JukeboxUiLabels.LABEL_SYNC_ALLOW_ON : JukeboxUiLabels.LABEL_SYNC_ALLOW_OFF));
        }
        if (backpackToggleBtn != null) {
            backpackToggleBtn.visible = inSync;
            backpackToggleBtn.active = inSync;
            boolean backpackActive = primary != null && primary.mode() == JukeboxClientState.SessionMode.BACKPACK && JukeboxClientMod.audioEngine().isOwn(primary);
            backpackToggleBtn.setMessage(Component.literal(backpackActive ? "背負い: ON" : "背負い切替"));
        }
        if (hudEditBtn != null) {
            hudEditBtn.visible = inSync;
            hudEditBtn.active = inSync;
        }

        boolean inDiscover = activeTab == 4;
        boolean inDiscSearch = inDiscover && !discoverSubsMode;
        boolean inDiscSubs = inDiscover && discoverSubsMode;
        JukeboxSubscriptionClient subClient = JukeboxClientMod.subscriptionClient();
        JukeboxSubscriptionStore.ProviderAccount subAcc = subClient.store().account(discoverSubProvider);
        JukeboxSubscriptionClient.ProviderUiState subState = subClient.state(discoverSubProvider);
        boolean authPending = subClient.isAuthPending(discoverSubProvider);
        boolean viewingTracks = inDiscSubs && subState.openedPlaylist() != null;
        boolean ytConnectedNoConfig = discoverSubProvider == SubscriptionProvider.YOUTUBE
                && subAcc.isConnected() && !discoverConfigMode;
        boolean showSubInput = inDiscSubs && !viewingTracks && !ytConnectedNoConfig;

        if (discoverSearchBox != null) {
            discoverSearchBox.visible = inDiscSearch;
            discoverSearchBox.active = inDiscSearch;
            discoverSearchBox.setEditable(inDiscSearch);
            if (!inDiscSearch) discoverSearchBox.setFocused(false);
        }
        if (discoverSearchBtn != null) {
            discoverSearchBtn.visible = inDiscSearch;
            discoverSearchBtn.active = inDiscSearch;
        }
        if (discoverAuthPrimaryBtn != null) {
            discoverAuthPrimaryBtn.visible = inDiscSubs;
            discoverAuthPrimaryBtn.active = inDiscSubs && !subState.loading()
                    && (subAcc.isConnected() || subAcc.hasClientConfig());
            String priLabel = subAcc.isConnected()
                    ? JukeboxUiLabels.BTN_OAUTH_REFRESH
                    : (discoverSubProvider == SubscriptionProvider.APPLE_MUSIC
                            ? JukeboxUiLabels.BTN_MUSICKIT_LOGIN
                            : JukeboxUiLabels.BTN_OAUTH_LOGIN);
            discoverAuthPrimaryBtn.setMessage(Component.literal(priLabel));
        }
        if (discoverAuthSecondaryBtn != null) {
            boolean showSec = inDiscSubs
                    && (authPending
                            || subAcc.isConnected()
                            || discoverSubProvider != SubscriptionProvider.YOUTUBE);
            discoverAuthSecondaryBtn.visible = showSec;
            discoverAuthSecondaryBtn.active = showSec;
            String secLabel = authPending
                    ? JukeboxUiLabels.BTN_CANCEL_AUTH
                    : (subAcc.isConnected()
                            ? JukeboxUiLabels.BTN_OAUTH_LOGOUT
                            : (discoverConfigMode ? "戻る" : JukeboxUiLabels.BTN_OAUTH_CONFIG));
            discoverAuthSecondaryBtn.setMessage(Component.literal(secLabel));
        }
        boolean inputIsConfig = discoverConfigMode
                || (discoverSubProvider == SubscriptionProvider.YOUTUBE && !subAcc.isConnected());
        if (discoverSubInputBox != null) {
            discoverSubInputBox.visible = showSubInput;
            discoverSubInputBox.active = showSubInput && !subState.loading();
            discoverSubInputBox.setEditable(showSubInput && !subState.loading());
            if (!showSubInput || subState.loading()) discoverSubInputBox.setFocused(false);
            if (showSubInput) {
                String hint = inputIsConfig
                        ? (discoverSubProvider == SubscriptionProvider.APPLE_MUSIC
                                ? "Apple Developer Token を貼付…"
                                : discoverSubProvider.displayName() + " Client ID を貼付…")
                        : "公開プレイリスト / アルバム URL を貼付…";
                discoverSubInputBox.setHint(Component.literal(hint).withStyle(ChatFormatting.GRAY));
            }
        }
        if (discoverSubActionBtn != null) {
            discoverSubActionBtn.visible = showSubInput;
            discoverSubActionBtn.active = showSubInput && !subState.loading();
            discoverSubActionBtn.setMessage(Component.literal(
                    inputIsConfig ? JukeboxUiLabels.BTN_SAVE_CONFIG : JukeboxUiLabels.BTN_BOOKMARK_ADD));
        }
        if (discoverBackPlaylistsBtn != null) {
            discoverBackPlaylistsBtn.visible = viewingTracks;
            discoverBackPlaylistsBtn.active = viewingTracks;
        }
        if (discoverImportAllBtn != null) {
            discoverImportAllBtn.visible = viewingTracks;
            boolean canImportAll = viewingTracks
                    && subState.openedPlaylist() != null
                    && canImportPlaylistDirectly(subState.openedPlaylist());
            discoverImportAllBtn.active = canImportAll;
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            if (layout == null) {
                layout = JukeboxLayoutMath.compute(width, height);
            }
            syncWidgets();
            long nowMs = System.currentTimeMillis();
            long nowNanos = System.nanoTime();
            double dtSec = lastFrameNanos == 0L ? (1.0 / 60.0) : (nowNanos - lastFrameNanos) / 1_000_000_000.0;
            lastFrameNanos = nowNanos;

            Rect lp = layout.leftDock();
            Rect rp = layout.rightTray();
            McGuiChrome.drawTexturedContainerPanel(g, lp.x(), lp.y(), lp.width(), lp.height());
            McGuiChrome.drawTexturedContainerPanel(g, rp.x(), rp.y(), rp.width(), rp.height());

            List<Component> tooltip = new ArrayList<>();
            renderLeftDock(g, mouseX, mouseY, nowMs, dtSec, tooltip);

            switch (activeTab) {
                case 0 -> renderLibraryTab(g, mouseX, mouseY, tooltip);
                case 1 -> renderAlbumTab(g, mouseX, mouseY, tooltip);
                case 2 -> renderEqTab(g, mouseX, mouseY, tooltip);
                case 3 -> renderSyncSettingsTab(g, mouseX, mouseY, tooltip);
                case 4 -> renderDiscoverTab(g, mouseX, mouseY, tooltip);
                default -> {}
            }

            super.extractRenderState(g, mouseX, mouseY, partialTick);

            if (tooltip.isEmpty()) {
                collectWidgetTooltips(mouseX, mouseY, tooltip);
            }
            if (!tooltip.isEmpty()) {
                g.setComponentTooltipForNextFrame(font, tooltip, mouseX, mouseY);
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("JukeboxSettingsScreen render failed", t);
            }
        }
    }

    private void collectWidgetTooltips(int mouseX, int mouseY, List<Component> tooltip) {
        LeftDockLayout left = layout.left();
        List<Rect> tb = left.transportButtons();
        if (backToMenuBtn != null && backToMenuBtn.visible && layout.backToMenuButton().contains(mouseX, mouseY)) {
            String lockReason = HubMenuReturnGuard.lockReason(this);
            tooltip.add(Component.literal(
                    lockReason.isBlank() ? "ふぐメニュー (/menu) へ戻る" : lockReason));
        } else if (tb.get(0).contains(mouseX, mouseY)) {
            tooltip.add(Component.literal("前の曲へ"));
        } else if (tb.get(1).contains(mouseX, mouseY)) {
            tooltip.add(Component.literal("再生 / 一時停止"));
        } else if (tb.get(2).contains(mouseX, mouseY)) {
            tooltip.add(Component.literal("停止"));
        } else if (tb.get(3).contains(mouseX, mouseY)) {
            tooltip.add(Component.literal("次の曲へ"));
        } else if (syncStopBtn != null && syncStopBtn.visible && left.syncStopButton().contains(mouseX, mouseY)) {
            tooltip.add(Component.literal("ホストとの同期聴取を終了します"));
        }
    }

    // ======================== LEFT SLIM DOCK ========================

    private void renderLeftDock(
            GuiGraphicsExtractor g,
            int mouseX,
            int mouseY,
            long nowMs,
            double dtSec,
            List<Component> tooltip) {
        JukeboxClientState state = JukeboxClientMod.state();
        JukeboxClientState.ClientJukeboxSession session = findDockSession(state);
        LeftDockLayout left = layout.left();

        // 1. Spruce wood header bar with magic indigo ribbon
        Rect hdr = left.headerRect();
        McGuiChrome.drawWoodHeaderBar(g, hdr.x(), hdr.y(), hdr.width(), hdr.height(), McUiPalette.traderAccent("magic"));
        String roleText = isSyncActive(state, session) ? "同期" : (isOwner ? "所有" : "聴取");
        int roleW = font.width(roleText);
        int textLeft = hdr.x() + 9;
        int maxTitleW = Math.max(16, hdr.right() - 4 - roleW - 3 - textLeft);
        int ty = hdr.y() + Math.max(2, (hdr.height() - 8) / 2);
        g.text(font, trimText("♪ ジュークボックス", maxTitleW), textLeft, ty, McUiPalette.WOOD_HEADER_TEXT, true);
        g.text(font, roleText, hdr.right() - 4 - roleW, ty, isSyncActive(state, session) ? McUiPalette.DARK_GREEN : McUiPalette.DARK_GOLD, true);

        // 2. Square cover stage (72x72) + source/sync badge
        Rect stage = left.coverStageRect();
        McGuiChrome.drawStageWell(g, stage.x(), stage.y(), stage.width(), stage.height());
        TrackMeta track = session == null ? null : session.track();
        String coverHash = track == null ? "" : track.coverHash();
        Identifier coverTex = JukeboxClientMod.coverCache().getOrLoad(coverHash);
        if (coverTex != null) {
            int pad = 2;
            int cs = Math.max(8, stage.width() - pad * 2);
            g.blit(RenderPipelines.GUI_TEXTURED, coverTex, stage.x() + pad, stage.y() + pad, 0f, 0f, cs, cs, cs, cs, cs, cs);
        } else {
            int cx = stage.x() + Math.max(2, (stage.width() - 32) / 2);
            int cy = stage.y() + Math.max(2, (stage.height() - 32) / 2);
            var pose = g.pose();
            pose.pushMatrix();
            try {
                pose.translate(cx, cy);
                pose.scale(2.0f, 2.0f);
                g.item(jukeboxStack(), 0, 0);
            } finally {
                pose.popMatrix();
            }
        }
        // 3. Parchment now-playing card (dark ink, shadow=false; source/sync badge placed inside card top row)
        Rect info = left.infoCardRect();
        boolean syncActive = isSyncActive(state, session);
        McGuiChrome.drawParchmentSpeechBox(g, info.x(), info.y(), info.width(), info.height(), 0, syncActive, false);
        String badgeLabel = resolveDockBadgeLabel(state, session);
        int badgeCol =
                syncActive
                        ? McUiPalette.BAR_GOOD
                        : (session != null && JukeboxClientMod.audioEngine().isOwn(session)
                                ? McUiPalette.CREATIVE_TAB_GOLD
                                : McUiPalette.DARK_TEXT_PRIMARY);
        String title;
        String artist;
        long durationMs;
        long clockMs;
        boolean paused = session != null && session.paused();
        if (session == null) {
            title = "再生停止中";
            artist = "ライブラリから曲を選択";
            durationMs = 0L;
            clockMs = 0L;
        } else if (session.mode() == JukeboxClientState.SessionMode.VANILLA_DISC) {
            title = session.discSoundId().isBlank() ? JukeboxUiLabels.LABEL_VANILLA_DISC : session.discSoundId();
            artist = "Minecraft Disc (EQ有効)";
            durationMs = 0L;
            clockMs = JukeboxClientMod.audioEngine().audioClockMs(session.sessionId(), nowMs);
        } else if (track != null) {
            title = track.title().isBlank() ? "無題のトラック" : track.title();
            artist = track.artist().isBlank() ? "Unknown Artist" : track.artist();
            durationMs = track.durationMs();
            clockMs = JukeboxClientMod.audioEngine().audioClockMs(session.sessionId(), nowMs);
        } else {
            title = "再生中";
            artist = "";
            durationMs = 0L;
            clockMs = 0L;
        }
        int infoTextW = Math.max(20, info.width() - 8);
        String timeText =
                durationMs > 0L
                        ? JukeboxUiLabels.formatDurationMs(clockMs) + " / " + JukeboxUiLabels.formatDurationMs(durationMs)
                        : JukeboxUiLabels.formatDurationMs(clockMs);
        float badgeScale = 0.74f;
        if (info.height() >= 44) {
            String badgeTrimmed = trimText(badgeLabel, Math.max(16, Math.round((infoTextW - 6) / badgeScale)));
            int bw = Math.min(infoTextW, Math.round(font.width(badgeTrimmed) * badgeScale) + 6);
            int bx = info.x() + 4;
            int by = info.y() + 2;
            g.fill(bx, by, bx + bw, by + 10, McUiPalette.STAGE_BADGE_BG);
            g.outline(bx, by, bw, 10, McUiPalette.WOOD_BORDER_DARK);
            drawScaledText(g, badgeTrimmed, bx + 3, by + 2, badgeScale, badgeCol, true);

            String shownTitle = trimText((paused ? "⏸ " : "") + title, infoTextW);
            g.text(font, shownTitle, info.x() + 4, info.y() + 14, McUiPalette.PARCHMENT_TEXT, false);
            String shownArtist = trimText(artist, Math.round(infoTextW / 0.78f));
            drawScaledText(g, shownArtist, info.x() + 4, info.y() + 24, 0.78f, McUiPalette.TEXT_SECONDARY, false);
            drawScaledText(g, timeText, info.x() + 4, info.y() + 32, 0.78f, McUiPalette.PARCHMENT_TEXT, false);
        } else {
            String shownTitle = trimText((paused ? "⏸ " : "") + title, infoTextW);
            g.text(font, shownTitle, info.x() + 4, info.y() + 3, McUiPalette.PARCHMENT_TEXT, false);
            String shownArtist = trimText(artist, Math.round(infoTextW / 0.78f));
            drawScaledText(g, shownArtist, info.x() + 4, info.y() + 13, 0.78f, McUiPalette.TEXT_SECONDARY, false);
            drawScaledText(g, timeText, info.x() + 4, info.y() + 23, 0.76f, McUiPalette.PARCHMENT_TEXT, false);
            int timeW = Math.round(font.width(timeText) * 0.72f) + 4;
            int availBadgeW = Math.max(18, infoTextW - timeW);
            String badgeTrimmed = trimText(badgeLabel, Math.max(12, Math.round((availBadgeW - 6) / 0.70f)));
            int bw = Math.min(availBadgeW, Math.round(font.width(badgeTrimmed) * 0.70f) + 6);
            int bx = info.right() - 4 - bw;
            int by = info.y() + 22;
            g.fill(bx, by, bx + bw, by + 8, McUiPalette.STAGE_BADGE_BG);
            g.outline(bx, by, bw, 8, McUiPalette.WOOD_BORDER_DARK);
            drawScaledText(g, badgeTrimmed, bx + 3, by + 1, 0.70f, badgeCol, true);
        }
        float progress = durationMs > 0L ? Math.max(0.0f, Math.min(1.0f, (float) clockMs / (float) durationMs)) : 0.0f;
        McGuiChrome.drawProgressBar(
                g,
                info.x() + 4,
                info.bottom() - 8,
                info.width() - 8,
                5,
                progress,
                paused ? McUiPalette.BAR_MID : McUiPalette.BAR_GOOD);
        if (info.contains(mouseX, mouseY) && session != null) {
            tooltip.add(Component.literal(title).withStyle(ChatFormatting.GOLD));
            if (!artist.isBlank()) {
                tooltip.add(Component.literal(artist).withStyle(ChatFormatting.GRAY));
            }
            tooltip.add(Component.literal(badgeLabel + " · " + timeText).withStyle(ChatFormatting.WHITE));
        }

        // 4. Recessed dark well 16-bar non-neon warm visualizer
        Rect vizWell = left.vizWellRect();
        McGuiChrome.drawDarkCounter(g, vizWell.x(), vizWell.y(), vizWell.width(), vizWell.height());
        if (session != null && !session.paused()) {
            VisualizerLookaheadBuffer buf = state.vizBuffer(session.sessionId());
            boolean own = JukeboxClientMod.audioEngine().isOwn(session);
            EffectiveEq eff = EqPolicy.resolveEffectiveStages(own, state.settings().eq(), session.emitterEq());
            float[] eqCurve = ParametricEqProcessor.computeVisualResponse16(eff);
            if (buf != null) {
                buf.sampleAt(clockMs, dtSec, eqCurve, vizScratch);
            } else {
                for (int i = 0; i < vizScratch.length; i++) {
                    vizScratch[i] *= 0.85f;
                }
            }
        } else {
            for (int i = 0; i < vizScratch.length; i++) {
                vizScratch[i] *= 0.85f;
            }
        }
        List<Rect> bars = left.vizBarRects(JukeboxLayoutMath.VIZ_BAR_COUNT);
        for (int i = 0; i < bars.size(); i++) {
            Rect br = bars.get(i);
            float val = Math.max(0.08f, Math.min(1.0f, vizScratch[i]));
            int barH = Math.max(1, Math.round(br.height() * val));
            int top = br.bottom() - barH;
            int barColor = (i % 4 == 3) ? McUiPalette.BAR_GOOD : McUiPalette.CREATIVE_TAB_GOLD;
            g.fill(br.x(), top, br.right(), br.bottom(), barColor);
            if (barH >= 3) {
                g.fill(br.x(), top, br.right(), top + 1, McUiPalette.TAB_ACTIVE_LIGHT);
            }
        }
    }

    // ======================== TAB 0: LIBRARY ========================

    private void renderLibraryTab(GuiGraphicsExtractor g, int mouseX, int mouseY, List<Component> tooltip) {
        JukeboxClientState state = JukeboxClientMod.state();
        LibraryTabLayout libLayout = layout.library();

        // Ingest status strip (Japanese only via JukeboxUiLabels.formatIngestState)
        Rect strip = libLayout.statusStrip();
        McGuiChrome.drawParchmentSpeechBox(g, strip.x(), strip.y(), strip.width(), strip.height(), 0, false, false);
        JukeboxClientState.IngestStatus st = state.ingestStatus();
        String stripText;
        int stripColor;
        if (st != null && !"IDLE".equalsIgnoreCase(st.state()) && !st.state().isBlank()) {
            String jpState = JukeboxUiLabels.formatIngestState(st.state());
            stripText =
                    jpState
                            + (st.trackTitle().isBlank() ? "" : ": " + st.trackTitle())
                            + (st.message().isBlank() ? "" : " — " + st.message());
            stripColor =
                    switch (st.state().toUpperCase(Locale.ROOT)) {
                        case "DONE" -> McUiPalette.TEXT_SELL_GREEN;
                        case "ERROR" -> McUiPalette.TEXT_DANGER;
                        default -> McUiPalette.TEXT_ACCENT_BLUE;
                    };
        } else {
            stripText = "URLを入力して「単曲追加」または「プレイリスト」で追加";
            stripColor = McUiPalette.TEXT_SECONDARY;
        }
        g.text(
                font,
                trimText(stripText, Math.max(16, strip.width() - 8)),
                strip.x() + 4,
                strip.y() + Math.max(2, (strip.height() - 8) / 2),
                stripColor,
                false);
        if (strip.contains(mouseX, mouseY) && font.width(stripText) > strip.width() - 8) {
            tooltip.add(Component.literal(stripText));
        }

        // #8B8B8B recessed well track list
        Rect well = libLayout.trackListWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);
        JukeboxClientState.LibrarySnapshot lib = state.library();
        List<TrackMeta> tracks = lib.tracks();
        List<Rect> rows = libLayout.trackRows(LIBRARY_VISIBLE_ROWS);
        int maxScroll = Math.max(0, tracks.size() - rows.size());
        libraryScroll = Math.max(0, Math.min(maxScroll, libraryScroll));

        JukeboxClientState.ClientJukeboxSession dockSession = findDockSession(state);
        String activeTrackId =
                dockSession != null && dockSession.track() != null ? dockSession.track().trackId() : "";

        if (tracks.isEmpty()) {
            String emptyMsg = "曲がありません。上のURL欄から追加してください";
            int ex = well.x() + Math.max(4, (well.width() - font.width(emptyMsg)) / 2);
            g.text(font, emptyMsg, ex, well.y() + well.height() / 2 - 4, McUiPalette.DARK_TEXT_PRIMARY, true);
        } else {
            for (int i = 0; i < rows.size(); i++) {
                int idx = libraryScroll + i;
                if (idx >= tracks.size()) {
                    break;
                }
                TrackMeta t = tracks.get(idx);
                Rect row = rows.get(i);
                boolean hovered = row.contains(mouseX, mouseY);
                boolean isPlaying = t.trackId().equals(activeTrackId);
                McGuiChrome.drawStoneCard(
                        g,
                        row.x(),
                        row.y(),
                        row.width(),
                        row.height(),
                        hovered,
                        false,
                        isPlaying ? McUiPalette.BAR_GOOD : McUiPalette.ACCENT_NONE);

                int covSize = Math.min(20, row.height() - 4);
                int covX = row.x() + 4;
                int covY = row.y() + Math.max(1, (row.height() - covSize) / 2);
                drawRowCover(g, covX, covY, covSize, t.coverHash());

                int refetchW = 62;
                int playW = 34;
                int btnH = Math.min(16, row.height() - 4);
                int btnY = row.y() + Math.max(2, (row.height() - btnH) / 2);
                Rect refetchRect = new Rect(row.right() - 3 - refetchW, btnY, refetchW, btnH);
                Rect playRect = new Rect(refetchRect.x() - 2 - playW, btnY, playW, btnH);

                int textX = covX + covSize + 4;
                int textMaxW = Math.max(20, playRect.x() - 4 - textX);
                String titleShown = trimText(t.title(), textMaxW);
                g.text(font, titleShown, textX, row.y() + 3, McUiPalette.TEXT_PRIMARY, false);
                String sub =
                        (t.artist().isBlank() ? "Unknown" : t.artist())
                                + " · "
                                + JukeboxUiLabels.formatDurationMs(t.durationMs());
                drawScaledText(
                        g,
                        trimText(sub, Math.round(textMaxW / 0.78f)),
                        textX,
                        row.y() + 14,
                        0.78f,
                        McUiPalette.TEXT_SECONDARY,
                        false);

                drawStoneActionPill(
                        g,
                        playRect,
                        "▶ 再生",
                        playRect.contains(mouseX, mouseY),
                        true,
                        McUiPalette.TEXT_SELL_GREEN);
                drawStoneActionPill(
                        g,
                        refetchRect,
                        JukeboxUiLabels.BTN_REFETCH_COVER,
                        refetchRect.contains(mouseX, mouseY),
                        true,
                        McUiPalette.TEXT_PRIMARY);

                if (refetchRect.contains(mouseX, mouseY)) {
                    tooltip.add(Component.literal("ジャケット画像とメタデータを再取得"));
                } else if (playRect.contains(mouseX, mouseY)) {
                    tooltip.add(Component.literal("再生: " + t.title()));
                } else if (hovered) {
                    tooltip.add(Component.literal(t.title()).withStyle(ChatFormatting.GOLD));
                    tooltip.add(Component.literal(sub).withStyle(ChatFormatting.GRAY));
                }
            }
        }

        // Page footer label
        Rect pRect = libLayout.pageLabelRect();
        String pageLabel = JukeboxUiLabels.formatPageLabel(lib.page(), lib.totalPages(), tracks.size());
        int lx = pRect.x() + Math.max(0, (pRect.width() - font.width(pageLabel)) / 2);
        int ly = pRect.y() + Math.max(2, (pRect.height() - 8) / 2);
        g.text(font, trimText(pageLabel, pRect.width()), lx, ly, McUiPalette.TEXT_TITLE, false);
    }

    // ======================== TAB 1: ALBUMS ========================

    private void renderAlbumTab(GuiGraphicsExtractor g, int mouseX, int mouseY, List<Component> tooltip) {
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

        AlbumTabLayout alb = layout.album();
        Rect leftWell = alb.albumListWell();
        Rect rightWell = alb.albumTracksWell();
        McGuiChrome.drawInsetWell(g, leftWell.x(), leftWell.y(), leftWell.width(), leftWell.height(), McUiPalette.WELL_BG);
        McGuiChrome.drawInsetWell(g, rightWell.x(), rightWell.y(), rightWell.width(), rightWell.height(), McUiPalette.WELL_BG);

        // Dark counter headers inside both wells
        McGuiChrome.drawDarkCounter(g, leftWell.x() + 1, leftWell.y() + 1, leftWell.width() - 2, LIST_HEADER_H);
        g.text(
                font,
                trimText("アルバム (" + albums.size() + ")", leftWell.width() - 8),
                leftWell.x() + 4,
                leftWell.y() + 3,
                McUiPalette.DARK_GOLD,
                true);

        Rect albumBody = albumListBodyRect(leftWell);
        List<Rect> albumRows = verticalRowsIn(albumBody, ALBUM_LIST_VISIBLE_ROWS, 2, 2);
        albumListScroll = Math.max(0, Math.min(Math.max(0, albums.size() - albumRows.size()), albumListScroll));
        for (int i = 0; i < albumRows.size(); i++) {
            int idx = albumListScroll + i;
            if (idx >= albums.size()) {
                break;
            }
            Album a = albums.get(idx);
            Rect row = albumRows.get(i);
            boolean isSel = a.albumId().equals(selectedAlbumId);
            boolean hovered = row.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(
                    g,
                    row.x(),
                    row.y(),
                    row.width(),
                    row.height(),
                    hovered || isSel,
                    false,
                    isSel ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE);
            g.text(
                    font,
                    trimText(a.name(), Math.max(16, row.width() - 11)),
                    row.x() + 7,
                    row.y() + 4,
                    McUiPalette.TEXT_PRIMARY,
                    false);

            int btnY = row.bottom() - 14;
            Rect playRect = new Rect(row.x() + 7, btnY, 34, 12);
            Rect delRect = new Rect(row.right() - 33, btnY, 30, 12);
            String countStr = a.trackIds().size() + "曲";
            drawScaledText(g, countStr, playRect.right() + 3, btnY + 2, 0.72f, McUiPalette.TEXT_SECONDARY, false);
            drawStoneActionPill(g, playRect, "▶再生", playRect.contains(mouseX, mouseY), true, McUiPalette.TEXT_SELL_GREEN);
            drawStoneActionPill(g, delRect, JukeboxUiLabels.BTN_DELETE, delRect.contains(mouseX, mouseY), true, McUiPalette.TEXT_DANGER);

            if (delRect.contains(mouseX, mouseY)) {
                tooltip.add(Component.literal("アルバムを削除: " + a.name()).withStyle(ChatFormatting.RED));
            } else if (playRect.contains(mouseX, mouseY)) {
                tooltip.add(Component.literal("アルバムを再生: " + a.name()));
            } else if (hovered) {
                tooltip.add(Component.literal(a.name() + " (" + a.trackIds().size() + " 曲)"));
            }
        }

        // Right well: selected album tracks or add-track picker
        McGuiChrome.drawDarkCounter(g, rightWell.x() + 1, rightWell.y() + 1, rightWell.width() - 2, LIST_HEADER_H);
        if (selected == null) {
            g.text(font, "アルバム未選択", rightWell.x() + 4, rightWell.y() + 3, McUiPalette.DARK_TEXT_MUTED, true);
            String msg = "左からアルバムを選択または作成";
            int mx = rightWell.x() + Math.max(4, (rightWell.width() - font.width(msg)) / 2);
            g.text(font, msg, mx, rightWell.y() + rightWell.height() / 2 - 4, McUiPalette.DARK_TEXT_PRIMARY, true);
            return;
        }

        String rightHeader = showingAddTrackPicker ? "「" + selected.name() + "」に追加" : "収録曲: " + selected.name();
        g.text(
                font,
                trimText(rightHeader, rightWell.width() - 8),
                rightWell.x() + 4,
                rightWell.y() + 3,
                McUiPalette.DARK_TEXT_PRIMARY,
                true);

        Map<String, TrackMeta> byId = new LinkedHashMap<>();
        for (TrackMeta t : lib.tracks()) {
            byId.put(t.trackId(), t);
        }
        Rect tracksBody = albumListBodyRect(rightWell);
        List<Rect> trackRows = verticalRowsIn(tracksBody, ALBUM_TRACK_VISIBLE_ROWS, 2, 2);

        if (showingAddTrackPicker) {
            List<TrackMeta> tracks = lib.tracks();
            albumTrackScroll = Math.max(0, Math.min(Math.max(0, tracks.size() - trackRows.size()), albumTrackScroll));
            for (int i = 0; i < trackRows.size(); i++) {
                int idx = albumTrackScroll + i;
                if (idx >= tracks.size()) {
                    break;
                }
                TrackMeta t = tracks.get(idx);
                Rect row = trackRows.get(i);
                boolean hovered = row.contains(mouseX, mouseY);
                McGuiChrome.drawStoneCard(g, row.x(), row.y(), row.width(), row.height(), hovered, false, McUiPalette.ACCENT_NONE);
                Rect addRect = new Rect(row.right() - 40, row.y() + 2, 37, Math.max(10, row.height() - 4));
                int maxTitleW = Math.max(16, addRect.x() - 4 - (row.x() + 4));
                g.text(font, trimText(t.title(), maxTitleW), row.x() + 4, row.y() + Math.max(2, (row.height() - 8) / 2), McUiPalette.TEXT_PRIMARY, false);
                drawStoneActionPill(g, addRect, "+ 追加", addRect.contains(mouseX, mouseY), true, McUiPalette.TEXT_SELL_GREEN);
                if (hovered) {
                    tooltip.add(Component.literal("追加: " + t.title()));
                }
            }
        } else {
            List<String> ids = selected.trackIds();
            albumTrackScroll = Math.max(0, Math.min(Math.max(0, ids.size() - trackRows.size()), albumTrackScroll));
            for (int i = 0; i < trackRows.size(); i++) {
                int idx = albumTrackScroll + i;
                if (idx >= ids.size()) {
                    break;
                }
                String tid = ids.get(idx);
                TrackMeta t = byId.get(tid);
                String fullTitle = t == null ? tid : t.title();
                String label = (idx + 1) + ". " + fullTitle;
                Rect row = trackRows.get(i);
                boolean hovered = row.contains(mouseX, mouseY);
                McGuiChrome.drawStoneCard(g, row.x(), row.y(), row.width(), row.height(), hovered, false, McUiPalette.ACCENT_NONE);

                int btnH = Math.max(10, row.height() - 4);
                int btnY = row.y() + Math.max(2, (row.height() - btnH) / 2);
                Rect remRect = new Rect(row.right() - 18, btnY, 15, btnH);
                Rect downRect = new Rect(remRect.x() - 17, btnY, 15, btnH);
                Rect upRect = new Rect(downRect.x() - 17, btnY, 15, btnH);
                int maxTitleW = Math.max(16, upRect.x() - 4 - (row.x() + 4));
                g.text(font, trimText(label, maxTitleW), row.x() + 4, row.y() + Math.max(2, (row.height() - 8) / 2), McUiPalette.TEXT_PRIMARY, false);
                drawStoneActionPill(g, upRect, "▲", upRect.contains(mouseX, mouseY), idx > 0, McUiPalette.TEXT_PRIMARY);
                drawStoneActionPill(g, downRect, "▼", downRect.contains(mouseX, mouseY), idx + 1 < ids.size(), McUiPalette.TEXT_PRIMARY);
                drawStoneActionPill(g, remRect, "✕", remRect.contains(mouseX, mouseY), true, McUiPalette.TEXT_DANGER);
                if (hovered) {
                    tooltip.add(Component.literal(label));
                }
            }
        }
    }

    // ======================== TAB 2: EQUALIZER ========================

    private void renderEqTab(GuiGraphicsExtractor g, int mouseX, int mouseY, List<Component> tooltip) {
        JukeboxClientState state = JukeboxClientMod.state();
        PlayerEqState eqState = state.settings().eq();
        EqProfile currentProfile =
                editingOthersEq ? EqPolicy.resolveListenerEq(eqState, false) : eqState.activeOwnProfile();
        EqualizerTabLayout eqLayout = layout.equalizer();

        // 1. 2x4 = all 8 default presets visible simultaneously
        List<Rect> presetCells = eqLayout.presetButtons();
        for (int i = 0; i < Math.min(DefaultEqProfiles.ALL.size(), presetCells.size()); i++) {
            EqProfile preset = DefaultEqProfiles.ALL.get(i);
            Rect cell = presetCells.get(i);
            boolean active = preset.id().equals(currentProfile.id());
            boolean hovered = cell.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(
                    g,
                    cell.x(),
                    cell.y(),
                    cell.width(),
                    cell.height(),
                    hovered,
                    false,
                    active ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE);
            if (active) {
                g.fill(cell.x() + 1, cell.y() + 1, cell.right() - 1, cell.y() + 2, McUiPalette.CREATIVE_TAB_GOLD);
                g.fill(cell.x() + 1, cell.bottom() - 2, cell.right() - 1, cell.bottom() - 1, McUiPalette.CREATIVE_TAB_GOLD);
            }
            String rawName = preset.name();
            int maxPx = Math.max(12, cell.width() - 4);
            int textCol = active ? McUiPalette.TEXT_PRICE_GOLD : McUiPalette.TEXT_PRIMARY;
            if (font.width(rawName) <= maxPx) {
                int tx = cell.x() + Math.max(2, (cell.width() - font.width(rawName)) / 2);
                int ty = cell.y() + Math.max(2, (cell.height() - 8) / 2);
                g.text(font, rawName, tx, ty, textCol, false);
            } else {
                float scale = Math.max(0.68f, Math.min(0.85f, maxPx / (float) font.width(rawName)));
                String shown = trimText(rawName, Math.max(12, Math.round(maxPx / scale)));
                float sw = font.width(shown) * scale;
                float sh = 7.0f * scale;
                int tx = cell.x() + Math.max(2, Math.round((cell.width() - sw) * 0.5f));
                int ty = cell.y() + Math.max(2, Math.round((cell.height() - sh) * 0.5f));
                drawScaledText(g, shown, tx, ty, scale, textCol, false);
            }
            if (hovered) {
                tooltip.add(Component.literal(preset.name()).withStyle(ChatFormatting.GOLD));
                tooltip.add(Component.literal("PRE " + JukeboxUiLabels.formatGainDb(preset.preampDb())).withStyle(ChatFormatting.GRAY));
            }
        }

        // 2. Mode toggle row (自分用 / 他人用 / バイパス)
        List<Rect> modeBtns = eqLayout.modeButtons();
        String othersLabel =
                eqState.othersOverrideEnabled()
                        ? JukeboxUiLabels.EQ_MODE_OTHERS + "(独自)"
                        : JukeboxUiLabels.EQ_MODE_OTHERS + "(継承)";
        boolean bypass = eqState.bypassEmitterEq();
        String bypassLabel = JukeboxUiLabels.EQ_MODE_BYPASS + (bypass ? ": ON" : ": OFF");
        drawModeCard(g, modeBtns.get(0), JukeboxUiLabels.EQ_MODE_OWN, !editingOthersEq, modeBtns.get(0).contains(mouseX, mouseY));
        drawModeCard(g, modeBtns.get(1), othersLabel, editingOthersEq, modeBtns.get(1).contains(mouseX, mouseY));
        drawModeCard(g, modeBtns.get(2), bypassLabel, bypass, modeBtns.get(2).contains(mouseX, mouseY));
        if (modeBtns.get(2).contains(mouseX, mouseY)) {
            tooltip.add(Component.literal("再生者側で掛けられた EQ を無効化して自分の EQ のみ適用します"));
        }

        // 3. Recessed dark well separating PRE (-6..+6dB) on left and 10 bands (-12..+12dB) on right
        Rect eqWell = eqLayout.eqWell();
        McGuiChrome.drawDarkCounter(g, eqWell.x(), eqWell.y(), eqWell.width(), eqWell.height());

        // Left: PRE (-6..+6dB)
        Rect preArea = eqLayout.preampAreaRect();
        Rect preTrack = eqLayout.preampSliderTrack();
        double preDb = currentProfile.preampDb();
        double preNorm = (preDb - EqProfile.MIN_PREAMP_DB) / (EqProfile.MAX_PREAMP_DB - EqProfile.MIN_PREAMP_DB);
        int preZeroY = preTrack.y() + preTrack.height() / 2;
        int preKnobY = preTrack.y() + preTrack.height() - (int) Math.round(Math.max(0.0, Math.min(1.0, preNorm)) * preTrack.height());
        int preCx = preTrack.x() + preTrack.width() / 2;
        // 0dB tick for PRE only
        g.fill(preArea.x() + 2, preZeroY, preArea.right() - 2, preZeroY + 1, McUiPalette.BAR_TRACK);
        g.fill(preCx - 1, preTrack.y(), preCx + 1, preTrack.bottom(), McUiPalette.SLOT_SHADOW);
        g.fill(preCx - 2, Math.min(preZeroY, preKnobY), preCx + 2, Math.max(preZeroY, preKnobY) + 1, McUiPalette.CREATIVE_TAB_GOLD);
        g.fill(preCx - 5, preKnobY - 2, preCx + 5, preKnobY + 3, McUiPalette.DARK_TEXT_PRIMARY);
        g.outline(preCx - 5, preKnobY - 2, 10, 5, McUiPalette.PANEL_OUTLINE);
        String preGainTxt = formatCompactGain(preDb);
        drawCenteredScaled(g, preGainTxt, preArea.x() + preArea.width() / 2, preArea.y() + 1, 0.62f, McUiPalette.CREATIVE_TAB_GOLD, true);
        drawCenteredScaled(g, JukeboxUiLabels.EQ_PREAMP_LABEL + "±6", preArea.x() + preArea.width() / 2, preArea.bottom() - 7, 0.62f, McUiPalette.DARK_TEXT_MUTED, true);
        if (preArea.contains(mouseX, mouseY)) {
            tooltip.add(Component.literal("プリアンプ (-6.0 〜 +6.0dB): " + JukeboxUiLabels.formatGainDb(preDb)));
        }

        // Carved separator between PRE and 10 bands
        int divX = (preArea.right() + eqLayout.bandsAreaRect().x()) / 2;
        g.fill(divX, eqWell.y() + 3, divX + 1, eqWell.bottom() - 3, McUiPalette.SLOT_SHADOW);
        g.fill(divX + 1, eqWell.y() + 3, divX + 2, eqWell.bottom() - 3, McUiPalette.MICRO_TAG_LIGHT);

        // Right: 10 bands (32..16k, -12..+12dB)
        Rect bandsArea = eqLayout.bandsAreaRect();
        int bandTrackTop = bandsArea.y() + 10;
        int bandTrackH = Math.max(14, bandsArea.height() - 20);
        int bandZeroY = bandTrackTop + bandTrackH / 2;
        g.fill(bandsArea.x() + 2, bandZeroY, bandsArea.right() - 2, bandZeroY + 1, McUiPalette.BAR_TRACK);

        List<Rect> bandCols = eqLayout.bandColumns();
        for (int b = 0; b < Math.min(EqProfile.BAND_COUNT, bandCols.size()); b++) {
            Rect col = bandCols.get(b);
            EqBand band = currentProfile.bands().get(b);
            boolean sel = b == selectedBandIndex;
            int cx = col.x() + col.width() / 2;
            double norm = (band.gainDb() - EqBand.MIN_GAIN_DB) / (EqBand.MAX_GAIN_DB - EqBand.MIN_GAIN_DB);
            int knobY = bandTrackTop + bandTrackH - (int) Math.round(Math.max(0.0, Math.min(1.0, norm)) * bandTrackH);

            if (sel) {
                g.fill(col.x(), bandsArea.y() + 9, col.right(), bandsArea.bottom() - 8, 0x33E0A838);
            }
            g.fill(cx - 1, bandTrackTop, cx + 1, bandTrackTop + bandTrackH, McUiPalette.SLOT_SHADOW);
            int fillCol = sel ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.BAR_GOOD;
            g.fill(cx - 2, Math.min(bandZeroY, knobY), cx + 2, Math.max(bandZeroY, knobY) + 1, fillCol);
            g.fill(cx - 4, knobY - 2, cx + 4, knobY + 3, sel ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.DARK_TEXT_PRIMARY);
            g.outline(cx - 4, knobY - 2, 8, 5, McUiPalette.PANEL_OUTLINE);

            drawCenteredScaled(g, formatCompactGain(band.gainDb()), cx, bandsArea.y() + 1, 0.58f, sel ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.DARK_TEXT_MUTED, true);
            drawCenteredScaled(g, BAND_LABELS[b], cx, bandsArea.bottom() - 7, 0.62f, sel ? McUiPalette.DARK_GOLD : McUiPalette.DARK_TEXT_MUTED, true);

            if (col.contains(mouseX, mouseY)) {
                tooltip.add(Component.literal(BAND_LABELS[b] + "Hz: " + JukeboxUiLabels.formatGainDb(band.gainDb())
                        + String.format(Locale.ROOT, " (Q=%.2f, %s)", band.q(), JukeboxUiLabels.formatFilterType(band.type().name()))));
            }
        }

        // 4. Selected band detail readout
        int safeBandIdx = Math.max(0, Math.min(BAND_LABELS.length - 1, selectedBandIndex));
        EqBand selBand = currentProfile.bands().get(safeBandIdx);
        Rect infoRect = eqLayout.bandInfoRect();
        String detail =
                BAND_LABELS[safeBandIdx] + "Hz "
                        + JukeboxUiLabels.formatGainDb(selBand.gainDb())
                        + String.format(Locale.ROOT, " Q=%.2f", selBand.q());
        g.text(
                font,
                trimText(detail, infoRect.width() - 2),
                infoRect.x() + 1,
                infoRect.y() + Math.max(2, (infoRect.height() - 8) / 2),
                McUiPalette.TEXT_PRIMARY,
                false);
    }

    private void drawModeCard(GuiGraphicsExtractor g, Rect r, String label, boolean active, boolean hovered) {
        McGuiChrome.drawStoneCard(
                g, r.x(), r.y(), r.width(), r.height(), hovered || active, false, active ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE);
        if (active) {
            g.fill(r.x() + 1, r.y() + 1, r.right() - 1, r.y() + 2, McUiPalette.CREATIVE_TAB_GOLD);
        }
        String s = trimText(label, Math.max(12, r.width() - 8));
        int tx = r.x() + Math.max(4, (r.width() - font.width(s)) / 2);
        int ty = r.y() + Math.max(2, (r.height() - 8) / 2);
        g.text(font, s, tx, ty, active ? McUiPalette.TEXT_PRICE_GOLD : McUiPalette.TEXT_PRIMARY, false);
    }

    // ======================== TAB 3: SYNC & SETTINGS ========================

    private void renderSyncSettingsTab(GuiGraphicsExtractor g, int mouseX, int mouseY, List<Component> tooltip) {
        JukeboxClientState state = JukeboxClientMod.state();
        SyncSettingsTabLayout syncLayout = layout.syncSettings();

        drawVolumeStoneSlider(g, syncLayout.volumeOwnSlider(), "自分の音量", JukeboxVolumeSync.ownVolume(), mouseX, mouseY);
        drawVolumeStoneSlider(g, syncLayout.volumeOthersSlider(), "他人の音量", JukeboxVolumeSync.othersVolume(), mouseX, mouseY);

        // Deduplicated online sync targets + nearby playing well
        Rect well = syncLayout.syncListWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);
        McGuiChrome.drawDarkCounter(g, well.x() + 1, well.y() + 1, well.width() - 2, LIST_HEADER_H);
        JukeboxClientState.ClientJukeboxSession activeDock = findDockSession(state);
        boolean syncActive = isSyncActive(state, activeDock);
        String hdrLeft = "オンライン同期聴取 & 周囲の再生中";
        g.text(font, hdrLeft, well.x() + 5, well.y() + 3, McUiPalette.DARK_TEXT_PRIMARY, true);
        if (syncActive) {
            String mode = JukeboxClientMod.audioEngine().resolveEffectiveSpatialMode(activeDock);
            String modeTag = "同期中: " + (JukeboxProtocol.SPATIAL_MODE_NONE.equals(mode) ? "2D" : mode);
            int mw = font.width(modeTag);
            g.text(font, modeTag, well.right() - 5 - mw, well.y() + 3, McUiPalette.DARK_GREEN, true);
        }

        List<UnifiedSyncRow> rowsData = buildUnifiedSyncRows(state);
        Rect bodyRect = albumListBodyRect(well);
        List<Rect> rowRects = verticalRowsIn(bodyRect, SYNC_VISIBLE_ROWS, 2, 2);
        syncListScroll = Math.max(0, Math.min(Math.max(0, rowsData.size() - rowRects.size()), syncListScroll));

        if (rowsData.isEmpty()) {
            String emptyMsg = "現在再生中のプレイヤーはいません";
            int ex = bodyRect.x() + Math.max(4, (bodyRect.width() - font.width(emptyMsg)) / 2);
            g.text(font, emptyMsg, ex, bodyRect.y() + bodyRect.height() / 2 - 4, McUiPalette.DARK_TEXT_PRIMARY, true);
            return;
        }

        String currentSyncHost = state.syncState().active() ? state.syncState().hostUuid() : "";
        for (int i = 0; i < rowRects.size(); i++) {
            int idx = syncListScroll + i;
            if (idx >= rowsData.size()) {
                break;
            }
            UnifiedSyncRow data = rowsData.get(idx);
            Rect row = rowRects.get(i);
            boolean hovered = row.contains(mouseX, mouseY);
            boolean syncedToThis =
                    syncActive
                            && (!currentSyncHost.isBlank()
                                    && (currentSyncHost.equalsIgnoreCase(data.targetPlayerUuid())
                                            || currentSyncHost.equalsIgnoreCase(data.ownerUuid())));
            McGuiChrome.drawStoneCard(
                    g,
                    row.x(),
                    row.y(),
                    row.width(),
                    row.height(),
                    hovered,
                    false,
                    syncedToThis ? McUiPalette.BAR_GOOD : McUiPalette.ACCENT_NONE);

            int covSize = Math.min(18, row.height() - 4);
            int covX = row.x() + 4;
            int covY = row.y() + Math.max(2, (row.height() - covSize) / 2);
            drawRowCover(g, covX, covY, covSize, data.coverHash());

            Rect syncBtn = syncLayout.syncActionButton(row);
            Rect grabBtn = syncLayout.grabButton(row);
            Rect grabPlayBtn = syncLayout.grabPlayButton(row);

            int textX = covX + covSize + 4;
            int maxTextW = Math.max(20, syncBtn.x() - 4 - textX);
            String titleShown = trimText(data.title().isBlank() ? "無題のトラック" : data.title(), maxTextW);
            g.text(font, titleShown, textX, row.y() + 3, McUiPalette.TEXT_PRIMARY, false);

            String badge = JukeboxUiLabels.formatTargetDistanceBadge(data.sameWorld(), data.distance(), 48.0);
            String playerShown = data.targetPlayerName().isBlank() ? data.ownerName() : data.targetPlayerName();
            String sub = playerShown + " · " + badge;
            int subCol = (data.sameWorld() && data.distance() <= 48.0) ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_ACCENT_BLUE;
            drawScaledText(g, trimText(sub, Math.round(maxTextW / 0.76f)), textX, row.y() + 13, 0.76f, subCol, false);

            boolean canGrab = data.sameWorld() && data.distance() >= 0.0 && data.distance() <= 48.0 && !data.trackId().isBlank();
            boolean canSync = !data.targetPlayerUuid().isBlank();
            drawStoneActionPill(
                    g,
                    syncBtn,
                    syncedToThis ? JukeboxUiLabels.BTN_SYNC_STOP : JukeboxUiLabels.BTN_SYNC_START,
                    syncBtn.contains(mouseX, mouseY),
                    canSync,
                    syncedToThis ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_ACCENT_BLUE);
            drawStoneActionPill(
                    g,
                    grabBtn,
                    JukeboxUiLabels.BTN_GRAB,
                    grabBtn.contains(mouseX, mouseY),
                    canGrab,
                    McUiPalette.TEXT_SELL_GREEN);
            drawStoneActionPill(
                    g,
                    grabPlayBtn,
                    "再生",
                    grabPlayBtn.contains(mouseX, mouseY),
                    canGrab,
                    McUiPalette.TEXT_PRICE_GOLD);

            if (syncBtn.contains(mouseX, mouseY)) {
                tooltip.add(Component.literal(syncedToThis ? "同期聴取を解除" : playerShown + " の曲に同期聴取"));
            } else if (grabBtn.contains(mouseX, mouseY)) {
                tooltip.add(Component.literal(canGrab ? "ライブラリへ 0 秒取得" : "48m 以内かつ同じワールドのみ取得可能"));
            } else if (grabPlayBtn.contains(mouseX, mouseY)) {
                tooltip.add(Component.literal(canGrab ? JukeboxUiLabels.BTN_GRAB_PLAY : "48m 以内かつ同じワールドのみ取得可能"));
            } else if (hovered) {
                tooltip.add(Component.literal(data.title()).withStyle(ChatFormatting.GOLD));
                tooltip.add(Component.literal(sub).withStyle(ChatFormatting.GRAY));
            }
        }
    }

    private void drawVolumeStoneSlider(
            GuiGraphicsExtractor g, Rect r, String label, double value, int mouseX, int mouseY) {
        boolean hovered = r.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered, false, McUiPalette.ACCENT_NONE);
        int pct = (int) Math.round(Math.max(0.0, Math.min(1.0, value)) * 100.0);
        String text = label + ": " + pct + "%";
        int labelW = 94;
        int ty = r.y() + Math.max(2, (r.height() - 8) / 2);
        g.text(font, trimText(text, labelW), r.x() + 6, ty, McUiPalette.TEXT_PRIMARY, false);

        int barX = r.x() + 6 + labelW + 4;
        int barW = Math.max(40, r.right() - 8 - barX);
        int barH = 6;
        int barY = r.y() + Math.max(2, (r.height() - barH) / 2);
        McGuiChrome.drawProgressBar(g, barX, barY, barW, barH, (float) value, McUiPalette.CREATIVE_TAB_GOLD);
        int knobX = barX + (int) Math.round(barW * Math.max(0.0, Math.min(1.0, value)));
        g.fill(knobX - 3, barY - 2, knobX + 3, barY + barH + 2, McUiPalette.CARD_BG);
        g.outline(knobX - 3, barY - 2, 6, barH + 4, McUiPalette.PANEL_OUTLINE);
    }

    // ======================== TAB 4: DISCOVER (SEARCH & SUBSCRIPTIONS) ========================

    private void renderDiscoverTab(GuiGraphicsExtractor g, int mouseX, int mouseY, List<Component> tooltip) {
        DiscoverTabLayout disc = layout.discover();
        drawModeCard(
                g,
                disc.modeSearchBtn(),
                JukeboxUiLabels.DISCOVER_MODE_SEARCH,
                !discoverSubsMode,
                disc.modeSearchBtn().contains(mouseX, mouseY));
        drawModeCard(
                g,
                disc.modeSubsBtn(),
                JukeboxUiLabels.DISCOVER_MODE_SUBS,
                discoverSubsMode,
                disc.modeSubsBtn().contains(mouseX, mouseY));

        if (!discoverSubsMode) {
            renderDiscoverSearchMode(g, disc, mouseX, mouseY, tooltip);
        } else {
            renderDiscoverSubsMode(g, disc, mouseX, mouseY, tooltip);
        }
    }

    private void renderDiscoverSearchMode(
            GuiGraphicsExtractor g, DiscoverTabLayout disc, int mouseX, int mouseY, List<Component> tooltip) {
        List<Rect> srcBtns = disc.sourceButtons();
        SearchSource[] sources = {SearchSource.APPLE, SearchSource.YOUTUBE, SearchSource.SPOTIFY};
        for (int i = 0; i < Math.min(sources.length, srcBtns.size()); i++) {
            Rect r = srcBtns.get(i);
            boolean active = discoverSearchSource == sources[i];
            boolean hovered = r.contains(mouseX, mouseY);
            drawModeCard(g, r, sources[i].displayName(), active, hovered);
            if (hovered) {
                String tip = switch (sources[i]) {
                    case APPLE -> "ログイン不要・無料で Apple Music 公式カタログ検索（高画質ジャケ付き）";
                    case YOUTUBE -> "ログイン不要・無料で YouTube 検索（歌ってみた・ボカロ・MV対応）";
                    case SPOTIFY -> "自分の Spotify 連携アカウントで直接検索";
                };
                tooltip.add(Component.literal(tip));
            }
        }

        // Status strip
        Rect statusRect = disc.searchStatusStrip();
        McGuiChrome.drawDarkCounter(g, statusRect.x(), statusRect.y(), statusRect.width(), statusRect.height());
        String statusText;
        int statusCol = McUiPalette.DARK_TEXT_PRIMARY;
        List<CatalogSearchItem> items = activeSearchItems();
        if (discoverSearchSource == SearchSource.SPOTIFY) {
            JukeboxSubscriptionClient.SpotifySearchState sp = JukeboxClientMod.subscriptionClient().spotifySearchState();
            if (sp.searching()) {
                statusText = "Spotify 検索中…";
                statusCol = McUiPalette.DARK_GOLD;
            } else if (!sp.error().isBlank()) {
                statusText = sp.error();
                statusCol = McUiPalette.DARK_CORAL_RED;
            } else if (!sp.query().isBlank()) {
                statusText = "Spotify「" + sp.query() + "」: " + items.size() + " 件";
                statusCol = McUiPalette.DARK_GREEN;
            } else {
                statusText = JukeboxClientMod.subscriptionStore().account(SubscriptionProvider.SPOTIFY).isConnected()
                        ? "Spotify 連携済 — 曲名・アーティスト名で検索"
                        : "Spotify 検索は「サブスク連携」でログインすると利用可能";
            }
        } else {
            JukeboxClientState.SearchResultSnapshot sr = JukeboxClientMod.state().searchResults();
            boolean matchesSource = sr != null && sr.source() == discoverSearchSource;
            if (matchesSource && sr.searching()) {
                statusText = sr.source().displayName() + " で検索中: " + sr.query();
                statusCol = McUiPalette.DARK_GOLD;
            } else if (matchesSource && !sr.error().isBlank()) {
                statusText = sr.error();
                statusCol = McUiPalette.DARK_CORAL_RED;
            } else if (matchesSource && !sr.query().isBlank()) {
                statusText = sr.source().displayName() + "「" + sr.query() + "」: " + items.size() + " 件";
                statusCol = McUiPalette.DARK_GREEN;
            } else {
                statusText = discoverSearchSource.displayName() + " (ログイン不要・無料) — 曲名・アーティスト名で検索";
            }
        }
        int stY = statusRect.y() + Math.max(2, (statusRect.height() - 8) / 2);
        int statusMaxW = Math.max(16, statusRect.width() - 8);
        g.text(font, trimText(statusText, statusMaxW), statusRect.x() + 4, stY, statusCol, true);
        if (statusRect.contains(mouseX, mouseY) && font.width(statusText) > statusMaxW) {
            tooltip.add(Component.literal(statusText));
        }

        // Results well
        Rect well = disc.resultsWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);
        List<Rect> rows = disc.searchRows(DISCOVER_VISIBLE_ROWS);
        discoverSearchScroll = Math.max(0, Math.min(Math.max(0, items.size() - rows.size()), discoverSearchScroll));

        if (items.isEmpty()) {
            drawParchmentGuideCard(
                    g, well,
                    "曲名・アーティスト名で検索すると結果が表示されます",
                    "「＋追加」でライブラリ登録 / 「▶再生」で取込後に即再生");
            return;
        }

        for (int i = 0; i < rows.size(); i++) {
            int idx = discoverSearchScroll + i;
            if (idx >= items.size()) {
                break;
            }
            CatalogSearchItem item = items.get(idx);
            Rect row = rows.get(i);
            renderCatalogTrackRow(
                    g, disc, row, item.title(), item.artist(), item.album(), item.durationMs(), item.coverUrl(),
                    item.source().displayName(), mouseX, mouseY, tooltip);
        }
        drawWellScrollbar(g, well, items.size(), rows.size(), discoverSearchScroll);
    }

    private void renderDiscoverSubsMode(
            GuiGraphicsExtractor g, DiscoverTabLayout disc, int mouseX, int mouseY, List<Component> tooltip) {
        List<Rect> provBtns = disc.providerButtons();
        SubscriptionProvider[] providers = {
                SubscriptionProvider.APPLE_MUSIC, SubscriptionProvider.SPOTIFY, SubscriptionProvider.YOUTUBE
        };
        for (int i = 0; i < Math.min(providers.length, provBtns.size()); i++) {
            Rect r = provBtns.get(i);
            boolean active = discoverSubProvider == providers[i];
            boolean hovered = r.contains(mouseX, mouseY);
            drawModeCard(g, r, providers[i].displayName(), active, hovered);
        }

        JukeboxSubscriptionClient subClient = JukeboxClientMod.subscriptionClient();
        JukeboxSubscriptionStore.ProviderAccount acc = subClient.store().account(discoverSubProvider);
        JukeboxSubscriptionClient.ProviderUiState st = subClient.state(discoverSubProvider);

        // Auth status bar
        Rect authRect = disc.authStatusRect();
        McGuiChrome.drawDarkCounter(g, authRect.x(), authRect.y(), authRect.width(), authRect.height());
        String authLabel;
        int authCol;
        if (acc.isConnected()) {
            String who = acc.displayName().isBlank() ? discoverSubProvider.displayName() : acc.displayName();
            authLabel = "連携済: " + who;
            authCol = McUiPalette.DARK_GREEN;
        } else if (discoverSubProvider == SubscriptionProvider.APPLE_MUSIC) {
            authLabel = acc.hasClientConfig() ? "MusicKit準備済 / 無料OK" : "無料モード (URL登録OK)";
            authCol = McUiPalette.DARK_GOLD;
        } else {
            authLabel = acc.hasClientConfig() ? "ID設定済・未連携" : "未連携 (自分のPC限定)";
            authCol = McUiPalette.DARK_TEXT_MUTED;
        }
        int authTy = authRect.y() + Math.max(2, (authRect.height() - 8) / 2);
        int authMaxW = Math.max(16, authRect.width() - 8);
        g.text(font, trimText(authLabel, authMaxW), authRect.x() + 4, authTy, authCol, true);
        if (authRect.contains(mouseX, mouseY) && font.width(authLabel) > authMaxW) {
            tooltip.add(Component.literal(authLabel));
        }

        // Playlist detail header title bar when viewing tracks
        PlaylistSummary opened = st.openedPlaylist();
        if (opened != null) {
            Rect titleRect = disc.playlistTitleRect();
            McGuiChrome.drawDarkCounter(g, titleRect.x(), titleRect.y(), titleRect.width(), titleRect.height());
            String hdr = "♪ " + opened.title() + " (" + st.openedTracks().size() + "曲)";
            int ty = titleRect.y() + Math.max(2, (titleRect.height() - 8) / 2);
            int titleMaxW = Math.max(16, titleRect.width() - 8);
            g.text(font, trimText(hdr, titleMaxW), titleRect.x() + 4, ty, McUiPalette.DARK_GOLD, true);
            if (titleRect.contains(mouseX, mouseY) && font.width(hdr) > titleMaxW) {
                tooltip.add(Component.literal(hdr));
            }
        } else if (discoverSubProvider == SubscriptionProvider.YOUTUBE && acc.isConnected() && !discoverConfigMode) {
            Rect actionBand = disc.subActionRow();
            McGuiChrome.drawDarkCounter(g, actionBand.x(), actionBand.y(), actionBand.width(), actionBand.height());
            String ytInfo = "YouTube 連携中 — 「更新」で非公開・高評価プレイリストを再読込";
            int iy = actionBand.y() + Math.max(2, (actionBand.height() - 8) / 2);
            int infoMaxW = Math.max(16, actionBand.width() - 8);
            g.text(font, trimText(ytInfo, infoMaxW), actionBand.x() + 4, iy, McUiPalette.DARK_TEXT_PRIMARY, true);
            if (actionBand.contains(mouseX, mouseY) && font.width(ytInfo) > infoMaxW) {
                tooltip.add(Component.literal(ytInfo));
            }
        }

        // Main well with top privacy/status header bar
        Rect well = disc.subsListWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);
        Rect hdrBar = new Rect(well.x() + 1, well.y() + 1, Math.max(10, well.width() - 2), LIST_HEADER_H);
        McGuiChrome.drawDarkCounter(g, hdrBar.x(), hdrBar.y(), hdrBar.width(), hdrBar.height());
        String headerMsg = !st.statusMessage().isBlank()
                ? st.statusMessage()
                : "認証情報は自分のPCのみ保存（サーバー・他人へ非公開）";
        int hdrCol = st.loading() || st.loadingTracks() ? McUiPalette.DARK_GOLD : McUiPalette.DARK_TEXT_PRIMARY;
        int hdrMaxW = Math.max(20, well.width() - 10);
        g.text(font, trimText(headerMsg, hdrMaxW), well.x() + 5, well.y() + 3, hdrCol, true);
        if (hdrBar.contains(mouseX, mouseY) && font.width(headerMsg) > hdrMaxW) {
            tooltip.add(Component.literal(headerMsg));
        }

        Rect bodyRect = disc.subsBodyRect(LIST_HEADER_H);
        List<Rect> rows = disc.subsRows(DISCOVER_VISIBLE_ROWS, LIST_HEADER_H);

        if (opened != null) {
            List<PlaylistTrackItem> tracks = st.openedTracks();
            discoverSubsScroll = Math.max(0, Math.min(Math.max(0, tracks.size() - rows.size()), discoverSubsScroll));
            if (tracks.isEmpty()) {
                String empty = st.loadingTracks() ? "収録曲を読み込み中…" : "表示できる収録曲がありません";
                int ex = bodyRect.x() + Math.max(4, (bodyRect.width() - font.width(empty)) / 2);
                g.text(font, empty, ex, bodyRect.y() + bodyRect.height() / 2 - 4, McUiPalette.DARK_TEXT_PRIMARY, true);
                return;
            }
            for (int i = 0; i < rows.size(); i++) {
                int idx = discoverSubsScroll + i;
                if (idx >= tracks.size()) break;
                PlaylistTrackItem t = tracks.get(idx);
                renderCatalogTrackRow(
                        g, disc, rows.get(i), t.title(), t.artist(), t.album(), t.durationMs(), t.coverUrl(),
                        opened.title(), mouseX, mouseY, tooltip);
            }
            drawWellScrollbar(g, bodyRect, tracks.size(), rows.size(), discoverSubsScroll);
            return;
        }

        List<PlaylistSummary> playlists = st.playlists();
        discoverSubsScroll = Math.max(0, Math.min(Math.max(0, playlists.size() - rows.size()), discoverSubsScroll));
        if (playlists.isEmpty()) {
            String line1;
            String line2;
            switch (discoverSubProvider) {
                case APPLE_MUSIC -> {
                    line1 = "Apple Music 公開プレイリスト/アルバムURLを上欄へ貼って「登録」";
                    line2 = "（非公開ライブラリ連携は「設定」で Developer Token 入力）";
                }
                case SPOTIFY -> {
                    line1 = "「設定」で Client ID 保存 → 「ブラウザ連携」でログイン";
                    line2 = "（公開プレイリストURLをそのまま貼って無料登録も可）";
                }
                case YOUTUBE -> {
                    line1 = "上欄へ Google OAuth Client ID を入力して「保存」→「ブラウザ連携」";
                    line2 = "（自分の非公開・限定公開プレイリストや高評価を自動表示）";
                }
                default -> {
                    line1 = "プレイリストがありません";
                    line2 = "";
                }
            }
            drawParchmentGuideCard(g, bodyRect, line1, line2);
            return;
        }

        for (int i = 0; i < rows.size(); i++) {
            int idx = discoverSubsScroll + i;
            if (idx >= playlists.size()) break;
            PlaylistSummary pl = playlists.get(idx);
            Rect row = rows.get(i);
            boolean hovered = row.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(
                    g, row.x(), row.y(), row.width(), row.height(), hovered, false,
                    pl.bookmark() ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.BAR_GOOD);

            int covSize = Math.min(22, Math.max(12, row.height() - 4));
            int covX = row.x() + 5;
            int covY = row.y() + Math.max(2, (row.height() - covSize) / 2);
            drawRemoteCover(g, covX, covY, covSize, pl.coverUrl());

            Rect openBtn = disc.rowAddButton(row);
            Rect rightBtn = disc.rowPlayButton(row);
            int textX = covX + covSize + 4;
            int maxTextW = Math.max(20, openBtn.x() - 4 - textX);
            String tag = pl.bookmark() ? "ブックマーク" : pl.provider().displayName();
            String sub = pl.trackCount() > 0 ? (tag + " · " + pl.trackCount() + "曲") : tag;
            if (row.height() >= 20) {
                g.text(font, trimText(pl.title(), maxTextW), textX, row.y() + 3, McUiPalette.TEXT_PRIMARY, false);
                drawScaledText(g, trimText(sub, Math.round(maxTextW / 0.78f)), textX, row.y() + 13, 0.78f, McUiPalette.TEXT_SECONDARY, false);
            } else {
                int ty = row.y() + Math.max(1, (row.height() - 8) / 2);
                g.text(font, trimText(pl.title(), maxTextW), textX, ty, McUiPalette.TEXT_PRIMARY, false);
            }

            drawStoneActionPill(g, openBtn, JukeboxUiLabels.BTN_OPEN_PLAYLIST, openBtn.contains(mouseX, mouseY), true, McUiPalette.TEXT_ACCENT_BLUE);
            if (pl.bookmark()) {
                drawStoneActionPill(g, rightBtn, JukeboxUiLabels.BTN_DELETE, rightBtn.contains(mouseX, mouseY), true, McUiPalette.TEXT_DANGER);
            } else {
                boolean canAll = canImportPlaylistDirectly(pl);
                drawStoneActionPill(g, rightBtn, "全曲", rightBtn.contains(mouseX, mouseY), canAll, McUiPalette.TEXT_SELL_GREEN);
            }

            if (openBtn.contains(mouseX, mouseY)) {
                tooltip.add(Component.literal("収録曲一覧をゲーム内で展開します"));
            } else if (rightBtn.contains(mouseX, mouseY)) {
                tooltip.add(Component.literal(pl.bookmark() ? "このブックマークを削除" : "このプレイリストをまとめて取り込む"));
            } else if (hovered) {
                tooltip.add(Component.literal(pl.title()).withStyle(ChatFormatting.GOLD));
                tooltip.add(Component.literal(sub).withStyle(ChatFormatting.GRAY));
            }
        }
        drawWellScrollbar(g, bodyRect, playlists.size(), rows.size(), discoverSubsScroll);
    }

    private void drawParchmentGuideCard(GuiGraphicsExtractor g, Rect area, String line1, String line2) {
        int boxW = Math.max(40, area.width() - 14);
        int boxH = Math.min(Math.max(24, area.height() - 10), 34);
        int bx = area.x() + (area.width() - boxW) / 2;
        int by = area.y() + (area.height() - boxH) / 2;
        McGuiChrome.drawParchmentSpeechBox(g, bx, by, boxW, boxH, 0, false, false);
        int cx = bx + boxW / 2;
        int maxW = Math.max(20, boxW - 12);
        String l1 = trimText(line1, maxW);
        if (line2 == null || line2.isBlank() || boxH < 26) {
            g.text(font, l1, cx - font.width(l1) / 2, by + Math.max(2, (boxH - 8) / 2), McUiPalette.PARCHMENT_TEXT, false);
        } else {
            String l2 = trimText(line2, Math.round(maxW / 0.80f));
            g.text(font, l1, cx - font.width(l1) / 2, by + 6, McUiPalette.PARCHMENT_TEXT, false);
            drawCenteredScaled(g, l2, cx, by + 19, 0.80f, McUiPalette.TEXT_SECONDARY, false);
        }
    }

    private static void drawWellScrollbar(GuiGraphicsExtractor g, Rect well, int totalItems, int visibleRows, int scrollOffset) {
        if (totalItems <= visibleRows || visibleRows <= 0 || well.height() < 20) {
            return;
        }
        int trackX = well.right() - 3;
        int trackY = well.y() + 2;
        int trackH = Math.max(8, well.height() - 4);
        g.fill(trackX, trackY, trackX + 2, trackY + trackH, McUiPalette.PANEL_BEVEL_DARK);
        int thumbH = Math.max(10, trackH * visibleRows / totalItems);
        int maxScroll = Math.max(1, totalItems - visibleRows);
        int clamped = Math.max(0, Math.min(maxScroll, scrollOffset));
        int thumbY = trackY + (trackH - thumbH) * clamped / maxScroll;
        g.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, McUiPalette.CREATIVE_TAB_GOLD);
    }

    private void renderCatalogTrackRow(
            GuiGraphicsExtractor g,
            DiscoverTabLayout disc,
            Rect row,
            String title,
            String artist,
            String album,
            long durationMs,
            String coverUrl,
            String sourceTag,
            int mouseX,
            int mouseY,
            List<Component> tooltip) {
        boolean hovered = row.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(g, row.x(), row.y(), row.width(), row.height(), hovered, false, McUiPalette.ACCENT_NONE);

        int covSize = Math.min(24, Math.max(12, row.height() - 4));
        int covX = row.x() + 4;
        int covY = row.y() + Math.max(2, (row.height() - covSize) / 2);
        drawRemoteCover(g, covX, covY, covSize, coverUrl);

        Rect addBtn = disc.rowAddButton(row);
        Rect playBtn = disc.rowPlayButton(row);
        int textX = covX + covSize + 4;
        int maxTextW = Math.max(20, addBtn.x() - 4 - textX);

        String shownTitle = title == null || title.isBlank() ? "無題のトラック" : title;
        String dur = durationMs > 0L ? JukeboxUiLabels.formatDurationMs(durationMs) : "";
        String sub = (artist == null || artist.isBlank() ? "Unknown Artist" : artist)
                + (dur.isEmpty() ? "" : (" · " + dur));
        if (row.height() >= 20) {
            g.text(font, trimText(shownTitle, maxTextW), textX, row.y() + 3, McUiPalette.TEXT_PRIMARY, false);
            drawScaledText(g, trimText(sub, Math.round(maxTextW / 0.78f)), textX, row.y() + 13, 0.78f, McUiPalette.TEXT_SECONDARY, false);
        } else {
            int ty = row.y() + Math.max(1, (row.height() - 8) / 2);
            g.text(font, trimText(shownTitle, maxTextW), textX, ty, McUiPalette.TEXT_PRIMARY, false);
        }

        drawStoneActionPill(g, addBtn, JukeboxUiLabels.BTN_QUICK_ADD, addBtn.contains(mouseX, mouseY), true, McUiPalette.TEXT_SELL_GREEN);
        drawStoneActionPill(g, playBtn, JukeboxUiLabels.BTN_QUICK_PLAY, playBtn.contains(mouseX, mouseY), true, McUiPalette.TEXT_PRICE_GOLD);

        if (addBtn.contains(mouseX, mouseY)) {
            tooltip.add(Component.literal("自分のライブラリへ追加します"));
        } else if (playBtn.contains(mouseX, mouseY)) {
            tooltip.add(Component.literal("取り込み完了と同時に自動再生します"));
        } else if (hovered) {
            tooltip.add(Component.literal(shownTitle).withStyle(ChatFormatting.GOLD));
            tooltip.add(Component.literal(sub + (album != null && !album.isBlank() ? " / " + album : "")).withStyle(ChatFormatting.GRAY));
            if (sourceTag != null && !sourceTag.isBlank()) {
                tooltip.add(Component.literal(sourceTag).withStyle(ChatFormatting.DARK_GRAY));
            }
        }
    }

    private void drawRemoteCover(GuiGraphicsExtractor g, int x, int y, int size, String coverUrl) {
        McGuiChrome.drawInsetWell(g, x, y, size, size, McUiPalette.WELL_BG);
        Identifier cov = JukeboxClientMod.remoteCoverCache().getOrLoad(coverUrl);
        if (cov != null) {
            g.blit(RenderPipelines.GUI_TEXTURED, cov, x + 1, y + 1, 0f, 0f, size - 2, size - 2, size - 2, size - 2, size - 2, size - 2);
        } else {
            var pose = g.pose();
            pose.pushMatrix();
            try {
                float sc = Math.max(0.5f, (size - 2) / 16.0f);
                pose.translate(x + 1, y + 1);
                pose.scale(sc, sc);
                g.item(discStack(), 0, 0);
            } finally {
                pose.popMatrix();
            }
        }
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
        return switch (activeTab) {
            case 0 -> handleLibraryClick(mx, my);
            case 1 -> handleAlbumClick(mx, my);
            case 2 -> handleEqClick(mx, my);
            case 3 -> handleSyncSettingsClick(mx, my);
            case 4 -> handleDiscoverClick(mx, my);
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
            AlbumTabLayout alb = layout.album();
            if (alb.albumListWell().contains(mouseX, mouseY)) {
                albumListScroll = Math.max(0, albumListScroll + step);
            } else {
                albumTrackScroll = Math.max(0, albumTrackScroll + step);
            }
            return true;
        }
        if (activeTab == 3) {
            syncListScroll = Math.max(0, syncListScroll + step);
            return true;
        }
        if (activeTab == 4) {
            if (discoverSubsMode) {
                discoverSubsScroll = Math.max(0, discoverSubsScroll + step);
            } else {
                discoverSearchScroll = Math.max(0, discoverSearchScroll + step);
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        boolean isEnter = key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER;
        if (activeTab == 4 && isEnter) {
            if (!discoverSubsMode && discoverSearchBox != null && discoverSearchBox.visible && discoverSearchBox.isFocused()) {
                submitCatalogSearch();
                return true;
            }
            if (discoverSubsMode && discoverSubInputBox != null && discoverSubInputBox.visible && discoverSubInputBox.isFocused()) {
                if (!JukeboxClientMod.subscriptionClient().state(discoverSubProvider).loading()) {
                    submitSubInputAction();
                }
                return true;
            }
        }
        return super.keyPressed(event);
    }

    private boolean handleLibraryClick(double mx, double my) {
        LibraryTabLayout libLayout = layout.library();
        if (!libLayout.trackListWell().contains(mx, my)) {
            return false;
        }
        JukeboxClientState.LibrarySnapshot lib = JukeboxClientMod.state().library();
        List<Rect> rows = libLayout.trackRows(LIBRARY_VISIBLE_ROWS);
        for (int i = 0; i < rows.size(); i++) {
            int idx = libraryScroll + i;
            if (idx >= lib.tracks().size()) {
                break;
            }
            Rect row = rows.get(i);
            if (!row.contains(mx, my)) {
                continue;
            }
            TrackMeta track = lib.tracks().get(idx);
            int refetchW = 62;
            int playW = 34;
            int btnH = Math.min(16, row.height() - 4);
            int btnY = row.y() + Math.max(2, (row.height() - btnH) / 2);
            Rect refetchRect = new Rect(row.right() - 3 - refetchW, btnY, refetchW, btnH);
            Rect playRect = new Rect(refetchRect.x() - 2 - playW, btnY, playW, btnH);
            if (refetchRect.contains(mx, my)) {
                JukeboxNetworking.sendCoverRefetch(track.trackId());
                return true;
            }
            if (playRect.contains(mx, my) || row.contains(mx, my)) {
                JukeboxNetworking.sendPlayTrack(instanceId, track.trackId());
                return true;
            }
        }
        return false;
    }

    private boolean handleAlbumClick(double mx, double my) {
        JukeboxClientState.LibrarySnapshot lib = JukeboxClientMod.state().library();
        List<Album> albums = lib.albums();
        AlbumTabLayout alb = layout.album();

        Rect leftBody = albumListBodyRect(alb.albumListWell());
        if (leftBody.contains(mx, my)) {
            List<Rect> albumRows = verticalRowsIn(leftBody, ALBUM_LIST_VISIBLE_ROWS, 2, 2);
            for (int i = 0; i < albumRows.size(); i++) {
                int idx = albumListScroll + i;
                if (idx >= albums.size()) {
                    break;
                }
                Rect row = albumRows.get(i);
                if (!row.contains(mx, my)) {
                    continue;
                }
                Album a = albums.get(idx);
                int btnY = row.bottom() - 14;
                Rect playRect = new Rect(row.x() + 7, btnY, 34, 12);
                Rect delRect = new Rect(row.right() - 33, btnY, 30, 12);
                if (delRect.contains(mx, my)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("action", "DELETE");
                    m.put("albumId", a.albumId());
                    JukeboxNetworking.sendAlbumMutate(m);
                    return true;
                }
                if (playRect.contains(mx, my)) {
                    JukeboxNetworking.sendPlayAlbum(instanceId, a.albumId());
                    return true;
                }
                selectedAlbumId = a.albumId();
                albumTrackScroll = 0;
                return true;
            }
        }

        Rect rightBody = albumListBodyRect(alb.albumTracksWell());
        if (rightBody.contains(mx, my) && !selectedAlbumId.isBlank()) {
            List<Rect> trackRows = verticalRowsIn(rightBody, ALBUM_TRACK_VISIBLE_ROWS, 2, 2);
            for (int i = 0; i < trackRows.size(); i++) {
                Rect row = trackRows.get(i);
                if (!row.contains(mx, my)) {
                    continue;
                }
                int idx = albumTrackScroll + i;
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
                        int btnH = Math.max(10, row.height() - 4);
                        int btnY = row.y() + Math.max(2, (row.height() - btnH) / 2);
                        Rect remRect = new Rect(row.right() - 18, btnY, 15, btnH);
                        Rect downRect = new Rect(remRect.x() - 17, btnY, 15, btnH);
                        Rect upRect = new Rect(downRect.x() - 17, btnY, 15, btnH);
                        if (remRect.contains(mx, my)) {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("action", "REMOVE_TRACK");
                            m.put("albumId", selectedAlbumId);
                            m.put("index", idx);
                            m.put("trackId", sel.trackIds().get(idx));
                            JukeboxNetworking.sendAlbumMutate(m);
                            return true;
                        }
                        if (downRect.contains(mx, my) && idx + 1 < sel.trackIds().size()) {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("action", "REORDER");
                            m.put("albumId", selectedAlbumId);
                            m.put("fromIndex", idx);
                            m.put("toIndex", idx + 1);
                            JukeboxNetworking.sendAlbumMutate(m);
                            return true;
                        }
                        if (upRect.contains(mx, my) && idx > 0) {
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
        }
        return false;
    }

    private boolean handleEqClick(double mx, double my) {
        PlayerEqState eqState = JukeboxClientMod.state().settings().eq();
        EqualizerTabLayout eqLayout = layout.equalizer();

        // 1. All 8 default presets
        List<Rect> presetCells = eqLayout.presetButtons();
        for (int i = 0; i < Math.min(DefaultEqProfiles.ALL.size(), presetCells.size()); i++) {
            if (presetCells.get(i).contains(mx, my)) {
                EqProfile p = DefaultEqProfiles.ALL.get(i);
                if (editingOthersEq) {
                    applyAndSendEq(EqPolicy.selectOthersProfile(eqState, p.id()), "SELECT_OTHERS", Map.of("profileId", p.id()));
                } else {
                    applyAndSendEq(EqPolicy.selectOwnProfile(eqState, p.id()), "SELECT_OWN", Map.of("profileId", p.id()));
                }
                return true;
            }
        }

        // 2. Mode buttons
        List<Rect> modeBtns = eqLayout.modeButtons();
        if (modeBtns.get(0).contains(mx, my)) {
            editingOthersEq = false;
            return true;
        }
        if (modeBtns.get(1).contains(mx, my)) {
            editingOthersEq = true;
            return true;
        }
        if (modeBtns.get(2).contains(mx, my)) {
            boolean nextBypass = !eqState.bypassEmitterEq();
            applyAndSendEq(EqPolicy.setBypassEmitterEq(eqState, nextBypass), "SET_BYPASS", Map.of("bypass", nextBypass));
            return true;
        }

        // 3. PRE slider
        if (eqLayout.preampAreaRect().contains(mx, my)) {
            draggingBand = 10;
            applyEqSliderAt(10, my);
            return true;
        }

        // 4. 10 bands
        List<Rect> bandCols = eqLayout.bandColumns();
        for (int b = 0; b < bandCols.size(); b++) {
            if (bandCols.get(b).contains(mx, my)) {
                selectedBandIndex = b;
                draggingBand = b;
                applyEqSliderAt(b, my);
                return true;
            }
        }
        return false;
    }

    private boolean handleSyncSettingsClick(double mx, double my) {
        SyncSettingsTabLayout syncLayout = layout.syncSettings();
        if (syncLayout.volumeOwnSlider().contains(mx, my)) {
            draggingVolumeSlider = 0;
            applyVolumeSliderAt(0, mx);
            return true;
        }
        if (syncLayout.volumeOthersSlider().contains(mx, my)) {
            draggingVolumeSlider = 1;
            applyVolumeSliderAt(1, mx);
            return true;
        }

        JukeboxClientState state = JukeboxClientMod.state();
        Rect bodyRect = albumListBodyRect(syncLayout.syncListWell());
        if (!bodyRect.contains(mx, my)) {
            return false;
        }
        List<UnifiedSyncRow> rowsData = buildUnifiedSyncRows(state);
        List<Rect> rowRects = verticalRowsIn(bodyRect, SYNC_VISIBLE_ROWS, 2, 2);
        JukeboxClientState.ClientJukeboxSession activeDock = findDockSession(state);
        boolean syncActive = isSyncActive(state, activeDock);
        String currentSyncHost = state.syncState().active() ? state.syncState().hostUuid() : "";

        for (int i = 0; i < rowRects.size(); i++) {
            int idx = syncListScroll + i;
            if (idx >= rowsData.size()) {
                break;
            }
            Rect row = rowRects.get(i);
            if (!row.contains(mx, my)) {
                continue;
            }
            UnifiedSyncRow data = rowsData.get(idx);
            Rect syncBtn = syncLayout.syncActionButton(row);
            Rect grabBtn = syncLayout.grabButton(row);
            Rect grabPlayBtn = syncLayout.grabPlayButton(row);
            boolean syncedToThis =
                    syncActive
                            && (!currentSyncHost.isBlank()
                                    && (currentSyncHost.equalsIgnoreCase(data.targetPlayerUuid())
                                            || currentSyncHost.equalsIgnoreCase(data.ownerUuid())));
            if (syncBtn.contains(mx, my) && !data.targetPlayerUuid().isBlank()) {
                if (syncedToThis) {
                    JukeboxNetworking.sendSyncStop();
                } else {
                    JukeboxNetworking.sendSyncListen(data.targetPlayerUuid());
                }
                return true;
            }
            boolean canGrab = data.sameWorld() && data.distance() >= 0.0 && data.distance() <= 48.0 && !data.trackId().isBlank();
            if (canGrab && grabPlayBtn.contains(mx, my)) {
                JukeboxNetworking.sendGrabTrack(data.sessionId(), data.trackId(), true);
                return true;
            }
            if (canGrab && grabBtn.contains(mx, my)) {
                JukeboxNetworking.sendGrabTrack(data.sessionId(), data.trackId(), false);
                return true;
            }
        }
        return false;
    }

    private boolean handleDiscoverClick(double mx, double my) {
        DiscoverTabLayout disc = layout.discover();
        if (disc.modeSearchBtn().contains(mx, my)) {
            discoverSubsMode = false;
            discoverConfigMode = false;
            syncWidgets();
            return true;
        }
        if (disc.modeSubsBtn().contains(mx, my)) {
            discoverSubsMode = true;
            syncWidgets();
            return true;
        }

        if (!discoverSubsMode) {
            List<Rect> srcBtns = disc.sourceButtons();
            SearchSource[] sources = {SearchSource.APPLE, SearchSource.YOUTUBE, SearchSource.SPOTIFY};
            for (int i = 0; i < Math.min(sources.length, srcBtns.size()); i++) {
                if (srcBtns.get(i).contains(mx, my)) {
                    discoverSearchSource = sources[i];
                    discoverSearchScroll = 0;
                    if (discoverSearchBox != null && !discoverSearchBox.getValue().trim().isBlank()) {
                        submitCatalogSearch();
                    }
                    return true;
                }
            }
            if (disc.resultsWell().contains(mx, my)) {
                List<CatalogSearchItem> items = activeSearchItems();
                List<Rect> rows = disc.searchRows(DISCOVER_VISIBLE_ROWS);
                for (int i = 0; i < rows.size(); i++) {
                    int idx = discoverSearchScroll + i;
                    if (idx >= items.size()) break;
                    Rect row = rows.get(i);
                    if (!row.contains(mx, my)) continue;
                    CatalogSearchItem item = items.get(idx);
                    if (disc.rowPlayButton(row).contains(mx, my)) {
                        ingestCatalogItem(item, true);
                        return true;
                    }
                    if (disc.rowAddButton(row).contains(mx, my)) {
                        ingestCatalogItem(item, false);
                        return true;
                    }
                }
            }
            return false;
        }

        // Subscriptions sub-mode clicks
        List<Rect> provBtns = disc.providerButtons();
        SubscriptionProvider[] providers = {
                SubscriptionProvider.APPLE_MUSIC, SubscriptionProvider.SPOTIFY, SubscriptionProvider.YOUTUBE
        };
        for (int i = 0; i < Math.min(providers.length, provBtns.size()); i++) {
            if (provBtns.get(i).contains(mx, my)) {
                discoverSubProvider = providers[i];
                discoverConfigMode = false;
                discoverSubsScroll = 0;
                JukeboxClientMod.subscriptionStore().setPreferredProvider(discoverSubProvider);
                syncWidgets();
                return true;
            }
        }

        Rect bodyRect = disc.subsBodyRect(LIST_HEADER_H);
        if (!bodyRect.contains(mx, my)) {
            return false;
        }
        JukeboxSubscriptionClient subClient = JukeboxClientMod.subscriptionClient();
        JukeboxSubscriptionClient.ProviderUiState st = subClient.state(discoverSubProvider);
        List<Rect> rows = disc.subsRows(DISCOVER_VISIBLE_ROWS, LIST_HEADER_H);

        if (st.openedPlaylist() != null) {
            List<PlaylistTrackItem> tracks = st.openedTracks();
            for (int i = 0; i < rows.size(); i++) {
                int idx = discoverSubsScroll + i;
                if (idx >= tracks.size()) break;
                Rect row = rows.get(i);
                if (!row.contains(mx, my)) continue;
                PlaylistTrackItem t = tracks.get(idx);
                if (disc.rowPlayButton(row).contains(mx, my)) {
                    ingestPlaylistTrack(t, true);
                    return true;
                }
                if (disc.rowAddButton(row).contains(mx, my)) {
                    ingestPlaylistTrack(t, false);
                    return true;
                }
            }
            return false;
        }

        List<PlaylistSummary> playlists = st.playlists();
        for (int i = 0; i < rows.size(); i++) {
            int idx = discoverSubsScroll + i;
            if (idx >= playlists.size()) break;
            Rect row = rows.get(i);
            if (!row.contains(mx, my)) continue;
            PlaylistSummary pl = playlists.get(idx);
            if (disc.rowPlayButton(row).contains(mx, my)) {
                if (pl.bookmark()) {
                    subClient.removeBookmark(discoverSubProvider, pl.id());
                } else if (canImportPlaylistDirectly(pl)) {
                    JukeboxNetworking.sendIngestUrl(pl.url(), true, false, isOwner ? instanceId : "");
                }
                return true;
            }
            if (disc.rowAddButton(row).contains(mx, my) || row.contains(mx, my)) {
                discoverSubsScroll = 0;
                subClient.openPlaylist(discoverSubProvider, pl);
                syncWidgets();
                return true;
            }
        }
        return false;
    }

    private List<CatalogSearchItem> activeSearchItems() {
        if (discoverSearchSource == SearchSource.SPOTIFY) {
            return JukeboxClientMod.subscriptionClient().spotifySearchState().items();
        }
        JukeboxClientState.SearchResultSnapshot sr = JukeboxClientMod.state().searchResults();
        return (sr != null && sr.source() == discoverSearchSource) ? sr.items() : List.of();
    }

    private void submitCatalogSearch() {
        if (discoverSearchBox == null) {
            return;
        }
        String query = discoverSearchBox.getValue().trim();
        if (query.isBlank()) {
            return;
        }
        discoverSearchScroll = 0;
        if (discoverSearchSource == SearchSource.SPOTIFY) {
            JukeboxClientMod.subscriptionClient().searchSpotifyCatalog(query, 10);
            return;
        }
        String reqId = "s" + SEARCH_REQUEST_COUNTER.incrementAndGet();
        JukeboxClientMod.state().markSearchInFlight(reqId, discoverSearchSource, query);
        JukeboxNetworking.sendCatalogSearch(reqId, discoverSearchSource.name(), query, 8);
    }

    private void ingestCatalogItem(CatalogSearchItem item, boolean autoPlay) {
        if (item == null) return;
        String targetInst = (autoPlay || isOwner) ? instanceId : "";
        if (item.source() == SearchSource.YOUTUBE && !item.url().isBlank()) {
            JukeboxNetworking.sendIngestUrl(item.url(), false, autoPlay, targetInst);
        } else {
            JukeboxNetworking.sendIngestSearch(
                    item.title(), item.artist(), item.coverUrl(), item.sourceKey(), autoPlay, targetInst);
        }
    }

    private void ingestPlaylistTrack(PlaylistTrackItem item, boolean autoPlay) {
        if (item == null) return;
        String targetInst = (autoPlay || isOwner) ? instanceId : "";
        if (discoverSubProvider == SubscriptionProvider.YOUTUBE && !item.url().isBlank()) {
            JukeboxNetworking.sendIngestUrl(item.url(), false, autoPlay, targetInst);
        } else {
            JukeboxNetworking.sendIngestSearch(
                    item.title(), item.artist(), item.coverUrl(), item.sourceKey(), autoPlay, targetInst);
        }
    }

    private void handleSubPrimaryAuthClick() {
        JukeboxSubscriptionClient subClient = JukeboxClientMod.subscriptionClient();
        if (subClient.store().account(discoverSubProvider).isConnected()) {
            subClient.refreshPlaylists(discoverSubProvider);
        } else {
            subClient.startBrowserLogin(discoverSubProvider, JukeboxSettingsScreen::openExternalBrowser);
        }
        syncWidgets();
    }

    private void handleSubSecondaryAuthClick() {
        JukeboxSubscriptionClient subClient = JukeboxClientMod.subscriptionClient();
        if (subClient.isAuthPending(discoverSubProvider)) {
            subClient.cancelActiveAuth(discoverSubProvider);
            syncWidgets();
            return;
        }
        if (subClient.store().account(discoverSubProvider).isConnected()) {
            subClient.disconnect(discoverSubProvider);
            syncWidgets();
        } else if (discoverSubProvider != SubscriptionProvider.YOUTUBE) {
            discoverConfigMode = !discoverConfigMode;
            if (discoverSubInputBox != null) {
                discoverSubInputBox.setValue("");
            }
            syncWidgets();
        }
    }

    private void submitSubInputAction() {
        if (discoverSubInputBox == null) {
            return;
        }
        JukeboxSubscriptionClient subClient = JukeboxClientMod.subscriptionClient();
        if (subClient.state(discoverSubProvider).loading()) {
            return;
        }
        String val = discoverSubInputBox.getValue().trim();
        if (val.isBlank()) {
            return;
        }
        boolean isConfig = discoverConfigMode
                || (discoverSubProvider == SubscriptionProvider.YOUTUBE
                        && !subClient.store().account(SubscriptionProvider.YOUTUBE).isConnected());
        if (isConfig) {
            subClient.saveProviderConfig(discoverSubProvider, val);
            discoverConfigMode = false;
        } else {
            SubscriptionProvider target = JukeboxSubscriptionClient.classifyBookmarkProvider(val);
            if (target != null && target != discoverSubProvider) {
                discoverSubProvider = target;
                discoverSubsScroll = 0;
                JukeboxClientMod.subscriptionStore().setPreferredProvider(target);
            }
            subClient.addBookmarkFromUrl(discoverSubProvider, val);
        }
        discoverSubInputBox.setValue("");
        syncWidgets();
    }

    private void importOpenedPlaylistAll() {
        PlaylistSummary opened = JukeboxClientMod.subscriptionClient().state(discoverSubProvider).openedPlaylist();
        if (opened != null && canImportPlaylistDirectly(opened)) {
            JukeboxNetworking.sendIngestUrl(opened.url(), true, false, isOwner ? instanceId : "");
        }
    }

    private static boolean canImportPlaylistDirectly(PlaylistSummary pl) {
        if (pl == null || pl.url() == null || pl.url().isBlank()) {
            return false;
        }
        String u = pl.url().trim().toLowerCase(Locale.ROOT);
        return u.startsWith("https://music.apple.com/")
                || u.startsWith("https://open.spotify.com/")
                || u.startsWith("https://www.youtube.com/");
    }

    private static void openExternalBrowser(String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme();
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
                return;
            }
            if ("http".equalsIgnoreCase(scheme) && !"127.0.0.1".equals(uri.getHost())) {
                return;
            }
            net.minecraft.util.Util.getPlatform().openUri(uri);
        } catch (Throwable ex) {
            LOG.debug("openExternalBrowser failed err={}", ex.getClass().getSimpleName());
        }
    }

    private void applyEqSliderAt(int sliderIndex, double mouseY) {
        EqualizerTabLayout eqLayout = layout.equalizer();
        PlayerEqState eqState = JukeboxClientMod.state().settings().eq();
        if (sliderIndex == 10) {
            Rect preTrack = eqLayout.preampSliderTrack();
            double norm = Math.max(0.0, Math.min(1.0, (preTrack.bottom() - mouseY) / (double) Math.max(1, preTrack.height())));
            double rawDb = EqProfile.MIN_PREAMP_DB + norm * (EqProfile.MAX_PREAMP_DB - EqProfile.MIN_PREAMP_DB);
            double stepped = JukeboxUiLabels.snapGainDb(rawDb);
            PlayerEqState next =
                    editingOthersEq
                            ? EqPolicy.editOthersPreamp(eqState, stepped)
                            : EqPolicy.editOwnPreamp(eqState, stepped);
            applyAndSendEq(
                    next,
                    editingOthersEq ? "EDIT_OTHERS_PREAMP" : "EDIT_OWN_PREAMP",
                    Map.of("preampDb", stepped));
        } else if (sliderIndex >= 0 && sliderIndex < EqProfile.BAND_COUNT) {
            Rect bandsArea = eqLayout.bandsAreaRect();
            int trackTop = bandsArea.y() + 10;
            int trackH = Math.max(14, bandsArea.height() - 20);
            double norm = Math.max(0.0, Math.min(1.0, (trackTop + trackH - mouseY) / (double) trackH));
            double rawDb = EqBand.MIN_GAIN_DB + norm * (EqBand.MAX_GAIN_DB - EqBand.MIN_GAIN_DB);
            double stepped = JukeboxUiLabels.snapGainDb(rawDb);
            EqProfile cur = editingOthersEq ? EqPolicy.resolveListenerEq(eqState, false) : eqState.activeOwnProfile();
            EqBand band = cur.bands().get(sliderIndex);
            mutateSelectedBand(eqState, stepped, band.q(), band.type());
        }
    }

    private void applyVolumeSliderAt(int which, double mouseX) {
        Rect r = which == 0 ? layout.syncSettings().volumeOwnSlider() : layout.syncSettings().volumeOthersSlider();
        int labelW = 94;
        int barX = r.x() + 6 + labelW + 4;
        int barW = Math.max(40, r.right() - 8 - barX);
        double val = Math.max(0.0, Math.min(1.0, (mouseX - barX) / (double) barW));
        if (which == 0) {
            JukeboxVolumeSync.setOwnVolumeFromUi(val);
        } else {
            JukeboxVolumeSync.setOthersVolumeFromUi(val);
        }
    }

    private void stepSelectedBandQ(double delta) {
        PlayerEqState eqState = JukeboxClientMod.state().settings().eq();
        EqProfile cur = editingOthersEq ? EqPolicy.resolveListenerEq(eqState, false) : eqState.activeOwnProfile();
        EqBand band = cur.bands().get(selectedBandIndex);
        double nextQ = Math.max(EqBand.MIN_Q, Math.min(EqBand.MAX_Q, Math.round((band.q() + delta) * 100.0) / 100.0));
        mutateSelectedBand(eqState, band.gainDb(), nextQ, band.type());
    }

    private void cycleSelectedBandFilterType() {
        PlayerEqState eqState = JukeboxClientMod.state().settings().eq();
        EqProfile cur = editingOthersEq ? EqPolicy.resolveListenerEq(eqState, false) : eqState.activeOwnProfile();
        EqBand band = cur.bands().get(selectedBandIndex);
        EqBand.FilterType nextType =
                switch (band.type()) {
                    case LOW_SHELF -> EqBand.FilterType.PEAKING;
                    case PEAKING -> EqBand.FilterType.HIGH_SHELF;
                    case HIGH_SHELF -> EqBand.FilterType.LOW_SHELF;
                };
        mutateSelectedBand(eqState, band.gainDb(), band.q(), nextType);
    }

    private void resetEqTarget() {
        PlayerEqState eqState = JukeboxClientMod.state().settings().eq();
        if (editingOthersEq) {
            applyAndSendEq(EqPolicy.resetOthersOverride(eqState), "RESET_OTHERS", Map.of());
        } else {
            applyAndSendEq(
                    EqPolicy.selectOwnProfile(eqState, DefaultEqProfiles.FLAT.id()),
                    "SELECT_OWN",
                    Map.of("profileId", DefaultEqProfiles.FLAT.id()));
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
        return dev.fugu.companion.fabric.jukebox.JukeboxWireHelpers.buildEqUpdatePayload(
                next, action, extra);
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

    private void stepLibraryPage(int delta) {
        JukeboxClientState.LibrarySnapshot lib = JukeboxClientMod.state().library();
        int next = Math.max(0, Math.min(lib.totalPages() - 1, lib.page() + delta));
        if (next != lib.page()) {
            libraryScroll = 0;
            JukeboxNetworking.sendRequestLibrary(next);
        }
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

    private void toggleHeadbang() {
        boolean next = !JukeboxClientMod.state().settings().mobHeadbangEnabled();
        JukeboxClientMod.state().applyOptimisticHeadbang(next);
        JukeboxNetworking.sendHeadbangToggle(next);
    }

    private void toggleAllowSync() {
        boolean next = !JukeboxClientMod.state().settings().allowSyncListen();
        JukeboxClientMod.state().applyOptimisticAllowSyncListen(next);
        JukeboxNetworking.sendSyncAllowToggle(next);
    }

    // ======================== HELPERS ========================

    private JukeboxClientState.ClientJukeboxSession findDockSession(JukeboxClientState state) {
        JukeboxClientState.ClientJukeboxSession byInstance = null;
        JukeboxClientState.ClientJukeboxSession bySync = null;
        JukeboxClientState.ClientJukeboxSession firstAny = null;
        for (JukeboxClientState.ClientJukeboxSession s : state.sessions()) {
            if (s.syncListen()) {
                bySync = s;
            }
            if (!instanceId.isBlank() && instanceId.equals(s.instanceId())) {
                byInstance = s;
            }
            if (firstAny == null && JukeboxClientMod.audioEngine().isOwn(s)) {
                firstAny = s;
            }
        }
        if (bySync != null) return bySync;
        if (byInstance != null) return byInstance;
        if (firstAny != null) return firstAny;
        return state.sessions().isEmpty() ? null : state.sessions().iterator().next();
    }

    private static boolean isSyncActive(JukeboxClientState state, JukeboxClientState.ClientJukeboxSession session) {
        return (session != null && session.syncListen()) || state.syncState().active();
    }

    private static String resolveDockBadgeLabel(
            JukeboxClientState state, JukeboxClientState.ClientJukeboxSession session) {
        if (session == null) {
            if (state.syncState().active()) {
                return JukeboxUiLabels.formatSourceBadge(
                        false, false, true, state.syncState().spatialMode(), state.syncState().hostName(), false);
            }
            return "待機中";
        }
        boolean own = JukeboxClientMod.audioEngine().isOwn(session);
        boolean backpack = session.mode() == JukeboxClientState.SessionMode.BACKPACK;
        boolean vanilla = session.mode() == JukeboxClientState.SessionMode.VANILLA_DISC;
        String spatial = JukeboxClientMod.audioEngine().resolveEffectiveSpatialMode(session);
        String hostOrOwner =
                session.syncListen() && !session.syncHostName().isBlank()
                        ? session.syncHostName()
                        : session.ownerName();
        return JukeboxUiLabels.formatSourceBadge(own, backpack, session.syncListen(), spatial, hostOrOwner, vanilla);
    }

    private static List<UnifiedSyncRow> buildUnifiedSyncRows(JukeboxClientState state) {
        List<UnifiedSyncRow> rows = new ArrayList<>();
        Set<String> seenSessions = new HashSet<>();
        Set<String> seenTargets = new HashSet<>();
        Minecraft client = Minecraft.getInstance();
        String selfUuid = client != null && client.player != null ? client.player.getUUID().toString() : "";

        for (JukeboxProtocol.SyncTarget t : state.syncTargets()) {
            if (!selfUuid.isBlank() && selfUuid.equalsIgnoreCase(t.playerUuid())) {
                continue;
            }
            seenTargets.add(t.playerUuid().toLowerCase(Locale.ROOT));
            if (!t.sessionId().isBlank()) {
                seenSessions.add(t.sessionId());
            }
            rows.add(
                    new UnifiedSyncRow(
                            t.playerUuid(),
                            t.playerName(),
                            t.sessionId(),
                            t.ownerUuid(),
                            t.ownerName(),
                            t.trackId(),
                            t.title(),
                            t.artist(),
                            t.coverHash(),
                            t.distance(),
                            t.sameWorld(),
                            t.syncedCount()));
        }
        for (JukeboxClientState.NearbyPlayingEntry n : state.nearbyPlaying()) {
            if (!selfUuid.isBlank() && selfUuid.equalsIgnoreCase(n.ownerUuid())) {
                continue;
            }
            if (!n.sessionId().isBlank() && seenSessions.contains(n.sessionId())) {
                continue;
            }
            if (!n.ownerUuid().isBlank() && seenTargets.contains(n.ownerUuid().toLowerCase(Locale.ROOT))) {
                continue;
            }
            rows.add(
                    new UnifiedSyncRow(
                            n.ownerUuid(),
                            n.ownerName(),
                            n.sessionId(),
                            n.ownerUuid(),
                            n.ownerName(),
                            n.trackId(),
                            n.title(),
                            n.artist(),
                            n.coverHash(),
                            n.distance(),
                            true,
                            0));
        }
        return rows;
    }

    private void drawRowCover(GuiGraphicsExtractor g, int x, int y, int size, String coverHash) {
        McGuiChrome.drawInsetWell(g, x, y, size, size, McUiPalette.WELL_BG);
        Identifier cov = JukeboxClientMod.coverCache().getOrLoad(coverHash);
        if (cov != null) {
            g.blit(RenderPipelines.GUI_TEXTURED, cov, x + 1, y + 1, 0f, 0f, size - 2, size - 2, size - 2, size - 2, size - 2, size - 2);
        } else {
            var pose = g.pose();
            pose.pushMatrix();
            try {
                float sc = Math.max(0.5f, (size - 2) / 16.0f);
                pose.translate(x + 1, y + 1);
                pose.scale(sc, sc);
                g.item(discStack(), 0, 0);
            } finally {
                pose.popMatrix();
            }
        }
    }

    private void drawStoneActionPill(
            GuiGraphicsExtractor g, Rect r, String label, boolean hovered, boolean enabled, int textArgb) {
        McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered && enabled, !enabled, McUiPalette.ACCENT_NONE);
        int col = enabled ? textArgb : McUiPalette.TEXT_ON_DISABLED;
        int naturalW = font.width(label);
        if (naturalW <= r.width() - 4 && r.height() >= 10) {
            int tx = r.x() + Math.max(2, (r.width() - naturalW) / 2);
            int ty = r.y() + Math.max(1, (r.height() - 8) / 2);
            g.text(font, label, tx, ty, col, false);
            return;
        }
        float scale = r.height() <= 13 ? 0.78f : 0.85f;
        String shown = trimText(label, Math.max(8, Math.round((r.width() - 4) / scale)));
        float sw = font.width(shown) * scale;
        float sh = 8.0f * scale;
        int tx = r.x() + Math.max(2, Math.round((r.width() - sw) * 0.5f));
        int ty = r.y() + Math.max(1, Math.round((r.height() - sh) * 0.5f));
        drawScaledText(g, shown, tx, ty, scale, col, false);
    }

    private static Rect albumListBodyRect(Rect well) {
        return new Rect(well.x(), well.y() + LIST_HEADER_H + 1, well.width(), Math.max(10, well.height() - LIST_HEADER_H - 1));
    }

    private static List<Rect> verticalRowsIn(Rect area, int visibleRows, int pad, int gap) {
        int count = Math.max(0, visibleRows);
        if (count == 0 || area.isEmpty()) {
            return List.of();
        }
        int ix = area.x() + pad;
        int iy = area.y() + pad;
        int iw = Math.max(8, area.width() - pad * 2);
        int ih = Math.max(8, area.height() - pad * 2);
        int totalGap = gap * Math.max(0, count - 1);
        int rowH = Math.max(12, (ih - totalGap) / count);
        List<Rect> rows = new ArrayList<>(count);
        int cy = iy;
        for (int i = 0; i < count; i++) {
            if (cy + rowH > area.bottom() - pad) {
                break;
            }
            rows.add(new Rect(ix, cy, iw, rowH));
            cy += rowH + gap;
        }
        return List.copyOf(rows);
    }

    private static String formatCompactGain(double db) {
        String full = JukeboxUiLabels.formatGainDb(db);
        return full.endsWith("dB") ? full.substring(0, full.length() - 2) : full;
    }

    private void drawScaledText(
            GuiGraphicsExtractor g, String text, int x, int y, float scale, int color, boolean shadow) {
        if (text == null || text.isEmpty()) {
            return;
        }
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.text(font, text, 0, 0, color, shadow);
        } finally {
            pose.popMatrix();
        }
    }

    private void drawCenteredScaled(
            GuiGraphicsExtractor g, String text, int centerX, int y, float scale, int color, boolean shadow) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int x = centerX - Math.round(font.width(text) * scale * 0.5f);
        drawScaledText(g, text, x, y, scale, color, shadow);
    }

    private String trimText(String text, int maxPx) {
        if (text == null || text.isEmpty() || maxPx <= 4) {
            return "";
        }
        if (font.width(text) <= maxPx) {
            return text;
        }
        String ell = "…";
        int limit = maxPx - font.width(ell);
        if (limit <= 0) {
            return ell;
        }
        return font.plainSubstrByWidth(text, limit, false) + ell;
    }

    @Override
    public void tick() {
        super.tick();
        if (backToMenuBtn != null) {
            boolean ok = HubMenuReturnGuard.canLeaveForMenu(this);
            backToMenuBtn.active = ok;
            backToMenuBtn.setTooltip(
                    ok ? null : HubBackButtons.buildTooltip(this, null));
        }
    }

    @Override
    public void removed() {
        JukeboxVolumeSync.forceFlush();
        super.removed();
    }

    private final class StoneActionButton extends Button {
        private final int activeTextArgb;
        private final int accentRibbonArgb;

        private StoneActionButton(Rect r, String label, int activeTextArgb, OnPress onPress) {
            this(r, label, activeTextArgb, activeTextArgb, onPress);
        }

        private StoneActionButton(Rect r, String label, int activeTextArgb, int accentRibbonArgb, OnPress onPress) {
            super(r.x(), r.y(), r.width(), r.height(), Component.literal(label), onPress, DEFAULT_NARRATION);
            this.activeTextArgb = activeTextArgb;
            this.accentRibbonArgb = accentRibbonArgb;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            int bx = getX();
            int by = getY();
            int bw = getWidth();
            int bh = getHeight();
            if (bw <= 0 || bh <= 0) {
                return;
            }
            boolean hovered = this.active && this.isHoveredOrFocused();
            McGuiChrome.drawStoneCard(
                    g,
                    bx,
                    by,
                    bw,
                    bh,
                    hovered,
                    !this.active,
                    this.active ? accentRibbonArgb : McUiPalette.ACCENT_NONE);
            String shown = trimText(getMessage().getString(), Math.max(8, bw - 6));
            int tx = bx + Math.max(2, (bw - font.width(shown)) / 2);
            int ty = by + Math.max(1, (bh - 8) / 2);
            int col = this.active ? activeTextArgb : McUiPalette.TEXT_ON_DISABLED;
            g.text(font, shown, tx, ty, col, false);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
