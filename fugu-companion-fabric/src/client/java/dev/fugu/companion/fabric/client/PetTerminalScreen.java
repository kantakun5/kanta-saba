package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.pet.PetLayoutMath;
import dev.fugu.companion.client.pet.PetLayoutMath.Layout;
import dev.fugu.companion.client.pet.PetLayoutMath.Rect;
import dev.fugu.companion.client.pet.PetSnapshot;
import dev.fugu.companion.client.pet.PetSnapshot.GearSlotEntry;
import dev.fugu.companion.client.pet.PetSnapshot.PetEntry;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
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
    private String releaseConfirmPetId = "";
    private long releaseConfirmExpiresAtMs;
    private boolean closeNotified;
    private boolean transitioningOut;
    private boolean renderWarned;
    private Integer testHoveredGearIdx;

    private final List<PetRowHitbox> petRowHitboxes = new ArrayList<>();
    private final List<PetRowHitbox> soulRowHitboxes = new ArrayList<>();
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

    // Tab 2 GEAR action buttons
    private PetStoneButton gearOpenBtn;
    private PetStoneButton gearClassicBtn;

    // Tab 3 SKILL action buttons
    private PetStoneButton skillTreatBtn;
    private PetStoneButton skillClassicBtn;

    // Tab 4 SOUL action buttons
    private PetStoneButton soulReviveBtn;
    private PetStoneButton soulReclaimBtn;
    private PetStoneButton soulReleaseBtn;

    private record PetRowHitbox(Rect rect, PetEntry pet) {}

    private record TooltipBox(Rect rect, List<Component> lines) {}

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

        // GEAR action bar widgets
        gearOpenBtn = addActionButton("装備画面を開いて着脱", b -> onOpenGear(), this::openGearTooltip);
        gearClassicBtn = addActionButton("チェストGUI", b -> onSwitchClassic(), this::classicTooltip);

        // SKILL action bar widgets
        skillTreatBtn = addActionButton("おやつをあげる", b -> onFeedTreat(), this::treatTooltip);
        skillClassicBtn = addActionButton("チェストGUI", b -> onSwitchClassic(), this::classicTooltip);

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
                ovCarryBtn.active = !transitioningOut && hasAlive && !isRemote;
                row.add(ovCarryBtn);
                if (sel != null && sel.backpackEligible()) {
                    ovBackpackBtn.active = !transitioningOut && hasAlive && !isRemote;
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
        } else if (inGear) {
            gearOpenBtn.active = !transitioningOut && hasAlive;
            gearClassicBtn.active = !transitioningOut;
            arrangeWeightedTwoButtons(gearOpenBtn, gearClassicBtn, 0.66f);
        } else if (inSkill) {
            skillTreatBtn.active = !transitioningOut && hasAlive && sel.treatCooldownSec() <= 0;
            skillClassicBtn.active = !transitioningOut;
            arrangeWeightedTwoButtons(skillTreatBtn, skillClassicBtn, 0.62f);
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
        for (int i = 0; i < count; i++) {
            PetStoneButton btn = row.get(i);
            Rect r = layout.actionButtonRect(i, count);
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
                case PetSnapshot.TAB_SKILL -> renderSkillTab(g, sel);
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
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), McUiPalette.TAB_ACTIVE_GOLD);
        String countText = snapshot.pets().size() + "/" + snapshot.maxPets();
        int countW = Math.round(font.width(countText) * 0.78f);
        int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
        int maxTitleW = Math.max(20, h.width() - countW - 14);
        g.text(font, trim("ペット一覧", maxTitleW), h.x() + 9, ty, McUiPalette.WOOD_HEADER_TEXT, true);
        drawScaledText(
                g,
                countText,
                h.right() - 4 - countW,
                h.y() + Math.max(2, (h.height() - 7) / 2),
                0.78f,
                McUiPalette.DARK_GOLD,
                true);
    }

    private void renderPetListWell(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect well = layout.petListWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);
        List<PetEntry> pets = snapshot.pets();
        if (pets.isEmpty()) {
            drawWrappedLightText(
                    g,
                    "ペット未登録\n手懐け/契約で追加",
                    well.x() + 6,
                    well.y() + 10,
                    well.width() - 12,
                    well.height() - 20,
                    0.76f,
                    McUiPalette.TEXT_PRIMARY);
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
                            : (hovered
                                    ? McUiPalette.SLOT_TILE_HOVER
                                    : (pet.isSoul() ? McUiPalette.SLOT_TILE_LOCKED : McUiPalette.SLOT_TILE_BG));
            int outline =
                    isSel
                            ? McUiPalette.PARCHMENT_BORDER
                            : (hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_OUTLINE);
            g.fill(rr.x(), rr.y(), rr.right(), rr.bottom(), bg);
            g.outline(rr.x(), rr.y(), rr.width(), rr.height(), outline);
            if (isSel) {
                g.fill(rr.x() + 1, rr.y() + 1, rr.x() + 3, rr.bottom() - 1, McUiPalette.TAB_ACTIVE_GOLD);
            } else if (pet.isSoul()) {
                g.fill(rr.x() + 1, rr.y() + 1, rr.x() + 3, rr.bottom() - 1, McUiPalette.TEXT_DANGER);
            }

            petRowHitboxes.add(new PetRowHitbox(rr, pet));
            hoverTooltips.add(new TooltipBox(rr, buildPetRowTooltip(pet)));

            // Species item icon
            drawScaledItem(g, resolvePetIcon(pet), rr.x() + 4, rr.y() + Math.max(1, (rr.height() - 13) / 2), 0.80f);

            int textX = rr.x() + 19;
            int rightPad = rr.right() - 3;

            // Top line: Pet name + Lv.N
            String lvStr = "Lv." + Math.max(1, pet.bondLevel());
            float lvScale = 0.66f;
            int lvW = Math.round(font.width(lvStr) * lvScale);
            int nameMaxW = Math.max(14, rightPad - textX - lvW - 2);
            String displayName = pet.name().isBlank() ? pet.speciesLabel() : pet.name();
            drawScaledText(
                    g,
                    trim(displayName, Math.round(nameMaxW / 0.74f)),
                    textX,
                    rr.y() + 3,
                    0.74f,
                    McUiPalette.TEXT_PRIMARY,
                    false);
            drawScaledText(
                    g,
                    lvStr,
                    rightPad - lvW,
                    rr.y() + 3,
                    lvScale,
                    isSel ? McUiPalette.TEXT_PRICE_GOLD : McUiPalette.TEXT_PRIMARY,
                    false);

            // Bottom line: HP bar (or 魂の控え) + short status badge
            String badge = compactStatusText(pet);
            float badgeScale = 0.60f;
            int badgeW = Math.min(Math.max(18, Math.round(font.width(badge) * badgeScale) + 6), Math.max(20, (rightPad - textX) / 2));
            int badgeX = rightPad - badgeW;
            int badgeY = rr.y() + Math.max(12, rr.height() - 11);
            drawMiniStatusPill(
                    g,
                    badge,
                    badgeX,
                    badgeY,
                    badgeW,
                    9,
                    badgeScale,
                    PetLayoutMath.statusBadgeColor(pet.status()));

            int barAreaW = Math.max(14, badgeX - 3 - textX);
            if (pet.isSoul()) {
                drawScaledText(
                        g,
                        trim("魂の控え", Math.round(barAreaW / 0.64f)),
                        textX,
                        badgeY + 1,
                        0.64f,
                        McUiPalette.TEXT_DANGER,
                        false);
            } else {
                float ratio =
                        pet.maxHp() > 0.0
                                ? (float) Math.max(0.0, Math.min(1.0, pet.hp() / pet.maxHp()))
                                : 0.0f;
                McGuiChrome.drawProgressBar(
                        g,
                        textX,
                        badgeY + 2,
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
            int hw = Math.round(font.width(scrollHint) * 0.62f);
            drawScaledText(
                    g,
                    scrollHint,
                    hintRect.right() - 2 - hw,
                    hintRect.y() + Math.max(0, (hintRect.height() - 6) / 2),
                    0.62f,
                    McUiPalette.DARK_TEXT_PRIMARY,
                    true);
        }
    }

    private void renderLeftFooterShardPill(GuiGraphicsExtractor g) {
        Rect sp = layout.shardPill();
        McGuiChrome.drawDarkCounter(g, sp.x(), sp.y(), sp.width(), sp.height());
        drawScaledItem(g, ECHO_SHARD_STACK, sp.x() + 3, sp.y() + Math.max(1, (sp.height() - 11) / 2), 0.68f);
        String text = "×" + snapshot.reviveShards();
        int tx = sp.x() + 16;
        int maxW = Math.max(10, sp.right() - 3 - tx);
        int textCol = snapshot.reviveShards() > 0 ? McUiPalette.DARK_AQUA : McUiPalette.DARK_TEXT_MUTED;
        drawScaledText(
                g,
                trim(text, Math.round(maxW / 0.80f)),
                tx,
                sp.y() + Math.max(2, (sp.height() - 7) / 2),
                0.80f,
                textCol,
                true);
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
        float badgeScale = 0.74f;
        int badgeW = Math.min(86, Math.max(28, Math.round(font.width(statusLabel) * badgeScale) + 10));
        int badgeX = h.right() - 4 - badgeW;
        int badgeY = h.y() + Math.max(2, (h.height() - 12) / 2);
        drawMiniStatusPill(
                g,
                statusLabel,
                badgeX,
                badgeY,
                badgeW,
                12,
                badgeScale,
                PetLayoutMath.statusBadgeColor(sel.status()));

        String name = sel.name().isBlank() ? sel.speciesLabel() : sel.name();
        String species = sel.speciesLabel().isBlank() ? sel.species() : sel.speciesLabel();
        String title = name + " (" + species + ")  Lv." + Math.max(1, sel.bondLevel());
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
                    cardY + 12,
                    iw,
                    cardH - 20,
                    0.82f,
                    McUiPalette.PARCHMENT_TEXT);
            drawScaledText(
                    g,
                    "行動モード:（ペット選択後に切替可能）",
                    cw.x() + 5,
                    cw.bottom() - 31,
                    0.70f,
                    McUiPalette.TEXT_PRIMARY,
                    false);
            return;
        }

        // Row 1: Status + Behavior + Coordinates
        String statusStr = "状態: " + nonEmpty(sel.statusLabel(), compactStatusText(sel));
        String behStr = "行動: " + nonEmpty(sel.behaviorLabel(), behaviorLabelOf(sel.behavior()));
        String coordStr = nonEmpty(sel.worldName(), "world") + " (" + sel.x() + ", " + sel.y() + ", " + sel.z() + ")";
        float metaScale = 0.74f;
        int coordW = Math.round(font.width(coordStr) * 0.68f);
        int statusW = Math.round(font.width(statusStr) * metaScale);
        drawScaledText(
                g,
                trim(statusStr, Math.round(Math.max(30, iw - coordW - 8) / metaScale)),
                ix,
                cardY + 5,
                metaScale,
                PetLayoutMath.statusTextColorOnLight(sel.status()),
                false);
        int behX = ix + statusW + 8;
        int behMaxW = Math.max(20, ix + iw - coordW - 4 - behX);
        if (behMaxW >= 24) {
            drawScaledText(
                    g,
                    trim(behStr, Math.round(behMaxW / metaScale)),
                    behX,
                    cardY + 5,
                    metaScale,
                    PetLayoutMath.behaviorTextColorOnLight(sel.behavior()),
                    false);
        }
        drawScaledText(
                g,
                trim(coordStr, Math.round(Math.max(30, iw / 2) / 0.68f)),
                ix + iw - Math.min(coordW, iw / 2),
                cardY + 5,
                0.68f,
                McUiPalette.TEXT_SECONDARY,
                false);

        // Row 2: HP Bar
        int hpY = cardY + 18;
        String hpText = "HP " + PetLayoutMath.formatHp(sel.hp(), sel.maxHp());
        float hpLabelScale = 0.76f;
        int hpLabelW = Math.round(font.width(hpText) * hpLabelScale);
        drawScaledText(g, hpText, ix, hpY, hpLabelScale, McUiPalette.PARCHMENT_TEXT, false);
        int hpBarX = ix + Math.max(58, hpLabelW + 6);
        int hpBarW = Math.max(24, ix + iw - hpBarX);
        float hpRatio =
                sel.maxHp() > 0.0
                        ? (float) Math.max(0.0, Math.min(1.0, sel.hp() / sel.maxHp()))
                        : 0.0f;
        McGuiChrome.drawProgressBar(
                g,
                hpBarX,
                hpY + 1,
                hpBarW,
                6,
                hpRatio,
                PetLayoutMath.hpBarColor(sel.hp(), sel.maxHp()));

        // Row 3: Bond Level & Villager XP bar
        int bondY = cardY + 31;
        int lv = Math.max(1, sel.bondLevel());
        String bondLeft = "絆 Lv." + lv + (lv >= 20 ? " (MAX)" : "");
        String bondRight =
                lv >= 20 || sel.bondNextXp() <= 0
                        ? "最大到達"
                        : ("XP " + sel.bondXp() + "/" + sel.bondNextXp());
        int brW = Math.round(font.width(bondRight) * 0.70f);
        drawScaledText(g, bondLeft, ix, bondY, 0.76f, McUiPalette.TEXT_PRICE_GOLD, false);
        drawScaledText(g, bondRight, ix + iw - brW, bondY, 0.70f, McUiPalette.TEXT_SECONDARY, false);
        float xpRatio =
                lv >= 20
                        ? 1.0f
                        : (sel.bondNextXp() > 0
                                ? (float) Math.max(0.0, Math.min(1.0, sel.bondXp() / (double) sel.bondNextXp()))
                                : 0.0f);
        McGuiChrome.drawVillagerMoodBar(g, ix, bondY + 10, iw, 5, xpRatio, 100);

        // Divider
        McGuiChrome.drawDividerHorizontal(g, ix, bondY + 19, iw);

        // Row 4: RPG summary lines
        int infoY = bondY + 24;
        String bondBonuses =
                "絆補正: 最大HP +"
                        + sel.bondHpPct()
                        + "%  /  与ダメ +"
                        + sel.bondAtkPct()
                        + "%  /  移動 +"
                        + sel.bondSpeedPct()
                        + "%";
        drawScaledText(
                g,
                trim(bondBonuses, Math.round(iw / 0.74f)),
                ix,
                infoY,
                0.74f,
                McUiPalette.PARCHMENT_TEXT,
                false);

        String gearLine =
                "装備: 防具点 "
                        + fmtNum(sel.armorPoints())
                        + " · 強靭 "
                        + fmtNum(sel.armorToughness())
                        + (sel.canHoldWeapon()
                                ? " · 武器 +" + fmtNum(sel.weaponBonus())
                                : " · 武器不可");
        drawScaledText(
                g,
                trim(gearLine, Math.round(iw / 0.72f)),
                ix,
                infoY + 12,
                0.72f,
                McUiPalette.TEXT_PRIMARY,
                false);

        String treatStr =
                "好物: "
                        + nonEmpty(sel.treatHint(), "好物のおやつ")
                        + (sel.treatCooldownSec() > 0
                                ? " (CD " + sel.treatCooldownSec() + "s)"
                                : " (給餌可)");
        drawScaledText(
                g,
                trim(treatStr, Math.round(iw / 0.72f)),
                ix,
                infoY + 24,
                0.72f,
                sel.treatCooldownSec() > 0 ? McUiPalette.TEXT_SECONDARY : McUiPalette.TEXT_SELL_GREEN,
                false);

        String passiveStr =
                sel.passiveName().isEmpty()
                        ? "種族パッシブ: なし"
                        : "パッシブ: "
                                + sel.passiveName()
                                + (sel.passiveRank() > 0
                                        ? " (Rank " + sel.passiveRank() + "/4)"
                                        : " (Lv.5解放)");
        drawScaledText(
                g,
                trim(passiveStr, Math.round(iw / 0.72f)),
                ix,
                infoY + 36,
                0.72f,
                McUiPalette.TEXT_ACCENT_BLUE,
                false);

        if (sel.isSoul()) {
            drawScaledText(
                    g,
                    "※ 魂の控えで保護中：「魂」タブから蘇生または装備回収できます",
                    ix,
                    infoY + 49,
                    0.70f,
                    McUiPalette.TEXT_DANGER,
                    false);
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
                    McUiPalette.PARCHMENT_TEXT,
                    false);
            return;
        }

        // 4 vanilla item slots in 2x2 grid via PetLayoutMath.gearSlotRect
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
            String itemTitle;
            int titleColor;
            if (locked) {
                itemTitle = slotLabel + ": 武器不可";
                titleColor = McUiPalette.TEXT_DANGER;
            } else if (gear.occupied()) {
                itemTitle = slotLabel + ": " + nonEmpty(gear.displayName(), gear.material());
                titleColor = McUiPalette.TEXT_PRIMARY;
            } else {
                itemTitle = slotLabel + ": 空き";
                titleColor = McUiPalette.TEXT_SECONDARY;
            }
            drawScaledText(
                    g,
                    trim(itemTitle, Math.round(maxW / 0.74f)),
                    tx,
                    sr.y() + 5,
                    0.74f,
                    titleColor,
                    false);

            String sumText =
                    locked
                            ? "防具3枠のみ装備可能"
                            : (gear.occupied() ? nonEmpty(gear.summary(), "装備中") : "下のボタンで着脱");
            drawScaledText(
                    g,
                    trim(sumText, Math.round(maxW / 0.66f)),
                    tx,
                    sr.y() + 17,
                    0.66f,
                    locked ? McUiPalette.TEXT_ON_DISABLED : McUiPalette.TEXT_SECONDARY,
                    false);

            if (!locked && gear.occupied() && !gear.affixLine().isBlank()) {
                drawScaledText(
                        g,
                        trim(gear.affixLine(), Math.round(maxW / 0.64f)),
                        tx,
                        sr.y() + 28,
                        0.64f,
                        McUiPalette.TEXT_ACCENT_BLUE,
                        false);
            }

            hoverTooltips.add(new TooltipBox(sr, buildGearSlotTooltip(slotLabel, gear, locked)));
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
        int topPad = statRect.height() < 54 ? 3 : 5;
        int step = Math.max(8, (statRect.height() - 10) / 5);
        float headerScale = statRect.height() < 54 ? 0.68f : 0.74f;
        float bodyScale = statRect.height() < 54 ? 0.65f : 0.70f;
        int y0 = statRect.y() + topPad;

        String armorLine =
                "防具: 防具点 "
                        + fmtNum(sel.armorPoints())
                        + "  /  強靭 "
                        + fmtNum(sel.armorToughness())
                        + "  /  EPF "
                        + sel.epfTotal();
        String affixArmorLine =
                "防具付加: 防御+"
                        + sel.affixDefensePct()
                        + "%  /  HP+"
                        + sel.affixHealthPct()
                        + "%  /  KB耐性+"
                        + sel.affixKnockbackPct()
                        + "%";
        String weaponLine =
                sel.canHoldWeapon()
                        ? "武器: 与ダメ+" + fmtNum(sel.weaponBonus()) + "  /  会心+" + sel.affixCritPct() + "%"
                        : "武器: この種族は武器を持てません（防具のみ）";
        String bondLine =
                "絆(Lv."
                        + Math.max(1, sel.bondLevel())
                        + "): 最大HP+"
                        + sel.bondHpPct()
                        + "%  /  攻撃+"
                        + sel.bondAtkPct()
                        + "%  /  移動+"
                        + sel.bondSpeedPct()
                        + "%";

        if (statRect.width() > 4 && statRect.height() > 4) {
            g.enableScissor(statRect.x() + 1, statRect.y() + 1, statRect.right() - 1, statRect.bottom() - 1);
            try {
                drawScaledText(
                        g,
                        trim("合計能力（装備 ＋ B-160 付加効果 ＋ 絆強化）", Math.round(pw / headerScale)),
                        px,
                        y0,
                        headerScale,
                        McUiPalette.TEXT_PRICE_GOLD,
                        false);
                drawScaledText(
                        g,
                        trim(armorLine, Math.round(pw / bodyScale)),
                        px,
                        y0 + step,
                        bodyScale,
                        McUiPalette.PARCHMENT_TEXT,
                        false);
                drawScaledText(
                        g,
                        trim(affixArmorLine, Math.round(pw / bodyScale)),
                        px,
                        y0 + step * 2,
                        bodyScale,
                        McUiPalette.TEXT_ACCENT_BLUE,
                        false);
                drawScaledText(
                        g,
                        trim(weaponLine, Math.round(pw / bodyScale)),
                        px,
                        y0 + step * 3,
                        bodyScale,
                        sel.canHoldWeapon() ? McUiPalette.PARCHMENT_TEXT : McUiPalette.TEXT_SECONDARY,
                        false);
                drawScaledText(
                        g,
                        trim(bondLine, Math.round(pw / bodyScale)),
                        px,
                        y0 + step * 4,
                        bodyScale,
                        McUiPalette.TEXT_SELL_GREEN,
                        false);
            } finally {
                g.disableScissor();
            }
        }
    }

    private void renderSkillTab(GuiGraphicsExtractor g, PetEntry sel) {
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
                    McUiPalette.PARCHMENT_TEXT,
                    false);
            return;
        }

        int cardX = cw.x() + 4;
        int cardW = cw.width() - 8;
        int bondH = 76;
        int bondY = cw.y() + 4;
        McGuiChrome.drawParchmentSpeechBox(g, cardX, bondY, cardW, bondH, cardX + 20, false, false);

        int px = cardX + 6;
        int pw = Math.max(40, cardW - 12);
        int lv = Math.max(1, sel.bondLevel());
        String lvRight = lv >= 20 ? "Lv.20 [MAX]" : ("Lv." + lv + " / 20");
        int lvW = Math.round(font.width(lvRight) * 0.78f);
        drawScaledText(g, "絆レベル成長", px, bondY + 5, 0.78f, McUiPalette.PARCHMENT_TEXT, false);
        drawScaledText(g, lvRight, px + pw - lvW, bondY + 5, 0.78f, McUiPalette.TEXT_PRICE_GOLD, false);

        float xpRatio =
                lv >= 20
                        ? 1.0f
                        : (sel.bondNextXp() > 0
                                ? (float) Math.max(0.0, Math.min(1.0, sel.bondXp() / (double) sel.bondNextXp()))
                                : 0.0f);
        McGuiChrome.drawVillagerMoodBar(g, px, bondY + 17, pw, 5, xpRatio, 100);

        String xpLine =
                lv >= 20 || sel.bondNextXp() <= 0
                        ? "絆レベル最大到達（主力相棒ボーナス全解放）"
                        : "次のレベルまで: " + sel.bondXp() + " / " + sel.bondNextXp() + " XP";
        drawScaledText(g, trim(xpLine, Math.round(pw / 0.70f)), px, bondY + 25, 0.70f, McUiPalette.TEXT_SECONDARY, false);

        String curBonus =
                "現在補正: 最大HP +"
                        + sel.bondHpPct()
                        + "%  /  与ダメ +"
                        + sel.bondAtkPct()
                        + "%  /  移動速度 +"
                        + sel.bondSpeedPct()
                        + "%";
        drawScaledText(g, trim(curBonus, Math.round(pw / 0.72f)), px, bondY + 37, 0.72f, McUiPalette.TEXT_SELL_GREEN, false);

        drawScaledText(
                g,
                trim("Lv20上限: 最大HP +150% / 与ダメ +100% / 移動 +20%", Math.round(pw / 0.68f)),
                px,
                bondY + 49,
                0.68f,
                McUiPalette.PARCHMENT_TEXT,
                false);

        String treatLine =
                "好物のおやつ: "
                        + nonEmpty(sel.treatHint(), "好物")
                        + (sel.treatCooldownSec() > 0 ? "（CD " + sel.treatCooldownSec() + "秒）" : "（+25 XP & HP30%回復）");
        drawScaledText(
                g,
                trim(treatLine, Math.round(pw / 0.68f)),
                px,
                bondY + 61,
                0.68f,
                McUiPalette.TEXT_ACCENT_BLUE,
                false);

        // Bottom Parchment Species Passive Card
        int passY = bondY + bondH + 4;
        int passH = Math.max(40, cw.bottom() - 4 - passY);
        McGuiChrome.drawParchmentSpeechBox(g, cardX, passY, cardW, passH, cardX + 20, false, false);

        String rankBadge = sel.passiveRank() > 0 ? "Rank " + sel.passiveRank() + "/4" : "Lv.5解放";
        int badgeCol = sel.passiveRank() > 0 ? McUiPalette.DARK_GOLD : McUiPalette.DARK_AQUA;
        int badgeW = Math.min(72, Math.max(36, Math.round(font.width(rankBadge) * 0.72f) + 8));
        drawMiniStatusPill(g, rankBadge, px + pw - badgeW, passY + 4, badgeW, 11, 0.72f, badgeCol);

        String pTitle = "種族スキル: " + nonEmpty(sel.passiveName(), sel.speciesLabel());
        drawScaledText(
                g,
                trim(pTitle, Math.round(Math.max(24, pw - badgeW - 6) / 0.78f)),
                px,
                passY + 6,
                0.78f,
                McUiPalette.PARCHMENT_TEXT,
                false);

        String desc = nonEmpty(sel.passiveDesc(), "絆Lv5で種族固有パッシブが解放されます。");
        int descTop = passY + 20;
        int descH = Math.max(14, passH - 36);
        drawWrappedLightText(g, desc, px, descTop, pw, descH, 0.74f, McUiPalette.PARCHMENT_TEXT);

        String nextUnlock = "次の強化: " + nonEmpty(sel.passiveNextUnlock(), "—");
        drawScaledText(
                g,
                trim(nextUnlock, Math.round(pw / 0.72f)),
                px,
                passY + passH - 13,
                0.72f,
                McUiPalette.TEXT_PRICE_GOLD,
                false);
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
            drawScaledText(
                    g,
                    "魂の控え（Soul Sanctuary）",
                    bx + 8,
                    by + 8,
                    0.85f,
                    McUiPalette.TEXT_PRICE_GOLD,
                    false);
            drawWrappedLightText(
                    g,
                    "現在、魂の控えに保管されているペットはいません。\n\n同行中のペットが倒れると、ペット本体（種族・名前・絆Lv/XP・行動設定）と消滅呪い以外の装備が自動的にここへ保護されます。\n\n「魂の結晶」×1 を使っていつでも蘇生でき、蘇生せずに装備だけ無料で回収することもできます。",
                    bx + 8,
                    by + 24,
                    bw - 16,
                    bh - 48,
                    0.76f,
                    McUiPalette.PARCHMENT_TEXT);
            drawScaledText(
                    g,
                    "所持中の魂の結晶: " + snapshot.reviveShards() + "個",
                    bx + 8,
                    by + bh - 16,
                    0.76f,
                    snapshot.reviveShards() > 0 ? McUiPalette.TEXT_ACCENT_BLUE : McUiPalette.TEXT_DANGER,
                    false);
            return;
        }

        int maxScroll = Math.max(0, souls.size() - SOUL_VISIBLE_SLOTS);
        soulListScroll = Math.max(0, Math.min(soulListScroll, maxScroll));

        PetEntry activeSoul = activeSoulPet();
        String activeId = activeSoul == null ? "" : activeSoul.id();

        // Top SOUL roster rows (up to 3 visible rows)
        int listX = cw.x() + 4;
        int listY = cw.y() + 4;
        int listW = cw.width() - 8;
        int rowH = 19;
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
                    isSel ? McUiPalette.TAB_ACTIVE_GOLD : McUiPalette.TEXT_DANGER);

            soulRowHitboxes.add(new PetRowHitbox(rr, soul));
            drawScaledItem(g, resolvePetIcon(soul), rr.x() + 5, rr.y() + 3, 0.78f);

            int gearCnt = occupiedGearCount(soul);
            String rightMeta = "Lv." + Math.max(1, soul.bondLevel()) + " · 装備" + gearCnt + "個";
            int rmW = Math.round(font.width(rightMeta) * 0.70f);
            String sName = nonEmpty(soul.name(), soul.speciesLabel()) + " (" + soul.speciesLabel() + ")";
            int tx = rr.x() + 21;
            int maxNameW = Math.max(24, rr.right() - 5 - rmW - tx - 4);
            drawScaledText(
                    g,
                    trim(sName, Math.round(maxNameW / 0.76f)),
                    tx,
                    rr.y() + 6,
                    0.76f,
                    McUiPalette.TEXT_PRIMARY,
                    false);
            drawScaledText(
                    g,
                    rightMeta,
                    rr.right() - 5 - rmW,
                    rr.y() + 6,
                    0.70f,
                    McUiPalette.TEXT_DANGER,
                    false);
        }

        // Bottom selected SOUL pet details parchment card
        int detY = listY + SOUL_VISIBLE_SLOTS * (rowH + rowGap) + 3;
        int detH = Math.max(44, cw.bottom() - 4 - detY);
        McGuiChrome.drawParchmentSpeechBox(g, listX, detY, listW, detH, listX + 20, false, false);
        if (activeSoul == null) {
            return;
        }

        int px = listX + 6;
        int pw = Math.max(40, listW - 12);
        String headerLeft =
                nonEmpty(activeSoul.name(), activeSoul.speciesLabel())
                        + " ("
                        + activeSoul.speciesLabel()
                        + ")  絆 Lv."
                        + Math.max(1, activeSoul.bondLevel());
        String shardRight = "魂の結晶: " + snapshot.reviveShards() + "個";
        int srW = Math.round(font.width(shardRight) * 0.74f);
        drawScaledText(
                g,
                trim(headerLeft, Math.round(Math.max(30, pw - srW - 6) / 0.78f)),
                px,
                detY + 5,
                0.78f,
                McUiPalette.PARCHMENT_TEXT,
                false);
        drawScaledText(
                g,
                shardRight,
                px + pw - srW,
                detY + 5,
                0.74f,
                snapshot.reviveShards() > 0 ? McUiPalette.TEXT_ACCENT_BLUE : McUiPalette.TEXT_DANGER,
                false);

        // Saved gear 4 slots (18x18)
        int slotRowY = detY + 19;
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
                            buildGearSlotTooltip(GEAR_SLOT_LABELS[i], gear, locked)));
        }

        int gearDescX = px + 4 * 21 + 5;
        int gearDescW = Math.max(24, px + pw - gearDescX);
        int savedCount = occupiedGearCount(activeSoul);
        drawScaledText(
                g,
                trim("保管装備: " + savedCount + " / 4枠", Math.round(gearDescW / 0.74f)),
                gearDescX,
                slotRowY + 1,
                0.74f,
                McUiPalette.PARCHMENT_TEXT,
                false);
        drawScaledText(
                g,
                trim("装備だけ無料回収も可", Math.round(gearDescW / 0.68f)),
                gearDescX,
                slotRowY + 11,
                0.68f,
                McUiPalette.TEXT_SECONDARY,
                false);

        int noteY = slotRowY + 23;
        if (isReleaseArmed(activeSoul)) {
            long remSec = Math.max(1L, (releaseConfirmExpiresAtMs - System.currentTimeMillis() + 999L) / 1000L);
            drawScaledText(
                    g,
                    trim("⚠ もう一度「確定: 手放す」を押すと完全消去（残" + remSec + "秒）", Math.round(pw / 0.72f)),
                    px,
                    noteY,
                    0.72f,
                    McUiPalette.TEXT_DANGER,
                    false);
        } else if (snapshot.reviveCooldownSec() > 0) {
            drawScaledText(
                    g,
                    trim("蘇生クールダウン中: 残 " + snapshot.reviveCooldownSec() + "秒", Math.round(pw / 0.72f)),
                    px,
                    noteY,
                    0.72f,
                    McUiPalette.TEXT_DANGER,
                    false);
        } else if (snapshot.reviveShards() <= 0) {
            drawScaledText(
                    g,
                    trim("魂の結晶が不足（敵モブ3%・ボス100%でドロップ）", Math.round(pw / 0.70f)),
                    px,
                    noteY,
                    0.70f,
                    McUiPalette.TEXT_PRICE_GOLD,
                    false);
        } else {
            drawScaledText(
                    g,
                    trim("魂の結晶×1 で絆Lv・設定・装備を保ったまま蘇生できます", Math.round(pw / 0.70f)),
                    px,
                    noteY,
                    0.70f,
                    McUiPalette.TEXT_SELL_GREEN,
                    false);
        }
    }

    private void renderNoticeBar(GuiGraphicsExtractor g) {
        Rect nb = layout.noticeBar();
        String msg = !localFeedback.isBlank() ? localFeedback : snapshot.notice();
        int col;
        if (msg.isBlank()) {
            msg = "左の一覧でペット切替 · 上タブで詳細表示 · ESCで閉じる";
            col = McUiPalette.TEXT_SECONDARY;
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
            col = McUiPalette.TEXT_DANGER;
        } else if (msg.contains("完了")
                || msg.contains("蘇生")
                || msg.contains("回収")
                || msg.contains("しました")
                || msg.contains("ON")) {
            col = McUiPalette.TEXT_SELL_GREEN;
        } else {
            col = McUiPalette.TEXT_PRICE_GOLD;
        }
        drawScaledText(
                g,
                trim(msg, Math.round(nb.width() / 0.74f)),
                nb.x() + 2,
                nb.y() + 3,
                0.74f,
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
        PetNetworking.selectPet(petId, generation());
    }

    private void switchTab(String tab) {
        if (transitioningOut) {
            return;
        }
        localFeedback = "";
        clearReleaseConfirm();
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
                return buildGearSlotTooltip(GEAR_SLOT_LABELS[idx], gear, locked);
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

    private List<Component> buildGearSlotTooltip(String slotLabel, GearSlotEntry gear, boolean locked) {
        List<Component> tip = new ArrayList<>();
        if (locked) {
            tip.add(Component.literal(slotLabel + "スロット（使用不可）").withStyle(ChatFormatting.RED));
            tip.add(Component.literal("武器を装備できるのは狼・狐・猫・ウーパールーパーのみです").withStyle(ChatFormatting.GRAY));
            return tip;
        }
        if (!gear.occupied()) {
            tip.add(Component.literal(slotLabel + "スロット（空き）").withStyle(ChatFormatting.YELLOW));
            tip.add(Component.literal("下の「装備画面を開いて着脱」ボタンから装備できます").withStyle(ChatFormatting.GRAY));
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
        return List.of(Component.literal("27枠の拡張ペット装備GUIを開いて防具・武器を着脱").withStyle(ChatFormatting.GOLD));
    }

    private List<Component> classicTooltip() {
        return List.of(Component.literal("バニラ54枠のクラシック管理GUI（/pet classic）へ切替").withStyle(ChatFormatting.GOLD));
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
            float scale,
            int textArgb) {
        g.fill(x, y, x + w, y + h, McUiPalette.MICRO_TAG_BG);
        g.outline(x, y, w, h, McUiPalette.MICRO_TAG_SHADOW);
        String shown = trim(text, Math.max(4, Math.round((w - 4) / scale)));
        int tw = Math.round(font.width(shown) * scale);
        int tx = x + Math.max(1, (w - tw) / 2);
        int ty = y + Math.max(1, (h - Math.round(7 * scale)) / 2);
        drawScaledText(g, shown, tx, ty, scale, textArgb, true);
    }

    private void drawWrappedLightText(
            GuiGraphicsExtractor g,
            String text,
            int x,
            int y,
            int w,
            int h,
            float scale,
            int color) {
        if (text == null || text.isEmpty() || w <= 8 || h <= 6) {
            return;
        }
        int scaledMaxW = Math.max(12, (int) Math.floor(w / scale));
        List<FormattedCharSequence> lines = font.split(Component.literal(text), scaledMaxW);
        int lineH = 9;
        int maxLines = Math.max(1, (int) Math.floor(h / (lineH * scale)));
        g.enableScissor(x, y, x + w, y + h);
        try {
            var pose = g.pose();
            pose.pushMatrix();
            try {
                pose.translate(x, y);
                pose.scale(scale, scale);
                int shown = Math.min(lines.size(), maxLines);
                for (int i = 0; i < shown; i++) {
                    g.text(font, lines.get(i), 0, i * lineH, color, false);
                }
            } finally {
                pose.popMatrix();
            }
        } finally {
            g.disableScissor();
        }
    }

    private void drawScaledText(
            GuiGraphicsExtractor g,
            String text,
            int x,
            int y,
            float scale,
            int color,
            boolean shadow) {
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
            if (this.active) {
                this.extractDefaultSprite(g);
                int textCol = this.isHoveredOrFocused() ? 0xFFFFFFA0 : 0xFFFFFFFF;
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
            drawButtonLabel(g, font, label, x, y, w, h, McUiPalette.DISABLED_BTN_TEXT, false);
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
            int maxW = Math.max(8, w - 6);
            int rawW = font.width(label);
            if (rawW <= maxW) {
                int tx = x + Math.max(2, (w - rawW) / 2);
                int ty = y + Math.max(1, (h - 8) / 2);
                g.text(font, label, tx, ty, color, shadow);
                return;
            }
            float scale = Math.max(0.68f, (float) maxW / rawW);
            String shown = label;
            if (rawW * scale > maxW) {
                String ell = "…";
                int limit = Math.max(4, (int) Math.floor(maxW / scale) - font.width(ell));
                shown = font.plainSubstrByWidth(label, limit, false) + ell;
            }
            float scaledW = font.width(shown) * scale;
            float tx = x + Math.max(2.0f, (w - scaledW) * 0.5f);
            float ty = y + Math.max(1.0f, (h - 8.0f * scale) * 0.5f);
            var pose = g.pose();
            pose.pushMatrix();
            try {
                pose.translate(tx, ty);
                pose.scale(scale, scale);
                g.text(font, shown, 0, 0, color, shadow);
            } finally {
                pose.popMatrix();
            }
        }
    }
}
