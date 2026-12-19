package dev.fugu.minion;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * One file per minion sale batch (B-238 design §7.3, journal v2).
 *
 * <p>v2 lifecycle: {@code PREPARING} (durable before any removal, {@code save_proof_id=NONE}) →
 * {@code REMOVED_UNVERIFIED} (items taken, disk proof pending) → {@code REMOVED_CONFIRMED} (disk
 * read-back proof id persisted) → {@code PAID_PENDING_CLEANUP} (Core committed; trade log / owner
 * book cleanup pending) → file deleted only when save proof, Core verdict, trade log and owner
 * book all match. Any contradiction is persisted as {@code QUARANTINED} with a reason code and is
 * never auto-driven again. Legacy v1 {@code REMOVED} files (no disk proof) are converted to
 * {@code QUARANTINED} with reason {@code LEGACY_V1_UNPROVEN} on load and rewritten in v2 form.
 */
public final class SellJournal {
    private static final String PREFIX = "minion-sell-";
    public static final String NO_PROOF = "NONE";
    public static final String REASON_NONE = "NONE";

    private final Path dir;
    private final Logger logger;

    public SellJournal(Path dir, Logger logger) {
        this.dir = dir;
        this.logger = logger;
    }

    /** Durable lifecycle states of one batch (design §7.3). */
    public enum State {
        PREPARING,
        REMOVED_UNVERIFIED,
        REMOVED_CONFIRMED,
        PAID_PENDING_CLEANUP,
        QUARANTINED
    }

    public record Sale(String targetId, int quantity, long amountMinor) {}

    /**
     * Per-slot evidence recorded before removal: the chest slot, material and count taken, the
     * canonical fingerprint before removal, and the predicted fingerprint after removal ({@code
     * null} until predicted). Fingerprints are {@code CanonicalSlotFingerprint} hex values.
     */
    public record SlotEvidence(
            int slot, String materialKey, int count, String beforeFingerprintSha256,
            String afterFingerprintSha256OrNull) {}

    public record Pending(
            String operationId,
            UUID owner,
            String dayKey,
            long amountMinor,
            String currencyId,
            List<Sale> sales,
            State state,
            String saveProofId,
            String worldName,
            int chunkX,
            int chunkZ,
            String chestPos,
            List<SlotEvidence> slots,
            String reasonCode) {
        public Pending {
            sales = sales == null ? List.of() : List.copyOf(sales);
            slots = slots == null ? List.of() : List.copyOf(slots);
            state = state == null ? State.PREPARING : state;
            saveProofId = saveProofId == null || saveProofId.isBlank() ? NO_PROOF : saveProofId;
            worldName = worldName == null ? "" : worldName;
            chestPos = chestPos == null ? "" : chestPos;
            reasonCode = reasonCode == null || reasonCode.isBlank() ? REASON_NONE : reasonCode;
        }

        public Pending(
                String operationId, UUID owner, String dayKey, long amountMinor, String currencyId,
                List<Sale> sales) {
            this(
                    operationId, owner, dayKey, amountMinor, currencyId, sales,
                    State.PREPARING, NO_PROOF, "", 0, 0, "", List.of(), REASON_NONE);
        }

        public Pending(String operationId, UUID owner, String dayKey, long amountMinor, String currencyId) {
            this(operationId, owner, dayKey, amountMinor, currencyId, List.of());
        }

        /** Copy in a new lifecycle state, keeping the persisted save proof unless replaced. */
        public Pending withState(State newState, String newSaveProofId, String newReasonCode) {
            return new Pending(
                    operationId, owner, dayKey, amountMinor, currencyId, sales,
                    newState, newSaveProofId, worldName, chunkX, chunkZ, chestPos, slots, newReasonCode);
        }

        public Pending withState(State newState, String newReasonCode) {
            return withState(newState, saveProofId, newReasonCode);
        }

        /** Before-removal fingerprints by slot, derived from the persisted slot evidence. */
        public Map<Integer, String> beforeSlotFingerprints() {
            Map<Integer, String> out = new LinkedHashMap<>();
            for (SlotEvidence slot : slots) {
                out.put(slot.slot(), slot.beforeFingerprintSha256());
            }
            return out;
        }

        /** Predicted after-removal fingerprints by slot (slots without one are omitted). */
        public Map<Integer, String> afterSlotFingerprints() {
            Map<Integer, String> out = new LinkedHashMap<>();
            for (SlotEvidence slot : slots) {
                if (slot.afterFingerprintSha256OrNull() != null
                        && !slot.afterFingerprintSha256OrNull().isBlank()) {
                    out.put(slot.slot(), slot.afterFingerprintSha256OrNull());
                }
            }
            return out;
        }

        public boolean hasConfirmedProof() {
            return isSaveProofId(saveProofId);
        }
    }

