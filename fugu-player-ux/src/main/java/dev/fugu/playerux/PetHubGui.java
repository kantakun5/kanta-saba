package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sittable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 54-slot (/menu-faithful) pet management hub GUI for non-mod and {@code /pet classic} users.
 */
public final class PetHubGui implements Listener {
    public static final int SIZE = 54;
    public static final int SLOT_TAB_ACTIVE = 0;
    public static final int SLOT_TAB_SOUL = 1;
    public static final int SLOT_TAB_ARCHIVED = 2;
    public static final int SLOT_SHARD_INFO = 3;
    public static final int SLOT_COUNT_INFO = 4;
    public static final int SLOT_HUD_TOGGLE = 6;
    public static final int SLOT_COMPANION_SWITCH = 7;
    public static final int SLOT_CLOSE = 8;
    public static final int CARDS_START = 9;
    public static final int CARDS_END = 44;
    public static final int CARDS_PER_PAGE = CARDS_END - CARDS_START + 1;
    public static final int SLOT_PREV_PAGE = 45;
    public static final int SLOT_HINT = 49;
    public static final int SLOT_NEXT_PAGE = 52;
    public static final int SLOT_DISMOUNT = 53;

    private static final int GROWTH_SLOT_BACK = 0;
    private static final int GROWTH_SLOT_PET = 2;
    private static final int GROWTH_SLOT_INFO = 4;
    private static final int GROWTH_SLOT_AWAKEN = 6;
    private static final int GROWTH_SLOT_ARCHIVE = 7;
    private static final int GROWTH_SLOT_PATH_STRIKER = 11;
    private static final int GROWTH_SLOT_PATH_GUARDIAN = 13;
    private static final int GROWTH_SLOT_PATH_SUPPORT = 15;
    private static final int[] GROWTH_NODE_A_SLOTS = {19, 21, 23, 25};
    private static final int[] GROWTH_NODE_B_SLOTS = {28, 30, 32, 34};
    private static final int GROWTH_ACC_START = 36;

    private static final long RELEASE_CONFIRM_MS = 5_000L;
    static final Component TITLE =
            Component.text("ペット管理ハブ", PetGearTexts.CHEST_TITLE_COLOR)
                    .decoration(TextDecoration.ITALIC, false);

    public enum Tab {
        ACTIVE,
        SOUL,
        ARCHIVED,
        GROWTH
    }

    private final JavaPlugin plugin;
    private final PetRpgService rpgService;
    private final PetGearGui petGearGui;
    private final PetGearTexts texts;
    private final PetGearKeys keys;
    private final NamespacedKey hubPetIdKey;
    private final Map<UUID, Holder> openHolders = new HashMap<>();
    private PetCompanionBridge bridge;

    public PetHubGui(
            JavaPlugin plugin,
            PetRpgService rpgService,
            PetGearGui petGearGui,
            PetGearTexts texts,
            PetGearKeys keys) {
        this.plugin = plugin;
        this.rpgService = rpgService;
        this.petGearGui = petGearGui;
        this.texts = texts;
        this.keys = keys;
        this.hubPetIdKey = new NamespacedKey(plugin, "pet_hub_id");
    }

    void setCompanionBridge(PetCompanionBridge bridge) {
        this.bridge = bridge;
    }

    private boolean isLedgerBlocked() {
        return rpgService != null && !rpgService.isLedgerWritable();
    }

    private void sendLedgerBlocked(Player player) {
        player.sendMessage(
                PetGearTexts.plain(PetRpgService.LEDGER_BLOCKED_MESSAGE, NamedTextColor.RED));
    }

    public void open(Player player) {
        open(player, Tab.ACTIVE);
    }

