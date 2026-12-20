package dev.fugu.playerux.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaCookingSeeder;
import dev.fugu.playerux.FuguPlayerUxPlugin;
import dev.fugu.playerux.PluginTasks;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * 生涯1回「練習キット」の耐久二相引渡し（B-304 §3.5）。
 *
 * <p>{@code NONE/CERTAIN_UNDELIVERED -> PENDING(opId)} を原子保存＋読戻し確認した後、
 * メインスレッドで同一接続・広場内・ストア健全・{@code PENDING(opId)}・空き7枠・
 * 練習食材2種生成成功を再確認する。インベントリに触れる前に不成立なら未支給確定として
 * {@code CERTAIN_UNDELIVERED} へ戻し、格納開始後の例外・書込み失敗は結果不明として
 * 再支給を永久に禁止する。地面ドロップは一切行わない。
 */
public final class PlazaTrialKit {

    public static final int REQUIRED_EMPTY_SLOTS = 7;
    private static final int KIT_GENERATION = AdventurePlazaConstants.CONFIG_GENERATION;

    private final FuguPlayerUxPlugin plugin;
    private final PlazaWorldService worldService;
    private final PlazaStore plazaStore;
    private final PlazaTeleportService teleportService;
    private final PlazaConfig config;

    public PlazaTrialKit(FuguPlayerUxPlugin plugin, PlazaWorldService worldService,
            PlazaStore plazaStore, PlazaTeleportService teleportService, PlazaConfig config) {
        this.plugin = plugin;
        this.worldService = worldService;
        this.plazaStore = plazaStore;
        this.teleportService = teleportService;
        this.config = config;
    }

    // ------------------------------------------------------------------ pure helpers

    /** 空きスロット数（純判定）。{@code empty[i]} が空きスロットかどうか。 */
    static int countEmptySlots(boolean[] empty) {
        if (empty == null) {
            return 0;
        }
        int count = 0;
        for (boolean slot : empty) {
            if (slot) {
                count++;
            }
        }
        return count;
    }

    /** 先頭から {@code count} 個の空き index を返す。不足時は空リスト。 */
    static List<Integer> firstEmptyIndexes(boolean[] empty, int count) {
        List<Integer> indexes = new ArrayList<>();
        if (empty == null || count <= 0) {
            return indexes;
        }
        for (int i = 0; i < empty.length && indexes.size() < count; i++) {
            if (empty[i]) {
                indexes.add(i);
            }
        }
        if (indexes.size() < count) {
            return List.of();
        }
        return List.copyOf(indexes);
    }

    /** trial マーカー（PDC Byte 1＋非イタリック警告 Lore 1行）を付与する。 */
    static boolean applyTrialMarker(ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR) {
            return false;
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return false;
            }
            meta.getPersistentDataContainer().set(
                    TrialKitProtectionListener.TRIAL_KEY, PersistentDataType.BYTE, (byte) 1);
            // 練習空き瓶も他品も Lore は警告1行のみ（PlazaPotionSeeder 契約と一致させる）。
            Component lore = Component.text(AdventurePlazaConstants.TRIAL_KIT_LORE_LINE,
                            NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false);
            meta.lore(List.of(lore));
            stack.setItemMeta(meta);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    // ------------------------------------------------------------------ claim

    public void claim(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (!config.trialKitEnabled()) {
            player.sendMessage("§c練習キットは現在無効です");
            return;
        }
        if (!worldService.isPlazaAvailable()) {
            player.sendMessage("§c冒険者広場は現在無効です");
            return;
        }
        if (!player.hasPermission(AdventurePlazaConstants.PERM_USE)) {
            player.sendMessage("§c冒険者広場を利用する権限がありません");
            return;
        }
        if (!worldService.isOwnedPlazaWorld(player.getWorld())) {
            player.sendMessage("§c練習キットは冒険者広場の中で受け取ってください");
            return;
        }
        PlazaStore.KitClaimRecord record = plazaStore.kitRecord(playerId);
        switch (record.state()) {
            case CLAIMED -> {
                player.sendMessage("§e練習キットはすでに受け取り済みです（生涯1回）");
                return;
            }
            case PENDING -> {
                player.sendMessage("§eキット受け取り処理中のため、再支給はできません");
                return;
            }
            case UNKNOWN_HALTED -> {
                player.sendMessage("§c記録上の不整合により再支給できません（管理者にお問い合わせください）");
                return;
            }
            default -> {
                // NONE / CERTAIN_UNDELIVERED のみ開始可（下で canStartKitClaim を再確認する）。
            }
        }
        if (!plazaStore.canStartKitClaim(playerId)) {
            player.sendMessage("§cキットを受け取れませんでした（ストア状態を確認してください）");
            return;
        }
        boolean[] empty = emptyFlags(player);
        if (countEmptySlots(empty) < REQUIRED_EMPTY_SLOTS) {
            player.sendMessage("§cインベントリに空きが7枠必要です（現在 "
                    + countEmptySlots(empty) + " 枠）");
            return;
        }
        if (loadCookingSeeder() == null) {
            player.sendMessage("§e調理体験設備が準備中です。少し待ってから再度お試しください");
            return;
        }
        String opId = UUID.randomUUID().toString();
        long epoch = teleportService.loginEpochOf(playerId);
        plazaStore.beginKitClaimPending(playerId, opId, KIT_GENERATION)
                .whenComplete((ok, error) -> PluginTasks.runSync(plugin, () -> {
                    if (error != null || ok == null || !ok) {
                        Player live = Bukkit.getPlayer(playerId);
                        if (live != null && live.isOnline()) {
                            live.sendMessage("§cキットの受け取りに失敗しました。再度お試しください");
                        }
                        return;
                    }
                    deliver(playerId, opId, epoch);
                }));
    }

