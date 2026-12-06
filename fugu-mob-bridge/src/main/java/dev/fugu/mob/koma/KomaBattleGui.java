package dev.fugu.mob.koma;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

/** Renders 54-slot vanilla-styled Chest GUIs for selection (with 10+ paging) and 3x7 Koma battle animation. */
final class KomaBattleGui {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

    static final int PAGE_SIZE = 9;
    static final int SLOT_PREV_PAGE = 45;
    static final int SLOT_RULES_SINGLE = 45;
    static final int SLOT_RULES_PAGED = 46;
    static final int SLOT_CLOSE_PAGED = 48;
    static final int SLOT_TIMER = 49;
    static final int SLOT_STATUS = 50;
    static final int SLOT_CANCEL = 52;
    static final int SLOT_CLOSE_SINGLE = 53;
    static final int SLOT_NEXT_PAGE = 53;
    static final int ARENA_CENTER_SLOT = 22;

    private static final int[] PERIMETER_RING = {
        10, 11, 12, 13, 14, 15, 16, 25, 34, 33, 32, 31, 30, 29, 28, 19
    };
    private static final int[] INNER_RING = {12, 13, 14, 23, 32, 31, 30, 21};
    private static final int[] KNOCKOUT_SLOTS = {10, 16, 28, 34, 11, 15, 29, 33};

    private static final Material[] KOMA_COLORS = {
        Material.RED_CONCRETE,
        Material.BLUE_CONCRETE,
        Material.LIME_CONCRETE,
        Material.YELLOW_CONCRETE,
        Material.PURPLE_CONCRETE,
        Material.CYAN_CONCRETE,
        Material.ORANGE_CONCRETE,
        Material.PINK_CONCRETE
    };

    private KomaBattleGui() {}

    static Inventory createInventory(
            String encounterId, UUID viewerId, String title, KomaGuiHolder.ScreenMode mode) {
        KomaGuiHolder holder = new KomaGuiHolder(encounterId, viewerId, mode);
        Inventory inv = Bukkit.createInventory(holder, 54, LEGACY.deserialize(title));
        holder.attach(inv);
        return inv;
    }

    static int[] entryColumns(int count) {
        return switch (count) {
            case 1 -> new int[] {4};
            case 2 -> new int[] {3, 5};
            case 3 -> new int[] {2, 4, 6};
            case 4 -> new int[] {1, 3, 5, 7};
            case 5 -> new int[] {2, 3, 4, 5, 6};
            case 6 -> new int[] {1, 2, 3, 5, 6, 7};
            case 7 -> new int[] {1, 2, 3, 4, 5, 6, 7};
            case 8 -> new int[] {0, 1, 2, 3, 5, 6, 7, 8};
            default -> new int[] {0, 1, 2, 3, 4, 5, 6, 7, 8};
        };
    }

    /** Orders unconfirmed entries first so active choices stay immediately visible across pages. */
    static List<KomaEntry> orderedEntriesForDisplay(
            List<KomaEntry> allEntries, Set<String> confirmedEntryIds) {
        if (allEntries == null || allEntries.isEmpty()) {
            return List.of();
        }
        Set<String> confirmed = confirmedEntryIds == null ? Set.of() : confirmedEntryIds;
        List<KomaEntry> open = new ArrayList<>(allEntries.size());
        List<KomaEntry> done = new ArrayList<>();
        for (KomaEntry entry : allEntries) {
            if (entry == null) {
                continue;
            }
            if (confirmed.contains(entry.id())) {
                done.add(entry);
            } else {
                open.add(entry);
            }
        }
        open.addAll(done);
        return List.copyOf(open);
    }

    static int totalPages(int entryCount) {
        if (entryCount <= 0) {
            return 1;
        }
        return (entryCount + PAGE_SIZE - 1) / PAGE_SIZE;
    }

    static int clampPage(int requestedPage, int entryCount) {
        int pages = totalPages(entryCount);
        return Math.max(0, Math.min(pages - 1, requestedPage));
    }

    static List<KomaEntry> pageSlice(List<KomaEntry> orderedEntries, int page) {
        if (orderedEntries == null || orderedEntries.isEmpty()) {
            return List.of();
        }
        int clamped = clampPage(page, orderedEntries.size());
        int start = clamped * PAGE_SIZE;
        int end = Math.min(orderedEntries.size(), start + PAGE_SIZE);
        return List.copyOf(orderedEntries.subList(start, end));
    }

