package dev.fugu.signshop;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * Server-side mirror of {@code dev.fugu.companion.client.signshop.SignShopProtocolCodec} for
 * {@code fugu:signshop_s2c} ({@code FSS1} v1) and {@code fugu:signshop_c2s} ({@code FSA1} v1).
 */
final class SignShopWireCodec {
    static final String S2C_CHANNEL = "fugu:signshop_s2c";
    static final String C2S_CHANNEL = "fugu:signshop_c2s";
    static final byte[] S2C_MAGIC = {'F', 'S', 'S', '1'};
    static final byte[] C2S_MAGIC = {'F', 'S', 'A', '1'};
    static final int VERSION = 1;
    static final int MAX_S2C_BYTES = 262_144;
    static final int MAX_C2S_BYTES = 4_096;
    private static final int MAX_STRING_BYTES = 512;
    private static final int MAX_BROWSE = 40;
    private static final int MAX_MY_SHOPS = 60;
    private static final int MAX_SALES = 25;

    private static final int FLAG_OPEN = 1;
    private static final int FLAG_ADMIN = 1 << 1;
    private static final int FLAG_READ_ONLY = 1 << 2;
    private static final int FLAG_NOTICE_ERROR = 1 << 3;

    static final String TAB_BROWSE = "BROWSE";
    static final String TAB_MANAGE = "MANAGE";
    static final String TAB_CREATE = "CREATE";

    static final String ACT_OPEN_TAB = "OPEN_TAB";
    static final String ACT_QUERY_UPDATE = "QUERY_UPDATE";
    static final String ACT_TRADE_REMOTE = "TRADE_REMOTE";
    static final String ACT_LOCATE_SHOP = "LOCATE_SHOP";
    static final String ACT_MANAGE_SELECT = "MANAGE_SELECT";
    static final String ACT_MANAGE_SAVE = "MANAGE_SAVE";
    static final String ACT_MANAGE_SWAP_HAND = "MANAGE_SWAP_HAND";
    static final String ACT_MANAGE_DELETE = "MANAGE_DELETE";
    static final String ACT_CREATE_CONFIRM = "CREATE_CONFIRM";
    static final String ACT_OPEN_CLASSIC = "OPEN_CLASSIC";
    static final String ACT_CLOSE = "CLOSE";

    private static final Set<String> VALID_ACTIONS =
            Set.of(
                    ACT_OPEN_TAB,
                    ACT_QUERY_UPDATE,
                    ACT_TRADE_REMOTE,
                    ACT_LOCATE_SHOP,
                    ACT_MANAGE_SELECT,
                    ACT_MANAGE_SAVE,
                    ACT_MANAGE_SWAP_HAND,
                    ACT_MANAGE_DELETE,
                    ACT_CREATE_CONFIRM,
                    ACT_OPEN_CLASSIC,
                    ACT_CLOSE);

    private SignShopWireCodec() {}

    record ShopEntryView(
            String shopId,
            String ownerName,
            boolean ownedByViewer,
            String mode,
            String pricingMode,
            String materialKey,
            String itemNameJa,
            String enchantSummary,
            boolean highRisk,
            boolean hasCustomMeta,
            long unitPriceMinor,
            long oracleMinor,
            String priceSource,
            int stock,
            String worldName,
            int x,
            int y,
            int z,
            String termsToken) {}

    record DraftView(
            boolean isCreate,
            String shopId,
            String worldName,
            int chestX,
            int chestY,
            int chestZ,
            String materialKey,
            String itemNameJa,
            String enchantSummary,
            boolean highRisk,
            String shopMode,
            String pricingMode,
            long manualPriceMinor,
            long oracleMinor,
            int currentStock) {}

    record SaleRowView(
            long timestampMs,
            String mode,
            String itemNameJa,
            int quantity,
            long grossMinor,
            long netMinor,
            long taxMinor,
            String actorName) {}

    record Snapshot(
            boolean open,
            boolean isAdmin,
            boolean storeReadOnly,
            String activeTab,
            String filterMode,
            String sortMode,
            String query,
            int page,
            int totalPages,
            int totalMatches,
            long playerBalanceMinor,
            int currencyScale,
            int taxPercent,
            String notice,
            boolean noticeError,
            String selectedShopId,
            String armedTradeShopId,
            List<ShopEntryView> browseEntries,
            List<ShopEntryView> myShops,
            DraftView draft,
            int sellCount,
            long sellNetMinor,
            int buyCount,
            long buyGrossMinor,
            List<SaleRowView> recentSales) {}

