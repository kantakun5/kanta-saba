package dev.fugu.rpg.hunt;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Bidirectional plugin-message bridge for the MC UI v2 stone-panel {@code /hunt} lobby.
 *
 * <p>S2C channel {@code fugu:hunt_lobby_s2c} uses binary contract {@code FHL1} v1 (big-endian).
 * C2S channel {@code fugu:hunt_lobby_c2s} uses binary contract {@code FHA1} v1 (big-endian).
 */
public final class HuntLobbyCompanionBridge implements PluginMessageListener {
    public static final String CHANNEL_S2C = "fugu:hunt_lobby_s2c";
    public static final String CHANNEL_C2S = "fugu:hunt_lobby_c2s";

    public static final byte[] MAGIC_S2C = {'F', 'H', 'L', '1'};
    public static final byte[] MAGIC_C2S = {'F', 'H', 'A', '1'};
    public static final byte VERSION = 1;

    public static final String ACTION_SELECT_PREFIX = "select:";
    public static final String ACTION_JOIN = "join";
    public static final String ACTION_START = "start";
    public static final String ACTION_VOTE = "vote";
    public static final String ACTION_LEAVE = "leave";
    public static final String ACTION_STOP = "stop";
    public static final String ACTION_MENU = "menu";
    public static final String ACTION_CLOSE = "close";

    public record BossData(
            String id,
            String displayName,
            String difficulty,
            int difficultyColorRgb,
            String recommendedPlayers,
            long soloHp,
            long partyHp,
            boolean virtualHp,
            float hpMultiplier,
            String iconItemId,
            List<String> moveLoreLines) {
        public BossData {
            id = nonNull(id);
            displayName = nonNull(displayName);
            difficulty = nonNull(difficulty);
            recommendedPlayers = nonNull(recommendedPlayers);
            hpMultiplier = Float.isFinite(hpMultiplier) ? hpMultiplier : 1.0f;
            iconItemId = nonNull(iconItemId);
            moveLoreLines = moveLoreLines == null ? List.of() : List.copyOf(moveLoreLines);
        }
    }

    public record SnapshotPayload(
            boolean open,
            boolean active,
            boolean isAdmin,
            boolean inArena,
            String selectedBossId,
            List<String> statusLines,
            List<BossData> bosses) {
        public SnapshotPayload {
            selectedBossId = nonNull(selectedBossId);
            statusLines = statusLines == null ? List.of() : List.copyOf(statusLines);
            bosses = bosses == null ? List.of() : List.copyOf(bosses);
        }
    }

    private final JavaPlugin plugin;
    private final HuntService hunt;

    public HuntLobbyCompanionBridge(JavaPlugin plugin, HuntService hunt) {
        this.plugin = plugin;
        this.hunt = hunt;
    }

    public boolean canOpenFor(Player player) {
        return player != null
                && player.isOnline()
                && player.getListeningPluginChannels().contains(CHANNEL_S2C);
    }

    public void sendOpen(Player player) {
        if (plugin == null || hunt == null || player == null || !player.isOnline()) {
            return;
        }
        SnapshotPayload payload = buildSnapshot(player, true);
        player.sendPluginMessage(plugin, CHANNEL_S2C, encodeSnapshot(payload));
    }

    public void sendClose(Player player) {
        if (plugin == null || player == null || !player.isOnline()) {
            return;
        }
        player.sendPluginMessage(plugin, CHANNEL_S2C, encodeClose());
    }

    public SnapshotPayload buildSnapshot(Player player, boolean open) {
        HuntKitKind selected = hunt.selectedKit(player.getUniqueId());
        int partyPreview = Math.max(1, hunt.minPlayers());
        long previewHp =
                Math.round(HuntRules.scaledBossHealth(plugin.getConfig(), partyPreview, selected));

        List<String> statusLines = new ArrayList<>(hunt.menuLore());
        statusLines.add("選択中のボス: " + selected.displayName());
        statusLines.add(
                "目安HP(" + partyPreview + "人): " + String.format(Locale.US, "%,d", previewHp) + "（人数補正 +45%/人）");

        return new SnapshotPayload(
                open,
                hunt.active(),
                player.hasPermission("fugu.hunt.admin"),
                hunt.inArena(player.getLocation()),
                selected.id(),
                statusLines,
                buildBossEntries(plugin.getConfig()));
    }