    /** PENDING 保存後のメインスレッド復帰時（インベントリ変更前の最終確認と支給）。 */
    private void deliver(UUID playerId, String opId, long epoch) {
        Player live = Bukkit.getPlayer(playerId);
        String failure = preDeliveryFailure(live, playerId, opId, epoch);
        PlazaCookingSeeder seeder = failure == null ? loadCookingSeeder() : null;
        ItemStack torafugu = null;
        ItemStack kombu = null;
        if (failure == null && seeder == null) {
            failure = "調理体験設備が準備中です";
        }
        if (failure == null) {
            try {
                torafugu = seeder.createTrialTorafugu();
                kombu = seeder.createTrialDashiKombu();
            } catch (RuntimeException ex) {
                failure = "練習食材を生成できませんでした";
            }
            if (failure == null && (isInvalidFood(torafugu) || isInvalidFood(kombu))) {
                failure = "練習食材を生成できませんでした";
            }
        }
        boolean[] empty = live != null ? emptyFlags(live) : new boolean[0];
        List<Integer> indexes = failure == null
                ? firstEmptyIndexes(empty, REQUIRED_EMPTY_SLOTS) : List.of();
        if (failure == null && indexes.isEmpty()) {
            failure = "インベントリの空きが7枠必要です";
        }
        if (failure != null) {
            // まだ1個も渡していないため未支給確定へ戻す（再試行可能）。
            abortCertainly(playerId, opId, failure);
            return;
        }
        // 7スタック: 木ツルハシ・木斧・釣竿・練習トラフグ・練習だし昆布・
        // アメジスト欠片×2（1スタックに2個）・練習空き瓶。
        List<ItemStack> seven = new ArrayList<>(REQUIRED_EMPTY_SLOTS);
        seven.add(new ItemStack(Material.WOODEN_PICKAXE));
        seven.add(new ItemStack(Material.WOODEN_AXE));
        seven.add(new ItemStack(Material.FISHING_ROD));
        seven.add(torafugu);
        seven.add(kombu);
        seven.add(new ItemStack(Material.AMETHYST_SHARD, 2));
        seven.add(new ItemStack(Material.GLASS_BOTTLE));
        // 全7スタックへ marker を付け終えた（＝setItem 前）ことを確認してから格納する。
        for (ItemStack stack : seven) {
            if (!applyTrialMarker(stack)) {
                abortCertainly(playerId, opId, "キット品を生成できませんでした");
                return;
            }
        }
        try {
            for (int i = 0; i < seven.size(); i++) {
                live.getInventory().setItem(indexes.get(i), seven.get(i));
            }
        } catch (RuntimeException ex) {
            // 格納途中の例外は結果不明。再支給を永久に禁止する。
            plugin.getLogger().log(Level.SEVERE,
                    "B-304 trial kit delivery interrupted; marking UNKNOWN_HALTED for " + playerId, ex);
            markKitUnknownHaltedLogged(playerId, opId);
            live.sendMessage("§cキット受け取り中に問題が発生しました。再支給はされません");
            return;
        }
        plazaStore.completeKitClaimed(playerId, opId, KIT_GENERATION)
                .whenComplete((ok, error) -> PluginTasks.runSync(plugin, () -> {
                    Player current = Bukkit.getPlayer(playerId);
                    if (error == null && ok != null && ok) {
                        if (current != null && current.isOnline()) {
                            current.sendMessage("§a練習キットを受け取りました。"
                                    + "売却・取引・加工はできません。釣り堀と調理台で体験できます");
                        }
                    } else {
                        plugin.getLogger().severe("B-304 trial kit CLAIMED record failed for "
                                + playerId + "; marking UNKNOWN_HALTED");
                        markKitUnknownHaltedLogged(playerId, opId);
                        if (current != null && current.isOnline()) {
                            current.sendMessage("§a練習キットを受け取りましたが、記録処理で"
                                    + "問題が発生しました。再支給はされません");
                        }
                    }
                }));
    }

