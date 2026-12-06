package dev.fugu.companion.client.treasury;

import dev.fugu.companion.client.treasury.TreasurySnapshot.RedemptionRow;
import dev.fugu.companion.client.treasury.TreasurySnapshot.TaxBracket;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Binary codec for {@code fugu:treasury_s2c} ({@code FTR1} v1) and {@code fugu:treasury_c2s} ({@code FTA1} v1). */
public final class TreasuryProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:treasury_s2c";
    public static final String C2S_CHANNEL = "fugu:treasury_c2s";
    public static final byte[] S2C_MAGIC = {'F', 'T', 'R', '1'};
    public static final byte[] C2S_MAGIC = {'F', 'T', 'A', '1'};
    public static final int VERSION = 1;
    public static final int MAX_S2C_BYTES = 131_072;
    public static final int MAX_C2S_BYTES = 4_096;
    private static final int MAX_STRING_BYTES = 512;
    private static final int MAX_BRACKETS = 16;
    private static final int MAX_HISTORY = 20;
    private static final int MAX_PLAYERS = 40;

    private static final int FLAG_OPEN = 1;
    private static final int FLAG_ADMIN = 1 << 1;
    private static final int FLAG_TAX_ENABLED = 1 << 2;
    private static final int FLAG_HAS_BALANCE = 1 << 3;
    private static final int FLAG_BOOST_ACTIVE = 1 << 4;
    private static final int FLAG_AUTO_ENABLED = 1 << 5;
    private static final int FLAG_NOTICE_ERROR = 1 << 6;

    private TreasuryProtocolCodec() {}

    public static byte[] encodeSnapshotS2C(TreasurySnapshot snap) throws IOException {
        if (snap == null) {
            throw new IllegalArgumentException("snapshot is null");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.write(S2C_MAGIC);
            out.writeByte(VERSION);
            int flags = 0;
            if (snap.open()) {
                flags |= FLAG_OPEN;
            }
            if (snap.isAdmin()) {
                flags |= FLAG_ADMIN;
            }
            if (snap.taxEnabled()) {
                flags |= FLAG_TAX_ENABLED;
            }
            if (snap.hasTreasuryBalance()) {
                flags |= FLAG_HAS_BALANCE;
            }
            if (snap.boostActive()) {
                flags |= FLAG_BOOST_ACTIVE;
            }
            if (snap.autoEnabled()) {
                flags |= FLAG_AUTO_ENABLED;
            }
            if (snap.noticeError()) {
                flags |= FLAG_NOTICE_ERROR;
            }
            out.writeByte(flags);
            writeStr(out, snap.activeTab());
            out.writeByte(snap.currencyScale());

            out.writeLong(snap.dailyGrossMinor());
            out.writeLong(snap.dailyTaxMinor());
            out.writeInt(snap.activeBracketIdx());
            out.writeInt(snap.activeRateBps());
            out.writeLong(snap.nextBracketRemainingMinor());
            out.writeInt(snap.nextBracketRateBps());
            out.writeLong(snap.resetRemainingSeconds());
            out.writeInt(snap.treasuryShareBps());

            int bracketCount = Math.min(MAX_BRACKETS, snap.brackets().size());
            out.writeShort(bracketCount);
            for (int i = 0; i < bracketCount; i++) {
                TaxBracket b = snap.brackets().get(i);
                out.writeLong(b.upToMinorInclusive());
                out.writeInt(b.rateBps());
            }

            out.writeLong(snap.treasuryBalanceMinor());
            out.writeLong(snap.treasuryGoalMinor());
            out.writeInt(snap.boostBonusBps());
            out.writeLong(snap.boostBudgetMinor());
            out.writeLong(snap.boostSpentMinor());
            out.writeLong(snap.boostRemainingMinutes());
            writeStr(out, snap.boostStartedBy());

            writeStr(out, snap.autoMode());
            out.writeLong(snap.autoThresholdMinor());
            out.writeLong(snap.defaultDividendMinor());
            out.writeLong(snap.defaultBoostBudgetMinor());
            out.writeInt(snap.defaultBoostBonusBps());
            out.writeInt(snap.defaultBoostDurationMinutes());
            writeStr(out, snap.serverTaxSummary());
            writeStr(out, snap.notice());

            int histCount = Math.min(MAX_HISTORY, snap.history().size());
            out.writeShort(histCount);
            for (int i = 0; i < histCount; i++) {
                RedemptionRow row = snap.history().get(i);
                out.writeLong(row.atMs());
                writeStr(out, row.mode());
                out.writeLong(row.amountMinor());
                writeStr(out, row.detail());
                writeStr(out, row.actor());
            }

            int playerCount = snap.isAdmin() ? Math.min(MAX_PLAYERS, snap.onlinePlayers().size()) : 0;
            out.writeShort(playerCount);
            for (int i = 0; i < playerCount; i++) {
                writeStr(out, snap.onlinePlayers().get(i));
            }
        }
        byte[] encoded = baos.toByteArray();
        if (encoded.length > MAX_S2C_BYTES) {
            throw new IOException("Treasury S2C payload exceeds limit: " + encoded.length);
        }
        return encoded;
    }

    public static TreasurySnapshot decodeSnapshotS2C(byte[] raw) throws IOException {
        if (raw == null || raw.length < 6 || raw.length > MAX_S2C_BYTES) {
            throw new IOException("Invalid Treasury S2C payload size");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            expectMagic(in, S2C_MAGIC);
            int ver = in.readUnsignedByte();
            if (ver != VERSION) {
                throw new IOException("Unsupported Treasury S2C version: " + ver);
            }
            int flags = in.readUnsignedByte();
            boolean open = (flags & FLAG_OPEN) != 0;
            boolean isAdmin = (flags & FLAG_ADMIN) != 0;
            boolean taxEnabled = (flags & FLAG_TAX_ENABLED) != 0;
            boolean hasBal = (flags & FLAG_HAS_BALANCE) != 0;
            boolean boostActive = (flags & FLAG_BOOST_ACTIVE) != 0;
            boolean autoEnabled = (flags & FLAG_AUTO_ENABLED) != 0;
            boolean noticeError = (flags & FLAG_NOTICE_ERROR) != 0;

            String activeTab = readStr(in);
            int scale = in.readUnsignedByte();

            long dailyGross = in.readLong();
            long dailyTax = in.readLong();
            int activeIdx = in.readInt();
            int activeRateBps = in.readInt();
            long nextRem = in.readLong();
            int nextRateBps = in.readInt();
            long resetSec = in.readLong();
            int shareBps = in.readInt();

            int bracketCount = in.readUnsignedShort();
            if (bracketCount > MAX_BRACKETS) {
                throw new IOException("Treasury bracket count overflow: " + bracketCount);
            }
            List<TaxBracket> brackets = new ArrayList<>(bracketCount);
            for (int i = 0; i < bracketCount; i++) {
                brackets.add(new TaxBracket(in.readLong(), in.readInt()));
            }

            long tBal = in.readLong();
            long tGoal = in.readLong();
            int boostBonusBps = in.readInt();
            long boostBudget = in.readLong();
            long boostSpent = in.readLong();
            long boostRemMin = in.readLong();
            String boostBy = readStr(in);

            String autoMode = readStr(in);
            long autoThreshold = in.readLong();
            long defDiv = in.readLong();
            long defBoostBudget = in.readLong();
            int defBoostBps = in.readInt();
            int defBoostMin = in.readInt();
            String taxSummary = readStr(in);
            String notice = readStr(in);

            int histCount = in.readUnsignedShort();
            if (histCount > MAX_HISTORY) {
                throw new IOException("Treasury history count overflow: " + histCount);
            }
            List<RedemptionRow> history = new ArrayList<>(histCount);
            for (int i = 0; i < histCount; i++) {
                long atMs = in.readLong();
                String mode = readStr(in);
                long amount = in.readLong();
                String detail = readStr(in);
                String actor = readStr(in);
                history.add(new RedemptionRow(atMs, mode, amount, detail, actor));
            }

            int playerCount = in.readUnsignedShort();
            if (playerCount > MAX_PLAYERS) {
                throw new IOException("Treasury online player count overflow: " + playerCount);
            }
            List<String> players = new ArrayList<>(playerCount);
            for (int i = 0; i < playerCount; i++) {
                players.add(readStr(in));
            }

            return new TreasurySnapshot(
                    open,
                    isAdmin,
                    taxEnabled,
                    hasBal,
                    boostActive,
                    autoEnabled,
                    noticeError,
                    activeTab,
                    scale,
                    dailyGross,
                    dailyTax,
                    activeIdx,
                    activeRateBps,
                    nextRem,
                    nextRateBps,
                    resetSec,
                    shareBps,
                    brackets,
                    tBal,
                    tGoal,
                    boostBonusBps,
                    boostBudget,
                    boostSpent,
                    boostRemMin,
                    boostBy,
                    autoMode,
                    autoThreshold,
                    defDiv,
                    defBoostBudget,
                    defBoostBps,
                    defBoostMin,
                    taxSummary,
                    notice,
                    history,
                    isAdmin ? players : List.of());
        }
    }

    public static byte[] encodeActionC2S(TreasuryAction action) throws IOException {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("Invalid TreasuryAction");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.write(C2S_MAGIC);
            out.writeByte(VERSION);
            writeStr(out, action.action());
            writeStr(out, action.tab());
            out.writeLong(action.amountMinor());
            out.writeInt(action.intParam1());
            out.writeInt(action.intParam2());
            out.writeBoolean(action.boolParam());
            writeStr(out, action.targetName());
            writeStr(out, action.note());
        }
        byte[] encoded = baos.toByteArray();
        if (encoded.length > MAX_C2S_BYTES) {
            throw new IOException("Treasury C2S payload exceeds limit: " + encoded.length);
        }
        return encoded;
    }

    public static TreasuryAction decodeActionC2S(byte[] raw) throws IOException {
        if (raw == null || raw.length < 6 || raw.length > MAX_C2S_BYTES) {
            throw new IOException("Invalid Treasury C2S payload size");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            expectMagic(in, C2S_MAGIC);
            int ver = in.readUnsignedByte();
            if (ver != VERSION) {
                throw new IOException("Unsupported Treasury C2S version: " + ver);
            }
            String action = readStr(in);
            String tab = readStr(in);
            long amount = in.readLong();
            int p1 = in.readInt();
            int p2 = in.readInt();
            boolean flag = in.readBoolean();
            String target = readStr(in);
            String note = readStr(in);
            TreasuryAction decoded = new TreasuryAction(action, tab, amount, p1, p2, flag, target, note);
            if (!decoded.isValid()) {
                throw new IOException("Decoded invalid TreasuryAction: " + action);
            }
            return decoded;
        }
    }

    private static void expectMagic(DataInputStream in, byte[] magic) throws IOException {
        for (byte b : magic) {
            if (in.readByte() != b) {
                throw new IOException("Bad Treasury magic header");
            }
        }
    }

    private static void writeStr(DataOutputStream out, String value) throws IOException {
        String safe = value == null ? "" : value;
        byte[] bytes = safe.getBytes(StandardCharsets.UTF_8);
        int len = bytes.length;
        if (len > MAX_STRING_BYTES) {
            len = MAX_STRING_BYTES;
            while (len > 0 && (bytes[len] & 0xC0) == 0x80) {
                len--;
            }
        }
        out.writeShort(len);
        out.write(bytes, 0, len);
    }

    private static String readStr(DataInputStream in) throws IOException {
        int len = in.readUnsignedShort();
        if (len > MAX_STRING_BYTES) {
            throw new IOException("String length exceeds limit: " + len);
        }
        if (len == 0) {
            return "";
        }
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
