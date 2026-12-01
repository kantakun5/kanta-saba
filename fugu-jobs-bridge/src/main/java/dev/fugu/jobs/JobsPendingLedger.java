package dev.fugu.jobs;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Durable atomic pending ledger for failed Jobs payouts (BUG-045) and incomplete progressive tax
 * legs (BUG-046). Each entry retains its original idempotency keys so retries converge cleanly.
 */
final class JobsPendingLedger {
    record PendingPay(
            String id,
            UUID playerId,
            String name,
            long minor,
            String idemKey,
            String taxBaseKey) {}

    record PendingTax(
            String id,
            UUID playerId,
            String name,
            long treasuryMinor,
            long burnMinor,
            String treasuryIdemKey,
            String burnIdemKey,
            boolean treasuryDone,
            boolean burnDone) {
        boolean complete() {
            return (treasuryMinor <= 0L || treasuryDone) && (burnMinor <= 0L || burnDone);
        }
    }

    private final File file;
    private final Logger logger;
    private final Map<String, PendingPay> pays = new LinkedHashMap<>();
    private final Map<String, PendingTax> taxes = new LinkedHashMap<>();

    JobsPendingLedger(File file, Logger logger) {
        this.file = file;
        this.logger = logger;
        load();
    }

    synchronized boolean savePay(PendingPay pay) {
        if (pay == null || pay.id() == null || pay.minor() <= 0L) {
            return false;
        }
        pays.put(pay.id(), pay);
        return save();
    }

    synchronized void removePay(String id) {
        if (id != null && pays.remove(id) != null) {
            save();
        }
    }

    synchronized List<PendingPay> listPays() {
        return List.copyOf(pays.values());
    }

    /**
     * BUG-046: replaces the gross {@code PAY} row with the unfinished {@code TAX} row in a single
     * atomic file replace, so a crash between the gross grant and the first tax leg still has a
     * durable record of the tax that must be collected. Memory is authoritative: when the replace
     * fails the in-memory maps already hold the transition and the next successful {@link #save()}
     * (from a tax leg, {@code stop()}, or a retry) persists it.
     */
    synchronized boolean transitionPayToTax(String payId, PendingTax tax) {
        if (payId != null) {
            pays.remove(payId);
        }
        if (tax != null && tax.id() != null) {
            if (tax.complete()) {
                taxes.remove(tax.id());
            } else {
                taxes.put(tax.id(), tax);
            }
        }
        return save();
    }

    synchronized boolean saveTax(PendingTax tax) {
        if (tax == null || tax.id() == null) {
            return false;
        }
        if (tax.complete()) {
            if (taxes.remove(tax.id()) == null) {
                return true;
            }
            // Report the atomic write result so a failed deletion is retried, never reported as done.
            return save();
        }
        taxes.put(tax.id(), tax);
        return save();
    }

    synchronized void removeTax(String id) {
        if (id != null && taxes.remove(id) != null) {
            save();
        }
    }

    synchronized List<PendingTax> listTaxes() {
        return List.copyOf(taxes.values());
    }

    private synchronized void load() {
        if (file == null || !file.exists()) {
            return;
        }
        try {
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            for (String raw : lines) {
                String line = raw.trim();
                if (line.isEmpty() || "v1".equals(line)) {
                    continue;
                }
                String[] p = line.split("\\|", -1);
                try {
                    if ("PAY".equals(p[0]) && p.length == 7) {
                        String id = p[1];
                        UUID playerId = UUID.fromString(p[2]);
                        String name = decodeText(p[3]);
                        long minor = Long.parseLong(p[4]);
                        String idemKey = decodeText(p[5]);
                        String taxBaseKey = decodeText(p[6]);
                        if (minor > 0L && !idemKey.isBlank()) {
                            pays.put(id, new PendingPay(id, playerId, name, minor, idemKey, taxBaseKey));
                        }
                    } else if ("TAX".equals(p[0]) && p.length == 10) {
                        String id = p[1];
                        UUID playerId = UUID.fromString(p[2]);
                        String name = decodeText(p[3]);
                        long treasury = Long.parseLong(p[4]);
                        long burn = Long.parseLong(p[5]);
                        String treasuryIdem = decodeText(p[6]);
                        String burnIdem = decodeText(p[7]);
                        boolean treasuryDone = Boolean.parseBoolean(p[8]);
                        boolean burnDone = Boolean.parseBoolean(p[9]);
                        PendingTax tax =
                                new PendingTax(
                                        id,
                                        playerId,
                                        name,
                                        treasury,
                                        burn,
                                        treasuryIdem,
                                        burnIdem,
                                        treasuryDone,
                                        burnDone);
                        if (!tax.complete()) {
                            taxes.put(id, tax);
                        }
                    }
                } catch (RuntimeException ex) {
                    logger.log(Level.WARNING, "jobs-pending row skipped: " + line, ex);
                }
            }
        } catch (IOException ex) {
            logger.log(Level.WARNING, "jobs-pending load failed", ex);
        }
    }

    private boolean save() {
        if (file == null) {
            return false;
        }
        try {
            Path target = file.toPath();
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
            try (BufferedWriter writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                writer.write("v1");
                writer.newLine();
                for (PendingPay pay : pays.values()) {
                    writer.write(
                            "PAY|"
                                    + pay.id()
                                    + "|"
                                    + pay.playerId()
                                    + "|"
                                    + encodeText(pay.name())
                                    + "|"
                                    + pay.minor()
                                    + "|"
                                    + encodeText(pay.idemKey())
                                    + "|"
                                    + encodeText(pay.taxBaseKey()));
                    writer.newLine();
                }
                for (PendingTax tax : taxes.values()) {
                    writer.write(
                            "TAX|"
                                    + tax.id()
                                    + "|"
                                    + tax.playerId()
                                    + "|"
                                    + encodeText(tax.name())
                                    + "|"
                                    + tax.treasuryMinor()
                                    + "|"
                                    + tax.burnMinor()
                                    + "|"
                                    + encodeText(tax.treasuryIdemKey())
                                    + "|"
                                    + encodeText(tax.burnIdemKey())
                                    + "|"
                                    + tax.treasuryDone()
                                    + "|"
                                    + tax.burnDone());
                    writer.newLine();
                }
            }
            try {
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "jobs-pending save failed", ex);
            return false;
        }
    }

    private static String encodeText(String value) {
        if (value == null) {
            return "";
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodeText(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return "";
        }
        return new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
    }
}