    private String preDeliveryFailure(Player live, UUID playerId, String opId, long epoch) {
        if (live == null || !live.isOnline()) {
            return "プレイヤーがオフラインになりました";
        }
        if (teleportService.loginEpochOf(playerId) != epoch) {
            return "接続が変化しました";
        }
        if (!worldService.isPlazaAvailable() || !plazaStore.isHealthy()) {
            return "広場の状態が変化しました";
        }
        if (!worldService.isOwnedPlazaWorld(live.getWorld())) {
            return "広場の外に移動しました";
        }
        PlazaStore.KitClaimRecord record = plazaStore.kitRecord(playerId);
        if (record.state() != PlazaStore.KitClaimState.PENDING
                || !opId.equals(record.opId()) || record.generation() != KIT_GENERATION) {
            return "キット処理の状態が変化しました";
        }
        return null;
    }

    private static boolean isInvalidFood(ItemStack stack) {
        return stack == null || stack.getType() == Material.AIR || stack.getAmount() <= 0;
    }

    private void abortCertainly(UUID playerId, String opId, String reason) {
        plazaStore.abortKitCertainlyUndelivered(playerId, opId, KIT_GENERATION)
                .whenComplete((ok, error) -> PluginTasks.runSync(plugin, () -> {
                    if (error != null || ok == null || !ok) {
                        plugin.getLogger().severe("B-304 trial kit CERTAIN_UNDELIVERED "
                                + "record failed for " + playerId + " (" + reason + ")");
                        markKitUnknownHaltedLogged(playerId, opId);
                        Player live = Bukkit.getPlayer(playerId);
                        if (live != null && live.isOnline()) {
                            live.sendMessage("§cキット受け取り処理の記録に失敗しました。"
                                    + "再試行できない場合があります");
                        }
                        return;
                    }
                    Player live = Bukkit.getPlayer(playerId);
                    if (live != null && live.isOnline()) {
                        live.sendMessage("§eキットを受け取れませんでした：" + reason);
                    }
                }));
        plugin.getLogger().info("B-304 trial kit aborted before delivery for "
                + playerId + ": " + reason);
    }

    /** 結果不明への遷移を記録し、失敗時も SEVERE ログに残す（連鎖失敗の可視化）。 */
    private void markKitUnknownHaltedLogged(UUID playerId, String opId) {
        var future = plazaStore.markKitUnknownHalted(playerId, opId, KIT_GENERATION);
        if (future == null) {
            plugin.getLogger().severe("B-304 trial kit UNKNOWN_HALTED record failed for "
                    + playerId);
            return;
        }
        future.whenComplete((ok, error) -> {
            if (error != null) {
                plugin.getLogger().log(Level.SEVERE,
                        "B-304 trial kit UNKNOWN_HALTED record failed for " + playerId, error);
            } else if (ok == null || !ok) {
                plugin.getLogger().severe("B-304 trial kit UNKNOWN_HALTED record failed for "
                        + playerId);
            }
        });
    }

    private boolean[] emptyFlags(Player player) {
        ItemStack[] storage = player.getInventory().getStorageContents();
        boolean[] empty = new boolean[storage == null ? 0 : storage.length];
        if (storage != null) {
            for (int i = 0; i < storage.length; i++) {
                ItemStack stack = storage[i];
                empty[i] = stack == null || stack.getType().isAir() || stack.getAmount() <= 0;
            }
        }
        return empty;
    }

    private PlazaCookingSeeder loadCookingSeeder() {
        try {
            return Bukkit.getServicesManager().load(PlazaCookingSeeder.class);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    // ------------------------------------------------------------------ clear

    /** {@code /hub kit clear}: trial タグ品（直接タグ）のみを自インベントリから削除する。 */
    public void clearTrialItems(Player player) {
        if (player == null) {
            return;
        }
        int removed = 0;
        ItemStack[] storage = player.getInventory().getStorageContents();
        if (storage != null) {
            for (int i = 0; i < storage.length; i++) {
                if (TrialKitProtectionListener.isTrialKitItem(storage[i])) {
                    player.getInventory().setItem(i, null);
                    removed++;
                }
            }
        }
        try {
            if (TrialKitProtectionListener.isTrialKitItem(player.getItemOnCursor())) {
                player.setItemOnCursor(null);
                removed++;
            }
        } catch (RuntimeException ignored) {
            // カーソル取得失敗時もストレージ分は維持する。
        }
        try {
            if (TrialKitProtectionListener.isTrialKitItem(
                    player.getInventory().getItemInOffHand())) {
                player.getInventory().setItemInOffHand(null);
                removed++;
            }
        } catch (RuntimeException ignored) {
            // 副手取得失敗時も他分は維持する。
        }
        try {
            ItemStack[] armor = player.getInventory().getArmorContents();
            if (armor != null) {
                boolean changed = false;
                for (int i = 0; i < armor.length; i++) {
                    if (TrialKitProtectionListener.isTrialKitItem(armor[i])) {
                        armor[i] = null;
                        changed = true;
                        removed++;
                    }
                }
                if (changed) {
                    player.getInventory().setArmorContents(armor);
                }
            }
        } catch (RuntimeException ignored) {
            // 防具欄取得失敗時も他分は維持する。
        }
        player.sendMessage("§e練習キット品を " + removed + " スタック削除しました"
                + "（受け取り履歴は消えません）");
    }
}
