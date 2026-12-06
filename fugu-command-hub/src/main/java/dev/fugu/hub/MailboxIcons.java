package dev.fugu.hub;

import dev.fugu.api.entitlement.MailboxPendingQuery;
import java.util.List;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Envelope icons from the Fugu resource pack. Red badge = AVAILABLE mailbox entries. */
public final class MailboxIcons {
    public static final int CMD_EMPTY = 11001;
    public static final int CMD_PENDING = 11002;
    /** Cache miss: the count is being fetched off the main thread. */
    public static final int UNKNOWN = -1;
    public static final NamespacedKey MODEL_EMPTY = new NamespacedKey("fugu", "mailbox");
    public static final NamespacedKey MODEL_PENDING = new NamespacedKey("fugu", "mailbox_pending");

    private static volatile HubDashboardService dashboard;

    private MailboxIcons() {}

    static void bind(HubDashboardService service) {
        dashboard = service;
    }

    /**
     * Reads the async dashboard cache. Falls back to the synchronous service query only when the
     * dashboard has not been bound yet (for example in isolated tooling).
     */
    public static int pendingCount(Player player) {
        if (player == null) {
            return UNKNOWN;
        }
        HubDashboardService service = dashboard;
        if (service != null) {
            return service.cachedMailboxPending(player.getUniqueId());
        }
        RegisteredServiceProvider<MailboxPendingQuery> rsp =
                Bukkit.getServicesManager().getRegistration(MailboxPendingQuery.class);
        if (rsp == null || rsp.getProvider() == null) {
            return UNKNOWN;
        }
        try {
            return rsp.getProvider().availableCount(player.getUniqueId());
        } catch (RuntimeException ex) {
            return UNKNOWN;
        }
    }

    public static ItemStack claimButton(NamespacedKey actionKey, int pendingCount) {
        return claimButton(actionKey, pendingCount, "cmd:fugu_claim");
    }

    public static ItemStack claimButton(
            NamespacedKey actionKey, int pendingCount, String action) {
        boolean pending = pendingCount > 0;
        boolean unknown = pendingCount == UNKNOWN;
        ItemStack stack =
                GuiUtil.button(
                        actionKey,
                        Material.PAPER,
                        action,
                        unknown ? "郵便（確認中）" : pending ? "郵便（未受取あり）" : "郵便",
                        pending ? NamedTextColor.GOLD : NamedTextColor.AQUA,
                        unknown
                                ? List.of("未受取を確認中…", "少し待ってから開き直してください")
                                : pending
                                        ? List.of(
                                                "未受取 " + pendingCount + " 件",
                                                "赤い丸 = まだ受け取っていないアイテム",
                                                "クリックで全部受け取る")
                                        : List.of("未受取なし", "クリックで受け取りを試す"));
        apply(stack, pending);
        return stack;
    }

    public static ItemStack listButton(NamespacedKey actionKey, int pendingCount) {
        return listButton(actionKey, pendingCount, "cmd:fugu_mailbox");
    }

    public static ItemStack listButton(
            NamespacedKey actionKey, int pendingCount, String action) {
        boolean pending = pendingCount > 0;
        boolean unknown = pendingCount == UNKNOWN;
        ItemStack stack =
                GuiUtil.button(
                        actionKey,
                        Material.PAPER,
                        action,
                        unknown ? "郵便一覧（確認中）" : pending ? "郵便一覧（未受取あり）" : "郵便一覧",
                        pending ? NamedTextColor.GOLD : NamedTextColor.AQUA,
                        unknown
                                ? List.of("未受取を確認中…", "少し待ってから開き直してください")
                                : pending
                                        ? List.of("未受取 " + pendingCount + " 件", "クリックで一覧")
                                        : List.of("未受取なし", "クリックで一覧"));
        apply(stack, pending);
        return stack;
    }

    public static void apply(ItemStack stack, boolean pending) {
        ItemMeta meta = stack.getItemMeta();
        meta.setItemModel(pending ? MODEL_PENDING : MODEL_EMPTY);
        meta.setCustomModelData(pending ? CMD_PENDING : CMD_EMPTY);
        stack.setItemMeta(meta);
    }
}