    record Action(
            String action,
            String tab,
            String filterMode,
            String sortMode,
            String query,
            int page,
            String shopId,
            int quantity,
            String shopMode,
            String pricingMode,
            long priceMinor,
            String expectedTermsToken,
            boolean confirmed,
            String worldName,
            int chestX,
            int chestY,
            int chestZ) {
        boolean isValid() {
            if (!VALID_ACTIONS.contains(action)) {
                return false;
            }
            return switch (action) {
                case ACT_TRADE_REMOTE -> !shopId.isEmpty() && quantity >= 1 && quantity <= 16;
                case ACT_LOCATE_SHOP, ACT_MANAGE_SELECT, ACT_MANAGE_SWAP_HAND, ACT_MANAGE_DELETE ->
                        !shopId.isEmpty();
                case ACT_MANAGE_SAVE -> !shopId.isEmpty() && !shopMode.isEmpty() && !pricingMode.isEmpty();
                case ACT_CREATE_CONFIRM -> !worldName.isEmpty() && !shopMode.isEmpty() && !pricingMode.isEmpty();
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
            if (snap.storeReadOnly()) {
                flags |= FLAG_READ_ONLY;
            }
            if (snap.noticeError()) {
                flags |= FLAG_NOTICE_ERROR;
            }
            out.writeByte(flags);
            writeStr(out, snap.activeTab());
            writeStr(out, snap.filterMode());
            writeStr(out, snap.sortMode());
            writeStr(out, snap.query());
            out.writeInt(Math.max(0, snap.page()));
            out.writeInt(Math.max(1, snap.totalPages()));
            out.writeInt(Math.max(0, snap.totalMatches()));
            out.writeLong(Math.max(0L, snap.playerBalanceMinor()));
            out.writeByte(Math.max(0, Math.min(6, snap.currencyScale())));
            out.writeByte(Math.max(0, Math.min(100, snap.taxPercent())));
            writeStr(out, snap.notice());
            writeStr(out, snap.selectedShopId());
            writeStr(out, snap.armedTradeShopId());

            List<ShopEntryView> browse = snap.browseEntries() == null ? List.of() : snap.browseEntries();
            int browseCount = Math.min(MAX_BROWSE, browse.size());
            out.writeShort(browseCount);
            for (int i = 0; i < browseCount; i++) {
                writeShopEntry(out, browse.get(i));
            }

            List<ShopEntryView> mine = snap.myShops() == null ? List.of() : snap.myShops();
            int myCount = Math.min(MAX_MY_SHOPS, mine.size());
            out.writeShort(myCount);
            for (int i = 0; i < myCount; i++) {
                writeShopEntry(out, mine.get(i));
            }

            DraftView draft = snap.draft();
            out.writeBoolean(draft != null);
            if (draft != null) {
                out.writeBoolean(draft.isCreate());
                writeStr(out, draft.shopId());
                writeStr(out, draft.worldName());
                out.writeInt(draft.chestX());
                out.writeInt(draft.chestY());
                out.writeInt(draft.chestZ());
                writeStr(out, draft.materialKey());
                writeStr(out, draft.itemNameJa());
                writeStr(out, draft.enchantSummary());
                out.writeBoolean(draft.highRisk());
                writeStr(out, draft.shopMode());
                writeStr(out, draft.pricingMode());
                out.writeLong(Math.max(0L, draft.manualPriceMinor()));
                out.writeLong(Math.max(0L, draft.oracleMinor()));
                out.writeInt(Math.max(0, draft.currentStock()));
            }

            out.writeInt(Math.max(0, snap.sellCount()));
            out.writeLong(Math.max(0L, snap.sellNetMinor()));
            out.writeInt(Math.max(0, snap.buyCount()));
            out.writeLong(Math.max(0L, snap.buyGrossMinor()));

            List<SaleRowView> sales = snap.recentSales() == null ? List.of() : snap.recentSales();
            int salesCount = Math.min(MAX_SALES, sales.size());
            out.writeShort(salesCount);
            for (int i = 0; i < salesCount; i++) {
                SaleRowView row = sales.get(i);
                out.writeLong(Math.max(0L, row.timestampMs()));
                writeStr(out, row.mode());
                writeStr(out, row.itemNameJa());
                out.writeInt(Math.max(1, row.quantity()));
                out.writeLong(Math.max(0L, row.grossMinor()));
                out.writeLong(Math.max(0L, row.netMinor()));
                out.writeLong(Math.max(0L, row.taxMinor()));
                writeStr(out, row.actorName());
            }
        }
        byte[] encoded = baos.toByteArray();
        if (encoded.length > MAX_S2C_BYTES) {
            throw new IOException("SignShop S2C payload exceeds limit: " + encoded.length);
        }
        return encoded;
    }

    static Action decodeActionC2S(byte[] raw) throws IOException {
        if (raw == null || raw.length < 6 || raw.length > MAX_C2S_BYTES) {
            throw new IOException("Invalid SignShop C2S payload size");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            for (byte b : C2S_MAGIC) {
                if (in.readByte() != b) {
                    throw new IOException("Bad SignShop C2S magic");
                }
            }
            int ver = in.readUnsignedByte();
            if (ver != VERSION) {
                throw new IOException("Unsupported SignShop C2S version: " + ver);
            }
            String action = readStr(in).trim();
            String tab = readStr(in).trim();
            String filter = readStr(in).trim();
            String sort = readStr(in).trim();
            String query = readStr(in);
            int page = Math.max(0, in.readInt());
            String shopId = readStr(in).trim();
            int qty = Math.max(0, Math.min(64, in.readInt()));
            String shopMode = readStr(in).trim();
            String pricingMode = readStr(in).trim();
            long priceMinor = Math.max(0L, in.readLong());
            String expectedTerms = readStr(in);
            boolean confirmed = in.readBoolean();
            String worldName = readStr(in);
            int cx = in.readInt();
            int cy = in.readInt();
            int cz = in.readInt();
            Action decoded =
                    new Action(
                            action,
                            tab,
                            filter,
                            sort,
                            query,
                            page,
                            shopId,
                            qty,
                            shopMode,
                            pricingMode,
                            priceMinor,
                            expectedTerms,
                            confirmed,
                            worldName,
                            cx,
                            cy,
                            cz);
            if (!decoded.isValid()) {
                throw new IOException("Invalid SignShop C2S action: " + action);
            }
            return decoded;
        }
    }

    static byte[] encodeActionC2SForTest(Action action) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(256);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.write(C2S_MAGIC);
            out.writeByte(VERSION);
            writeStr(out, action.action());
            writeStr(out, action.tab());
            writeStr(out, action.filterMode());
            writeStr(out, action.sortMode());
            writeStr(out, action.query());
            out.writeInt(action.page());
            writeStr(out, action.shopId());
            out.writeInt(action.quantity());
            writeStr(out, action.shopMode());
            writeStr(out, action.pricingMode());
            out.writeLong(action.priceMinor());
            writeStr(out, action.expectedTermsToken());
            out.writeBoolean(action.confirmed());
            writeStr(out, action.worldName());
            out.writeInt(action.chestX());
            out.writeInt(action.chestY());
            out.writeInt(action.chestZ());
        }
        return baos.toByteArray();
    }

    private static void writeShopEntry(DataOutputStream out, ShopEntryView e) throws IOException {
        writeStr(out, e.shopId());
        writeStr(out, e.ownerName());
        int bits = 0;
        if (e.ownedByViewer()) {
            bits |= 1;
        }
        if (e.highRisk()) {
            bits |= 1 << 1;
        }
        if (e.hasCustomMeta()) {
            bits |= 1 << 2;
        }
        out.writeByte(bits);
        writeStr(out, e.mode());
        writeStr(out, e.pricingMode());
        writeStr(out, e.materialKey());
        writeStr(out, e.itemNameJa());
        writeStr(out, e.enchantSummary());
        out.writeLong(Math.max(0L, e.unitPriceMinor()));
        out.writeLong(Math.max(0L, e.oracleMinor()));
        writeStr(out, e.priceSource());
        out.writeInt(Math.max(0, e.stock()));
        writeStr(out, e.worldName());
        out.writeInt(e.x());
        out.writeInt(e.y());
        out.writeInt(e.z());
        writeStr(out, e.termsToken());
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
