package dev.fugu.paper.pay;

import dev.fugu.core.pay.PayAmount;
import dev.fugu.core.pay.PayIntent;
import dev.fugu.core.pay.PayIntentState;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Minimal final-confirmation chest GUI (27 slots). Layout follows the existing reward screens.
 *
 * <p><strong>仮文言 / DESIGN PENDING.</strong> The title, item names and lore are provisional.
 * Clicking confirm calls the same {@link PayService} as {@code /pay confirm}; the GUI is not a
 * second payment implementation. The holder's {@code finished} flag blocks a second click in the
 * same open window, and the service's conditional UPDATE blocks every other duplicate.
 */
public final class PayConfirmGui {
    public static final Component TITLE =
            Component.text("送金の最終確認", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);
    public static final int SIZE = 27;
    public static final int SLOT_INFO = 4;
    public static final int SLOT_CONFIRM = 11;
    public static final int SLOT_CANCEL = 15;

    /** Per-open state. Only the sender may act, and only once. */
    public static final class Holder implements InventoryHolder {
        private final UUID senderId;
        private final UUID intentId;
        private final String targetName;
        private Inventory inventory;
        private boolean finished;

        public Holder(UUID senderId, UUID intentId, String targetName) {
            this.senderId = senderId;
            this.intentId = intentId;
            this.targetName = targetName;
        }

        public UUID senderId() {
            return senderId;
        }

        public UUID intentId() {
            return intentId;
        }

        public String targetName() {
            return targetName;
        }

        public boolean finished() {
            return finished;
        }

        public void markFinished() {
            finished = true;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public Holder open(Player player, PayIntent intent, String targetName, int scale) {
        String name = displayTarget(targetName, intent);
        Holder holder = new Holder(player.getUniqueId(), intent.intentId(), name);
        Inventory inventory = Bukkit.createInventory(holder, SIZE, TITLE);
        holder.inventory = inventory;
        fill(inventory, intent, name, scale, PayIntentState.AWAITING_CONFIRM, null);
        player.openInventory(inventory);
        return holder;
    }

    /** Repaints an already open window with the terminal state. Confirm can no longer fire. */
    public void showResult(Inventory inventory, PayResult result, int scale) {
        if (!(inventory.getHolder() instanceof Holder holder) || result == null) {
            return;
        }
        PayIntent intent = result.intent();
        if (intent == null) {
            return;
        }
        holder.markFinished();
        fill(inventory, intent, holder.targetName(), scale, intent.state(), result);
    }

    private void fill(
            Inventory inventory,
            PayIntent intent,
            String targetName,
            int scale,
            PayIntentState state,
            PayResult result) {
        inventory.clear();
        inventory.setItem(SLOT_INFO, infoItem(intent, targetName, scale));
        if (state == PayIntentState.AWAITING_CONFIRM) {
            inventory.setItem(SLOT_CONFIRM, confirmItem(intent, scale));
            inventory.setItem(SLOT_CANCEL, cancelItem());
        } else {
            inventory.setItem(SLOT_CONFIRM, resultItem(state, result));
        }
        for (int slot = 18; slot < SIZE; slot++) {
            inventory.setItem(slot, filler());
        }
    }

    private ItemStack infoItem(PayIntent intent, String targetName, int scale) {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text("送金の内容", NamedTextColor.YELLOW)
                        .decoration(TextDecoration.ITALIC, false));
        meta.lore(
                List.of(
                        Component.text("相手: " + targetName, NamedTextColor.WHITE)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.text("UUID: " + intent.to(), NamedTextColor.DARK_GRAY)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.text(
                                        "金額: "
                                                + PayAmount.formatMajor(intent.amountMinor(), scale)
                                                + " コイン",
                                        NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.text("操作ID: " + intent.intentId(), NamedTextColor.DARK_GRAY)
                                .decoration(TextDecoration.ITALIC, false)));
        stack.setItemMeta(meta);
        return stack;
    }

    private static String displayTarget(String targetName, PayIntent intent) {
        if (targetName == null || targetName.isBlank() || targetName.equals(intent.to().toString())) {
            return intent.to().toString();
        }
        return targetName;
    }

    private ItemStack confirmItem(PayIntent intent, int scale) {
        ItemStack stack = new ItemStack(Material.LIME_CONCRETE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text("この内容で送金する", NamedTextColor.GREEN)
                        .decoration(TextDecoration.ITALIC, false));
        meta.lore(
                List.of(
                        Component.text(
                                        "1回だけ実行します。押した後に取り消すことはできません。",
                                        NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false)));
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack cancelItem() {
        ItemStack stack = new ItemStack(Material.BARRIER);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text("中止する", NamedTextColor.RED)
                        .decoration(TextDecoration.ITALIC, false));
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack resultItem(PayIntentState state, PayResult result) {
        Material material =
                switch (state) {
                    case COMMITTED -> Material.EMERALD;
                    case FAILED -> Material.RED_CONCRETE;
                    case UNKNOWN -> Material.YELLOW_CONCRETE;
                    default -> Material.GRAY_CONCRETE;
                };
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(
                Component.text(PayText.stateJa(state), NamedTextColor.WHITE)
                        .decoration(TextDecoration.ITALIC, false));
        meta.lore(
                List.of(
                        Component.text(
                                        result == null || result.errorCode() == null
                                                ? "この画面は閉じてかまいません。"
                                                : "code: " + result.errorCode(),
                                        NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false)));
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack filler() {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(" "));
        stack.setItemMeta(meta);
        return stack;
    }
}
