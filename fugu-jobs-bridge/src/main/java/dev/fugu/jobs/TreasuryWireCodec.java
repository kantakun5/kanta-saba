package dev.fugu.jobs;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * Server-side mirror of {@code dev.fugu.companion.client.treasury.TreasuryProtocolCodec} for
 * {@code fugu:treasury_s2c} ({@code FTR1} v1) and {@code fugu:treasury_c2s} ({@code FTA1} v1).
 */
final class TreasuryWireCodec {
    static final String S2C_CHANNEL = "fugu:treasury_s2c";
    static final String C2S_CHANNEL = "fugu:treasury_c2s";
    static final byte[] S2C_MAGIC = {'F', 'T', 'R', '1'};
    static final byte[] C2S_MAGIC = {'F', 'T', 'A', '1'};
    static final int VERSION = 1;
    static final int MAX_S2C_BYTES = 131_072;
    static final int MAX_C2S_BYTES = 4_096;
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

    static final String TAB_OVERVIEW = "OVERVIEW";
    static final String TAB_HISTORY = "HISTORY";
    static final String TAB_ADMIN = "ADMIN";

    static final String ACT_OPEN_TAB = "OPEN_TAB";
    static final String ACT_REFRESH = "REFRESH";
    static final String ACT_ADMIN_DIVIDEND = "ADMIN_DIVIDEND";
    static final String ACT_ADMIN_BOOST_START = "ADMIN_BOOST_START";
    static final String ACT_ADMIN_BOOST_STOP = "ADMIN_BOOST_STOP";
    static final String ACT_ADMIN_GRANT = "ADMIN_GRANT";
    static final String ACT_ADMIN_BURN = "ADMIN_BURN";
    static final String ACT_ADMIN_AUTO_SET = "ADMIN_AUTO_SET";
    static final String ACT_OPEN_CLASSIC = "OPEN_CLASSIC";
    static final String ACT_CLOSE = "CLOSE";

    private static final Set<String> VALID_ACTIONS =
            Set.of(
                    ACT_OPEN_TAB,
                    ACT_REFRESH,
                    ACT_ADMIN_DIVIDEND,
                    ACT_ADMIN_BOOST_START,
                    ACT_ADMIN_BOOST_STOP,
                    ACT_ADMIN_GRANT,
                    ACT_ADMIN_BURN,
                    ACT_ADMIN_AUTO_SET,
                    ACT_OPEN_CLASSIC,
                    ACT_CLOSE);

    private TreasuryWireCodec() {}

    record BracketView(long upToMinorInclusive, int rateBps) {}

    record RedemptionView(long atMs, String mode, long amountMinor, String detail, String actor) {}

    record Snapshot(
            boolean open,
            boolean isAdmin,
            boolean taxEnabled,
            boolean hasTreasuryBalance,
            boolean boostActive,
            boolean autoEnabled,
            boolean noticeError,
            String activeTab,
            int currencyScale,
            long dailyGrossMinor,
            long dailyTaxMinor,
            int activeBracketIdx,
            int activeRateBps,
            long nextBracketRemainingMinor,
            int nextBracketRateBps,
            long resetRemainingSeconds,
            int treasuryShareBps,
            List<BracketView> brackets,
            long treasuryBalanceMinor,
            long treasuryGoalMinor,
            int boostBonusBps,
            long boostBudgetMinor,
            long boostSpentMinor,
            long boostRemainingMinutes,
            String boostStartedBy,
            String autoMode,
            long autoThresholdMinor,
            long defaultDividendMinor,
            long defaultBoostBudgetMinor,
            int defaultBoostBonusBps,
            int defaultBoostDurationMinutes,
            String serverTaxSummary,
            String notice,
            List<RedemptionView> history,
            List<String> onlinePlayers) {}

    record Action(
            String action,
            String tab,
            long amountMinor,
            int intParam1,
            int intParam2,
            boolean boolParam,
            String targetName,
            String note) {
        boolean isValid() {
            if (!VALID_ACTIONS.contains(action)) {
                return false;
            }
            return switch (action) {
                case ACT_ADMIN_DIVIDEND, ACT_ADMIN_BURN -> amountMinor > 0L;
                case ACT_ADMIN_BOOST_START -> amountMinor > 0L && intParam1 >= 100 && intParam2 >= 1;
                case ACT_ADMIN_GRANT -> amountMinor > 0L && !targetName.isEmpty();
                default -> true;
            };
        }
    }

