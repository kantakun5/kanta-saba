package dev.fugu.raid;

import dev.fugu.api.combat.BossElement;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Vanilla-styled 54-slot chest lobby GUI following {@code MINECRAFT-UI-DESIGN-SYSTEM.md} §5.
 */
public final class RaidLobbyGui {
    public static final int GUI_SIZE = 54;
    public static final Component TITLE =
            Component.text("ふぐレイド ロビー", NamedTextColor.GOLD)
                    .decoration(TextDecoration.BOLD, true);
    public static final NamespacedKey ACTION_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:lobby_action"));

    public static final int SLOT_INFO = 4;
    public static final int SLOT_TIER_1 = 10;
    public static final int SLOT_TIER_2 = 12;
    public static final int SLOT_TIER_3 = 14;
    public static final int SLOT_TIER_4 = 16;
    public static final int SLOT_MEMBER_BASE = 28;
    public static final int SLOT_STATS_PREVIEW = 33;
    public static final int SLOT_PARTY_ACTION = 38;
    public static final int SLOT_READY_TOGGLE = 40;
    public static final int SLOT_START_RAID = 42;
    public static final int SLOT_SELL_ARTIFACTS = 44;
    public static final int SLOT_CLOSE = 53;

    private final RaidLobbyService lobbyService;
    private final RaidRunService runService;
    private volatile RaidStatsStore statsStore;
    private volatile RaidArtifactExchangeService exchangeService;

    public RaidLobbyGui(RaidLobbyService lobbyService, RaidRunService runService) {
        this.lobbyService = Objects.requireNonNull(lobbyService, "lobbyService");
        this.runService = Objects.requireNonNull(runService, "runService");
    }

    public void bindWave4Services(
            RaidStatsStore statsStore, RaidArtifactExchangeService exchangeService) {
        this.statsStore = statsStore;
        this.exchangeService = exchangeService;
    }

    public void open(Player player) {
        if (player == null) {
            return;
        }
        RaidLobbyHolder holder = new RaidLobbyHolder(player.getUniqueId());
        Inventory inv = Bukkit.createInventory(holder, GUI_SIZE, TITLE);
        holder.setInventory(inv);
        populateInventory(player.getUniqueId(), inv);
        player.openInventory(inv);
    }

    public void refreshIfViewing(UUID playerId) {
        if (playerId == null || Bukkit.getServer() == null) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        Inventory top = player.getOpenInventory().getTopInventory();
        if (top != null && top.getHolder() instanceof RaidLobbyHolder) {
            populateInventory(playerId, top);
        }
    }

    public void populateInventory(UUID viewerId, Inventory inv) {
        Objects.requireNonNull(viewerId, "viewerId");
        Objects.requireNonNull(inv, "inv");
        ItemStack filler = fillerPane();
        for (int i = 0; i < GUI_SIZE; i++) {
            inv.setItem(i, filler);
        }

        RaidParty party = lobbyService.partyOf(viewerId);
        RaidTier selectedTier = lobbyService.preferredTier(viewerId);
        boolean runBusy = runService != null && runService.isBusy();

        inv.setItem(SLOT_INFO, buildInfoItem(party, selectedTier, runBusy));
        long nowMs = System.currentTimeMillis();
        inv.setItem(
                SLOT_TIER_1,
                buildTierButton(
                        RaidTier.TIER_1,
                        Material.IRON_SWORD,
                        selectedTier == RaidTier.TIER_1,
                        party == null || party.isLeader(viewerId),
                        statsStore != null ? statsStore.cooldownRemainingSeconds(viewerId, RaidTier.TIER_1, nowMs) : 0L));
        inv.setItem(
                SLOT_TIER_2,
                buildTierButton(
                        RaidTier.TIER_2,
                        Material.DIAMOND_SWORD,
                        selectedTier == RaidTier.TIER_2,
                        party == null || party.isLeader(viewerId),
                        statsStore != null ? statsStore.cooldownRemainingSeconds(viewerId, RaidTier.TIER_2, nowMs) : 0L));
        inv.setItem(
                SLOT_TIER_3,
                buildTierButton(
                        RaidTier.TIER_3,
                        Material.NETHERITE_SWORD,
                        selectedTier == RaidTier.TIER_3,
                        party == null || party.isLeader(viewerId),
                        statsStore != null ? statsStore.cooldownRemainingSeconds(viewerId, RaidTier.TIER_3, nowMs) : 0L));
        inv.setItem(
                SLOT_TIER_4,
                buildTierButton(
                        RaidTier.TIER_4,
                        Material.NETHER_STAR,
                        selectedTier == RaidTier.TIER_4,
                        party == null || party.isLeader(viewerId),
                        statsStore != null ? statsStore.cooldownRemainingSeconds(viewerId, RaidTier.TIER_4, nowMs) : 0L));

        populateMemberSlots(viewerId, party, inv);
        inv.setItem(SLOT_STATS_PREVIEW, buildStatsPreviewItem(viewerId, statsStore));
        inv.setItem(SLOT_PARTY_ACTION, buildPartyActionButton(party));
        inv.setItem(SLOT_READY_TOGGLE, buildReadyButton(viewerId, party));
        inv.setItem(SLOT_START_RAID, buildStartButton(viewerId, party, selectedTier, runBusy));
        inv.setItem(SLOT_SELL_ARTIFACTS, buildSellArtifactsButton(viewerId, exchangeService));
        inv.setItem(SLOT_CLOSE, buildCloseButton());
    }

