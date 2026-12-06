package dev.fugu.jukebox.cmd;

import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.core.policy.VolumeSyncModel;
import dev.fugu.jukebox.net.JukeboxPacketSender;
import dev.fugu.jukebox.service.BackpackService;
import dev.fugu.jukebox.service.PlaybackManager;
import dev.fugu.jukebox.service.PlaybackSession;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.LibraryStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Clean Chest Inventory fallback GUI for non-MOD players (tracks, albums, EQ presets, grab nearby,
 * volume ±10%, prev/next track, backpack toggle, and paging).
 */
public final class JukeboxFallbackGui implements Listener {
    public enum Page {
        TRACKS,
        ALBUMS,
        EQ,
        NEARBY
    }

    static final int PAGE_SIZE = 36;

    interface UiToolkit {
        Inventory createInventory(InventoryHolder holder, int size, Component title);

        ItemStack createButton(Material mat, String title, List<String> loreLines, NamedTextColor color);
    }

    private static final UiToolkit BUKKIT_TOOLKIT = new UiToolkit() {
        @Override
        public Inventory createInventory(InventoryHolder holder, int size, Component title) {
            return Bukkit.createInventory(holder, size, title);
        }

        @Override
        public ItemStack createButton(Material mat, String title, List<String> loreLines, NamedTextColor color) {
            return button(mat, title, loreLines, color);
        }
    };

    static final class GuiHolder implements InventoryHolder {
        final Page page;
        final int pageIndex;
        final UUID targetInstanceId;
        final boolean owner;
        final String title;
        final UiToolkit toolkit;
        final Map<Integer, Runnable> actions = new HashMap<>();
        Inventory inventory;

