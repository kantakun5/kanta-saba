package dev.fugu.companion.client.boss;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java binary codec for the MC UI v2 {@code /hunt} lobby channels:
 * <ul>
 *   <li>S2C ({@code fugu:hunt_lobby_s2c}): {@code FHL1} v1 (big-endian)</li>
 *   <li>C2S ({@code fugu:hunt_lobby_c2s}): {@code FHA1} v1 (big-endian)</li>
 * </ul>
 */
public final class HuntLobbyProtocolCodec {
    public static final String CHANNEL_S2C = HuntLobbySnapshot.CHANNEL_S2C;
    public static final String CHANNEL_C2S = HuntLobbySnapshot.CHANNEL_C2S;
    public static final byte[] MAGIC_S2C = {'F', 'H', 'L', '1'};
    public static final byte[] MAGIC_C2S = {'F', 'H', 'A', '1'};
    public static final byte VERSION = HuntLobbySnapshot.VERSION;

    public static final int MAX_STATUS_LINES = 64;
    public static final int MAX_BOSSES = 32;
    public static final int MAX_MOVE_LORE_LINES = 32;

    private HuntLobbyProtocolCodec() {}

    /** Decodes a {@code FHL1} v1 S2C payload into a {@link HuntLobbySnapshot}. */
    public static HuntLobbySnapshot decodeS2c(byte[] data) {
        if (data == null || data.length < 5) {
            throw new IllegalArgumentException("FHL1 packet is null or too short");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            for (byte b : MAGIC_S2C) {
                if (in.readByte() != b) {
                    throw new IllegalArgumentException("Invalid FHL1 magic header");
                }
            }
            byte version = in.readByte();
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported FHL1 version: " + version);
            }

            boolean open = in.readBoolean();
            boolean active = in.readBoolean();
            boolean isAdmin = in.readBoolean();
            boolean inArena = in.readBoolean();
            String selectedBossId = in.readUTF();

            int statusCount = in.readInt();
            if (statusCount < 0 || statusCount > MAX_STATUS_LINES) {
                throw new IllegalArgumentException("Invalid statusLineCount: " + statusCount);
            }
            List<String> statusLines = new ArrayList<>(statusCount);
            for (int i = 0; i < statusCount; i++) {
                statusLines.add(in.readUTF());
            }

            int bossCount = in.readInt();
            if (bossCount < 0 || bossCount > MAX_BOSSES) {
                throw new IllegalArgumentException("Invalid bossCount: " + bossCount);
            }
            List<HuntLobbySnapshot.BossEntry> bosses = new ArrayList<>(bossCount);
            for (int i = 0; i < bossCount; i++) {
                String id = in.readUTF();
                String displayName = in.readUTF();
                String difficulty = in.readUTF();
                int difficultyColorRgb = in.readInt();
                String recommendedPlayers = in.readUTF();
                long soloHp = in.readLong();
                long partyHp = in.readLong();
                boolean virtualHp = in.readBoolean();
                float hpMultiplier = in.readFloat();
                if (!Float.isFinite(hpMultiplier)) {
                    throw new IllegalArgumentException("Non-finite hpMultiplier for boss: " + id);
                }
                String iconItemId = in.readUTF();

                int moveLoreCount = in.readInt();
                if (moveLoreCount < 0 || moveLoreCount > MAX_MOVE_LORE_LINES) {
                    throw new IllegalArgumentException("Invalid moveLoreCount: " + moveLoreCount);
                }
                List<String> moveLoreLines = new ArrayList<>(moveLoreCount);
                for (int j = 0; j < moveLoreCount; j++) {
                    moveLoreLines.add(in.readUTF());
                }

                bosses.add(
                        new HuntLobbySnapshot.BossEntry(
                                id,
                                displayName,
                                difficulty,
                                difficultyColorRgb,
                                recommendedPlayers,
                                soloHp,
                                partyHp,
                                virtualHp,
                                hpMultiplier,
                                iconItemId,
                                moveLoreLines));
            }

            if (in.available() != 0) {
                throw new IllegalArgumentException(
                        "Unexpected trailing bytes in FHL1 packet: " + in.available());
            }

            return new HuntLobbySnapshot(
                    open, active, isAdmin, inArena, selectedBossId, statusLines, bosses);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to decode FHL1 packet", ex);
        }
    }

    /** Encodes a {@link HuntLobbySnapshot} into the {@code FHL1} v1 S2C binary format. */
    public static byte[] encodeS2c(HuntLobbySnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.write(MAGIC_S2C);
            out.writeByte(VERSION);
            out.writeBoolean(snapshot.open());
            out.writeBoolean(snapshot.active());
            out.writeBoolean(snapshot.isAdmin());
            out.writeBoolean(snapshot.inArena());
            out.writeUTF(snapshot.selectedBossId());

            List<String> statusLines = snapshot.statusLines();
            out.writeInt(statusLines.size());
            for (String line : statusLines) {
                out.writeUTF(line == null ? "" : line);
            }

            List<HuntLobbySnapshot.BossEntry> bosses = snapshot.bosses();
            out.writeInt(bosses.size());
            for (HuntLobbySnapshot.BossEntry boss : bosses) {
                out.writeUTF(boss.id());
                out.writeUTF(boss.displayName());
                out.writeUTF(boss.difficulty());
                out.writeInt(boss.difficultyColorRgb());
                out.writeUTF(boss.recommendedPlayers());
                out.writeLong(boss.soloHp());
                out.writeLong(boss.partyHp());
                out.writeBoolean(boss.virtualHp());
                out.writeFloat(boss.hpMultiplier());
                out.writeUTF(boss.iconItemId());

                List<String> moveLore = boss.moveLoreLines();
                out.writeInt(moveLore.size());
                for (String line : moveLore) {
                    out.writeUTF(line == null ? "" : line);
                }
            }
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode FHL1 packet", ex);
        }
    }

    /** Encodes a C2S lobby action into the {@code FHA1} v1 binary format. */
    public static byte[] encodeC2s(String action) {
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

    /** Decodes a {@code FHA1} v1 C2S action payload. */
    public static String decodeC2s(byte[] data) {
        if (data == null || data.length < 7) {
            throw new IllegalArgumentException("FHA1 packet is null or too short");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            for (byte b : MAGIC_C2S) {
                if (in.readByte() != b) {
                    throw new IllegalArgumentException("Invalid FHA1 magic header");
                }
            }
            byte version = in.readByte();
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported FHA1 version: " + version);
            }
            String action = in.readUTF();
            if (in.available() != 0) {
                throw new IllegalArgumentException(
                        "Unexpected trailing bytes in FHA1 packet: " + in.available());
            }
            if (action.isBlank()) {
                throw new IllegalArgumentException("FHA1 action must not be blank");
            }
            return action;
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to decode FHA1 packet", ex);
        }
    }
}
