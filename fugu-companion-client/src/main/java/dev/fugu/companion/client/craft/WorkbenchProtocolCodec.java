package dev.fugu.companion.client.craft;

import dev.fugu.companion.client.craft.WorkbenchPanelSnapshot.RarityOdds;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Binary codec for the {@code fugu:craft_wb_s2c} ({@code FWB1} v1) crafting bench sync channel. */
public final class WorkbenchProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:craft_wb_s2c";
    public static final byte[] MAGIC = {'F', 'W', 'B', '1'};
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int EXACT_V1_BYTES = 44;
    public static final int MAX_S2C_BYTES = 1024;
    public static final int MAX_LEVEL_CAP = 20;

    private WorkbenchProtocolCodec() {}

    public static byte[] encodeS2C(WorkbenchPanelSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(EXACT_V1_BYTES);
            DataOutputStream out = new DataOutputStream(baos);
            out.write(MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            out.writeByte(snapshot.level());
            out.writeByte(snapshot.maxLevel());
            out.writeInt(snapshot.craftCount());
            out.writeInt(snapshot.currentThreshold());
            out.writeInt(snapshot.nextThreshold());
            out.writeInt(snapshot.toNext());
            out.writeByte(snapshot.odds().size());
            for (RarityOdds entry : snapshot.odds()) {
                out.writeShort(entry.currentTenths());
                out.writeShort(entry.nextTenths());
            }
            out.flush();
            byte[] encoded = baos.toByteArray();
            if (encoded.length > MAX_S2C_BYTES) {
                throw new IllegalArgumentException(
                        "craft_wb_s2c payload exceeds " + MAX_S2C_BYTES + " bytes: " + encoded.length);
            }
            return encoded;
        } catch (IOException ex) {
            throw new IllegalArgumentException("craft_wb_s2c encode failed", ex);
        }
    }

    public static WorkbenchPanelSnapshot decodeS2C(byte[] payload) {
        if (payload == null || payload.length < HEADER_BYTES || payload.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException(
                    "craft_wb_s2c payload length out of range: "
                            + (payload == null ? -1 : payload.length));
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (payload[i] != MAGIC[i]) {
                throw new IllegalArgumentException("unexpected craft_wb_s2c magic");
            }
        }
        int version = Byte.toUnsignedInt(payload[4]);
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported craft_wb_s2c version: " + version);
        }
        if (payload.length != EXACT_V1_BYTES) {
            throw new IllegalArgumentException(
                    "unexpected craft_wb_s2c v1 payload length: " + payload.length);
        }
        try (DataInputStream in =
                new DataInputStream(
                        new ByteArrayInputStream(
                                payload, HEADER_BYTES, payload.length - HEADER_BYTES))) {
            int level = in.readUnsignedByte();
            int maxLevel = in.readUnsignedByte();
            int craftCount = in.readInt();
            int currentThreshold = in.readInt();
            int nextThreshold = in.readInt();
            int toNext = in.readInt();
            int rarityCount = in.readUnsignedByte();
            if (rarityCount != WorkbenchPanelSnapshot.RARITY_COUNT) {
                throw new IllegalArgumentException("unexpected rarityCount: " + rarityCount);
            }
            List<RarityOdds> odds = new ArrayList<>(rarityCount);
            for (int i = 0; i < rarityCount; i++) {
                int curTenths = in.readUnsignedShort();
                int nextTenths = in.readUnsignedShort();
                odds.add(new RarityOdds(curTenths, nextTenths));
            }
            if (in.available() != 0) {
                throw new IllegalArgumentException("trailing bytes in craft_wb_s2c payload");
            }
            return new WorkbenchPanelSnapshot(
                    level, maxLevel, craftCount, currentThreshold, nextThreshold, toNext, odds);
        } catch (IOException ex) {
            throw new IllegalArgumentException("craft_wb_s2c decode failed", ex);
        }
    }
}
