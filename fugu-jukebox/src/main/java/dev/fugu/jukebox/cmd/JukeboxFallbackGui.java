package dev.fugu.jukebox.cmd;

import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.policy.EqPolicy;
import dev.fugu.jukebox.net.JukeboxPacketSender;
import dev.fugu.jukebox.service.PlaybackManager;
import dev.fugu.jukebox.service.PlaybackSession;
import dev.fugu.jukebox.store.LibraryStore;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Clean Chest Inventory fallback GUI for non-MOD players (tracks, albums, EQ presets, grab nearby, headbang).
 */
public final class JukeboxFallbackGui implements Listener {
    public enum Page {
        TRACKS,
        ALBUMS,
        EQ,
        NEARBY
    }

    private static final class GuiHolder implements InventoryHolder {
        final Page page;
        final UUID targetInstanceId;
        final Map<Integer, Runnable> actions = new HashMap<>();
        Inventory inventory;

        GuiHolder(Page page, UUID targetInstanceId) {
            this.page = page;
            this.targetInstanceId = targetInstanceId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final LibraryStore libraryStore;
    private final PlaybackManager playbackManager;
    private volatile JukeboxPacketSender packetSender;

    public JukeboxFallbackGui(LibraryStore libraryStore, PlaybackManager playbackManager) {
        this.libraryStore = Objects.requireNonNull(libraryStore, "libraryStore");
        this.playbackManager = Objects.requireNonNull(playbackManager, "playbackManager");
    }

    public void setPacketSender(JukeboxPacketSender sender) {
        this.packetSender = sender;
    }

    public void openMain(Player player, UUID targetInstanceId) {
        openPage(player, Page.TRACKS, targetInstanceId);
    }

    public void openPage(Player player, Page page, UUID targetInstanceId) {
        if (player == null) return;
        String title = switch (page) {
            case TRACKS -> "Jukebox — ライブラリ";
            case ALBUMS -> "Jukebox — アルバム";
            case EQ -> "Jukebox — 10バンド EQ";
            case NEARBY -> "Jukebox — 周囲の再生中";
        };
        GuiHolder holder = new GuiHolder(page, targetInstanceId);
        Inventory inv = Bukkit.createInventory(holder, 54, Component.text(title, NamedTextColor.DARK_GRAY));
        holder.inventory = inv;

        // Bottom navigation bar (slots 45..53)
        placeNavBar(player, holder, inv, targetInstanceId);

        switch (page) {
            case TRACKS -> populateTracks(player, holder, inv, targetInstanceId);
            case ALBUMS -> populateAlbums(player, holder, inv, targetInstanceId);
            case EQ -> populateEq(player, holder, inv, targetInstanceId);
            case NEARBY -> populateNearby(player, holder, inv, targetInstanceId);
        }
        player.openInventory(inv);
    }

    private void placeNavBar(Player player, GuiHolder holder, Inventory inv, UUID instanceId) {
        inv.setItem(45, button(Material.MUSIC_DISC_CAT, "曲一覧", List.of("取り込んだ曲を再生"), NamedTextColor.AQUA));
        holder.actions.put(45, () -> openPage(player, Page.TRACKS, instanceId));

        inv.setItem(46, button(Material.BOOKSHELF, "アルバム", List.of("アルバムを再生"), NamedTextColor.GOLD));
        holder.actions.put(46, () -> openPage(player, Page.ALBUMS, instanceId));

        inv.setItem(47, button(Material.COMPARATOR, "EQ プリセット", List.of("8種デフォルト＆カスタムEQ"), NamedTextColor.LIGHT_PURPLE));
        holder.actions.put(47, () -> openPage(player, Page.EQ, instanceId));

        inv.setItem(48, button(Material.SPYGLASS, "周囲の再生中", List.of("他人の曲を1クリック取得"), NamedTextColor.GREEN));
        holder.actions.put(48, () -> openPage(player, Page.NEARBY, instanceId));

        PlayerJukeboxSettings settings = libraryStore.getSettings(player.getUniqueId());
        boolean hb = settings.mobHeadbangEnabled();
        inv.setItem(50, button(
                hb ? Material.NOTE_BLOCK : Material.GRAY_DYE,
                "モブヘドバン: " + (hb ? "ON" : "OFF"),
                List.of("クリックで切替"),
                hb ? NamedTextColor.GREEN : NamedTextColor.GRAY
        ));
        holder.actions.put(50, () -> {
            PlayerJukeboxSettings cur = libraryStore.getSettings(player.getUniqueId());
            PlayerJukeboxSettings next = new PlayerJukeboxSettings(
                    cur.ownVolume(), cur.othersVolume(), cur.volumeRevision(), cur.eq(), !cur.mobHeadbangEnabled()
            );
            libraryStore.updateSettings(player.getUniqueId(), next);
            if (packetSender != null) packetSender.sendSettingsSync(player, 0L);
            openPage(player, holder.page, instanceId);
        });

        inv.setItem(52, button(Material.LIME_DYE, "再生 / 一時停止", List.of("現在の曲をトグル"), NamedTextColor.GREEN));
        holder.actions.put(52, () -> {
            String err = playbackManager.control(player, instanceId, "PLAY_PAUSE", 0L);
            if (!err.isEmpty()) player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.GOLD));
        });