    private static void populateMemberSlots(UUID viewerId, RaidParty party, Inventory inv) {
        List<UUID> members =
                party != null ? party.members() : List.of(viewerId);
        for (int i = 0; i < RaidParty.MAX_MEMBERS; i++) {
            int slot = SLOT_MEMBER_BASE + i;
            if (i < members.size()) {
                UUID memberId = members.get(i);
                boolean inParty = party != null;
                boolean isLeader = !inParty || party.isLeader(memberId);
                boolean isReady = !inParty || party.isReady(memberId);
                String name = RaidLobbyService.resolvePlayerName(memberId);
                String role = isLeader ? "[リーダー] " : "[メンバー] ";
                NamedTextColor titleColor =
                        isReady ? NamedTextColor.GREEN : NamedTextColor.YELLOW;
                List<String> lore = new ArrayList<>();
                lore.add(isReady ? "状態: 準備完了 (Ready)" : "状態: 準備中");
                if (!inParty) {
                    lore.add("ソロ出撃モード（/raid party create でPT作成）");
                } else if (isLeader) {
                    lore.add("難易度選択・レイド開始権限");
                }
                inv.setItem(
                        slot,
                        button(
                                Material.PLAYER_HEAD,
                                "",
                                role + name,
                                titleColor,
                                lore,
                                false));
            } else {
                inv.setItem(
                        slot,
                        button(
                                Material.LIGHT_GRAY_STAINED_GLASS_PANE,
                                "",
                                "空き枠 (" + (i + 1) + "/" + RaidParty.MAX_MEMBERS + ")",
                                NamedTextColor.GRAY,
                                List.of("/raid party invite <プレイヤー名> で招待"),
                                false));
            }
        }
    }

    private static ItemStack buildInfoItem(RaidParty party, RaidTier tier, boolean runBusy) {
        List<String> lore = new ArrayList<>();
        lore.add("選択難易度: " + tier.displayName());
        lore.add(
                party == null
                        ? "編成: ソロ（最大4人パーティ対応）"
                        : "編成: パーティ (" + party.memberCount() + "/" + RaidParty.MAX_MEMBERS + "人)");
        lore.add(runBusy ? "状態: レイド稼働中（同一パーティのみ /raid join で途中参加可／ソロ開始ランは不可）" : "状態: 待機中（出撃可能）");
        lore.add("自前装備は100%保護 / 死亡時は戦利品全ロスト");
        return button(
                Material.COMPASS,
                "",
                "ふぐレイド ロビー案内",
                NamedTextColor.YELLOW,
                lore,
                false);
    }

