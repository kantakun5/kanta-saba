package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.InventoryOverlayLayout;
import dev.fugu.companion.client.InventoryOverlayLayout.TopBarButtons;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;

/**
 * Adds the inventory stats toggle button ("数値: ON/OFF") to survival and creative inventory
 * screens, and the direct "⚔ 戦闘画面" tab button to the survival inventory screen.
 */
public final class InventoryCombatTabOverlay {
    private static final Component LABEL_ON = Component.literal("数値: ON");
    private static final Component LABEL_OFF = Component.literal("数値: OFF");

    private InventoryCombatTabOverlay() {}

    public static void register() {
        ScreenEvents.AFTER_INIT.register(
                (client, screen, scaledWidth, scaledHeight) -> {
                    if (!InventoryEnchantOverlay.isPlayerInventory(screen)) {
                        return;
                    }
                    if (client != null && client.gameDirectory != null) {
                        CombatClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
                    }
                    TopBarButtons layout = computeButtons(screen, scaledWidth, scaledHeight);
                    Button toggleButton =
                            Button.builder(
                                            toggleLabel(
                                                    CombatClientSettings.get()
                                                            .showInventoryStatsOverlay()),
                                            pressed -> {
                                                boolean next =
                                                        CombatClientSettings.get()
                                                                .toggleInventoryStatsOverlay();
                                                pressed.setMessage(toggleLabel(next));
                                            })
                                    .bounds(
                                            layout.toggleX(),
                                            layout.toggleY(),
                                            layout.toggleW(),
                                            layout.toggleH())
                                    .tooltip(
                                            Tooltip.create(
                                                    Component.literal(
                                                            "装備エンチャント・ルーン効果の表示を切り替え")))
                                    .build();
                    Screens.getWidgets(screen).add(toggleButton);

                    Button combatButton = null;
                    if (isSurvivalInventory(screen)) {
                        combatButton =
                                Button.builder(
                                                Component.literal("⚔ 戦闘画面"),
                                                pressed -> openCombatMenu(client, screen))
                                        .bounds(
                                                layout.combatX(),
                                                layout.combatY(),
                                                layout.combatW(),
                                                layout.combatH())
                                        .tooltip(
                                                Tooltip.create(
                                                        Component.literal("Fugu 戦闘メニューを開く (I)")))
                                        .build();
                        Screens.getWidgets(screen).add(combatButton);
                    }

                    Button combatButtonRef = combatButton;
                    ScreenEvents.beforeExtract(screen)
                            .register(
                                    (s, graphics, mouseX, mouseY, tickProgress) -> {
                                        TopBarButtons updated = computeButtons(s, s.width, s.height);
                                        toggleButton.setPosition(
                                                updated.toggleX(), updated.toggleY());
                                        Component expected =
                                                toggleLabel(
                                                        CombatClientSettings.get()
                                                                .showInventoryStatsOverlay());
                                        if (toggleButton.getMessage() != expected) {
                                            toggleButton.setMessage(expected);
                                        }
                                        if (combatButtonRef != null) {
                                            combatButtonRef.setPosition(
                                                    updated.combatX(), updated.combatY());
                                        }
                                    });
                });
    }

    static Component toggleLabel(boolean on) {
        return on ? LABEL_ON : LABEL_OFF;
    }

    private static boolean isCreativeInventory(Screen screen) {
        return screen instanceof CreativeModeInventoryScreen
                || "CreativeModeInventoryScreen".equals(screen.getClass().getSimpleName());
    }

    private static boolean isSurvivalInventory(Screen screen) {
        return screen instanceof InventoryScreen
                || "InventoryScreen".equals(screen.getClass().getSimpleName());
    }

    private static void openCombatMenu(Minecraft client, Screen returnScreen) {
        if (client == null || client.player == null) {
            return;
        }
        // setScreen only (never setScreenAndShow).
        client.gui.setScreen(new CombatMenuScreen(returnScreen));
    }

    private static TopBarButtons computeButtons(Screen screen, int screenWidth, int screenHeight) {
        boolean creative = isCreativeInventory(screen);
        int leftPos;
        int topPos;
        int imageWidth;
        if (screen instanceof AbstractContainerScreenAccessor acc) {
            leftPos = acc.fugu$leftPos();
            topPos = acc.fugu$topPos();
            imageWidth = acc.fugu$imageWidth();
        } else {
            imageWidth = creative ? 195 : 176;
            int imageHeight = creative ? 136 : 166;
            leftPos = (screenWidth - imageWidth) / 2;
            topPos = Math.max(InventoryOverlayLayout.TOP_MARGIN, (screenHeight - imageHeight) / 2);
        }
        return InventoryOverlayLayout.solveTopBarButtons(
                screenWidth, screenHeight, leftPos, topPos, imageWidth, creative);
    }
}
