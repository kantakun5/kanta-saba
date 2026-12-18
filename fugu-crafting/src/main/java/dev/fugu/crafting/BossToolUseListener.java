package dev.fugu.crafting;

import dev.fugu.api.combat.BossPrepService;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 王殺しの砥石・補強の使用（B-251）。
 *
 * <p>道具と対象（武器 / 防具）を反対の手に持って右クリックすると、対象の PDC に
 * 期限付き目印（{@code fugucrafting:boss_prep_*}）を付け、{@link BossPrepService} へ
 * 効果を通告したうえで道具を 1 個消費する。同时 1 個ルールはプレイヤー単位でも守り、
 * サービス活性中は無消費で拒否する。目印だけ有効でサービス非活性の場合は陳腐化とみなし
 * 次回使用時に strip して再適用できる（ボス討伐でサービス側だけ解除された場合の
 * 孤児目印もここで解消する）。</p>
 *
 * <p>残存時間の永続化はしない（確定仕様。計画書 §3.2.5 の永続化記述は撤回済み）:
 * 退出・死亡で効果終了（目印 strip＋サービス clear）。ボス討伐時の目印除去は
 * fugu-combat 側の責務。</p>
 */
final class BossToolUseListener implements Listener {
    private final BossToolConfig config;
    private final Supplier<BossPrepService> serviceSupplier;
    private final LongSupplier clock;

    BossToolUseListener(JavaPlugin plugin, BossToolConfig config) {
        this(
                plugin,
                config,
                () -> {
                    try {
                        return Bukkit.getServicesManager().load(BossPrepService.class);
                    } catch (Throwable ex) {
                        return null;
                    }
                },
                System::currentTimeMillis);
    }