    static ItemStack buildTierButton(
            RaidTier tier,
            Material material,
            boolean selected,
            boolean canSelect,
            long cooldownRemSec) {
        String title = tier.displayName() + (selected ? " [選択中]" : "");
        NamedTextColor color = selected ? NamedTextColor.GREEN : NamedTextColor.AQUA;
        int minutes = tier.durationSeconds() / 60;
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
        List<String> lore = new ArrayList<>();
        lore.add("階層: " + tier.floors() + "F / 制限時間: " + minutes + "分");
        lore.add("入場料: ¥" + nf.format(tier.entryCostCoins()) + " コイン (CD " + (tier.cooldownSeconds() / 60) + "分)");
        if (cooldownRemSec > 0L) {
            lore.add("現在のCD残り: " + (cooldownRemSec / 60L) + "分" + (cooldownRemSec % 60L) + "秒");
        }
        lore.add(
                "期待お宝: ¥"
                        + nf.format(tier.expectedTreasureMin())
                        + "〜¥"
                        + nf.format(tier.expectedTreasureMax()));
        lore.add("ボス: " + tier.bossName() + " (ソロHP " + nf.format((long) tier.soloBossHp()) + ")");
        // B-275 §2.6: 弱点行を既存枠内へ追記する（枠数・操作は不変）。
        BossElement weakness = RaidBossArchetype.forTier(tier).weakness();
        if (weakness != null) {
            lore.add("弱点: " + weakness.displayJa() + "（弱点命中で体勢蓄積 2 倍）");
        }
        String mutatorDesc =
                tier == RaidTier.TIER_4
                        ? "深層変異(Mutator): 2〜3種"
                        : (tier.hasMutator() ? "深層変異(Mutator): 1〜2種" : "深層変異(Mutator): なし");
        lore.add(mutatorDesc);
        lore.add(canSelect ? "クリックで難易度を選択" : "リーダーのみ難易度を変更できます");
        return button(material, "tier:" + tier.name(), title, color, lore, selected);
    }

    private static ItemStack buildStatsPreviewItem(
            UUID viewerId, RaidStatsStore statsStore) {
        if (statsStore == null) {
            return button(
                    Material.BOOK,
                    "stats:open",
                    "戦績・ランキング",
                    NamedTextColor.YELLOW,
                    List.of("クリックで詳細戦績・ランキングを表示"),
                    false);
        }
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
        RaidStatsStore.PlayerStats ps = statsStore.snapshot(viewerId);
        return button(
                Material.BOOK,
                "stats:open",
                "戦績・ランキング [" + ps.rank().displayName() + "]",
                NamedTextColor.YELLOW,
                List.of(
                        "出撃: " + nf.format(ps.runsStarted()) + "回 / 脱出: " + nf.format(ps.extractions()) + "回",
                        "ボス討伐: " + nf.format(ps.bossKills()) + "体",
                        "最高 1周お宝: ¥" + nf.format(ps.bestRunCoins()),
                        "クリックで個人戦績・Top5を表示"),
                ps.extractions() > 0);
    }

    private static ItemStack buildSellArtifactsButton(
            UUID viewerId, RaidArtifactExchangeService exchangeService) {
        Player viewer = Bukkit.getServer() != null ? Bukkit.getPlayer(viewerId) : null;
        RaidArtifactExchangeService.AppraisalSummary summary =
                (exchangeService != null && viewer != null)
                        ? exchangeService.summarizeCarriedExtracted(viewer)
                        : new RaidArtifactExchangeService.AppraisalSummary(0, 0L, 0L);
        if (summary.overflow()) {
            return button(
                    Material.GOLD_INGOT,
                    "raid:sell_artifacts",
                    "鑑定お宝を一括換金（上限超過）",
                    NamedTextColor.RED,
                    List.of(
                            "所持鑑定品: " + summary.itemCount() + " 点",
                            "換金額がシステム上限を超えています",
                            "一部を預けて分割換金してください"),
                    true);
        }
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
        boolean hasItems = summary.itemCount() > 0 && summary.totalCoins() > 0L;
        return button(
                hasItems ? Material.GOLD_INGOT : Material.IRON_NUGGET,
                "raid:sell_artifacts",
                "鑑定お宝を一括換金",
                hasItems ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                hasItems
                        ? List.of(
                                "所持鑑定品: " + summary.itemCount() + " 点",
                                "換金見込額: ¥" + nf.format(summary.totalCoins()) + " コイン",
                                "クリックで一括換金（通常ワールド専用）")
                        : List.of(
                                "脱出済みの鑑定お宝を所持していません",
                                "レイド内で拾ったお宝を脱出後に換金できます"),
                hasItems);
    }