    static Map<Integer, String> selectionSlotMap(List<KomaEntry> visibleEntries) {
        if (visibleEntries == null || visibleEntries.isEmpty()) {
            return Map.of();
        }
        int visible = Math.min(visibleEntries.size(), PAGE_SIZE);
        int[] cols = entryColumns(visible);
        Map<Integer, String> map = new HashMap<>();
        for (int i = 0; i < visible; i++) {
            map.put(9 + cols[i], visibleEntries.get(i).id());
        }
        return map;
    }

    static void renderSelection(
            Inventory inv,
            UUID viewerId,
            KomaBattleSession session,
            int viewerPage,
            int remainingSeconds,
            int totalSeconds) {
        ItemStack bg = pane(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < 54; i++) {
            inv.setItem(i, bg);
        }

        List<KomaEntry> ordered =
                orderedEntriesForDisplay(
                        session.request().entries(), session.confirmedEntryIds());
        int totalPages = totalPages(ordered.size());
        int page = clampPage(viewerPage, ordered.size());
        List<KomaEntry> pageEntries = pageSlice(ordered, page);

        int visible = pageEntries.size();
        int[] cols = entryColumns(visible);
        String myChoice = session.choiceOf(viewerId);
        boolean viewerConfirmed = session.isConfirmedPlayer(viewerId);

        for (int i = 0; i < visible; i++) {
            int col = cols[i];
            KomaEntry entry = pageEntries.get(i);
            KomaParticipant winner = session.confirmedWinner(entry.id());
            List<KomaParticipant> contenders = session.contendersFor(entry.id());

            inv.setItem(col, headerPane(entry.tier(), winner));
            inv.setItem(
                    9 + col,
                    buildEntryIcon(
                            entry,
                            winner,
                            contenders,
                            entry.id().equals(myChoice),
                            viewerConfirmed));

            if (winner != null) {
                inv.setItem(18 + col, playerHead(winner, true));
            } else {
                for (int r = 0; r < 3; r++) {
                    if (r < contenders.size()) {
                        List<String> extra = List.of();
                        if (r == 2 && contenders.size() > 3) {
                            extra = List.of("§7ほか §f" + (contenders.size() - 2) + " 名が希望中");
                        }
                        inv.setItem(18 + r * 9 + col, playerHead(contenders.get(r), false, extra));
                    }
                }
            }
        }

        // Bottom control bar (row 5)
        ItemStack timer = new ItemStack(Material.CLOCK, Math.max(1, Math.min(64, remainingSeconds)));
        ItemMeta tMeta = timer.getItemMeta();
        String phaseLabel =
                session.mode() == KomaGuiHolder.ScreenMode.RESELECTING ? "敗者再選択" : "お宝希望選択";
        String pageSuffix = totalPages > 1 ? " §7[" + (page + 1) + "/" + totalPages + "]" : "";
        tMeta.displayName(
                nonItalic("§e§l" + phaseLabel + " §7— §f残り §e" + remainingSeconds + "秒" + pageSuffix));
        tMeta.lore(
                List.of(
                        nonItalic(KomaBattleRules.progressBar(remainingSeconds, totalSeconds)),
                        nonItalic("§7全員選択で残り3秒に短縮")));
        timer.setItemMeta(tMeta);
        inv.setItem(SLOT_TIMER, timer);

        inv.setItem(SLOT_STATUS, viewerStatusItem(session, viewerId, myChoice, viewerConfirmed));
        if (!viewerConfirmed && myChoice != null) {
            inv.setItem(
                    SLOT_CANCEL,
                    simpleItem(Material.ORANGE_DYE, "§c選択を解除", List.of("§7クリックで現在の希望を解除")));
        }

        if (totalPages > 1) {
            inv.setItem(
                    SLOT_PREV_PAGE,
                    page > 0
                            ? simpleItem(
                                    Material.ARROW,
                                    "§e< 前ページ",
                                    List.of("§7ページ " + page + " / " + totalPages))
                            : pane(Material.GRAY_STAINED_GLASS_PANE, "§8先頭ページ"));
            inv.setItem(SLOT_RULES_PAGED, ruleBookItem(session));
            inv.setItem(
                    SLOT_CLOSE_PAGED,
                    simpleItem(
                            Material.IRON_DOOR,
                            "§7閉じる",
                            List.of("§7閉じても裏で進行します", "§f/loot §7でいつでも再表示")));
            inv.setItem(
                    SLOT_NEXT_PAGE,
                    page < totalPages - 1
                            ? simpleItem(
                                    Material.ARROW,
                                    "§e次ページ >",
                                    List.of("§7ページ " + (page + 2) + " / " + totalPages))
                            : pane(Material.GRAY_STAINED_GLASS_PANE, "§8最終ページ"));
        } else {
            inv.setItem(SLOT_RULES_SINGLE, ruleBookItem(session));
            inv.setItem(
                    SLOT_CLOSE_SINGLE,
                    simpleItem(
                            Material.IRON_DOOR,
                            "§7閉じる",
                            List.of("§7閉じても裏で進行します", "§f/loot §7でいつでも再表示")));
        }
    }

