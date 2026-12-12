package dev.fugu.companion.client.signshop;

import dev.fugu.companion.client.signshop.SignShopSnapshot.DraftState;
import dev.fugu.companion.client.signshop.SignShopSnapshot.OwnerSalesSummary;
import dev.fugu.companion.client.signshop.SignShopSnapshot.SaleRow;
import dev.fugu.companion.client.signshop.SignShopSnapshot.ShopEntry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Binary codec for {@code fugu:signshop_s2c} ({@code FSS1} v1) and {@code fugu:signshop_c2s} ({@code FSA1} v1). */
public final class SignShopProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:signshop_s2c";
    public static final String C2S_CHANNEL = "fugu:signshop_c2s";
    public static final byte[] S2C_MAGIC = {'F', 'S', 'S', '1'};
    public static final byte[] C2S_MAGIC = {'F', 'S', 'A', '1'};
    public static final int VERSION = 1;
    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;
    private static final int MAX_STRING_BYTES = 512;
    private static final int MAX_BROWSE = 40;
    private static final int MAX_MY_SHOPS = 60;
    private static final int MAX_SALES = 25;

    private static final int FLAG_OPEN = 1;
    private static final int FLAG_ADMIN = 1 << 1;
    private static final int FLAG_READ_ONLY = 1 << 2;
    private static final int FLAG_NOTICE_ERROR = 1 << 3;

    private SignShopProtocolCodec() {}

    public static byte[] encodeSnapshotS2C(SignShopSnapshot snap) throws IOException {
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
            out.writeInt(snap.page());
            out.writeInt(snap.totalPages());
            out.writeInt(snap.totalMatches());
            out.writeLong(snap.playerBalanceMinor());
            out.writeByte(snap.currencyScale());
            out.writeByte(snap.taxPercent());
            writeStr(out, snap.notice());
            writeStr(out, snap.selectedShopId());
            writeStr(out, snap.armedTradeShopId());

            int browseCount = Math.min(MAX_BROWSE, snap.browseEntries().size());
            out.writeShort(browseCount);
            for (int i = 0; i < browseCount; i++) {
                writeShopEntry(out, snap.browseEntries().get(i));
            }

            int myCount = Math.min(MAX_MY_SHOPS, snap.myShops().size());
            out.writeShort(myCount);
            for (int i = 0; i < myCount; i++) {
                writeShopEntry(out, snap.myShops().get(i));
            }

            DraftState draft = snap.draft();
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
                out.writeLong(draft.manualPriceMinor());
                out.writeLong(draft.oracleMinor());
                out.writeInt(draft.currentStock());
            }

            OwnerSalesSummary totals = snap.salesSummary();
            out.writeInt(totals.sellCount());
            out.writeLong(totals.sellNetMinor());
            out.writeInt(totals.buyCount());
            out.writeLong(totals.buyGrossMinor());

            int salesCount = Math.min(MAX_SALES, snap.recentSales().size());
            out.writeShort(salesCount);
            for (int i = 0; i < salesCount; i++) {
                SaleRow row = snap.recentSales().get(i);
                out.writeLong(row.timestampMs());
                writeStr(out, row.mode());
                writeStr(out, row.itemNameJa());
                out.writeInt(row.quantity());
                out.writeLong(row.grossMinor());
                out.writeLong(row.netMinor());
                out.writeLong(row.taxMinor());
                writeStr(out, row.actorName());
            }
        }
        byte[] encoded = baos.toByteArray();
        if (encoded.length > MAX_S2C_BYTES) {
            throw new IOException("SignShop S2C payload exceeds limit: " + encoded.length);
        }
        return encoded;
    }

    public static SignShopSnapshot decodeSnapshotS2C(byte[] raw) throws IOException {
        if (raw == null || raw.length < 6 || raw.length > MAX_S2C_BYTES) {
            throw new IOException("Invalid SignShop S2C payload size");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            expectMagic(in, S2C_MAGIC);
            int ver = in.readUnsignedByte();
            if (ver != VERSION) {
                throw new IOException("Unsupported SignShop S2C version: " + ver);
            }
            int flags = in.readUnsignedByte();
            boolean open = (flags & FLAG_OPEN) != 0;
            boolean isAdmin = (flags & FLAG_ADMIN) != 0;
            boolean readOnly = (flags & FLAG_READ_ONLY) != 0;
            boolean noticeError = (flags & FLAG_NOTICE_ERROR) != 0;
            String activeTab = readStr(in);
            String filterMode = readStr(in);
            String sortMode = readStr(in);
            String query = readStr(in);
            int page = in.readInt();
            int totalPages = in.readInt();
            int totalMatches = in.readInt();
            long playerBalance = in.readLong();
            int scale = in.readUnsignedByte();
            int taxPct = in.readUnsignedByte();
            String notice = readStr(in);
            String selectedShopId = readStr(in);
            String armedTradeShopId = readStr(in);

            int browseCount = in.readUnsignedShort();
            if (browseCount > MAX_BROWSE) {
                throw new IOException("SignShop browse count overflow: " + browseCount);
            }
            List<ShopEntry> browse = new ArrayList<>(browseCount);
            for (int i = 0; i < browseCount; i++) {
                browse.add(readShopEntry(in));
            }

            int myCount = in.readUnsignedShort();
            if (myCount > MAX_MY_SHOPS) {
                throw new IOException("SignShop myShops count overflow: " + myCount);
            }
            List<ShopEntry> myShops = new ArrayList<>(myCount);
            for (int i = 0; i < myCount; i++) {
                myShops.add(readShopEntry(in));
            }

            DraftState draft = null;
            if (in.readBoolean()) {
                boolean isCreate = in.readBoolean();
                String shopId = readStr(in);
                String worldName = readStr(in);
                int cx = in.readInt();
                int cy = in.readInt();
                int cz = in.readInt();
                String matKey = readStr(in);
                String itemName = readStr(in);
                String ench = readStr(in);
                boolean highRisk = in.readBoolean();
                String mode = readStr(in);
                String pricing = readStr(in);
                long manualMinor = in.readLong();
                long oracleMinor = in.readLong();
                int stock = in.readInt();
                draft =
                        new DraftState(
                                isCreate,
                                shopId,
                                worldName,
                                cx,
                                cy,
                                cz,
                                matKey,
                                itemName,
                                ench,
                                highRisk,
                                mode,
                                pricing,
                                manualMinor,
                                oracleMinor,
                                stock);
            }

            int sellCount = in.readInt();
            long sellNetMinor = in.readLong();
            int buyCount = in.readInt();
            long buyGrossMinor = in.readLong();
            OwnerSalesSummary totals =
                    new OwnerSalesSummary(sellCount, sellNetMinor, buyCount, buyGrossMinor);

            int salesCount = in.readUnsignedShort();
            if (salesCount > MAX_SALES) {
                throw new IOException("SignShop sales count overflow: " + salesCount);
            }
            List<SaleRow> sales = new ArrayList<>(salesCount);
            for (int i = 0; i < salesCount; i++) {
                long ts = in.readLong();
                String mode = readStr(in);
                String itemName = readStr(in);
                int qty = in.readInt();
                long gross = in.readLong();
                long net = in.readLong();
                long tax = in.readLong();
                String actor = readStr(in);
                sales.add(new SaleRow(ts, mode, itemName, qty, gross, net, tax, actor));
            }

            return new SignShopSnapshot(
                    open,
                    isAdmin,
                    readOnly,
                    activeTab,
                    filterMode,
                    sortMode,
                    query,
                    page,
                    totalPages,
                    totalMatches,
                    playerBalance,
                    scale,
                    taxPct,
                    notice,
                    noticeError,
                    selectedShopId,
                    armedTradeShopId,
                    browse,
                    myShops,
                    draft,
                    totals,
                    sales);
        }
    }

    public static byte[] encodeActionC2S(SignShopAction action) throws IOException {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("Invalid SignShopAction");
        }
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
        byte[] encoded = baos.toByteArray();
        if (encoded.length > MAX_C2S_BYTES) {
            throw new IOException("SignShop C2S payload exceeds limit: " + encoded.length);
        }
        return encoded;
    }

    public static SignShopAction decodeActionC2S(byte[] raw) throws IOException {
        if (raw == null || raw.length < 6 || raw.length > MAX_C2S_BYTES) {
            throw new IOException("Invalid SignShop C2S payload size");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            expectMagic(in, C2S_MAGIC);
            int ver = in.readUnsignedByte();
            if (ver != VERSION) {
                throw new IOException("Unsupported SignShop C2S version: " + ver);
            }
            String action = readStr(in);
            String tab = readStr(in);
            String filter = readStr(in);
            String sort = readStr(in);
            String query = readStr(in);
            int page = in.readInt();
            String shopId = readStr(in);
            int qty = in.readInt();
            String shopMode = readStr(in);
            String pricingMode = readStr(in);
            long priceMinor = in.readLong();
            String expectedTerms = readStr(in);
            boolean confirmed = in.readBoolean();
            String worldName = readStr(in);
            int cx = in.readInt();
            int cy = in.readInt();
            int cz = in.readInt();
            SignShopAction decoded =
                    new SignShopAction(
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
                throw new IOException("Decoded invalid SignShopAction: " + action);
            }
            return decoded;
        }
    }

    private static void writeShopEntry(DataOutputStream out, ShopEntry e) throws IOException {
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
        out.writeLong(e.unitPriceMinor());
        out.writeLong(e.oracleMinor());
        writeStr(out, e.priceSource());
        out.writeInt(e.stock());
        writeStr(out, e.worldName());
        out.writeInt(e.x());
        out.writeInt(e.y());
        out.writeInt(e.z());
        writeStr(out, e.termsToken());
    }

    private static ShopEntry readShopEntry(DataInputStream in) throws IOException {
        String shopId = readStr(in);
        String ownerName = readStr(in);
        int bits = in.readUnsignedByte();
        boolean owned = (bits & 1) != 0;
        boolean highRisk = (bits & (1 << 1)) != 0;
        boolean customMeta = (bits & (1 << 2)) != 0;
        String mode = readStr(in);
        String pricingMode = readStr(in);
        String materialKey = readStr(in);
        String itemNameJa = readStr(in);
        String enchSummary = readStr(in);
        long unitPriceMinor = in.readLong();
        long oracleMinor = in.readLong();
        String priceSource = readStr(in);
        int stock = in.readInt();
        String worldName = readStr(in);
        int x = in.readInt();
        int y = in.readInt();
        int z = in.readInt();
        String termsToken = readStr(in);
        return new ShopEntry(
                shopId,
                ownerName,
                owned,
                mode,
                pricingMode,
                materialKey,
                itemNameJa,
                enchSummary,
                highRisk,
                customMeta,
                unitPriceMinor,
                oracleMinor,
                priceSource,
                stock,
                worldName,
                x,
                y,
                z,
                termsToken);
    }

    private static void expectMagic(DataInputStream in, byte[] magic) throws IOException {
        for (byte b : magic) {
            if (in.readByte() != b) {
                throw new IOException("Bad SignShop magic header");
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