    BossToolUseListener(
            JavaPlugin plugin,
            BossToolConfig config,
            Supplier<BossPrepService> serviceSupplier,
            LongSupplier clock) {
        this.config = config == null ? BossToolConfig.DISABLED : config;
        this.serviceSupplier = serviceSupplier;
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    /** SPI 通告（モック検証用の純処理）。サービス不在・null は false で効果なし。 */
    static boolean tryApply(
            BossPrepService service, UUID playerId, BossToolCatalog.Definition definition) {
        if (service == null || playerId == null || definition == null) {
            return false;
        }
        try {
            return service.apply(
                    playerId, definition.kind(), definition.value(), definition.durationMillis());
        } catch (Throwable ex) {
            return false;
        }
    }

    /** サービス活性確認（例外時は非活性扱い。通告側で失敗メッセージに寄せる）。 */
    static boolean isServiceActive(
            BossPrepService service, UUID playerId, BossToolCatalog.Definition definition) {
        if (service == null || playerId == null || definition == null) {
            return false;
        }
        try {
            return service.isActive(playerId, definition.kind());
        } catch (Throwable ex) {
            return false;
        }
    }

    enum ApplyGate {
        /** サービス活性中。再適用せず無消費で拒否する。 */
        REJECT_SERVICE_ACTIVE,
        /** 目印だけ有効な陳腐化状態。strip してから再適用する。 */
        STRIP_STALE_MARK,
        /** 目印なし・期限切れ。通常どおり適用する。 */
        PROCEED
    }

    /** プレイヤー単位の同時1個とアイテム目印を突き合わせる純判定。 */
    static ApplyGate decideApply(boolean serviceActive, Long itemExpiryMillis, long nowMillis) {
        if (serviceActive) {
            return ApplyGate.REJECT_SERVICE_ACTIVE;
        }
        if (BossToolCatalog.isPrepActive(itemExpiryMillis, nowMillis)) {
            return ApplyGate.STRIP_STALE_MARK;
        }
        return ApplyGate.PROCEED;
    }

    /**
     * イベントを取り消すべきか（純判定）。OFF 時は常に素通し。
     * 有効時はメイン手の道具自体（イベントアイテムが道具）か、対象解決が
     * 成立したときだけ取り消す。オフハンド道具のみ＋不正対象は素通し。
     */
    static boolean shouldCancel(
            boolean configEnabled, boolean mainHandIsTool, boolean resolutionEstablished) {
        if (!configEnabled) {
            return false;
        }
        return mainHandIsTool || resolutionEstablished;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        String action = event.getAction() == null ? "" : event.getAction().name();
        if (!"RIGHT_CLICK_AIR".equals(action) && !"RIGHT_CLICK_BLOCK".equals(action)) {
            return;
        }
        if (event.getHand() != null && event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null || !player.isOnline()) {
            return;
        }
        PlayerInventory inventory = player.getInventory();
        ItemStack main = inventory.getItemInMainHand();
        ItemStack off = inventory.getItemInOffHand();
        Optional<BossToolCatalog.Definition> mainTool = BossToolItems.toolDefinitionOf(main);
        Optional<BossToolCatalog.Definition> offTool = BossToolItems.toolDefinitionOf(off);
        if (!config.enabled()) {
            // OFF 時は素通し（取消しもメッセージもしない）。
            return;
        }
        if (mainTool.isEmpty() && offTool.isEmpty()) {
            return;
        }
        BossToolCatalog.Definition tool = mainTool.isPresent() ? mainTool.get() : offTool.get();
        Optional<BossToolCatalog.Resolution> resolution =
                BossToolCatalog.resolveUse(
                        toolIdOf(mainTool),
                        gearOf(main),
                        toolIdOf(offTool),
                        gearOf(off));
        boolean mainHandIsTool =
                mainTool.isPresent()
                        || BossToolItems.toolDefinitionOf(event.getItem()).isPresent();
        if (!shouldCancel(true, mainHandIsTool, resolution.isPresent())) {
            // オフハンド道具のみ＋不正対象は通常操作を妨げない。
            return;
        }
        event.setCancelled(true);
        if (resolution.isEmpty()) {
            player.sendMessage(
                    Component.text(
                                    tool.kind() == BossPrepService.Kind.WHETSTONE
                                            ? "砥石は武器をもう一方の手に持って右クリックしてください"
                                            : "補強は防具をもう一方の手に持つか、防具を装着して右クリックしてください",
                                    NamedTextColor.YELLOW)
                            .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            return;
        }
        BossToolCatalog.Definition definition = resolution.get().tool();
        long now = clock.getAsLong();
        List<ItemStack> targets = targetStacks(inventory, resolution.get().targetHand());
        if (targets.isEmpty()) {
            player.sendMessage(
                    Component.text(
                                    definition.kind() == BossPrepService.Kind.REINFORCE
                                            ? "防具を装着してください"
                                            : "対象の武器がありません",
                                    NamedTextColor.YELLOW)
                            .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            return;
        }
        BossPrepService service = serviceSupplier == null ? null : serviceSupplier.get();
        if (service == null) {
            player.sendMessage(
                    Component.text(
                                    "対ボス効果サービスを利用できないため適用できませんでした",
                                    NamedTextColor.YELLOW)
                            .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            return;
        }
        boolean serviceActive =
                isServiceActive(service, player.getUniqueId(), definition);
        ApplyGate gate =
                decideApply(
                        serviceActive,
                        BossToolItems.prepExpiry(targets.get(0), definition),
                        now);
        if (gate == ApplyGate.REJECT_SERVICE_ACTIVE) {
            // プレイヤー単位の同時1個を守る（無消費・無延長）。旧目印だけ新名前空間へ移行する。
            for (ItemStack target : targets) {
                BossToolItems.migratePrep(target, definition);
            }
            player.sendMessage(
                    Component.text(
                                    definition.displayName()
                                            + "は適用中です（二重適用不可）",
                                    NamedTextColor.YELLOW)
                            .decoration(
                                    net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            return;
        }
        if (!tryApply(service, player.getUniqueId(), definition)) {
            player.sendMessage(
                    Component.text("効果を適用できませんでした", NamedTextColor.YELLOW)
                            .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            return;
        }
        long expiry = BossToolCatalog.expiryAt(now, definition);
        for (ItemStack target : targets) {
            // gate == STRIP_STALE_MARK（陳腐化）も期限切れもここで除去し、旧目印は新名前空間へ移行済み扱いで消える。
            BossToolItems.migratePrep(target, definition);
            BossToolItems.stripPrep(target, definition);
        }
        writeTargets(inventory, resolution.get().targetHand(), targets, definition, expiry);
        consumeTool(inventory, mainTool.isPresent());
        player.sendMessage(
                Component.text(
                                definition.displayName()
                                        + "を適用しました（"
                                        + definition.effectDescription()
                                        + "）",
                                NamedTextColor.GREEN)
                        .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (player == null) {
            return;
        }
        try {
            stripAllPrepInInventory(player.getInventory());
            clearService(player.getUniqueId());
        } catch (RuntimeException ignored) {
            // Quit cleanup must never block logout handling.
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDeath(PlayerDeathEvent event) {
        try {
            for (ItemStack drop : event.getDrops()) {
                BossToolItems.stripAllPrep(drop);
            }
        } catch (RuntimeException ignored) {
            // Death cleanup is best-effort; drops remain usable without marks either way.
        }
        Player player = event.getEntity();
        if (player == null) {
            return;
        }
        try {
            stripAllPrepInInventory(player.getInventory());
            clearService(player.getUniqueId());
        } catch (RuntimeException ignored) {
            // Best-effort cleanup.
        }
    }

    private void clearService(UUID playerId) {
        BossPrepService service = serviceSupplier == null ? null : serviceSupplier.get();
        if (service == null || playerId == null) {
            return;
        }
        try {
            service.clear(playerId);
        } catch (Throwable ignored) {
            // Service may already be torn down.
        }
    }

    private void writeTargets(
            PlayerInventory inventory,
            BossToolCatalog.TargetHand hand,
            List<ItemStack> targets,
            BossToolCatalog.Definition definition,
            long expiryMillis) {
        if (hand == BossToolCatalog.TargetHand.MAIN_HAND) {
            ItemStack target = targets.get(0);
            BossToolItems.markPrep(target, definition, expiryMillis);
            inventory.setItemInMainHand(target);
        } else if (hand == BossToolCatalog.TargetHand.OFF_HAND) {
            ItemStack target = targets.get(0);
            BossToolItems.markPrep(target, definition, expiryMillis);
            inventory.setItemInOffHand(target);
        } else {
            ItemStack[] armor = inventory.getArmorContents();
            if (armor == null) {
                return;
            }
            for (ItemStack piece : armor) {
                if (piece != null && !piece.getType().isAir()) {
                    BossToolItems.markPrep(piece, definition, expiryMillis);
                }
            }
            // getArmorContents may return clones; write the marked array back.
            inventory.setArmorContents(armor);
        }
    }

    private List<ItemStack> targetStacks(PlayerInventory inventory, BossToolCatalog.TargetHand hand) {
        ArrayList<ItemStack> targets = new ArrayList<>();
        if (hand == BossToolCatalog.TargetHand.MAIN_HAND) {
            ItemStack stack = inventory.getItemInMainHand();
            if (stack != null && !stack.getType().isAir()) {
                targets.add(stack);
            }
        } else if (hand == BossToolCatalog.TargetHand.OFF_HAND) {
            ItemStack stack = inventory.getItemInOffHand();
            if (stack != null && !stack.getType().isAir()) {
                targets.add(stack);
            }
        } else {
            ItemStack[] armor = inventory.getArmorContents();
            if (armor != null) {
                for (ItemStack piece : armor) {
                    if (piece != null && !piece.getType().isAir()) {
                        targets.add(piece);
                    }
                }
            }
        }
        return targets;
    }

    private static void consumeTool(PlayerInventory inventory, boolean mainHandTool) {
        if (mainHandTool) {
            ItemStack stack = inventory.getItemInMainHand();
            if (stack == null || stack.getType().isAir()) {
                return;
            }
            if (stack.getAmount() <= 1) {
                inventory.setItemInMainHand(null);
            } else {
                stack.setAmount(stack.getAmount() - 1);
                inventory.setItemInMainHand(stack);
            }
        } else {
            ItemStack stack = inventory.getItemInOffHand();
            if (stack == null || stack.getType().isAir()) {
                return;
            }
            if (stack.getAmount() <= 1) {
                inventory.setItemInOffHand(null);
            } else {
                stack.setAmount(stack.getAmount() - 1);
                inventory.setItemInOffHand(stack);
            }
        }
    }

    private static void stripAllPrepInInventory(PlayerInventory inventory) {
        if (inventory == null) {
            return;
        }
        ItemStack[] storage = inventory.getStorageContents();
        if (storage != null) {
            for (int i = 0; i < storage.length; i++) {
                ItemStack stack = storage[i];
                if (stack != null && !stack.getType().isAir()) {
                    BossToolItems.stripAllPrep(stack);
                    inventory.setItem(i, stack);
                }
            }
        }
        ItemStack[] armor = inventory.getArmorContents();
        if (armor != null) {
            for (ItemStack piece : armor) {
                if (piece != null && !piece.getType().isAir()) {
                    BossToolItems.stripAllPrep(piece);
                }
            }
            inventory.setArmorContents(armor);
        }
        ItemStack off = inventory.getItemInOffHand();
        if (off != null && !off.getType().isAir()) {
            BossToolItems.stripAllPrep(off);
            inventory.setItemInOffHand(off);
        }
    }

    private static GearKind gearOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return GearKind.OTHER;
        }
        return GearKind.fromMaterialName(stack.getType().name());
    }

    private static String toolIdOf(Optional<BossToolCatalog.Definition> tool) {
        return tool.map(BossToolCatalog.Definition::id).orElse(null);
    }
}
