package dev.fugu.playerux.guide;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.api.plaza.PlazaAvailabilitySpi;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * B-287「冒険ガイド」チェストGUI（非ネオン・日本語・表示専用）。
 * トップは54枠（7章アイコン＋次の一歩＋Companionボタン＋閉じる）、章詳細は27枠
 * （3ステップ＋章ゴール＋戻る）。アイテムクリックでプラグインコマンド実行はしない
 * （例外は「Companion専用画面で見る」ボタン＝{@code /guide ui} をプレイヤー自身に実行させるもの）。
 * holder 判定を厳密に行い、対象外インベントリのクリックは一切扱わない。
 */
public final class GuideChestGui {

    public static final Component TOP_TITLE =
            Component.text("冒険ガイド", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);
    public static final Component DETAIL_TITLE_PREFIX =
            Component.text("冒険ガイド ", NamedTextColor.GOLD)
                    .decoration(TextDecoration.BOLD, true);

    /** トップ画面の章アイコンスロット（上から2行目・左寄せ7枠）。 */
    static final int[] TOP_CHAPTER_SLOTS = {10, 11, 12, 13, 14, 15, 16};
    static final int TOP_NEXT_SLOT = 22;
    static final int TOP_UI_SLOT = 48;
    static final int TOP_CLOSE_SLOT = 49;
    /** B-304 冒険者広場ボタン（実効可用なときのみ表示）。 */
    static final int TOP_PLAZA_SLOT = 50;
    static final String PLAZA_TITLE_TEXT = "冒険者広場へ行く";
    static final String PLAZA_LORE_LINE_1 = "体験設備・出発案内・最大9商人の広場へ移動";
    static final String PLAZA_LORE_LINE_2 = "無料・3秒静止詠唱（/hub back で元の場所へ帰還）";
    static final String PLAZA_LORE_LINE_3 = "クリックで /hub を実行します";

    /** 詳細画面のステッポット（2行目に3枠）。 */
    static final int[] DETAIL_STEP_SLOTS = {10, 13, 16};
    static final int DETAIL_GOAL_SLOT = 22;
    static final int DETAIL_BACK_SLOT = 26;

    private final GuideService service;
    private final Predicate<Player> plazaAvailability;

    public GuideChestGui(GuideService service) {
        this(service, GuideChestGui::defaultPlazaAvailable);
    }

    public GuideChestGui(GuideService service, Predicate<Player> plazaAvailability) {
        this.service = service;
        this.plazaAvailability = plazaAvailability;
    }

