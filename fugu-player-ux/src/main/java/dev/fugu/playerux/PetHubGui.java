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
    public static final int SLOT_SHARD_INFO = 3;
    public static final int SLOT_COUNT_INFO = 4;
    public static final int SLOT_HUD_TOGGLE = 6;
    public static final int SLOT_COMPANION_SWITCH = 7;
    public static final int SLOT_CLOSE = 8;
    public static final int CARDS_START = 9;
    public static final int CARDS_END = 44;
    public static final int SLOT_HINT = 49;
    public static final int SLOT_DISMOUNT = 53;

    private static final long RELEASE_CONFIRM_MS = 5_000L;
    static final Component TITLE =
            Component.text("ペット管理ハブ", PetGearTexts.CHEST_TITLE_COLOR)
                    .decoration(TextDecoration.ITALIC, false);

    public enum Tab {
        ACTIVE,
        SOUL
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
        Inventory inv = holder.inventory;
        inv.clear();
        for (int i = 0; i < 9; i++) {
            inv.setItem(i, filler());
        }
        for (int i = 45; i < 54; i++) {
            inv.setItem(i, filler());
        }
        List<PetRecord> allPets = rpgService.registry().petsOf(player.getUniqueId());
        long activeCount = allPets.stream().filter(p -> !p.inSoul()).count();
        long soulCount = allPets.stream().filter(PetRecord::inSoul).count();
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
        inv.setItem(SLOT_SHARD_INFO, infoItem(
                Material.ECHO_SHARD,
                "魂の結晶: " + shards + " 個",
                NamedTextColor.AQUA,
                List.of(
                        PetGearTexts.plain("魂の控えからペットを蘇生するのに 1 個使用", NamedTextColor.GRAY),
                        PetGearTexts.plain("敵対モブ 3% / ボス級 100% でドロップ", NamedTextColor.DARK_AQUA))));
        inv.setItem(SLOT_COUNT_INFO, infoItem(
                Material.NAME_TAG,
                "登録数: " + allPets.size() + " / " + rpgService.settings().maxPetsPerPlayer() + " 匹",
                NamedTextColor.GOLD,
                List.of(
                        PetGearTexts.plain("活動中: " + activeCount + " 匹 / 魂の控え: " + soulCount + " 匹", NamedTextColor.GRAY),
                        PetGearTexts.plain("呼び寄せCD: " + rpgService.remainingCallCooldownSec(player.getUniqueId()) + "秒 / 蘇生CD: "
                                + rpgService.remainingReviveCooldownSec(player.getUniqueId()) + "秒", NamedTextColor.DARK_GRAY))));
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
                .filter(p -> holder.tab == Tab.SOUL ? p.inSoul() : !p.inSoul())
                .toList();
        int slot = CARDS_START;
        long now = System.currentTimeMillis();
        for (PetRecord record : shown) {
            if (slot > CARDS_END) {
                break;
            }
            inv.setItem(slot++, petCard(player, record, holder, now));
        }

        inv.setItem(SLOT_HINT, infoItem(
                Material.BOOK,
                "操作ガイド",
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
        meta.displayName(PetGearTexts.plain(record.name() + " (Lv." + record.bondLevel() + ")", NamedTextColor.GOLD));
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
                "スキル: " + PetRpgMath.passiveName(record.species()) + (rank > 0 ? " Rank " + rank : " (Lv5解放)"),
                NamedTextColor.LIGHT_PURPLE));

        if (record.inSoul()) {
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
            lore.add(PetGearTexts.plain("Shift+左: おすわり切替", NamedTextColor.YELLOW));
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
        switch (raw) {
            case SLOT_TAB_ACTIVE -> {
                holder.tab = Tab.ACTIVE;
                holder.confirmReleaseId = null;
                fill(player, holder);
            }
            case SLOT_TAB_SOUL -> {
                holder.tab = Tab.SOUL;
                holder.confirmReleaseId = null;
                fill(player, holder);
            }
            case SLOT_HUD_TOGGLE -> {
                boolean next = rpgService.registry().setHudEnabled(
                        player.getUniqueId(), !rpgService.registry().isHudEnabled(player.getUniqueId()));
                player.sendMessage(PetGearTexts.plain(next ? "同行ミニHUDを ON にしました" : "同行ミニHUDを OFF にしました", NamedTextColor.AQUA));
                if (bridge != null) {
                    bridge.pushHudNow(player);
                    bridge.notifyOwnerUpdated(player.getUniqueId());
                }
                fill(player, holder);
            }
            case SLOT_COMPANION_SWITCH -> {
                if (bridge != null && player.getListeningPluginChannels().contains(PetWireCodec.S2C_CHANNEL)) {
                    rpgService.registry().setClassicPreferred(player.getUniqueId(), false);
                    player.closeInventory();
                    bridge.openTerminal(player, holder.tab == Tab.SOUL ? PetWireCodec.PetSnapshot.TAB_SOUL : PetWireCodec.PetSnapshot.TAB_OVERVIEW, null);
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
            var res = rpgService.toggleSit(player, petId);
            player.sendMessage(PetGearTexts.plain(res.message(), res.success() ? NamedTextColor.YELLOW : NamedTextColor.RED));
            if (bridge != null) bridge.notifyOwnerUpdated(player.getUniqueId());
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

    static final class Holder implements InventoryHolder {
        final UUID playerId;
        Tab tab;
        Inventory inventory;
        UUID confirmReleaseId;
        long confirmReleaseUntilMs;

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