    public static List<BossData> buildBossEntries(FileConfiguration config) {
        HuntKitKind[] kinds = HuntKitKind.values();
        List<BossData> list = new ArrayList<>(kinds.length);
        for (HuntKitKind kind : kinds) {
            long soloHp = Math.round(HuntRules.scaledBossHealth(config, 1, kind));
            long partyHp = Math.round(HuntRules.scaledBossHealth(config, 4, kind));
            String iconItemId = "minecraft:" + kind.icon().name().toLowerCase(Locale.ROOT);
            // B-275 §2.6: FHL1 v1 形式は不変。弱点行を moveLoreLines の先頭へ追加する。
            List<String> loreWithWeakness = new ArrayList<>(kind.moveLoreLines().size() + 1);
            loreWithWeakness.add(kind.weaknessLoreLine());
            loreWithWeakness.addAll(kind.moveLoreLines());
            list.add(
                    new BossData(
                            kind.id(),
                            kind.displayName(),
                            kind.difficulty(),
                            kind.difficultyColor().value(),
                            kind.recommendedPlayers(),
                            soloHp,
                            partyHp,
                            kind.usesVirtualHealthPool(),
                            (float) kind.hpMultiplier(),
                            iconItemId,
                            loreWithWeakness));
        }
        return List.copyOf(list);
    }

    /** Encodes a {@code FHL1} v1 snapshot payload in big-endian order. */
    public static byte[] encodeSnapshot(SnapshotPayload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("payload must not be null");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.write(MAGIC_S2C);
            out.writeByte(VERSION);
            out.writeBoolean(payload.open());
            out.writeBoolean(payload.active());
            out.writeBoolean(payload.isAdmin());
            out.writeBoolean(payload.inArena());
            out.writeUTF(nonNull(payload.selectedBossId()));

            List<String> statusLines = payload.statusLines();
            out.writeInt(statusLines.size());
            for (String line : statusLines) {
                out.writeUTF(nonNull(line));
            }

            List<BossData> bosses = payload.bosses();
            out.writeInt(bosses.size());
            for (BossData boss : bosses) {
                out.writeUTF(nonNull(boss.id()));
                out.writeUTF(nonNull(boss.displayName()));
                out.writeUTF(nonNull(boss.difficulty()));
                out.writeInt(boss.difficultyColorRgb());
                out.writeUTF(nonNull(boss.recommendedPlayers()));
                out.writeLong(boss.soloHp());
                out.writeLong(boss.partyHp());
                out.writeBoolean(boss.virtualHp());
                out.writeFloat(Float.isFinite(boss.hpMultiplier()) ? boss.hpMultiplier() : 1.0f);
                out.writeUTF(nonNull(boss.iconItemId()));

                List<String> moveLore = boss.moveLoreLines();
                out.writeInt(moveLore.size());
                for (String line : moveLore) {
                    out.writeUTF(nonNull(line));
                }
            }
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode FHL1 snapshot", ex);
        }
    }

    /** Encodes a {@code FHL1} v1 close payload ({@code open = false}). */
    public static byte[] encodeClose() {
        return encodeSnapshot(
                new SnapshotPayload(false, false, false, false, "", List.of(), List.of()));
    }

    /** Encodes a {@code FHA1} v1 C2S action payload (useful for round-trip tests). */
    public static byte[] encodeC2sAction(String action) {
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("action must not be blank");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.write(MAGIC_C2S);
            out.writeByte(VERSION);
            out.writeUTF(action);
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode FHA1 action", ex);
        }
    }

    /** Decodes a {@code FHA1} v1 C2S action payload. Returns empty on malformed packets. */
    public static Optional<String> decodeC2sAction(byte[] data) {
        if (data == null || data.length < 7) {
            return Optional.empty();
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            for (byte b : MAGIC_C2S) {
                if (in.readByte() != b) {
                    return Optional.empty();
                }
            }
            if (in.readByte() != VERSION) {
                return Optional.empty();
            }
            String action = in.readUTF();
            if (in.available() != 0 || action.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(action);
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!CHANNEL_C2S.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        decodeC2sAction(message).ifPresent(action -> handleAction(player, action));
    }

    public void handleAction(Player player, String action) {
        if (player == null || action == null || action.isBlank() || hunt == null) {
            return;
        }
        if (action.startsWith(ACTION_SELECT_PREFIX)) {
            String bossId = action.substring(ACTION_SELECT_PREFIX.length());
            HuntKitKind.parse(bossId)
                    .ifPresent(
                            kit -> {
                                hunt.selectKit(player, kit);
                                sendOpen(player);
                            });
            return;
        }
        switch (action) {
            case ACTION_JOIN -> {
                sendClose(player);
                player.sendMessage(hunt.join(player));
            }
            case ACTION_START -> {
                sendClose(player);
                player.sendMessage(
                        hunt.start(player.getName(), hunt.selectedKit(player.getUniqueId())));
            }
            case ACTION_VOTE -> {
                player.sendMessage(hunt.vote(player));
                sendOpen(player);
            }
            case ACTION_LEAVE -> {
                sendClose(player);
                player.sendMessage(hunt.leave(player));
            }
            case ACTION_STOP -> {
                if (player.hasPermission("fugu.hunt.admin")) {
                    sendClose(player);
                    player.sendMessage(hunt.stop("admin"));
                }
            }
            case ACTION_MENU -> {
                sendClose(player);
                player.performCommand("menu");
            }
            case ACTION_CLOSE -> {
                // Client-side close; nothing to do on the server.
            }
            default -> {
                // Ignore unknown actions.
            }
        }
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}