    static byte[] encodeSnapshotS2C(Snapshot snap) throws IOException {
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
            out.writeByte(Math.max(0, Math.min(6, snap.currencyScale())));

            out.writeLong(Math.max(0L, snap.dailyGrossMinor()));
            out.writeLong(Math.max(0L, snap.dailyTaxMinor()));
            out.writeInt(snap.activeBracketIdx());
            out.writeInt(Math.max(0, snap.activeRateBps()));
            out.writeLong(snap.nextBracketRemainingMinor());
            out.writeInt(Math.max(0, snap.nextBracketRateBps()));
            out.writeLong(Math.max(0L, snap.resetRemainingSeconds()));
            out.writeInt(Math.max(0, snap.treasuryShareBps()));

            List<BracketView> brackets = snap.brackets() == null ? List.of() : snap.brackets();
            int bracketCount = Math.min(MAX_BRACKETS, brackets.size());
            out.writeShort(bracketCount);
            for (int i = 0; i < bracketCount; i++) {
                BracketView b = brackets.get(i);
                out.writeLong(b.upToMinorInclusive());
                out.writeInt(b.rateBps());
            }

            out.writeLong(Math.max(0L, snap.treasuryBalanceMinor()));
            out.writeLong(Math.max(0L, snap.treasuryGoalMinor()));
            out.writeInt(Math.max(0, snap.boostBonusBps()));
            out.writeLong(Math.max(0L, snap.boostBudgetMinor()));
            out.writeLong(Math.max(0L, snap.boostSpentMinor()));
            out.writeLong(Math.max(0L, snap.boostRemainingMinutes()));
            writeStr(out, snap.boostStartedBy());

            writeStr(out, snap.autoMode());
            out.writeLong(Math.max(0L, snap.autoThresholdMinor()));
            out.writeLong(Math.max(0L, snap.defaultDividendMinor()));
            out.writeLong(Math.max(0L, snap.defaultBoostBudgetMinor()));
            out.writeInt(Math.max(100, snap.defaultBoostBonusBps()));
            out.writeInt(Math.max(1, snap.defaultBoostDurationMinutes()));
            writeStr(out, snap.serverTaxSummary());
            writeStr(out, snap.notice());

            List<RedemptionView> history = snap.history() == null ? List.of() : snap.history();
            int histCount = Math.min(MAX_HISTORY, history.size());
            out.writeShort(histCount);
            for (int i = 0; i < histCount; i++) {
                RedemptionView r = history.get(i);
                out.writeLong(Math.max(0L, r.atMs()));
                writeStr(out, r.mode());
                out.writeLong(Math.max(0L, r.amountMinor()));
                writeStr(out, r.detail());
                writeStr(out, r.actor());
            }

            List<String> players = snap.onlinePlayers() == null ? List.of() : snap.onlinePlayers();
            int playerCount = snap.isAdmin() ? Math.min(MAX_PLAYERS, players.size()) : 0;
            out.writeShort(playerCount);
            for (int i = 0; i < playerCount; i++) {
                writeStr(out, players.get(i));
            }
        }
        byte[] encoded = baos.toByteArray();
        if (encoded.length > MAX_S2C_BYTES) {
            throw new IOException("Treasury S2C payload exceeds limit: " + encoded.length);
        }
        return encoded;
    }

    static Action decodeActionC2S(byte[] raw) throws IOException {
        if (raw == null || raw.length < 6 || raw.length > MAX_C2S_BYTES) {
            throw new IOException("Invalid Treasury C2S payload size");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            for (byte b : C2S_MAGIC) {
                if (in.readByte() != b) {
                    throw new IOException("Bad Treasury C2S magic");
                }
            }
            int ver = in.readUnsignedByte();
            if (ver != VERSION) {
                throw new IOException("Unsupported Treasury C2S version: " + ver);
            }
            String action = readStr(in).trim();
            String tab = readStr(in).trim();
            long amount = Math.max(0L, in.readLong());
            int p1 = Math.max(0, in.readInt());
            int p2 = Math.max(0, in.readInt());
            boolean flag = in.readBoolean();
            String target = readStr(in).trim();
            String note = readStr(in).trim();
            Action decoded = new Action(action, tab, amount, p1, p2, flag, target, note);
            if (!decoded.isValid()) {
                throw new IOException("Invalid Treasury C2S action: " + action);
            }
            return decoded;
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