    public void open(Player player, Tab initialTab) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Holder holder = new Holder(player.getUniqueId(), initialTab == null ? Tab.ACTIVE : initialTab);
        Inventory inv = Bukkit.createInventory(holder, SIZE, TITLE);
        holder.inventory = inv;
        fill(player, holder);
        openHolders.put(player.getUniqueId(), holder);
        player.openInventory(inv);
        if (player.getOpenInventory().getTopInventory().getHolder() != holder) {
            openHolders.remove(player.getUniqueId());
        }
    }

    public void closeAll() {
        for (Holder holder : List.copyOf(openHolders.values())) {
            Player p = Bukkit.getPlayer(holder.playerId);
            if (p != null && p.getOpenInventory().getTopInventory().getHolder() == holder) {
                p.closeInventory();
            }
        }
        openHolders.clear();
    }

    private void fill(Player player, Holder holder) {
        if (holder.tab == Tab.GROWTH) {
            fillGrowth(player, holder);
            return;
        }
        Inventory inv = holder.inventory;
        inv.clear();
        for (int i = 0; i < 9; i++) {
            inv.setItem(i, filler());
        }
        for (int i = 45; i < 54; i++) {
            inv.setItem(i, filler());
        }
        List<PetRecord> allPets = rpgService.registry().petsOf(player.getUniqueId());
        long activeCount = allPets.stream().filter(p -> !p.inSoul() && !p.archived()).count();
        long soulCount = allPets.stream().filter(PetRecord::inSoul).count();
        long archivedCount = allPets.stream().filter(p -> p.archived() && !p.inSoul()).count();
        long activeRegistered = activeCount + soulCount;
        int shards = PetReviveShard.countInInventory(player.getInventory(), keys.reviveShard);
        boolean hudEnabled = rpgService.registry().isHudEnabled(player.getUniqueId());

        inv.setItem(SLOT_TAB_ACTIVE, tabItem(
                Material.WOLF_SPAWN_EGG,
                "同行・活動中のペット (" + activeCount + ")",
                holder.tab == Tab.ACTIVE,
                List.of(PetGearTexts.plain("クリックで活動中ペットを表示", NamedTextColor.GRAY))));
        inv.setItem(SLOT_TAB_SOUL, tabItem(
                Material.SOUL_LANTERN,
                "魂の控え (" + soulCount + ")",
                holder.tab == Tab.SOUL,
                List.of(PetGearTexts.plain("死亡時に保護されたペットと装備を表示", NamedTextColor.GRAY))));
        inv.setItem(SLOT_TAB_ARCHIVED, tabItem(
                Material.ENDER_CHEST,
                "非表示一覧 (" + archivedCount + ")",
                holder.tab == Tab.ARCHIVED,
                List.of(
                        PetGearTexts.plain("一覧から隠しているペットを表示", NamedTextColor.GRAY),
                        PetGearTexts.plain("実体・装備・成長データはそのまま保持", NamedTextColor.AQUA))));
        inv.setItem(SLOT_SHARD_INFO, infoItem(
                Material.ECHO_SHARD,
                "魂の結晶: " + shards + " 個",
                NamedTextColor.AQUA,
                List.of(
                        PetGearTexts.plain("蘇生（1個）や ★1〜★5 覚醒に使用", NamedTextColor.GRAY),
                        PetGearTexts.plain("敵対モブ 3% / ボス級 100% でドロップ", NamedTextColor.DARK_AQUA))));
        List<Component> countLore = new ArrayList<>(List.of(
                PetGearTexts.plain("活動中: " + activeCount + " / 魂: " + soulCount + " / 非表示: " + archivedCount, NamedTextColor.GRAY),
                PetGearTexts.plain("呼び寄せCD: " + rpgService.remainingCallCooldownSec(player.getUniqueId()) + "秒 / 蘇生CD: "
                        + rpgService.remainingReviveCooldownSec(player.getUniqueId()) + "秒", NamedTextColor.DARK_GRAY)));
        if (isLedgerBlocked()) {
            countLore.add(PetGearTexts.plain(
                    "ペット台帳読込異常のため変更不可（表示のみ）", NamedTextColor.RED));
        }
        inv.setItem(SLOT_COUNT_INFO, infoItem(
                Material.NAME_TAG,
                "登録数: " + activeRegistered + " / " + rpgService.settings().maxPetsPerPlayer() + " 匹",
                NamedTextColor.GOLD,
                countLore));
        inv.setItem(SLOT_HUD_TOGGLE, infoItem(
                Material.SPYGLASS,
                "同行ミニHUD: " + (hudEnabled ? "ON" : "OFF"),
                hudEnabled ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                List.of(PetGearTexts.plain("クリックでCompanionミニHUD表示を切替", NamedTextColor.GRAY))));
        if (player.getListeningPluginChannels().contains(PetWireCodec.S2C_CHANNEL) && bridge != null) {
            inv.setItem(SLOT_COMPANION_SWITCH, infoItem(
                    Material.NETHER_STAR,
                    "Companion UI に切替",
                    NamedTextColor.LIGHT_PURPLE,
                    List.of(PetGearTexts.plain("クリックで石造りCompanion端末を開く", NamedTextColor.GRAY))));
        }
        inv.setItem(SLOT_CLOSE, infoItem(
                Material.BARRIER,
                "閉じる",
                NamedTextColor.RED,
                List.of(PetGearTexts.plain("クリックで閉じる", NamedTextColor.GRAY))));

        List<PetRecord> shown = allPets.stream()
                .filter(p -> switch (holder.tab) {
                    case SOUL -> p.inSoul();
                    case ARCHIVED -> p.archived() && !p.inSoul();
                    default -> !p.inSoul() && !p.archived();
                })
                .toList();
        int totalPages = Math.max(1, (shown.size() + CARDS_PER_PAGE - 1) / CARDS_PER_PAGE);
        if (holder.page < 0) {
            holder.page = 0;
        } else if (holder.page >= totalPages) {
            holder.page = totalPages - 1;
        }
        int startIdx = holder.page * CARDS_PER_PAGE;
        int endIdx = Math.min(shown.size(), startIdx + CARDS_PER_PAGE);
        int slot = CARDS_START;
        long now = System.currentTimeMillis();
        for (int idx = startIdx; idx < endIdx && slot <= CARDS_END; idx++) {
            inv.setItem(slot++, petCard(player, shown.get(idx), holder, now));
        }
        if (totalPages > 1) {
            if (holder.page > 0) {
                inv.setItem(SLOT_PREV_PAGE, infoItem(
                        Material.ARROW,
                        "前のページ (" + holder.page + "/" + totalPages + ")",
                        NamedTextColor.YELLOW,
                        List.of(PetGearTexts.plain("クリックで前のページへ", NamedTextColor.GRAY))));
            }
            if (holder.page + 1 < totalPages) {
                inv.setItem(SLOT_NEXT_PAGE, infoItem(
                        Material.ARROW,
                        "次のページ (" + (holder.page + 2) + "/" + totalPages + ")",
                        NamedTextColor.YELLOW,
                        List.of(PetGearTexts.plain("クリックで次のページへ", NamedTextColor.GRAY))));
            }
        }

        inv.setItem(SLOT_HINT, infoItem(
                Material.BOOK,
                "操作ガイド" + (totalPages > 1 ? " (P." + (holder.page + 1) + "/" + totalPages + ")" : ""),
                NamedTextColor.YELLOW,
                guideLore()));
        inv.setItem(SLOT_DISMOUNT, infoItem(
                Material.LEAD,
                "抱っこ・リュックを下ろす",
                NamedTextColor.AQUA,
                List.of(PetGearTexts.plain("クリックで乗せているペットを下ろす", NamedTextColor.GRAY))));
    }

    private ItemStack petCard(Player player, PetRecord record, Holder holder, long now) {
        ItemStack stack = new ItemStack(PetSpecies.speciesIconMaterial(record.species()));
        ItemMeta meta = stack.getItemMeta();
        String starTag = record.awakeningStars() > 0 ? " ★" + record.awakeningStars() : "";
        meta.displayName(PetGearTexts.plain(record.name() + starTag + " (Lv." + record.bondLevel() + ")", NamedTextColor.GOLD));
        List<Component> lore = new ArrayList<>();
        Entity entity = record.inSoul() ? null : Bukkit.getEntity(record.petId());
        boolean loaded = entity instanceof LivingEntity l && l.isValid() && !l.isDead();
        double hp = loaded ? ((LivingEntity) entity).getHealth() : (record.inSoul() ? 0.0 : record.lastHp());
        double maxHp = record.lastMaxHp();
        if (loaded) {
            var attr = ((LivingEntity) entity).getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            if (attr != null) {
                maxHp = attr.getValue();
            }
        }
        String statusLabel = statusLabel(player, record, entity, loaded);
        lore.add(PetGearTexts.plain("種族: " + PetSpecies.speciesDisplayName(record.species()) + " / 状態: " + statusLabel, NamedTextColor.AQUA));
        lore.add(PetGearTexts.plain("体力: " + PetNumbers.format(hp) + " / " + PetNumbers.format(maxHp) + " HP", NamedTextColor.GREEN));
        lore.add(PetGearTexts.plain("行動: " + record.behavior().japaneseLabel(), NamedTextColor.WHITE));
        String world = loaded ? entity.getWorld().getName() : record.lastWorld();
        int x = (int) Math.floor(loaded ? entity.getLocation().getX() : record.lastX());
        int y = (int) Math.floor(loaded ? entity.getLocation().getY() : record.lastY());
        int z = (int) Math.floor(loaded ? entity.getLocation().getZ() : record.lastZ());
        lore.add(PetGearTexts.plain("位置: " + world + " (" + x + ", " + y + ", " + z + ")", NamedTextColor.GRAY));

        int rank = PetRpgMath.passiveRank(record.bondLevel());
        lore.add(PetGearTexts.plain(
                "性格: " + record.personality().japaneseLabel() + "（" + record.personality().summary() + "）",
                NamedTextColor.YELLOW));
        lore.add(PetGearTexts.plain(
                "系統: " + record.buildPath().japaneseLabel() + " / アクセ装着: " + record.equippedAccessories().size()
                        + "/" + PetBuildCatalog.accessorySlotsUnlocked(record.awakeningStars()),
                NamedTextColor.AQUA));
        if (record.isHappy(now)) {
            int remMin = Math.max(1, (int) Math.ceil(record.happyRemainingSec(now) / 60.0d));
            lore.add(PetGearTexts.plain("♥ ご機嫌中（残り約 " + remMin + " 分 / 攻＆パッシブ+10%）", NamedTextColor.LIGHT_PURPLE));
        }
        lore.add(PetGearTexts.plain(
                "スキル: " + PetRpgMath.passiveName(record.species()) + (rank > 0 ? " Rank " + rank : " (Lv5解放)"),
                NamedTextColor.LIGHT_PURPLE));

        if (isLedgerBlocked()) {
            lore.add(PetGearTexts.plain("※ 台帳異常のため操作不可（表示のみ）", NamedTextColor.RED));
        }
        if (record.archived()) {
            lore.add(PetGearTexts.plain("※ 一覧から非表示中（データ完全保持）", NamedTextColor.GRAY));
            lore.add(PetGearTexts.plain("左クリック: 一覧に再表示する", NamedTextColor.GREEN));
        } else if (record.inSoul()) {
            int gearCount = countSoulGear(record);
            lore.add(PetGearTexts.plain("保管装備: " + gearCount + " 個", NamedTextColor.YELLOW));
            lore.add(PetGearTexts.plain("左クリック: 「魂の結晶」×1 で完全蘇生", NamedTextColor.GREEN));
            lore.add(PetGearTexts.plain("右クリック: 保管装備だけ無料で回収", NamedTextColor.AQUA));
            if (record.petId().equals(holder.confirmReleaseId) && now <= holder.confirmReleaseUntilMs) {
                lore.add(PetGearTexts.plain("▶ もう一度 Shift+右クリックで完全手放し確定", NamedTextColor.RED));
            } else {
                lore.add(PetGearTexts.plain("Shift+右: ペットを手放す（2回クリック確認）", NamedTextColor.DARK_GRAY));
            }
        } else {
            lore.add(PetGearTexts.plain("左クリック: 装備・RPG詳細画面を開く", NamedTextColor.GREEN));
            lore.add(PetGearTexts.plain("右クリック: 足元へ呼び寄せ（CD 15秒）", NamedTextColor.AQUA));
            lore.add(PetGearTexts.plain("Shift+左: 育成・覚醒・アクセ・ナデナデ・非表示", NamedTextColor.GOLD));
            lore.add(PetGearTexts.plain("Shift+右: 行動モード切替", NamedTextColor.YELLOW));
            if (record.petId().equals(holder.confirmReleaseId) && now <= holder.confirmReleaseUntilMs) {
                lore.add(PetGearTexts.plain("▶ もう一度 Q (ドロップ) キーで手放し確定", NamedTextColor.RED));
            } else {
                lore.add(PetGearTexts.plain("Q (ドロップ) キー: ペットを手放す（2回押し確認）", NamedTextColor.DARK_GRAY));
            }
        }
        meta.lore(lore);
        meta.getPersistentDataContainer().set(keys.chrome, PersistentDataType.BYTE, (byte) 1);
        meta.getPersistentDataContainer().set(hubPetIdKey, PersistentDataType.STRING, record.petId().toString());
        stack.setItemMeta(meta);
        return stack;
    }

    private String statusLabel(Player player, PetRecord record, Entity entity, boolean loaded) {
        if (record.inSoul()) {
            return "魂の控え";
        }
        if (!loaded) {
            return "遠隔/未読込";
        }
        if (rpgService.visuals().isInBackpack(entity)) {
            return "リュック中";
        }
        if (player.getPassengers().contains(entity)) {
            return "抱っこ中";
        }
        if ((entity instanceof Sittable s && s.isSitting()) || record.sitting()) {
            return "おすわり";
        }
        return "同行中";
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int raw = event.getRawSlot();
        ClickType click = event.getClick();
        if (click == ClickType.DOUBLE_CLICK || click == ClickType.MIDDLE || click == ClickType.UNKNOWN) {
            return;
        }
        if (holder.tab == Tab.GROWTH) {
            onGrowthClick(player, holder, raw);
            return;
        }
        switch (raw) {
            case SLOT_TAB_ACTIVE -> {
                holder.tab = Tab.ACTIVE;
                holder.page = 0;
                holder.confirmReleaseId = null;
                fill(player, holder);
            }
            case SLOT_TAB_SOUL -> {
                holder.tab = Tab.SOUL;
                holder.page = 0;
                holder.confirmReleaseId = null;
                fill(player, holder);
            }
            case SLOT_TAB_ARCHIVED -> {
                holder.tab = Tab.ARCHIVED;
                holder.page = 0;
                holder.confirmReleaseId = null;
                fill(player, holder);
            }
            case SLOT_PREV_PAGE -> {
                if (holder.page > 0) {
                    holder.page--;
                    fill(player, holder);
                }
            }
            case SLOT_NEXT_PAGE -> {
                holder.page++;
                fill(player, holder);
            }
            case SLOT_HUD_TOGGLE -> {
                if (isLedgerBlocked()) {
                    sendLedgerBlocked(player);
                } else {
                    boolean target = !rpgService.registry().isHudEnabled(player.getUniqueId());
                    // §8.5: the setter returns an explicit applied-and-saved result, never the
                    // current value — a blocked refusal must not look like the target was reached.
                    boolean applied = rpgService.registry().setHudEnabledWithResult(player.getUniqueId(), target);
                    if (!applied) {
                        sendLedgerBlocked(player);
                    } else {
                        player.sendMessage(PetGearTexts.plain(target ? "同行ミニHUDを ON にしました" : "同行ミニHUDを OFF にしました", NamedTextColor.AQUA));
                        if (bridge != null) {
                            bridge.pushHudNow(player);
                            bridge.notifyOwnerUpdated(player.getUniqueId());
                        }
                    }
                }
                fill(player, holder);
            }
            case SLOT_COMPANION_SWITCH -> {
                if (isLedgerBlocked()) {
                    sendLedgerBlocked(player);
                    fill(player, holder);
                } else if (bridge != null && player.getListeningPluginChannels().contains(PetWireCodec.S2C_CHANNEL)) {
                    if (!rpgService.registry().setClassicPreferredWithResult(player.getUniqueId(), false)) {
                        sendLedgerBlocked(player);
                        fill(player, holder);
                    } else {
                        player.closeInventory();
                        bridge.openTerminal(player, holder.tab == Tab.SOUL ? PetWireCodec.PetSnapshot.TAB_SOUL : PetWireCodec.PetSnapshot.TAB_OVERVIEW, null);
                    }
                }
            }
            case SLOT_DISMOUNT -> {
                var res = rpgService.dismountAll(player);
                player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.AQUA : NamedTextColor.GRAY));
                if (bridge != null) {
                    bridge.notifyOwnerUpdated(player.getUniqueId());
                }
                fill(player, holder);
            }
            case SLOT_CLOSE -> player.closeInventory();
            default -> {
                if (raw >= CARDS_START && raw <= CARDS_END) {
                    onPetCardClick(player, holder, event.getCurrentItem(), click);
                }
            }
        }
    }

    private void onPetCardClick(Player player, Holder holder, ItemStack clicked, ClickType click) {
        if (clicked == null || clicked.isEmpty() || !clicked.hasItemMeta()) {
            return;
        }
        String idStr = clicked.getItemMeta().getPersistentDataContainer().get(hubPetIdKey, PersistentDataType.STRING);
        UUID petId = parseUuid(idStr);
        if (petId == null) {
            return;
        }
        PetRecord record = rpgService.registry().getPet(petId);
        if (record == null || !player.getUniqueId().equals(record.ownerId())) {
            fill(player, holder);
            return;
        }
        if (record.archived()) {
            if (click == ClickType.LEFT) {
                var res = rpgService.unarchivePet(player, petId);
                player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
                if (bridge != null) {
                    bridge.notifyOwnerUpdated(player.getUniqueId());
                    bridge.pushHudNow(player);
                }
                fill(player, holder);
            }
            return;
        }
        if (record.inSoul()) {
            if (click == ClickType.LEFT) {
                var res = rpgService.revivePet(player, petId);
                player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
                if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
                fill(player, holder);
            } else if (click == ClickType.RIGHT) {
                var res = rpgService.reclaimSoulGear(player, petId);
                player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.AQUA : NamedTextColor.RED));
                if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
                fill(player, holder);
            } else if (click == ClickType.SHIFT_RIGHT) {
                long now = System.currentTimeMillis();
                if (petId.equals(holder.confirmReleaseId) && now <= holder.confirmReleaseUntilMs) {
                    holder.confirmReleaseId = null;
                    holder.confirmReleaseUntilMs = 0L;
                    var res = rpgService.releasePet(player, petId);
                    player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.YELLOW : NamedTextColor.RED));
                    if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
                    fill(player, holder);
                } else {
                    holder.confirmReleaseId = petId;
                    holder.confirmReleaseUntilMs = now + RELEASE_CONFIRM_MS;
                    player.sendMessage(PetGearTexts.plain(
                            "本当に「" + record.name() + "」を手放しますか？ 5秒以内にもう一度 Shift+右クリックで確定",
                            NamedTextColor.RED));
                    fill(player, holder);
                }
            }
            return;
        }

        if (click == ClickType.LEFT) {
            Entity live = Bukkit.getEntity(petId);
            if (!isNear(player, live)) {
                var callRes = rpgService.callPet(player, petId);
                if (!callRes.success()) {
                    player.sendMessage(PetGearTexts.plain(callRes.message(), NamedTextColor.RED));
                    return;
                }
                live = Bukkit.getEntity(petId);
            }
            if (!isNear(player, live)) {
                player.sendMessage(texts.petGone());
                fill(player, holder);
                return;
            }
            petGearGui.open(player, live);
        } else if (click == ClickType.RIGHT) {
            var res = rpgService.callPet(player, petId);
            player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.AQUA : NamedTextColor.RED));
            if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
            fill(player, holder);
        } else if (click == ClickType.SHIFT_LEFT) {
            holder.growthPetId = petId;
            holder.tab = Tab.GROWTH;
            holder.confirmPathSwitch = null;
            fill(player, holder);
        } else if (click == ClickType.SHIFT_RIGHT) {
            var res = rpgService.setBehavior(player, petId, record.behavior().next());
            player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
            if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
            fill(player, holder);
        } else if (click == ClickType.DROP) {
            long now = System.currentTimeMillis();
            if (petId.equals(holder.confirmReleaseId) && now <= holder.confirmReleaseUntilMs) {
                holder.confirmReleaseId = null;
                holder.confirmReleaseUntilMs = 0L;
                var res = rpgService.releasePet(player, petId);
                player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.YELLOW : NamedTextColor.RED));
                if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
                fill(player, holder);
            } else {
                holder.confirmReleaseId = petId;
                holder.confirmReleaseUntilMs = now + RELEASE_CONFIRM_MS;
                player.sendMessage(PetGearTexts.plain(
                        "本当に「" + record.name() + "」を手放しますか？ 5秒以内にもう一度 Q (ドロップ) キーで確定",
                        NamedTextColor.RED));
                fill(player, holder);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Holder holder) {
            openHolders.remove(holder.playerId, holder);
        }
    }

    private ItemStack tabItem(Material mat, String title, boolean selected, List<Component> lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(PetGearTexts.plain(title, selected ? NamedTextColor.GOLD : NamedTextColor.GRAY));
        meta.lore(lore);
        if (selected) {
            meta.setEnchantmentGlintOverride(true);
        }
        meta.getPersistentDataContainer().set(keys.chrome, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack infoItem(Material mat, String title, NamedTextColor color, List<Component> lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(PetGearTexts.plain(title, color));
        meta.lore(lore);
        meta.getPersistentDataContainer().set(keys.chrome, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack filler() {
        ItemStack stack = new ItemStack(Material.BLACK_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(PetGearTexts.plain(" ", NamedTextColor.DARK_GRAY));
        meta.getPersistentDataContainer().set(keys.chrome, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    private static boolean isNear(Player player, Entity pet) {
        return pet != null
                && pet.isValid()
                && !pet.isDead()
                && player.getWorld().equals(pet.getWorld())
                && player.getLocation().distanceSquared(pet.getLocation()) <= 24.0d * 24.0d;
    }

    static List<Component> guideLore() {
        return List.of(
                PetGearTexts.plain("Shift+素手右クリック: ペット装備画面を直接開く", NamedTextColor.GRAY),
                PetGearTexts.plain("アレイ契約: アメジストの欠片 Shift+右クリック", NamedTextColor.AQUA),
                PetGearTexts.plain("ウーパー契約: 熱帯魚（バケツ） Shift+右クリック", NamedTextColor.AQUA),
                PetGearTexts.plain("熱帯魚契約: コンブ / シーピクルス / 名札 Shift+右クリック", NamedTextColor.AQUA),
                PetGearTexts.plain("Shift+F: 抱っこ・背中リュックから下ろす", NamedTextColor.GRAY));
    }

    private static int countSoulGear(PetRecord record) {
        int count = 0;
        for (String b64 : record.soulGearBase64()) {
            if (b64 != null && !b64.isEmpty()) {
                count++;
            }
        }
        return count;
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private void fillGrowth(Player player, Holder holder) {
        Inventory inv = holder.inventory;
        inv.clear();
        for (int i = 0; i < SIZE; i++) {
            inv.setItem(i, filler());
        }
        PetRecord rec = holder.growthPetId == null ? null : rpgService.registry().getPet(holder.growthPetId);
        if (rec == null || !player.getUniqueId().equals(rec.ownerId()) || rec.inSoul()) {
            holder.tab = Tab.ACTIVE;
            fill(player, holder);
            return;
        }
        long now = System.currentTimeMillis();
        int stars = rec.awakeningStars();
        int maxLv = rec.effectiveMaxLevel(rpgService.settings().bondMaxLevel());
        int shards = PetReviveShard.countInInventory(player.getInventory(), keys.reviveShard);
        long bal = rpgService.balanceCoins(player.getUniqueId());

        inv.setItem(GROWTH_SLOT_BACK, infoItem(
                Material.ARROW,
                "◀ ペット一覧へ戻る",
                NamedTextColor.YELLOW,
                List.of(PetGearTexts.plain("クリックで一覧に戻る", NamedTextColor.GRAY))));
        int petCd = rpgService.remainingPetCooldownSec(rec, now);
        inv.setItem(GROWTH_SLOT_PET, infoItem(
                Material.PINK_DYE,
                "♥ ナデナデする",
                NamedTextColor.LIGHT_PURPLE,
                List.of(
                        PetGearTexts.plain("クリックで優しく撫でる（ご機嫌5分 / 絆XP+15）", NamedTextColor.GRAY),
                        PetGearTexts.plain(petCd > 0 ? "次XPまであと " + petCd + " 秒" : "絆XP獲得可能！", petCd > 0 ? NamedTextColor.YELLOW : NamedTextColor.GREEN))));
        inv.setItem(GROWTH_SLOT_INFO, infoItem(
                PetSpecies.speciesIconMaterial(rec.species()),
                rec.name() + (stars > 0 ? " ★" + stars : "") + " Lv." + rec.bondLevel() + "/" + maxLv,
                NamedTextColor.GOLD,
                List.of(
                        PetGearTexts.plain("性格(固定): " + rec.personality().japaneseLabel() + "（" + rec.personality().summary() + "）", NamedTextColor.YELLOW),
                        PetGearTexts.plain("ビルド系統: " + rec.buildPath().japaneseLabel(), NamedTextColor.AQUA),
                        PetGearTexts.plain("所持コイン: " + (bal >= 0 ? String.format(java.util.Locale.US, "%,d C", bal) : "取得不可") + " / 結晶: " + shards + "個", NamedTextColor.GREEN))));

        if (stars < PetBuildCatalog.MAX_AWAKENING_STARS) {
            int nextStar = stars + 1;
            long reqCoins = PetBuildCatalog.awakenCostCoins(nextStar);
            int reqShards = PetBuildCatalog.awakenCostShards(nextStar);
            int reqLv = PetBuildCatalog.maxLevelForStars(stars);
            boolean ready = rec.bondLevel() >= reqLv && shards >= reqShards;
            inv.setItem(GROWTH_SLOT_AWAKEN, tabItem(
                    Material.NETHER_STAR,
                    "★" + nextStar + " へ覚醒する",
                    ready,
                    List.of(
                            PetGearTexts.plain("条件: 絆 Lv." + reqLv + "（現在 Lv." + rec.bondLevel() + "）", rec.bondLevel() >= reqLv ? NamedTextColor.GREEN : NamedTextColor.RED),
                            PetGearTexts.plain("費用: " + String.format(java.util.Locale.US, "%,d C", reqCoins) + " + 魂の結晶×" + reqShards, NamedTextColor.GOLD),
                            PetGearTexts.plain("上限 Lv." + PetBuildCatalog.maxLevelForStars(nextStar) + " / 全ステ +" + PetBuildCatalog.awakenStatBonusPct(nextStar) + "%", NamedTextColor.AQUA))));
        } else {
            inv.setItem(GROWTH_SLOT_AWAKEN, tabItem(
                    Material.NETHER_STAR,
                    "★5 最大覚醒済み",
                    true,
                    List.of(PetGearTexts.plain("上限 Lv.50 / 全ステ +50% / 星オーラ解放済み", NamedTextColor.GOLD))));
        }
        inv.setItem(GROWTH_SLOT_ARCHIVE, infoItem(
                Material.ENDER_CHEST,
                "一覧から外す（非表示）",
                NamedTextColor.GRAY,
                List.of(
                        PetGearTexts.plain("実体・装備・成長データを保持したまま一覧から隠します", NamedTextColor.AQUA),
                        PetGearTexts.plain("「非表示一覧」や Shift+素手右クリックでいつでも戻せます", NamedTextColor.GRAY))));
        inv.setItem(SLOT_CLOSE, infoItem(Material.BARRIER, "閉じる", NamedTextColor.RED, List.of()));

        // 3 Build Paths
        fillPathBtn(inv, GROWTH_SLOT_PATH_STRIKER, Material.DIAMOND_SWORD, PetBuildCatalog.BuildPath.STRIKER, rec, holder, now);
        fillPathBtn(inv, GROWTH_SLOT_PATH_GUARDIAN, Material.SHIELD, PetBuildCatalog.BuildPath.GUARDIAN, rec, holder, now);
        fillPathBtn(inv, GROWTH_SLOT_PATH_SUPPORT, Material.GOLDEN_APPLE, PetBuildCatalog.BuildPath.SUPPORT, rec, holder, now);

        // 4 Tiers x 2 Choices
        if (rec.buildPath() != PetBuildCatalog.BuildPath.NONE) {
            for (int tier = 0; tier < PetBuildCatalog.BUILD_TIER_COUNT; tier++) {
                boolean unlocked = PetBuildCatalog.isTierUnlocked(tier, rec.bondLevel(), stars);
                String curNode = tier < rec.selectedNodes().size() ? rec.selectedNodes().get(tier) : "";
                List<PetBuildCatalog.BuildNode> pair = PetBuildCatalog.BuildNode.nodesForPathAndTier(rec.buildPath(), tier);
                if (pair.size() == 2) {
                    fillNodeBtn(inv, GROWTH_NODE_A_SLOTS[tier], pair.get(0), unlocked, pair.get(0).name().equals(curNode));
                    fillNodeBtn(inv, GROWTH_NODE_B_SLOTS[tier], pair.get(1), unlocked, pair.get(1).name().equals(curNode));
                }
            }
        }

        // 8 Accessories (slots 36..43)
        PetBuildCatalog.Accessory[] accs = PetBuildCatalog.Accessory.values();
        int unlockedAccSlots = PetBuildCatalog.accessorySlotsUnlocked(stars);
        for (int i = 0; i < accs.length && (GROWTH_ACC_START + i) < 45; i++) {
            PetBuildCatalog.Accessory acc = accs[i];
            boolean owned = rec.ownsAccessory(acc);
            boolean equipped = rec.isAccessoryEquipped(acc);
            Material mat = Material.matchMaterial(acc.iconMaterial());
            if (mat == null) mat = Material.AMETHYST_SHARD;
            List<Component> lore = new ArrayList<>();
            lore.add(PetGearTexts.plain(acc.summary(), NamedTextColor.AQUA));
            if (equipped) {
                lore.add(PetGearTexts.plain("状態: 装着中（クリックで外す）", NamedTextColor.GREEN));
            } else if (owned) {
                lore.add(PetGearTexts.plain("状態: 所持済（クリックで装着 / 枠 " + rec.equippedAccessories().size() + "/" + unlockedAccSlots + "）", NamedTextColor.YELLOW));
            } else {
                lore.add(PetGearTexts.plain("価格: " + String.format(java.util.Locale.US, "%,d C", acc.costCoins()) + "（クリックで購入）", NamedTextColor.GOLD));
            }
            inv.setItem(GROWTH_ACC_START + i, tabItem(mat, acc.japaneseLabel() + (equipped ? " [装着]" : ""), equipped, lore));
        }
    }

    private void fillPathBtn(
            Inventory inv, int slot, Material mat, PetBuildCatalog.BuildPath path, PetRecord rec, Holder holder, long now) {
        boolean active = rec.buildPath() == path;
        boolean armed = path == holder.confirmPathSwitch && now <= holder.confirmPathSwitchUntilMs;
        List<Component> lore = new ArrayList<>();
        lore.add(PetGearTexts.plain(path.summary(), NamedTextColor.GRAY));
        if (active) {
            lore.add(PetGearTexts.plain("現在選択中の系統", NamedTextColor.GREEN));
        } else if (rec.buildPath() == PetBuildCatalog.BuildPath.NONE) {
            lore.add(PetGearTexts.plain("クリックで選択（初回無料）", NamedTextColor.AQUA));
        } else if (armed) {
            lore.add(PetGearTexts.plain("▶ もう一度クリックで 1,000 C 消費し切替確定", NamedTextColor.RED));
        } else {
            lore.add(PetGearTexts.plain("クリックで切替（費用 1,000 C / 2回押し確認）", NamedTextColor.GOLD));
        }
        inv.setItem(slot, tabItem(mat, "系統: " + path.japaneseLabel(), active, lore));
    }

    private void fillNodeBtn(Inventory inv, int slot, PetBuildCatalog.BuildNode node, boolean unlocked, boolean selected) {
        Material mat = !unlocked ? Material.GRAY_DYE : (selected ? Material.LIME_DYE : Material.PAPER);
        List<Component> lore = new ArrayList<>();
        lore.add(PetGearTexts.plain(node.summary(), unlocked ? NamedTextColor.AQUA : NamedTextColor.DARK_GRAY));
        lore.add(PetGearTexts.plain(
                !unlocked ? "解放条件: " + PetBuildCatalog.tierUnlockLabel(node.tierIndex())
                        : (selected ? "装着中" : "クリックでこのノードを選択（無料）"),
                !unlocked ? NamedTextColor.RED : (selected ? NamedTextColor.GREEN : NamedTextColor.YELLOW)));
        inv.setItem(slot, tabItem(mat, "[" + PetBuildCatalog.tierUnlockLabel(node.tierIndex()) + "] " + node.japaneseLabel(), selected, lore));
    }

    private void onGrowthClick(Player player, Holder holder, int raw) {
        UUID petId = holder.growthPetId;
        PetRecord rec = petId == null ? null : rpgService.registry().getPet(petId);
        if (raw == SLOT_CLOSE) {
            player.closeInventory();
            return;
        }
        if (raw == GROWTH_SLOT_BACK || rec == null || !player.getUniqueId().equals(rec.ownerId()) || rec.inSoul()) {
            holder.tab = Tab.ACTIVE;
            fill(player, holder);
            return;
        }
        if (raw == GROWTH_SLOT_PET) {
            var res = rpgService.performPetting(player, petId, false, true);
            player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.LIGHT_PURPLE : NamedTextColor.RED));
            fill(player, holder);
            return;
        }
        if (raw == GROWTH_SLOT_ARCHIVE) {
            var res = rpgService.archivePet(player, petId);
            player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.AQUA : NamedTextColor.RED));
            if (res.success()) {
                holder.tab = Tab.ACTIVE;
                if (bridge != null) bridge.pushHudNow(player);
            }
            fill(player, holder);
            return;
        }
        if (raw == GROWTH_SLOT_AWAKEN) {
            rpgService.awakenPetAsync(player, petId, res -> {
                Player online = Bukkit.getPlayer(holder.playerId);
                if (online != null && online.isOnline()) {
                    online.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GOLD : NamedTextColor.RED));
                    if (online.getOpenInventory().getTopInventory().getHolder() == holder) {
                        fill(online, holder);
                    }
                }
            });
            return;
        }
        PetBuildCatalog.BuildPath clickedPath =
                raw == GROWTH_SLOT_PATH_STRIKER ? PetBuildCatalog.BuildPath.STRIKER
                        : (raw == GROWTH_SLOT_PATH_GUARDIAN ? PetBuildCatalog.BuildPath.GUARDIAN
                                : (raw == GROWTH_SLOT_PATH_SUPPORT ? PetBuildCatalog.BuildPath.SUPPORT : null));
        if (clickedPath != null) {
            if (rec.buildPath() != PetBuildCatalog.BuildPath.NONE && rec.buildPath() != clickedPath) {
                long now = System.currentTimeMillis();
                if (holder.confirmPathSwitch != clickedPath || now > holder.confirmPathSwitchUntilMs) {
                    holder.confirmPathSwitch = clickedPath;
                    holder.confirmPathSwitchUntilMs = now + RELEASE_CONFIRM_MS;
                    player.sendMessage(PetGearTexts.plain(
                            "系統を「" + clickedPath.japaneseLabel() + "」に切り替えますか？（1,000 C）5秒以内にもう一度クリックで確定",
                            NamedTextColor.GOLD));
                    fill(player, holder);
                    return;
                }
                holder.confirmPathSwitch = null;
            }
            rpgService.setBuildPathAsync(player, petId, clickedPath, res -> {
                Player online = Bukkit.getPlayer(holder.playerId);
                if (online != null && online.isOnline()) {
                    online.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.AQUA : NamedTextColor.RED));
                    if (online.getOpenInventory().getTopInventory().getHolder() == holder) {
                        fill(online, holder);
                    }
                }
            });
            return;
        }
        if (rec.buildPath() != PetBuildCatalog.BuildPath.NONE) {
            for (int tier = 0; tier < PetBuildCatalog.BUILD_TIER_COUNT; tier++) {
                int choice = raw == GROWTH_NODE_A_SLOTS[tier] ? 0 : (raw == GROWTH_NODE_B_SLOTS[tier] ? 1 : -1);
                if (choice >= 0) {
                    PetBuildCatalog.BuildNode node = PetBuildCatalog.BuildNode.resolve(rec.buildPath(), tier, choice);
                    if (node != null) {
                        var res = rpgService.selectBuildNode(player, petId, node);
                        player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
                        fill(player, holder);
                    }
                    return;
                }
            }
        }
        PetBuildCatalog.Accessory[] accs = PetBuildCatalog.Accessory.values();
        int accIdx = raw - GROWTH_ACC_START;
        if (accIdx >= 0 && accIdx < accs.length) {
            PetBuildCatalog.Accessory acc = accs[accIdx];
            if (rec.isAccessoryEquipped(acc)) {
                var res = rpgService.unequipAccessory(player, petId, acc);
                player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.YELLOW : NamedTextColor.RED));
                fill(player, holder);
            } else if (rec.ownsAccessory(acc)) {
                var res = rpgService.equipAccessory(player, petId, acc);
                player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GREEN : NamedTextColor.RED));
                fill(player, holder);
            } else {
                rpgService.buyAccessoryAsync(player, petId, acc, res -> {
                    Player online = Bukkit.getPlayer(holder.playerId);
                    if (online != null && online.isOnline()) {
                        online.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.GOLD : NamedTextColor.RED));
                        if (online.getOpenInventory().getTopInventory().getHolder() == holder) {
                            fill(online, holder);
                        }
                    }
                });
            }
        }
    }

    static final class Holder implements InventoryHolder {
        final UUID playerId;
        Tab tab;
        int page;
        Inventory inventory;
        UUID confirmReleaseId;
        long confirmReleaseUntilMs;
        UUID growthPetId;
        PetBuildCatalog.BuildPath confirmPathSwitch;
        long confirmPathSwitchUntilMs;

        Holder(UUID playerId, Tab tab) {
            this.playerId = playerId;
            this.tab = tab;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
