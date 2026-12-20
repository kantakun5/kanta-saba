package dev.fugu.companion.fabric.client.map;

import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import dev.fugu.map.core.protocol.MapDyeColor;
import dev.fugu.map.core.protocol.MapStateCodec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Floating full-map screen (B-242c): stone container + terrain canvas (~68%) and a tabbed
 * side panel (~32%) for pins / deaths / party / events. Follows the Plan C {@code /menu}
 * design system (stone {@code #C6C6C6}, spruce wood header, non-neon, 1.0x text).
 */
public final class FuguMapScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int MAX_VISIBLE_ROWS = 12;
    // Two-line rows (name/state + full-width coordinates) so coordinates never ellipsis-clip.
    private static final int ROW_H = 30;
    private static final int ROW_GAP = 2;
    private static final int BTN_W = 36;
    private static final int BTN_H = 14;
    // Armed-state label for every destructive button (fits the 36px row buttons without clipping).
    static final String DANGER_CONFIRM_LABEL = "確認";
    private static final double MIN_BPP = 0.2;
    private static final double MAX_BPP = 24.0;
    private static final String DEFAULT_DYE_ID = MapDyeColor.FOREST_GREEN.id();
    private static final String[] EVENT_FILTER_LABELS = {"全体", "ボス", "レイド", "経済", "イベント"};
    private static final String[] VISIBILITY_LABELS = {"公開", "おおよそ", "パーティ", "非公開"};

    public enum SideTab {
        PINS("ピン"),
        DEATHS("死亡"),
        PARTY("パーティ"),
        EVENTS("イベント");

        private final String label;

        SideTab(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public String displayName() {
            return label;
        }
    }

    private record Layout(
            int panelX,
            int panelY,
            int panelW,
            int panelH,
            int mapX,
            int mapY,
            int mapW,
            int mapH,
            int sideX,
            int sideY,
            int sideW,
            int sideH,
            int contentX,
            int contentY,
            int contentW,
            int contentBottom) {}

    private final Screen returnScreen;
    private SideTab activeTab = SideTab.PINS;
    private int eventFilter;
    private int visibilityMode;
    private boolean caveMode;
    private boolean followPlayer = true;
    private boolean centerInitialized;
    private double centerWorldX;
    private double centerWorldZ;
    private double blocksPerPixel = 1.0;
    private boolean draggingMap;
    private double lastMouseX;
    private double lastMouseY;
    private boolean renderWarned;
    private boolean terrainWarned;

    private Button backBtn;
    private Button caveBtn;
    private final List<McCreativeTabButton> tabButtons = new ArrayList<>();
    private final List<Button> rowPrimaryButtons = new ArrayList<>();
    private final List<Button> rowSecondaryButtons = new ArrayList<>();
    private Button quickPinBtn;
    private Button prominentDeathBtn;
    private Button partyLeaveBtn;
    private Button partyDisbandBtn;
    private Button partyAcceptBtn;
    private final Button[] visibilityBtns = new Button[VISIBILITY_LABELS.length];
    private final Button[] eventChipBtns = new Button[EVENT_FILTER_LABELS.length];

    private List<MapStateCodec.PinEntry> cachedPins = List.of();
    private List<MapStateCodec.DeathEntry> cachedDeaths = List.of();
    private List<UUID> cachedMembers = List.of();
    private List<MapStateCodec.EventEntry> cachedEvents = List.of();
    private MapStateCodec.PartyEntry cachedParty;

    /** Two-step confirmation state for destructive actions (arm on first click, execute on second). */
    static final class DangerConfirm {
        static final long TIMEOUT_MS = 3000L;

        private String armedKey = "";
        private long armedAtMs;

        boolean tryConfirm(String key, long nowMs) {
            if (isArmed(key, nowMs)) {
                clear();
                return true;
            }
            armedKey = key == null ? "" : key;
            armedAtMs = nowMs;
            return false;
        }

        boolean isArmed(String key, long nowMs) {
            return key != null
                    && !key.isEmpty()
                    && armedKey.equals(key)
                    && nowMs >= armedAtMs
                    && nowMs - armedAtMs <= TIMEOUT_MS;
        }

        void clear() {
            armedKey = "";
            armedAtMs = 0L;
        }

        void expire(long nowMs) {
            if (!armedKey.isEmpty() && nowMs - armedAtMs > TIMEOUT_MS) {
                clear();
            }
        }
    }

    private final DangerConfirm dangerConfirm = new DangerConfirm();

    public FuguMapScreen() {
        this(null);
    }

    public FuguMapScreen(Screen returnScreen) {
        super(Component.literal("Fugu マップ"));
        this.returnScreen = returnScreen;
    }

    public void selectSideTab(SideTab tab) {
        clearDangerArm();
        if (tab != null) {
            this.activeTab = tab;
        }
        syncSideWidgets();
    }

    public SideTab activeSideTab() {
        return activeTab;
    }

    // ------------------------------------------------------------------ layout

    private Layout layout() {
        int panelW = Math.max(40, Math.min(Math.max(40, width - 8), (int) Math.round(width * 0.92)));
        int panelH = Math.max(40, Math.min(Math.max(40, height - 8), (int) Math.round(height * 0.92)));
        int panelX = Math.max(0, (width - panelW) / 2);
        int panelY = Math.max(0, (height - panelH) / 2);
        int innerW = Math.max(40, panelW - 12);
        int mapW = Math.max(40, innerW * 64 / 100);
        int sideW = Math.max(40, innerW - mapW - 4);
        int mapX = panelX + 4;
        int sideX = mapX + mapW + 4;
        int mapY = panelY + 24;
        int mapH = Math.max(40, panelH - 28);
        int sideY = mapY;
        int sideH = mapH;
        return new Layout(
                panelX,
                panelY,
                panelW,
                panelH,
                mapX,
                mapY,
                mapW,
                mapH,
                sideX,
                sideY,
                sideW,
                sideH,
                sideX + 5,
                sideY + 18,
                Math.max(40, sideW - 10),
                sideY + sideH - 5);
    }

    /**
     * Tab widths from measured label widths: each tab gets at least {@code labelWidth + 8}
     * (so the creative-tab trim at {@code width - 4} never ellipsizes), and any surplus is
     * distributed proportionally to label width (largest-remainder). {@code availablePx}
     * includes the 1px gaps between tabs. When even the minima do not fit, falls back to an
     * equal split of the width budget.
     */
    static int[] layoutTabWidths(int availablePx, int[] labelWidths) {
        int n = labelWidths == null ? 0 : labelWidths.length;
        if (n == 0) {
            return new int[0];
        }
        int budget = Math.max(0, availablePx - Math.max(0, n - 1));
        int[] mins = new int[n];
        int sumMin = 0;
        int sumLabel = 0;
        for (int i = 0; i < n; i++) {
            int labelW = Math.max(0, labelWidths[i]);
            mins[i] = labelW + 8;
            sumMin += mins[i];
            sumLabel += labelW;
        }
        int[] widths = new int[n];
        if (sumMin > budget) {
            int base = budget / n;
            int rem = budget % n;
            for (int i = 0; i < n; i++) {
                widths[i] = base + (i < rem ? 1 : 0);
            }
            return widths;
        }
        int extra = budget - sumMin;
        int totalWeight = sumLabel > 0 ? sumLabel : sumMin;
        int distributed = 0;
        int[] remainders = new int[n];
        for (int i = 0; i < n; i++) {
            int weight = sumLabel > 0 ? Math.max(0, labelWidths[i]) : mins[i];
            long numerator = (long) extra * weight;
            widths[i] = mins[i] + (int) (numerator / totalWeight);
            remainders[i] = (int) (numerator % totalWeight);
            distributed += widths[i] - mins[i];
        }
        int leftover = extra - distributed;
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        java.util.Arrays.sort(
                order,
                (a, b) -> {
                    int byRemainder = Integer.compare(remainders[b], remainders[a]);
                    return byRemainder != 0 ? byRemainder : Integer.compare(a, b);
                });
        for (int k = 0; k < leftover && k < n; k++) {
            widths[order[k]]++;
        }
        return widths;
    }

    private static int pinsListY(Layout l) {
        return l.contentY() + 22;
    }

    private static int deathsListY(Layout l) {
        return l.contentY() + 22;
    }

    private static int partyMembersY(Layout l) {
        return l.contentY() + 36;
    }

    private static int partyRowH() {
        return 20;
    }

    private static int partyActionsY(Layout l) {
        return partyMembersY(l) + 8 * (partyRowH() + 2) + 4;
    }

    private static int visibilityButtonsY(Layout l) {
        return partyActionsY(l) + 34;
    }

    private static int eventsListY(Layout l) {
        return l.contentY() + 44;
    }

    private int listYForTab(Layout l) {
        return switch (activeTab) {
            case PINS -> pinsListY(l);
            case DEATHS -> deathsListY(l);
            case PARTY -> partyMembersY(l);
            case EVENTS -> eventsListY(l);
        };
    }

    private int rowHeightForTab() {
        return activeTab == SideTab.PARTY ? partyRowH() : ROW_H;
    }

    private int visibleRowCount(Layout l, int total) {
        int perRow = rowHeightForTab() + ROW_GAP;
        int fit = perRow > 0 ? Math.max(0, (l.contentBottom() - listYForTab(l)) / perRow) : 0;
        return Math.min(MAX_VISIBLE_ROWS, Math.min(fit, Math.max(0, total)));
    }

    private int listSizeForTab() {
        return switch (activeTab) {
            case PINS -> cachedPins.size();
            case DEATHS -> cachedDeaths.size();
            case PARTY -> cachedMembers.size();
            case EVENTS -> cachedEvents.size();
        };
    }

    // ------------------------------------------------------------------ init

    @Override
    protected void init() {
        super.init();
        Layout l = layout();
        centerOnPlayerIfNeeded();
        tabButtons.clear();
        rowPrimaryButtons.clear();
        rowSecondaryButtons.clear();

        int headerY = l.panelY() + 4;
        backBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                l.panelX() + 4, headerY, 76, 18, Component.literal("← メニュー"), b -> goBack()));
        syncBackButton();
        int right = l.panelX() + l.panelW() - 4;
        Button closeBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                right - 18, headerY, 18, 18, Component.literal("×"), b -> onClose()));
        right = closeBtn.getX() - 4;
        Button hudBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                right - 62,
                                headerY,
                                62,
                                18,
                                Component.literal("HUD設定"),
                                b -> {
                                    playClickSound(1.15f);
                                    Minecraft mc = client();
                                    if (mc != null && mc.gui != null) {
                                        mc.gui.setScreen(new CombatHudLayoutScreen(this, HudPart.MINIMAP_HUD));
                                    }
                                }));
        right = hudBtn.getX() - 2;
        caveBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                right - 52,
                                headerY,
                                52,
                                18,
                                Component.literal(caveMode ? "洞窟" : "地上"),
                                b -> {
                                    clearDangerArm();
                                    caveMode = !caveMode;
                                    caveBtn.setMessage(Component.literal(caveMode ? "洞窟" : "地上"));
                                }));
        right = caveBtn.getX() - 2;
        Button centerBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                right - 52,
                                headerY,
                                52,
                                18,
                                Component.literal("中心へ"),
                                b -> {
                                    clearDangerArm();
                                    followPlayer = true;
                                    centerOnPlayerIfNeeded(true);
                                }));
        right = centerBtn.getX() - 6;
        Button zoomInBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                right - 18, headerY, 18, 18, Component.literal("+"), b -> zoomBy(0.8)));
        right = zoomInBtn.getX() - 2;
        addRenderableWidget(
                new McLightDisabledButton(
                        right - 18, headerY, 18, 18, Component.literal("-"), b -> zoomBy(1.25)));

        // Side tabs (creative-top style fused into the side stone panel). Widths are measured
        // from the labels so パーティ/イベント never ellipsize at narrow logical widths.
        SideTab[] tabs = SideTab.values();
        int[] tabLabelWidths = new int[tabs.length];
        for (int i = 0; i < tabs.length; i++) {
            tabLabelWidths[i] =
                    font != null ? font.width(tabs[i].label()) : tabs[i].label().length() * 8;
        }
        int[] tabWidths = layoutTabWidths(Math.max(0, l.sideW() - 2), tabLabelWidths);
        int tabX = l.sideX() + 1;
        for (int i = 0; i < tabs.length; i++) {
            SideTab tab = tabs[i];
            int tabW = tabWidths[i];
            tabButtons.add(
                    addRenderableWidget(
                            new McCreativeTabButton(
                                    tabX,
                                    l.sideY() + 1,
                                    tabW,
                                    15,
                                    Component.literal(tab.label()),
                                    b -> {
                                        playClickSound(1.2f);
                                        selectSideTab(tab);
                                    },
                                    () -> activeTab == tab)));
            tabX += tabW + 1;
        }

        int cx = l.contentX();
        int cw = l.contentW();
        quickPinBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                cx, l.contentY(), cw, 18, Component.literal("+ 現在地にピン"),
                                b -> createPersonalPinAtPlayer()));
        prominentDeathBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                cx, l.contentY(), cw, 18, Component.literal("回収地点へ案内"),
                                b -> navigateToFirstActiveDeath()));

        int partyBtnW = Math.max(30, (cw - 4) / 3);
        int pay = partyActionsY(l);
        partyLeaveBtn =
                addRenderableWidget(
                        new DangerButton(
                                cx, pay, partyBtnW, 18, Component.literal("離脱"),
                                b -> sendPartyLeaveGuarded(),
                                () -> isDangerArmed("party-leave"),
                                () -> true));
        partyDisbandBtn =
                addRenderableWidget(
                        new DangerButton(
                                cx + partyBtnW + 2, pay, partyBtnW, 18, Component.literal("解散"),
                                b -> sendPartyDisbandGuarded(),
                                () -> isDangerArmed("party-disband"),
                                () -> true));
        partyAcceptBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                cx + (partyBtnW + 2) * 2,
                                pay,
                                Math.max(20, cx + cw - (cx + (partyBtnW + 2) * 2)),
                                18,
                                Component.literal("招待承諾"),
                                b -> sendPartyAcceptGuarded()));

        int visW = Math.max(20, (cw - 3) / VISIBILITY_LABELS.length);
        int visY = visibilityButtonsY(l);
        for (int i = 0; i < VISIBILITY_LABELS.length; i++) {
            int mode = i;
            visibilityBtns[i] =
                    addRenderableWidget(
                            new VisibilityButton(
                                    cx + i * (visW + 1),
                                    visY,
                                    visW,
                                    18,
                                    Component.literal(VISIBILITY_LABELS[i]),
                                    b -> setVisibilityMode(mode),
                                    () -> visibilityMode == mode));
        }

        // Event filter chips: row1 全体/ボス/レイド, row2 経済/イベント (labels never clip).
        int chipGap = 2;
        int chipRow1W = Math.max(24, (cw - chipGap * 2) / 3);
        int chipRow2W = Math.max(24, (cw - chipGap) / 2);
        int chipY1 = l.contentY();
        int chipY2 = l.contentY() + 22;
        eventChipBtns[0] = makeEventChip(cx, chipY1, chipRow1W, 0);
        eventChipBtns[1] = makeEventChip(cx + chipRow1W + chipGap, chipY1, chipRow1W, 1);
        eventChipBtns[2] = makeEventChip(cx + (chipRow1W + chipGap) * 2, chipY1, Math.max(20, cx + cw - (cx + (chipRow1W + chipGap) * 2)), 2);
        eventChipBtns[3] = makeEventChip(cx, chipY2, chipRow2W, 3);
        eventChipBtns[4] = makeEventChip(cx + chipRow2W + chipGap, chipY2, Math.max(20, cx + cw - (cx + chipRow2W + chipGap)), 4);

        // Row action button pool (primary/secondary per visible row).
        for (int i = 0; i < MAX_VISIBLE_ROWS; i++) {
            int slot = i;
            Button primary =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    cx + cw - BTN_W * 2 - 4,
                                    pinsListY(l) + slot * (ROW_H + ROW_GAP) + 2,
                                    BTN_W,
                                    BTN_H,
                                    Component.literal("案内"),
                                    b -> onRowPrimary(slot)));
            Button secondary =
                    addRenderableWidget(
                            new DangerButton(
                                    cx + cw - BTN_W - 2,
                                    pinsListY(l) + slot * (ROW_H + ROW_GAP) + 2,
                                    BTN_W,
                                    BTN_H,
                                    Component.literal("削除"),
                                    b -> onRowSecondary(slot),
                                    () -> isDangerArmed(dangerKeyForSecondarySlot(slot)),
                                    () -> activeTab == SideTab.PINS || activeTab == SideTab.PARTY));
            primary.visible = false;
            secondary.visible = false;
            rowPrimaryButtons.add(primary);
            rowSecondaryButtons.add(secondary);
        }

        syncSideWidgets();
    }

    private Button makeEventChip(int x, int y, int w, int filter) {
        return addRenderableWidget(
                new McLightDisabledButton(
                        x, y, w, 18, Component.literal(EVENT_FILTER_LABELS[filter]),
                        b -> {
                            clearDangerArm();
                            eventFilter = filter;
                            syncSideWidgets();
                        }));
    }

    // ------------------------------------------------------------------ sync

    public void syncSideWidgets() {
        dangerConfirm.expire(System.currentTimeMillis());
        MapClientState state = MapClientState.get();
        cachedPins = state.pins();
        cachedDeaths = state.deaths();
        cachedParty = state.party().orElse(null);
        cachedMembers = cachedParty != null ? cachedParty.memberUuids() : List.of();
        cachedEvents = filteredEvents(state.events());
        Layout l = layout();
        UUID self = actorUuid();
        boolean inParty = cachedParty != null && !cachedMembers.isEmpty();
        boolean leader = inParty && self != null && cachedParty.leaderUuid().equals(self);

        if (quickPinBtn != null) {
            quickPinBtn.visible = activeTab == SideTab.PINS;
            quickPinBtn.active = quickPinBtn.visible && self != null;
            quickPinBtn.setX(l.contentX());
            quickPinBtn.setY(l.contentY());
        }
        if (prominentDeathBtn != null) {
            prominentDeathBtn.visible = activeTab == SideTab.DEATHS;
            prominentDeathBtn.active =
                    prominentDeathBtn.visible && state.firstActiveItemDeath().isPresent();
            prominentDeathBtn.setX(l.contentX());
            prominentDeathBtn.setY(l.contentY());
        }
        if (partyLeaveBtn != null) {
            partyLeaveBtn.visible = activeTab == SideTab.PARTY;
            partyLeaveBtn.active = partyLeaveBtn.visible && inParty && self != null;
            partyLeaveBtn.setMessage(
                    Component.literal(isDangerArmed("party-leave") ? DANGER_CONFIRM_LABEL : "離脱"));
        }
        if (partyDisbandBtn != null) {
            partyDisbandBtn.visible = activeTab == SideTab.PARTY;
            partyDisbandBtn.active = partyDisbandBtn.visible && leader;
            partyDisbandBtn.setMessage(
                    Component.literal(isDangerArmed("party-disband") ? DANGER_CONFIRM_LABEL : "解散"));
        }
        if (partyAcceptBtn != null) {
            partyAcceptBtn.visible = activeTab == SideTab.PARTY;
            partyAcceptBtn.active = partyAcceptBtn.visible && !inParty && self != null;
        }
        for (int i = 0; i < visibilityBtns.length; i++) {
            Button btn = visibilityBtns[i];
            if (btn != null) {
                btn.visible = activeTab == SideTab.PARTY;
                btn.active = btn.visible && self != null;
                btn.setMessage(Component.literal(VISIBILITY_LABELS[i]));
            }
        }
        for (int i = 0; i < eventChipBtns.length; i++) {
            Button btn = eventChipBtns[i];
            if (btn != null) {
                btn.visible = activeTab == SideTab.EVENTS;
                btn.active = btn.visible;
                String label = (eventFilter == i ? "▶ " : "") + EVENT_FILTER_LABELS[i];
                btn.setMessage(Component.literal(label));
            }
        }

        int visible = visibleRowCount(l, listSizeForTab());
        int listY = listYForTab(l);
        int rowH = rowHeightForTab();
        int rowRight = l.contentX() + l.contentW();
        int secondaryX = rowRight - 2 - BTN_W;
        int primaryX = secondaryX - 2 - BTN_W;
        for (int slot = 0; slot < MAX_VISIBLE_ROWS; slot++) {
            boolean show = slot < visible && slot < rowPrimaryButtons.size();
            int rowY = listY + slot * (rowH + ROW_GAP);
            int btnY =
                    rowY
                            + (activeTab == SideTab.PARTY
                                    ? Math.max(0, (rowH - BTN_H) / 2)
                                    : 2);
            Button primary = slot < rowPrimaryButtons.size() ? rowPrimaryButtons.get(slot) : null;
            Button secondary = slot < rowSecondaryButtons.size() ? rowSecondaryButtons.get(slot) : null;
            if (primary != null) {
                primary.setX(primaryX);
                primary.setY(btnY);
                primary.visible = show && primaryVisibleForSlot(slot, leader, self);
                primary.active = primary.visible;
                primary.setMessage(Component.literal(primaryLabelForTab()));
            }
            if (secondary != null) {
                secondary.setX(secondaryX);
                secondary.setY(btnY);
                secondary.visible = show && secondaryVisibleForSlot(slot, leader, self);
                secondary.active = secondary.visible;
                secondary.setMessage(Component.literal(secondaryLabelForSlot(slot)));
            }
        }
        if (caveBtn != null) {
            caveBtn.setMessage(Component.literal(caveMode ? "洞窟" : "地上"));
        }
        syncBackButton();
    }

    private void syncBackButton() {
        if (backBtn == null) {
            return;
        }
        // With a return screen this button simply goes back there; the raid/menu lock only
        // applies to the confirmed menu return when there is no return screen.
        boolean canBack = returnScreen != null || HubMenuReturnGuard.canLeaveForMenu(this);
        backBtn.active = canBack;
        backBtn.setTooltip(canBack ? null : HubBackButtons.buildTooltip(this, null));
    }

    private boolean primaryVisibleForSlot(int slot, boolean leader, UUID self) {
        return switch (activeTab) {
            case PINS, DEATHS -> true;
            case PARTY -> leader && slot < cachedMembers.size() && !cachedMembers.get(slot).equals(self);
            case EVENTS -> false;
        };
    }

    private boolean secondaryVisibleForSlot(int slot, boolean leader, UUID self) {
        return switch (activeTab) {
            case PINS, DEATHS, EVENTS -> true;
            case PARTY -> leader && slot < cachedMembers.size() && !cachedMembers.get(slot).equals(self);
        };
    }

    private String primaryLabelForTab() {
        return switch (activeTab) {
            case PARTY -> "委譲";
            default -> "案内";
        };
    }

    private String secondaryLabelForTab() {
        return switch (activeTab) {
            case PINS -> "削除";
            case DEATHS -> "確認済";
            case PARTY -> "追放";
            case EVENTS -> "案内";
        };
    }

    private boolean tryDangerConfirm(String key) {
        return dangerConfirm.tryConfirm(key, System.currentTimeMillis());
    }

    private boolean isDangerArmed(String key) {
        return key != null && dangerConfirm.isArmed(key, System.currentTimeMillis());
    }

    private void clearDangerArm() {
        dangerConfirm.clear();
    }

    private String dangerKeyForSecondarySlot(int slot) {
        return switch (activeTab) {
            case PINS ->
                    slot >= 0 && slot < cachedPins.size()
                            ? "pin:" + cachedPins.get(slot).pinId()
                            : null;
            case PARTY ->
                    slot >= 0 && slot < cachedMembers.size()
                            ? "party-kick:" + cachedMembers.get(slot)
                            : null;
            default -> null;
        };
    }

    private String secondaryLabelForSlot(int slot) {
        String key = dangerKeyForSecondarySlot(slot);
        if (key != null && isDangerArmed(key)) {
            return DANGER_CONFIRM_LABEL;
        }
        return secondaryLabelForTab();
    }

    // ------------------------------------------------------------------ actions

    private void onRowPrimary(int slot) {
        clearDangerArm();
        switch (activeTab) {
            case PINS -> {
                if (slot < cachedPins.size()) {
                    MapStateCodec.PinEntry pin = cachedPins.get(slot);
                    startNavigation(pin.worldName(), pin.x(), pin.y(), pin.z(), pin.name(), Optional.empty());
                }
            }
            case DEATHS -> {
                if (slot < cachedDeaths.size()) {
                    MapStateCodec.DeathEntry death = cachedDeaths.get(slot);
                    startNavigation(death.worldName(), death.x(), death.y(), death.z(), "死亡地点", Optional.empty());
                }
            }
            case PARTY -> {
                if (slot < cachedMembers.size()) {
                    UUID target = cachedMembers.get(slot);
                    UUID self = actorUuid();
                    if (self != null && target != null) {
                        runNetwork(() -> MapNetworking.sendPartyTransferLeader(self, target));
                    }
                }
            }
            case EVENTS -> {}
        }
    }

    private void onRowSecondary(int slot) {
        switch (activeTab) {
            case PINS -> {
                if (slot < cachedPins.size()) {
                    MapStateCodec.PinEntry pin = cachedPins.get(slot);
                    if (!tryDangerConfirm("pin:" + pin.pinId())) {
                        return;
                    }
                    deletePin(pin);
                }
            }
            case DEATHS -> {
                clearDangerArm();
                if (slot < cachedDeaths.size()) {
                    confirmDeath(cachedDeaths.get(slot));
                }
            }
            case PARTY -> {
                if (slot < cachedMembers.size()) {
                    UUID target = cachedMembers.get(slot);
                    UUID self = actorUuid();
                    if (self != null && target != null) {
                        if (!tryDangerConfirm("party-kick:" + target)) {
                            return;
                        }
                        runNetwork(() -> MapNetworking.sendPartyKick(self, target));
                    }
                }
            }
            case EVENTS -> {
                clearDangerArm();
                if (slot < cachedEvents.size()) {
                    MapStateCodec.EventEntry event = cachedEvents.get(slot);
                    startNavigation(event.worldName(), event.x(), event.y(), event.z(), event.title(), Optional.empty());
                }
            }
        }
    }

    private void navigateToFirstActiveDeath() {
        clearDangerArm();
        MapClientState.get()
                .firstActiveItemDeath()
                .ifPresent(death -> startNavigation(
                        death.worldName(), death.x(), death.y(), death.z(), "死亡地点", Optional.empty()));
    }

    private void createPersonalPinAtPlayer() {
        clearDangerArm();
        Minecraft mc = client();
        UUID self = actorUuid();
        if (mc == null || mc.player == null || self == null) {
            return;
        }
        String name = MapClientState.get().nextQuickPinName();
        double x = mc.player.getX();
        double y = mc.player.getY();
        double z = mc.player.getZ();
        String world = currentServerWorldName(mc);
        runNetwork(() -> MapNetworking.sendCreatePersonalPin(self, world, x, y, z, name, DEFAULT_DYE_ID));
        playClickSound(1.25f);
    }

    private void deletePin(MapStateCodec.PinEntry pin) {
        UUID self = actorUuid();
        if (self == null || pin == null) {
            return;
        }
        // PinEntry carries no kind flag; party temporary pins are created as 「一時ピン」.
        if (pin.name() != null && pin.name().startsWith("一時ピン")) {
            runNetwork(() -> MapNetworking.sendDeletePartyPin(self, pin.pinId()));
        } else {
            runNetwork(() -> MapNetworking.sendDeletePersonalPin(self, pin.pinId()));
        }
    }

    private void confirmDeath(MapStateCodec.DeathEntry death) {
        clearDangerArm();
        UUID self = actorUuid();
        if (self == null || death == null) {
            return;
        }
        runNetwork(() -> MapNetworking.sendConfirmDeath(
                self, death.deathId(), death.worldName(), death.x(), death.y(), death.z()));
    }

    private void startNavigation(
            String world, double x, double y, double z, String label, Optional<UUID> targetUuid) {
        clearDangerArm();
        UUID self = actorUuid();
        if (self == null) {
            return;
        }
        String safeWorld = world != null && !world.isBlank() ? world : currentServerWorldName(client());
        String safeLabel = label != null && !label.isBlank() ? label : "目的地";
        runNetwork(() -> MapNetworking.sendNavStart(self, safeWorld, x, y, z, safeLabel, targetUuid));
        playClickSound(1.3f);
    }

    private void setVisibilityMode(int mode) {
        clearDangerArm();
        UUID self = actorUuid();
        if (self == null || mode < 0 || mode >= VISIBILITY_LABELS.length) {
            return;
        }
        visibilityMode = mode;
        runNetwork(() -> MapNetworking.sendSetVisibility(self, mode));
        playClickSound(1.2f);
    }

    private void sendPartyLeaveGuarded() {
        UUID self = actorUuid();
        if (self != null && tryDangerConfirm("party-leave")) {
            runNetwork(() -> MapNetworking.sendPartyLeave(self));
        }
    }

    private void sendPartyDisbandGuarded() {
        UUID self = actorUuid();
        if (self != null && tryDangerConfirm("party-disband")) {
            runNetwork(() -> MapNetworking.sendPartyDisband(self));
        }
    }

    private void sendPartyAcceptGuarded() {
        clearDangerArm();
        UUID self = actorUuid();
        if (self != null) {
            runNetwork(() -> MapNetworking.sendPartyAccept(self, Optional.empty()));
        }
    }

    private void runNetwork(Runnable action) {
        try {
            action.run();
        } catch (Throwable t) {
            LOG.debug("FuguMapScreen network send failed: {}", t.toString());
        }
    }

    private void zoomBy(double factor) {
        clearDangerArm();
        blocksPerPixel = clampBpp(blocksPerPixel * factor);
    }

    private static double clampBpp(double v) {
        if (!Double.isFinite(v)) {
            return 1.0;
        }
        return Math.max(MIN_BPP, Math.min(MAX_BPP, v));
    }

    // ------------------------------------------------------------------ render

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
        g.fill(0, 0, width, height, 0x38101010);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            syncSideWidgets();
            Layout l = layout();
            McGuiChrome.drawTexturedContainerPanel(g, l.panelX(), l.panelY(), l.panelW(), l.panelH());

            // Wood header bar across the top of the stone panel (buttons drawn as widgets).
            int headerX = l.panelX() + 3;
            int headerW = Math.max(20, l.panelW() - 6);
            McGuiChrome.drawWoodHeaderBar(
                    g, headerX, l.panelY() + 3, headerW, 20, MapDyeColor.FOREST_GREEN.argb());
            int titleX = headerX + 84;
            int titleMaxW = Math.max(16, headerX + headerW - 248 - titleX);
            String title = trimText("Fugu マップ", titleMaxW);
            g.text(font, title, titleX, l.panelY() + 9, McUiPalette.WOOD_HEADER_TEXT, true);

            renderMap(g, l, mouseX, mouseY);

            McGuiChrome.drawTexturedContainerPanel(g, l.sideX(), l.sideY(), l.sideW(), l.sideH());
            renderSideContent(g, l, mouseX, mouseY);

            super.extractRenderState(g, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguMapScreen render failed", t);
            }
        }
    }

    private void renderMap(GuiGraphicsExtractor g, Layout l, int mouseX, int mouseY) {
        Minecraft mc = client();
        if (followPlayer && mc != null && mc.player != null) {
            centerWorldX = mc.player.getX();
            centerWorldZ = mc.player.getZ();
            centerInitialized = true;
        }
        McGuiChrome.drawInsetWell(g, l.mapX(), l.mapY(), l.mapW(), l.mapH(), McUiPalette.STAGE_BG_TOP);
        g.enableScissor(l.mapX(), l.mapY(), l.mapX() + l.mapW(), l.mapY() + l.mapH());
        try {
            boolean terrainDrawn = false;
            if (mc != null) {
                try {
                    MapTileAtlas.get()
                            .renderTerrainRegion(
                                    g,
                                    mc,
                                    MapClientState.get(),
                                    l.mapX(),
                                    l.mapY(),
                                    l.mapW(),
                                    l.mapH(),
                                    centerWorldX,
                                    centerWorldZ,
                                    blocksPerPixel,
                                    caveMode);
                    terrainDrawn = true;
                } catch (Throwable t) {
                    if (!terrainWarned) {
                        terrainWarned = true;
                        LOG.debug("MapTileAtlas terrain render fallback: {}", t.toString());
                    }
                }
            }
            if (!terrainDrawn) {
                g.fill(l.mapX(), l.mapY(), l.mapX() + l.mapW(), l.mapY() + l.mapH(), McUiPalette.STAGE_BG_TOP);
            }
            drawCanvasVignette(g, l);
            Map<String, int[]> shiftedMarkers = shiftedMarkerPositions(l);
            drawNavigationLine(g, l);
            drawEventMarkers(g, l, mouseX, mouseY, shiftedMarkers);
            drawDeathMarkers(g, l, mouseX, mouseY, shiftedMarkers);
            drawPinMarkers(g, l, mouseX, mouseY, shiftedMarkers);
            drawActorMarkers(g, l, mouseX, mouseY, shiftedMarkers);
        } finally {
            g.disableScissor();
        }
        g.outline(l.mapX(), l.mapY(), l.mapW(), l.mapH(), McUiPalette.PANEL_OUTLINE);
        drawMapOverlays(g, l);
    }

    private void drawMapOverlays(GuiGraphicsExtractor g, Layout l) {
        int northX = l.mapX() + l.mapW() - 20;
        int northY = l.mapY() + 4;
        g.fill(northX - 2, northY - 1, northX + 14, northY + 11, 0xCC1A1A1C);
        g.outline(northX - 2, northY - 1, 16, 12, McUiPalette.PANEL_OUTLINE);
        g.text(font, "北", northX + 1, northY + 1, McUiPalette.DARK_TEXT_PRIMARY, true);

        String scale = "1px ≒ " + formatBpp() + "m";
        int scaleW = font.width(scale) + 8;
        int scaleX = l.mapX() + l.mapW() - scaleW - 4;
        int scaleY = l.mapY() + l.mapH() - 15;
        g.fill(scaleX, scaleY, scaleX + scaleW, scaleY + 11, 0xCC1A1A1C);
        g.text(font, scale, scaleX + 4, scaleY + 2, McUiPalette.DARK_TEXT_PRIMARY, true);

        String hint = trimText("ドラッグ:移動 / 右クリック:一時ピン", Math.max(30, l.mapW() - 70));
        int hintW = font.width(hint) + 8;
        int hintX = l.mapX() + 4;
        int hintY = l.mapY() + l.mapH() - 15;
        if (hintX + hintW < scaleX - 2) {
            g.fill(hintX, hintY, hintX + hintW, hintY + 11, 0xCC1A1A1C);
            g.text(font, hint, hintX + 4, hintY + 2, McUiPalette.DARK_TEXT_PRIMARY, true);
        }
    }

    private String formatBpp() {
        if (blocksPerPixel < 1.0) {
            return String.format(Locale.ROOT, "%.2f", blocksPerPixel);
        }
        if (blocksPerPixel < 10.0) {
            return String.format(Locale.ROOT, "%.1f", blocksPerPixel);
        }
        return Integer.toString((int) Math.round(blocksPerPixel));
    }

    private void drawNavigationLine(GuiGraphicsExtractor g, Layout l) {
        Optional<MapStateCodec.NavEntry> nav = MapClientState.get().navigation();
        if (nav.isEmpty() || !nav.get().active()) {
            return;
        }
        MapStateCodec.NavEntry target = nav.get();
        if (!sameWorld(target.worldName())) {
            return;
        }
        int tx = worldToScreenX(l, target.x());
        int ty = worldToScreenY(l, target.z());
        int clampedX = Math.max(l.mapX() + 4, Math.min(l.mapX() + l.mapW() - 5, tx));
        int clampedY = Math.max(l.mapY() + 4, Math.min(l.mapY() + l.mapH() - 5, ty));
        int px = worldToScreenX(l, centerWorldX);
        int py = worldToScreenY(l, centerWorldZ);
        Minecraft mc = client();
        if (mc != null && mc.player != null) {
            px = worldToScreenX(l, mc.player.getX());
            py = worldToScreenY(l, mc.player.getZ());
        }
        double dx = clampedX - px;
        double dy = clampedY - py;
        double dist = Math.hypot(dx, dy);
        if (dist < 1.0) {
            return;
        }
        int steps = Math.max(1, (int) (dist / 3.0));
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            int lx = (int) Math.round(px + dx * t);
            int ly = (int) Math.round(py + dy * t);
            g.fill(lx - 1, ly - 1, lx + 1, ly + 1, McUiPalette.CREATIVE_TAB_GOLD);
        }
        if (tx >= l.mapX() && tx < l.mapX() + l.mapW() && ty >= l.mapY() && ty < l.mapY() + l.mapH()) {
            g.outline(tx - 7, ty - 7, 14, 14, McUiPalette.CREATIVE_TAB_GOLD);
        }
    }

    private void drawEventMarkers(
            GuiGraphicsExtractor g, Layout l, int mouseX, int mouseY, Map<String, int[]> shiftedMarkers) {
        int hovered = hoveredRowIndexFor(SideTab.EVENTS, l, mouseX, mouseY);
        int filteredIndex = -1;
        for (MapStateCodec.EventEntry event : MapClientState.get().events()) {
            if (!matchesEventFilter(event, eventFilter)) {
                continue;
            }
            filteredIndex++;
            if (!sameWorld(event.worldName())) {
                continue;
            }
            int sx = worldToScreenX(l, event.x());
            int sy = worldToScreenY(l, event.z());
            if (event.radius() > 0) {
                double half = event.radius() / blocksPerPixel;
                int rx = (int) Math.round(sx - half);
                int ry = (int) Math.round(sy - half);
                int rw = (int) Math.round(half * 2);
                if (rw > 2 && rx >= l.mapX() && ry >= l.mapY()
                        && rx + rw <= l.mapX() + l.mapW() && ry + rw <= l.mapY() + l.mapH()) {
                    g.outline(rx, ry, rw, rw, categoryColor(event.category()));
                }
            }
            if (!insideMap(l, sx, sy)) {
                continue;
            }
            int[] pos = markerPos(shiftedMarkers, "event:" + event.eventId(), sx, sy);
            drawDiamondMarker(g, pos[0], pos[1], 5, categoryColor(event.category()));
            if (filteredIndex == hovered) {
                drawGoldHoverFrame(g, pos[0], pos[1], 5);
            }
        }
    }

    private void drawDeathMarkers(
            GuiGraphicsExtractor g, Layout l, int mouseX, int mouseY, Map<String, int[]> shiftedMarkers) {
        int hovered = hoveredRowIndexFor(SideTab.DEATHS, l, mouseX, mouseY);
        List<MapStateCodec.DeathEntry> deaths = MapClientState.get().deaths();
        for (int i = 0; i < deaths.size(); i++) {
            MapStateCodec.DeathEntry death = deaths.get(i);
            if (!sameWorld(death.worldName())) {
                continue;
            }
            int sx = worldToScreenX(l, death.x());
            int sy = worldToScreenY(l, death.z());
            if (!insideMap(l, sx, sy)) {
                continue;
            }
            int[] pos = markerPos(shiftedMarkers, "death:" + death.deathId(), sx, sy);
            sx = pos[0];
            sy = pos[1];
            boolean empty = MapClientState.DEATH_STATE_EMPTY_DEATH.equals(death.state());
            int size;
            if (empty) {
                size = 7;
                drawSquareMarker(g, sx, sy, size, McUiPalette.TEXT_MUTED, McUiPalette.PANEL_OUTLINE);
            } else if (MapClientState.isActiveItemDeath(death)) {
                size = 11;
                drawSquareMarker(g, sx, sy, size, McUiPalette.BAR_LOW, McUiPalette.PANEL_OUTLINE);
                g.fill(sx - 1, sy - 1, sx + 2, sy + 2, McUiPalette.PANEL_BEVEL_LIGHT);
            } else {
                size = 9;
                drawSquareMarker(g, sx, sy, size, MapDyeColor.SLATE_STONE.argb(), McUiPalette.PANEL_OUTLINE);
                g.fill(sx - 1, sy - 1, sx + 2, sy + 2, McUiPalette.PANEL_BEVEL_LIGHT);
            }
            if (i == hovered) {
                drawGoldHoverFrame(g, sx, sy, size / 2);
            }
        }
    }

    private void drawPinMarkers(
            GuiGraphicsExtractor g, Layout l, int mouseX, int mouseY, Map<String, int[]> shiftedMarkers) {
        int hovered = hoveredRowIndexFor(SideTab.PINS, l, mouseX, mouseY);
        List<MapStateCodec.PinEntry> pins = MapClientState.get().pins();
        for (int i = 0; i < pins.size(); i++) {
            MapStateCodec.PinEntry pin = pins.get(i);
            if (!sameWorld(pin.worldName())) {
                continue;
            }
            int sx = worldToScreenX(l, pin.x());
            int sy = worldToScreenY(l, pin.z());
            if (!insideMap(l, sx, sy)) {
                continue;
            }
            int[] pos = markerPos(shiftedMarkers, "pin:" + pin.pinId(), sx, sy);
            sx = pos[0];
            sy = pos[1];
            int color = MapDyeColor.fromIdOrDefault(pin.dyeColorId()).argb();
            drawSquareMarker(g, sx, sy, 10, color, McUiPalette.PANEL_OUTLINE);
            g.fill(sx - 1, sy - 1, sx + 2, sy + 2, McUiPalette.PANEL_BEVEL_LIGHT);
            if (i == hovered) {
                drawGoldHoverFrame(g, sx, sy, 5);
            }
        }
    }

    private void drawActorMarkers(
            GuiGraphicsExtractor g, Layout l, int mouseX, int mouseY, Map<String, int[]> shiftedMarkers) {
        int hoveredPartyIndex = hoveredRowIndexFor(SideTab.PARTY, l, mouseX, mouseY);
        UUID hoveredMember =
                hoveredPartyIndex >= 0 && hoveredPartyIndex < cachedMembers.size()
                        ? cachedMembers.get(hoveredPartyIndex)
                        : null;
        for (MapStateCodec.ActorEntry actor : MapClientState.get().actors()) {
            int sx = worldToScreenX(l, actor.x());
            int sy = worldToScreenY(l, actor.z());
            if (!insideMap(l, sx, sy)) {
                continue;
            }
            int[] pos = markerPos(shiftedMarkers, "actor:" + actor.uuid(), sx, sy);
            sx = pos[0];
            sy = pos[1];
            boolean partyHovered = actor.uuid() != null && actor.uuid().equals(hoveredMember);
            boolean self = (actor.flags() & MapStateCodec.ACTOR_FLAG_SELF) != 0;
            boolean party = (actor.flags() & MapStateCodec.ACTOR_FLAG_IN_PARTY) != 0;
            boolean approximate = (actor.flags() & MapStateCodec.ACTOR_FLAG_APPROXIMATE) != 0;
            int fill = self
                    ? McUiPalette.PANEL_BEVEL_LIGHT
                    : (party ? MapDyeColor.STEEL_BLUE.argb() : MapDyeColor.WARM_AMBER.argb());
            if (approximate && !party && !self) {
                g.outline(sx - 4, sy - 4, 9, 9, McUiPalette.TEXT_SECONDARY);
                g.fill(sx - 1, sy - 1, sx + 2, sy + 2, McUiPalette.TEXT_SECONDARY);
                if (partyHovered) {
                    drawGoldHoverFrame(g, sx, sy, 4);
                }
                continue;
            }
            drawSquareMarker(g, sx, sy, 9, fill, McUiPalette.PANEL_OUTLINE);
            if (partyHovered) {
                drawGoldHoverFrame(g, sx, sy, 4);
            }
            g.fill(sx - 1, sy - 1, sx + 2, sy + 2, self ? McUiPalette.PANEL_OUTLINE : McUiPalette.PANEL_BEVEL_LIGHT);
            if (self) {
                double yawRad = Math.toRadians(actor.yaw());
                double vx = -Math.sin(yawRad);
                double vz = Math.cos(yawRad);
                for (int i = 1; i <= 4; i++) {
                    int tx = sx + (int) Math.round(vx * (4 + i * 2));
                    int ty = sy + (int) Math.round(vz * (4 + i * 2));
                    g.fill(tx - 1, ty - 1, tx + 1, ty + 1, McUiPalette.PANEL_OUTLINE);
                }
            }
        }
    }

    private void drawCanvasVignette(GuiGraphicsExtractor g, Layout l) {
        int vignette = (0x28 << 24) | (McUiPalette.PANEL_OUTLINE & 0x00FFFFFF);
        g.fill(l.mapX(), l.mapY(), l.mapX() + l.mapW(), l.mapY() + 2, vignette);
        g.fill(l.mapX(), l.mapY() + l.mapH() - 2, l.mapX() + l.mapW(), l.mapY() + l.mapH(), vignette);
        g.fill(l.mapX(), l.mapY(), l.mapX() + 2, l.mapY() + l.mapH(), vignette);
        g.fill(l.mapX() + l.mapW() - 2, l.mapY(), l.mapX() + l.mapW(), l.mapY() + l.mapH(), vignette);
    }

    /**
     * Simple near-position de-collision for map markers: markers within 6px of an already placed
     * marker shift right in 4px steps (at most 6 steps). The bounded variant falls back to
     * left/up/down steps near the canvas edges so clamping cannot re-collide markers.
     */
    static List<int[]> computeMarkerOffsets(List<int[]> basePositions) {
        return computeMarkerOffsets(
                basePositions, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    static List<int[]> computeMarkerOffsets(
            List<int[]> basePositions, int minX, int maxX, int minY, int maxY) {
        List<int[]> placed = new ArrayList<>(basePositions.size());
        List<int[]> result = new ArrayList<>(basePositions.size());
        for (int[] base : basePositions) {
            int bx = Math.max(minX, Math.min(maxX, base[0]));
            int by = Math.max(minY, Math.min(maxY, base[1]));
            int[] chosen = null;
            // Right, then left (edge fallback), then up/down, each in 4px steps.
            for (int steps = 0; steps <= 6 && chosen == null; steps++) {
                int x = bx + steps * 4;
                if (x >= minX && x <= maxX && !collidesWithPlaced(x, by, placed)) {
                    chosen = new int[] {x, by};
                }
            }
            for (int steps = 1; steps <= 6 && chosen == null; steps++) {
                int x = bx - steps * 4;
                if (x >= minX && x <= maxX && !collidesWithPlaced(x, by, placed)) {
                    chosen = new int[] {x, by};
                }
            }
            for (int steps = 1; steps <= 6 && chosen == null; steps++) {
                int y = by - steps * 4;
                if (y >= minY && y <= maxY && !collidesWithPlaced(bx, y, placed)) {
                    chosen = new int[] {bx, y};
                }
            }
            for (int steps = 1; steps <= 6 && chosen == null; steps++) {
                int y = by + steps * 4;
                if (y >= minY && y <= maxY && !collidesWithPlaced(bx, y, placed)) {
                    chosen = new int[] {bx, y};
                }
            }
            if (chosen == null) {
                chosen = new int[] {bx, by};
            }
            placed.add(chosen);
            result.add(chosen);
        }
        return result;
    }

    private static boolean collidesWithPlaced(int x, int y, List<int[]> placed) {
        for (int[] p : placed) {
            int dx = x - p[0];
            int dy = y - p[1];
            if (dx * dx + dy * dy <= 36) {
                return true;
            }
        }
        return false;
    }

    private Map<String, int[]> shiftedMarkerPositions(Layout l) {
        List<String> keys = new ArrayList<>();
        List<int[]> base = new ArrayList<>();
        for (MapStateCodec.EventEntry event : MapClientState.get().events()) {
            if (!matchesEventFilter(event, eventFilter) || !sameWorld(event.worldName())) {
                continue;
            }
            int sx = worldToScreenX(l, event.x());
            int sy = worldToScreenY(l, event.z());
            if (insideMap(l, sx, sy)) {
                keys.add("event:" + event.eventId());
                base.add(new int[] {sx, sy});
            }
        }
        for (MapStateCodec.DeathEntry death : MapClientState.get().deaths()) {
            if (!sameWorld(death.worldName())) {
                continue;
            }
            int sx = worldToScreenX(l, death.x());
            int sy = worldToScreenY(l, death.z());
            if (insideMap(l, sx, sy)) {
                keys.add("death:" + death.deathId());
                base.add(new int[] {sx, sy});
            }
        }
        for (MapStateCodec.PinEntry pin : MapClientState.get().pins()) {
            if (!sameWorld(pin.worldName())) {
                continue;
            }
            int sx = worldToScreenX(l, pin.x());
            int sy = worldToScreenY(l, pin.z());
            if (insideMap(l, sx, sy)) {
                keys.add("pin:" + pin.pinId());
                base.add(new int[] {sx, sy});
            }
        }
        for (MapStateCodec.ActorEntry actor : MapClientState.get().actors()) {
            int sx = worldToScreenX(l, actor.x());
            int sy = worldToScreenY(l, actor.z());
            if (insideMap(l, sx, sy)) {
                keys.add("actor:" + actor.uuid());
                base.add(new int[] {sx, sy});
            }
        }
        List<int[]> shifted =
                computeMarkerOffsets(
                        base, l.mapX() + 4, l.mapX() + l.mapW() - 5, l.mapY() + 4, l.mapY() + l.mapH() - 5);
        Map<String, int[]> out = new HashMap<>();
        for (int i = 0; i < keys.size(); i++) {
            out.put(keys.get(i), shifted.get(i));
        }
        return out;
    }

    private static int[] markerPos(Map<String, int[]> shifted, String key, int baseX, int baseY) {
        int[] pos = shifted == null ? null : shifted.get(key);
        return pos != null ? pos : new int[] {baseX, baseY};
    }

    private int hoveredRowIndexFor(SideTab tab, Layout l, int mouseX, int mouseY) {
        if (activeTab != tab || mouseX < l.contentX() || mouseX >= l.contentX() + l.contentW()) {
            return -1;
        }
        final int listY;
        final int rowH;
        final int total;
        if (tab == SideTab.PARTY) {
            listY = partyMembersY(l);
            rowH = partyRowH();
            total = cachedMembers.size();
        } else {
            listY = listYForTab(l);
            rowH = ROW_H;
            total = listSizeForTab();
        }
        if (mouseY < listY) {
            return -1;
        }
        int rel = mouseY - listY;
        int per = rowH + ROW_GAP;
        int within = rel % per;
        if (within >= rowH) {
            return -1;
        }
        int idx = rel / per;
        int limit = Math.min(total, visibleRowCount(l, total));
        return idx < limit ? idx : -1;
    }

    private static void drawGoldHoverFrame(GuiGraphicsExtractor g, int cx, int cy, int half) {
        int offset = half + 3;
        g.outline(cx - offset, cy - offset, offset * 2, offset * 2, McUiPalette.CREATIVE_TAB_GOLD);
    }

    private void renderSideContent(GuiGraphicsExtractor g, Layout l, int mouseX, int mouseY) {
        switch (activeTab) {
            case PINS -> renderPins(g, l, mouseX, mouseY);
            case DEATHS -> renderDeaths(g, l, mouseX, mouseY);
            case PARTY -> renderParty(g, l, mouseX, mouseY);
            case EVENTS -> renderEvents(g, l, mouseX, mouseY);
        }
    }

    private void renderPins(GuiGraphicsExtractor g, Layout l, int mouseX, int mouseY) {
        int listY = pinsListY(l);
        int visible = visibleRowCount(l, cachedPins.size());
        if (cachedPins.isEmpty()) {
            g.text(font, trimText("ピンがありません", l.contentW()), l.contentX(), listY + 2, McUiPalette.TEXT_MUTED, false);
            return;
        }
        int textW = Math.max(20, l.contentW() - 18 - (BTN_W * 2 + 4) - 4);
        int coordAvailW = Math.max(20, l.contentW() - 12);
        for (int i = 0; i < visible; i++) {
            MapStateCodec.PinEntry pin = cachedPins.get(i);
            int rowY = listY + i * (ROW_H + ROW_GAP);
            boolean hovered = mouseX >= l.contentX() && mouseX < l.contentX() + l.contentW()
                    && mouseY >= rowY && mouseY < rowY + ROW_H;
            int dye = MapDyeColor.fromIdOrDefault(pin.dyeColorId()).argb();
            McGuiChrome.drawStoneCard(g, l.contentX(), rowY, l.contentW(), ROW_H, hovered, false, dye);
            clipRow(g, l.contentX(), rowY, l.contentW(), ROW_H, () -> {
                drawSquareMarker(g, l.contentX() + 9, rowY + 7, 10, dye, McUiPalette.PANEL_OUTLINE);
                g.text(font, trimText(pin.name(), textW), l.contentX() + 18, rowY + 2, McUiPalette.TEXT_PRIMARY, false);
                g.text(font, formatCoordsForWidth(pin.x(), pin.y(), pin.z(), coordAvailW, s -> font.width(s)), l.contentX() + 6, rowY + 17, McUiPalette.TEXT_SECONDARY, false);
            });
        }
    }

    private void renderDeaths(GuiGraphicsExtractor g, Layout l, int mouseX, int mouseY) {
        int listY = deathsListY(l);
        int visible = visibleRowCount(l, cachedDeaths.size());
        if (cachedDeaths.isEmpty()) {
            g.text(font, trimText("死亡記録がありません", l.contentW()), l.contentX(), listY + 2, McUiPalette.TEXT_MUTED, false);
            return;
        }
        int textW = Math.max(20, l.contentW() - 18 - (BTN_W * 2 + 4) - 4);
        int coordAvailW = Math.max(20, l.contentW() - 12);
        for (int i = 0; i < visible; i++) {
            MapStateCodec.DeathEntry death = cachedDeaths.get(i);
            int rowY = listY + i * (ROW_H + ROW_GAP);
            boolean hovered = mouseX >= l.contentX() && mouseX < l.contentX() + l.contentW()
                    && mouseY >= rowY && mouseY < rowY + ROW_H;
            boolean empty = MapClientState.DEATH_STATE_EMPTY_DEATH.equals(death.state());
            int accent = empty
                    ? McUiPalette.ACCENT_NONE
                    : (MapClientState.isActiveItemDeath(death) ? McUiPalette.BAR_LOW : MapDyeColor.SLATE_STONE.argb());
            McGuiChrome.drawStoneCard(g, l.contentX(), rowY, l.contentW(), ROW_H, hovered, false, accent);
            clipRow(g, l.contentX(), rowY, l.contentW(), ROW_H, () -> {
                int iconSize = empty ? 7 : (MapClientState.isActiveItemDeath(death) ? 11 : 9);
                int iconFill = empty
                        ? McUiPalette.TEXT_MUTED
                        : (MapClientState.isActiveItemDeath(death) ? McUiPalette.BAR_LOW : MapDyeColor.SLATE_STONE.argb());
                drawSquareMarker(g, l.contentX() + 9, rowY + 7, iconSize, iconFill, McUiPalette.PANEL_OUTLINE);
                String title =
                        fitDeathTitle(
                                deathTitle(death), textW, font == null ? null : s -> font.width(s));
                int titleColor = empty ? McUiPalette.TEXT_MUTED : McUiPalette.TEXT_PRIMARY;
                int subColor = empty ? McUiPalette.TEXT_MUTED : McUiPalette.TEXT_SECONDARY;
                g.text(font, trimText(title, textW), l.contentX() + 18, rowY + 2, titleColor, false);
                g.text(font, formatCoordsForWidth(death.x(), death.y(), death.z(), coordAvailW, s -> font.width(s)), l.contentX() + 6, rowY + 17, subColor, false);
            });
        }
    }

    private void renderParty(GuiGraphicsExtractor g, Layout l, int mouseX, int mouseY) {
        int cx = l.contentX();
        int cw = l.contentW();
        UUID self = actorUuid();
        boolean inParty = cachedParty != null && !cachedMembers.isEmpty();
        boolean leader = inParty && self != null && cachedParty.leaderUuid().equals(self);
        String line1 = inParty
                ? "探索パーティ (" + cachedMembers.size() + "/8人)"
                : "パーティ未参加";
        g.text(font, trimText(line1, cw), cx, l.contentY() + 1, McUiPalette.TEXT_PRIMARY, false);
        String line2;
        if (inParty) {
            line2 = "リーダー: " + (cachedParty.leaderUuid().equals(self) ? "あなた" : displayName(cachedParty.leaderUuid()));
        } else {
            line2 = "招待承諾か /party invite で参加可";
        }
        g.text(font, trimText(line2, cw), cx, l.contentY() + 12, McUiPalette.TEXT_SECONDARY, false);
        if (!inParty) {
            g.text(font, trimText("レイド(4人)パーティとは別です", cw), cx, l.contentY() + 23, McUiPalette.TEXT_MUTED, false);
        }

        int membersY = partyMembersY(l);
        int visible =
                Math.min(8, Math.min(cachedMembers.size(), visibleRowCount(l, cachedMembers.size())));
        if (cachedMembers.isEmpty()) {
            g.text(font, trimText("メンバーはいません", cw), cx, membersY + 2, McUiPalette.TEXT_MUTED, false);
        }
        for (int i = 0; i < visible; i++) {
            UUID member = cachedMembers.get(i);
            int rowY = membersY + i * (partyRowH() + 2);
            boolean hovered = mouseX >= cx && mouseX < cx + cw && mouseY >= rowY && mouseY < rowY + partyRowH();
            boolean isLeader = cachedParty != null && cachedParty.leaderUuid().equals(member);
            int accent = isLeader ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE;
            McGuiChrome.drawStoneCard(g, cx, rowY, cw, partyRowH(), hovered, false, accent);
            int textW = Math.max(20, cw - (leader && !member.equals(self) ? BTN_W * 2 + 12 : 8));
            String name =
                    fitUnresolvedMemberName(
                            displayName(member), member, textW, font == null ? null : s -> font.width(s));
            if (member.equals(self)) {
                name = name + " (あなた)";
            }
            if (isLeader) {
                name = "[L] " + name;
            }
            final String displayName = name;
            clipRow(g, cx, rowY, cw, partyRowH(), () -> {
                int ty = rowY + Math.max(1, (partyRowH() - 8) / 2);
                int col = isLeader ? McUiPalette.INK_AMBER : McUiPalette.TEXT_PRIMARY;
                g.text(font, trimText(displayName, textW), cx + 6, ty, col, false);
            });
        }

        g.text(font, trimText("位置公開", cw), cx, partyActionsY(l) + 22, McUiPalette.TEXT_PRIMARY, false);
    }

    private void renderEvents(GuiGraphicsExtractor g, Layout l, int mouseX, int mouseY) {
        int listY = eventsListY(l);
        int visible = visibleRowCount(l, cachedEvents.size());
        if (cachedEvents.isEmpty()) {
            g.text(font, trimText("イベントがありません", l.contentW()), l.contentX(), listY + 2, McUiPalette.TEXT_MUTED, false);
            return;
        }
        int textW = Math.max(20, l.contentW() - BTN_W - 24);
        int coordAvailW = Math.max(20, l.contentW() - 12);
        for (int i = 0; i < visible; i++) {
            MapStateCodec.EventEntry event = cachedEvents.get(i);
            int rowY = listY + i * (ROW_H + ROW_GAP);
            boolean hovered = mouseX >= l.contentX() && mouseX < l.contentX() + l.contentW()
                    && mouseY >= rowY && mouseY < rowY + ROW_H;
            McGuiChrome.drawStoneCard(
                    g, l.contentX(), rowY, l.contentW(), ROW_H, hovered, false, categoryColor(event.category()));
            clipRow(g, l.contentX(), rowY, l.contentW(), ROW_H, () -> {
                drawDiamondMarker(g, l.contentX() + 9, rowY + 7, 5, categoryColor(event.category()));
                String sub = formatSubLineForWidth(categoryLabel(event.category()), event.x(), event.y(), event.z(), coordAvailW, s -> font.width(s));
                g.text(font, trimText(event.title(), textW), l.contentX() + 18, rowY + 2, McUiPalette.TEXT_PRIMARY, false);
                g.text(font, sub, l.contentX() + 6, rowY + 17, McUiPalette.TEXT_SECONDARY, false);
            });
        }
    }

    // ------------------------------------------------------------------ markers / coords

    private int worldToScreenX(Layout l, double wx) {
        return (int) Math.round(l.mapX() + l.mapW() / 2.0 + (wx - centerWorldX) / blocksPerPixel);
    }

    private int worldToScreenY(Layout l, double wz) {
        return (int) Math.round(l.mapY() + l.mapH() / 2.0 + (wz - centerWorldZ) / blocksPerPixel);
    }

    private double screenToWorldX(Layout l, double mx) {
        return centerWorldX + (mx - (l.mapX() + l.mapW() / 2.0)) * blocksPerPixel;
    }

    private double screenToWorldZ(Layout l, double my) {
        return centerWorldZ + (my - (l.mapY() + l.mapH() / 2.0)) * blocksPerPixel;
    }

    private static boolean insideMap(Layout l, int x, int y) {
        return x >= l.mapX() && x < l.mapX() + l.mapW() && y >= l.mapY() && y < l.mapY() + l.mapH();
    }

    private static void drawSquareMarker(GuiGraphicsExtractor g, int cx, int cy, int size, int fill, int outline) {
        int half = size / 2;
        int x = cx - half;
        int y = cy - half;
        g.fill(x, y, x + size, y + size, fill);
        g.outline(x, y, size, size, outline);
    }

    private static void drawDiamondMarker(GuiGraphicsExtractor g, int cx, int cy, int radius, int fill) {
        for (int dy = -radius; dy <= radius; dy++) {
            int span = radius - Math.abs(dy);
            g.fill(cx - span, cy + dy, cx + span + 1, cy + dy + 1, fill);
        }
        g.fill(cx - 1, cy - 1, cx + 2, cy + 2, McUiPalette.PANEL_BEVEL_LIGHT);
    }

    static String formatCoords(double x, double y, double z) {
        return ((int) Math.round(x)) + ", " + ((int) Math.round(y)) + ", " + ((int) Math.round(z));
    }

    static String compactCoords(double x, double y, double z) {
        return ((int) Math.round(x)) + "," + ((int) Math.round(y)) + "," + ((int) Math.round(z));
    }

    /**
     * Full spaced coordinates when they fit {@code availPx} (measured via {@code widthMeasurer});
     * otherwise the spaceless compact form. Never ellipsizes, even for extreme values.
     */
    static String formatCoordsForWidth(
            double x, double y, double z, int availPx, ToIntFunction<String> widthMeasurer) {
        String spaced = formatCoords(x, y, z);
        if (widthMeasurer != null && widthMeasurer.applyAsInt(spaced) <= availPx) {
            return spaced;
        }
        return compactCoords(x, y, z);
    }

    static String formatSubLineForWidth(
            String prefix, double x, double y, double z, int availPx,
            ToIntFunction<String> widthMeasurer) {
        String safePrefix = prefix == null ? "" : prefix;
        String spaced = safePrefix + " " + formatCoords(x, y, z);
        if (widthMeasurer != null && widthMeasurer.applyAsInt(spaced) <= availPx) {
            return spaced;
        }
        return safePrefix + " " + compactCoords(x, y, z);
    }

    private static String deathTitle(MapStateCodec.DeathEntry death) {
        if (death == null) {
            return "";
        }
        return switch (death.state() == null ? "" : death.state()) {
            case MapClientState.DEATH_STATE_EMPTY_DEATH -> "丸腰死亡";
            case MapClientState.DEATH_STATE_DROPPED_ON_GROUND -> "ドロップ" + stacksSuffix(death);
            case MapClientState.DEATH_STATE_ESCROW_HELD -> "保管中" + stacksSuffix(death);
            case MapClientState.DEATH_STATE_RECOVERED -> "回収済み";
            case MapClientState.DEATH_STATE_LOST -> "ロスト";
            default -> death.state();
        };
    }

    /**
     * Drops the space in {@code ドロップ 残5} / {@code 保管中 残8} state titles when they do not
     * fit {@code availPx} (yielding {@code ドロップ5} / {@code 保管中8}); never ellipsizes.
     */
    static String fitDeathTitle(String title, int availPx, ToIntFunction<String> widthMeasurer) {
        if (title == null
                || widthMeasurer == null
                || widthMeasurer.applyAsInt(title) <= availPx) {
            return title;
        }
        if (title.startsWith("ドロップ 残")) {
            return "ドロップ" + title.substring("ドロップ 残".length());
        }
        if (title.startsWith("保管中 残")) {
            return "保管中" + title.substring("保管中 残".length());
        }
        return title;
    }

    private static String stacksSuffix(MapStateCodec.DeathEntry death) {
        int n = death.remainingStacks();
        return n > 0 ? " 残" + n : "";
    }

    // ------------------------------------------------------------------ events filter

    private List<MapStateCodec.EventEntry> filteredEvents(List<MapStateCodec.EventEntry> events) {
        List<MapStateCodec.EventEntry> out = new ArrayList<>();
        for (MapStateCodec.EventEntry event : events) {
            if (matchesEventFilter(event, eventFilter)) {
                out.add(event);
            }
        }
        return List.copyOf(out);
    }

    private static boolean matchesEventFilter(MapStateCodec.EventEntry event, int filter) {
        if (event == null || filter <= 0) {
            return event != null;
        }
        String cat = event.category() == null ? "" : event.category().toUpperCase(Locale.ROOT);
        String title = event.title() == null ? "" : event.title();
        boolean boss = cat.contains("BOSS");
        boolean raid = cat.contains("RAID");
        boolean economy = cat.contains("ECONOM") || cat.contains("TRADE") || cat.contains("MARKET")
                || title.contains("商人") || title.contains("経済");
        return switch (filter) {
            case 1 -> boss;
            case 2 -> raid;
            case 3 -> economy;
            default -> !boss && !raid && !economy;
        };
    }

    private static int categoryColor(String category) {
        String cat = category == null ? "" : category.toUpperCase(Locale.ROOT);
        if (cat.contains("BOSS")) {
            return MapDyeColor.CRIMSON_RED.argb();
        }
        if (cat.contains("RAID")) {
            return MapDyeColor.ALCHEMY_PURPLE.argb();
        }
        if (cat.contains("FISH")) {
            return MapDyeColor.STEEL_BLUE.argb();
        }
        if (cat.contains("MOB") || cat.contains("KOMA")) {
            return MapDyeColor.MOSS_GREEN.argb();
        }
        if (cat.contains("ECONOM") || cat.contains("TRADE")) {
            return MapDyeColor.WARM_AMBER.argb();
        }
        if (cat.contains("LANDMARK") || cat.contains("ADMIN")) {
            return MapDyeColor.GOLD_OCHRE.argb();
        }
        return MapDyeColor.SLATE_STONE.argb();
    }

    private static String categoryLabel(String category) {
        String cat = category == null ? "" : category.toUpperCase(Locale.ROOT);
        if (cat.contains("BOSS")) {
            return "ボス";
        }
        if (cat.contains("RAID")) {
            return "レイド";
        }
        if (cat.contains("FISH")) {
            return "釣り";
        }
        if (cat.contains("ECONOM") || cat.contains("TRADE")) {
            return "経済";
        }
        if (cat.contains("LANDMARK") || cat.contains("ADMIN")) {
            return "運営";
        }
        if (cat.contains("MOB") || cat.contains("KOMA")) {
            return "イベント";
        }
        return category == null ? "" : category;
    }

    // ------------------------------------------------------------------ input

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        Layout l = layout();
        double mx = event.x();
        double my = event.y();
        if (!insideMap(l, (int) mx, (int) my)) {
            return false;
        }
        clearDangerArm();
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            placePartyPinAt(l, mx, my);
            return true;
        }
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (tryNavigateFromMapClick(l, mx, my)) {
                return true;
            }
            draggingMap = true;
            lastMouseX = mx;
            lastMouseY = my;
            return true;
        }
        return false;
    }

    private boolean tryNavigateFromMapClick(Layout l, double mx, double my) {
        String world = currentServerWorldName(client());
        Map<String, int[]> shiftedMarkers = shiftedMarkerPositions(l);
        for (MapStateCodec.EventEntry e : MapClientState.get().events()) {
            if (matchesEventFilter(e, eventFilter) && sameWorld(e.worldName())
                    && nearShifted(shiftedMarkers, "event:" + e.eventId(), l, mx, my, e.x(), e.z(), 9)) {
                startNavigation(e.worldName(), e.x(), e.y(), e.z(), e.title(), Optional.empty());
                return true;
            }
        }
        for (MapStateCodec.DeathEntry d : MapClientState.get().deaths()) {
            int radius = MapClientState.DEATH_STATE_EMPTY_DEATH.equals(d.state()) ? 7 : 9;
            if (sameWorld(d.worldName())
                    && nearShifted(shiftedMarkers, "death:" + d.deathId(), l, mx, my, d.x(), d.z(), radius)) {
                startNavigation(d.worldName(), d.x(), d.y(), d.z(), "死亡地点", Optional.empty());
                return true;
            }
        }
        for (MapStateCodec.PinEntry p : MapClientState.get().pins()) {
            if (sameWorld(p.worldName())
                    && nearShifted(shiftedMarkers, "pin:" + p.pinId(), l, mx, my, p.x(), p.z(), 9)) {
                startNavigation(p.worldName(), p.x(), p.y(), p.z(), p.name(), Optional.empty());
                return true;
            }
        }
        for (MapStateCodec.ActorEntry a : MapClientState.get().actors()) {
            if ((a.flags() & MapStateCodec.ACTOR_FLAG_SELF) != 0) {
                continue;
            }
            if (nearShifted(shiftedMarkers, "actor:" + a.uuid(), l, mx, my, a.x(), a.z(), 9)) {
                startNavigation(world, a.x(), a.y(), a.z(), displayName(a.uuid()), Optional.of(a.uuid()));
                return true;
            }
        }
        return false;
    }

    private boolean nearShifted(
            Map<String, int[]> shiftedMarkers, String key, Layout l, double mx, double my,
            double wx, double wz, int radiusPx) {
        int sx = worldToScreenX(l, wx);
        int sy = worldToScreenY(l, wz);
        int[] pos = markerPos(shiftedMarkers, key, sx, sy);
        double dx = mx - pos[0];
        double dy = my - pos[1];
        return dx * dx + dy * dy <= (double) radiusPx * radiusPx;
    }

    private void placePartyPinAt(Layout l, double mx, double my) {
        clearDangerArm();
        UUID self = actorUuid();
        Minecraft mc = client();
        if (self == null || mc == null || mc.player == null) {
            return;
        }
        double wx = screenToWorldX(l, mx);
        double wz = screenToWorldZ(l, my);
        String world = currentServerWorldName(mc);
        runNetwork(() -> MapNetworking.sendCreatePartyPin(
                self, world, wx, mc.player.getY(), wz, "一時ピン", DEFAULT_DYE_ID));
        playClickSound(1.25f);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingMap && event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            clearDangerArm();
            double dx = event.x() - lastMouseX;
            double dy = event.y() - lastMouseY;
            centerWorldX -= dx * blocksPerPixel;
            centerWorldZ -= dy * blocksPerPixel;
            followPlayer = false;
            centerInitialized = true;
            lastMouseX = event.x();
            lastMouseY = event.y();
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingMap) {
            draggingMap = false;
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        Layout l = layout();
        if (insideMap(l, (int) mouseX, (int) mouseY) && scrollY != 0.0) {
            clearDangerArm();
            double anchorX = screenToWorldX(l, mouseX);
            double anchorZ = screenToWorldZ(l, mouseY);
            double ox = mouseX - (l.mapX() + l.mapW() / 2.0);
            double oy = mouseY - (l.mapY() + l.mapH() / 2.0);
            blocksPerPixel = clampBpp(blocksPerPixel * (scrollY > 0 ? 0.85 : 1.18));
            centerWorldX = anchorX - ox * blocksPerPixel;
            centerWorldZ = anchorZ - oy * blocksPerPixel;
            followPlayer = false;
            centerInitialized = true;
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    // ------------------------------------------------------------------ navigation / helpers

    private void goBack() {
        Minecraft mc = client();
        if (mc == null || mc.gui == null) {
            return;
        }
        playClickSound(1.1f);
        if (returnScreen != null) {
            mc.gui.setScreen(returnScreen);
            return;
        }
        HubClientMod.requestConfirmedMenuReturn(mc, this, "fugu_map", () -> true, () -> {});
    }

    @Override
    public void onClose() {
        Minecraft mc = client();
        if (mc != null && mc.gui != null) {
            mc.gui.setScreen(returnScreen);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private Minecraft client() {
        return minecraft != null ? minecraft : Minecraft.getInstance();
    }

    private UUID actorUuid() {
        Minecraft mc = client();
        return mc != null && mc.player != null ? mc.player.getUUID() : null;
    }

    private void centerOnPlayerIfNeeded() {
        centerOnPlayerIfNeeded(false);
    }

    private void centerOnPlayerIfNeeded(boolean force) {
        Minecraft mc = client();
        if (mc != null && mc.player != null && (force || !centerInitialized)) {
            centerWorldX = mc.player.getX();
            centerWorldZ = mc.player.getZ();
            centerInitialized = true;
        }
    }

    /** Client dimension mapped to the server (Bukkit) world name expected by Fugu Map. */
    private static String currentServerWorldName(Minecraft mc) {
        try {
            String world = MapNetworking.serverWorldName(mc);
            return world != null && !world.isBlank() ? world : "world";
        } catch (Throwable t) {
            return "world";
        }
    }

    private boolean sameWorld(String entryWorld) {
        if (entryWorld == null || entryWorld.isBlank()) {
            return true;
        }
        Minecraft mc = client();
        if (mc != null && mc.level != null) {
            return MapNetworking.matchesCurrentWorld(mc, entryWorld);
        }
        return entryWorld.equals(currentServerWorldName(mc));
    }

    private String displayName(UUID uuid) {
        if (uuid == null) {
            return "?";
        }
        Minecraft mc = client();
        if (mc != null && mc.player != null && uuid.equals(mc.player.getUUID())) {
            String self = mc.player.getScoreboardName();
            return self != null && !self.isBlank() ? self : mc.player.getName().getString();
        }
        try {
            ClientPacketListener conn = mc != null ? mc.getConnection() : null;
            PlayerInfo info = conn != null ? conn.getPlayerInfo(uuid) : null;
            if (info != null && info.getProfile() != null) {
                String name = info.getProfile().name();
                if (name != null && !name.isBlank()) {
                    return name;
                }
            }
        } catch (Throwable ignored) {
            // Fall through to the short UUID label below.
        }
        return unresolvedMemberLabel(uuid);
    }

    static String unresolvedMemberLabel(UUID uuid) {
        if (uuid == null) {
            return "メンバー #????";
        }
        String raw = uuid.toString();
        String tail = raw.length() >= 4 ? raw.substring(raw.length() - 4) : raw;
        return "メンバー #" + tail.toUpperCase(Locale.ROOT);
    }

    /**
     * Keeps the full {@code メンバー #XXXX} label when it fits {@code availPx}; otherwise falls
     * back to {@code #XXXX}. Resolved names are returned unchanged and no ellipsis is ever added.
     */
    static String fitUnresolvedMemberName(
            String displayName, UUID uuid, int availPx, ToIntFunction<String> widthMeasurer) {
        if (displayName == null || !displayName.startsWith("メンバー #")) {
            return displayName;
        }
        if (widthMeasurer == null || widthMeasurer.applyAsInt(displayName) <= availPx) {
            return displayName;
        }
        String raw = uuid == null ? "" : uuid.toString();
        String tail =
                raw.length() >= 4
                        ? raw.substring(raw.length() - 4).toUpperCase(Locale.ROOT)
                        : raw.toUpperCase(Locale.ROOT);
        return "#" + tail;
    }

    private void playClickSound(float pitch) {
        Minecraft mc = client();
        if (mc != null && mc.getSoundManager() != null) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, pitch));
        }
    }

    private void clipRow(GuiGraphicsExtractor g, int x, int y, int w, int h, Runnable draw) {
        if (w <= 2 || h <= 2) {
            return;
        }
        g.enableScissor(x + 1, y + 1, x + w - 1, y + h - 1);
        try {
            draw.run();
        } finally {
            g.disableScissor();
        }
    }

    private String trimText(String text, int maxPx) {
        if (text == null || text.isEmpty() || maxPx <= 4) {
            return "";
        }
        if (font == null || font.width(text) <= maxPx) {
            return text;
        }
        String ell = "…";
        int limit = maxPx - font.width(ell);
        if (limit <= 0) {
            return ell;
        }
        return font.plainSubstrByWidth(text, limit, false) + ell;
    }

    private static void drawCenteredButtonText(
            GuiGraphicsExtractor g, int x, int y, int w, int h, String label, int color) {
        var font = Minecraft.getInstance() == null ? null : Minecraft.getInstance().font;
        if (font == null) {
            return;
        }
        String text = label == null ? "" : label;
        int maxW = Math.max(8, w - 8);
        if (font.width(text) > maxW) {
            String ell = "…";
            int limit = Math.max(0, maxW - font.width(ell));
            text = font.plainSubstrByWidth(text, limit, false) + ell;
        }
        int tx = x + Math.max(2, (w - font.width(text)) / 2);
        int ty = y + Math.max(1, (h - 8) / 2);
        g.text(font, text, tx, ty, color, false);
    }

    private static void drawInactiveLightButton(
            GuiGraphicsExtractor g, int x, int y, int w, int h, String label) {
        g.fill(x, y, x + w, y + h, McUiPalette.DISABLED_BTN_BG);
        g.outline(x, y, w, h, McUiPalette.DISABLED_BTN_OUTLINE);
        if (w >= 4 && h >= 4) {
            g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.DISABLED_BTN_LIGHT);
            g.fill(x + 1, y + 2, x + 2, y + h - 2, McUiPalette.DISABLED_BTN_LIGHT);
            g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.DISABLED_BTN_DARK);
            g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, McUiPalette.DISABLED_BTN_DARK);
        }
        drawCenteredButtonText(g, x, y, w, h, label, McUiPalette.DISABLED_BTN_TEXT);
    }

    /** Visibility-mode button: selected state is an in-frame highlight instead of an underline. */
    private static final class VisibilityButton extends Button {
        private final BooleanSupplier selectedSupplier;

        VisibilityButton(
                int x, int y, int width, int height, Component message, OnPress onPress,
                BooleanSupplier selectedSupplier) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
            this.selectedSupplier = selectedSupplier;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            if (this.active && selectedSupplier.getAsBoolean()) {
                int x = getX();
                int y = getY();
                int w = getWidth();
                int h = getHeight();
                if (w >= 6 && h >= 6) {
                    g.fill(x + 1, y + 1, x + w - 1, y + h - 1, McUiPalette.SLOT_TILE_HOVER);
                    g.outline(x, y, w, h, McUiPalette.PANEL_OUTLINE);
                    g.outline(x + 1, y + 1, w - 2, h - 2, McUiPalette.CREATIVE_TAB_GOLD);
                    drawCenteredButtonText(g, x, y, w, h, getMessage().getString(), McUiPalette.INK_AMBER);
                    return;
                }
            }
            drawDefaultLightContents(g);
        }

        private void drawDefaultLightContents(GuiGraphicsExtractor g) {
            if (this.active) {
                this.extractDefaultSprite(g);
                this.extractDefaultLabel(
                        g.textRendererForWidget(this, GuiGraphicsExtractor.HoveredTextEffects.NONE));
                return;
            }
            drawInactiveLightButton(g, getX(), getY(), getWidth(), getHeight(), getMessage().getString());
        }
    }

    /** Destructive-action button: subtle danger inner frame, stronger armed confirmation surface. */
    private static final class DangerButton extends Button {
        private final BooleanSupplier armedSupplier;
        private final BooleanSupplier dangerEnabledSupplier;

        DangerButton(
                int x, int y, int width, int height, Component message, OnPress onPress,
                BooleanSupplier armedSupplier, BooleanSupplier dangerEnabledSupplier) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
            this.armedSupplier = armedSupplier;
            this.dangerEnabledSupplier = dangerEnabledSupplier;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            drawDefaultLightContents(g);
            if (!this.active || !dangerEnabledSupplier.getAsBoolean()) {
                return;
            }
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            if (w < 6 || h < 6) {
                return;
            }
            if (armedSupplier.getAsBoolean()) {
                g.fill(x + 2, y + 2, x + w - 2, y + h - 2, McUiPalette.CARD_BG_HOVER);
                g.outline(x + 1, y + 1, w - 2, h - 2, McUiPalette.BAR_LOW);
                drawCenteredButtonText(g, x, y, w, h, getMessage().getString(), McUiPalette.TEXT_DANGER);
            } else {
                g.outline(x + 1, y + 1, w - 2, h - 2, McUiPalette.TEXT_DANGER);
            }
        }

        private void drawDefaultLightContents(GuiGraphicsExtractor g) {
            if (this.active) {
                this.extractDefaultSprite(g);
                this.extractDefaultLabel(
                        g.textRendererForWidget(this, GuiGraphicsExtractor.HoveredTextEffects.NONE));
                return;
            }
            drawInactiveLightButton(g, getX(), getY(), getWidth(), getHeight(), getMessage().getString());
        }
    }
}
