package dev.fugu.companion.fabric.client.forge;

import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.forge.ForgeAction;
import dev.fugu.companion.client.forge.ForgeClientState;
import dev.fugu.companion.client.forge.ForgeLayoutMath;
import dev.fugu.companion.client.forge.ForgeLayoutMath.Layout;
import dev.fugu.companion.client.forge.ForgeLayoutMath.Rect;
import dev.fugu.companion.client.forge.ForgeSnapshot;
import dev.fugu.companion.client.forge.ForgeSnapshot.ForgePreview;
import dev.fugu.companion.client.forge.ForgeSnapshot.ForgeSequence;
import dev.fugu.companion.client.forge.ForgeSnapshot.MaterialEnchantChoice;
import dev.fugu.companion.client.forge.ForgeSnapshot.SlotEntry;
import dev.fugu.companion.client.forge.ForgeTugAnimator;
import dev.fugu.companion.client.forge.ForgeTugAnimator.TugFrame;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/**
 * Plan C v2 Minecraft-native stone & blacksmith wood screen ({@code 442x256}) for Enchant Forge
 * (B-202), featuring live AION 2-style 1-bar tug-of-war forging animation, 2D blacksmith hammer
 * strikes + sparks, zero neon glow, WCAG AA >= 4.5:1 contrast, and Mojang purple tooltips.
 */
public final class EnchantForgeScreen extends Screen implements HubMenuReturnGuard.LockAwareScreen {
    private static final int PARCHMENT_INK = 0xFF2B241B;
    private static final int PARCHMENT_MUTED = 0xFF4A4035;
    private static final int PARCHMENT_GREEN = 0xFF145E25;
    private static final int PARCHMENT_AMBER = 0xFF6E3B00;
    private static final int PARCHMENT_RED = 0xFF8B1A1A;
    private static final int STONE_INK_SECONDARY = 0xFF3F3F3F; // 6.22:1 on #C6C6C6
    private static final int DISABLED_INK_AA = 0xFF333333; // 5.26:1 on #A8A8A8
    private static final int EMPTY_HINT_BG = 0xFF26262A;

    private static final int TUG_FAIL_FILL = 0xFF9C2424;
    private static final int TUG_FAIL_HI = 0xFFC73E3E;
    private static final int TUG_WIN_FILL = 0xFF2B7E42;
    private static final int TUG_WIN_HI = 0xFF4CA864;
    private static final int TUG_GOLD_FILL = 0xFFC68A1E;
    private static final int TUG_GOLD_HI = 0xFFE8B44A;

    private static final long ARM_MIN_MS = 280L;
    private static final long ARM_MAX_MS = 5_000L;
    private static final int MAX_SPARKS = 64;
    private static final ItemStack ANVIL_STACK = new ItemStack(Items.ANVIL);

    private static final class Spark {
        float x, y, vx, vy;
        int life, maxLife, color;
    }

    private ForgeSnapshot snapshot;
    private Layout layout;
    private boolean selectMaterialMode;
    private int invPage;
    private int enchantScroll;
    private boolean skippedAnim;
    private long lastAttemptIdSeen = -1L;
    private int lastSparkStrike = -1;
    private final List<Spark> sparks = new ArrayList<>(MAX_SPARKS);
    private String armedTermsFp = "";
    private long armedAtMs;
    private String localNotice = "";
    private boolean localNoticeError;
    private boolean closedByServer;
    private boolean closeNotified;
    private BackToMenuButtonMath.Rect backToMenuRect = BackToMenuButtonMath.Rect.EMPTY;
    private Long testElapsedOverrideMs;
    private final Map<String, ItemStack> itemCache = new HashMap<>();

    // Widgets
    private ForgeToneButton modeBaseBtn;
    private ForgeToneButton modeMatBtn;
    private McLightDisabledButton prevPageBtn;
    private McLightDisabledButton nextPageBtn;
    private ForgeToneButton classicBtn;
    private ForgeToneButton baseClearBtn;
    private ForgeToneButton matClearBtn;
    private McLightDisabledButton selectAllBtn;
    private McLightDisabledButton clearSelBtn;
    private ForgeToneButton forgeCtaBtn;
    private ForgeToneButton continueBtn;
    private ForgeToneButton closeBtn;

    public EnchantForgeScreen(ForgeSnapshot initial) {
        super(Component.literal("エンチャント鍛造"));
        this.snapshot = initial;
        syncAttemptTracking(initial);
    }

    public void onSnapshotUpdated(ForgeSnapshot next) {
        if (next == null) {
            return;
        }
        int prevBaseSlot = this.snapshot == null ? -1 : this.snapshot.selectedBaseSlot();
        this.snapshot = next;
        syncAttemptTracking(next);
        if (!this.armedTermsFp.isEmpty()
                && (!ForgeSnapshot.PHASE_PREP.equals(next.phase())
                        || !this.armedTermsFp.equals(next.termsFingerprint()))) {
            this.armedTermsFp = "";
            this.localNotice = "";
            this.localNoticeError = false;
        }
        if (prevBaseSlot != next.selectedBaseSlot()
                && next.selectedBaseSlot() >= 0
                && next.selectedMaterialSlot() < 0) {
            this.selectMaterialMode = true;
        }
        syncWidgets();
    }

    private void syncAttemptTracking(ForgeSnapshot snap) {
        if (snap == null || snap.sequence() == null) {
            this.lastAttemptIdSeen = -1L;
            this.skippedAnim = false;
            this.lastSparkStrike = -1;
            this.sparks.clear();
            return;
        }
        long id = snap.sequence().attemptId();
        if (id != this.lastAttemptIdSeen) {
            this.lastAttemptIdSeen = id;
            this.skippedAnim = false;
            this.lastSparkStrike = -1;
            this.sparks.clear();
        }
    }

    public void markClosedByServer() {
        this.closedByServer = true;
    }

    @Override
    public boolean fuguCanReturnToMenu() {
        return snapshot == null || !ForgeSnapshot.PHASE_FORGING.equals(snapshot.phase());
    }