        GuiHolder(Page page, int pageIndex, UUID targetInstanceId, boolean owner, String title, UiToolkit toolkit) {
            this.page = page;
            this.pageIndex = Math.max(0, pageIndex);
            this.targetInstanceId = targetInstanceId;
            this.owner = owner;
            this.title = title;
            this.toolkit = toolkit;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public static final String READ_ONLY_MESSAGE =
            "このジュークボックスは聴取専用です。自分のジュークボックスで再生するには /jb を使ってください。";

    private final LibraryStore libraryStore;
    private final PlaybackManager playbackManager;
    private final JukeboxRegistry registry;
    private final BackpackService backpackService;
    private volatile JukeboxPacketSender packetSender;

    public JukeboxFallbackGui(LibraryStore libraryStore, PlaybackManager playbackManager) {
        this(libraryStore, playbackManager, null, null);
    }

    public JukeboxFallbackGui(LibraryStore libraryStore, PlaybackManager playbackManager, JukeboxRegistry registry) {
        this(libraryStore, playbackManager, registry, null);
    }

    public JukeboxFallbackGui(
            LibraryStore libraryStore,
            PlaybackManager playbackManager,
            JukeboxRegistry registry,
            BackpackService backpackService) {
        this.libraryStore = Objects.requireNonNull(libraryStore, "libraryStore");
        this.playbackManager = Objects.requireNonNull(playbackManager, "playbackManager");
        this.registry = registry;
        this.backpackService = backpackService;
    }

    public void setPacketSender(JukeboxPacketSender sender) {
        this.packetSender = sender;
    }

    public void openMain(Player player, UUID targetInstanceId) {
        openPage(player, Page.TRACKS, targetInstanceId, 0);
    }

    public boolean isOwner(Player player, UUID targetInstanceId) {
        if (player == null) {
            return false;
        }
        if (targetInstanceId == null) {
            return true;
        }
        boolean isAdmin = player.hasPermission("fugujukebox.admin");
        if (registry != null) {
            var instOpt = registry.findById(targetInstanceId);
            if (instOpt.isPresent()) {
                return registry.canModify(instOpt.get(), player.getUniqueId(), isAdmin);
            }
        }
        return playbackManager.isInstanceOwnerOrAdmin(player, targetInstanceId);
    }

    public void openPage(Player player, Page page, UUID targetInstanceId) {
        openPage(player, page, targetInstanceId, 0);
    }

    public void openPage(Player player, Page page, UUID targetInstanceId, int pageIndex) {
        openPage(player, page, targetInstanceId, pageIndex, BUKKIT_TOOLKIT);
    }

    void openPage(Player player, Page page, UUID targetInstanceId, int pageIndex, UiToolkit toolkit) {
        GuiHolder holder = buildPage(player, page, targetInstanceId, pageIndex, toolkit);
        if (holder != null && Bukkit.getServer() != null) {
            player.openInventory(holder.inventory);
        }
    }

    GuiHolder buildPage(Player player, Page page, UUID targetInstanceId, UiToolkit toolkit) {
        return buildPage(player, page, targetInstanceId, 0, toolkit);
    }

    GuiHolder buildPage(
            Player player, Page page, UUID targetInstanceId, int pageIndex, UiToolkit toolkit) {
        if (player == null) return null;
        boolean owner = isOwner(player, targetInstanceId);
        int safePage = Math.max(0, pageIndex);
        String baseTitle = switch (page) {
            case TRACKS -> "Jukebox — ライブラリ";
            case ALBUMS -> "Jukebox — アルバム";
            case EQ -> "Jukebox — 10バンド EQ";
            case NEARBY -> "Jukebox — 周囲の再生中";
        };
        String pagedSuffix =
                (page == Page.TRACKS || page == Page.ALBUMS) && safePage > 0
                        ? " (p." + (safePage + 1) + ")"
                        : "";
        String title = (owner ? baseTitle : baseTitle + " (聴取専用)") + pagedSuffix;
        GuiHolder holder = new GuiHolder(page, safePage, targetInstanceId, owner, title, toolkit);
        Inventory inv = toolkit.createInventory(holder, 54, Component.text(title, NamedTextColor.DARK_GRAY));
        holder.inventory = inv;

        // Bottom navigation bar (slots 45..53)
        placeNavBar(player, holder, inv, targetInstanceId, owner, toolkit);

        switch (page) {
            case TRACKS -> populateTracks(player, holder, inv, targetInstanceId, owner, safePage, toolkit);
            case ALBUMS -> populateAlbums(player, holder, inv, targetInstanceId, owner, safePage, toolkit);
            case EQ -> populateEq(player, holder, inv, targetInstanceId, toolkit);
            case NEARBY -> populateNearby(player, holder, inv, targetInstanceId, owner, safePage, toolkit);
        }
        return holder;
    }

    private void placeNavBar(
            Player player, GuiHolder holder, Inventory inv, UUID instanceId, boolean owner, UiToolkit toolkit) {
        inv.setItem(45, toolkit.createButton(Material.MUSIC_DISC_CAT, "曲一覧", List.of(owner ? "取り込んだ曲を再生" : "聴取専用（再生不可）"), NamedTextColor.AQUA));
        holder.actions.put(45, () -> openPage(player, Page.TRACKS, instanceId, 0));

        inv.setItem(46, toolkit.createButton(Material.BOOKSHELF, "アルバム", List.of(owner ? "アルバムを再生" : "聴取専用（再生不可）"), NamedTextColor.GOLD));
        holder.actions.put(46, () -> openPage(player, Page.ALBUMS, instanceId, 0));

        inv.setItem(47, toolkit.createButton(Material.COMPARATOR, "EQ プリセット", List.of("8種デフォルト＆カスタムEQ"), NamedTextColor.LIGHT_PURPLE));
        holder.actions.put(47, () -> openPage(player, Page.EQ, instanceId, 0));

        inv.setItem(48, toolkit.createButton(Material.SPYGLASS, "周囲の再生中", List.of("他人の曲を1クリック取得"), NamedTextColor.GREEN));
        holder.actions.put(48, () -> openPage(player, Page.NEARBY, instanceId, 0));

        if (!owner) {
            inv.setItem(49, toolkit.createButton(
                    Material.OAK_SIGN,
                    "聴取専用",
                    List.of("他人のジュークボックスです", "自分のJBで再生するには /jb を使用"),
                    NamedTextColor.YELLOW
            ));
            holder.actions.put(49, () -> player.sendMessage(Component.text("[Jukebox] " + READ_ONLY_MESSAGE, NamedTextColor.RED)));
        }

        PlayerJukeboxSettings settings = libraryStore.getSettings(player.getUniqueId());
        boolean hb = settings.mobHeadbangEnabled();
        inv.setItem(50, toolkit.createButton(
                hb ? Material.NOTE_BLOCK : Material.GRAY_DYE,
                "モブヘドバン: " + (hb ? "ON" : "OFF"),
                List.of("クリックで切替"),
                hb ? NamedTextColor.GREEN : NamedTextColor.GRAY
        ));
        holder.actions.put(50, () -> {
            PlayerJukeboxSettings cur = libraryStore.getSettings(player.getUniqueId());
            PlayerJukeboxSettings next = new PlayerJukeboxSettings(
                    cur.ownVolume(), cur.othersVolume(), cur.volumeRevision(), cur.eq(),
                    !cur.mobHeadbangEnabled(), cur.allowSyncListen()
            );
            libraryStore.updateSettings(player.getUniqueId(), next);
            if (packetSender != null) packetSender.sendSettingsSync(player, 0L);
            openPage(player, holder.page, instanceId, holder.pageIndex);
        });

        inv.setItem(52, toolkit.createButton(
                Material.LIME_DYE,
                "再生 / 一時停止",
                List.of(owner ? "現在の曲をトグル" : "聴取専用のため操作不可"),
                owner ? NamedTextColor.GREEN : NamedTextColor.GRAY
        ));
        holder.actions.put(52, () -> {
            if (!owner) {
                player.sendMessage(Component.text("[Jukebox] " + READ_ONLY_MESSAGE, NamedTextColor.RED));
                return;
            }
            String err = playbackManager.control(player, instanceId, "PLAY_PAUSE", 0L);
            if (!err.isEmpty()) player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.GOLD));
        });