    /** 広場実効可用性の既定判定（SPI 未登録・例外時は Fail-Closed で常に false）。 */
    private static boolean defaultPlazaAvailable(Player player) {
        try {
            if (Bukkit.getServer() == null || player == null) {
                return false;
            }
            PlazaAvailabilitySpi spi =
                    Bukkit.getServicesManager().load(PlazaAvailabilitySpi.class);
            return evaluatePlazaAvailability(
                    spi,
                    player.getUniqueId(),
                    player.hasPermission(AdventurePlazaConstants.PERM_USE));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 純粋判定ヘルパー（SPI・権限・例外を Fail-Closed で集約する）。 */
    static boolean evaluatePlazaAvailability(
            PlazaAvailabilitySpi spi, UUID playerId, boolean hasPermission) {
        try {
            return spi != null
                    && playerId != null
                    && hasPermission
                    && spi.isPlazaAvailable()
                    && spi.isPlazaAvailableFor(playerId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** {@code player} に対して広場ボタン／遷移を許可するかどうか（null・例外時は false）。 */
    boolean isPlazaAvailable(Player player) {
        if (player == null || plazaAvailability == null) {
            return false;
        }
        try {
            return plazaAvailability.test(player);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isPlazaTopSlot(int rawSlot) {
        return rawSlot == TOP_PLAZA_SLOT;
    }

    static Optional<GuideCatalog.Chapter> chapterForTopSlot(int rawSlot) {
        for (int i = 0; i < TOP_CHAPTER_SLOTS.length; i++) {
            if (TOP_CHAPTER_SLOTS[i] == rawSlot) {
                List<GuideCatalog.Chapter> chapters = GuideCatalog.chapters();
                return i < chapters.size() ? Optional.of(chapters.get(i)) : Optional.empty();
            }
        }
        return Optional.empty();
    }

    /**
     * 詳細画面タイトル。プレフィックスは GOLD bold を維持し、章名部分はチェストGUIの明灰背景
     * （#C6C6C6）で読めるよう DARK_GRAY（#404040）にする（WHITE はコントラスト約1.65:1で不可読）。
     */
    static Component detailTitle(GuideCatalog.Chapter chapter) {
        return DETAIL_TITLE_PREFIX.append(
                Component.text(chapter.displayTitle(), NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.BOLD, false));
    }

    static boolean isDetailStepSlot(int rawSlot) {
        for (int slot : DETAIL_STEP_SLOTS) {
            if (slot == rawSlot) {
                return true;
            }
        }
        return false;
    }

    public void open(Player player) {
        if (player == null || service == null) {
            return;
        }
        Holder holder = new Holder(Holder.Kind.TOP, null);
        Inventory inv = Bukkit.createInventory(holder, 54, TOP_TITLE);
        holder.inventory = inv;
        fillTop(player, inv);
        player.openInventory(inv);
    }

    public void openChapter(Player player, String chapterId) {
        if (player == null || service == null) {
            return;
        }
        GuideCatalog.Chapter chapter =
                GuideCatalog.chapterById(chapterId).orElse(null);
        if (chapter == null) {
            open(player);
            return;
        }
        Holder holder = new Holder(Holder.Kind.DETAIL, chapter.id());
        Inventory inv = Bukkit.createInventory(holder, 27, detailTitle(chapter));
        holder.inventory = inv;
        fillDetail(player, chapter, inv);
        player.openInventory(inv);
    }

    private void fillTop(Player player, Inventory inv) {
        inv.clear();
        Set<String> done = service.doneSteps(player.getUniqueId());
        List<GuideCatalog.Chapter> chapters = GuideCatalog.chapters();
        for (int i = 0; i < chapters.size() && i < TOP_CHAPTER_SLOTS.length; i++) {
            GuideCatalog.Chapter chapter = chapters.get(i);
            inv.setItem(TOP_CHAPTER_SLOTS[i], chapterItem(chapter, done));
        }
        Optional<GuideCatalog.Step> next = GuideCatalog.nextStep(done);
        if (next.isPresent()) {
            GuideCatalog.Step step = next.get();
            inv.setItem(
                    TOP_NEXT_SLOT,
                    item(
                            step.icon(),
                            "次の一歩: " + step.title(),
                            NamedTextColor.AQUA,
                            List.of(
                                    line(step.hint(), NamedTextColor.WHITE),
                                    line("コマンド: " + step.command(), NamedTextColor.DARK_AQUA),
                                    line("クリックで章の詳細を表示", NamedTextColor.GRAY))));
        } else {
            inv.setItem(
                    TOP_NEXT_SLOT,
                    item(
                            Material.NETHER_STAR,
                            "全章完了！",
                            NamedTextColor.GOLD,
                            List.of(
                                    line("7章すべて達成しました。お疲れさまです！", NamedTextColor.WHITE),
                                    line("実績報酬は /achievements で確認できます", NamedTextColor.GRAY))));
        }
        inv.setItem(
                TOP_UI_SLOT,
                item(
                        Material.ENDER_CHEST,
                        "Companion専用画面で見る",
                        NamedTextColor.LIGHT_PURPLE,
                        List.of(
                                line("クリックすると /guide ui を実行します", NamedTextColor.GRAY),
                                line("Companion未接続時は /guide status を案内します", NamedTextColor.DARK_GRAY))));
        if (isPlazaAvailable(player)) {
            inv.setItem(
                    TOP_PLAZA_SLOT,
                    item(
                            Material.COMPASS,
                            PLAZA_TITLE_TEXT,
                            NamedTextColor.GREEN,
                            List.of(
                                    line(PLAZA_LORE_LINE_1, NamedTextColor.WHITE),
                                    line(PLAZA_LORE_LINE_2, NamedTextColor.GRAY),
                                    line(PLAZA_LORE_LINE_3, NamedTextColor.GRAY))));
        }
        inv.setItem(
                TOP_CLOSE_SLOT,
                item(
                        Material.BARRIER,
                        "閉じる",
                        NamedTextColor.RED,
                        List.of(line("この画面を閉じます", NamedTextColor.GRAY))));
    }

    private ItemStack chapterItem(GuideCatalog.Chapter chapter, Set<String> done) {
        int count = GuideCatalog.doneCountInChapter(done, chapter);
        boolean goalDone = count >= chapter.steps().size();
        String state = goalDone ? "完了 ✓" : count > 0 ? "進行中" : "未着手";
        NamedTextColor nameColor =
                goalDone ? NamedTextColor.GREEN : count > 0 ? NamedTextColor.YELLOW : NamedTextColor.GRAY;
        List<Component> lore = new ArrayList<>();
        lore.add(line(chapter.subtitle(), NamedTextColor.DARK_AQUA));
        lore.add(line("進捗 " + count + "/" + chapter.steps().size() + "（" + state + "）", NamedTextColor.WHITE));
        Optional<GuideCatalog.Step> nextInChapter =
                chapter.steps().stream().filter(s -> !done.contains(s.id())).findFirst();
        if (nextInChapter.isPresent()) {
            lore.add(Component.empty());
            lore.add(line("次の一歩: " + nextInChapter.get().title(), NamedTextColor.AQUA));
            lore.add(line(nextInChapter.get().hint(), NamedTextColor.GRAY));
        } else {
            lore.add(line("この章はすべて完了しています ✓", NamedTextColor.GREEN));
        }
        lore.add(Component.empty());
        lore.add(line("関連: " + String.join(" ", chapter.relatedCommands()), NamedTextColor.DARK_GRAY));
        lore.add(line("クリックで章の詳細を表示", NamedTextColor.GRAY));
        ItemStack stack = item(chapter.icon(), chapter.displayTitle(), nameColor, lore);
        if (goalDone) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                meta.setEnchantmentGlintOverride(true);
                stack.setItemMeta(meta);
            }
        }
        return stack;
    }

    private void fillDetail(Player player, GuideCatalog.Chapter chapter, Inventory inv) {
        inv.clear();
        Set<String> done = service.doneSteps(player.getUniqueId());
        for (int i = 0; i < chapter.steps().size() && i < DETAIL_STEP_SLOTS.length; i++) {
            GuideCatalog.Step step = chapter.steps().get(i);
            boolean isDone = done.contains(step.id());
            List<Component> lore = new ArrayList<>();
            lore.add(line(isDone ? "✓ 達成済み" : "○ 未達成", isDone ? NamedTextColor.GREEN : NamedTextColor.GRAY));
            lore.add(line(step.hint(), NamedTextColor.WHITE));
            lore.add(line("コマンド: " + step.command(), NamedTextColor.DARK_AQUA));
            inv.setItem(
                    DETAIL_STEP_SLOTS[i],
                    item(step.icon(), step.title(), isDone ? NamedTextColor.GREEN : NamedTextColor.WHITE, lore));
        }
        boolean goalDone = GuideCatalog.isGoalDone(done, chapter);
        List<Component> goalLore = new ArrayList<>();
        goalLore.add(line(goalDone ? "✓ 章完了" : "○ 章未完了（3ステップ達成で完了）",
                goalDone ? NamedTextColor.GREEN : NamedTextColor.GRAY));
        goalLore.add(line(chapter.relatedNote(), NamedTextColor.WHITE));
        goalLore.add(Component.empty());
        goalLore.add(line("関連コマンド: " + String.join(" ", chapter.relatedCommands()), NamedTextColor.DARK_GRAY));
        inv.setItem(
                DETAIL_GOAL_SLOT,
                item(chapter.icon(), chapter.goalTitle(), goalDone ? NamedTextColor.GOLD : NamedTextColor.GRAY, goalLore));
        inv.setItem(
                DETAIL_BACK_SLOT,
                item(
                        Material.ARROW,
                        "戻る",
                        NamedTextColor.YELLOW,
                        List.of(line("章一覧に戻ります", NamedTextColor.GRAY))));
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static ItemStack item(
            Material material, String title, NamedTextColor color, List<Component> lore) {
        ItemStack stack = new ItemStack(material == null ? Material.PAPER : material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text(title, color).decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** GUI 種別を保持するホルダー。判定は {@code instanceof Holder} のみで行う（タイトル一致判定はしない）。 */
    static final class Holder implements InventoryHolder {
        enum Kind {
            TOP,
            DETAIL
        }

        private final Kind kind;
        private final String chapterId; // DETAIL のときのみ
        private Inventory inventory;

        Holder(Kind kind, String chapterId) {
            this.kind = kind;
            this.chapterId = chapterId;
        }

        Kind kind() {
            return kind;
        }

        String chapterId() {
            return chapterId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /** 表示専用リスナー。クリック／ドラッグはキャンセルし、コマンド実行はしない（UIボタンと章遷移のみ）。 */
    public static final class Listener implements org.bukkit.event.Listener {
        private final GuideChestGui gui;

        public Listener(GuideChestGui gui) {
            this.gui = gui;
        }

        @EventHandler(priority = EventPriority.HIGH)
        public void onClick(org.bukkit.event.inventory.InventoryClickEvent event) {
            if (gui == null || event == null) {
                return;
            }
            Inventory top = event.getView().getTopInventory();
            if (!(top.getHolder() instanceof Holder holder)) {
                return;
            }
            // 対象GUI表示中は取り出し・移動をすべて止める（表示専用）。
            event.setCancelled(true);
            if (event.getClickedInventory() == null || event.getClickedInventory() != top) {
                return;
            }
            if (!(event.getWhoClicked() instanceof Player player)) {
                return;
            }
            int slot = event.getRawSlot();
            if (holder.kind() == Holder.Kind.TOP) {
                Optional<GuideCatalog.Chapter> chapter = chapterForTopSlot(slot);
                if (chapter.isPresent()) {
                    gui.openChapter(player, chapter.get().id());
                } else if (slot == TOP_NEXT_SLOT) {
                    gui.service.nextStep(player.getUniqueId()).ifPresent(
                            step -> gui.openChapter(player, step.chapterId()));
                } else if (slot == TOP_UI_SLOT) {
                    player.closeInventory();
                    player.performCommand("guide ui");
                } else if (slot == TOP_PLAZA_SLOT) {
                    if (!gui.isPlazaAvailable(player)) {
                        player.sendMessage(
                                Component.text(
                                                "現在、冒険者広場は利用できません。ガイドの進捗はそのままです。",
                                                NamedTextColor.GRAY)
                                        .decoration(TextDecoration.ITALIC, false));
                        gui.open(player);
                    } else {
                        player.playSound(
                                player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
                        player.closeInventory();
                        player.performCommand("hub");
                    }
                } else if (slot == TOP_CLOSE_SLOT) {
                    player.closeInventory();
                }
            } else if (holder.kind() == Holder.Kind.DETAIL) {
                if (slot == DETAIL_BACK_SLOT) {
                    gui.open(player);
                }
                // ステップ・ゴール項目は表示専用（クリックしても何も起きない）。
            }
        }

        /** ドラッグもクリック同様に止める（表示専用GUIからアイテムを持ち出させない）。 */
        @EventHandler(priority = EventPriority.HIGH)
        public void onDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
            if (gui == null || event == null || event.getView() == null) {
                return;
            }
            Inventory top = event.getView().getTopInventory();
            if (top != null && top.getHolder() instanceof Holder) {
                event.setCancelled(true);
            }
        }
    }
}
