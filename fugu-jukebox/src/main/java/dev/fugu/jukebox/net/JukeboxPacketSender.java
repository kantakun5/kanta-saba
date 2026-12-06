package dev.fugu.jukebox.net;

import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;

/**
 * Outbound plugin-channel sender abstraction for fugu:jb_s2c.
 */
public interface JukeboxPacketSender {
    void sendEnvelope(Player player, String op, Map<String, Object> fields);

    void sendRawFrame(Player player, byte[] rawBytes);

    void sendToast(Player player, String level, String message);

    void sendLibraryPage(Player player, int page);

    void sendSettingsSync(Player player, long ackSeq);

    void sendOpenUi(Player player, UUID instanceId, UUID ownerUuid, boolean isOwner, String tab);

    void sendIngestStatus(UUID playerUuid, String jobId, String state, String message, String trackTitle);

    boolean hasCompletedHello(UUID playerUuid);
}