        inv.setItem(53, button(Material.BARRIER, "停止", List.of("再生を停止"), NamedTextColor.RED));
        holder.actions.put(53, () -> {
            String err = playbackManager.control(player, instanceId, "STOP", 0L);
            if (!err.isEmpty()) player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.GOLD));
        });
    }

    private void populateTracks(Player player, GuiHolder holder, Inventory inv, UUID instanceId) {
        List<TrackMeta> tracks = libraryStore.listTracks(player.getUniqueId());
        for (int i = 0; i < Math.min(45, tracks.size()); i++) {
            TrackMeta t = tracks.get(i);
            List<String> lore = new ArrayList<>();
            if (!t.artist().isEmpty()) lore.add("アーティスト: " + t.artist());
            lore.add("長さ: " + formatDuration(t.durationMs()));
            lore.add("クリックで再生");
            inv.setItem(i, button(Material.MUSIC_DISC_OTHERSIDE, t.title(), lore, NamedTextColor.WHITE));
            String trackId = t.trackId();
            holder.actions.put(i, () -> {
                String err = playbackManager.playTrack(player, instanceId, trackId);
                if (!err.isEmpty()) {
                    player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.RED));
                } else {
                    player.sendMessage(Component.text("[Jukebox] 再生開始: " + t.title(), NamedTextColor.GREEN));
                }
                player.closeInventory();
            });
        }
    }

    private void populateAlbums(Player player, GuiHolder holder, Inventory inv, UUID instanceId) {
        List<Album> albums = libraryStore.listAlbums(player.getUniqueId());
        for (int i = 0; i < Math.min(45, albums.size()); i++) {
            Album a = albums.get(i);
            inv.setItem(i, button(
                    Material.CHEST,
                    a.name(),
                    List.of("曲数: " + a.trackIds().size(), "クリックでアルバム再生"),
                    NamedTextColor.GOLD
            ));
            String albumId = a.albumId();
            holder.actions.put(i, () -> {
                String err = playbackManager.playAlbum(player, instanceId, albumId, 0);
                if (!err.isEmpty()) {
                    player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.RED));
                } else {
                    player.sendMessage(Component.text("[Jukebox] アルバム再生: " + a.name(), NamedTextColor.GREEN));
                }
                player.closeInventory();
            });
        }
    }

    private void populateEq(Player player, GuiHolder holder, Inventory inv, UUID instanceId) {
        PlayerJukeboxSettings settings = libraryStore.getSettings(player.getUniqueId());
        PlayerEqState eq = settings.eq();
        List<EqProfile> all = new ArrayList<>(DefaultEqProfiles.ALL);
        all.addAll(eq.customProfiles().values());
        for (int i = 0; i < Math.min(40, all.size()); i++) {
            EqProfile p = all.get(i);
            boolean active = p.id().equals(eq.activeProfileId());
            inv.setItem(i, button(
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
                        cur.ownVolume(), cur.othersVolume(), cur.volumeRevision(), nextEq, cur.mobHeadbangEnabled()
                ));
                if (packetSender != null) packetSender.sendSettingsSync(player, 0L);
                playbackManager.onOwnerEqChanged(player.getUniqueId(), nextEq);
                openPage(player, Page.EQ, instanceId);
            });
        }
        boolean bypass = eq.bypassEmitterEq();
        inv.setItem(44, button(
                bypass ? Material.REDSTONE_TORCH : Material.LEVER,
                "再生者EQバイパス: " + (bypass ? "ON" : "OFF"),
                List.of("他人のEQを無視して自分の設定のみ適用"),
                bypass ? NamedTextColor.GOLD : NamedTextColor.GRAY
        ));
        holder.actions.put(44, () -> {
            PlayerJukeboxSettings cur = libraryStore.getSettings(player.getUniqueId());
            PlayerEqState nextEq = EqPolicy.setBypassEmitterEq(cur.eq(), !cur.eq().bypassEmitterEq());
            libraryStore.updateSettings(player.getUniqueId(), new PlayerJukeboxSettings(
                    cur.ownVolume(), cur.othersVolume(), cur.volumeRevision(), nextEq, cur.mobHeadbangEnabled()
            ));
            if (packetSender != null) packetSender.sendSettingsSync(player, 0L);
            openPage(player, Page.EQ, instanceId);
        });
    }

    private void populateNearby(Player player, GuiHolder holder, Inventory inv, UUID instanceId) {
        int slot = 0;
        for (PlaybackSession s : playbackManager.activeSessions()) {
            if (slot >= 45) break;
            if (s.track() == null || s.mode() == PlaybackSession.Mode.VANILLA_DISC) continue;
            if (!player.getWorld().getUID().equals(s.worldUuid())) continue;
            inv.setItem(slot, button(
                    Material.MUSIC_DISC_PIGSTEP,
                    s.track().title(),
                    List.of("再生者: " + s.ownerName(), "クリックでライブラリへ取得（0秒）"),
                    NamedTextColor.GREEN
            ));
            String sid = s.sessionId();
            UUID owner = s.ownerUuid();
            holder.actions.put(slot, () -> {
                String err = playbackManager.grabFromSession(player, sid, owner, false);
                if (!err.isEmpty()) {
                    player.sendMessage(Component.text("[Jukebox] " + err, NamedTextColor.RED));
                } else {
                    player.sendMessage(Component.text("[Jukebox] 曲を取得しました！", NamedTextColor.GREEN));
                }
                player.closeInventory();
            });
            slot++;
        }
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