    private static ItemStack buildPartyActionButton(RaidParty party) {
        if (party == null) {
            return button(
                    Material.OAK_DOOR,
                    "party:create",
                    "パーティ作成",
                    NamedTextColor.AQUA,
                    List.of("最大4人の協力パーティを作成します", "作成後は /raid party invite <名前> で招待"),
                    false);
        }
        return button(
                Material.DARK_OAK_DOOR,
                "party:leave",
                "パーティ離脱",
                NamedTextColor.RED,
                List.of("現在のパーティから離脱します", "全員抜けると自動解散します"),
                false);
    }

    private static ItemStack buildReadyButton(UUID viewerId, RaidParty party) {
        if (party == null) {
            return button(
                    Material.LIME_DYE,
                    "party:ready",
                    "準備状態: ソロ即時出撃可",
                    NamedTextColor.GREEN,
                    List.of("ソロ時は常に準備完了扱いです"),
                    false);
        }
        boolean ready = party.isReady(viewerId);
        return button(
                ready ? Material.LIME_DYE : Material.GRAY_DYE,
                "party:ready",
                ready ? "準備完了 (クリックで解除)" : "準備待機中 (クリックでReady)",
                ready ? NamedTextColor.GREEN : NamedTextColor.YELLOW,
                List.of("パーティ全員がReadyになると開始できます"),
                ready);
    }

    private static ItemStack buildStartButton(
            UUID viewerId, RaidParty party, RaidTier tier, boolean runBusy) {
        boolean isLeader = party == null || party.isLeader(viewerId);
        boolean allReady = party == null || party.isAllReady();
        boolean canStart = !runBusy && isLeader && allReady;
        List<String> lore = new ArrayList<>();
        lore.add("選択難易度: " + tier.displayName());
        if (runBusy) {
            lore.add("現在別のレイドランが稼働中です");
        } else if (!isLeader) {
            lore.add("リーダーのみレイドを開始できます");
        } else if (!allReady) {
            lore.add("未準備のメンバーがいるため開始できません");
        } else {
            lore.add("クリックでダンジョン生成・全員同時突入！");
        }
        return button(
                canStart ? Material.EMERALD_BLOCK : Material.REDSTONE_BLOCK,
                "raid:start",
                canStart ? "レイド開始" : "開始不可",
                canStart ? NamedTextColor.GREEN : NamedTextColor.RED,
                lore,
                canStart);
    }

    private static ItemStack buildCloseButton() {
        return button(
                Material.BARRIER,
                "close",
                "閉じる",
                NamedTextColor.RED,
                List.of("ロビー画面を閉じます"),
                false);
    }

    static ItemStack fillerPane() {
        ItemStack stack = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(" ").decoration(TextDecoration.ITALIC, false));
        stack.setItemMeta(meta);
        return stack;
    }

    static ItemStack button(
            Material material,
            String action,
            String title,
            NamedTextColor color,
            List<String> loreLines,
            boolean glint) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>(loreLines.size());
        for (String line : loreLines) {
            if (line == null || line.isBlank()) {
                lore.add(Component.empty());
            } else {
                lore.add(
                        Component.text(line, NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false));
            }
        }
        meta.lore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        if (glint) {
            meta.setEnchantmentGlintOverride(true);
        }
        if (action != null && !action.isBlank()) {
            meta.getPersistentDataContainer().set(ACTION_KEY, PersistentDataType.STRING, action);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    public static String readAction(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta()
                .getPersistentDataContainer()
                .get(ACTION_KEY, PersistentDataType.STRING);
    }

    public static void clickSound(Player player) {
        if (player != null && player.getWorld() != null && player.getLocation() != null) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
        }
    }
}