    static void renderBattleFrame(
            Inventory inv,
            KomaEntry contested,
            List<KomaParticipant> contenders,
            List<UUID> eliminationOrder,
            int frame,
            int totalFrames) {
        ItemStack dark = pane(Material.BLACK_STAINED_GLASS_PANE, " ");
        ItemStack mid = pane(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < 54; i++) {
            inv.setItem(i, i < 9 || i >= 45 || i % 9 == 0 || i % 9 == 8 ? dark : mid);
        }

        inv.setItem(4, buildEntryIcon(contested, null, contenders, false, false));

        int losersTotal = Math.max(0, eliminationOrder.size() - 1);
        int eliminatedCount;
        if (frame < 5) {
            eliminatedCount = 0;
        } else if (frame >= totalFrames - 2) {
            eliminatedCount = losersTotal;
        } else {
            int span = Math.max(1, totalFrames - 7);
            eliminatedCount = Math.min(losersTotal, 1 + ((frame - 5) * losersTotal) / span);
        }

        Map<UUID, Integer> colorIndex = new HashMap<>();
        for (int i = 0; i < contenders.size(); i++) {
            colorIndex.put(contenders.get(i).playerId(), i);
        }
        Map<UUID, KomaParticipant> byId = new HashMap<>();
        for (KomaParticipant p : contenders) {
            byId.put(p.playerId(), p);
        }

        UUID winnerId =
                eliminationOrder.isEmpty() ? null : eliminationOrder.get(eliminationOrder.size() - 1);
        if (frame >= totalFrames - 2 && winnerId != null) {
            for (int ringSlot : INNER_RING) {
                inv.setItem(ringSlot, pane(Material.YELLOW_STAINED_GLASS_PANE, "§6✦ 勝者決定！ ✦"));
            }
            KomaParticipant winner = byId.get(winnerId);
            if (winner != null) {
                int idx = colorIndex.getOrDefault(winnerId, 0);
                inv.setItem(ARENA_CENTER_SLOT, komaToken(winner, idx, "§6§l✦ 勝利！ ✦"));
            }
            for (int i = 0; i < losersTotal; i++) {
                UUID loserId = eliminationOrder.get(i);
                KomaParticipant loser = byId.get(loserId);
                if (loser != null && i < KNOCKOUT_SLOTS.length) {
                    inv.setItem(
                            KNOCKOUT_SLOTS[i],
                            simpleItem(
                                    Material.RED_STAINED_GLASS_PANE,
                                    "§c✖ 脱落: §7" + loser.playerName(),
                                    List.of("§7再選択または慰労報酬へ")));
                }
            }
        } else {
            List<UUID> active = new ArrayList<>();
            for (int i = eliminatedCount; i < eliminationOrder.size(); i++) {
                active.add(eliminationOrder.get(i));
            }
            int[] track = frame >= 6 ? INNER_RING : PERIMETER_RING;
            int step = Math.max(1, track.length / Math.max(1, active.size()));
            for (int i = 0; i < active.size(); i++) {
                UUID pid = active.get(i);
                KomaParticipant p = byId.get(pid);
                if (p == null) {
                    continue;
                }
                int slot = track[(frame * 2 + i * step) % track.length];
                inv.setItem(slot, komaToken(p, colorIndex.getOrDefault(pid, i), "§a回転衝突中！"));
            }
            for (int i = 0; i < eliminatedCount; i++) {
                UUID loserId = eliminationOrder.get(i);
                KomaParticipant loser = byId.get(loserId);
                if (loser != null && i < KNOCKOUT_SLOTS.length) {
                    inv.setItem(
                            KNOCKOUT_SLOTS[i],
                            simpleItem(
                                    Material.RED_STAINED_GLASS_PANE,
                                    "§c✖ 弾き飛ばされた: §7" + loser.playerName(),
                                    List.of()));
                }
            }
            inv.setItem(
                    ARENA_CENTER_SLOT,
                    pane(
                            frame % 2 == 0
                                    ? Material.ORANGE_STAINED_GLASS_PANE
                                    : Material.YELLOW_STAINED_GLASS_PANE,
                            "§e§lコマバトル決戦中！"));
        }

        List<String> statusLore = new ArrayList<>();
        statusLore.add("§7争奪お宝: §r" + contested.displayName());
        statusLore.add("§7参加コマ: §f" + contenders.size() + "体");
        inv.setItem(
                SLOT_TIMER,
                simpleItem(Material.FIREWORK_STAR, "§6§lコマ衝突バトル！", statusLore));
        inv.setItem(
                SLOT_CLOSE_SINGLE,
                simpleItem(Material.IRON_DOOR, "§7閉じる", List.of("§7裏で決着します（/loot）")));
    }

