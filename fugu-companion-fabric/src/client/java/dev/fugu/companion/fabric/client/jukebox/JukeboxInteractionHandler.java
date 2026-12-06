package dev.fugu.companion.fabric.client.jukebox;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;

/**
 * Handles Ctrl+Shift+Right-Click (open Jukebox UI) and Ctrl+Shift+Left-Click (toggle backpack)
 * on placed jukeboxes, suppressing vanilla block use/attack (Requirement 10).
 */
public final class JukeboxInteractionHandler {
    private static final long DEBOUNCE_MS = 180L;
    private static volatile boolean registered;
    private static long lastSentMs;

    private JukeboxInteractionHandler() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;

        UseBlockCallback.EVENT.register(
                (player, level, hand, hitResult) -> {
                    if (!level.isClientSide() || hand != InteractionHand.MAIN_HAND || hitResult == null) {
                        return InteractionResult.PASS;
                    }
                    BlockPos pos = hitResult.getBlockPos();
                    if (!isCtrlShiftHeld() || !level.getBlockState(pos).is(Blocks.JUKEBOX)) {
                        return InteractionResult.PASS;
                    }
                    sendDebounced("OPEN_UI", level, pos);
                    return InteractionResult.SUCCESS;
                });

        AttackBlockCallback.EVENT.register(
                (player, level, hand, pos, direction) -> {
                    if (!level.isClientSide() || pos == null) {
                        return InteractionResult.PASS;
                    }
                    if (!isCtrlShiftHeld() || !level.getBlockState(pos).is(Blocks.JUKEBOX)) {
                        return InteractionResult.PASS;
                    }
                    sendDebounced("TOGGLE_BACKPACK", level, pos);
                    return InteractionResult.SUCCESS;
                });
    }

    private static void sendDebounced(String action, Level level, BlockPos pos) {
        long now = System.currentTimeMillis();
        if (now - lastSentMs < DEBOUNCE_MS) {
            return;
        }
        lastSentMs = now;
        String worldKey = level.dimension().identifier().toString();
        JukeboxNetworking.sendInteractJukebox(action, worldKey, pos.getX(), pos.getY(), pos.getZ());
    }

    public static boolean isCtrlShiftHeld() {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.getWindow() == null) {
            return false;
        }
        Window window = client.getWindow();
        boolean ctrl =
                InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL)
                        || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_CONTROL);
        boolean shift =
                InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SHIFT)
                        || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SHIFT);
        return ctrl && shift;
    }
}
