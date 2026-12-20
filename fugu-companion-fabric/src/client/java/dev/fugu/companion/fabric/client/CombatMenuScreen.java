package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.HintMode;
import dev.fugu.companion.client.combat.CombatClientSettings.ShoulderSide;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.CombatStatsSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dedicated Fugu Combat menu opened from the survival inventory button or {@code I}.
 * Displays a 3D player preview holding the job's main weapon, equipped 6 skill slots, stat
 * summary, server action controls, and client camera/FOV settings.
 */
public final class CombatMenuScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final float MODEL_SCALE = 0.0625f;

    private Button modeButton;
    private Button migrateButton;
    private Button dummyButton;
    private Button lifeFovLabelBtn;
    private Button combatFovLabelBtn;
    private Button rememberPerspBtn;
    private Button shoulderBtn;
    private Button hintModeBtn;
    private Button shoulderDistLabelBtn;
    private Button vfxDensityBtn;
    private Button virtualOffhandBtn;
    private Button damagePopupsBtn;
    private Button rangeTelegraphsBtn;
    private Button jobAurasBtn;
    private Button reticleHudBtn;
    private Button hudLayoutBtn;

    record RightPaneLayout(
            int rightX,
            int rightW,
            int halfW,
            int rowH,
            int rowStep,
            int sectionGap,
            int startY,
            int[] rowY,
            int bottomY) {}

    static RightPaneLayout computeRightPaneLayout(int width, int height) {
        int pad = 8;
        int rightW = Math.min(168, Math.max(138, width / 3));
        int rightX = width - rightW - pad;
        int halfW = (rightW - 4) / 2;
        boolean compactHeight = height < 294;
        int rowH = compactHeight ? 14 : 17;
        int rowStep = compactHeight ? 14 : 18;
        int sectionGap = compactHeight ? 16 : 20;
        int startY = compactHeight ? 28 : 34;
        int[] rowY = new int[14];
        int ry = startY;
        for (int i = 0; i < 4; i++) {
            rowY[i] = ry;
            ry += rowStep;
        }
        rowY[4] = ry;
        ry += sectionGap;
        for (int i = 5; i < 14; i++) {
            rowY[i] = ry;
            ry += rowStep;
        }
        int bottomY = rowY[13] + rowH;
        return new RightPaneLayout(
                rightX, rightW, halfW, rowH, rowStep, sectionGap, startY, rowY, bottomY);
    }

    private int previewX1;
    private int previewY1;
    private int previewX2;
    private int previewY2;
    private boolean draggingModel;
    private boolean hasCustomRotation;
    private float dragYawOffset;
    private float dragPitchOffset;
    private boolean renderFailed;

    public CombatMenuScreen(Screen ignoredReturnScreen) {
        super(Component.literal("Fugu 戦闘画面"));
    }

    @Override
    protected void init() {
        if (minecraft != null && minecraft.gameDirectory != null) {
            CombatClientSettings.get().ensureLoaded(minecraft.gameDirectory.toPath());
        }
        int pad = 8;
        int contentTop = 34;
        int leftW = Math.min(130, Math.max(102, width / 4));
        int rightW = Math.min(168, Math.max(138, width / 3));
        int leftX = pad;
        int rightX = width - rightW - pad;

        previewX1 = leftX;
        previewY1 = contentTop;
        previewX2 = leftX + leftW;
        previewY2 = Math.min(height - 40, contentTop + Math.max(104, (height - contentTop - 40) * 2 / 3));

        // Top bar
        int invW = width < 340 ? 112 : 146;
        int closeX = width - 54 - pad;
        addRenderableWidget(
                Button.builder(
                                Component.literal("🎒 通常インベントリへ戻る"),
                                btn -> backToInventory())
                        .bounds(pad, 6, invW, 20)
                        .build());
        BackToMenuButtonMath.Rect backRect =
                BackToMenuButtonMath.topBarBetween(width, pad + invW, closeX, 6, 20);
        if (!backRect.isEmpty()) {
            addRenderableWidget(
                    HubBackButtons.create(
                            this,
                            backRect,
                            "combat_hub",
                            () -> {
                                draggingModel = false;
                            }));
        }
        addRenderableWidget(
                Button.builder(Component.literal("閉じる"), btn -> onClose())
                        .bounds(closeX, 6, 54, 20)
                        .build());

        // Left pane bottom: Mode toggle
        modeButton =
                addRenderableWidget(
                        Button.builder(
                                        modeButtonLabel(),
                                        btn -> CombatNetworking.sendAction("MODE:TOGGLE"))
                                .bounds(leftX, Math.min(height - 26, previewY2 + 6), leftW, 20)
                                .tooltip(Tooltip.create(Component.literal("生活モード / 戦闘モードを切替 (G)")))
                                .build());

        // Right pane top: Server GUI & utility actions
        RightPaneLayout layout = computeRightPaneLayout(width, height);
        int rowH = layout.rowH();
        int halfW = layout.halfW();
        int[] rowY = layout.rowY();
        int ry = rowY[0];
        addRenderableWidget(
                Button.builder(
                                Component.literal("ロードアウト"),
                                btn -> openServerGui("OPEN:LOADOUT"))
                        .bounds(rightX, ry, halfW, rowH)
                        .build());
        addRenderableWidget(
                Button.builder(
                                Component.literal("スキル鍛冶"),
                                btn -> openServerGui("OPEN:FORGE"))
                        .bounds(rightX + halfW + 4, ry, halfW, rowH)
                        .build());
        ry = rowY[1];
        addRenderableWidget(
                Button.builder(
                                Component.literal("ルーンツリー"),
                                btn -> openRuneTree())
                        .bounds(rightX, ry, halfW, rowH)
                        .build());
        addRenderableWidget(
                Button.builder(
                                Component.literal("ジョブ選択"),
                                btn -> openServerGui("OPEN:CLASS"))
                        .bounds(rightX + halfW + 4, ry, halfW, rowH)
                        .build());
        ry = rowY[2];
        addRenderableWidget(
                Button.builder(
                                Component.literal("最強自動装備"),
                                btn -> CombatNetworking.sendAction("AUTO_EQUIP"))
                        .bounds(rightX, ry, halfW, rowH)
                        .build());
        addRenderableWidget(
                Button.builder(
                                Component.literal("コンボマクロ"),
                                btn -> openServerGui("OPEN:MACRO"))
                        .bounds(rightX + halfW + 4, ry, halfW, rowH)
                        .build());
        ry = rowY[3];
        migrateButton =
                addRenderableWidget(
                        Button.builder(
                                        migrateButtonLabel(),
                                        btn -> CombatNetworking.sendAction("MIGRATE_PAPER"))
                                .bounds(rightX, ry, rightW, rowH)
                                .tooltip(Tooltip.create(Component.literal("手持ち・インベントリの紙スキルを仮想ストレージへ無損失移行")))
                                .build());
        ry = rowY[4];
        dummyButton =
                addRenderableWidget(
                        new CombatDummyButton(
                                rightX, ry, rightW, rowH, dummyButtonLabel(), btn -> CombatNetworking.buyDummy()));
        dummyButton.setTooltip(dummyButtonTooltip());

        // Right pane bottom: Camera, FOV & Visual settings (persisted to combat.properties)
        CombatClientSettings settings = CombatClientSettings.get();
        int stepW = 20;
        int stdW = 32;
        int lblW = Math.max(44, rightW - stepW * 2 - stdW - 6);
        ry = rowY[5];
        addRenderableWidget(
                Button.builder(Component.literal("-"), btn -> {
                            settings.stepLifeFov(-5);
                            refreshDynamicLabels();
                        })
                        .bounds(rightX, ry, stepW, rowH)
                        .build());
        lifeFovLabelBtn =
                addRenderableWidget(
                        Button.builder(lifeFovLabel(), btn -> {
                                    settings.setLifeFov(0);
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX + stepW + 2, ry, lblW, rowH)
                                .build());
        lifeFovLabelBtn.active = false;
        addRenderableWidget(
                Button.builder(Component.literal("+"), btn -> {
                            settings.stepLifeFov(5);
                            refreshDynamicLabels();
                        })
                        .bounds(rightX + stepW + lblW + 4, ry, stepW, rowH)
                        .build());
        addRenderableWidget(
                Button.builder(Component.literal("標準"), btn -> {
                            settings.setLifeFov(0);
                            refreshDynamicLabels();
                        })
                        .bounds(rightX + stepW * 2 + lblW + 6, ry, stdW, rowH)
                        .build());

        ry = rowY[6];
        addRenderableWidget(
                Button.builder(Component.literal("-"), btn -> {
                            settings.stepCombatFov(-5);
                            refreshDynamicLabels();
                        })
                        .bounds(rightX, ry, stepW, rowH)
                        .build());
        combatFovLabelBtn =
                addRenderableWidget(
                        Button.builder(combatFovLabel(), btn -> {
                                    settings.setCombatFov(0);
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX + stepW + 2, ry, lblW, rowH)
                                .build());
        combatFovLabelBtn.active = false;
        addRenderableWidget(
                Button.builder(Component.literal("+"), btn -> {
                            settings.stepCombatFov(5);
                            refreshDynamicLabels();
                        })
                        .bounds(rightX + stepW + lblW + 4, ry, stepW, rowH)
                        .build());
        addRenderableWidget(
                Button.builder(Component.literal("標準"), btn -> {
                            settings.setCombatFov(0);
                            refreshDynamicLabels();
                        })
                        .bounds(rightX + stepW * 2 + lblW + 6, ry, stdW, rowH)
                        .build());

        ry = rowY[7];
        rememberPerspBtn =
                addRenderableWidget(
                        Button.builder(rememberLabel(), btn -> {
                                    settings.toggleRememberCombatPerspective();
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX, ry, rightW, rowH)
                                .build());

        ry = rowY[8];
        shoulderBtn =
                addRenderableWidget(
                        Button.builder(shoulderLabel(), btn -> {
                                    settings.toggleShoulderSide();
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX, ry, halfW, rowH)
                                .build());
        hintModeBtn =
                addRenderableWidget(
                        Button.builder(hintLabel(), btn -> {
                                    settings.cycleHintMode();
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX + halfW + 4, ry, halfW, rowH)
                                .build());

        ry = rowY[9];
        addRenderableWidget(
                Button.builder(Component.literal("-"), btn -> {
                            settings.stepShoulderDistance(-0.2);
                            refreshDynamicLabels();
                        })
                        .bounds(rightX, ry, stepW, rowH)
                        .build());
        shoulderDistLabelBtn =
                addRenderableWidget(
                        Button.builder(shoulderDistLabel(), btn -> {
                                    settings.setShoulderDistance(
                                            CombatClientSettings.DEFAULT_SHOULDER_DISTANCE);
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX + stepW + 2, ry, lblW, rowH)
                                .build());
        shoulderDistLabelBtn.active = false;
        addRenderableWidget(
                Button.builder(Component.literal("+"), btn -> {
                            settings.stepShoulderDistance(0.2);
                            refreshDynamicLabels();
                        })
                        .bounds(rightX + stepW + lblW + 4, ry, stepW, rowH)
                        .build());
        addRenderableWidget(
                Button.builder(Component.literal("標準"), btn -> {
                            settings.setShoulderDistance(
                                    CombatClientSettings.DEFAULT_SHOULDER_DISTANCE);
                            refreshDynamicLabels();
                        })
                        .bounds(rightX + stepW * 2 + lblW + 6, ry, stdW, rowH)
                        .build());

        ry = rowY[10];
        vfxDensityBtn =
                addRenderableWidget(
                        Button.builder(vfxDensityLabel(), btn -> {
                                    settings.cycleVfxDensity();
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX, ry, halfW, rowH)
                                .tooltip(vfxDensityTooltip())
                                .build());
        virtualOffhandBtn =
                addRenderableWidget(
                        Button.builder(virtualOffhandLabel(), btn -> {
                                    settings.toggleShowVirtualOffhand();
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX + halfW + 4, ry, halfW, rowH)
                                .tooltip(virtualOffhandTooltip())
                                .build());

        ry = rowY[11];
        damagePopupsBtn =
                addRenderableWidget(
                        Button.builder(damagePopupsLabel(), btn -> {
                                    settings.toggleShowDamagePopups();
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX, ry, halfW, rowH)
                                .tooltip(Tooltip.create(Component.literal("与ダメージ・会心・回復のフローティング数値表示を切替")))
                                .build());
        rangeTelegraphsBtn =
                addRenderableWidget(
                        Button.builder(rangeTelegraphsLabel(), btn -> {
                                    settings.toggleShowRangeTelegraphs();
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX + halfW + 4, ry, halfW, rowH)
                                .tooltip(Tooltip.create(Component.literal("スキル発動時の地面攻撃範囲・回復範囲リング表示を切替")))
                                .build());

        ry = rowY[12];
        jobAurasBtn =
                addRenderableWidget(
                        Button.builder(jobAurasLabel(), btn -> {
                                    settings.toggleShowJobAuras();
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX, ry, halfW, rowH)
                                .tooltip(Tooltip.create(Component.literal("戦闘モード中の職別オーラ粒子・コンボ/ULT刃輝演出を切替")))
                                .build());
        reticleHudBtn =
                addRenderableWidget(
                        Button.builder(reticleHudLabel(), btn -> {
                                    settings.toggleShowReticleHud();
                                    refreshDynamicLabels();
                                })
                                .bounds(rightX + halfW + 4, ry, halfW, rowH)
                                .tooltip(Tooltip.create(Component.literal("クロスヘア周辺のヒットマーカー・コンボ弧・連携重撃通知を切替")))
                                .build());

        ry = rowY[13];
        hudLayoutBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("HUD配置・サイズ編集"), btn -> openHudLayoutEditor())
                                .bounds(rightX, ry, rightW, rowH)
                                .tooltip(hudLayoutTooltip())
                                .build());
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, width, height, 0xEE080C14, 0xF0101726);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        try {
            refreshDynamicLabels();
            CombatStateSnapshot snap = CombatHudState.get().snapshot().orElse(null);

            // Header info strip
            int headerX = 162;
            int headerMaxRight = width - 70;
            if (headerMaxRight > headerX + 40) {
                if (snap == null) {
                    graphics.text(font, "状態: サーバー接続待機中", headerX, 12, 0xFF94A3B8, true);
                } else {
                    String job = snap.jobDisplay().isEmpty() ? snap.job() : snap.jobDisplay();
                    int textX = headerX;
                    if (!snap.job().isEmpty()) {
                        CombatSkillIcons.drawJobCrest(graphics, snap.job(), headerX, 10, 11, 1.0f);
                        textX += 14;
                    }
                    String info =
                            job
                                    + "  " + (snap.isCombatMode() ? "[戦闘]" : "[生活]")
                                    + "  魂:" + snap.souls() + "/" + snap.soulCap()
                                    + "  証:" + snap.proofs()
                                    + "  SP:" + snap.passivePoints();
                    int color = snap.isCombatMode() ? 0xFFFFB86C : 0xFF8BE9FD;
                    graphics.text(font, trim(info, Math.max(24, headerMaxRight - textX)), textX, 12, color, true);
                }
            }

            // Left pane: 3D Player Weapon Pose Preview
            graphics.fill(previewX1, previewY1, previewX2, previewY2, 0xB80E1420);
            graphics.outline(previewX1, previewY1, previewX2 - previewX1, previewY2 - previewY1, 0xFF3B4861);
            renderPlayerPreview(graphics, snap, mouseX, mouseY);
            String previewHint = draggingModel ? "回転中…" : "ドラッグで回転";
            graphics.centeredText(
                    font,
                    previewHint,
                    (previewX1 + previewX2) / 2,
                    previewY2 - 12,
                    0xFF7D8AA3);

            // Center pane: Equipped 6 slots + Stat summary
            int centerX = previewX2 + 8;
            int rightW = Math.min(168, Math.max(138, width / 3));
            int centerRight = width - rightW - 16;
            if (centerRight > centerX + 50) {
                renderCenterPane(graphics, snap, centerX, 34, centerRight, height - 10);
            }

            super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            if (!renderFailed) {
                renderFailed = true;
                LOG.warn("CombatMenuScreen render failed", t);
            }
        }
    }

    private void renderPlayerPreview(
            GuiGraphicsExtractor graphics, CombatStateSnapshot snap, int mouseX, int mouseY) {
        if (minecraft == null || minecraft.player == null) {
            return;
        }
        LocalPlayer player = minecraft.player;
        int boxW = previewX2 - previewX1;
        int boxH = previewY2 - previewY1;
        int scale = Math.max(24, Math.min(54, Math.min(boxW / 3, boxH * 2 / 5)));
        float centerX = (previewX1 + previewX2) * 0.5f;
        float centerY = (previewY1 + previewY2) * 0.5f;
        float lookX = hasCustomRotation ? centerX - dragYawOffset : (mouseX + centerX - 18f) * 0.5f;
        float lookY = hasCustomRotation ? centerY - dragPitchOffset : mouseY;

        ItemStack weapon = resolvePreviewWeapon(snap, player);
        ItemStack previous = player.getInventory().setSelectedItem(weapon);
        CombatMotionRuntime.setPreviewJobOverride(snap == null ? "" : snap.job());
        try {
            InventoryScreen.extractEntityInInventoryFollowsMouse(
                    graphics,
                    previewX1 + 4,
                    previewY1 + 4,
                    previewX2 - 4,
                    previewY2 - 14,
                    scale,
                    MODEL_SCALE,
                    lookX,
                    lookY,
                    player);
        } finally {
            CombatMotionRuntime.clearPreviewJobOverride();
            player.getInventory().setSelectedItem(previous);
        }
    }

    private static ItemStack resolvePreviewWeapon(CombatStateSnapshot snap, LocalPlayer player) {
        String icon = snap == null ? "" : snap.weaponIcon().toUpperCase(Locale.ROOT);
        Item item = switch (icon) {
            case "CROSSBOW" -> Items.CROSSBOW;
            case "BOW" -> Items.BOW;
            case "NETHERITE_SWORD" -> Items.NETHERITE_SWORD;
            case "DIAMOND_SWORD" -> Items.DIAMOND_SWORD;
            case "IRON_SWORD" -> Items.IRON_SWORD;
            case "GOLDEN_SWORD" -> Items.GOLDEN_SWORD;
            case "STONE_SWORD" -> Items.STONE_SWORD;
            case "WOODEN_SWORD" -> Items.WOODEN_SWORD;
            case "TRIDENT" -> Items.TRIDENT;
            case "MACE" -> Items.MACE;
            case "NETHERITE_AXE" -> Items.NETHERITE_AXE;
            case "DIAMOND_AXE" -> Items.DIAMOND_AXE;
            case "IRON_AXE" -> Items.IRON_AXE;
            case "GOLDEN_AXE" -> Items.GOLDEN_AXE;
            case "STONE_AXE" -> Items.STONE_AXE;
            case "WOODEN_AXE" -> Items.WOODEN_AXE;
            case "BLAZE_ROD" -> Items.BLAZE_ROD;
            case "BREEZE_ROD" -> Items.BREEZE_ROD;
            case "NETHERITE_HOE" -> Items.NETHERITE_HOE;
            case "DIAMOND_HOE" -> Items.DIAMOND_HOE;
            case "IRON_HOE" -> Items.IRON_HOE;
            case "GOLDEN_HOE" -> Items.GOLDEN_HOE;
            case "STONE_HOE" -> Items.STONE_HOE;
            case "WOODEN_HOE" -> Items.WOODEN_HOE;
            default -> null;
        };
        if (item != null) {
            return new ItemStack(item);
        }
        Item jobDefault = defaultPreviewWeaponForJob(snap == null ? "" : snap.job());
        if (jobDefault != null) {
            return new ItemStack(jobDefault);
        }
        ItemStack current = player.getInventory().getSelectedItem();
        return current.isEmpty() ? new ItemStack(Items.CROSSBOW) : current.copy();
    }

    private static Item defaultPreviewWeaponForJob(String jobId) {
        if (jobId == null || jobId.isBlank()) {
            return null;
        }
        return switch (jobId.toLowerCase(Locale.ROOT)) {
            case "hunter" -> Items.CROSSBOW;
            case "warrior" -> Items.NETHERITE_AXE;
            case "mage" -> Items.BLAZE_ROD;
            case "assassin" -> Items.DIAMOND_SWORD;
            case "priest" -> Items.MACE;
            case "necromancer" -> Items.NETHERITE_HOE;
            default -> null;
        };
    }

    private void renderCenterPane(
            GuiGraphicsExtractor graphics, CombatStateSnapshot snap, int x1, int y1, int x2, int y2) {
        int panelW = x2 - x1;
        graphics.fill(x1, y1, x2, y2, 0xA80E1420);
        graphics.outline(x1, y1, panelW, y2 - y1, 0xFF3B4861);
        graphics.text(font, "装備中スキル (6枠)", x1 + 6, y1 + 5, 0xFFE2E8F0, true);

        int y = y1 + 18;
        if (snap == null) {
            graphics.text(font, "戦闘状態未受信", x1 + 8, y + 4, 0xFF94A3B8, true);
            graphics.text(
                    font,
                    trim("サーバー参加後にスキルとステータスが表示されます", panelW - 16),
                    x1 + 8,
                    y + 18,
                    0xFF64748B,
                    true);
            return;
        }

        for (int slot = 0; slot < 6; slot++) {
            int rowH = 17;
            SkillSlotState s = snap.slot(slot).orElse(null);
            int border = s == null ? 0xFF334155 : rarityColor(s.rarity(), s.ult());
            graphics.fill(x1 + 5, y, x2 - 5, y + rowH - 2, 0xB0161E2E);
            graphics.outline(x1 + 5, y, panelW - 10, rowH - 2, border);
            String key = CombatKeyBindings.skillKeyLabel(slot);
            String slotLabel = slot == 5 ? "ULT" : String.valueOf(slot + 1);
            if (s == null || s.name().isEmpty()) {
                CombatSkillIcons.drawJobCrest(graphics, snap.job(), x1 + 8, y + 1, 12, 0.35f);
                graphics.text(
                        font,
                        "[" + key + "] 枠" + slotLabel + ": 未装備",
                        x1 + 24,
                        y + 4,
                        0xFF94A3B8,
                        true);
            } else {
                CombatSkillIcons.drawSkill(
                        graphics, s.id(), snap.job(), s.element(), x1 + 8, y + 1, 12, 1.0f);
                String evo = s.evolved() ? " ★" : "";
                String title = "[" + key + "] " + s.name() + evo + " Lv." + s.level();
                String meta =
                        (s.soulCost() > 0 ? "魂" + s.soulCost() + " " : "")
                                + String.format(Locale.ROOT, "%.1fs", s.cdMaxMs() / 1000.0);
                int metaW = font.width(meta);
                graphics.text(font, trim(title, Math.max(24, panelW - metaW - 37)), x1 + 24, y + 4, border, true);
                graphics.text(font, meta, x2 - 9 - metaW, y + 4, 0xFFCBD5E1, true);
            }
            y += rowH;
        }

        y += 4;
        if (y + 16 < y2) {
            graphics.text(
                    font,
                    "ストレージ: " + snap.storageCount() + "件  紙スキル: " + snap.paperSkillsCount() + "件",
                    x1 + 6,
                    y,
                    snap.paperSkillsCount() > 0 ? 0xFFFBBF24 : 0xFF94A3B8,
                    true);
            y += 13;
        }
        CombatStatsSnapshot st = snap.stats();
        String[] statLines = {
            String.format(Locale.ROOT, "攻撃 +%.0f%%  スキル +%.0f%%", st.damagePct(), st.skillDamagePct()),
            String.format(Locale.ROOT, "会心 %.1f%%  会心ダメ +%.0f%%", st.critChancePct(), st.critDamagePct()),
            String.format(Locale.ROOT, "CD短縮 %.0f%%  詠唱 +%.0f%%", st.cooldownPct(), st.castSpeedPct()),
            String.format(Locale.ROOT, "ソウルダメ +%.0f%%  属性 +%.0f%%", st.soulDamagePct(), st.elementDamagePct()),
            String.format(Locale.ROOT, "最大HP +%.0f%%  軽減 %.0f%%  移動 +%.0f%%", st.maxHealthPct(), st.damageReductionPct(), st.moveSpeedPct()),
            String.format(Locale.ROOT, "射程 +%.1f  回復 +%.0f%%  CC耐性 %.0f%%", st.skillRange(), st.healingPct(), st.ccResistPct())
        };
        for (String line : statLines) {
            if (y + 10 > y2 - 4) {
                break;
            }
            graphics.text(font, trim(line, panelW - 12), x1 + 6, y, 0xFFD6EEFF, true);
            y += 11;
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() == 0
                && event.x() >= previewX1
                && event.x() <= previewX2
                && event.y() >= previewY1
                && event.y() <= previewY2) {
            draggingModel = true;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (draggingModel) {
            hasCustomRotation = true;
            dragYawOffset = Math.max(-220f, Math.min(220f, dragYawOffset + (float) dx * 3.0f));
            dragPitchOffset = Math.max(-140f, Math.min(140f, dragPitchOffset + (float) dy * 2.5f));
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        draggingModel = false;
        return super.mouseReleased(event);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void backToInventory() {
        if (minecraft == null || minecraft.player == null) {
            onClose();
            return;
        }
        minecraft.gui.setScreen(new InventoryScreen(minecraft.player));
    }

    private void openHudLayoutEditor() {
        if (minecraft != null) {
            minecraft.gui.setScreen(new CombatHudLayoutScreen(this));
        }
    }

    private void openRuneTree() {
        if (!CombatTreeNetworking.openTree("combat")) {
            openServerGui("OPEN:PASSIVES");
        }
    }

    private void openServerGui(String action) {
        if (minecraft != null) {
            minecraft.gui.setScreen(null);
        }
        CombatNetworking.sendAction(action);
    }

    private void refreshDynamicLabels() {
        if (modeButton != null) {
            modeButton.setMessage(modeButtonLabel());
        }
        if (migrateButton != null) {
            migrateButton.setMessage(migrateButtonLabel());
        }
        if (dummyButton != null) {
            dummyButton.setMessage(dummyButtonLabel());
            dummyButton.setTooltip(dummyButtonTooltip());
            dummyButton.active = CombatHudState.get().isDummyPurchasable();
        }
        if (lifeFovLabelBtn != null) {
            lifeFovLabelBtn.setMessage(lifeFovLabel());
        }
        if (combatFovLabelBtn != null) {
            combatFovLabelBtn.setMessage(combatFovLabel());
        }
        if (rememberPerspBtn != null) {
            rememberPerspBtn.setMessage(rememberLabel());
        }
        if (shoulderBtn != null) {
            shoulderBtn.setMessage(shoulderLabel());
        }
        if (hintModeBtn != null) {
            hintModeBtn.setMessage(hintLabel());
        }
        if (shoulderDistLabelBtn != null) {
            shoulderDistLabelBtn.setMessage(shoulderDistLabel());
        }
        if (vfxDensityBtn != null) {
            vfxDensityBtn.setMessage(vfxDensityLabel());
            vfxDensityBtn.setTooltip(vfxDensityTooltip());
        }
        if (virtualOffhandBtn != null) {
            virtualOffhandBtn.setMessage(virtualOffhandLabel());
        }
        if (damagePopupsBtn != null) {
            damagePopupsBtn.setMessage(damagePopupsLabel());
        }
        if (rangeTelegraphsBtn != null) {
            rangeTelegraphsBtn.setMessage(rangeTelegraphsLabel());
        }
        if (jobAurasBtn != null) {
            jobAurasBtn.setMessage(jobAurasLabel());
        }
        if (reticleHudBtn != null) {
            reticleHudBtn.setMessage(reticleHudLabel());
        }
        if (hudLayoutBtn != null) {
            hudLayoutBtn.setTooltip(hudLayoutTooltip());
        }
    }

    private static Component dummyButtonLabel() {
        var shop = CombatHudState.get().snapshot().map(CombatStateSnapshot::dummyShop).orElse(null);
        if (shop == null || shop.priceMinor() <= 0L) {
            return Component.literal("訓練かかし入手 (未解放)");
        }
        long coins = shop.priceMinor() / 100L;
        if (CombatHudState.get().isDummyPurchasable()) {
            return Component.literal("訓練かかし購入 ¥" + coins);
        }
        if (CombatHudState.get().dummyRejectReason() != null) {
            return Component.literal("訓練かかし入手 (未解放)");
        }
        return Component.literal("訓練かかし (¥" + coins + ")");
    }

    private static Tooltip dummyButtonTooltip() {
        EquipmentRejectReason reject = CombatHudState.get().dummyRejectReason();
        var shop = CombatHudState.get().snapshot().map(CombatStateSnapshot::dummyShop).orElse(null);
        String text;
        if (reject == null) {
            text = "購入確定後は郵便で届きます: " + EquipmentRejectReason.CLAIM_HINT_JA;
        } else {
            text = reject.displayMessageJa();
            if (shop != null && !shop.traderLocationHint().isBlank()) {
                text += "\n" + shop.traderLocationHint();
            }
            if (shop != null && shop.ownedCount() > 0) {
                text += "\n所有 " + shop.ownedCount() + "/" + shop.maxOwned() + "体（上限あり）";
            }
        }
        return Tooltip.create(Component.literal(text));
    }

    private static Component modeButtonLabel() {
        boolean combat = CombatHudState.get().isCombatMode();
        return Component.literal(combat ? "🌿 生活モードへ" : "⚔ 戦闘モードへ");
    }

    private static Component migrateButtonLabel() {
        int count = CombatHudState.get().snapshot().map(CombatStateSnapshot::paperSkillsCount).orElse(0);
        return Component.literal(count > 0 ? "紙スキル取り込み (" + count + ")" : "紙スキル取り込み");
    }

    private static Component lifeFovLabel() {
        int v = CombatClientSettings.get().lifeFov();
        return Component.literal("生活FOV:" + (v <= 0 ? "標準" : v));
    }

    private static Component combatFovLabel() {
        int v = CombatClientSettings.get().combatFov();
        return Component.literal("戦闘FOV:" + (v <= 0 ? "標準" : v));
    }

    private static Component rememberLabel() {
        boolean on = CombatClientSettings.get().rememberCombatPerspective();
        return Component.literal("戦闘視点記憶: " + (on ? "ON" : "OFF"));
    }

    private static Component shoulderLabel() {
        ShoulderSide side = CombatClientSettings.get().shoulderSide();
        return Component.literal(side == ShoulderSide.RIGHT ? "肩: 右肩" : "肩: 左肩");
    }

    private static Component hintLabel() {
        HintMode mode = CombatClientSettings.get().hintMode();
        return Component.literal("ヒント: " + mode.name());
    }

    private static Component shoulderDistLabel() {
        double dist = CombatClientSettings.get().shoulderDistance();
        return Component.literal(String.format(Locale.ROOT, "肩距離: %.1fm", dist));
    }

    private static Component vfxDensityLabel() {
        VfxDensity density = CombatClientSettings.get().vfxDensity();
        String text =
                switch (density) {
                    case CLEAN -> "見やすい";
                    case FULL -> "フル";
                    case LOW -> "控えめ";
                };
        return Component.literal("演出: " + text);
    }

    private static Tooltip vfxDensityTooltip() {
        return Tooltip.create(
                Component.literal(
                        "見やすい: カメラ近接粒子を軽減しカットイン暗転を省略（推奨）\nフル: 全エフェクト・残像・カットイン演出を表示\n控えめ: 軌跡と軽量粒子のみ表示し視認性を最優先"));
    }

    private static Component virtualOffhandLabel() {
        boolean on = CombatClientSettings.get().showVirtualOffhand();
        return Component.literal("左手装備: " + (on ? "ON" : "OFF"));
    }

    private static Component damagePopupsLabel() {
        boolean on = CombatClientSettings.get().showDamagePopups();
        return Component.literal("ダメージ: " + (on ? "ON" : "OFF"));
    }

    private static Component rangeTelegraphsLabel() {
        boolean on = CombatClientSettings.get().showRangeTelegraphs();
        return Component.literal("範囲表示: " + (on ? "ON" : "OFF"));
    }

    private static Component jobAurasLabel() {
        boolean on = CombatClientSettings.get().showJobAuras();
        return Component.literal("職オーラ: " + (on ? "ON" : "OFF"));
    }

    private static Component reticleHudLabel() {
        boolean on = CombatClientSettings.get().showReticleHud();
        return Component.literal("照準HUD: " + (on ? "ON" : "OFF"));
    }

    private static Tooltip virtualOffhandTooltip() {
        return Tooltip.create(
                Component.literal("戦闘中かつ左手が空のとき職専用の仮想左手装備を表示（実アイテム所持時は実アイテム優先）"));
    }

    private static Tooltip hudLayoutTooltip() {
        HudPartConfig skill = CombatClientSettings.get().hudLayout(HudPart.SKILL_BAR);
        return Tooltip.create(
                Component.literal(
                        "ドラッグで技バー・操作ガイド・かかしDPSの位置・サイズ・透明度を設定（技"
                                + skill.scalePercent()
                                + "% / 透"
                                + skill.opacityPercent()
                                + "%）"));
    }

    private static int rarityColor(String rarity, boolean ult) {
        String r = rarity == null ? "" : rarity.toUpperCase(Locale.ROOT);
        return switch (r) {
            case "LEGENDARY" -> 0xFFFFB830;
            case "EPIC" -> 0xFFC055FF;
            case "RARE" -> 0xFF38BDF8;
            default -> ult ? 0xFFFF6B35 : 0xFF94A3B8;
        };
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

    /**
     * Dark-theme variant of {@code McGuiChrome.McLightDisabledButton}: enabled state keeps the
     * vanilla button sprite, while disabled state sinks into the dark combat menu palette instead
     * of a bright light-stone slab.
     */
    private static final class CombatDummyButton extends Button {
        CombatDummyButton(
                int x, int y, int width, int height, Component message, OnPress onPress) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
        }

        @Override
        protected void extractContents(
                GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            if (this.active) {
                this.extractDefaultSprite(g);
                this.extractDefaultLabel(
                        g.textRendererForWidget(this, GuiGraphicsExtractor.HoveredTextEffects.NONE));
                return;
            }
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            g.fill(x, y, x + w, y + h, 0xFF3C3C3C);
            g.outline(x, y, w, h, 0xFF1A1A1A);
            if (w >= 4 && h >= 4) {
                g.fill(x + 1, y + 1, x + w - 2, y + 2, 0xFF4A4A4A);
                g.fill(x + 1, y + 2, x + 2, y + h - 2, 0xFF4A4A4A);
                g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, 0xFF2A2A2A);
                g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, 0xFF2A2A2A);
            }
            Font font = Minecraft.getInstance().font;
            String label = trimLabel(font, getMessage().getString(), Math.max(8, w - 4));
            int tx = x + Math.max(2, (w - font.width(label)) / 2);
            int ty = y + Math.max(1, (h - 8) / 2);
            g.text(font, label, tx, ty, McUiPalette.DARK_TEXT_MUTED, false);
        }

        private static String trimLabel(Font font, String text, int maxWidth) {
            if (text == null || text.isEmpty() || maxWidth <= 0) {
                return "";
            }
            if (font.width(text) <= maxWidth) {
                return text;
            }
            int ellW = font.width("…");
            if (maxWidth <= ellW) {
                return font.plainSubstrByWidth(text, maxWidth);
            }
            return font.plainSubstrByWidth(text, maxWidth - ellW) + "…";
        }
    }
}
