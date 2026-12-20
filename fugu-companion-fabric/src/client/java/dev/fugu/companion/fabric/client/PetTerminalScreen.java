package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.pet.PetBuildClientCatalog;
import dev.fugu.companion.client.pet.PetBuildClientCatalog.AccessoryDef;
import dev.fugu.companion.client.pet.PetBuildClientCatalog.NodeDef;
import dev.fugu.companion.client.pet.PetBuildClientCatalog.PathDef;
import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.pet.PetLayoutMath;
import dev.fugu.companion.client.pet.PetLayoutMath.Layout;
import dev.fugu.companion.client.pet.PetLayoutMath.Rect;
import dev.fugu.companion.client.pet.PetSnapshot;
import dev.fugu.companion.client.pet.PetSnapshot.GearSlotEntry;
import dev.fugu.companion.client.pet.PetSnapshot.PetEntry;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plan C Minecraft-native 2-container stone terminal for {@code FuguPlayerUx} ({@code 442x256}),
 * presenting the pet roster on the left and 4 top-attached tabs (概要 / 装備 / スキル / 魂) on the
 * right.
 */
public final class PetTerminalScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int LEFT_VISIBLE_SLOTS = 7;
    private static final int SOUL_VISIBLE_SLOTS = 3;
    private static final long RELEASE_CONFIRM_WINDOW_MS = 5_000L;
    private static final ItemStack ECHO_SHARD_STACK = new ItemStack(Items.ECHO_SHARD);
    private static final String[] GEAR_SLOTS = {
        PetSnapshot.SLOT_HEAD,
        PetSnapshot.SLOT_CHEST,
        PetSnapshot.SLOT_LEGS,
        PetSnapshot.SLOT_WEAPON
    };
    private static final String[] GEAR_SLOT_LABELS = {"頭", "胴", "脚", "武器"};
    private static final String[] BEHAVIOR_IDS = {
        PetSnapshot.BEHAVIOR_AGGRESSIVE,
        PetSnapshot.BEHAVIOR_DEFENSIVE,
        PetSnapshot.BEHAVIOR_PASSIVE,
        PetSnapshot.BEHAVIOR_STAY
    };
    private static final String[] BEHAVIOR_LABELS = {"積極", "防衛", "非戦闘", "待機"};

    private final Screen parent;
    private PetSnapshot snapshot;
    private Layout layout;
    private int petListScroll;
    private int soulListScroll;
    private String localFeedback = "";
    public static final String SKILL_SUB_PASSIVE = "PASSIVE";
    public static final String SKILL_SUB_BUILD = "BUILD";
    public static final String SKILL_SUB_AWAKEN = "AWAKEN";
    public static final String SKILL_SUB_ACCESSORY = "ACCESSORY";
    private static final String[] SKILL_SUB_IDS = {
        SKILL_SUB_PASSIVE, SKILL_SUB_BUILD, SKILL_SUB_AWAKEN, SKILL_SUB_ACCESSORY
    };
    private static final String[] SKILL_SUB_LABELS = {"種族", "ビルド", "覚醒★", "アクセ"};

    private String skillSubTab = SKILL_SUB_PASSIVE;
    private String releaseConfirmPetId = "";
    private long releaseConfirmExpiresAtMs;
    private String pathConfirmId = "";
    private String pathConfirmPetId = "";
    private long pathConfirmExpiresAtMs;
    private boolean closeNotified;
    private boolean transitioningOut;
    private boolean renderWarned;
    private Integer testHoveredGearIdx;

    private final List<PetRowHitbox> petRowHitboxes = new ArrayList<>();
    private final List<PetRowHitbox> soulRowHitboxes = new ArrayList<>();
    private final List<ClickHitbox> customClickHitboxes = new ArrayList<>();
    private final List<TooltipBox> hoverTooltips = new ArrayList<>();
    private final List<PetStoneButton> dynamicActionButtons = new ArrayList<>();

    // Persistent left footer & tab widgets
    private PetStoneButton hudToggleBtn;
    private McCreativeTabButton[] tabButtons = new McCreativeTabButton[PetLayoutMath.TAB_COUNT];
    private PetStoneButton[] behaviorButtons = new PetStoneButton[PetLayoutMath.BEHAVIOR_COUNT];

    // Tab 1 OVERVIEW action buttons (up to 7 slots dynamically positioned)
    private PetStoneButton ovCallBtn;
    private PetStoneButton ovSitBtn;
    private PetStoneButton ovCarryBtn;
    private PetStoneButton ovBackpackBtn;
    private PetStoneButton ovDismountBtn;
    private PetStoneButton ovTreatBtn;
    private PetStoneButton ovGearBtn;
    private PetStoneButton ovClassicBtn;
    // OVERVIEW inline petting / archive strip buttons
    private PetStoneButton ovPetBtn;
    private PetStoneButton ovArchiveBtn;
    private PetStoneButton ovArchivedListBtn;

    // Tab 2 GEAR action buttons
    private PetStoneButton gearOpenBtn;
    private PetStoneButton gearClassicBtn;

    // Tab 3 SKILL sub-tab & action buttons
    private final PetStoneButton[] skillSubButtons = new PetStoneButton[4];
    private PetStoneButton skillTreatBtn;
    private PetStoneButton skillAwakenBtn;
    private PetStoneButton skillPetBtn;
    private PetStoneButton skillClassicBtn;

    // Tab 4 SOUL action buttons
    private PetStoneButton soulReviveBtn;
    private PetStoneButton soulReclaimBtn;
    private PetStoneButton soulReleaseBtn;

    private record PetRowHitbox(Rect rect, PetEntry pet) {}

    private record ClickHitbox(Rect rect, Runnable onClick) {}

    private record TooltipBox(Rect rect, List<Component> lines) {}

    public void selectSkillSubTab(String subTab) {
        if (subTab == null || subTab.isBlank()) {
            return;
        }
        this.skillSubTab = subTab;
        clearPathConfirm();
        this.localFeedback = "";
        syncWidgets();
    }

    public PetTerminalScreen(Screen parent) {
        super(Component.literal("ペット管理"));
        this.parent = parent;
        this.snapshot = PetClientState.get().snapshot();
    }

    public void onSnapshotUpdated(PetSnapshot updated) {
        if (updated == null) {
            return;
        }
        String prevTab = snapshot == null ? "" : snapshot.tab();
        String prevSelected = snapshot == null ? "" : snapshot.selectedPetId();
        this.snapshot = updated;
        if (updated.open()) {
            this.transitioningOut = false;
        }
        if (!updated.tab().equals(prevTab) || !updated.selectedPetId().equals(prevSelected)) {
            clearReleaseConfirm();
            clearPathConfirm();
        }
        if (!updated.notice().isBlank()) {
            this.localFeedback = "";
        }
        syncWidgets();
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null || !PetClientState.get().hasSnapshot()) {
            snapshot = PetClientState.get().snapshot();
        }
        layout = PetLayoutMath.compute(width, height);
        transitioningOut = false;
        dynamicActionButtons.clear();

        BackToMenuButtonMath.Rect backToMenuRect =
                BackToMenuButtonMath.aboveContainer(
                        width, height, layout.leftPane().x(), layout.leftPane().y(), layout.leftPane().width(), 18);
        if (!backToMenuRect.isEmpty()) {
            addRenderableWidget(
                    HubBackButtons.create(
                            this,
                            backToMenuRect,
                            "pet",
                            () -> {
                                transitioningOut = true;
                                notifyServerCloseOnce();
                            }));
        }

        // Left footer HUD toggle
        Rect hudRect = layout.hudToggleButton();
        hudToggleBtn =
                addRenderableWidget(
                        new PetStoneButton(
                                hudRect.x(),
                                hudRect.y(),
                                hudRect.width(),
                                hudRect.height(),
                                Component.literal("HUD: ON"),
                                b -> onToggleHud(),
                                () -> List.of(
                                        Component.literal("同行ペットミニHUD表示を切替")
                                                .withStyle(ChatFormatting.GOLD),
                                        Component.literal(
                                                        isEffectiveHudOn()
                                                                ? "現在: ON（画面左上に最大3匹を表示）"
                                                                : "現在: OFF（非表示）")
                                                .withStyle(ChatFormatting.GRAY))));

        // 4 Top-attached Creative Tabs
        for (int i = 0; i < PetLayoutMath.TAB_COUNT; i++) {
            Rect tr = layout.tabRect(i);
            final String tabId = PetLayoutMath.tabId(i);
            tabButtons[i] =
                    addRenderableWidget(
                            new McCreativeTabButton(
                                    tr.x(),
                                    tr.y(),
                                    tr.width(),
                                    tr.height(),
                                    Component.literal(PetLayoutMath.tabLabel(i)),
                                    b -> switchTab(tabId),
                                    () -> tabId.equals(snapshot.tab())));
        }

        // 4 Behavior selector buttons (OVERVIEW tab)
        for (int i = 0; i < PetLayoutMath.BEHAVIOR_COUNT; i++) {
            Rect br = layout.behaviorButtonRect(i);
            final String behId = BEHAVIOR_IDS[i];
            final String behLabel = BEHAVIOR_LABELS[i];
            behaviorButtons[i] =
                    addRenderableWidget(
                            new PetStoneButton(
                                    br.x(),
                                    br.y(),
                                    br.width(),
                                    br.height(),
                                    Component.literal(behLabel),
                                    b -> onSetBehavior(behId),
                                    () -> behaviorTooltip(behId, behLabel)));
        }

        // OVERVIEW action bar widgets
        ovCallBtn = addActionButton("呼び寄せ", b -> onCallPet(), this::callTooltip);
        ovSitBtn = addActionButton("おすわり", b -> onToggleSit(), this::sitTooltip);
        ovCarryBtn = addActionButton("抱っこ", b -> onCarryPet(), this::carryTooltip);
        ovBackpackBtn = addActionButton("リュック", b -> onBackpackPet(), this::backpackTooltip);
        ovDismountBtn = addActionButton("下ろす", b -> onDismountPet(), this::dismountTooltip);
        ovTreatBtn = addActionButton("おやつ", b -> onFeedTreat(), this::treatTooltip);
        ovGearBtn = addActionButton("装備", b -> onOpenGear(), this::openGearTooltip);
        ovClassicBtn = addActionButton("チェスト", b -> onSwitchClassic(), this::classicTooltip);
        ovPetBtn = addActionButton("♥ ナデナデ", b -> onPetPetting(), this::pettingTooltip);
        ovArchiveBtn = addActionButton("一覧から非表示", b -> onToggleArchivePet(), this::archiveTooltip);
        ovArchivedListBtn = addActionButton("非表示一覧", b -> onToggleArchivedView(), this::archivedListTooltip);

        // GEAR action bar widgets
        gearOpenBtn = addActionButton("装備画面を開いて着脱", b -> onOpenGear(), this::openGearTooltip);
        gearClassicBtn = addActionButton("チェスト画面", b -> onSwitchClassic(), this::classicTooltip);

        // SKILL sub-tab & action bar widgets
        for (int i = 0; i < SKILL_SUB_IDS.length; i++) {
            final String subId = SKILL_SUB_IDS[i];
            final String subLabel = SKILL_SUB_LABELS[i];
            skillSubButtons[i] =
                    addActionButton(
                            subLabel,
                            b -> selectSkillSubTab(subId),
                            () -> List.of(Component.literal("育成タブ: " + subLabel).withStyle(ChatFormatting.GOLD)));
        }
        skillTreatBtn = addActionButton("おやつをあげる", b -> onFeedTreat(), this::treatTooltip);
        skillAwakenBtn = addActionButton("★覚醒を実行", b -> onAwakenPet(), this::awakenTooltip);
        skillPetBtn = addActionButton("♥ ナデナデ", b -> onPetPetting(), this::pettingTooltip);
        skillClassicBtn = addActionButton("チェスト画面", b -> onSwitchClassic(), this::classicTooltip);

        // SOUL action bar widgets
        soulReviveBtn = addActionButton("魂の結晶×1 で蘇生", b -> onReviveSoulPet(), this::reviveTooltip);
        soulReclaimBtn = addActionButton("装備だけ無料回収", b -> onReclaimSoulGear(), this::reclaimTooltip);
        soulReleaseBtn = addActionButton("魂を手放す", b -> onReleaseSoulPet(), this::releaseTooltip);

        syncWidgets();
    }

    private PetStoneButton addActionButton(
            String label, Button.OnPress onPress, Supplier<List<Component>> tooltip) {
        PetStoneButton btn =
                new PetStoneButton(0, 0, 20, 20, Component.literal(label), onPress, tooltip);
        dynamicActionButtons.add(btn);
        return addRenderableWidget(btn);
    }

    private void syncWidgets() {
        if (layout == null || snapshot == null) {
            return;
        }
        expireReleaseConfirmIfNeeded();
        expirePathConfirmIfNeeded();

        boolean effectiveHudOn = isEffectiveHudOn();
        if (hudToggleBtn != null) {
            hudToggleBtn.setMessage(Component.literal(effectiveHudOn ? "HUD: ON" : "HUD: OFF"));
            hudToggleBtn.active = !transitioningOut;
        }
        for (McCreativeTabButton tabBtn : tabButtons) {
            if (tabBtn != null) {
                tabBtn.active = !transitioningOut;
            }
        }

        String tab = snapshot.tab();
        boolean inOverview = PetSnapshot.TAB_OVERVIEW.equals(tab);
        boolean inGear = PetSnapshot.TAB_GEAR.equals(tab);
        boolean inSkill = PetSnapshot.TAB_SKILL.equals(tab);
        boolean inSoul = PetSnapshot.TAB_SOUL.equals(tab);

        PetEntry sel = snapshot.selectedPet();
        boolean hasAlive = sel != null && !sel.isSoul();
        boolean carriedOrPack =
                hasAlive
                        && (PetSnapshot.STATUS_CARRIED.equals(sel.status())
                                || PetSnapshot.STATUS_BACKPACK.equals(sel.status()));
        boolean isRemote = hasAlive && PetSnapshot.STATUS_REMOTE.equals(sel.status());
        boolean isSitting = hasAlive && PetSnapshot.STATUS_SITTING.equals(sel.status());

        // Behavior buttons on OVERVIEW
        for (int i = 0; i < PetLayoutMath.BEHAVIOR_COUNT; i++) {
            PetStoneButton btn = behaviorButtons[i];
            if (btn == null) {
                continue;
            }
            Rect br = layout.behaviorButtonRect(i);
            btn.setPosition(br.x(), br.y());
            btn.setWidth(br.width());
            btn.visible = inOverview;
            btn.active = !transitioningOut && inOverview && hasAlive;
        }

        // Hide all dynamic action buttons before arranging the active tab's row
        for (PetStoneButton btn : dynamicActionButtons) {
            btn.visible = false;
            btn.active = false;
        }

        if (inOverview) {
            List<PetStoneButton> row = new ArrayList<>();
            ovCallBtn.active =
                    !transitioningOut && hasAlive && !carriedOrPack && snapshot.callCooldownSec() <= 0;
            row.add(ovCallBtn);

            ovSitBtn.setMessage(Component.literal(isSitting ? "立つ" : "おすわり"));
            ovSitBtn.active =
                    !transitioningOut
                            && hasAlive
                            && isSitSupported(sel)
                            && !carriedOrPack
                            && !isRemote;
            row.add(ovSitBtn);

            if (carriedOrPack) {
                ovDismountBtn.active = !transitioningOut;
                row.add(ovDismountBtn);
            } else {
                boolean isArchived = sel != null && sel.archived();
                ovCarryBtn.active = !transitioningOut && hasAlive && !isRemote && !isArchived;
                row.add(ovCarryBtn);
                if (sel != null && sel.backpackEligible()) {
                    ovBackpackBtn.active = !transitioningOut && hasAlive && !isRemote && !isArchived;
                    row.add(ovBackpackBtn);
                }
            }

            ovTreatBtn.active = !transitioningOut && hasAlive && sel.treatCooldownSec() <= 0;
            row.add(ovTreatBtn);

            ovGearBtn.active = !transitioningOut && hasAlive;
            row.add(ovGearBtn);

            ovClassicBtn.active = !transitioningOut;
            row.add(ovClassicBtn);

            arrangeActionBar(row);

            // Inline Petting & Archive strip inside OVERVIEW parchment card bottom
            Rect cw = layout.contentWell();
            int cardX = cw.x() + 4;
            int cardY = cw.y() + 4;
            int cardW = cw.width() - 8;
            int cardH = Math.max(40, cw.height() - 28);
            if (cardH >= 96) {
                int stripH = cardH < 130 ? 14 : 15;
                int stripY = cardY + cardH - (stripH + 3);
                int stripX = cardX + 6;
                int stripW = Math.max(60, cardW - 12);
                boolean showArchToggle = snapshot.archivedCount() > 0 || snapshot.showArchived();
                List<PetStoneButton> inlineBtns = new ArrayList<>();
                if (!snapshot.showArchived()) {
                    ovPetBtn.setMessage(Component.literal("♥ ナデナデ"));
                    ovPetBtn.active = !transitioningOut && hasAlive && !isRemote;
                    inlineBtns.add(ovPetBtn);
                }
                if (sel != null && !sel.isSoul()) {
                    ovArchiveBtn.setMessage(Component.literal(sel.archived() ? "一覧に再表示" : "一覧から非表示"));
                    ovArchiveBtn.active = !transitioningOut && (sel.archived() || !carriedOrPack);
                    inlineBtns.add(ovArchiveBtn);
                }
                if (showArchToggle) {
                    ovArchivedListBtn.setMessage(
                            Component.literal(
                                    snapshot.showArchived()
                                            ? "活動一覧へ戻る"
                                            : ("非表示 (" + snapshot.archivedCount() + ")")));
                    ovArchivedListBtn.active = !transitioningOut;
                    inlineBtns.add(ovArchivedListBtn);
                }
                int cnt = inlineBtns.size();
                if (cnt > 0) {
                    int gap = 4;
                    int bw = Math.max(40, (stripW - gap * (cnt - 1)) / cnt);
                    for (int i = 0; i < cnt; i++) {
                        PetStoneButton b = inlineBtns.get(i);
                        int bx = stripX + i * (bw + gap);
                        int w = i == cnt - 1 ? Math.max(40, stripX + stripW - bx) : bw;
                        b.setPosition(bx, stripY);
                        b.setWidth(w);
                        b.setHeight(stripH);
                        b.visible = true;
                    }
                }
            }
        } else if (inGear) {
            gearOpenBtn.active = !transitioningOut && hasAlive;
            gearClassicBtn.active = !transitioningOut;
            arrangeWeightedTwoButtons(gearOpenBtn, gearClassicBtn, 0.66f);
        } else if (inSkill) {
            Rect cw = layout.contentWell();
            int subX = cw.x() + 4;
            int subY = cw.y() + 3;
            int subW = cw.width() - 8;
            int gap = 3;
            int btnW = Math.max(32, (subW - gap * (skillSubButtons.length - 1)) / skillSubButtons.length);
            for (int i = 0; i < skillSubButtons.length; i++) {
                PetStoneButton sb = skillSubButtons[i];
                if (sb == null) continue;
                int bx = subX + i * (btnW + gap);
                int w = i == skillSubButtons.length - 1 ? Math.max(32, subX + subW - bx) : btnW;
                sb.setPosition(bx, subY);
                sb.setWidth(w);
                sb.setHeight(15);
                sb.visible = true;
                sb.active = !transitioningOut;
                sb.setSubTabSelected(SKILL_SUB_IDS[i].equals(skillSubTab));
            }
            skillClassicBtn.active = !transitioningOut;
            if (SKILL_SUB_AWAKEN.equals(skillSubTab)) {
                boolean canAwaken =
                        hasAlive
                                && !sel.archived()
                                && sel.awakeningStars() < PetBuildClientCatalog.MAX_STARS
                                && sel.bondLevel() >= PetBuildClientCatalog.maxLevelForStars(sel.awakeningStars())
                                && snapshot.reviveShards() >= PetBuildClientCatalog.awakenCostShards(sel.awakeningStars() + 1);
                int nextStar = Math.min(PetBuildClientCatalog.MAX_STARS, sel == null ? 1 : sel.awakeningStars() + 1);
                skillAwakenBtn.setMessage(
                        Component.literal(
                                sel != null && sel.awakeningStars() >= PetBuildClientCatalog.MAX_STARS
                                        ? "★5 最大覚醒済み"
                                        : ("★" + nextStar + " へ覚醒する")));
                skillAwakenBtn.active = !transitioningOut && canAwaken;
                arrangeWeightedTwoButtons(skillAwakenBtn, skillClassicBtn, 0.62f);
            } else if (SKILL_SUB_BUILD.equals(skillSubTab)) {
                skillPetBtn.active = !transitioningOut && hasAlive && !isRemote;
                arrangeWeightedTwoButtons(skillPetBtn, skillClassicBtn, 0.62f);
            } else {
                skillTreatBtn.active = !transitioningOut && hasAlive && sel.treatCooldownSec() <= 0;
                arrangeWeightedTwoButtons(skillTreatBtn, skillClassicBtn, 0.62f);
            }
        } else if (inSoul) {
            PetEntry soul = activeSoulPet();
            boolean hasSoul = soul != null;
            boolean hasSoulGear = hasSoul && occupiedGearCount(soul) > 0;
            soulReviveBtn.active =
                    !transitioningOut
                            && hasSoul
                            && snapshot.reviveShards() > 0
                            && snapshot.reviveCooldownSec() <= 0;
            soulReclaimBtn.active = !transitioningOut && hasSoulGear;
            soulReleaseBtn.active = !transitioningOut && hasSoul;
            boolean armed = isReleaseArmed(soul);
            soulReleaseBtn.setMessage(
                    Component.literal(armed ? "確定: 手放す" : "魂を手放す"));
            arrangeActionBar(List.of(soulReviveBtn, soulReclaimBtn, soulReleaseBtn));
        }
    }

    private void arrangeActionBar(List<PetStoneButton> row) {
        int count = row.size();
        if (count == 0) {
            return;
        }
        Font activeFont = minecraft != null ? minecraft.font : font;
        if (activeFont == null || count <= 4) {
            for (int i = 0; i < count; i++) {
                PetStoneButton btn = row.get(i);
                Rect r = layout.actionButtonRect(i, count);
                btn.setPosition(r.x(), r.y());
                btn.setWidth(r.width());
                btn.visible = true;
            }
            return;
        }
        int[] preferred = new int[count];
        for (int i = 0; i < count; i++) {
            preferred[i] = activeFont.width(row.get(i).getMessage().getString()) + 6;
        }
        List<Rect> rects = layout.actionButtonRects(preferred);
        for (int i = 0; i < count; i++) {
            PetStoneButton btn = row.get(i);
            Rect r = rects.get(i);
            btn.setPosition(r.x(), r.y());
            btn.setWidth(r.width());
            btn.visible = true;
        }
    }

    private void arrangeWeightedTwoButtons(PetStoneButton left, PetStoneButton right, float leftRatio) {
        Rect bar = layout.actionBar();
        int gap = 4;
        int leftW = Math.max(60, Math.round((bar.width() - gap) * leftRatio));
        int rightW = Math.max(40, bar.width() - gap - leftW);
        left.setPosition(bar.x(), bar.y());
        left.setWidth(leftW);
        left.visible = true;
        right.setPosition(bar.x() + leftW + gap, bar.y());
        right.setWidth(rightW);
        right.visible = true;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            if (snapshot == null) {
                snapshot = PetClientState.get().snapshot();
            }
            if (layout == null) {
                layout = PetLayoutMath.compute(width, height);
            }
            syncWidgets();
            petRowHitboxes.clear();
            soulRowHitboxes.clear();
            customClickHitboxes.clear();
            hoverTooltips.clear();

            // Two floating Minecraft stone containers
            Rect lp = layout.leftPane();
            Rect rp = layout.rightPane();
            McGuiChrome.drawTexturedContainerPanel(g, lp.x(), lp.y(), lp.width(), lp.height());
            McGuiChrome.drawTexturedContainerPanel(g, rp.x(), rp.y(), rp.width(), rp.height());

            // Left pane: header, pet list well, shard pill
            renderLeftHeader(g);
            renderPetListWell(g, mouseX, mouseY);
            renderLeftFooterShardPill(g);

            // Right pane: header, active tab body, notice strip
            PetEntry sel = snapshot.selectedPet();
            PetEntry headerPet = PetSnapshot.TAB_SOUL.equals(snapshot.tab()) ? activeSoulPet() : sel;
            renderRightHeader(g, headerPet);
            switch (snapshot.tab()) {
                case PetSnapshot.TAB_GEAR -> renderGearTab(g, sel, mouseX, mouseY);
                case PetSnapshot.TAB_SKILL -> renderSkillTab(g, sel, mouseX, mouseY);
                case PetSnapshot.TAB_SOUL -> renderSoulTab(g, mouseX, mouseY);
                default -> renderOverviewTab(g, sel);
            }
            renderNoticeBar(g);

            // Widgets after panels so active McCreativeTabButton fuses with rightPane top bevel
            super.extractRenderState(g, mouseX, mouseY, partialTick);

            // Highlight active behavior button on OVERVIEW
            if (PetSnapshot.TAB_OVERVIEW.equals(snapshot.tab()) && sel != null && !sel.isSoul()) {
                drawActiveBehaviorHighlight(g, sel);
            }
            // Highlight active SKILL sub-tab button
            if (PetSnapshot.TAB_SKILL.equals(snapshot.tab())) {
                for (int i = 0; i < SKILL_SUB_IDS.length; i++) {
                    if (SKILL_SUB_IDS[i].equals(skillSubTab) && skillSubButtons[i] != null && skillSubButtons[i].visible) {
                        Button b = skillSubButtons[i];
                        g.outline(b.getX() - 1, b.getY() - 1, b.getWidth() + 2, b.getHeight() + 2, McUiPalette.CARD_OUTLINE_HOVER);
                        g.fill(b.getX() + 1, b.getY() + b.getHeight() - 2, b.getX() + b.getWidth() - 1, b.getY() + b.getHeight(), McUiPalette.TAB_ACTIVE_GOLD);
                        break;
                    }
                }
            }

            // Native Mojang tooltips (widgets first, then custom hover regions)
            List<Component> activeTooltip = findHoveredWidgetTooltip(mouseX, mouseY);
            if (activeTooltip == null) {
                activeTooltip = findCustomTooltip(mouseX, mouseY);
            }
            if (activeTooltip != null && !activeTooltip.isEmpty()) {
                int tipX = testHoveredGearIdx != null ? layout.gearSlotRect(testHoveredGearIdx).x() + 12 : mouseX;
                int tipY = testHoveredGearIdx != null ? layout.gearSlotRect(testHoveredGearIdx).y() + 12 : mouseY;
                g.setComponentTooltipForNextFrame(font, activeTooltip, tipX, tipY);
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("PetTerminalScreen render failed", t);
            }
        }
    }

    private void renderLeftHeader(GuiGraphicsExtractor g) {
        Rect h = layout.leftHeader();
        int accent = snapshot.showArchived() ? McUiPalette.INK_BLUE : McUiPalette.TAB_ACTIVE_GOLD;
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), accent);
        String titleStr = snapshot.showArchived() ? "非表示一覧" : "ペット一覧";
        String countText = snapshot.showArchived()
                ? (snapshot.pets().size() + "匹")
                : (snapshot.pets().size() + "/" + snapshot.maxPets());
        int countW = font.width(countText);
        int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
        int maxTitleW = Math.max(20, h.width() - countW - 15);
        g.text(font, trim(titleStr, maxTitleW), h.x() + 9, ty, McUiPalette.WOOD_HEADER_TEXT, true);
        g.text(
                font,
                countText,
                h.right() - 4 - countW,
                ty,
                McUiPalette.WOOD_HEADER_TEXT,
                true);
    }

    private void renderPetListWell(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect well = layout.petListWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);
        List<PetEntry> pets = snapshot.pets();
        if (pets.isEmpty()) {
            int bx = well.x() + 4;
            int by = well.y() + 4;
            int bw = Math.max(24, well.width() - 8);
            int bh = Math.min(54, Math.max(28, well.height() - 8));
            McGuiChrome.drawParchmentSpeechBox(g, bx, by, bw, bh, bx + 12, false, false);
            drawWrappedLightText(
                    g,
                    "ペット未登録\n手懐け/契約で追加",
                    bx + 5,
                    by + 6,
                    bw - 10,
                    bh - 12,
                    McUiPalette.INK_PRIMARY);
            return;
        }

        int maxScroll = Math.max(0, pets.size() - LEFT_VISIBLE_SLOTS);
        petListScroll = Math.max(0, Math.min(petListScroll, maxScroll));

        boolean hasScrollHint = pets.size() > LEFT_VISIBLE_SLOTS;
        PetEntry selected = snapshot.selectedPet();
        String selId = selected == null ? "" : selected.id();
        int visibleCount = Math.min(LEFT_VISIBLE_SLOTS, pets.size() - petListScroll);
        int maxRowBottom = hasScrollHint ? layout.petScrollHintRect().y() : well.bottom() - 1;
        for (int slot = 0; slot < visibleCount; slot++) {
            PetEntry pet = pets.get(petListScroll + slot);
            Rect rr = layout.petRowRect(slot, LEFT_VISIBLE_SLOTS, hasScrollHint);
            if (rr.bottom() > maxRowBottom) {
                break;
            }
            boolean isSel = pet.id().equalsIgnoreCase(selId);
            boolean hovered = rr.contains(mouseX, mouseY);
            int bg =
                    isSel
                            ? McUiPalette.PARCHMENT_BG
                            : (hovered ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG);
            int outline =
                    isSel
                            ? McUiPalette.PARCHMENT_BORDER
                            : (hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_OUTLINE);
            g.fill(rr.x(), rr.y(), rr.right(), rr.bottom(), bg);
            g.outline(rr.x(), rr.y(), rr.width(), rr.height(), outline);
            if (isSel) {
                g.fill(rr.x() + 1, rr.y() + 1, rr.x() + 3, rr.bottom() - 1, McUiPalette.TAB_ACTIVE_GOLD);
            } else if (pet.isSoul()) {
                g.fill(rr.x() + 1, rr.y() + 1, rr.x() + 3, rr.bottom() - 1, McUiPalette.INK_RED);
            }

            petRowHitboxes.add(new PetRowHitbox(rr, pet));
            hoverTooltips.add(new TooltipBox(rr, buildPetRowTooltip(pet)));

            // Species item icon
            drawScaledItem(g, resolvePetIcon(pet), rr.x() + 4, rr.y() + Math.max(1, (rr.height() - 13) / 2), 0.80f);

            int textX = rr.x() + 19;
            int rightPad = rr.right() - 3;

            // Top line: Pet name + ★/Lv.N at crisp 1.0x native scale
            String lvStr = (pet.awakeningStars() > 0 ? "★" + pet.awakeningStars() + " " : "") + "Lv." + Math.max(1, pet.bondLevel());
            int lvW = font.width(lvStr);
            int nameMaxW = Math.max(16, rightPad - textX - lvW - 3);
            String displayName = pet.name().isBlank() ? pet.speciesLabel() : pet.name();
            g.text(
                    font,
                    trim(displayName, nameMaxW),
                    textX,
                    rr.y() + 2,
                    McUiPalette.INK_PRIMARY,
                    false);
            g.text(
                    font,
                    lvStr,
                    rightPad - lvW,
                    rr.y() + 2,
                    isSel ? McUiPalette.INK_AMBER : McUiPalette.INK_PRIMARY,
                    false);

            // Bottom line: HP bar (or 魂の控え) + short status badge at crisp 1.0x native scale
            String badge = compactStatusText(pet);
            int badgeW = Math.min(Math.max(22, font.width(badge) + 6), Math.max(24, (rightPad - textX) / 2));
            int badgeX = rightPad - badgeW;
            int badgeH = Math.min(11, Math.max(9, rr.height() - 14));
            int badgeY = rr.y() + Math.max(12, rr.height() - badgeH - 2);
            drawMiniStatusPill(
                    g,
                    badge,
                    badgeX,
                    badgeY,
                    badgeW,
                    badgeH,
                    PetLayoutMath.statusBadgeColor(pet.status()));

            int barAreaW = Math.max(14, badgeX - 3 - textX);
            if (pet.isSoul()) {
                g.text(
                        font,
                        trim("魂の控え", barAreaW),
                        textX,
                        badgeY + Math.max(0, (badgeH - 8) / 2),
                        McUiPalette.INK_RED,
                        false);
            } else {
                float ratio =
                        pet.maxHp() > 0.0
                                ? (float) Math.max(0.0, Math.min(1.0, pet.hp() / pet.maxHp()))
                                : 0.0f;
                McGuiChrome.drawProgressBar(
                        g,
                        textX,
                        badgeY + Math.max(1, (badgeH - 5) / 2),
                        barAreaW,
                        5,
                        ratio,
                        PetLayoutMath.hpBarColor(pet.hp(), pet.maxHp()));
            }
        }

        if (hasScrollHint) {
            Rect hintRect = layout.petScrollHintRect();
            String scrollHint =
                    (petListScroll + 1)
                            + "-"
                            + Math.min(pets.size(), petListScroll + LEFT_VISIBLE_SLOTS)
                            + "/"
                            + pets.size();
            int hw = font.width(scrollHint);
            g.text(
                    font,
                    scrollHint,
                    hintRect.right() - 2 - hw,
                    hintRect.y() + Math.max(0, (hintRect.height() - 8) / 2),
                    McUiPalette.INK_PRIMARY,
                    false);
        }
    }

    private void renderLeftFooterShardPill(GuiGraphicsExtractor g) {
        Rect sp = layout.shardPill();
        McGuiChrome.drawInsetWell(g, sp.x(), sp.y(), sp.width(), sp.height(), McUiPalette.WELL_BG);
        drawScaledItem(g, ECHO_SHARD_STACK, sp.x() + 3, sp.y() + Math.max(1, (sp.height() - 14) / 2), 0.85f);
        String text = "×" + snapshot.reviveShards();
        int tx = sp.x() + 19;
        int maxW = Math.max(10, sp.right() - 3 - tx);
        g.text(
                font,
                trim(text, maxW),
                tx,
                sp.y() + Math.max(2, (sp.height() - 8) / 2),
                McUiPalette.INK_PRIMARY,
                false);
        hoverTooltips.add(
                new TooltipBox(
                        sp,
                        List.of(
                                Component.literal("魂の結晶: " + snapshot.reviveShards() + "個")
                                        .withStyle(ChatFormatting.AQUA),
                                Component.literal("魂の控えにいるペットを蘇生するのに使います")
                                        .withStyle(ChatFormatting.GRAY))));
    }

    private void renderRightHeader(GuiGraphicsExtractor g, PetEntry sel) {
        Rect h = layout.rightHeader();
        int accent = sel == null ? McUiPalette.DEFAULT_TRADER_ACCENT : speciesAccent(sel.species(), sel.isSoul());
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), accent);
        if (sel == null) {
            int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
            g.text(font, "ペット管理ターミナル", h.x() + 9, ty, McUiPalette.WOOD_HEADER_TEXT, true);
            return;
        }

        int leftX = h.x() + 8;
        drawScaledItem(g, resolvePetIcon(sel), leftX, h.y() + 4, 0.75f);
        leftX += 15;

        String statusLabel = sel.statusLabel().isBlank() ? compactStatusText(sel) : sel.statusLabel();
        int badgeW = Math.min(96, Math.max(30, font.width(statusLabel) + 10));
        int badgeX = h.right() - 4 - badgeW;
        int badgeY = h.y() + Math.max(2, (h.height() - 12) / 2);
        drawMiniStatusPill(
                g,
                statusLabel,
                badgeX,
                badgeY,
                badgeW,
                12,
                PetLayoutMath.statusBadgeColor(sel.status()));

        String name = sel.name().isBlank() ? sel.speciesLabel() : sel.name();
        String species = sel.speciesLabel().isBlank() ? sel.species() : sel.speciesLabel();
        String starStr = sel.awakeningStars() > 0 ? " ★" + sel.awakeningStars() : "";
        String title = name + starStr + " (" + species + ") Lv." + Math.max(1, sel.bondLevel());
        int maxTitleW = Math.max(24, badgeX - 6 - leftX);
        int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
        g.text(font, trim(title, maxTitleW), leftX, ty, McUiPalette.WOOD_HEADER_TEXT, true);
    }

    private void renderOverviewTab(GuiGraphicsExtractor g, PetEntry sel) {
        Rect cw = layout.contentWell();
        McGuiChrome.drawInsetWell(g, cw.x(), cw.y(), cw.width(), cw.height(), McUiPalette.WELL_BG);

        int cardX = cw.x() + 4;
        int cardY = cw.y() + 4;
        int cardW = cw.width() - 8;
        int cardH = Math.max(40, cw.height() - 28);
        McGuiChrome.drawParchmentSpeechBox(g, cardX, cardY, cardW, cardH, cardX + 20, false, false);

        int ix = cardX + 6;
        int iw = Math.max(40, cardW - 12);
        if (sel == null) {
            drawWrappedLightText(
                    g,
                    "まだペットが登録されていません。\n狼・猫・狐・オウムを手懐けるか、アレイ（アメジストの欠片）/ ウーパールーパー（熱帯魚）を Shift+右クリックで契約できます。",
                    ix,
                    cardY + 10,
                    iw,
                    cardH - 20,
                    McUiPalette.INK_PRIMARY);
            g.text(
                    font,
                    "行動モード:（ペット選択後に切替可能）",
                    cw.x() + 5,
                    cw.bottom() - 31,
                    McUiPalette.INK_PRIMARY,
                    false);
            return;
        }

        // Row 1: Status + Behavior + Coordinates at crisp 1.0x native scale
        String statusStr = "状態: " + nonEmpty(sel.statusLabel(), compactStatusText(sel));
        String behStr = "行動: " + nonEmpty(sel.behaviorLabel(), behaviorLabelOf(sel.behavior()));
        String coordStr = nonEmpty(sel.worldName(), "world") + " (" + sel.x() + ", " + sel.y() + ", " + sel.z() + ")";
        int statusW = font.width(statusStr);
        int behW = font.width(behStr);
        g.text(
                font,
                trim(statusStr, Math.max(30, iw - 8)),
                ix,
                cardY + 5,
                PetLayoutMath.statusTextColorOnLight(sel.status()),
                false);
        int behX = ix + statusW + 8;
        int behMaxW = Math.max(20, iw - statusW - 12);
        if (behMaxW >= 24) {
            g.text(
                    font,
                    trim(behStr, behMaxW),
                    behX,
                    cardY + 5,
                    PetLayoutMath.behaviorTextColorOnLight(sel.behavior()),
                    false);
        }
        int coordAvail = Math.max(0, ix + iw - (behX + behW + 6));
        if (coordAvail >= 32) {
            String shownCoord = trim(coordStr, coordAvail);
            g.text(
                    font,
                    shownCoord,
                    ix + iw - font.width(shownCoord),
                    cardY + 5,
                    McUiPalette.INK_SECONDARY,
                    false);
        }

        boolean compact = cardH < 130;
        int stripReserve = cardH >= 96 ? (compact ? 18 : 21) : 4;
        int clipBottom = cardY + cardH - stripReserve;
        g.enableScissor(cardX + 2, cardY + 2, cardX + cardW - 2, Math.max(cardY + 12, clipBottom));
        try {
            // Row 2: HP Bar
            int hpY = compact ? cardY + 15 : cardY + 17;
            String hpText = "HP " + PetLayoutMath.formatHp(sel.hp(), sel.maxHp());
            int hpLabelW = font.width(hpText);
            g.text(font, hpText, ix, hpY, McUiPalette.INK_PRIMARY, false);
            int hpBarX = ix + Math.max(58, hpLabelW + 6);
            int hpBarW = Math.max(24, ix + iw - hpBarX);
            float hpRatio =
                    sel.maxHp() > 0.0
                            ? (float) Math.max(0.0, Math.min(1.0, sel.hp() / sel.maxHp()))
                            : 0.0f;
            McGuiChrome.drawProgressBar(
                    g,
                    hpBarX,
                    hpY + 2,
                    hpBarW,
                    5,
                    hpRatio,
                    PetLayoutMath.hpBarColor(sel.hp(), sel.maxHp()));

            // Row 3: Bond Level + Awakening ★ & Villager XP bar
            int bondY = compact ? cardY + 25 : cardY + 29;
            int lv = Math.max(1, sel.bondLevel());
            int maxLv = Math.max(20, sel.maxBondLevel());
            String starPart = sel.awakeningStars() > 0 ? " ★" + sel.awakeningStars() : "";
            String bondLeft = "絆 Lv." + lv + "/" + maxLv + starPart;
            String bondRight =
                    lv >= maxLv || sel.bondNextXp() <= 0
                            ? (sel.awakeningStars() < PetBuildClientCatalog.MAX_STARS ? "覚醒可能！" : "最大到達")
                            : ("XP " + sel.bondXp() + "/" + sel.bondNextXp());
            int brW = font.width(bondRight);
            g.text(font, trim(bondLeft, Math.max(30, iw - brW - 6)), ix, bondY, McUiPalette.INK_AMBER, false);
            g.text(font, bondRight, ix + iw - brW, bondY, McUiPalette.INK_SECONDARY, false);
            float xpRatio =
                    lv >= maxLv
                            ? 1.0f
                            : (sel.bondNextXp() > 0
                                    ? (float) Math.max(0.0, Math.min(1.0, sel.bondXp() / (double) sel.bondNextXp()))
                                    : 0.0f);
            McGuiChrome.drawVillagerMoodBar(g, ix, bondY + (compact ? 10 : 11), iw, compact ? 4 : 5, xpRatio, 100);

            // Divider
            int divY = bondY + (compact ? 16 : 19);
            McGuiChrome.drawDividerHorizontal(g, ix, divY, iw);

            // Row 4..8: Adaptive vertical rhythm so GUI Scale 3 never clips against inline strip
            int infoY = divY + (compact ? 3 : 4);
            int step = compact ? 10 : 13;
            String persLine =
                    "性格: "
                            + nonEmpty(sel.personalityLabel(), "勇敢")
                            + " · 系統: "
                            + nonEmpty(sel.buildPathLabel(), "未選択");
            if (sel.happyRemainingSec() > 0) {
                int remMin = Math.max(1, (int) Math.ceil(sel.happyRemainingSec() / 60.0d));
                String happyTag = "♥ご機嫌 " + remMin + "分";
                int hw = font.width(happyTag);
                g.text(font, trim(persLine, Math.max(30, iw - hw - 6)), ix, infoY, McUiPalette.INK_AMBER, false);
                g.text(font, happyTag, ix + iw - hw, infoY, McUiPalette.INK_RED, false);
            } else {
                g.text(font, trim(persLine, iw), ix, infoY, McUiPalette.INK_AMBER, false);
            }

            // Row 5: Combined Bonuses
            String bondBonuses =
                    "強化合計: HP+"
                            + sel.bondHpPct()
                            + "% / 攻撃+"
                            + sel.bondAtkPct()
                            + "% / 速度+"
                            + sel.bondSpeedPct()
                            + "%";
            g.text(font, trim(bondBonuses, iw), ix, infoY + step, McUiPalette.INK_PRIMARY, false);

            // Row 6: Gear + Accessories
            int accCap = PetBuildClientCatalog.accessorySlotsUnlocked(sel.awakeningStars());
            String gearLine =
                    "装備: 防具 "
                            + fmtNum(sel.armorPoints())
                            + (sel.canHoldWeapon() ? " · 武器+" + fmtNum(sel.weaponBonus()) : "")
                            + " · アクセ "
                            + sel.equippedAccessories().size()
                            + "/"
                            + accCap;
            g.text(font, trim(gearLine, iw), ix, infoY + step * 2, McUiPalette.INK_PRIMARY, false);

            // Row 7: Treat + Petting status
            String treatStr =
                    "好物: "
                            + nonEmpty(sel.treatHint(), "好物")
                            + (sel.treatCooldownSec() > 0 ? "(CD" + sel.treatCooldownSec() + "s)" : "(可)")
                            + (sel.petCooldownSec() > 0 ? " · 撫CD" + sel.petCooldownSec() + "s" : " · 撫XP可");
            g.text(
                    font,
                    trim(treatStr, iw),
                    ix,
                    infoY + step * 3,
                    sel.treatCooldownSec() > 0 ? McUiPalette.INK_SECONDARY : McUiPalette.INK_GREEN,
                    false);

            // Row 8: Species Passive or Soul/Archive notice
            if (infoY + step * 4 + 8 <= clipBottom) {
                String passiveStr;
                int passiveCol;
                if (sel.isSoul()) {
                    passiveStr = "※ 魂の控えで保護中：「魂」タブから蘇生・回収できます";
                    passiveCol = McUiPalette.INK_RED;
                } else if (sel.archived()) {
                    passiveStr = "※ 非表示中（実体・装備・成長データ保持）：下のボタンで復帰";
                    passiveCol = McUiPalette.INK_BLUE;
                } else {
                    passiveStr =
                            sel.passiveName().isEmpty()
                                    ? "種族スキル: なし"
                                    : "種族: "
                                            + sel.passiveName()
                                            + (sel.passiveRank() > 0
                                                    ? " (Rank " + sel.passiveRank() + "/4)"
                                                    : " (Lv.5解放)");
                    passiveCol = McUiPalette.INK_BLUE;
                }
                g.text(font, trim(passiveStr, iw), ix, infoY + step * 4, passiveCol, false);
            }
        } finally {
            g.disableScissor();
        }
    }

    private void renderGearTab(GuiGraphicsExtractor g, PetEntry sel, int mouseX, int mouseY) {
        Rect cw = layout.contentWell();
        McGuiChrome.drawInsetWell(g, cw.x(), cw.y(), cw.width(), cw.height(), McUiPalette.WELL_BG);
        if (sel == null) {
            McGuiChrome.drawParchmentSpeechBox(
                    g, cw.x() + 6, cw.y() + 6, cw.width() - 12, cw.height() - 12, cw.x() + 20, false, false);
            g.text(
                    font,
                    "左の一覧からペットを選択してください",
                    cw.x() + 14,
                    cw.y() + 16,
                    McUiPalette.INK_PRIMARY,
                    false);
            return;
        }

        // 4 vanilla item slots in 2x2 grid via PetLayoutMath.gearSlotRect (crisp 1.0x native scale)
        for (int i = 0; i < PetLayoutMath.GEAR_SLOT_COUNT; i++) {
            Rect sr = layout.gearSlotRect(i);
            String slotKey = GEAR_SLOTS[i];
            String slotLabel = GEAR_SLOT_LABELS[i];
            GearSlotEntry gear = sel.gearSlot(slotKey);
            boolean locked = PetSnapshot.SLOT_WEAPON.equals(slotKey) && !sel.canHoldWeapon();
            boolean hovered =
                    (testHoveredGearIdx != null && testHoveredGearIdx == i)
                            || sr.contains(mouseX, mouseY);

            McGuiChrome.drawStoneCard(
                    g,
                    sr.x(),
                    sr.y(),
                    sr.width(),
                    sr.height(),
                    hovered && !locked,
                    locked,
                    gear.occupied() ? McUiPalette.TAB_ACTIVE_GOLD : McUiPalette.ACCENT_NONE);

            int slotX = sr.x() + 5;
            int slotY = sr.y() + Math.max(4, (sr.height() - 18) / 2);
            McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, hovered && !locked, locked);
            if (gear.occupied()) {
                g.item(resolveItemStack(gear.material()), slotX + 1, slotY + 1);
            }
            McGuiChrome.drawVanillaItemSlotOverlay(g, slotX, slotY, hovered && !locked);

            int tx = slotX + 21;
            int maxW = Math.max(20, sr.right() - 4 - tx);
            int lineStep = sr.height() >= 38 ? 12 : 10;
            int titleY = sr.y() + 4;
            int sumY = titleY + lineStep;
            int affixY = sumY + lineStep;

            String itemTitle;
            int titleColor;
            if (locked) {
                itemTitle = slotLabel + ": 武器不可";
                titleColor = McUiPalette.TEXT_DANGER;
            } else if (gear.occupied()) {
                itemTitle = nonEmpty(gear.displayName(), gear.material());
                titleColor = McUiPalette.INK_PRIMARY;
            } else {
                itemTitle = slotLabel + ": 空き";
                titleColor = McUiPalette.INK_SECONDARY;
            }
            g.text(font, trim(itemTitle, maxW), tx, titleY, titleColor, false);

            String sumText =
                    locked
                            ? "防具3枠のみ装備可能"
                            : (gear.occupied() ? nonEmpty(gear.summary(), "装備中") : "下のボタンで着脱");
            g.text(
                    font,
                    trim(sumText, maxW),
                    tx,
                    sumY,
                    locked ? McUiPalette.INK_PRIMARY : McUiPalette.INK_SECONDARY,
                    false);

            if (!locked && gear.occupied() && !gear.affixLine().isBlank() && affixY + 9 <= sr.bottom() - 1) {
                String affixDisplay = gear.affixLine().trim();
                if (affixDisplay.startsWith("[付加] ")) {
                    affixDisplay = affixDisplay.substring(5).trim();
                } else if (affixDisplay.startsWith("[付加]")) {
                    affixDisplay = affixDisplay.substring(4).trim();
                }
                g.text(font, trim(affixDisplay, maxW), tx, affixY, McUiPalette.INK_BLUE, false);
            }

            hoverTooltips.add(new TooltipBox(sr, buildGearSlotTooltip(slotLabel, gear, locked, false)));
        }

        // Total stats parchment card below the 4 slots (bounded via PetLayoutMath.gearSummaryRect)
        Rect statRect = layout.gearSummaryRect();
        McGuiChrome.drawParchmentSpeechBox(
                g,
                statRect.x(),
                statRect.y(),
                statRect.width(),
                statRect.height(),
                statRect.x() + 20,
                false,
                false);

        int px = statRect.x() + 6;
        int pw = Math.max(40, statRect.width() - 12);
        int topPad = statRect.height() < 60 ? 3 : 5;
        int step = Math.max(10, (statRect.height() - 10) / 5);
        int y0 = statRect.y() + topPad;

        String armorLine =
                "防具: 防具点 "
                        + fmtNum(sel.armorPoints())
                        + " / 強靭 "
                        + fmtNum(sel.armorToughness())
                        + " / EPF "
                        + sel.epfTotal();
        String affixArmorLine =
                "防具付加: 防御+"
                        + sel.affixDefensePct()
                        + "% / HP+"
                        + sel.affixHealthPct()
                        + "% / KB耐性+"
                        + sel.affixKnockbackPct()
                        + "%";
        String weaponLine =
                sel.canHoldWeapon()
                        ? "武器: 攻撃+" + fmtNum(sel.weaponBonus()) + " / 会心+" + sel.affixCritPct() + "%"
                        : "武器: この種族は武器を持てません（防具のみ）";
        String bondLine =
                "絆(Lv."
                        + Math.max(1, sel.bondLevel())
                        + "): 最大HP+"
                        + sel.bondHpPct()
                        + "% / 攻撃+"
                        + sel.bondAtkPct()
                        + "% / 移動速度+"
                        + sel.bondSpeedPct()
                        + "%";

        if (statRect.width() > 4 && statRect.height() > 4) {
            g.enableScissor(statRect.x() + 1, statRect.y() + 1, statRect.right() - 1, statRect.bottom() - 1);
            try {
                g.text(
                        font,
                        trim("合計能力（装備 + 付加効果 + 絆強化）", pw),
                        px,
                        y0,
                        McUiPalette.INK_AMBER,
                        false);
                g.text(font, trim(armorLine, pw), px, y0 + step, McUiPalette.INK_PRIMARY, false);
                g.text(font, trim(affixArmorLine, pw), px, y0 + step * 2, McUiPalette.INK_BLUE, false);
                g.text(
                        font,
                        trim(weaponLine, pw),
                        px,
                        y0 + step * 3,
                        sel.canHoldWeapon() ? McUiPalette.INK_PRIMARY : McUiPalette.INK_SECONDARY,
                        false);
                g.text(font, trim(bondLine, pw), px, y0 + step * 4, McUiPalette.INK_GREEN, false);
            } finally {
                g.disableScissor();
            }
        }
    }

    private void renderSkillTab(GuiGraphicsExtractor g, PetEntry sel, int mouseX, int mouseY) {
        Rect cw = layout.contentWell();
        McGuiChrome.drawInsetWell(g, cw.x(), cw.y(), cw.width(), cw.height(), McUiPalette.WELL_BG);
        int bodyX = cw.x() + 4;
        int bodyY = cw.y() + 21;
        int bodyW = cw.width() - 8;
        int bodyH = Math.max(40, cw.bottom() - 4 - bodyY);
        if (sel == null) {
            McGuiChrome.drawParchmentSpeechBox(g, bodyX, bodyY, bodyW, bodyH, bodyX + 20, false, false);
            g.text(font, "左の一覧からペットを選択してください", bodyX + 8, bodyY + 10, McUiPalette.INK_PRIMARY, false);
            return;
        }
        switch (skillSubTab) {
            case SKILL_SUB_BUILD -> renderSkillBuildSubTab(g, sel, bodyX, bodyY, bodyW, bodyH, mouseX, mouseY);
            case SKILL_SUB_AWAKEN -> renderSkillAwakenSubTab(g, sel, bodyX, bodyY, bodyW, bodyH);
            case SKILL_SUB_ACCESSORY -> renderSkillAccessorySubTab(g, sel, bodyX, bodyY, bodyW, bodyH, mouseX, mouseY);
            default -> renderSkillPassiveSubTab(g, sel, bodyX, bodyY, bodyW, bodyH);
        }
    }

    private void renderSkillPassiveSubTab(
            GuiGraphicsExtractor g, PetEntry sel, int cardX, int bodyY, int cardW, int bodyH) {
        int bondH = Math.min(60, Math.max(48, bodyH / 2 - 4));
        McGuiChrome.drawParchmentSpeechBox(g, cardX, bodyY, cardW, bondH, cardX + 20, false, false);

        int px = cardX + 6;
        int pw = Math.max(40, cardW - 12);
        int lv = Math.max(1, sel.bondLevel());
        int maxLv = Math.max(20, sel.maxBondLevel());
        String starStr = sel.awakeningStars() > 0 ? " ★" + sel.awakeningStars() : "";
        String lvRight = "Lv." + lv + "/" + maxLv + starStr;
        int lvW = font.width(lvRight);
        String bondHead = "絆成長 · 性格: " + nonEmpty(sel.personalityLabel(), "勇敢");
        g.text(font, trim(bondHead, Math.max(30, pw - lvW - 6)), px, bodyY + 4, McUiPalette.INK_PRIMARY, false);
        g.text(font, lvRight, px + pw - lvW, bodyY + 4, McUiPalette.INK_AMBER, false);

        float xpRatio =
                lv >= maxLv
                        ? 1.0f
                        : (sel.bondNextXp() > 0
                                ? (float) Math.max(0.0, Math.min(1.0, sel.bondXp() / (double) sel.bondNextXp()))
                                : 0.0f);
        McGuiChrome.drawVillagerMoodBar(g, px, bodyY + 15, pw, 5, xpRatio, 100);

        int remainXp = Math.max(0, sel.bondNextXp() - sel.bondXp());
        String xpLine =
                lv >= maxLv || sel.bondNextXp() <= 0
                        ? (sel.awakeningStars() < PetBuildClientCatalog.MAX_STARS
                                ? "上限到達（「覚醒★」タブで限界突破可能）"
                                : "最大レベル到達 (Lv.50 ★5)")
                        : "絆経験値: " + sel.bondXp() + " / " + sel.bondNextXp() + " XP（あと " + remainXp + "）";
        g.text(font, trim(xpLine, pw), px, bodyY + 23, McUiPalette.INK_SECONDARY, false);

        String curBonus =
                "合計補正: HP+" + sel.bondHpPct() + "% / 攻撃+" + sel.bondAtkPct() + "% / 速度+" + sel.bondSpeedPct() + "%";
        g.text(font, trim(curBonus, pw), px, bodyY + 35, McUiPalette.INK_GREEN, false);

        String persDesc = "性格効果: " + nonEmpty(sel.personalitySummary(), "攻撃 +10%") + "（固定）";
        if (bondH >= 56) {
            g.text(font, trim(persDesc, pw), px, bodyY + 47, McUiPalette.INK_BLUE, false);
        }

        int passY = bodyY + bondH + 3;
        int passH = Math.max(46, bodyY + bodyH - passY);
        McGuiChrome.drawParchmentSpeechBox(g, cardX, passY, cardW, passH, cardX + 20, false, false);

        String rankBadge = sel.passiveRank() > 0 ? "Rank " + sel.passiveRank() + "/4" : "Lv.5解放";
        int badgeCol = sel.passiveRank() > 0 ? McUiPalette.DARK_GOLD : McUiPalette.DARK_AQUA;
        int badgeW = Math.min(72, Math.max(38, font.width(rankBadge) + 8));
        drawMiniStatusPill(g, rankBadge, px + pw - badgeW, passY + 4, badgeW, 11, badgeCol);

        String pTitle = "種族スキル: " + nonEmpty(sel.passiveName(), sel.speciesLabel());
        g.text(font, trim(pTitle, Math.max(24, pw - badgeW - 6)), px, passY + 5, McUiPalette.INK_PRIMARY, false);

        String desc = nonEmpty(sel.passiveDesc(), "絆Lv5で種族固有パッシブが解放されます。");
        int descTop = passY + 17;
        int descH = Math.min(18, Math.max(10, passH - 60));
        drawWrappedLightText(g, desc, px, descTop, pw, descH, McUiPalette.INK_PRIMARY);

        int divY = descTop + descH + 1;
        McGuiChrome.drawDividerHorizontal(g, px, divY, pw);

        int rowY = divY + 3;
        int availH = passY + passH - 3 - rowY;
        if (availH >= 32 && pw > 20) {
            g.enableScissor(px, rowY, px + pw, passY + passH - 3);
            try {
                int step = Math.min(11, Math.max(9, availH / 4));
                drawSkillMilestoneRow(g, px, rowY, pw, lv, 5, "Lv.5", "Rank 1 / ビルドTier1解放");
                drawSkillMilestoneRow(g, px, rowY + step, pw, lv, 10, "Lv.10", "Rank 2 / 速度+10%");
                drawSkillMilestoneRow(g, px, rowY + step * 2, pw, lv, 15, "Lv.15", "Rank 3 / 速度+15%");
                drawSkillMilestoneRow(g, px, rowY + step * 3, pw, lv, 20, "Lv.20", "Rank 4 / 覚醒★1解放");
            } finally {
                g.disableScissor();
            }
        }
    }

    private void renderSkillBuildSubTab(
            GuiGraphicsExtractor g, PetEntry sel, int bx, int by, int bw, int bh, int mouseX, int mouseY) {
        // Row 0: 3 Path Selector Cards (STRIKER / GUARDIAN / SUPPORT)
        int pathH = 24;
        int pGap = 3;
        int pathW = Math.max(40, (bw - pGap * 2) / 3);
        expirePathConfirmIfNeeded();
        for (int i = 0; i < PetBuildClientCatalog.PATHS.size(); i++) {
            PathDef pd = PetBuildClientCatalog.PATHS.get(i);
            int px = bx + i * (pathW + pGap);
            int w = i == 2 ? (bx + bw - px) : pathW;
            Rect pr = new Rect(px, by, w, pathH);
            boolean active = pd.id().equalsIgnoreCase(sel.buildPath());
            boolean armed = isPathConfirmArmed(sel, pd.id());
            boolean hov = pr.contains(mouseX, mouseY);
            int bg = active ? McUiPalette.PARCHMENT_BG : (hov ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG);
            int outline = active ? McUiPalette.TAB_ACTIVE_GOLD : (armed ? McUiPalette.INK_RED : (hov ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_OUTLINE));
            g.fill(pr.x(), pr.y(), pr.right(), pr.bottom(), bg);
            g.outline(pr.x(), pr.y(), pr.width(), pr.height(), outline);
            if (active) {
                g.fill(pr.x() + 1, pr.y() + 1, pr.x() + 3, pr.bottom() - 1, McUiPalette.TAB_ACTIVE_GOLD);
            }
            String title = armed ? "確定: " + pd.label() : pd.label();
            String sub = active ? "選択中" : ("NONE".equalsIgnoreCase(sel.buildPath()) ? "初回無料" : "切替1,000C");
            g.text(font, trim(title, w - 8), pr.x() + 5, pr.y() + 3, armed ? McUiPalette.INK_RED : McUiPalette.INK_PRIMARY, false);
            g.text(font, trim(sub, w - 8), pr.x() + 5, pr.y() + 13, active ? McUiPalette.INK_GREEN : McUiPalette.INK_SECONDARY, false);
            final String pid = pd.id();
            final String pLabel = pd.label();
            if (!sel.isSoul() && !active) {
                customClickHitboxes.add(new ClickHitbox(pr, () -> onClickBuildPath(sel, pid, pLabel)));
            }
            hoverTooltips.add(
                    new TooltipBox(
                            pr,
                            List.of(
                                    Component.literal("ビルド系統: " + pd.label()).withStyle(ChatFormatting.GOLD),
                                    Component.literal(pd.summary()).withStyle(ChatFormatting.AQUA),
                                    Component.literal(
                                                    active
                                                            ? "現在選択中の系統です"
                                                            : ("NONE".equalsIgnoreCase(sel.buildPath())
                                                                    ? "クリックで選択（初回無料）"
                                                                    : "クリックで切替（1,000 C / 2回押し確認）"))
                                            .withStyle(ChatFormatting.GRAY))));
        }

        int gridY = by + pathH + 4;
        int gridH = Math.max(40, by + bh - gridY);
        if ("NONE".equalsIgnoreCase(sel.buildPath())) {
            McGuiChrome.drawParchmentSpeechBox(g, bx, gridY, bw, gridH, bx + 20, false, false);
            drawWrappedLightText(
                    g,
                    "上の 3 系統（猛攻・守護・支援）から相棒の役割を選んでください（初回無料）。\n\nLv.5 / Lv.12 / Lv.20 / ★3 ごとに 2 択の専用パッシブノードを無料で自由に切り替えられます！",
                    bx + 8,
                    gridY + 10,
                    bw - 16,
                    gridH - 20,
                    McUiPalette.INK_PRIMARY);
            return;
        }

        int rowGap = gridH < 104 ? 2 : 3;
        int rowH = Math.max(18, (gridH - rowGap * 3) / 4);
        int badgeW = 34;
        int nodeGap = 3;
        int nodeW = Math.max(40, (bw - badgeW - nodeGap * 2) / 2);
        for (int tier = 0; tier < PetBuildClientCatalog.BUILD_TIERS; tier++) {
            int ry = gridY + tier * (rowH + rowGap);
            if (ry + rowH > by + bh + 1) break;
            boolean unlocked = PetBuildClientCatalog.isTierUnlocked(tier, sel.bondLevel(), sel.awakeningStars());
            String selectedNodeId = tier < sel.selectedNodes().size() ? sel.selectedNodes().get(tier) : "";
            String tag = PetBuildClientCatalog.tierTag(tier);
            Rect tr = new Rect(bx, ry, badgeW, rowH);
            g.fill(tr.x(), tr.y(), tr.right(), tr.bottom(), unlocked ? McUiPalette.SLOT_TILE_BG : McUiPalette.SLOT_TILE_LOCKED);
            g.outline(tr.x(), tr.y(), tr.width(), tr.height(), unlocked ? McUiPalette.SLOT_TILE_OUTLINE : McUiPalette.SLOT_TILE_LOCKED_OUTLINE);
            int tw = font.width(tag);
            g.text(
                    font,
                    tag,
                    tr.x() + Math.max(2, (badgeW - tw) / 2),
                    tr.y() + Math.max(2, (rowH - 8) / 2),
                    unlocked ? McUiPalette.INK_PRIMARY : McUiPalette.TEXT_PRIMARY,
                    false);

            List<NodeDef> pair = PetBuildClientCatalog.nodesFor(sel.buildPath(), tier);
            for (int c = 0; c < pair.size() && c < 2; c++) {
                NodeDef nd = pair.get(c);
                int nx = bx + badgeW + nodeGap + c * (nodeW + nodeGap);
                int w = c == 1 ? (bx + bw - nx) : nodeW;
                Rect nr = new Rect(nx, ry, w, rowH);
                boolean chosen = nd.id().equalsIgnoreCase(selectedNodeId);
                boolean hov = nr.contains(mouseX, mouseY);
                int bg =
                        chosen
                                ? McUiPalette.PARCHMENT_BG
                                : (!unlocked
                                        ? McUiPalette.SLOT_TILE_LOCKED
                                        : (hov ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG));
                int outline =
                        chosen
                                ? McUiPalette.TAB_ACTIVE_GOLD
                                : (!unlocked
                                        ? McUiPalette.SLOT_TILE_LOCKED_OUTLINE
                                        : (hov ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_OUTLINE));
                g.fill(nr.x(), nr.y(), nr.right(), nr.bottom(), bg);
                g.outline(nr.x(), nr.y(), nr.width(), nr.height(), outline);
                if (chosen) {
                    g.fill(nr.x() + 1, nr.y() + 1, nr.x() + 3, nr.bottom() - 1, McUiPalette.TAB_ACTIVE_GOLD);
                }
                int titleCol = !unlocked ? McUiPalette.TEXT_PRIMARY : (chosen ? McUiPalette.INK_AMBER : McUiPalette.INK_PRIMARY);
                int sumCol = !unlocked ? McUiPalette.TEXT_PRIMARY : McUiPalette.INK_SECONDARY;
                int titleY = rowH >= 22 ? nr.y() + 3 : nr.y() + Math.max(2, (rowH - 8) / 2);
                g.text(font, trim(nd.label(), w - 8), nr.x() + 5, titleY, titleCol, false);
                if (rowH >= 22) {
                    g.text(font, trim(nd.summary(), w - 8), nr.x() + 5, nr.y() + 12, sumCol, false);
                }
                if (unlocked && !sel.isSoul() && !chosen) {
                    final String nid = nd.id();
                    customClickHitboxes.add(new ClickHitbox(nr, () -> onSelectBuildNode(sel, nid)));
                }
                hoverTooltips.add(
                        new TooltipBox(
                                nr,
                                List.of(
                                        Component.literal("[" + tag + "] " + nd.label()).withStyle(ChatFormatting.GOLD),
                                        Component.literal(nd.detail()).withStyle(ChatFormatting.AQUA),
                                        Component.literal(
                                                        !unlocked
                                                                ? "未解放（条件: " + tag + " 到達）"
                                                                : (chosen ? "装着中" : "クリックで装着（無料）"))
                                                .withStyle(unlocked ? ChatFormatting.GREEN : ChatFormatting.RED))));
            }
        }
    }

    private void renderSkillAwakenSubTab(
            GuiGraphicsExtractor g, PetEntry sel, int bx, int by, int bw, int bh) {
        McGuiChrome.drawParchmentSpeechBox(g, bx, by, bw, bh, bx + 20, false, false);
        int px = bx + 6;
        int pw = Math.max(40, bw - 12);
        int stars = sel.awakeningStars();
        String balStr =
                snapshot.balanceCoins() >= 0L
                        ? PetBuildClientCatalog.formatCoins(snapshot.balanceCoins())
                        : "残高不明";
        boolean compact = bh < 130;
        g.enableScissor(bx + 1, by + 1, bx + bw - 1, by + bh - 1);
        try {
            String resRight = balStr + " · 結晶" + snapshot.reviveShards();
            int rw = font.width(resRight);
            g.text(font, trim("覚醒・限界突破 (★0→★5)", Math.max(30, pw - rw - 6)), px, by + 4, McUiPalette.INK_PRIMARY, false);
            g.text(font, resRight, px + pw - rw, by + 4, McUiPalette.INK_BLUE, false);

            // 5-Star Track
            int trackY = by + (compact ? 15 : 18);
            int trackH = compact ? 22 : 24;
            int gap = 3;
            int boxW = Math.max(36, (pw - gap * 4) / 5);
            for (int s = 1; s <= PetBuildClientCatalog.MAX_STARS; s++) {
                int sx = px + (s - 1) * (boxW + gap);
                int w = s == 5 ? (px + pw - sx) : boxW;
                boolean done = stars >= s;
                boolean next = stars + 1 == s;
                int bg = done ? McUiPalette.PARCHMENT_BG : (next ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG);
                int outline = done ? McUiPalette.TAB_ACTIVE_GOLD : (next ? McUiPalette.INK_AMBER : McUiPalette.SLOT_TILE_OUTLINE);
                g.fill(sx, trackY, sx + w, trackY + trackH, bg);
                g.outline(sx, trackY, w, trackH, outline);
                String l1 = "★" + s;
                String l2 = "Lv." + PetBuildClientCatalog.maxLevelForStars(s);
                g.text(font, l1, sx + Math.max(2, (w - font.width(l1)) / 2), trackY + (compact ? 2 : 3), done ? McUiPalette.INK_AMBER : McUiPalette.INK_PRIMARY, false);
                g.text(font, l2, sx + Math.max(2, (w - font.width(l2)) / 2), trackY + (compact ? 12 : 13), done ? McUiPalette.INK_GREEN : McUiPalette.INK_SECONDARY, false);
            }

            int divY = trackY + trackH + (compact ? 3 : 4);
            McGuiChrome.drawDividerHorizontal(g, px, divY, pw);
            int iy = divY + (compact ? 4 : 5);
            int step = compact ? 11 : 14;
            g.text(
                    font,
                    trim("現在: ★" + stars + "（上限 Lv." + sel.maxBondLevel() + " / 全ステ +" + (stars * 10) + "% / アクセ" + PetBuildClientCatalog.accessorySlotsUnlocked(stars) + "枠）", pw),
                    px,
                    iy,
                    McUiPalette.INK_PRIMARY,
                    false);
            if (stars < PetBuildClientCatalog.MAX_STARS) {
                int nextStar = stars + 1;
                int reqLv = PetBuildClientCatalog.maxLevelForStars(stars);
                long reqCoins = PetBuildClientCatalog.awakenCostCoins(nextStar);
                int reqShards = PetBuildClientCatalog.awakenCostShards(nextStar);
                boolean lvOk = sel.bondLevel() >= reqLv;
                boolean shardOk = snapshot.reviveShards() >= reqShards;
                boolean coinOk = snapshot.balanceCoins() < 0L || snapshot.balanceCoins() >= reqCoins;
                g.text(
                        font,
                        trim("次段階 ★" + nextStar + ": 上限 Lv." + PetBuildClientCatalog.maxLevelForStars(nextStar) + " / 全ステ +" + (nextStar * 10) + "%", pw),
                        px,
                        iy + step,
                        McUiPalette.INK_AMBER,
                        false);
                g.text(
                        font,
                        trim("条件: 絆 Lv." + reqLv + " 到達（現在 Lv." + sel.bondLevel() + "）", pw),
                        px,
                        iy + step * 2,
                        lvOk ? McUiPalette.INK_GREEN : McUiPalette.INK_RED,
                        false);
                g.text(
                        font,
                        trim("必要費用: " + PetBuildClientCatalog.formatCoins(reqCoins) + " + 魂の結晶 ×" + reqShards, pw),
                        px,
                        iy + step * 3,
                        (shardOk && coinOk) ? McUiPalette.INK_GREEN : McUiPalette.INK_RED,
                        false);
                String unlockNote =
                        nextStar == 3
                                ? "★3 特典: アクセサリ枠2 & ビルド Tier 4 解放！"
                                : (nextStar == 5
                                        ? "★5 特典: 上限 Lv.50 & 星オーラパーティクル解放！"
                                        : "★3 でアクセ2枠＆Tier4解放 / ★5 で星オーラ解放");
                g.text(font, trim(unlockNote, pw), px, iy + step * 4 + (compact ? 1 : 2), McUiPalette.INK_BLUE, false);
            } else {
                g.text(font, "★5 最大覚醒に到達済みです！", px, iy + step + 2, McUiPalette.INK_GREEN, false);
                g.text(font, trim("上限 Lv.50 · 全ステ +50% · アクセ2枠 · 星オーラ解放済み", pw), px, iy + step * 2 + 4, McUiPalette.INK_AMBER, false);
            }
        } finally {
            g.disableScissor();
        }
    }

    private void renderSkillAccessorySubTab(
            GuiGraphicsExtractor g, PetEntry sel, int bx, int by, int bw, int bh, int mouseX, int mouseY) {
        int unlockedSlots = PetBuildClientCatalog.accessorySlotsUnlocked(sel.awakeningStars());
        String leftHead = "装着枠: " + sel.equippedAccessories().size() + "/" + unlockedSlots + (unlockedSlots < 2 ? " (★3で2枠)" : " (最大)");
        String rightHead = snapshot.balanceCoins() >= 0L ? PetBuildClientCatalog.formatCoins(snapshot.balanceCoins()) : "";
        int pillW = rightHead.isEmpty() ? 0 : Math.min(96, font.width(rightHead) + 8);
        g.text(font, trim(leftHead, Math.max(40, bw - pillW - 8)), bx + 2, by + 2, McUiPalette.INK_PRIMARY, false);
        if (!rightHead.isEmpty()) {
            drawMiniStatusPill(g, rightHead, bx + bw - pillW - 1, by + 1, pillW, 11, McUiPalette.DARK_GOLD);
        }

        int gridY = by + 14;
        int gridH = Math.max(40, by + bh - gridY);
        int colGap = 4;
        int rowGap = gridH < 104 ? 2 : 3;
        int colW = Math.max(60, (bw - colGap) / 2);
        int rowH = Math.max(18, (gridH - rowGap * 3) / 4);
        List<AccessoryDef> accs = PetBuildClientCatalog.ACCESSORIES;
        for (int i = 0; i < accs.size(); i++) {
            AccessoryDef acc = accs.get(i);
            int col = i % 2;
            int row = i / 2;
            int ax = bx + col * (colW + colGap);
            int ay = gridY + row * (rowH + rowGap);
            if (ay + rowH > by + bh + 1) break;
            int w = col == 1 ? (bx + bw - ax) : colW;
            Rect ar = new Rect(ax, ay, w, rowH);
            boolean equipped = containsIgnoreCase(sel.equippedAccessories(), acc.id());
            boolean owned = equipped || containsIgnoreCase(sel.ownedAccessories(), acc.id());
            boolean hov = ar.contains(mouseX, mouseY);
            int bg = equipped ? McUiPalette.PARCHMENT_BG : (hov ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG);
            int outline = equipped ? McUiPalette.TAB_ACTIVE_GOLD : (hov ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_OUTLINE);
            g.fill(ar.x(), ar.y(), ar.right(), ar.bottom(), bg);
            g.outline(ar.x(), ar.y(), ar.width(), ar.height(), outline);
            if (equipped) {
                g.fill(ar.x() + 1, ar.y() + 1, ar.x() + 3, ar.bottom() - 1, McUiPalette.TAB_ACTIVE_GOLD);
            }
            drawScaledItem(g, resolveItemStack(acc.iconMaterial()), ar.x() + 4, ar.y() + Math.max(2, (rowH - 13) / 2), 0.78f);
            int tx = ar.x() + 19;
            String tag = equipped ? "装着中" : (owned ? "所持" : formatCompactCoins(acc.costCoins()));
            int tagW = font.width(tag);
            int tagCol = equipped ? McUiPalette.INK_GREEN : (owned ? McUiPalette.INK_BLUE : McUiPalette.INK_PRIMARY);
            int titleY = rowH >= 22 ? ar.y() + 3 : ar.y() + Math.max(2, (rowH - 8) / 2);
            g.text(font, trim(acc.label(), Math.max(20, ar.right() - 4 - tagW - tx - 2)), tx, titleY, McUiPalette.INK_PRIMARY, false);
            g.text(font, tag, ar.right() - 4 - tagW, titleY, tagCol, false);
            if (rowH >= 22) {
                g.text(font, trim(acc.summary(), Math.max(20, ar.right() - 4 - tx)), tx, ar.y() + 12, McUiPalette.INK_SECONDARY, false);
            }
            if (!sel.isSoul()) {
                final AccessoryDef clickedAcc = acc;
                final boolean isEq = equipped;
                final boolean isOwn = owned;
                customClickHitboxes.add(new ClickHitbox(ar, () -> onClickAccessory(sel, clickedAcc, isOwn, isEq)));
            }
            hoverTooltips.add(
                    new TooltipBox(
                            ar,
                            List.of(
                                    Component.literal(acc.label()).withStyle(ChatFormatting.GOLD),
                                    Component.literal(acc.detail()).withStyle(ChatFormatting.AQUA),
                                    Component.literal(
                                                    equipped
                                                            ? "クリックで外す"
                                                            : (owned
                                                                    ? "クリックで装着（枠 " + sel.equippedAccessories().size() + "/" + unlockedSlots + "）"
                                                                    : "価格: " + PetBuildClientCatalog.formatCoins(acc.costCoins()) + "（クリックで購入）"))
                                            .withStyle(equipped ? ChatFormatting.YELLOW : ChatFormatting.GREEN))));
        }
    }

    private static boolean containsIgnoreCase(List<String> list, String target) {
        if (list == null || target == null) return false;
        for (String s : list) {
            if (target.equalsIgnoreCase(s)) return true;
        }
        return false;
    }

    private void drawSkillMilestoneRow(
            GuiGraphicsExtractor g, int x, int y, int w, int bondLevel, int reqLv, String lvText, String desc) {
        boolean unlocked = bondLevel >= reqLv;
        int badgeCol = unlocked ? McUiPalette.INK_GREEN : McUiPalette.TEXT_SECONDARY;
        int textCol = unlocked ? McUiPalette.INK_PRIMARY : McUiPalette.TEXT_SECONDARY;
        String badgeText = unlocked ? "[解放済]" : "[未解放]";
        int badgeX = x + 30;
        int descX = badgeX + 37;
        g.text(font, lvText, x, y, unlocked ? McUiPalette.INK_AMBER : McUiPalette.TEXT_SECONDARY, false);
        g.text(font, badgeText, badgeX, y, badgeCol, false);
        g.text(font, trim(desc, Math.max(20, x + w - descX)), descX, y, textCol, false);
    }

    private void drawSkillLv20MilestoneRow(
            GuiGraphicsExtractor g, int x, int y, int w, int maxBottom, int bondLevel) {
        boolean unlocked = bondLevel >= 20;
        int badgeCol = unlocked ? McUiPalette.INK_GREEN : McUiPalette.TEXT_SECONDARY;
        int textCol = unlocked ? McUiPalette.INK_PRIMARY : McUiPalette.TEXT_SECONDARY;
        String badgeText = unlocked ? "[解放済]" : "[未解放]";
        int badgeX = x + 30;
        int descX = badgeX + 37;
        int descMaxW = Math.max(20, x + w - descX);
        String fullDesc = "パッシブ Rank 4 (MAX) / HP+150% 攻撃+100% 速度+20%";
        g.text(font, "Lv.20", x, y, unlocked ? McUiPalette.INK_AMBER : McUiPalette.TEXT_SECONDARY, false);
        g.text(font, badgeText, badgeX, y, badgeCol, false);
        if (font.width(fullDesc) <= descMaxW || y + 19 > maxBottom) {
            g.text(font, trim(fullDesc, descMaxW), descX, y, textCol, false);
        } else {
            g.text(font, trim("パッシブ Rank 4 (MAX)", descMaxW), descX, y, textCol, false);
            g.text(font, trim("HP+150% 攻撃+100% 速度+20%", descMaxW), descX, y + 10, textCol, false);
        }
    }

    private void renderSoulTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect cw = layout.contentWell();
        McGuiChrome.drawInsetWell(g, cw.x(), cw.y(), cw.width(), cw.height(), McUiPalette.WELL_BG);
        List<PetEntry> souls = snapshot.soulPets();
        if (souls.isEmpty()) {
            int bx = cw.x() + 6;
            int by = cw.y() + 6;
            int bw = cw.width() - 12;
            int bh = cw.height() - 12;
            McGuiChrome.drawParchmentSpeechBox(g, bx, by, bw, bh, bx + 20, false, false);
            g.text(
                    font,
                    "魂の控え（Soul Sanctuary）",
                    bx + 8,
                    by + 8,
                    McUiPalette.INK_AMBER,
                    false);
            drawWrappedLightText(
                    g,
                    "現在、魂の控えに保管されているペットはいません。\n\n同行中のペットが倒れると、ペット本体（種族・名前・絆Lv/XP・行動設定）と消滅呪い以外の装備が自動的にここへ保護されます。\n\n「魂の結晶」×1 を使っていつでも蘇生でき、蘇生せずに装備だけ無料で回収することもできます。",
                    bx + 8,
                    by + 22,
                    bw - 16,
                    bh - 44,
                    McUiPalette.INK_PRIMARY);
            g.text(
                    font,
                    "所持中の魂の結晶: " + snapshot.reviveShards() + "個",
                    bx + 8,
                    by + bh - 16,
                    snapshot.reviveShards() > 0 ? McUiPalette.INK_BLUE : McUiPalette.INK_RED,
                    false);
            return;
        }

        int maxScroll = Math.max(0, souls.size() - SOUL_VISIBLE_SLOTS);
        soulListScroll = Math.max(0, Math.min(soulListScroll, maxScroll));

        PetEntry activeSoul = activeSoulPet();
        String activeId = activeSoul == null ? "" : activeSoul.id();

        // Top SOUL roster rows (dynamic 1..3 rows so there is zero empty gap above the detail card)
        int listX = cw.x() + 4;
        int listY = cw.y() + 4;
        int listW = cw.width() - 8;
        int rowH = 22;
        int rowGap = 2;
        int shown = Math.min(SOUL_VISIBLE_SLOTS, souls.size() - soulListScroll);
        for (int i = 0; i < shown; i++) {
            PetEntry soul = souls.get(soulListScroll + i);
            int ry = listY + i * (rowH + rowGap);
            Rect rr = new Rect(listX, ry, listW, rowH);
            boolean isSel = soul.id().equalsIgnoreCase(activeId);
            boolean hovered = rr.contains(mouseX, mouseY);
            int bg =
                    isSel
                            ? McUiPalette.PARCHMENT_BG
                            : (hovered ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG);
            int outline =
                    isSel
                            ? McUiPalette.PARCHMENT_BORDER
                            : (hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_OUTLINE);
            g.fill(rr.x(), rr.y(), rr.right(), rr.bottom(), bg);
            g.outline(rr.x(), rr.y(), rr.width(), rr.height(), outline);
            g.fill(
                    rr.x() + 1,
                    rr.y() + 1,
                    rr.x() + 3,
                    rr.bottom() - 1,
                    isSel ? McUiPalette.TAB_ACTIVE_GOLD : McUiPalette.INK_RED);

            soulRowHitboxes.add(new PetRowHitbox(rr, soul));
            drawScaledItem(g, resolvePetIcon(soul), rr.x() + 5, rr.y() + 4, 0.85f);

            int gearCnt = occupiedGearCount(soul);
            String rightMeta = "Lv." + Math.max(1, soul.bondLevel()) + " · 装備" + gearCnt + "個";
            int rmW = font.width(rightMeta);
            String sName = nonEmpty(soul.name(), soul.speciesLabel()) + " (" + soul.speciesLabel() + ")";
            int tx = rr.x() + 22;
            int maxNameW = Math.max(24, rr.right() - 5 - rmW - tx - 4);
            int textY = rr.y() + Math.max(2, (rowH - 8) / 2);
            g.text(
                    font,
                    trim(sName, maxNameW),
                    tx,
                    textY,
                    McUiPalette.INK_PRIMARY,
                    false);
            g.text(
                    font,
                    rightMeta,
                    rr.right() - 5 - rmW,
                    textY,
                    McUiPalette.INK_RED,
                    false);
        }

        // Bottom selected SOUL pet details parchment card (starts directly under shown rows)
        int detY = listY + Math.max(1, shown) * (rowH + rowGap) + 2;
        int detH = Math.max(44, cw.bottom() - 4 - detY);
        McGuiChrome.drawParchmentSpeechBox(g, listX, detY, listW, detH, listX + 20, false, false);
        if (activeSoul == null) {
            return;
        }

        int px = listX + 6;
        int pw = Math.max(40, listW - 12);
        String shardRight = "魂の結晶: " + snapshot.reviveShards() + "個";
        int srW = font.width(shardRight);
        g.text(
                font,
                trim("保管中の装備・蘇生詳細", Math.max(30, pw - srW - 6)),
                px,
                detY + 5,
                McUiPalette.INK_AMBER,
                false);
        g.text(
                font,
                shardRight,
                px + pw - srW,
                detY + 5,
                snapshot.reviveShards() > 0 ? McUiPalette.INK_BLUE : McUiPalette.INK_RED,
                false);

        McGuiChrome.drawDividerHorizontal(g, px, detY + 16, pw);

        // Saved gear 4 slots (18x18)
        int slotRowY = detY + 21;
        for (int i = 0; i < PetLayoutMath.GEAR_SLOT_COUNT; i++) {
            int sx = px + i * 21;
            GearSlotEntry gear = activeSoul.gearSlot(GEAR_SLOTS[i]);
            boolean locked = PetSnapshot.SLOT_WEAPON.equals(GEAR_SLOTS[i]) && !activeSoul.canHoldWeapon();
            boolean hov = mouseX >= sx && mouseX < sx + 18 && mouseY >= slotRowY && mouseY < slotRowY + 18;
            McGuiChrome.drawVanillaItemSlot(g, sx, slotRowY, hov && !locked, locked);
            if (gear.occupied()) {
                g.item(resolveItemStack(gear.material()), sx + 1, slotRowY + 1);
            }
            McGuiChrome.drawVanillaItemSlotOverlay(g, sx, slotRowY, hov && !locked);
            hoverTooltips.add(
                    new TooltipBox(
                            new Rect(sx, slotRowY, 18, 18),
                            buildGearSlotTooltip(GEAR_SLOT_LABELS[i], gear, locked, true)));
        }

        int gearDescX = px + 4 * 21 + 6;
        int gearDescW = Math.max(24, px + pw - gearDescX);
        int savedCount = occupiedGearCount(activeSoul);
        g.text(
                font,
                trim("保管装備: " + savedCount + " / 4枠", gearDescW),
                gearDescX,
                slotRowY,
                McUiPalette.INK_PRIMARY,
                false);
        g.text(
                font,
                trim("装備だけ無料回収も可", gearDescW),
                gearDescX,
                slotRowY + 10,
                McUiPalette.INK_SECONDARY,
                false);

        McGuiChrome.drawDividerHorizontal(g, px, detY + 43, pw);

        int infoY = detY + 48;
        String soulBondLine =
                "絆補正: 最大HP+"
                        + activeSoul.bondHpPct()
                        + "% / 攻撃+"
                        + activeSoul.bondAtkPct()
                        + "% / 移動速度+"
                        + activeSoul.bondSpeedPct()
                        + "%";
        g.text(font, trim(soulBondLine, pw), px, infoY, McUiPalette.INK_PRIMARY, false);

        String soulLocLine =
                "保護場所: "
                        + nonEmpty(activeSoul.worldName(), "world")
                        + " ("
                        + activeSoul.x()
                        + ", "
                        + activeSoul.y()
                        + ", "
                        + activeSoul.z()
                        + ")";
        if (infoY + 22 <= detY + detH - 14) {
            g.text(font, trim(soulLocLine, pw), px, infoY + 12, McUiPalette.INK_SECONDARY, false);
        }
        if (detH >= 96 && infoY + 36 <= detY + detH - 16) {
            g.text(
                    font,
                    trim("蘇生で絆Lv・行動設定・保管装備をすべて復元します", pw),
                    px,
                    infoY + 25,
                    McUiPalette.INK_SECONDARY,
                    false);
        }

        int noteY = Math.max(infoY + 23, detY + detH - 14);
        if (isReleaseArmed(activeSoul)) {
            long remSec = Math.max(1L, (releaseConfirmExpiresAtMs - System.currentTimeMillis() + 999L) / 1000L);
            g.text(
                    font,
                    trim("⚠ もう一度「確定: 手放す」を押すと完全消去（残" + remSec + "秒）", pw),
                    px,
                    noteY,
                    McUiPalette.INK_RED,
                    false);
        } else if (snapshot.reviveCooldownSec() > 0) {
            g.text(
                    font,
                    trim("蘇生クールダウン中: 残 " + snapshot.reviveCooldownSec() + "秒", pw),
                    px,
                    noteY,
                    McUiPalette.INK_RED,
                    false);
        } else if (snapshot.reviveShards() <= 0) {
            g.text(
                    font,
                    trim("魂の結晶が不足（敵モブ3%・ボス100%でドロップ）", pw),
                    px,
                    noteY,
                    McUiPalette.INK_AMBER,
                    false);
        } else {
            g.text(
                    font,
                    trim("魂の結晶×1 で絆Lv・設定・装備を保ったまま蘇生できます", pw),
                    px,
                    noteY,
                    McUiPalette.INK_GREEN,
                    false);
        }
    }

    private void renderNoticeBar(GuiGraphicsExtractor g) {
        Rect nb = layout.noticeBar();
        String msg = !localFeedback.isBlank() ? localFeedback : snapshot.notice();
        int col;
        if (msg.isBlank()) {
            msg = "左の一覧でペット切替 · 上タブで詳細表示 · ESCで閉じる";
            col = McUiPalette.INK_SECONDARY;
        } else if (msg.contains("失敗")
                || msg.contains("クールダウン")
                || msg.contains("ありません")
                || msg.contains("できません")
                || msg.contains("不足")
                || msg.contains("不可")
                || msg.contains("無効")
                || msg.contains("対象外")
                || msg.contains("見つかりません")
                || msg.contains("上限")
                || msg.contains("必要")
                || msg.contains("確認")) {
            col = McUiPalette.INK_RED;
        } else if (msg.contains("完了")
                || msg.contains("蘇生")
                || msg.contains("回収")
                || msg.contains("しました")
                || msg.contains("ON")) {
            col = McUiPalette.INK_GREEN;
        } else {
            col = McUiPalette.INK_AMBER;
        }
        g.text(
                font,
                trim(msg, Math.max(20, nb.width() - 4)),
                nb.x() + 2,
                nb.y() + Math.max(1, (nb.height() - 8) / 2),
                col,
                false);
    }

    private void drawActiveBehaviorHighlight(GuiGraphicsExtractor g, PetEntry sel) {
        String activeBeh = sel.behavior();
        for (int i = 0; i < PetLayoutMath.BEHAVIOR_COUNT; i++) {
            if (BEHAVIOR_IDS[i].equals(activeBeh) && behaviorButtons[i] != null && behaviorButtons[i].visible) {
                Button b = behaviorButtons[i];
                g.outline(b.getX() - 1, b.getY() - 1, b.getWidth() + 2, b.getHeight() + 2, McUiPalette.CARD_OUTLINE_HOVER);
                g.fill(
                        b.getX() + 1,
                        b.getY() + b.getHeight() - 2,
                        b.getX() + b.getWidth() - 1,
                        b.getY() + b.getHeight(),
                        McUiPalette.TAB_ACTIVE_GOLD);
                break;
            }
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (transitioningOut) {
            return false;
        }
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT || layout == null || snapshot == null) {
            return false;
        }
        double mx = event.x();
        double my = event.y();
        for (PetRowHitbox hb : petRowHitboxes) {
            if (hb.rect().contains(mx, my)) {
                selectPet(hb.pet().id());
                return true;
            }
        }
        for (PetRowHitbox hb : soulRowHitboxes) {
            if (hb.rect().contains(mx, my)) {
                selectPet(hb.pet().id());
                return true;
            }
        }
        for (ClickHitbox hb : customClickHitboxes) {
            if (hb.rect().contains(mx, my)) {
                hb.onClick().run();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (layout != null && snapshot != null) {
            if (layout.petListWell().contains(mouseX, mouseY)) {
                int max = Math.max(0, snapshot.pets().size() - LEFT_VISIBLE_SLOTS);
                if (scrollY < 0 && petListScroll < max) {
                    petListScroll++;
                } else if (scrollY > 0 && petListScroll > 0) {
                    petListScroll--;
                }
                return true;
            }
            if (PetSnapshot.TAB_SOUL.equals(snapshot.tab())
                    && layout.contentWell().contains(mouseX, mouseY)) {
                int max = Math.max(0, snapshot.soulPets().size() - SOUL_VISIBLE_SLOTS);
                if (scrollY < 0 && soulListScroll < max) {
                    soulListScroll++;
                } else if (scrollY > 0 && soulListScroll > 0) {
                    soulListScroll--;
                }
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        notifyServerCloseOnce();
        if (minecraft != null) {
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        notifyServerCloseOnce();
        super.removed();
    }

    private void notifyServerCloseOnce() {
        if (!closeNotified) {
            closeNotified = true;
            long gen = snapshot == null ? 0L : snapshot.generation();
            PetNetworking.close(gen);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ======================== Actions ========================

    private void selectPet(String petId) {
        if (transitioningOut || petId == null || petId.isBlank()) {
            return;
        }
        localFeedback = "";
        clearReleaseConfirm();
        clearPathConfirm();
        PetNetworking.selectPet(petId, generation());
    }

    private void switchTab(String tab) {
        if (transitioningOut) {
            return;
        }
        localFeedback = "";
        clearReleaseConfirm();
        clearPathConfirm();
        PetNetworking.setTab(tab, generation());
    }

    private void onToggleHud() {
        if (transitioningOut) {
            return;
        }
        boolean next = !isEffectiveHudOn();
        PetClientState.get().setHudLocallyEnabled(next);
        localFeedback = next ? "ミニHUD表示: ON" : "ミニHUD表示: OFF";
        PetNetworking.toggleHud(next, generation());
        syncWidgets();
    }

    private void onSetBehavior(String behavior) {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return;
        }
        localFeedback = "";
        PetNetworking.setBehavior(sel.id(), behavior, generation());
    }

    private void onCallPet() {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return;
        }
        localFeedback = "";
        PetNetworking.callPet(sel.id(), generation());
    }

    private void onToggleSit() {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul() || !isSitSupported(sel)) {
            return;
        }
        localFeedback = "";
        PetNetworking.toggleSit(sel.id(), generation());
    }

    private void onCarryPet() {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return;
        }
        localFeedback = "";
        PetNetworking.carry(sel.id(), generation());
    }

    private void onBackpackPet() {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul() || !sel.backpackEligible()) {
            return;
        }
        localFeedback = "";
        PetNetworking.backpack(sel.id(), generation());
    }

    private void onDismountPet() {
        if (transitioningOut) {
            return;
        }
        localFeedback = "";
        PetNetworking.dismount(generation());
    }

    private void onFeedTreat() {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return;
        }
        localFeedback = "";
        PetNetworking.feedTreat(sel.id(), generation());
    }

    private void onPetPetting() {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return;
        }
        localFeedback = "";
        PetNetworking.petPetting(sel.id(), generation());
    }

    private void onToggleArchivePet() {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return;
        }
        localFeedback = "";
        if (sel.archived()) {
            PetNetworking.unarchivePet(sel.id(), generation());
        } else {
            PetNetworking.archivePet(sel.id(), generation());
        }
    }

    private void onToggleArchivedView() {
        if (transitioningOut) {
            return;
        }
        petListScroll = 0;
        clearPathConfirm();
        localFeedback = "";
        PetNetworking.toggleArchivedView(generation());
    }

    private void onAwakenPet() {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return;
        }
        localFeedback = "";
        PetNetworking.awakenPet(sel.id(), generation());
    }

    private void onClickBuildPath(PetEntry sel, String pathId, String pathLabel) {
        if (transitioningOut || sel == null || sel.isSoul()) {
            return;
        }
        if (!"NONE".equalsIgnoreCase(sel.buildPath())) {
            if (!isPathConfirmArmed(sel, pathId)) {
                pathConfirmId = pathId;
                pathConfirmPetId = sel.id();
                pathConfirmExpiresAtMs = System.currentTimeMillis() + RELEASE_CONFIRM_WINDOW_MS;
                localFeedback = "確認: 5秒以内にもう一度「" + pathLabel + "」を押すと 1,000 C で系統切替します";
                return;
            }
            clearPathConfirm();
        }
        localFeedback = "";
        PetNetworking.setBuildPath(sel.id(), pathId, generation());
    }

    private void onSelectBuildNode(PetEntry sel, String nodeId) {
        if (transitioningOut || sel == null || sel.isSoul()) {
            return;
        }
        localFeedback = "";
        PetNetworking.selectBuildNode(sel.id(), nodeId, generation());
    }

    private void onClickAccessory(PetEntry sel, AccessoryDef acc, boolean owned, boolean equipped) {
        if (transitioningOut || sel == null || sel.isSoul() || acc == null) {
            return;
        }
        localFeedback = "";
        if (equipped) {
            PetNetworking.unequipAccessory(sel.id(), acc.id(), generation());
        } else if (owned) {
            PetNetworking.equipAccessory(sel.id(), acc.id(), generation());
        } else {
            PetNetworking.buyAccessory(sel.id(), acc.id(), generation());
        }
    }

    private List<Component> pettingTooltip() {
        PetEntry sel = snapshot == null ? null : snapshot.selectedPet();
        List<Component> tip = new ArrayList<>();
        tip.add(Component.literal("♥ ナデナデ（ご機嫌バフ5分）").withStyle(ChatFormatting.LIGHT_PURPLE));
        tip.add(Component.literal("攻撃＆種族パッシブ +10% / HP自然回復 / 絆XP +15").withStyle(ChatFormatting.GRAY));
        tip.add(Component.literal("ワールドで素手右クリック長押しすると両手わしゃわしゃ！").withStyle(ChatFormatting.AQUA));
        if (sel != null && sel.petCooldownSec() > 0) {
            tip.add(Component.literal("次XP獲得まであと " + sel.petCooldownSec() + "秒（ご機嫌更新は常時可）").withStyle(ChatFormatting.YELLOW));
        }
        return tip;
    }

    private List<Component> archiveTooltip() {
        PetEntry sel = snapshot == null ? null : snapshot.selectedPet();
        if (sel != null && sel.archived()) {
            return List.of(
                    Component.literal("一覧に再表示する").withStyle(ChatFormatting.GREEN),
                    Component.literal("このペットを活動一覧とミニHUDに戻します").withStyle(ChatFormatting.GRAY));
        }
        return List.of(
                Component.literal("一覧から非表示にする（データ保持）").withStyle(ChatFormatting.AQUA),
                Component.literal("実体・装備・絆・覚醒・ビルドは全て消えずに残ります").withStyle(ChatFormatting.GRAY),
                Component.literal("「非表示一覧」や Shift+素手右クリックでいつでも復帰可能").withStyle(ChatFormatting.GRAY));
    }

    private List<Component> archivedListTooltip() {
        if (snapshot != null && snapshot.showArchived()) {
            return List.of(Component.literal("活動中のペット一覧へ戻ります").withStyle(ChatFormatting.GOLD));
        }
        return List.of(
                Component.literal("非表示にしたペット一覧を表示").withStyle(ChatFormatting.AQUA),
                Component.literal("ワンクリックで活動一覧へ戻せます").withStyle(ChatFormatting.GRAY));
    }

    private List<Component> awakenTooltip() {
        PetEntry sel = snapshot == null ? null : snapshot.selectedPet();
        if (sel == null || sel.awakeningStars() >= PetBuildClientCatalog.MAX_STARS) {
            return List.of(Component.literal("★5 最大覚醒済み").withStyle(ChatFormatting.GOLD));
        }
        int next = sel.awakeningStars() + 1;
        return List.of(
                Component.literal("★" + next + " へ覚醒（上限 Lv." + PetBuildClientCatalog.maxLevelForStars(next) + "）").withStyle(ChatFormatting.GOLD),
                Component.literal("費用: " + PetBuildClientCatalog.formatCoins(PetBuildClientCatalog.awakenCostCoins(next))
                        + " + 魂の結晶 ×" + PetBuildClientCatalog.awakenCostShards(next)).withStyle(ChatFormatting.AQUA));
    }

    private void onOpenGear() {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return;
        }
        transitioningOut = true;
        localFeedback = "";
        syncWidgets();
        PetNetworking.openGear(sel.id(), generation());
    }

    private void onSwitchClassic() {
        if (transitioningOut) {
            return;
        }
        transitioningOut = true;
        localFeedback = "";
        syncWidgets();
        PetNetworking.switchClassic(generation());
    }

    private void onReviveSoulPet() {
        if (transitioningOut) {
            return;
        }
        PetEntry soul = activeSoulPet();
        if (soul == null || snapshot.reviveShards() <= 0 || snapshot.reviveCooldownSec() > 0) {
            return;
        }
        clearReleaseConfirm();
        localFeedback = "";
        PetNetworking.revivePet(soul.id(), generation());
    }

    private void onReclaimSoulGear() {
        if (transitioningOut) {
            return;
        }
        PetEntry soul = activeSoulPet();
        if (soul == null || occupiedGearCount(soul) <= 0) {
            return;
        }
        clearReleaseConfirm();
        localFeedback = "";
        PetNetworking.reclaimSoulGear(soul.id(), generation());
    }

    private void onReleaseSoulPet() {
        if (transitioningOut) {
            return;
        }
        PetEntry soul = activeSoulPet();
        if (soul == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (isReleaseArmed(soul)) {
            clearReleaseConfirm();
            localFeedback = "";
            PetNetworking.releasePet(soul.id(), generation());
            return;
        }
        releaseConfirmPetId = soul.id();
        releaseConfirmExpiresAtMs = now + RELEASE_CONFIRM_WINDOW_MS;
        localFeedback = "確認: 5秒以内にもう一度押すと「" + nonEmpty(soul.name(), soul.speciesLabel()) + "」を手放します";
        syncWidgets();
    }

    // ======================== Tooltips ========================

    private List<Component> findHoveredWidgetTooltip(int mouseX, int mouseY) {
        for (var child : children()) {
            if (child instanceof PetStoneButton btn && btn.visible && btn.isMouseOver(mouseX, mouseY)) {
                List<Component> lines = btn.tooltipLines();
                if (lines != null && !lines.isEmpty()) {
                    return lines;
                }
            }
        }
        return null;
    }

    private List<Component> findCustomTooltip(int mouseX, int mouseY) {
        if (testHoveredGearIdx != null && PetSnapshot.TAB_GEAR.equals(snapshot.tab())) {
            int idx = Math.max(0, Math.min(PetLayoutMath.GEAR_SLOT_COUNT - 1, testHoveredGearIdx));
            PetEntry sel = snapshot.selectedPet();
            if (sel != null) {
                GearSlotEntry gear = sel.gearSlot(GEAR_SLOTS[idx]);
                boolean locked = PetSnapshot.SLOT_WEAPON.equals(GEAR_SLOTS[idx]) && !sel.canHoldWeapon();
                return buildGearSlotTooltip(GEAR_SLOT_LABELS[idx], gear, locked, false);
            }
        }
        for (int i = hoverTooltips.size() - 1; i >= 0; i--) {
            TooltipBox box = hoverTooltips.get(i);
            if (box.rect().contains(mouseX, mouseY)) {
                return box.lines();
            }
        }
        return null;
    }

    private List<Component> buildPetRowTooltip(PetEntry pet) {
        List<Component> tip = new ArrayList<>();
        tip.add(
                Component.literal(
                                nonEmpty(pet.name(), pet.speciesLabel())
                                        + " ("
                                        + pet.speciesLabel()
                                        + ")")
                        .withStyle(ChatFormatting.GOLD));
        tip.add(
                Component.literal(
                                "状態: "
                                        + nonEmpty(pet.statusLabel(), compactStatusText(pet))
                                        + " / 行動: "
                                        + nonEmpty(pet.behaviorLabel(), behaviorLabelOf(pet.behavior())))
                        .withStyle(ChatFormatting.WHITE));
        if (!pet.isSoul()) {
            tip.add(
                    Component.literal(
                                    "HP: "
                                            + PetLayoutMath.formatHp(pet.hp(), pet.maxHp())
                                            + " / 絆 Lv."
                                            + Math.max(1, pet.bondLevel()))
                            .withStyle(ChatFormatting.GREEN));
            tip.add(
                    Component.literal(
                                    "場所: "
                                            + nonEmpty(pet.worldName(), "world")
                                            + " ("
                                            + pet.x()
                                            + ", "
                                            + pet.y()
                                            + ", "
                                            + pet.z()
                                            + ")")
                            .withStyle(ChatFormatting.GRAY));
        } else {
            tip.add(
                    Component.literal("魂の控えで保護中（保管装備: " + occupiedGearCount(pet) + "個）")
                            .withStyle(ChatFormatting.RED));
        }
        return tip;
    }

    private List<Component> buildGearSlotTooltip(
            String slotLabel, GearSlotEntry gear, boolean locked, boolean soulMode) {
        List<Component> tip = new ArrayList<>();
        if (locked) {
            tip.add(Component.literal(slotLabel + "スロット（使用不可）").withStyle(ChatFormatting.RED));
            tip.add(Component.literal("武器を装備できるのは狼・狐・猫・ウーパールーパーのみです").withStyle(ChatFormatting.GRAY));
            return tip;
        }
        if (!gear.occupied()) {
            if (soulMode) {
                tip.add(Component.literal(slotLabel + "スロット: 保管装備なし（魂の控え中）").withStyle(ChatFormatting.YELLOW));
                tip.add(Component.literal("蘇生後に装備画面から着脱できます").withStyle(ChatFormatting.GRAY));
            } else {
                tip.add(Component.literal(slotLabel + "スロット（空き）").withStyle(ChatFormatting.YELLOW));
                tip.add(Component.literal("下の「装備画面を開いて着脱」ボタンから装備できます").withStyle(ChatFormatting.GRAY));
            }
            return tip;
        }
        tip.add(
                Component.literal("["+ slotLabel + "] " + nonEmpty(gear.displayName(), gear.material()))
                        .withStyle(ChatFormatting.GOLD));
        if (!gear.material().isBlank()) {
            tip.add(Component.literal(gear.material()).withStyle(ChatFormatting.DARK_GRAY));
        }
        if (!gear.summary().isBlank()) {
            tip.add(Component.literal(gear.summary()).withStyle(ChatFormatting.WHITE));
        }
        if (!gear.affixLine().isBlank()) {
            tip.add(Component.literal(gear.affixLine()).withStyle(ChatFormatting.AQUA));
        }
        return tip;
    }

    private List<Component> behaviorTooltip(String behId, String label) {
        String desc =
                switch (behId) {
                    case PetSnapshot.BEHAVIOR_AGGRESSIVE -> "周囲の敵対モブへ積極的に攻撃します";
                    case PetSnapshot.BEHAVIOR_PASSIVE -> "戦闘を行わず安全に追従します";
                    case PetSnapshot.BEHAVIOR_STAY -> "その場に待機して戦闘・移動を控えます";
                    default -> "飼い主の攻撃や反撃に合わせて応戦します（既定）";
                };
        PetEntry sel = snapshot.selectedPet();
        if (sel == null) {
            return List.of(Component.literal("行動: " + label).withStyle(ChatFormatting.GRAY), Component.literal("ペットを選択してください").withStyle(ChatFormatting.RED));
        }
        if (sel.isSoul()) {
            return List.of(Component.literal("行動: " + label).withStyle(ChatFormatting.GRAY), Component.literal("魂の控えのペットは変更できません").withStyle(ChatFormatting.RED));
        }
        return List.of(Component.literal("行動モード: " + label).withStyle(ChatFormatting.GOLD), Component.literal(desc).withStyle(ChatFormatting.WHITE));
    }

    private List<Component> callTooltip() {
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return List.of(Component.literal("生存中のペットを選択してください").withStyle(ChatFormatting.RED));
        }
        if (snapshot.callCooldownSec() > 0) {
            return List.of(Component.literal("呼び寄せクールダウン中: 残 " + snapshot.callCooldownSec() + "秒").withStyle(ChatFormatting.RED));
        }
        if (PetSnapshot.STATUS_CARRIED.equals(sel.status()) || PetSnapshot.STATUS_BACKPACK.equals(sel.status())) {
            return List.of(Component.literal("抱っこ・リュック中は呼び寄せ不要です").withStyle(ChatFormatting.GRAY));
        }
        return List.of(Component.literal("ペットを足元へ呼び寄せ（CD 15秒）").withStyle(ChatFormatting.GOLD));
    }

    private List<Component> sitTooltip() {
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return List.of(Component.literal("生存中のペットを選択してください").withStyle(ChatFormatting.RED));
        }
        if (!isSitSupported(sel)) {
            return List.of(Component.literal("この種族はおすわり非対応").withStyle(ChatFormatting.RED));
        }
        if (PetSnapshot.STATUS_CARRIED.equals(sel.status()) || PetSnapshot.STATUS_BACKPACK.equals(sel.status())) {
            return List.of(Component.literal("抱っこ・リュック中は切替できません").withStyle(ChatFormatting.RED));
        }
        if (PetSnapshot.STATUS_REMOTE.equals(sel.status())) {
            return List.of(Component.literal("遠隔状態のため先に「呼び寄せ」を使ってください").withStyle(ChatFormatting.RED));
        }
        return List.of(Component.literal("おすわり / 立ち状態を切替").withStyle(ChatFormatting.GOLD));
    }

    private List<Component> carryTooltip() {
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return List.of(Component.literal("生存中のペットを選択してください").withStyle(ChatFormatting.RED));
        }
        if (PetSnapshot.STATUS_REMOTE.equals(sel.status())) {
            return List.of(Component.literal("遠隔状態のため先に「呼び寄せ」を使ってください").withStyle(ChatFormatting.RED));
        }
        return List.of(Component.literal("ペットを抱っこします（Shift+F でも下ろせます）").withStyle(ChatFormatting.GOLD));
    }

    private List<Component> backpackTooltip() {
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return List.of(Component.literal("生存中のペットを選択してください").withStyle(ChatFormatting.RED));
        }
        if (PetSnapshot.STATUS_REMOTE.equals(sel.status())) {
            return List.of(Component.literal("遠隔状態のため先に「呼び寄せ」を使ってください").withStyle(ChatFormatting.RED));
        }
        return List.of(Component.literal("背中リュックに乗せて同行（抱っこと排他・Shift+F で下ろす）").withStyle(ChatFormatting.GOLD));
    }

    private List<Component> dismountTooltip() {
        return List.of(Component.literal("抱っこ・リュック中のペットを足元に下ろします").withStyle(ChatFormatting.GOLD));
    }

    private List<Component> treatTooltip() {
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return List.of(Component.literal("生存中のペットを選択してください").withStyle(ChatFormatting.RED));
        }
        if (sel.treatCooldownSec() > 0) {
            return List.of(
                    Component.literal("おやつクールダウン中: 残 " + sel.treatCooldownSec() + "秒").withStyle(ChatFormatting.RED),
                    Component.literal("好物: " + nonEmpty(sel.treatHint(), "好物のおやつ")).withStyle(ChatFormatting.GRAY));
        }
        return List.of(
                Component.literal("好物のおやつを消費して絆 +25 XP＆HP 30%回復").withStyle(ChatFormatting.GOLD),
                Component.literal("好物: " + nonEmpty(sel.treatHint(), "好物のおやつ")).withStyle(ChatFormatting.GREEN));
    }

    private List<Component> openGearTooltip() {
        PetEntry sel = snapshot.selectedPet();
        if (sel == null || sel.isSoul()) {
            return List.of(Component.literal("生存中のペットを選択すると27枠装備画面を開けます").withStyle(ChatFormatting.RED));
        }
        return List.of(Component.literal("27枠の拡張ペット装備画面を開いて防具・武器を着脱").withStyle(ChatFormatting.GOLD));
    }

    private List<Component> classicTooltip() {
        return List.of(Component.literal("バニラ54枠のクラシック管理画面（/pet classic）へ切替").withStyle(ChatFormatting.GOLD));
    }

    private List<Component> reviveTooltip() {
        PetEntry soul = activeSoulPet();
        if (soul == null) {
            return List.of(Component.literal("蘇生対象がいません").withStyle(ChatFormatting.RED));
        }
        if (snapshot.reviveShards() <= 0) {
            return List.of(Component.literal("「魂の結晶」が1個必要です").withStyle(ChatFormatting.RED));
        }
        if (snapshot.reviveCooldownSec() > 0) {
            return List.of(Component.literal("蘇生クールダウン中: 残 " + snapshot.reviveCooldownSec() + "秒").withStyle(ChatFormatting.RED));
        }
        return List.of(
                Component.literal("魂の結晶×1を消費して完全蘇生").withStyle(ChatFormatting.GOLD),
                Component.literal("絆Lv・行動設定・保管装備も復元されます").withStyle(ChatFormatting.GREEN));
    }

    private List<Component> reclaimTooltip() {
        PetEntry soul = activeSoulPet();
        if (soul == null || occupiedGearCount(soul) <= 0) {
            return List.of(Component.literal("保管されている装備がありません").withStyle(ChatFormatting.GRAY));
        }
        return List.of(Component.literal("蘇生せずに保管装備だけをインベントリへ無料回収").withStyle(ChatFormatting.GOLD));
    }

    private List<Component> releaseTooltip() {
        PetEntry soul = activeSoulPet();
        if (soul == null) {
            return List.of(Component.literal("対象がいません").withStyle(ChatFormatting.GRAY));
        }
        if (isReleaseArmed(soul)) {
            return List.of(Component.literal("もう一度クリックで完全に削除（取り消し不可）").withStyle(ChatFormatting.RED));
        }
        return List.of(
                Component.literal("魂の控えからこのペットを手放します").withStyle(ChatFormatting.GOLD),
                Component.literal("誤操作防止のため5秒以内に2回クリックで確定").withStyle(ChatFormatting.GRAY));
    }

    // ======================== Helpers ========================

    private PetEntry activeSoulPet() {
        PetEntry sel = snapshot.selectedPet();
        if (sel != null && sel.isSoul()) {
            return sel;
        }
        List<PetEntry> souls = snapshot.soulPets();
        return souls.isEmpty() ? null : souls.get(0);
    }

    private boolean isReleaseArmed(PetEntry soul) {
        return soul != null
                && !releaseConfirmPetId.isEmpty()
                && releaseConfirmPetId.equalsIgnoreCase(soul.id())
                && System.currentTimeMillis() < releaseConfirmExpiresAtMs;
    }

    private boolean isEffectiveHudOn() {
        return PetClientState.get().hudLocallyEnabled() && snapshot != null && snapshot.hudEnabled();
    }

    private static boolean isSitSupported(PetEntry pet) {
        if (pet == null) {
            return false;
        }
        String sp = pet.species().toUpperCase(Locale.ROOT);
        return !"ALLAY".equals(sp) && !"AXOLOTL".equals(sp);
    }

    private void expireReleaseConfirmIfNeeded() {
        if (!releaseConfirmPetId.isEmpty() && System.currentTimeMillis() >= releaseConfirmExpiresAtMs) {
            clearReleaseConfirm();
            if (localFeedback.startsWith("確認:")) {
                localFeedback = "";
            }
        }
    }

    private void clearReleaseConfirm() {
        releaseConfirmPetId = "";
        releaseConfirmExpiresAtMs = 0L;
    }

    private void expirePathConfirmIfNeeded() {
        if (!pathConfirmId.isEmpty() && System.currentTimeMillis() >= pathConfirmExpiresAtMs) {
            clearPathConfirm();
            if (localFeedback.startsWith("確認:")) {
                localFeedback = "";
            }
        }
    }

    private void clearPathConfirm() {
        pathConfirmId = "";
        pathConfirmPetId = "";
        pathConfirmExpiresAtMs = 0L;
    }

    private boolean isPathConfirmArmed(PetEntry sel, String pathId) {
        return sel != null
                && pathId != null
                && !pathConfirmId.isEmpty()
                && pathId.equalsIgnoreCase(pathConfirmId)
                && sel.id().equalsIgnoreCase(pathConfirmPetId)
                && System.currentTimeMillis() < pathConfirmExpiresAtMs;
    }

    private static String formatCompactCoins(long coins) {
        if (coins >= 1000L) {
            if (coins % 1000L == 0L) {
                return (coins / 1000L) + "kC";
            }
            return String.format(Locale.US, "%.1fkC", coins / 1000.0d);
        }
        return coins + "C";
    }

    private long generation() {
        return snapshot == null ? 0L : snapshot.generation();
    }

    private static int occupiedGearCount(PetEntry pet) {
        if (pet == null) {
            return 0;
        }
        int count = 0;
        for (String slot : GEAR_SLOTS) {
            if (pet.gearSlot(slot).occupied()) {
                count++;
            }
        }
        return count;
    }

    private static String compactStatusText(PetEntry pet) {
        return switch (pet.status()) {
            case PetSnapshot.STATUS_SITTING -> "待機";
            case PetSnapshot.STATUS_CARRIED -> "抱っこ";
            case PetSnapshot.STATUS_BACKPACK -> "背負";
            case PetSnapshot.STATUS_REMOTE -> "遠隔";
            case PetSnapshot.STATUS_SOUL -> "魂";
            default -> "同行";
        };
    }

    private static String behaviorLabelOf(String behavior) {
        return switch (behavior) {
            case PetSnapshot.BEHAVIOR_AGGRESSIVE -> "積極";
            case PetSnapshot.BEHAVIOR_PASSIVE -> "非戦闘";
            case PetSnapshot.BEHAVIOR_STAY -> "待機";
            default -> "防衛";
        };
    }

    private static int speciesAccent(String species, boolean soul) {
        if (soul) {
            return 0xFF8C2D38;
        }
        return switch (species.toUpperCase(Locale.ROOT)) {
            case "WOLF" -> 0xFF9E4B1E;
            case "CAT" -> 0xFFA66321;
            case "FOX" -> 0xFF9E4B1E;
            case "PARROT" -> 0xFF3A7D44;
            case "ALLAY" -> 0xFF247870;
            case "AXOLOTL" -> 0xFF6E4494;
            default -> McUiPalette.DEFAULT_TRADER_ACCENT;
        };
    }

    private static String fmtNum(double val) {
        if (!Double.isFinite(val) || val <= 0.0) {
            return "0";
        }
        if (Math.abs(val - Math.rint(val)) < 0.05) {
            return Long.toString(Math.round(val));
        }
        return String.format(Locale.ROOT, "%.1f", val);
    }

    private static String nonEmpty(String value, String fallback) {
        return value != null && !value.isBlank() ? value : fallback;
    }

    private void drawMiniStatusPill(
            GuiGraphicsExtractor g,
            String text,
            int x,
            int y,
            int w,
            int h,
            int textArgb) {
        g.fill(x, y, x + w, y + h, McUiPalette.MICRO_TAG_BG);
        g.outline(x, y, w, h, McUiPalette.MICRO_TAG_SHADOW);
        String shown = trim(text, Math.max(4, w - 4));
        int tw = font.width(shown);
        int tx = x + Math.max(1, (w - tw) / 2);
        int ty = y + Math.max(1, (h - 7) / 2);
        g.text(font, shown, tx, ty, textArgb, true);
    }

    private void drawWrappedLightText(
            GuiGraphicsExtractor g,
            String text,
            int x,
            int y,
            int w,
            int h,
            int color) {
        if (text == null || text.isEmpty() || w <= 8 || h <= 6) {
            return;
        }
        int maxW = Math.max(12, w);
        List<FormattedCharSequence> lines = font.split(Component.literal(text), maxW);
        int lineH = 9;
        int maxLines = Math.max(1, h / lineH);
        g.enableScissor(x, y, x + w, y + h);
        try {
            int shown = Math.min(lines.size(), maxLines);
            for (int i = 0; i < shown; i++) {
                g.text(font, lines.get(i), x, y + i * lineH, color, false);
            }
        } finally {
            g.disableScissor();
        }
    }

    private static void drawScaledItem(
            GuiGraphicsExtractor g, ItemStack stack, int x, int y, float scale) {
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.item(stack, 0, 0);
        } finally {
            pose.popMatrix();
        }
    }

    private String trim(String text, int maxPx) {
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

    private static ItemStack resolvePetIcon(PetEntry pet) {
        ItemStack resolved = resolveItemStack(pet.iconMaterial());
        if (!resolved.isEmpty() && !resolved.is(Items.PAPER)) {
            return resolved;
        }
        return switch (pet.species().toUpperCase(Locale.ROOT)) {
            case "WOLF" -> new ItemStack(Items.WOLF_SPAWN_EGG);
            case "CAT" -> new ItemStack(Items.CAT_SPAWN_EGG);
            case "FOX" -> new ItemStack(Items.FOX_SPAWN_EGG);
            case "PARROT" -> new ItemStack(Items.PARROT_SPAWN_EGG);
            case "ALLAY" -> new ItemStack(Items.ALLAY_SPAWN_EGG);
            case "AXOLOTL" -> new ItemStack(Items.AXOLOTL_SPAWN_EGG);
            default -> new ItemStack(Items.BONE);
        };
    }

    private static ItemStack resolveItemStack(String material) {
        if (material == null || material.isBlank()) {
            return new ItemStack(Items.PAPER);
        }
        String norm = material.trim().toLowerCase(Locale.ROOT);
        Identifier id = norm.contains(":") ? Identifier.tryParse(norm) : Identifier.tryBuild("minecraft", norm);
        if (id == null) {
            return new ItemStack(Items.PAPER);
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.PAPER);
        if (item == Items.AIR) {
            item = Items.PAPER;
        }
        return new ItemStack(item);
    }

    // ======================== clientBot Test Helpers ========================

    public void switchTabForTest(String tab) {
        switchTab(tab);
    }

    public void selectPetForTest(String petId) {
        selectPet(petId);
    }

    public void triggerOpenGearForTest() {
        if (transitioningOut) {
            return;
        }
        PetEntry sel = snapshot == null ? null : snapshot.selectedPet();
        if (sel != null && !sel.isSoul()) {
            transitioningOut = true;
            syncWidgets();
            PetNetworking.openGear(sel.id(), generation());
            return;
        }
        if (snapshot != null && !snapshot.alivePets().isEmpty()) {
            transitioningOut = true;
            syncWidgets();
            PetNetworking.openGear(snapshot.alivePets().get(0).id(), generation());
        }
    }

    public void setHoveredGearSlotForTest(Integer slotIndex) {
        this.testHoveredGearIdx = slotIndex;
    }

    /**
     * Light-stone disabled button matching {@link McGuiChrome.McLightDisabledButton} with automatic
     * down-scaling for narrow dynamic action slots so labels never overflow.
     */
    private static final class PetStoneButton extends Button {
        private final Supplier<List<Component>> tooltipSupplier;
        private boolean subTabSelected;

        PetStoneButton(
                int x,
                int y,
                int width,
                int height,
                Component message,
                OnPress onPress,
                Supplier<List<Component>> tooltipSupplier) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
            this.tooltipSupplier = tooltipSupplier;
        }

        void setSubTabSelected(boolean selected) {
            this.subTabSelected = selected;
        }

        List<Component> tooltipLines() {
            return tooltipSupplier == null ? List.of() : tooltipSupplier.get();
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            Font font = Minecraft.getInstance().font;
            String label = getMessage().getString();
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            if (this.subTabSelected) {
                g.fill(x, y, x + w, y + h, McUiPalette.PARCHMENT_BG);
                g.outline(x, y, w, h, McUiPalette.TAB_ACTIVE_GOLD);
                g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, McUiPalette.TAB_ACTIVE_GOLD);
                drawButtonLabel(g, font, label, x, y, w, h, McUiPalette.INK_PRIMARY, false);
                return;
            }
            if (this.active) {
                this.extractDefaultSprite(g);
                int textCol = this.isHoveredOrFocused() ? 0xFFFFFFA0 : McUiPalette.DARK_TEXT_PRIMARY;
                drawButtonLabel(g, font, label, x, y, w, h, textCol, true);
                return;
            }
            g.fill(x, y, x + w, y + h, McUiPalette.DISABLED_BTN_BG);
            g.outline(x, y, w, h, McUiPalette.DISABLED_BTN_OUTLINE);
            if (w >= 4 && h >= 4) {
                g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + 1, y + 2, x + 2, y + h - 2, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.DISABLED_BTN_DARK);
                g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, McUiPalette.DISABLED_BTN_DARK);
            }
            drawButtonLabel(g, font, label, x, y, w, h, McUiPalette.TEXT_ON_DISABLED, false);
        }

        private static void drawButtonLabel(
                GuiGraphicsExtractor g,
                Font font,
                String label,
                int x,
                int y,
                int w,
                int h,
                int color,
                boolean shadow) {
            int maxW = Math.max(8, w - 4);
            String shown = label;
            int rawW = font.width(shown);
            if (rawW > maxW) {
                String ell = "…";
                int limit = maxW - font.width(ell);
                shown = limit <= 0 ? ell : font.plainSubstrByWidth(label, limit, false) + ell;
                rawW = font.width(shown);
            }
            int tx = x + Math.max(2, (w - rawW) / 2);
            int ty = y + Math.max(1, (h - 8) / 2);
            g.text(font, shown, tx, ty, color, shadow);
        }
    }
}