    private static ItemStack headerPane(KomaTier tier, KomaParticipant winner) {
        if (winner != null) {
            return pane(Material.LIME_STAINED_GLASS_PANE, "§a✔ 確定済み: §f" + winner.playerName());
        }
        return switch (tier) {
            case GRAND -> pane(Material.YELLOW_STAINED_GLASS_PANE, "§6§l★ 大当たり ★");
            case MEDIUM -> pane(Material.PURPLE_STAINED_GLASS_PANE, "§d§l◆ 中当たり ◆");
            case SMALL -> pane(Material.LIGHT_BLUE_STAINED_GLASS_PANE, "§b● 小当たり ●");
        };
    }

    private static ItemStack buildEntryIcon(
            KomaEntry entry,
            KomaParticipant winner,
            List<KomaParticipant> contenders,
            boolean selectedByViewer,
            boolean viewerConfirmed) {
        ItemStack icon;
        if (entry.displayIcon() != null && !entry.displayIcon().getType().isAir()) {
            icon = entry.displayIcon().clone();
        } else if (entry.itemReward() != null && !entry.itemReward().getType().isAir()) {
            icon = entry.itemReward().clone();
        } else {
            Material fallback =
                    switch (entry.tier()) {
                        case GRAND -> Material.NETHER_STAR;
                        case MEDIUM -> Material.GOLD_INGOT;
                        case SMALL -> Material.EMERALD;
                    };
            icon = new ItemStack(fallback);
        }
        ItemMeta meta = icon.getItemMeta();
        if (meta == null) {
            return icon;
        }
        String prefix =
                switch (entry.tier()) {
                    case GRAND -> "§6§l[大] ";
                    case MEDIUM -> "§d§l[中] ";
                    case SMALL -> "§b[小] ";
                };
        meta.displayName(nonItalic(prefix + "§r" + entry.displayName()));
        List<Component> lore = new ArrayList<>();
        if (meta.lore() != null) {
            lore.addAll(meta.lore());
        }
        for (String line : entry.loreLines()) {
            lore.add(nonItalic(line));
        }
        if (entry.coins() > 0 || entry.proofs() > 0 || entry.combatSkillRollTier() > 0) {
            lore.add(Component.empty());
            if (entry.coins() > 0) {
                lore.add(nonItalic("§6+ ふぐコイン §e" + entry.coins()));
            }
            if (entry.proofs() > 0) {
                lore.add(nonItalic("§b+ 狩人の証 §f" + entry.proofs()));
            }
            if (entry.combatSkillRollTier() > 0) {
                lore.add(nonItalic("§d+ 戦闘スキル抽選 §f(Tier " + entry.combatSkillRollTier() + ")"));
            }
        }
        lore.add(Component.empty());
        if (winner != null) {
            lore.add(nonItalic("§a✔ 確定済み: §f" + winner.playerName()));
        } else if (contenders.size() >= 2) {
            lore.add(nonItalic("§c⚔ 希望者 " + contenders.size() + "人 — コマバトル発生！"));
        } else if (contenders.size() == 1) {
            lore.add(nonItalic("§a● 単独希望 — このまま確定！"));
        } else {
            lore.add(nonItalic("§7希望者なし（空き枠）"));
        }
        if (selectedByViewer) {
            lore.add(nonItalic("§a§l▶ あなたの選択中"));
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
        } else if (winner == null && !viewerConfirmed) {
            lore.add(nonItalic("§eクリックして希望する"));
        }
        meta.lore(lore);
        icon.setItemMeta(meta);
        return icon;
    }