    /**
     * Durably writes (upserts) one journal entry: fsynced temp file + atomic rename, so a state
     * transition is either fully visible after a crash or not at all.
     */
    public boolean write(Pending pending) {
        if (!valid(pending)) {
            return false;
        }
        Path file = file(pending.operationId());
        if (file == null) {
            return false;
        }
        Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
        try {
            Files.createDirectories(dir);
            try (BufferedWriter writer = Files.newBufferedWriter(tmp)) {
                writer.write("v2");
                writer.newLine();
                writer.write(pending.state().name());
                writer.newLine();
                writer.write("save_proof_id=" + pending.saveProofId());
                writer.newLine();
                writer.write("reason=" + pending.reasonCode());
                writer.newLine();
                writer.write("world=" + pending.worldName());
                writer.newLine();
                writer.write("chunk=" + pending.chunkX() + "," + pending.chunkZ());
                writer.newLine();
                writer.write("chest=" + pending.chestPos());
                writer.newLine();
                writer.write("op=" + pending.operationId());
                writer.newLine();
                writer.write("owner=" + pending.owner().toString());
                writer.newLine();
                writer.write("day=" + pending.dayKey());
                writer.newLine();
                writer.write("amount=" + pending.amountMinor());
                writer.newLine();
                writer.write("currency=" + pending.currencyId());
                writer.newLine();
                for (SlotEvidence slot : pending.slots()) {
                    writer.write(
                            "slot_fp "
                                    + slot.slot()
                                    + " "
                                    + slot.materialKey()
                                    + " "
                                    + slot.count()
                                    + " "
                                    + slot.beforeFingerprintSha256()
                                    + " "
                                    + (slot.afterFingerprintSha256OrNull() == null
                                            ? NO_PROOF
                                            : slot.afterFingerprintSha256OrNull()));
                    writer.newLine();
                }
                for (Sale sale : pending.sales()) {
                    writer.write("sale " + sale.targetId() + " " + sale.quantity() + " " + sale.amountMinor());
                    writer.newLine();
                }
            }
            syncFile(tmp);
            move(tmp, file);
            syncDir();
            return true;
        } catch (IOException ex) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // The caller keeps the batch unpaid/quarantined.
            }
            logger.warning("minion sell journal write failed op=" + pending.operationId());
            return false;
        }
    }

    /** Persists the QUARANTINED transition for one entry (best effort; evidence stays on disk). */
    public boolean markQuarantined(Pending pending, String reasonCode) {
        if (pending == null) {
            return false;
        }
        return write(pending.withState(State.QUARANTINED, reasonCode));
    }

    public List<Pending> load() {
        ArrayList<Pending> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        ArrayList<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.txt")) {
            for (Path file : stream) {
                files.add(file);
            }
        } catch (IOException ex) {
            logger.warning("minion sell journal unreadable");
            return out;
        }
        for (Path file : files) {
            Pending pending = read(file);
            if (pending != null) {
                out.add(pending);
            }
        }
        return out;
    }

    public void delete(String operationId) {
        Path file = file(operationId);
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
            syncDir();
        } catch (IOException ex) {
            logger.warning("minion sell journal delete failed op=" + operationId);
        }
    }

    private Pending read(Path file) {
        try {
            List<String> lines = Files.readAllLines(file);
            if (lines.size() < 2) {
                logger.warning("minion sell journal skipped " + file.getFileName());
                return null;
            }
            String version = lines.get(0).trim();
            if ("v1".equals(version)) {
                return readLegacyV1(file, lines);
            }
            if (!"v2".equals(version)) {
                logger.warning("minion sell journal skipped " + file.getFileName());
                return null;
            }
            return readV2(file, lines);
        } catch (IOException | RuntimeException ex) {
            logger.warning("minion sell journal skipped " + file.getFileName());
            return null;
        }
    }

    /**
     * Legacy v1 entries were written after removal with no disk save proof, so they can never be
     * trusted as paid: quarantine them durably (v2 rewrite) and never drive them again.
     */
    private Pending readLegacyV1(Path file, List<String> lines) {
        if (lines.size() < 7 || !"REMOVED".equals(lines.get(1).trim())) {
            logger.warning("minion sell journal skipped " + file.getFileName());
            return null;
        }
        String op = lines.get(2).trim();
        UUID owner = UUID.fromString(lines.get(3).trim());
        String day = lines.get(4).trim();
        long amount = Long.parseLong(lines.get(5).trim());
        String currency = lines.get(6).trim();
        ArrayList<Sale> sales = new ArrayList<>();
        for (int i = 7; i < lines.size(); i++) {
            Sale sale = sale(lines.get(i));
            if (sale == null) {
                logger.warning("minion sell journal skipped " + file.getFileName());
                return null;
            }
            sales.add(sale);
        }
        Pending quarantined =
                new Pending(
                        op, owner, day, amount, currency, sales,
                        State.QUARANTINED, NO_PROOF, "", 0, 0, "", List.of(), "LEGACY_V1_UNPROVEN");
        if (!valid(quarantined) || !file.getFileName().toString().equals(op + ".txt")) {
            logger.warning("minion sell journal skipped " + file.getFileName());
            return null;
        }
        logger.warning(
                "minion sell journal legacy v1 entry quarantined (no save proof) op=" + op);
        if (!write(quarantined)) {
            logger.warning("minion sell journal legacy quarantine rewrite failed op=" + op);
        }
        return quarantined;
    }

    private Pending readV2(Path file, List<String> lines) {
        State state;
        try {
            state = State.valueOf(lines.get(1).trim());
        } catch (IllegalArgumentException ex) {
            logger.warning("minion sell journal skipped " + file.getFileName());
            return null;
        }
        String proofId = NO_PROOF;
        String reason = REASON_NONE;
        String world = "";
        String chest = "";
        int chunkX = 0;
        int chunkZ = 0;
        String op = null;
        UUID owner = null;
        String day = null;
        long amount = -1L;
        String currency = null;
        ArrayList<SlotEvidence> slots = new ArrayList<>();
        ArrayList<Sale> sales = new ArrayList<>();
        for (int i = 2; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("slot_fp ")) {
                SlotEvidence evidence = slotEvidence(line);
                if (evidence == null) {
                    logger.warning("minion sell journal skipped " + file.getFileName());
                    return null;
                }
                slots.add(evidence);
            } else if (line.startsWith("sale ")) {
                Sale sale = sale(line);
                if (sale == null) {
                    logger.warning("minion sell journal skipped " + file.getFileName());
                    return null;
                }
                sales.add(sale);
            } else if (line.startsWith("save_proof_id=")) {
                proofId = line.substring("save_proof_id=".length()).trim();
            } else if (line.startsWith("reason=")) {
                reason = line.substring("reason=".length()).trim();
            } else if (line.startsWith("world=")) {
                world = line.substring("world=".length());
            } else if (line.startsWith("chunk=")) {
                String[] parts = line.substring("chunk=".length()).split(",", -1);
                if (parts.length != 2) {
                    logger.warning("minion sell journal skipped " + file.getFileName());
                    return null;
                }
                chunkX = Integer.parseInt(parts[0].trim());
                chunkZ = Integer.parseInt(parts[1].trim());
            } else if (line.startsWith("chest=")) {
                chest = line.substring("chest=".length()).trim();
            } else if (line.startsWith("op=")) {
                op = line.substring("op=".length()).trim();
            } else if (line.startsWith("owner=")) {
                owner = UUID.fromString(line.substring("owner=".length()).trim());
            } else if (line.startsWith("day=")) {
                day = line.substring("day=".length()).trim();
            } else if (line.startsWith("amount=")) {
                amount = Long.parseLong(line.substring("amount=".length()).trim());
            } else if (line.startsWith("currency=")) {
                currency = line.substring("currency=".length()).trim();
            } else {
                logger.warning("minion sell journal skipped " + file.getFileName());
                return null;
            }
        }
        Pending pending =
                new Pending(
                        op, owner, day, amount, currency, sales,
                        state, proofId, world, chunkX, chunkZ, chest, slots, reason);
        if (!valid(pending) || !file.getFileName().toString().equals(op + ".txt")) {
            logger.warning("minion sell journal skipped " + file.getFileName());
            return null;
        }
        return pending;
    }

    private Path file(String operationId) {
        if (!operationId(operationId)) {
            return null;
        }
        Path file = dir.resolve(operationId + ".txt").normalize();
        if (!file.startsWith(dir.normalize())) {
            return null;
        }
        return file;
    }

    private static Sale sale(String line) {
        if (line == null) {
            return null;
        }
        String[] parts = line.trim().split(" ");
        if (parts.length != 4 || !"sale".equals(parts[0]) || parts[1].isBlank() || parts[1].indexOf(' ') >= 0) {
            return null;
        }
        try {
            int qty = Integer.parseInt(parts[2]);
            long minor = Long.parseLong(parts[3]);
            if (qty < 1 || minor < 0L) {
                return null;
            }
            return new Sale(parts[1], qty, minor);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static SlotEvidence slotEvidence(String line) {
        String[] parts = line.trim().split(" ");
        if (parts.length != 6 || !"slot_fp".equals(parts[0])) {
            return null;
        }
        try {
            int slot = Integer.parseInt(parts[1]);
            String material = parts[2];
            int count = Integer.parseInt(parts[3]);
            String before = parts[4];
            String after = NO_PROOF.equals(parts[5]) ? null : parts[5];
            if (slot < 0 || material.isBlank() || count < 1 || !isFingerprintHex(before)) {
                return null;
            }
            if (after != null && !isFingerprintHex(after)) {
                return null;
            }
            return new SlotEvidence(slot, material, count, before, after);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static boolean valid(Pending pending) {
        if (pending == null
                || !operationId(pending.operationId())
                || pending.owner() == null
                || pending.dayKey() == null
                || !pending.dayKey().matches("\\d{4}-\\d{2}-\\d{2}")
                || pending.amountMinor() <= 0L
                || pending.currencyId() == null
                || pending.currencyId().isBlank()
                || pending.currencyId().contains(" ")
                || pending.state() == null) {
            return false;
        }
        // Save-proof consistency: only disk-confirmed states may carry a proof id.
        switch (pending.state()) {
            case PREPARING, REMOVED_UNVERIFIED -> {
                if (!NO_PROOF.equals(pending.saveProofId())) {
                    return false;
                }
            }
            case REMOVED_CONFIRMED, PAID_PENDING_CLEANUP -> {
                if (!isSaveProofId(pending.saveProofId())) {
                    return false;
                }
            }
            case QUARANTINED -> {
                if (!NO_PROOF.equals(pending.saveProofId()) && !isSaveProofId(pending.saveProofId())) {
                    return false;
                }
            }
        }
        if (!pending.reasonCode().matches("[A-Z0-9_]{1,64}")) {
            return false;
        }
        // Chest binding, when present, must be self-consistent (chunk derives from chest block).
        boolean hasWorld = !pending.worldName().isBlank();
        boolean hasChest = !pending.chestPos().isBlank();
        if (hasWorld != hasChest) {
            return false;
        }
        if (hasChest) {
            int[] pos = parseChestPos(pending.chestPos());
            if (pos == null
                    || (pos[0] >> 4) != pending.chunkX()
                    || (pos[2] >> 4) != pending.chunkZ()
                    || pending.worldName().contains(" ")
                    || pending.worldName().contains("\n")) {
                return false;
            }
        }
        java.util.HashSet<Integer> seenSlots = new java.util.HashSet<>();
        for (SlotEvidence slot : pending.slots()) {
            if (slot == null
                    || slot.slot() < 0
                    || !seenSlots.add(slot.slot())
                    || slot.materialKey() == null
                    || slot.materialKey().isBlank()
                    || slot.materialKey().contains(" ")
                    || slot.count() < 1
                    || !isFingerprintHex(slot.beforeFingerprintSha256())
                    || (slot.afterFingerprintSha256OrNull() != null
                            && !isFingerprintHex(slot.afterFingerprintSha256OrNull()))) {
                return false;
            }
        }
        for (Sale sale : pending.sales()) {
            if (sale == null
                    || sale.targetId() == null
                    || sale.targetId().isBlank()
                    || sale.targetId().contains(" ")
                    || sale.quantity() < 1
                    || sale.amountMinor() < 0L) {
                return false;
            }
        }
        return true;
    }

    static boolean operationId(String value) {
        return value != null && value.matches(PREFIX + "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    }

    /** A confirmed {@code save_proof_id} is a SHA-256 hex digest (design §7.3). */
    public static boolean isSaveProofId(String value) {
        return value != null && value.matches("[0-9a-fA-F]{64}");
    }

    static boolean isFingerprintHex(String value) {
        return isSaveProofId(value);
    }

    static int[] parseChestPos(String chestPos) {
        if (chestPos == null) {
            return null;
        }
        String[] parts = chestPos.split(",", -1);
        if (parts.length != 3) {
            return null;
        }
        try {
            return new int[] {
                Integer.parseInt(parts[0].trim()),
                Integer.parseInt(parts[1].trim()),
                Integer.parseInt(parts[2].trim())
            };
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static void move(Path tmp, Path file) throws IOException {
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void syncFile(Path file) {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        } catch (IOException ex) {
            logger.warning("minion sell journal fsync failed " + file.getFileName());
        }
    }

    private void syncDir() {
        // Directory fsync is unsupported on some platforms (e.g. Windows); file fsync + atomic
        // rename is the portable durability floor here.
        try (FileChannel channel = FileChannel.open(dir, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | RuntimeException ignored) {
            // Best effort only.
        }
    }
}