    @Override
    public String fuguReturnToMenuLockReason() {
        return fuguCanReturnToMenu() ? "" : "鍛造進行中はメニューへ戻れません";
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        clearWidgets();
        layout = ForgeLayoutMath.compute(this.width, this.height);

        backToMenuRect =
                BackToMenuButtonMath.floatingOrHeader(
                        width,
                        height,
                        layout.leftPanel().x(),
                        layout.leftPanel().y(),
                        layout.leftPanel().width(),
                        18,
                        layout.leftHeader().x(),
                        layout.leftHeader().y(),
                        layout.leftHeader().width(),
                        layout.leftHeader().height(),
                        0);
        if (!backToMenuRect.isEmpty()) {
            addRenderableWidget(
                    HubBackButtons.create(this, backToMenuRect, "enchant_forge", this::notifyServerCloseOnce));
        }

        Rect mb = layout.modeBaseBtn();
        modeBaseBtn =
                addRenderableWidget(
                        new ForgeToneButton(
                                mb.x(),
                                mb.y(),
                                mb.width(),
                                mb.height(),
                                Component.literal("①ベース"),
                                b -> {
                                    selectMaterialMode = false;
                                    syncWidgets();
                                },
                                Tone.STONE));
        Rect mm = layout.modeMatBtn();
        modeMatBtn =
                addRenderableWidget(
                        new ForgeToneButton(
                                mm.x(),
                                mm.y(),
                                mm.width(),
                                mm.height(),
                                Component.literal("②素材"),
                                b -> {
                                    selectMaterialMode = true;
                                    syncWidgets();
                                },
                                Tone.STONE));

        Rect pp = layout.prevPageBtn();
        prevPageBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                pp.x(),
                                pp.y(),
                                pp.width(),
                                pp.height(),
                                Component.literal("< 前"),
                                b -> {
                                    if (invPage > 0) {
                                        invPage--;
                                        syncWidgets();
                                    }
                                }));
        Rect np = layout.nextPageBtn();
        nextPageBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                np.x(),
                                np.y(),
                                np.width(),
                                np.height(),
                                Component.literal("次 >"),
                                b -> {
                                    int maxP = maxInvPage();
                                    if (invPage < maxP) {
                                        invPage++;
                                        syncWidgets();
                                    }
                                }));

        Rect cb = layout.classicBtn();
        classicBtn =
                addRenderableWidget(
                        new ForgeToneButton(
                                cb.x(),
                                cb.y(),
                                cb.width(),
                                cb.height(),
                                Component.literal("旧GUI"),
                                b -> {
                                    closedByServer = true;
                                    ForgeNetworking.sendAction(ForgeAction.openClassic());
                                    if (minecraft != null) {
                                        minecraft.gui.setScreen(null);
                                    }
                                },
                                Tone.STONE));

        Rect bc = layout.baseClearBtn();
        baseClearBtn =
                addRenderableWidget(
                        new ForgeToneButton(
                                bc.x(),
                                bc.y(),
                                bc.width(),
                                bc.height(),
                                Component.literal("×"),
                                b -> ForgeNetworking.sendAction(ForgeAction.clearBase()),
                                Tone.STONE));
        Rect mc = layout.matClearBtn();
        matClearBtn =
                addRenderableWidget(
                        new ForgeToneButton(
                                mc.x(),
                                mc.y(),
                                mc.width(),
                                mc.height(),
                                Component.literal("×"),
                                b -> ForgeNetworking.sendAction(ForgeAction.clearMaterial()),
                                Tone.STONE));

        Rect sa = layout.selectAllBtn();
        selectAllBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                sa.x(),
                                sa.y(),
                                sa.width(),
                                sa.height(),
                                Component.literal("全選択"),
                                b -> ForgeNetworking.sendAction(ForgeAction.selectAll())));
        Rect cs = layout.clearSelBtn();
        clearSelBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                cs.x(),
                                cs.y(),
                                cs.width(),
                                cs.height(),
                                Component.literal("解除"),
                                b -> ForgeNetworking.sendAction(ForgeAction.clearSelection())));
        Rect fc = layout.forgeCtaBtn();
        forgeCtaBtn =
                addRenderableWidget(
                        new ForgeToneButton(
                                fc.x(),
                                fc.y(),
                                fc.width(),
                                fc.height(),
                                Component.literal("金床で鍛造！"),
                                b -> onForgeCtaClicked(),
                                Tone.COPPER));

        Rect cont = layout.continueBtn();
        continueBtn =
                addRenderableWidget(
                        new ForgeToneButton(
                                cont.x(),
                                cont.y(),
                                cont.width(),
                                cont.height(),
                                Component.literal("続けて鍛造"),
                                b -> ForgeNetworking.sendAction(ForgeAction.resetPrep()),
                                Tone.EMERALD));
        Rect cls = layout.closeBtn();
        closeBtn =
                addRenderableWidget(
                        new ForgeToneButton(
                                cls.x(),
                                cls.y(),
                                cls.width(),
                                cls.height(),
                                Component.literal("閉じる"),
                                b -> onClose(),
                                Tone.STONE));

        syncWidgets();
    }

    private void syncWidgets() {
        if (layout == null || snapshot == null) {
            return;
        }
        boolean isPrep = ForgeSnapshot.PHASE_PREP.equals(snapshot.phase());
        boolean isForging = ForgeSnapshot.PHASE_FORGING.equals(snapshot.phase());
        boolean isResult = ForgeSnapshot.PHASE_RESULT.equals(snapshot.phase());

        int maxP = maxInvPage();
        if (invPage > maxP) {
            invPage = maxP;
        }
        int maxSc = Math.max(0, snapshot.materialEnchants().size() - ForgeLayoutMath.ENCHANT_VISIBLE_ROWS);
        if (enchantScroll > maxSc) {
            enchantScroll = maxSc;
        }

        modeBaseBtn.active = isPrep;
        modeMatBtn.active = isPrep;
        modeBaseBtn.setTone(!selectMaterialMode ? Tone.COPPER : Tone.STONE);
        modeMatBtn.setTone(selectMaterialMode ? Tone.BLUE : Tone.STONE);

        prevPageBtn.active = invPage > 0;
        nextPageBtn.active = invPage < maxP;
        classicBtn.active = !isForging;

        baseClearBtn.visible = isPrep && snapshot.selectedBaseSlot() >= 0;
        baseClearBtn.active = baseClearBtn.visible;
        matClearBtn.visible = isPrep && snapshot.selectedMaterialSlot() >= 0;
        matClearBtn.active = matClearBtn.visible;

        selectAllBtn.visible = isPrep;
        selectAllBtn.active = isPrep && !snapshot.materialEnchants().isEmpty();
        clearSelBtn.visible = isPrep;
        clearSelBtn.active = isPrep && snapshot.preview().selectedCount() > 0;

        forgeCtaBtn.visible = isPrep;
        ForgePreview p = snapshot.preview();
        forgeCtaBtn.active = isPrep && p.canStart();
        if (isArmedNow()) {
            forgeCtaBtn.setMessage(Component.literal("⚠再押で鍛造開始"));
            forgeCtaBtn.setTone(Tone.CRIMSON);
        } else {
            forgeCtaBtn.setMessage(Component.literal("金床で鍛造！"));
            forgeCtaBtn.setTone(p.materialHasCurse() ? Tone.CRIMSON : Tone.COPPER);
        }

        boolean showResultButtons = isResult || (isForging && skippedAnim);
        continueBtn.visible = showResultButtons;
        continueBtn.active = isResult;
        closeBtn.visible = showResultButtons;
        closeBtn.active = showResultButtons;
    }

    private boolean needsConfirmArm(ForgePreview p) {
        return p != null && (p.maxTargetLevel() >= 100 || p.materialHasCurse() || p.selectedCount() >= 2);
    }

    private boolean isArmedNow() {
        if (snapshot == null || armedTermsFp.isEmpty()) {
            return false;
        }
        long age = System.currentTimeMillis() - armedAtMs;
        return armedTermsFp.equals(snapshot.termsFingerprint()) && age <= ARM_MAX_MS;
    }

    private void onForgeCtaClicked() {
        if (snapshot == null || !snapshot.preview().canStart()) {
            return;
        }
        ForgePreview p = snapshot.preview();
        long now = System.currentTimeMillis();
        if (needsConfirmArm(p)) {
            if (!armedTermsFp.equals(snapshot.termsFingerprint()) || (now - armedAtMs) > ARM_MAX_MS) {
                armedTermsFp = snapshot.termsFingerprint();
                armedAtMs = now;
                localNotice = "高Lv/複数/呪い警告：5秒以内にもう一度押すと鍛造開始";
                localNoticeError = true;
                syncWidgets();
                return;
            }
            if ((now - armedAtMs) < ARM_MIN_MS) {
                return;
            }
        }
        armedTermsFp = "";
        localNotice = "";
        localNoticeError = false;
        syncWidgets();
        ForgeNetworking.sendAction(ForgeAction.startForge(snapshot.termsFingerprint()));
    }

    @Override
    public void tick() {
        super.tick();
        if (!armedTermsFp.isEmpty() && (System.currentTimeMillis() - armedAtMs) > ARM_MAX_MS) {
            armedTermsFp = "";
            localNotice = "";
            localNoticeError = false;
            syncWidgets();
        }
        // Advance sparks at 20 TPS
        if (!sparks.isEmpty()) {
            sparks.removeIf(sp -> {
                sp.x += sp.vx;
                sp.y += sp.vy;
                sp.vy += 0.28f;
                sp.vx *= 0.94f;
                sp.life++;
                return sp.life >= sp.maxLife;
            });
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, this.width, this.height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (layout == null || snapshot == null) {
            super.extractRenderState(g, mouseX, mouseY, partialTick);
            return;
        }

        McGuiChrome.drawTexturedContainerPanel(
                g,
                layout.leftPanel().x(),
                layout.leftPanel().y(),
                layout.leftPanel().width(),
                layout.leftPanel().height());
        McGuiChrome.drawTexturedContainerPanel(
                g,
                layout.rightPanel().x(),
                layout.rightPanel().y(),
                layout.rightPanel().width(),
                layout.rightPanel().height());

        List<Component> hoveredTooltip = null;
        renderLeftHeader(g);
        List<Component> invTip = renderInventoryGrid(g, mouseX, mouseY);
        if (invTip != null) {
            hoveredTooltip = invTip;
        }
        renderLeftPageAndFooter(g);

        renderRightHeader(g);
        if (ForgeSnapshot.PHASE_PREP.equals(snapshot.phase())) {
            List<Component> prepTip = renderPrepRight(g, mouseX, mouseY);
            if (prepTip != null) {
                hoveredTooltip = prepTip;
            }
        } else {
            renderForgingOrResultRight(g);
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);

        if (hoveredTooltip != null && !hoveredTooltip.isEmpty()) {
            g.setComponentTooltipForNextFrame(font, hoveredTooltip, mouseX, mouseY);
        }
    }

    private void renderLeftHeader(GuiGraphicsExtractor g) {
        Rect h = layout.leftHeader();
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), 0xFF9E4B1E);
        String lvTag = "鍛冶Lv." + snapshot.smithingLevel();
        int tagW = font.width(lvTag) + 6;
        int titleMaxW = Math.max(24, h.width() - tagW - 14);
        if (backToMenuRect != null
                && !backToMenuRect.isEmpty()
                && backToMenuRect.y() < h.y() + h.height()
                && backToMenuRect.bottom() > h.y()) {
            titleMaxW = Math.min(titleMaxW, Math.max(0, backToMenuRect.x() - (h.x() + 9) - 2));
        }
        g.text(
                font,
                trim("エンチャント鍛造", titleMaxW),
                h.x() + 9,
                h.y() + 7,
                McUiPalette.WOOD_HEADER_TEXT,
                true);
        int bx = h.right() - tagW - 3;
        int by = h.y() + 4;
        g.fill(bx, by, bx + tagW, by + 13, 0xCC1E1A16);
        g.outline(bx, by, tagW, 13, 0xFF6B5335);
        g.text(font, lvTag, bx + 3, by + 3, McUiPalette.DARK_GOLD, true);
    }

    private List<Component> renderInventoryGrid(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect w = layout.invWell();
        drawWell(g, w.x(), w.y(), w.width(), w.height());
        List<SlotEntry> list = snapshot.inventorySlots();
        if (list.isEmpty()) {
            g.fill(w.x() + 4, w.y() + 8, w.right() - 4, w.y() + 44, EMPTY_HINT_BG);
            g.outline(w.x() + 4, w.y() + 8, w.width() - 8, 36, 0xFF1A1816);
            g.text(font, trim("対象装備・素材なし", w.width() - 16), w.x() + 8, w.y() + 14, McUiPalette.DARK_TEXT_PRIMARY, true);
            g.text(font, trim("装備やエンチャ品を持参", w.width() - 16), w.x() + 8, w.y() + 28, McUiPalette.DARK_TEXT_MUTED, true);
            return null;
        }
        int start = invPage * ForgeLayoutMath.INV_PER_PAGE;
        List<Component> tip = null;
        for (int i = 0; i < ForgeLayoutMath.INV_PER_PAGE; i++) {
            int idx = start + i;
            Rect cell = layout.invCellRect(i);
            if (idx >= list.size()) {
                McGuiChrome.drawDenseSlotTile(g, cell.x(), cell.y(), cell.width(), cell.height(), false, true);
                continue;
            }
            SlotEntry e = list.get(idx);
            boolean isBase = e.slot() == snapshot.selectedBaseSlot();
            boolean isMat = e.slot() == snapshot.selectedMaterialSlot();
            boolean hov = cell.contains(mouseX, mouseY);
            boolean eligible = selectMaterialMode ? e.materialEligible() : e.baseEligible();
            McGuiChrome.drawDenseSlotTile(g, cell.x(), cell.y(), cell.width(), cell.height(), hov, !eligible);
            if (isBase) {
                g.outline(cell.x(), cell.y(), cell.width(), cell.height(), 0xFFE0A838);
            } else if (isMat) {
                g.outline(cell.x(), cell.y(), cell.width(), cell.height(), 0xFF4BA6D6);
            }
            int ix = cell.x() + (cell.width() - 16) / 2;
            int iy = cell.y() + 2;
            g.item(resolveItem(e.materialKey()), ix, iy);
            if (e.count() > 1) {
                String cnt = "x" + e.count();
                int cw = font.width(cnt);
                int cx = cell.right() - cw - 2;
                g.fill(cx - 1, cell.y() + 1, cell.right() - 1, cell.y() + 10, 0xCC1E1A16);
                g.text(font, cnt, cx, cell.y() + 2, 0xFFFFFFFF, true);
            }
            String tag;
            int tagCol;
            if (isBase) {
                tag = "本体";
                tagCol = McUiPalette.DARK_GOLD;
            } else if (isMat) {
                tag = "素材";
                tagCol = McUiPalette.DARK_AQUA;
            } else if (e.cursed()) {
                tag = "⚠呪";
                tagCol = McUiPalette.DARK_CORAL_RED;
            } else if (e.enchantCount() > 0) {
                tag = "★" + e.enchantCount();
                tagCol = McUiPalette.DARK_GREEN;
            } else {
                tag = "装備";
                tagCol = McUiPalette.DARK_TEXT_MUTED;
            }
            McGuiChrome.drawMicroPriceTag(
                    g, font, cell.x() + 2, cell.bottom() - 11, cell.width() - 4, 9, tag, tagCol);
            if (hov) {
                tip = buildSlotTooltip(e, isBase, isMat);
            }
        }
        return tip;
    }

    private List<Component> buildSlotTooltip(SlotEntry e, boolean isBase, boolean isMat) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(e.displayName()).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        if (!e.enchantSummary().isEmpty()) {
            lines.add(Component.literal(e.enchantSummary()).withStyle(ChatFormatting.AQUA));
        }
        if (e.durabilityPct() >= 0) {
            lines.add(Component.literal("耐久: " + e.durabilityPct() + "%").withStyle(ChatFormatting.GRAY));
        }
        if (e.cursed()) {
            lines.add(Component.literal("⚠ 呪い付き（素材にすると混入リスクあり）").withStyle(ChatFormatting.RED));
        }
        if (e.gachaPrize()) {
            lines.add(Component.literal("ガチャ品（査定タグ継承）").withStyle(ChatFormatting.DARK_GRAY));
        }
        if (isBase) {
            lines.add(Component.literal("▶ 現在ベース装備に選択中").withStyle(ChatFormatting.YELLOW));
        } else if (isMat) {
            lines.add(Component.literal("▶ 現在素材アイテムに選択中").withStyle(ChatFormatting.AQUA));
        } else {
            String hint =
                    selectMaterialMode
                            ? "左/右クリック: 素材にセット"
                            : "左クリック: ベース / 右クリック: 素材";
            lines.add(Component.literal(hint).withStyle(ChatFormatting.GREEN));
        }
        return lines;
    }

    private void renderLeftPageAndFooter(GuiGraphicsExtractor g) {
        Rect pr = layout.pageLabelRect();
        String pageTxt = (invPage + 1) + "/" + (maxInvPage() + 1);
        int px = pr.x() + Math.max(0, (pr.width() - font.width(pageTxt)) / 2);
        g.text(font, pageTxt, px, pr.y() + 4, McUiPalette.TEXT_TITLE, false);

        Rect lf = layout.leftFooter();
        String bal = ForgeLayoutMath.formatCoins(snapshot.balanceMinor(), snapshot.currencyScale());
        McGuiChrome.drawBalancePillWithEmerald(g, font, lf.x(), lf.y(), lf.width(), 15, bal);
        String xpLine = "所持XP: Lv." + snapshot.playerXpLevel();
        g.text(
                font,
                trim(xpLine, lf.width()),
                lf.x() + 2,
                lf.y() + 18,
                McUiPalette.TEXT_SELL_GREEN,
                false);
    }

    private void renderRightHeader(GuiGraphicsExtractor g) {
        Rect h = layout.rightHeader();
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), 0xFF3B4D9B);
        String title =
                switch (snapshot.phase()) {
                    case ForgeSnapshot.PHASE_FORGING -> "金床で鍛造中…!（せめぎ合い）";
                    case ForgeSnapshot.PHASE_RESULT -> "鍛造結果";
                    default -> "鍛造準備（直接移植・減衰合成）";
                };
        int maxW = Math.max(40, layout.classicBtn().x() - (h.x() + 10) - 4);
        g.text(font, trim(title, maxW), h.x() + 9, h.y() + 7, McUiPalette.WOOD_HEADER_TEXT, true);
    }

    private List<Component> renderPrepRight(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<Component> tip = null;
        // 1. Base & Material slot cards
        SlotEntry base = snapshot.findSlot(snapshot.selectedBaseSlot());
        SlotEntry mat = snapshot.findSlot(snapshot.selectedMaterialSlot());
        renderSelectedCard(g, layout.baseSlotCard(), "ベース装備", base, 0xFF9E4B1E);
        renderSelectedCard(g, layout.matSlotCard(), "素材(消費)", mat, 0xFF3B4D9B);
        if (base != null && layout.baseSlotCard().contains(mouseX, mouseY)) {
            tip = buildSlotTooltip(base, true, false);
        } else if (mat != null && layout.matSlotCard().contains(mouseX, mouseY)) {
            tip = buildSlotTooltip(mat, false, true);
        }

        Rect ab = layout.arrowBox();
        String arrow = "←";
        g.text(
                font,
                arrow,
                ab.x() + (ab.width() - font.width(arrow)) / 2,
                ab.y() + 13,
                McUiPalette.TEXT_PRICE_GOLD,
                false);
        String subArrow = "鍛造";
        g.text(
                font,
                subArrow,
                ab.x() + (ab.width() - font.width(subArrow)) / 2,
                ab.y() + 26,
                STONE_INK_SECONDARY,
                false);

        // 2. Material enchant selection list
        Rect ew = layout.enchantWell();
        drawWell(g, ew.x(), ew.y(), ew.width(), ew.height());
        List<MaterialEnchantChoice> choices = snapshot.materialEnchants();
        if (choices.isEmpty()) {
            g.fill(ew.x() + 4, ew.y() + 8, ew.right() - 4, ew.y() + 46, EMPTY_HINT_BG);
            g.outline(ew.x() + 4, ew.y() + 8, ew.width() - 8, 38, 0xFF1A1816);
            String hint =
                    mat == null
                            ? "左の所持品から①ベース装備・②素材を選択"
                            : "この素材には移植可能なエンチャントがありません";
            g.text(font, trim(hint, ew.width() - 16), ew.x() + 8, ew.y() + 14, McUiPalette.DARK_TEXT_PRIMARY, true);
            g.text(
                    font,
                    trim("※複数選択OK（2個目以降-8%）/ 幸運・シルク排他", ew.width() - 16),
                    ew.x() + 8,
                    ew.y() + 30,
                    McUiPalette.DARK_TEXT_MUTED,
                    true);
        } else {
            g.enableScissor(ew.x() + 1, ew.y() + 1, ew.right() - 1, ew.bottom() - 1);
            try {
                for (int i = 0; i < ForgeLayoutMath.ENCHANT_VISIBLE_ROWS; i++) {
                    int idx = enchantScroll + i;
                    if (idx >= choices.size()) {
                        break;
                    }
                    MaterialEnchantChoice c = choices.get(idx);
                    Rect rr = layout.enchantRowRect(i);
                    boolean hov = rr.contains(mouseX, mouseY);
                    int bg =
                            !c.selectable()
                                    ? 0xFF422828
                                    : (c.selected() ? (hov ? 0xFF264A2E : 0xFF224229) : (hov ? 0xFF3C3A37 : 0xFF302F2D));
                    g.fill(rr.x(), rr.y(), rr.right(), rr.bottom(), bg);
                    g.outline(rr.x(), rr.y(), rr.width(), rr.height(), c.selected() ? 0xFF75C975 : 0xFF1F1E1C);

                    String check = !c.selectable() ? "×" : (c.selected() ? "☑" : "☐");
                    int checkCol = !c.selectable() ? McUiPalette.DARK_CORAL_RED : (c.selected() ? McUiPalette.DARK_GREEN : McUiPalette.DARK_TEXT_MUTED);
                    g.text(font, check, rr.x() + 4, rr.y() + 5, checkCol, true);

                    String costTxt = ForgeLayoutMath.formatCoins(c.singleCostMinor(), snapshot.currencyScale());
                    int costW = font.width(costTxt);
                    g.text(font, costTxt, rr.right() - costW - 4, rr.y() + 5, McUiPalette.DARK_GOLD, true);

                    int nameX = rr.x() + 16;
                    int maxLvW = Math.max(36, rr.right() - costW - 10 - (nameX + 52));
                    String rawLvTxt =
                            !c.selectable()
                                    ? c.conflictReason()
                                    : (c.baseLevel() > 0
                                            ? c.baseLevel() + "+" + c.materialLevel() + "→" + c.previewNormalLevel()
                                            : "Lv." + c.materialLevel() + "→" + c.previewNormalLevel());
                    String lvTxt = trim(rawLvTxt, maxLvW);
                    int lvW = font.width(lvTxt);
                    int lvX = rr.right() - costW - 8 - lvW;
                    int nameMaxW = Math.max(24, lvX - nameX - 4);
                    g.text(
                            font,
                            trim(c.jaName(), nameMaxW),
                            nameX,
                            rr.y() + 5,
                            !c.selectable() ? McUiPalette.DARK_CORAL_RED : McUiPalette.DARK_TEXT_PRIMARY,
                            true);
                    g.text(
                            font,
                            lvTxt,
                            lvX,
                            rr.y() + 5,
                            !c.selectable() ? McUiPalette.DARK_CORAL_RED : McUiPalette.DARK_AQUA,
                            true);

                    if (hov) {
                        tip = buildChoiceTooltip(c);
                    }
                }
            } finally {
                g.disableScissor();
            }
            // Scrollbar if needed
            if (choices.size() > ForgeLayoutMath.ENCHANT_VISIBLE_ROWS) {
                int sbX = ew.right() - 6;
                int sbY = ew.y() + 3;
                int sbH = ew.height() - 6;
                g.fill(sbX, sbY, sbX + 4, sbY + sbH, 0xFF202020);
                int maxSc = choices.size() - ForgeLayoutMath.ENCHANT_VISIBLE_ROWS;
                int thumbH = Math.max(14, (sbH * ForgeLayoutMath.ENCHANT_VISIBLE_ROWS) / choices.size());
                int thumbY = sbY + ((sbH - thumbH) * enchantScroll) / Math.max(1, maxSc);
                g.fill(sbX, thumbY, sbX + 4, thumbY + thumbH, 0xFFD4961C);
            }
        }

        // 3. Parchment preview card
        renderPreviewParchment(g);
        return tip;
    }

    private List<Component> buildChoiceTooltip(MaterialEnchantChoice c) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(c.jaName()).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        if (c.baseLevel() > 0) {
            lines.add(
                    Component.literal("同種合体: ベース Lv." + c.baseLevel() + " + 素材 Lv." + c.materialLevel())
                            .withStyle(ChatFormatting.AQUA));
            lines.add(
                    Component.literal("通常成功 → Lv." + c.previewNormalLevel() + " (+50%)")
                            .withStyle(ChatFormatting.GREEN));
            lines.add(
                    Component.literal("大成功時 → Lv." + c.previewGreatLevel() + " (+75%)")
                            .withStyle(ChatFormatting.YELLOW));
        } else {
            lines.add(Component.literal("直接移植: 素材 Lv." + c.materialLevel()).withStyle(ChatFormatting.AQUA));
            lines.add(Component.literal("通常成功 → Lv." + c.previewNormalLevel()).withStyle(ChatFormatting.GREEN));
            lines.add(Component.literal("大成功時 → Lv." + c.previewGreatLevel() + " (+10%)").withStyle(ChatFormatting.YELLOW));
        }
        lines.add(
                Component.literal("単体費用: " + ForgeLayoutMath.formatCoins(c.singleCostMinor(), snapshot.currencyScale()))
                        .withStyle(ChatFormatting.GOLD));
        if (!c.selectable()) {
            lines.add(Component.literal("選択不可: " + c.conflictReason()).withStyle(ChatFormatting.RED));
        }
        return lines;
    }

    private void renderSelectedCard(GuiGraphicsExtractor g, Rect r, String label, SlotEntry entry, int accent) {
        g.fill(r.x(), r.y(), r.right(), r.bottom(), McUiPalette.CARD_BG);
        g.outline(r.x(), r.y(), r.width(), r.height(), McUiPalette.CARD_OUTLINE);
        g.fill(r.x() + 1, r.y() + 1, r.x() + 3, r.bottom() - 1, accent);
        g.text(font, label, r.x() + 6, r.y() + 4, McUiPalette.TEXT_TITLE, false);
        int sx = r.x() + 6;
        int sy = r.y() + 18;
        McGuiChrome.drawVanillaItemSlot(g, sx, sy, false, entry == null);
        if (entry != null) {
            g.item(resolveItem(entry.materialKey()), sx + 1, sy + 1);
            int tx = sx + 22;
            int maxW = Math.max(20, r.right() - 4 - tx);
            g.text(font, trim(entry.displayName(), maxW), tx, sy + 1, McUiPalette.TEXT_PRIMARY, false);
            String sub =
                    entry.cursed()
                            ? "⚠呪いあり (★" + entry.enchantCount() + ")"
                            : "エンチャ ★" + entry.enchantCount();
            g.text(
                    font,
                    trim(sub, maxW),
                    tx,
                    sy + 11,
                    entry.cursed() ? PARCHMENT_RED : STONE_INK_SECONDARY,
                    false);
        } else {
            g.text(font, "未選択", sx + 22, sy + 5, STONE_INK_SECONDARY, false);
        }
    }

    private void renderPreviewParchment(GuiGraphicsExtractor g) {
        Rect r = layout.previewCard();
        drawParchment(g, r.x(), r.y(), r.width(), r.height());
        ForgePreview p = snapshot.preview();
        int x = r.x() + 7;
        int w = r.width() - 14;

        if (p.selectedCount() <= 0) {
            boolean srvErr = snapshot.noticeError() && !snapshot.notice().isEmpty();
            String msg =
                    !localNotice.isEmpty()
                            ? localNotice
                            : (!snapshot.notice().isEmpty() ? snapshot.notice() : p.blockReason());
            int msgCol = (localNoticeError || srvErr) ? PARCHMENT_RED : PARCHMENT_INK;
            g.text(font, trim(msg, w), x, r.y() + 6, msgCol, false);
            g.text(
                    font,
                    trim("失敗: 耐久-25% / 大失敗(" + fmtPct(p.critFailPct()) + "): 耐久-25%+Lv-10%", w),
                    x,
                    r.y() + 19,
                    PARCHMENT_MUTED,
                    false);
            g.text(
                    font,
                    trim(
                            "鍛冶Lv." + snapshot.smithingLevel() + " 補正: 成功+" + fmtPct(snapshot.smithingSuccessBonusPct()) + " / 大成功+" + fmtPct(snapshot.smithingGreatBonusPct()),
                            w),
                    x,
                    r.y() + 32,
                    PARCHMENT_AMBER,
                    false);
            return;
        }

        String line1 =
                "成功率 " + fmtPct(p.finalSuccessPct())
                        + "  [基" + Math.round(p.baseSuccessPct())
                        + " -複" + Math.round(p.multiPenaltyPct())
                        + " +鍛" + Math.round(p.smithingBonusPct()) + "]";
        int rateCol = p.finalSuccessPct() >= 65.0 ? PARCHMENT_GREEN : (p.finalSuccessPct() >= 40.0 ? PARCHMENT_AMBER : PARCHMENT_RED);
        g.text(font, trim(line1, w), x, r.y() + 5, rateCol, false);

        String line2 =
                "大成功 " + fmtPct(p.greatSuccessPct()) + " / 大失敗 " + fmtPct(p.critFailPct()) + " (耐久-25%・Lv-10%)";
        g.text(font, trim(line2, w), x, r.y() + 16, PARCHMENT_MUTED, false);

        if (isArmedNow() && !localNotice.isEmpty()) {
            g.text(font, trim(localNotice, w), x, r.y() + 27, PARCHMENT_RED, false);
        } else if (snapshot.noticeError() && !snapshot.notice().isEmpty()) {
            g.text(font, trim(snapshot.notice(), w), x, r.y() + 27, PARCHMENT_RED, false);
        } else if (p.materialHasCurse()) {
            String cLine =
                    "⚠呪い混入: 成" + Math.round(p.curseRiskSuccessPct()) + "% / 敗" + Math.round(p.curseRiskFailPct()) + "% / 大敗" + Math.round(p.curseRiskCritFailPct()) + "%";
            g.text(font, trim(cLine, w), x, r.y() + 27, PARCHMENT_RED, false);
        } else if (!localNotice.isEmpty()) {
            g.text(font, trim(localNotice, w), x, r.y() + 27, localNoticeError ? PARCHMENT_RED : PARCHMENT_AMBER, false);
        } else if (!snapshot.notice().isEmpty()) {
            g.text(font, trim(snapshot.notice(), w), x, r.y() + 27, PARCHMENT_INK, false);
        } else {
            g.text(font, trim("保険なしガチンコ勝負 / 鍛冶スキルで成功率上昇", w), x, r.y() + 27, PARCHMENT_INK, false);
        }

        String costLine =
                "費用: " + ForgeLayoutMath.formatCoins(p.totalCostMinor(), snapshot.currencyScale())
                        + " + XP Lv." + p.requiredXpLevels()
                        + (!p.hasEnoughCoins() ? " (コイン不足)" : (!p.hasEnoughXp() ? " (XP不足)" : ""));
        g.text(
                font,
                trim(costLine, w),
                x,
                r.y() + 38,
                (p.hasEnoughCoins() && p.hasEnoughXp()) ? PARCHMENT_AMBER : PARCHMENT_RED,
                false);
    }

    private void renderForgingOrResultRight(GuiGraphicsExtractor g) {
        ForgeSequence seq = snapshot.sequence();
        boolean reduceMotion = FovClientSettings.reduceMotion();
        long elapsedMs;
        if (testElapsedOverrideMs != null) {
            elapsedMs = testElapsedOverrideMs;
        } else if (ForgeSnapshot.PHASE_RESULT.equals(snapshot.phase()) || skippedAnim || seq == null) {
            elapsedMs = seq == null ? 0L : seq.totalDurationMs();
        } else {
            elapsedMs = Math.max(0L, System.currentTimeMillis() - ForgeClientState.get().sequenceStartedAtMs());
        }
        TugFrame frame = ForgeTugAnimator.evaluateTug(seq, elapsedMs, reduceMotion);

        // Spawn spark burst when a new strike lands
        if (seq != null && !reduceMotion && frame.completedStrikes() > lastSparkStrike && frame.completedStrikes() > 0) {
            lastSparkStrike = frame.completedStrikes();
            spawnStageSparks(layout.stageBox(), frame.dangerIntensity() > 0.25f, frame.completedStrikes() >= frame.totalStrikes() && seq.isGreat());
        }

        renderForgeStage(g, seq, frame, reduceMotion);
        renderTugOfWarBar(g, seq, frame, reduceMotion);
        renderResultParchment(g, seq, frame);
    }

    private void renderForgeStage(GuiGraphicsExtractor g, ForgeSequence seq, TugFrame frame, boolean reduceMotion) {
        Rect st = layout.stageBox();
        int sx = Math.round(frame.shakePx());
        McGuiChrome.drawLanternWoodStall(g, st.x(), st.y(), st.width(), st.height());

        int cx = st.x() + st.width() / 2 + sx;
        int anvilY = st.bottom() - 34;

        // Centered 2x real Minecraft Anvil on the oak workbench counter
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(cx - 16f, anvilY - 4f);
            pose.scale(2.0f, 2.0f);
            g.item(ANVIL_STACK, 0, 0);
        } finally {
            pose.popMatrix();
        }

        // Base gear & donor material converging over the anvil
        if (seq != null) {
            float sep = 46f * (1f - frame.mergeProgress() * 0.88f);
            float bob = reduceMotion ? 0f : (float) Math.sin(frame.mergeProgress() * Math.PI * 6.0) * 2.5f;
            g.item(resolveItem(seq.baseMaterialKey()), Math.round(cx - sep - 8), Math.round(anvilY - 22 + bob));
            if (!frame.finished()) {
                g.item(resolveItem(seq.matMaterialKey()), Math.round(cx + sep - 8), Math.round(anvilY - 22 - bob));
            }
        }

        boolean showResultPlaque =
                seq != null && (frame.finished() || ForgeSnapshot.PHASE_RESULT.equals(snapshot.phase()));
        // 2D rotating blacksmith hammer swinging down onto the anvil (scissored inside stageBox; hidden once outcome plaque appears)
        if (!showResultPlaque) {
            g.enableScissor(st.x() + 1, st.y() + 1, st.right() - 1, st.bottom() - 1);
            pose.pushMatrix();
            try {
                pose.translate(cx + 30f, anvilY - 16f);
                pose.rotate((float) Math.toRadians(frame.hammerAngleDeg()));
                // Wooden handle
                g.fill(-3, -22, 1, 6, 0xFF7B5230);
                g.outline(-3, -22, 4, 28, 0xFF24170E);
                // Brass collar
                g.fill(-4, -24, 2, -19, 0xFFD4961C);
                // Heavy iron hammer head
                g.fill(-13, -31, 11, -21, 0xFF8C929A);
                g.fill(-12, -30, 10, -28, 0xFFC8CDD4);
                g.outline(-13, -31, 24, 10, 0xFF1F1E1C);
            } finally {
                pose.popMatrix();
                g.disableScissor();
            }
        }

        // Strike flash & forge sparks (authentic warm amber/red/gold, never neon)
        if (frame.strikeFlash() > 0.05f && !reduceMotion) {
            int alpha = Math.min(0x66, Math.round(frame.strikeFlash() * 0x66));
            int flashCol = (frame.dangerIntensity() > 0.3f ? 0x00CC3322 : 0x00FFBA44) | (alpha << 24);
            g.fill(st.x() + 2, st.y() + 2, st.right() - 2, st.bottom() - 2, flashCol);
        }
        if (!reduceMotion) {
            for (Spark sp : sparks) {
                int px = Math.round(sp.x);
                int py = Math.round(sp.y);
                if (px >= st.x() + 2 && px < st.right() - 3 && py >= st.y() + 2 && py < st.bottom() - 3) {
                    g.fill(px, py, px + 2, py + 2, sp.color);
                }
            }
        }

        // Opaque outcome plaque when finished
        if (showResultPlaque) {
            int pw = Math.min(st.width() - 24, 186);
            int ph = 24;
            int px = st.x() + (st.width() - pw) / 2;
            int py = st.y() + 10;
            int border =
                    seq.isGreat()
                            ? 0xFFE0A838
                            : (seq.isWin() ? 0xFF55C455 : (seq.isCritFail() ? 0xFFD93636 : 0xFFC45252));
            int txtCol =
                    seq.isGreat()
                            ? McUiPalette.DARK_GOLD
                            : (seq.isWin() ? McUiPalette.DARK_GREEN : McUiPalette.DARK_CORAL_RED);
            g.fill(px, py, px + pw, py + ph, 0xEB1A1816);
            g.outline(px, py, pw, ph, border);
            String head = trim(seq.resultHeadline(), pw - 8);
            g.text(font, head, px + (pw - font.width(head)) / 2, py + 8, txtCol, true);
        } else if (frame.inFinalCharge()) {
            String charge = "渾身の最終打…!";
            int cw = font.width(charge) + 12;
            int cxBox = st.x() + (st.width() - cw) / 2;
            g.fill(cxBox, st.y() + 3, cxBox + cw, st.y() + 16, 0xCC1E1A16);
            g.outline(cxBox, st.y() + 3, cw, 13, 0xFFD4961C);
            g.text(font, charge, cxBox + 6, st.y() + 6, McUiPalette.DARK_GOLD, true);
        }
    }

    private void renderTugOfWarBar(GuiGraphicsExtractor g, ForgeSequence seq, TugFrame frame, boolean reduceMotion) {
        Rect box = layout.tugBarBox();
        Rect tr = layout.tugTrackRect();
        g.fill(box.x(), box.y(), box.right(), box.bottom(), McUiPalette.CARD_BG);
        int boxBorder = frame.dangerIntensity() > 0.35f ? 0xFF9C2424 : McUiPalette.CARD_OUTLINE;
        g.outline(box.x(), box.y(), box.width(), box.height(), boxBorder);

        // Top row labels: Left 崩壊 <-> Center strike status <-> Right 成功
        g.text(font, "崩壊", tr.x(), box.y() + 3, PARCHMENT_RED, false);
        String mid =
                frame.finished()
                        ? (seq != null && seq.isWin() ? "錬成確定！" : "崩壊確定…")
                        : (frame.inFinalCharge()
                                ? "打撃 " + frame.completedStrikes() + "/" + frame.totalStrikes() + " 溜め中…"
                                : "打撃 " + frame.completedStrikes() + "/" + frame.totalStrikes() + " せめぎ合い");
        g.text(font, mid, tr.x() + (tr.width() - font.width(mid)) / 2, box.y() + 3, PARCHMENT_INK, false);
        String rightLbl = "成功";
        g.text(font, rightLbl, tr.right() - font.width(rightLbl), box.y() + 3, PARCHMENT_GREEN, false);

        // Track background
        g.fill(tr.x(), tr.y(), tr.right(), tr.bottom(), 0xFF1A1816);
        g.outline(tr.x(), tr.y(), tr.width(), tr.height(), 0xFF24170E);

        int innerX = tr.x() + 2;
        int innerY = tr.y() + 2;
        int innerW = tr.width() - 4;
        int innerH = tr.height() - 4;
        int splitPx = Math.max(0, Math.min(innerW, Math.round((frame.tugValue() / 100.0f) * innerW)));

        // Left side (red collapse push) occupies [0..splitPx] when tugValue is low? Wait: Left=崩壊(0), Right=成功(100)!
        // As tugValue moves RIGHT toward 100 (成功), the green/gold SUCCESS force expands from RIGHT OR from LEFT?
        // Intuitive tug-of-war: Left edge = 崩壊(0), Right edge = 成功(100).
        // Marker moves RIGHT toward 成功: left of marker is GREEN/GOLD progress pushing right, OR left is RED pulling left & right is GREEN pulling right.
        // Best AION-style clarity:
        // - Left side [0 .. splitPx] = SUCCESS energy pushing from left to right? No! Label left=崩壊, right=成功:
        //   When marker is near 100 (right/成功), the SUCCESS side (green/gold) dominates the bar!
        //   When marker is near 0 (left/崩壊), the COLLAPSE side (crimson) dominates the bar!
        //   So: [0 .. splitPx] = GREEN/GOLD (width = tugValue%), [splitPx .. innerW] = CRIMSON (width = 100 - tugValue%)!
        //   Wait check left/right labels if [0..splitPx] is green: at tugValue=100, whole bar is green and hits right label "成功"!
        //   At tugValue=0, whole bar is crimson and hits left label "崩壊"!
        //   YES! That makes 100% instant visual sense: pushing right fills the bar with emerald/gold toward 成功; losing pushes back left filling with crimson toward 崩壊!
        boolean goldMode = (seq != null && seq.isGreat() && frame.tugValue() >= 80f) || frame.triumphIntensity() > 0.5f;
        int winFill = goldMode ? TUG_GOLD_FILL : TUG_WIN_FILL;
        int winHi = goldMode ? TUG_GOLD_HI : TUG_WIN_HI;
        if (splitPx > 0) {
            g.fill(innerX, innerY, innerX + splitPx, innerY + innerH, winFill);
            g.fill(innerX, innerY, innerX + splitPx, innerY + 3, winHi);
        }
        if (splitPx < innerW) {
            g.fill(innerX + splitPx, innerY, innerX + innerW, innerY + innerH, TUG_FAIL_FILL);
            g.fill(innerX + splitPx, innerY, innerX + innerW, innerY + 3, TUG_FAIL_HI);
        }

        // Subtle crack lines inside crimson zone when danger is high
        if (frame.dangerIntensity() > 0.25f && splitPx < innerW - 12) {
            int crackX = innerX + splitPx + 6;
            g.fill(crackX, innerY + 2, crackX + 2, innerY + 7, 0xFF2B0A0A);
            g.fill(crackX + 2, innerY + 6, crackX + 5, innerY + 11, 0xFF2B0A0A);
        }

        // Center 50% equilibrium notch
        int midX = innerX + innerW / 2;
        g.fill(midX, innerY, midX + 1, innerY + innerH, 0x88FFFFFF);

        // Clashing boundary diamond marker
        int mkX = Math.max(innerX + 2, Math.min(innerX + innerW - 3, innerX + splitPx));
        g.fill(mkX - 3, innerY - 1, mkX + 3, innerY + innerH + 1, 0xFF24170E);
        g.fill(mkX - 2, innerY, mkX + 2, innerY + innerH, 0xFFFFE066);
        g.fill(mkX - 1, innerY + 2, mkX + 1, innerY + innerH - 2, 0xFFFFFFFF);
    }

    private void renderResultParchment(GuiGraphicsExtractor g, ForgeSequence seq, TugFrame frame) {
        Rect r = layout.resultCard();
        drawParchment(g, r.x(), r.y(), r.width(), r.height());
        int x = r.x() + 7;
        int w = r.width() - 14;
        if (seq == null) {
            return;
        }
        boolean showFinal = frame.finished() || ForgeSnapshot.PHASE_RESULT.equals(snapshot.phase());
        if (!showFinal) {
            g.text(font, "金床でカンカン鍛造中… 結果を見守っています", x, r.y() + 6, PARCHMENT_AMBER, false);
            g.text(font, trim("※途中で画面を閉じてもサーバーで結果が確定します", w), x, r.y() + 18, PARCHMENT_MUTED, false);
            g.text(font, "SPACE: 演出スキップ / F9: 演出軽減", x, r.y() + 30, PARCHMENT_INK, false);
            return;
        }
        int headCol = seq.isWin() ? (seq.isGreat() ? PARCHMENT_AMBER : PARCHMENT_GREEN) : PARCHMENT_RED;
        g.text(font, trim(seq.resultHeadline() + "  " + seq.baseDisplayName(), w), x, r.y() + 5, headCol, false);
        g.text(font, trim(seq.resultDetail(), w), x, r.y() + 17, PARCHMENT_INK, false);
        String third =
                seq.curseInflicted()
                        ? "⚠ 素材の呪いがベース装備へ混入しました！"
                        : (seq.isWin()
                                ? "鍛冶スキルへ経験値記録済み（将来スキル連動）"
                                : "耐久 -" + seq.durabilityLostPct() + "%（装備ロストなし・鍛冶経験値記録）");
        g.text(font, trim(third, w), x, r.y() + 29, seq.curseInflicted() ? PARCHMENT_RED : PARCHMENT_MUTED, false);
    }

    private void spawnStageSparks(Rect st, boolean danger, boolean greatBurst) {
        int cx = st.x() + st.width() / 2;
        int cy = st.bottom() - 36;
        int count = greatBurst ? 22 : 12;
        for (int i = 0; i < count && sparks.size() < MAX_SPARKS; i++) {
            Spark sp = new Spark();
            double ang = -Math.PI * (0.12 + 0.76 * ((i + 0.5) / count));
            float spd = 1.8f + (i % 4) * 0.85f;
            sp.x = cx + ((i % 3) - 1) * 3f;
            sp.y = cy;
            sp.vx = (float) (Math.cos(ang) * spd);
            sp.vy = (float) (Math.sin(ang) * spd) - 0.8f;
            sp.life = 0;
            sp.maxLife = 12 + (i % 8);
            sp.color =
                    greatBurst
                            ? (i % 2 == 0 ? 0xFFFFE066 : 0xFFFFAA00)
                            : (danger ? (i % 2 == 0 ? 0xFFE04433 : 0xFFFF8833) : (i % 2 == 0 ? 0xFFFFBB44 : 0xFFFFE680));
            sparks.add(sp);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (layout == null || snapshot == null || !ForgeSnapshot.PHASE_PREP.equals(snapshot.phase())) {
            return false;
        }
        double mx = event.x();
        double my = event.y();
        int btn = event.button();

        // Inventory grid clicks: left = base (or active mode), right = material
        if ((btn == 0 || btn == 1) && layout.invWell().contains(mx, my)) {
            int start = invPage * ForgeLayoutMath.INV_PER_PAGE;
            List<SlotEntry> list = snapshot.inventorySlots();
            for (int i = 0; i < ForgeLayoutMath.INV_PER_PAGE; i++) {
                int idx = start + i;
                if (idx >= list.size()) {
                    break;
                }
                if (layout.invCellRect(i).contains(mx, my)) {
                    SlotEntry e = list.get(idx);
                    boolean pickMaterial = (btn == 1) || (btn == 0 && selectMaterialMode);
                    if (pickMaterial) {
                        ForgeNetworking.sendAction(ForgeAction.selectMaterial(e.slot()));
                    } else {
                        ForgeNetworking.sendAction(ForgeAction.selectBase(e.slot()));
                    }
                    return true;
                }
            }
        }

        // Enchant choice rows
        if (layout.enchantWell().contains(mx, my) && btn == 0) {
            List<MaterialEnchantChoice> choices = snapshot.materialEnchants();
            for (int i = 0; i < ForgeLayoutMath.ENCHANT_VISIBLE_ROWS; i++) {
                int idx = enchantScroll + i;
                if (idx >= choices.size()) {
                    break;
                }
                if (layout.enchantRowRect(i).contains(mx, my)) {
                    MaterialEnchantChoice c = choices.get(idx);
                    if (c.selectable()) {
                        ForgeNetworking.sendAction(ForgeAction.toggleEnchant(c.key()));
                    }
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0.0
                && layout != null
                && snapshot != null
                && ForgeSnapshot.PHASE_PREP.equals(snapshot.phase())
                && layout.enchantWell().contains(mouseX, mouseY)) {
            int maxSc = Math.max(0, snapshot.materialEnchants().size() - ForgeLayoutMath.ENCHANT_VISIBLE_ROWS);
            if (maxSc > 0) {
                enchantScroll = Math.max(0, Math.min(maxSc, enchantScroll + (scrollY < 0 ? 1 : -1)));
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE
                && snapshot != null
                && ForgeSnapshot.PHASE_FORGING.equals(snapshot.phase())) {
            return true;
        }
        if (event.key() == GLFW.GLFW_KEY_F9) {
            FovClientSettings.toggleReduceMotion();
            if (FovClientSettings.reduceMotion()) {
                sparks.clear();
            }
            return true;
        }
        if (event.key() == GLFW.GLFW_KEY_SPACE
                && snapshot != null
                && ForgeSnapshot.PHASE_FORGING.equals(snapshot.phase())) {
            skippedAnim = true;
            syncWidgets();
            return true;
        }
        return super.keyPressed(event);
    }

    private void notifyServerCloseOnce() {
        if (closeNotified) {
            return;
        }
        closeNotified = true;
        if (!closedByServer) {
            ForgeNetworking.sendAction(ForgeAction.close());
        }
    }

    @Override
    public void onClose() {
        notifyServerCloseOnce();
        super.onClose();
    }

    @Override
    public void removed() {
        notifyServerCloseOnce();
        itemCache.clear();
        super.removed();
    }

    private int maxInvPage() {
        if (snapshot == null || snapshot.inventorySlots().isEmpty()) {
            return 0;
        }
        return (snapshot.inventorySlots().size() - 1) / ForgeLayoutMath.INV_PER_PAGE;
    }

    private static void drawWell(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, McUiPalette.WELL_BG);
        g.fill(x, y, x + w, y + 1, McUiPalette.SLOT_SHADOW);
        g.fill(x, y + 1, x + 1, y + h, McUiPalette.SLOT_SHADOW);
        g.fill(x + 1, y + h - 1, x + w, y + h, McUiPalette.SLOT_LIGHT);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, McUiPalette.SLOT_LIGHT);
    }

    private static void drawParchment(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, McUiPalette.PARCHMENT_BG);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, McUiPalette.PARCHMENT_LIGHT);
        g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, McUiPalette.PARCHMENT_SHADOW);
        g.outline(x, y, w, h, McUiPalette.PARCHMENT_BORDER);
    }

    private ItemStack resolveItem(String materialKey) {
        String key = (materialKey == null || materialKey.isBlank()) ? "minecraft:iron_sword" : materialKey.trim().toLowerCase(Locale.ROOT);
        ItemStack cached = itemCache.get(key);
        if (cached != null) {
            return cached;
        }
        ItemStack resolved = new ItemStack(Items.IRON_SWORD);
        try {
            Identifier id = Identifier.parse(key);
            Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.IRON_SWORD);
            if (item != Items.AIR) {
                resolved = new ItemStack(item);
            }
        } catch (RuntimeException ignored) {
            // fallback to iron sword
        }
        if (itemCache.size() < 128) {
            itemCache.put(key, resolved);
        }
        return resolved;
    }

    private static String fmtPct(double v) {
        return String.format(Locale.US, "%.1f%%", Math.max(0.0, Math.min(100.0, v)));
    }

    private String trim(String text, int maxWidth) {
        if (text == null || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ell = "…";
        int limit = maxWidth - font.width(ell);
        return limit <= 0 ? ell : font.plainSubstrByWidth(text, limit, false) + ell;
    }

    // Test hooks for clientBot verification
    public void setTestElapsedOverrideMs(Long ms) {
        this.testElapsedOverrideMs = ms;
    }

    public ForgeSnapshot snapshotForTest() {
        return this.snapshot;
    }

    private enum Tone {
        STONE(0xFF5A5855, 0xFF6E6B67, 0xFF7D7A76, 0xFF3A3937, 0xFF1F1E1C, 0xFFF2F2F2),
        COPPER(0xFF8C441B, 0xFFA45224, 0xFFB86B3D, 0xFF57280E, 0xFF241208, 0xFFFFF7E6),
        BLUE(0xFF334987, 0xFF425DA6, 0xFF637EC4, 0xFF1E2D57, 0xFF111933, 0xFFF2F6FF),
        EMERALD(0xFF286B38, 0xFF348246, 0xFF52A865, 0xFF174222, 0xFF0E2915, 0xFFF2FFF5),
        CRIMSON(0xFF8A2222, 0xFFA62D2D, 0xFFC44D4D, 0xFF541212, 0xFF2B0909, 0xFFFFF2F2);

        final int bg, hoverBg, hi, lo, border, text;

        Tone(int bg, int hoverBg, int hi, int lo, int border, int text) {
            this.bg = bg;
            this.hoverBg = hoverBg;
            this.hi = hi;
            this.lo = lo;
            this.border = border;
            this.text = text;
        }
    }

    private static final class ForgeToneButton extends Button {
        private Tone tone;

        ForgeToneButton(int x, int y, int w, int h, Component msg, OnPress onPress, Tone tone) {
            super(x, y, w, h, msg, onPress, DEFAULT_NARRATION);
            this.tone = tone;
        }

        void setTone(Tone next) {
            this.tone = next;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            Font f = Minecraft.getInstance().font;
            if (!this.active) {
                g.fill(x, y, x + w, y + h, McUiPalette.DISABLED_BTN_BG);
                g.fill(x + 1, y + 1, x + w - 1, y + 2, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, McUiPalette.DISABLED_BTN_DARK);
                g.outline(x, y, w, h, McUiPalette.DISABLED_BTN_OUTLINE);
                String txt = getMessage().getString();
                g.text(f, txt, x + (w - f.width(txt)) / 2, y + (h - 8) / 2, DISABLED_INK_AA, false);
                return;
            }
            boolean hov = isHoveredOrFocused();
            g.fill(x, y, x + w, y + h, hov ? tone.hoverBg : tone.bg);
            g.fill(x + 1, y + 1, x + w - 1, y + 2, tone.hi);
            g.fill(x + 1, y + 2, x + 2, y + h - 1, tone.hi);
            g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, tone.lo);
            g.fill(x + w - 2, y + 2, x + w - 1, y + h - 1, tone.lo);
            g.outline(x, y, w, h, hov ? 0xFFE8D8B0 : tone.border);
            String txt = getMessage().getString();
            g.text(f, txt, x + (w - f.width(txt)) / 2, y + (h - 8) / 2, tone.text, true);
        }
    }
}