    private static ItemStack playerHead(KomaParticipant p, boolean confirmed) {
        return playerHead(p, confirmed, List.of());
    }

    private static ItemStack playerHead(
            KomaParticipant p, boolean confirmed, List<String> extraLore) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        ItemMeta meta = head.getItemMeta();
        if (meta instanceof SkullMeta skull) {
            OfflinePlayer offline = Bukkit.getOfflinePlayer(p.playerId());
            skull.setOwningPlayer(offline);
            String title =
                    (confirmed ? "§a✔ " : "§f")
                            + p.playerName()
                            + (p.mvpLabel() != null ? " §6★" + p.mvpLabel() : "");
            skull.displayName(nonItalic(title));
            List<Component> lore = new ArrayList<>();
            lore.add(nonItalic("§7勝率重み: §f" + String.format("%.2fx", p.weight())));
            if (p.mvpLabel() != null) {
                lore.add(nonItalic("§6★ " + p.mvpLabel() + " 優遇"));
            }
            for (String extra : extraLore) {
                lore.add(nonItalic(extra));
            }
            skull.lore(lore);
            head.setItemMeta(skull);
        }
        return head;
    }

    private static ItemStack komaToken(KomaParticipant p, int colorIdx, String stateLine) {
        Material mat = KOMA_COLORS[Math.floorMod(colorIdx, KOMA_COLORS.length)];
        List<String> lore = new ArrayList<>();
        lore.add(stateLine);
        lore.add("§7重み: §f" + String.format("%.2fx", p.weight()));
        if (p.mvpLabel() != null) {
            lore.add("§6★ " + p.mvpLabel());
        }
        String name = "§f§l" + p.playerName() + (p.mvpLabel() != null ? " §6★" : "");
        return simpleItem(mat, name, lore);
    }

    private static ItemStack ruleBookItem(KomaBattleSession session) {
        List<String> lore = new ArrayList<>();
        if (session.request().soloDraft()) {
            lore.add("§73つの候補から §e1つ §7を選ぼう！");
        } else {
            lore.add("§7・単独希望 → §a即確定＆獲得！");
            lore.add("§7・複数人が被る → §cコマバトルで1名決定！");
            lore.add("§7・敗者は残り枠から §e再選択 §7(10秒)");
        }
        if (session.request().consolationCoins() > 0 || session.request().consolationProofs() > 0) {
            lore.add(
                    "§7・敗者慰労: §6+"
                            + session.request().consolationCoins()
                            + "コイン §7/ §b証+"
                            + session.request().consolationProofs());
        }
        return simpleItem(Material.BOOK, "§6§lコマバトルのルール", lore);
    }

    private static ItemStack viewerStatusItem(
            KomaBattleSession session, UUID viewerId, String myChoice, boolean confirmed) {
        if (confirmed) {
            return simpleItem(
                    Material.NETHER_STAR,
                    "§a§l獲得確定済み！",
                    List.of("§7他プレイヤーの決着を待っています"));
        }
        if (myChoice != null) {
            KomaEntry entry = session.findEntry(myChoice);
            String label = entry == null ? myChoice : entry.displayName();
            return simpleItem(
                    Material.EMERALD,
                    "§a選択中: §r" + label,
                    List.of("§7別のお宝をクリックで変更可"));
        }
        return simpleItem(
                Material.PAPER,
                "§eお宝未選択",
                List.of("§7上段のお宝をクリックして選択！", "§7時間切れ時は空き枠へ自動割当"));
    }

    private static ItemStack pane(Material mat, String name) {
        return simpleItem(mat, name, List.of());
    }

    private static ItemStack simpleItem(Material mat, String name, List<String> loreLines) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(nonItalic(name));
            if (!loreLines.isEmpty()) {
                List<Component> lore = new ArrayList<>(loreLines.size());
                for (String line : loreLines) {
                    lore.add(nonItalic(line));
                }
                meta.lore(lore);
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    private static Component nonItalic(String legacyText) {
        return LEGACY.deserialize(legacyText == null ? "" : legacyText)
                .decoration(TextDecoration.ITALIC, false);
    }
}
