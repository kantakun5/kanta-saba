package dev.fugu.companion.fabric.client;

import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;

/** Adds a direct "⚔ 戦闘画面" tab button above the top-right edge of the survival inventory. */
public final class InventoryCombatTabOverlay {
    private static final int BTN_WIDTH = 74;
    private static final int BTN_HEIGHT = 20;

    private InventoryCombatTabOverlay() {}

    public static void register() {
        ScreenEvents.AFTER_INIT.register(
                (client, screen, scaledWidth, scaledHeight) -> {
                    if (!(screen instanceof InventoryScreen)) {
                        return;
                    }
                    int[] pos = computePosition(screen, scaledWidth);
                    Button button =
                            Button.builder(
                                            Component.literal("⚔ 戦闘画面"),
                                            pressed -> openCombatMenu(client, screen))
                                    .bounds(pos[0], pos[1], BTN_WIDTH, BTN_HEIGHT)
                                    .tooltip(Tooltip.create(Component.literal("Fugu 戦闘メニューを開く (I)")))
                                    .build();
                    Screens.getWidgets(screen).add(button);
                    ScreenEvents.beforeExtract(screen)
                            .register(
                                    (s, graphics, mouseX, mouseY, tickProgress) -> {
                                        int[] updated = computePosition(s, s.width);
                                        button.setPosition(updated[0], updated[1]);
                                    });
                });
    }

    private static void openCombatMenu(Minecraft client, Screen returnScreen) {
        if (client == null || client.player == null) {
            return;
        }
        // setScreen only (never setScreenAndShow).
        client.gui.setScreen(new CombatMenuScreen(returnScreen));
    }

    private static int[] computePosition(Screen screen, int screenWidth) {
        int leftPos;
        int topPos;
        int imageWidth;
        if (screen instanceof AbstractContainerScreenAccessor acc) {
            leftPos = acc.fugu$leftPos();
            topPos = acc.fugu$topPos();
            imageWidth = acc.fugu$imageWidth();
        } else {
            imageWidth = 176;
            leftPos = (screenWidth - imageWidth) / 2;
            topPos = Math.max(4, (screen.height - 166) / 2);
        }
        int x = Math.max(4, Math.min(screenWidth - BTN_WIDTH - 4, leftPos + imageWidth - BTN_WIDTH));
        int y = topPos - BTN_HEIGHT - 2;
        if (y < 4) {
            y = 4;
        }
        return new int[] {x, y};
    }
}