        inv.setItem(53, toolkit.createButton(
                Material.BARRIER,
                "停止",
                List.of(owner ? "再生を停止" : "聴取専用のため操作不可"),
                owner ? NamedTextColor.RED : NamedTextColor.GRAY
        ));
        holder.actions.put(53, () -> {
            if (!owner) {
                player.sendMessage(Component.text("[Jukebox] " + READ_ONLY_MESSAGE, NamedTextColor.RED));
                return;
            }
            String err = playbackManager.control(player, instanceId, "STOP", 0L);
            if (!err.isEmpty()) player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.GOLD));
        });
    }

    private void placeControlRow(
            Player player,
            GuiHolder holder,
            Inventory inv,
            UUID instanceId,
            boolean owner,
            int pageIndex,
            int totalItems,
            UiToolkit toolkit) {
        int totalPages = Math.max(1, (totalItems + PAGE_SIZE - 1) / PAGE_SIZE);
        if (pageIndex > 0) {
            inv.setItem(36, toolkit.createButton(
                    Material.ARROW,
                    "前のページ",
                    List.of("ページ " + pageIndex + " / " + totalPages),
                    NamedTextColor.AQUA));
            holder.actions.put(36, () -> openPage(player, holder.page, instanceId, pageIndex - 1));
        }

        inv.setItem(37, toolkit.createButton(
                Material.SPECTRAL_ARROW,
                "前の曲",
                List.of(owner ? "前のトラックへ移動" : "聴取専用のため操作不可"),
                owner ? NamedTextColor.AQUA : NamedTextColor.GRAY));
        holder.actions.put(37, () -> controlPrevNext(player, instanceId, owner, "PREV"));

        inv.setItem(38, toolkit.createButton(
                Material.TIPPED_ARROW,
                "次の曲",
                List.of(owner ? "次のトラックへ移動" : "聴取専用のため操作不可"),
                owner ? NamedTextColor.AQUA : NamedTextColor.GRAY));
        holder.actions.put(38, () -> controlPrevNext(player, instanceId, owner, "NEXT"));

        PlayerJukeboxSettings cur = libraryStore.getSettings(player.getUniqueId());
        int ownPct = (int) Math.round(cur.ownVolume() * 100.0);
        int othersPct = (int) Math.round(cur.othersVolume() * 100.0);

        inv.setItem(39, toolkit.createButton(
                Material.RED_STAINED_GLASS_PANE,
                "自分音量 -10% (現在 " + ownPct + "%)",
                List.of("自分のJukebox音量を下げます"),
                NamedTextColor.RED));
        holder.actions.put(39, () -> adjustVolume(player, holder, instanceId, true, -0.10));

        inv.setItem(40, toolkit.createButton(
                Material.LIME_STAINED_GLASS_PANE,
                "自分音量 +10% (現在 " + ownPct + "%)",
                List.of("自分のJukebox音量を上げます"),
                NamedTextColor.GREEN));
        holder.actions.put(40, () -> adjustVolume(player, holder, instanceId, true, 0.10));

        inv.setItem(41, toolkit.createButton(
                Material.ORANGE_STAINED_GLASS_PANE,
                "他人音量 -10% (現在 " + othersPct + "%)",
                List.of("他人のJukebox音量を下げます"),
                NamedTextColor.GOLD));
        holder.actions.put(41, () -> adjustVolume(player, holder, instanceId, false, -0.10));

        inv.setItem(42, toolkit.createButton(
                Material.LIGHT_BLUE_STAINED_GLASS_PANE,
                "他人音量 +10% (現在 " + othersPct + "%)",
                List.of("他人のJukebox音量を上げます"),
                NamedTextColor.AQUA));
        holder.actions.put(42, () -> adjustVolume(player, holder, instanceId, false, 0.10));

        inv.setItem(43, toolkit.createButton(
                Material.CHEST_MINECART,
                "背負いモード切替",
                List.of("Jukeboxの背負い表示を切り替えます"),
                NamedTextColor.GOLD));
        holder.actions.put(43, () -> {
            if (backpackService != null) {
                backpackService.toggleBackpackCommand(player);
            } else {
                player.sendMessage(Component.text("[Jukebox] 背負いサービスが利用できません", NamedTextColor.GOLD));
            }
        });

        if ((pageIndex + 1) * PAGE_SIZE < totalItems) {
            inv.setItem(44, toolkit.createButton(
                    Material.ARROW,
                    "次のページ",
                    List.of("ページ " + (pageIndex + 2) + " / " + totalPages),
                    NamedTextColor.AQUA));
            holder.actions.put(44, () -> openPage(player, holder.page, instanceId, pageIndex + 1));
        }
    }

    private void controlPrevNext(Player player, UUID instanceId, boolean owner, String action) {
        if (!owner) {
            player.sendMessage(Component.text("[Jukebox] " + READ_ONLY_MESSAGE, NamedTextColor.RED));
            return;
        }
        String err = playbackManager.control(player, instanceId, action, 0L);
        if (!err.isEmpty()) {
            player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.GOLD));
        }
    }

    private void adjustVolume(
            Player player, GuiHolder holder, UUID instanceId, boolean ownTarget, double delta) {
        PlayerJukeboxSettings cur = libraryStore.getSettings(player.getUniqueId());
        double own = ownTarget ? VolumeSyncModel.clamp01(cur.ownVolume() + delta) : cur.ownVolume();
        double others = !ownTarget ? VolumeSyncModel.clamp01(cur.othersVolume() + delta) : cur.othersVolume();
        PlayerJukeboxSettings updated =
                new PlayerJukeboxSettings(
                        own, others, cur.volumeRevision() + 1L, cur.eq(), cur.mobHeadbangEnabled(), cur.allowSyncListen());
        libraryStore.updateSettings(player.getUniqueId(), updated);
        if (packetSender != null) {
            packetSender.sendSettingsSync(player, 0L);
        }
        openPage(player, holder.page, instanceId, holder.pageIndex, holder.toolkit);
    }

    private void populateTracks(
            Player player, GuiHolder holder, Inventory inv, UUID instanceId, boolean owner, int pageIndex, UiToolkit toolkit) {
        List<TrackMeta> tracks = libraryStore.listTracks(player.getUniqueId());
        int start = pageIndex * PAGE_SIZE;
        int end = Math.min(tracks.size(), start + PAGE_SIZE);
        for (int i = start; i < end; i++) {
            int slot = i - start;
            TrackMeta t = tracks.get(i);
            List<String> lore = new ArrayList<>();
            if (!t.artist().isEmpty()) lore.add("アーティスト: " + t.artist());
            lore.add("長さ: " + formatDuration(t.durationMs()));
            lore.add(owner ? "クリックで再生" : "聴取専用（クリックしても再生されません）");
            inv.setItem(slot, toolkit.createButton(Material.MUSIC_DISC_OTHERSIDE, t.title(), lore, owner ? NamedTextColor.WHITE : NamedTextColor.GRAY));
            String trackId = t.trackId();
            holder.actions.put(slot, () -> {
                if (!owner) {
                    player.sendMessage(Component.text("[Jukebox] " + READ_ONLY_MESSAGE, NamedTextColor.RED));
                    player.closeInventory();
                    return;
                }
                String err = playbackManager.playTrack(player, instanceId, trackId);
                if (!err.isEmpty()) {
                    player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.RED));
                } else {
                    player.sendMessage(Component.text("[Jukebox] 再生開始: " + t.title(), NamedTextColor.GREEN));
                }
                player.closeInventory();
            });
        }
        placeControlRow(player, holder, inv, instanceId, owner, pageIndex, tracks.size(), toolkit);
    }

    private void populateAlbums(
            Player player, GuiHolder holder, Inventory inv, UUID instanceId, boolean owner, int pageIndex, UiToolkit toolkit) {
        List<Album> albums = libraryStore.listAlbums(player.getUniqueId());
        int start = pageIndex * PAGE_SIZE;
        int end = Math.min(albums.size(), start + PAGE_SIZE);
        for (int i = start; i < end; i++) {
            int slot = i - start;
            Album a = albums.get(i);
            inv.setItem(slot, toolkit.createButton(
                    Material.CHEST,
                    a.name(),
                    List.of("曲数: " + a.trackIds().size(), owner ? "クリックでアルバム再生" : "聴取専用（クリックしても再生されません）"),
                    owner ? NamedTextColor.GOLD : NamedTextColor.GRAY
            ));
            String albumId = a.albumId();
            holder.actions.put(slot, () -> {
                if (!owner) {
                    player.sendMessage(Component.text("[Jukebox] " + READ_ONLY_MESSAGE, NamedTextColor.RED));
                    player.closeInventory();
                    return;
                }
                String err = playbackManager.playAlbum(player, instanceId, albumId, 0);
                if (!err.isEmpty()) {
                    player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.RED));
                } else {
                    player.sendMessage(Component.text("[Jukebox] アルバム再生: " + a.name(), NamedTextColor.GREEN));
                }
                player.closeInventory();
            });
        }
        placeControlRow(player, holder, inv, instanceId, owner, pageIndex, albums.size(), toolkit);
    }

    private void populateEq(Player player, GuiHolder holder, Inventory inv, UUID instanceId, UiToolkit toolkit) {
        PlayerJukeboxSettings settings = libraryStore.getSettings(player.getUniqueId());
        PlayerEqState eq = settings.eq();
        List<EqProfile> all = new ArrayList<>(DefaultEqProfiles.ALL);
        all.addAll(eq.customProfiles().values());
        for (int i = 0; i < Math.min(40, all.size()); i++) {
            EqProfile p = all.get(i);
            boolean active = p.id().equals(eq.activeProfileId());
            inv.setItem(i, toolkit.createButton(
                    active ? Material.ENCHANTED_BOOK : Material.BOOK,
                    (active ? "▶ " : "") + p.name(),
                    List.of(p.builtIn() ? "デフォルト" : "カスタム", "クリックで適用"),
                    active ? NamedTextColor.AQUA : NamedTextColor.WHITE
            ));
            String pid = p.id();
            holder.actions.put(i, () -> {
                PlayerJukeboxSettings cur = libraryStore.getSettings(player.getUniqueId());
                PlayerEqState nextEq = EqPolicy.selectOwnProfile(cur.eq(), pid);
                libraryStore.updateSettings(player.getUniqueId(), new PlayerJukeboxSettings(
                        cur.ownVolume(), cur.othersVolume(), cur.volumeRevision(), nextEq, cur.mobHeadbangEnabled(), cur.allowSyncListen()
                ));
                if (packetSender != null) packetSender.sendSettingsSync(player, 0L);
                playbackManager.onOwnerEqChanged(player.getUniqueId(), nextEq);
                openPage(player, Page.EQ, instanceId, 0);
            });
        }
        boolean bypass = eq.bypassEmitterEq();
        inv.setItem(44, toolkit.createButton(
                bypass ? Material.REDSTONE_TORCH : Material.LEVER,
                "再生者EQバイパス: " + (bypass ? "ON" : "OFF"),
                List.of("他人のEQを無視して自分の設定のみ適用"),
                bypass ? NamedTextColor.GOLD : NamedTextColor.GRAY
        ));
        holder.actions.put(44, () -> {
            PlayerJukeboxSettings cur = libraryStore.getSettings(player.getUniqueId());
            PlayerEqState nextEq = EqPolicy.setBypassEmitterEq(cur.eq(), !cur.eq().bypassEmitterEq());
            libraryStore.updateSettings(player.getUniqueId(), new PlayerJukeboxSettings(
                    cur.ownVolume(), cur.othersVolume(), cur.volumeRevision(), nextEq, cur.mobHeadbangEnabled(), cur.allowSyncListen()
            ));
            if (packetSender != null) packetSender.sendSettingsSync(player, 0L);
            openPage(player, Page.EQ, instanceId, 0);
        });
    }

    private void populateNearby(
            Player player, GuiHolder holder, Inventory inv, UUID instanceId, boolean owner, int pageIndex, UiToolkit toolkit) {
        List<PlaybackSession> nearby = new ArrayList<>();
        for (PlaybackSession s : playbackManager.activeSessions()) {
            if (s.track() == null || s.mode() == PlaybackSession.Mode.VANILLA_DISC) continue;
            if (!player.getWorld().getUID().equals(s.worldUuid())) continue;
            nearby.add(s);
        }
        int start = pageIndex * PAGE_SIZE;
        int end = Math.min(nearby.size(), start + PAGE_SIZE);
        for (int i = start; i < end; i++) {
            int slot = i - start;
            PlaybackSession s = nearby.get(i);
            inv.setItem(slot, toolkit.createButton(
                    Material.MUSIC_DISC_PIGSTEP,
                    s.track().title(),
                    List.of("再生者: " + s.ownerName(), "クリックでライブラリへ取得（0秒）"),
                    NamedTextColor.GREEN
            ));
            String sid = s.sessionId();
            UUID sessionOwner = s.ownerUuid();
            holder.actions.put(slot, () -> {
                String err = playbackManager.grabFromSession(player, sid, sessionOwner, false);
                if (!err.isEmpty()) {
                    player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.RED));
                } else {
                    player.sendMessage(Component.text("[Jukebox] 曲を取得しました！", NamedTextColor.GREEN));
                }
                player.closeInventory();
            });
        }
        placeControlRow(player, holder, inv, instanceId, owner, pageIndex, nearby.size(), toolkit);
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof GuiHolder holder)) {
            return;
        }
        event.setCancelled(true);
        Runnable action = holder.actions.get(event.getRawSlot());
        if (action != null) { action.run(); }
    }

    private static ItemStack button(Material mat, String title, List<String> loreLines, NamedTextColor color) {
        ItemStack item = new ItemStack(mat, 1);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(title, color).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        for (String line : loreLines) {
            lore.add(Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private static String formatDuration(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        return String.format("%d:%02d", sec / 60L, sec % 60L);
    }
}
