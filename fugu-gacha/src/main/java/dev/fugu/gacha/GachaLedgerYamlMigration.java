package dev.fugu.gacha;

import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

/**
 * Lane A1 legacy-YAML probe + migration callback (design contract 1.3). Priority rule 1: any
 * corrupted/incomplete file fails the whole migration without touching the YAML files. Priority
 * rule 2: structurally valid legacy sessions migrate as {@code LEGACY_CLASSIC} locked sessions.
 * Casino pending rows map to ATTACHED holds with the unclassified remainder kept separate.
 */
public final class GachaLedgerYamlMigration {
    private final Logger logger;

    public GachaLedgerYamlMigration(Logger logger) {
        this.logger = logger == null ? Logger.getLogger("dev.fugu.gacha.migration") : logger;
    }

    public GachaLedgerDb.YamlProbe probe(Path pluginDir) {
        return () -> {
            Map<String, String> sha = GachaLedgerTransitionManifest.sha256OfLegacyYamlFiles(pluginDir);
            Set<String> passed = new HashSet<>();
            for (String name : sha.keySet()) {
                if (passesPriority1(pluginDir.resolve(name).toFile())) {
                    passed.add(name);
                }
            }
            return new GachaLedgerDb.YamlSnapshot(sha, passed);
        };
    }

    public GachaLedgerDb.YamlMigrationCallback callback() {
        return (conn, pluginDir, snapshot) -> migrate(conn, pluginDir);
    }

    boolean passesPriority1(File file) {
        String name = file.getName();
        String reason;
        try {
            YamlConfiguration yaml = loadStrict(file);
            reason =
                    switch (name) {
                        case "pity.yml" -> checkPity(yaml);
                        case "pending-prizes.yml" -> checkPending(yaml);
                        case "sessions.yml" -> checkSessions(yaml);
                        case "chest-claims.yml" -> checkChestClaims(yaml);
                        case "ticket-shop.yml" -> checkTicketShop(yaml);
                        case "gokujo-wins.yml" -> checkGokujo(yaml);
                        case "casino-wagers.yml" -> checkCasinoWagers(file);
                        default -> "unknown legacy YAML file";
                    };
        } catch (RuntimeException ex) {
            reason = "load failed: " + ex.getMessage();
        }
        if (reason != null) {
            logger.warning(
                    "legacy YAML priority rule 1 failed: file=" + name + " reason=" + reason);
            return false;
        }
        return true;
    }

    private static YamlConfiguration loadStrict(File file) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (Exception ex) {
            throw new IllegalStateException("yaml load failed: " + file, ex);
        }
        return yaml;
    }

    private static boolean isUuid(String raw) {
        try {
            UUID.fromString(raw);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * A zero-key section is a Bukkit {@code set(path, null)} husk (e.g. {@code <uuid>: {}} left
     * behind after every pending prize was delivered). It carries no records, so it is treated as
     * absent; any non-empty section is still validated strictly below.
     */
    private static boolean isEmptyContainer(ConfigurationSection parent, String key) {
        ConfigurationSection sec = parent.getConfigurationSection(key);
        if (sec != null) {
            return sec.getKeys(false).isEmpty();
        }
        Object raw = parent.get(key);
        return raw instanceof Map<?, ?> map && map.isEmpty();
    }

    private static boolean isIntKey(String raw) {
        try {
            Integer.parseInt(raw);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static String checkPity(YamlConfiguration yaml) {
        for (String player : yaml.getKeys(false)) {
            if (!isUuid(player)) return "key '" + player + "' is not a UUID";
            ConfigurationSection sec = yaml.getConfigurationSection(player);
            if (sec == null) {
                if (isEmptyContainer(yaml, player)) continue;
                return "player '" + player + "' is not a section";
            }
            for (String rarity : sec.getKeys(false)) {
                if (GachaTicketItems.Rarity.parse(rarity).isEmpty()) {
                    return "player '" + player + "' has unknown rarity '" + rarity + "'";
                }
                Object v = sec.get(rarity);
                if (!(v instanceof Number n) || n.longValue() < 0L) {
                    return "streak '" + player + "." + rarity + "' is not a non-negative number";
                }
            }
        }
        return null;
    }

    private static String checkPending(YamlConfiguration yaml) {
        for (String player : yaml.getKeys(false)) {
            if (!isUuid(player)) return "key '" + player + "' is not a UUID";
            // Legacy GachaPendingStore.deliver() sets "<uuid>.items" to null once every prize
            // was claimed, leaving "<uuid>: {}" behind: zero pending prizes, not corruption.
            if (isEmptyContainer(yaml, player)) continue;
            ConfigurationSection sec = yaml.getConfigurationSection(player);
            if (sec == null) return "player '" + player + "' is not a section";
            for (String key : sec.getKeys(false)) {
                if (!key.equals("items")) {
                    return "player '" + player + "' has unexpected key '" + key + "'";
                }
            }
            List<?> items = yaml.getList(player + ".items");
            if (items == null) return "player '" + player + "' has no items list";
            for (Object o : items) {
                if (!(o instanceof ItemStack stack)
                        || stack.getType().isAir()
                        || stack.getAmount() < 1) {
                    return "pending item for player '" + player + "' is not a valid ItemStack";
                }
            }
        }
        return null;
    }

    private static String checkSessions(YamlConfiguration yaml) {
        for (String player : yaml.getKeys(false)) {
            if (!isUuid(player)) return "key '" + player + "' is not a UUID";
            ConfigurationSection sec = yaml.getConfigurationSection(player);
            if (sec == null) {
                if (isEmptyContainer(yaml, player)) continue;
                return "player '" + player + "' is not a section";
            }
            if (sec.getKeys(false).isEmpty()) continue; // "{}" husk: no session recorded
            if (GachaTicketItems.Rarity.parse(sec.getString("ticketRarity")).isEmpty()) {
                return "session for player '" + player + "' has missing/invalid ticketRarity";
            }
            if (!(sec.get("prize") instanceof ItemStack prize) || prize.getType().isAir()) {
                return "session for player '" + player + "' has missing/invalid prize";
            }
            if (sec.getInt("level", 0) < 1) {
                return "session for player '" + player + "' has invalid level";
            }
            if (sec.getLong("createdAtMs", 0L) <= 0L) {
                return "session for player '" + player + "' has invalid createdAtMs";
            }
        }
        return null;
    }

    private static String checkChestClaims(YamlConfiguration yaml) {
        for (String top : yaml.getKeys(false)) {
            if (top.equals("claims")) {
                ConfigurationSection claims = yaml.getConfigurationSection("claims");
                if (claims == null) {
                    if (isEmptyContainer(yaml, "claims")) continue;
                    return "'claims' is not a section";
                }
                for (String key : claims.getKeys(false)) {
                    if (parseChestClaimKey(key) == null) {
                        return "flat claims key '" + key + "' is malformed";
                    }
                    if (!claims.isBoolean(key)) {
                        return "flat claim '" + key + "' is not boolean";
                    }
                }
                continue;
            }
            // Legacy nested form: <playerUuid>.<worldUuid>.<x>.<y>.<z>: <boolean>
            if (!isUuid(top)) {
                return "top-level key '" + top + "' is neither 'claims' nor a player UUID";
            }
            ConfigurationSection playerSec = yaml.getConfigurationSection(top);
            if (playerSec == null) {
                if (isEmptyContainer(yaml, top)) continue;
                return "player '" + top + "' is not a section";
            }
            String reason = checkNestedChestClaims(playerSec, top);
            if (reason != null) return reason;
        }
        return null;
    }

    private static String checkNestedChestClaims(ConfigurationSection playerSec, String player) {
        for (String world : playerSec.getKeys(false)) {
            if (!isUuid(world)) {
                return "nested claim world key '" + world + "' for player '" + player
                        + "' is not a UUID";
            }
            ConfigurationSection worldSec = playerSec.getConfigurationSection(world);
            if (worldSec == null) {
                return "nested claim world '" + world + "' for player '" + player
                        + "' is not a section";
            }
            for (String x : worldSec.getKeys(false)) {
                if (!isIntKey(x)) {
                    return "nested claim x '" + x + "' for player '" + player
                            + "' is not an integer";
                }
                ConfigurationSection xSec = worldSec.getConfigurationSection(x);
                if (xSec == null) {
                    return "nested claim x '" + x + "' for player '" + player
                            + "' is not a section";
                }
                for (String y : xSec.getKeys(false)) {
                    if (!isIntKey(y)) {
                        return "nested claim y '" + y + "' for player '" + player
                                + "' is not an integer";
                    }
                    ConfigurationSection ySec = xSec.getConfigurationSection(y);
                    if (ySec == null) {
                        return "nested claim y '" + y + "' for player '" + player
                                + "' is not a section";
                    }
                    for (String z : ySec.getKeys(false)) {
                        if (!isIntKey(z)) {
                            return "nested claim z '" + z + "' for player '" + player
                                    + "' is not an integer";
                        }
                        if (!ySec.isBoolean(z)) {
                            return "nested claim '" + player + "." + world + "." + x + "." + y
                                    + "." + z + "' is not boolean";
                        }
                    }
                }
            }
        }
        return null;
    }

    static String[] parseChestClaimKey(String key) {
        // <playerUuid>_<worldUuid>_<x>_<y>_<z>
        String[] parts = key.split("_");
        if (parts.length != 6) {
            // player/world uuids contain '-' not '_', so exactly 2 + 3 numeric parts expected:
            // uuid(1) + uuid(1) + x + y + z = 5 underscore-separated groups when uuids use '-'.
            // Splitting above yields 5; handle both defensively.
            parts = key.split("_", -1);
            if (parts.length != 5) return null;
        }
        try {
            UUID.fromString(parts[0]);
            UUID.fromString(parts[1]);
            Integer.parseInt(parts[2]);
            Integer.parseInt(parts[3]);
            Integer.parseInt(parts[4]);
        } catch (RuntimeException ex) {
            return null;
        }
        return parts;
    }

    private static String checkTicketShop(YamlConfiguration yaml) {
        for (String player : yaml.getKeys(false)) {
            if (!isUuid(player)) return "key '" + player + "' is not a UUID";
            ConfigurationSection sec = yaml.getConfigurationSection(player);
            if (sec == null) {
                if (isEmptyContainer(yaml, player)) continue;
                return "player '" + player + "' is not a section";
            }
            for (String period : sec.getKeys(false)) {
                Object v = sec.get(period);
                if (!(v instanceof Number n) || n.longValue() < 0L) {
                    return "bought count '" + player + "." + period
                            + "' is not a non-negative number";
                }
            }
        }
        return null;
    }

    private static String checkGokujo(YamlConfiguration yaml) {
        ConfigurationSection claims = yaml.getConfigurationSection("claims");
        if (claims == null) {
            if (yaml.getKeys(false).isEmpty() || isEmptyContainer(yaml, "claims")) return null;
            return "'claims' section missing or not a section";
        }
        for (String claimId : claims.getKeys(false)) {
            ConfigurationSection sec = claims.getConfigurationSection(claimId);
            if (sec == null) {
                if (isEmptyContainer(claims, claimId)) continue;
                return "claim '" + claimId + "' is not a section";
            }
            if (sec.getKeys(false).isEmpty()) continue; // "{}" husk: no claim recorded
            if (!isUuid(sec.getString("playerId"))) {
                return "claim '" + claimId + "' has missing/invalid playerId";
            }
            String prizeId = sec.getString("prizeId");
            String label = sec.getString("prizeLabel");
            if (prizeId == null || prizeId.isBlank() || label == null || label.isBlank()) {
                return "claim '" + claimId + "' has missing prizeId/prizeLabel";
            }
            if (sec.getLong("createdAtMs", 0L) <= 0L) {
                return "claim '" + claimId + "' has invalid createdAtMs";
            }
        }
        return null;
    }

    private String checkCasinoWagers(File file) {
        try {
            CasinoWagerBook.load(file, logger);
            return null;
        } catch (RuntimeException ex) {
            return ex.getMessage() == null ? ex.toString() : ex.getMessage();
        }
    }

    // ---- migration (single caller TX) ----

    void migrate(Connection conn, Path pluginDir) throws SQLException {
        long now = System.currentTimeMillis();
        migratePity(conn, pluginDir.resolve("pity.yml").toFile(), now);
        migratePending(conn, pluginDir.resolve("pending-prizes.yml").toFile(), now);
        migrateSessions(conn, pluginDir.resolve("sessions.yml").toFile(), now);
        migrateChestClaims(conn, pluginDir.resolve("chest-claims.yml").toFile(), now);
        migrateTicketShop(conn, pluginDir.resolve("ticket-shop.yml").toFile(), now);
        migrateGokujo(conn, pluginDir.resolve("gokujo-wins.yml").toFile(), now);
        migrateCasinoWagers(conn, pluginDir.resolve("casino-wagers.yml").toFile(), now);
    }

    private static YamlConfiguration loadIfPresent(File file) {
        if (!file.isFile()) {
            return null;
        }
        return loadStrict(file);
    }

    private void migratePity(Connection conn, File file, long now) throws SQLException {
        YamlConfiguration yaml = loadIfPresent(file);
        if (yaml == null) return;
        for (String player : yaml.getKeys(false)) {
            ConfigurationSection sec = yaml.getConfigurationSection(player);
            if (sec == null) continue;
            for (String rarity : sec.getKeys(false)) {
                GachaLedgerDb.setUpsideStreakLocked(
                        conn, UUID.fromString(player), rarity.toUpperCase(java.util.Locale.ROOT),
                        Math.max(0, sec.getInt(rarity, 0)), 0L);
            }
        }
    }

    private void migratePending(Connection conn, File file, long now) throws SQLException {
        YamlConfiguration yaml = loadIfPresent(file);
        if (yaml == null) return;
        for (String player : yaml.getKeys(false)) {
            // Legacy "{}" husk (all prizes delivered): zero pending rows to migrate.
            if (isEmptyContainer(yaml, player)) continue;
            List<?> items = yaml.getList(player + ".items");
            if (items == null) continue;
            for (Object o : items) {
                if (!(o instanceof ItemStack stack)) continue;
                String deliveryId = UUID.randomUUID().toString();
                byte[] bytes = null;
                try {
                    bytes = stack.serializeAsBytes();
                } catch (RuntimeException ignored) {
                    bytes = null;
                }
                GachaLedgerDb.insertDeliveryLocked(
                        conn,
                        new GachaLedgerDb.DeliveryEntitlementRow(
                                deliveryId, "legacy-pending:" + deliveryId, null, null, player,
                                "PLAYER_DELIVERY", player, false,
                                stack.getAmount(), 0, stack.getAmount(), 0, 0, null, 0L,
                                null, null, null, null, null, null, null,
                                bytes, "PENDING_DELIVERY", "legacy-yaml-migrated", now, now));
            }
        }
    }

    private void migrateSessions(Connection conn, File file, long now) throws SQLException {
        YamlConfiguration yaml = loadIfPresent(file);
        if (yaml == null) return;
        for (String player : yaml.getKeys(false)) {
            ConfigurationSection sec = yaml.getConfigurationSection(player);
            if (sec == null || sec.getKeys(false).isEmpty()) continue; // absent / "{}" husk
            ItemStack prize = sec.getItemStack("prize");
            byte[] prizeBytes = null;
            try {
                prizeBytes = prize == null ? null : prize.serializeAsBytes();
            } catch (RuntimeException ignored) {
                prizeBytes = null;
            }
            long created = sec.getLong("createdAtMs", now);
            GachaLedgerDb.upsertSessionLocked(
                    conn,
                    new GachaLedgerDb.SessionRow(
                            player, "legacy-" + player + "-" + created, 0L, "LEGACY_CLASSIC", true,
                            0L, null, null, null,
                            sec.getBoolean("pityForced", false),
                            sec.getBoolean("revealed", false),
                            sec.getBoolean("rerollUsed", false),
                            sec.getBoolean("freeSpin", false), null, null, 0L,
                            prizeBytes,
                            sec.getString("ticketRarity", "COMMON"),
                            sec.getInt("level", 1),
                            sec.getBoolean("upside", false),
                            sec.getString("materialName", ""),
                            sec.getString("enchantLabel", ""),
                            sec.getString("enchantKey", ""),
                            created, now));
        }
    }

    private void migrateChestClaims(Connection conn, File file, long now) throws SQLException {
        YamlConfiguration yaml = loadIfPresent(file);
        if (yaml == null) return;
        // Both legacy shapes migrate into chest_claims: the flat "claims." form and the older
        // nested <playerUuid>.<worldUuid>.<x>.<y>.<z> form (both may coexist in one file, as on
        // the slot-2 device). Dedupe by PK tuple so a claim recorded in both shapes inserts once;
        // INSERT OR IGNORE guards the same overlap structurally.
        Set<String> seen = new HashSet<>();
        List<String[]> rows = new ArrayList<>();
        ConfigurationSection claims = yaml.getConfigurationSection("claims");
        if (claims != null) {
            for (String key : claims.getKeys(false)) {
                String[] parts = parseChestClaimKey(key);
                if (parts != null && seen.add(String.join("|", parts))) {
                    rows.add(parts);
                }
            }
        }
        for (String player : yaml.getKeys(false)) {
            if (player.equals("claims")) continue;
            ConfigurationSection playerSec = yaml.getConfigurationSection(player);
            if (playerSec == null) continue;
            for (String world : playerSec.getKeys(false)) {
                ConfigurationSection worldSec = playerSec.getConfigurationSection(world);
                if (worldSec == null) continue;
                for (String x : worldSec.getKeys(false)) {
                    ConfigurationSection xSec = worldSec.getConfigurationSection(x);
                    if (xSec == null) continue;
                    for (String y : xSec.getKeys(false)) {
                        ConfigurationSection ySec = xSec.getConfigurationSection(y);
                        if (ySec == null) continue;
                        for (String z : ySec.getKeys(false)) {
                            if (!ySec.isBoolean(z)) continue;
                            String[] parts = {player, world, x, y, z};
                            if (seen.add(String.join("|", parts))) {
                                rows.add(parts);
                            }
                        }
                    }
                }
            }
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "INSERT OR IGNORE INTO chest_claims(player_uuid, world_uuid, x, y, z,"
                                + " canonical_coords, attempt_id, provenance_token, created_ms)"
                                + " VALUES(?,?,?,?,?,?,?,?,?)")) {
            for (String[] parts : rows) {
                ps.setString(1, parts[0]);
                ps.setString(2, parts[1]);
                ps.setInt(3, Integer.parseInt(parts[2]));
                ps.setInt(4, Integer.parseInt(parts[3]));
                ps.setInt(5, Integer.parseInt(parts[4]));
                ps.setString(6, parts[1] + ":" + parts[2] + "," + parts[3] + "," + parts[4]);
                ps.setString(7, "legacy-chest-claim");
                ps.setString(8, "legacy-yaml");
                ps.setLong(9, now);
                ps.executeUpdate();
            }
        }
    }

    private void migrateTicketShop(Connection conn, File file, long now) throws SQLException {
        YamlConfiguration yaml = loadIfPresent(file);
        if (yaml == null) return;
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "INSERT INTO ticket_shop_daily(player_uuid, period_id, bought_count,"
                                + " last_payment_attempt_id, updated_ms) VALUES(?,?,?,?,?)"
                                + " ON CONFLICT(player_uuid, period_id) DO UPDATE SET"
                                + " bought_count=excluded.bought_count, updated_ms=excluded.updated_ms")) {
            for (String player : yaml.getKeys(false)) {
                ConfigurationSection sec = yaml.getConfigurationSection(player);
                if (sec == null) continue;
                for (String period : sec.getKeys(false)) {
                    ps.setString(1, player);
                    ps.setString(2, period);
                    ps.setInt(3, sec.getInt(period, 0));
                    ps.setNull(4, java.sql.Types.VARCHAR);
                    ps.setLong(5, now);
                    ps.executeUpdate();
                }
            }
        }
    }

    private void migrateGokujo(Connection conn, File file, long now) throws SQLException {
        YamlConfiguration yaml = loadIfPresent(file);
        if (yaml == null) return;
        ConfigurationSection claims = yaml.getConfigurationSection("claims");
        if (claims == null) return;
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "INSERT INTO gokujo_wins(claim_id, consumption_attempt_id, player_uuid, player_name,"
                                + " prize_id, prize_label, created_at_ms, fulfilled, fulfilled_by, fulfilled_at_ms,"
                                + " note, updated_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)"
                                + " ON CONFLICT(claim_id) DO NOTHING")) {
            for (String claimId : claims.getKeys(false)) {
                ConfigurationSection sec = claims.getConfigurationSection(claimId);
                if (sec == null || sec.getKeys(false).isEmpty()) continue; // absent / "{}" husk
                ps.setString(1, claimId);
                ps.setNull(2, java.sql.Types.VARCHAR);
                ps.setString(3, sec.getString("playerId"));
                ps.setString(4, sec.getString("playerName", ""));
                ps.setString(5, sec.getString("prizeId", ""));
                ps.setString(6, sec.getString("prizeLabel", ""));
                ps.setLong(7, sec.getLong("createdAtMs", now));
                ps.setInt(8, sec.getBoolean("fulfilled", false) ? 1 : 0);
                ps.setString(9, sec.getString("fulfilledBy"));
                // gokujo_wins.fulfilled_at_ms is NOT NULL (0 = unfulfilled), matching insertGokujoWinLocked.
                ps.setLong(10, Math.max(0L, sec.getLong("fulfilledAtMs", 0L)));
                ps.setString(11, sec.getString("note", ""));
                ps.setLong(12, now);
                ps.executeUpdate();
            }
        }
    }

    private void migrateCasinoWagers(Connection conn, File file, long now) throws SQLException {
        if (!file.isFile()) return;
        CasinoWagerBook book = CasinoWagerBook.load(file, logger); // strict; throws on corruption
        // Pending sums per (player, day) from the loaded book snapshot via YAML re-read.
        YamlConfiguration yaml = loadStrict(file);
        Map<String, Long> pendingSums = new LinkedHashMap<>();
        List<GachaLedgerDb.WagerHoldRow> holds = new ArrayList<>();
        ConfigurationSection pendingSec = yaml.getConfigurationSection("pending");
        if (pendingSec != null) {
            for (String opId : pendingSec.getKeys(false)) {
                ConfigurationSection row = pendingSec.getConfigurationSection(opId);
                if (row == null || row.getKeys(false).isEmpty()) continue; // absent / "{}" husk
                String player = row.getString("player");
                String day = row.getString("day", "").replace('_', '-');
                long amount = row.getLong("amount", 0L);
                pendingSums.merge(player + "|" + day, amount, Long::sum);
                holds.add(
                        new GachaLedgerDb.WagerHoldRow(
                                "legacy-pending:" + opId, opId, null, player, day, amount,
                                "LEGACY_UNKNOWN", "ATTACHED", now, now));
            }
        }
        Map<String, Long> wageredTotals = new LinkedHashMap<>();
        ConfigurationSection wageredSec = yaml.getConfigurationSection("wagered");
        if (wageredSec != null) {
            for (String player : wageredSec.getKeys(false)) {
                ConfigurationSection days = wageredSec.getConfigurationSection(player);
                if (days == null) continue;
                for (String storedDay : days.getKeys(false)) {
                    String day = storedDay.replace('_', '-');
                    wageredTotals.put(player + "|" + day, days.getLong(storedDay, 0L));
                }
            }
        }
        Set<String> pairs = new HashSet<>();
        pairs.addAll(wageredTotals.keySet());
        pairs.addAll(pendingSums.keySet());
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "INSERT INTO casino_wager_daily_settled(player_uuid, day_key, settled_minor,"
                                + " legacy_unclassified_base_minor, updated_ms) VALUES(?,?,?,?,?)")) {
            for (String pair : pairs) {
                int split = pair.indexOf('|');
                String player = pair.substring(0, split);
                String day = pair.substring(split + 1);
                long total = wageredTotals.getOrDefault(pair, 0L);
                long pendingSum = pendingSums.getOrDefault(pair, 0L);
                long diff = total - pendingSum;
                if (diff < 0L) {
                    throw new SQLException("wageredTotal < sum(pending) for " + pair);
                }
                ps.setString(1, player);
                ps.setString(2, day);
                ps.setLong(3, 0L);
                ps.setLong(4, diff);
                ps.setLong(5, now);
                ps.executeUpdate();
            }
        }
        for (GachaLedgerDb.WagerHoldRow hold : holds) {
            GachaLedgerDb.insertWagerHoldLocked(conn, hold);
        }
        // Silence unused-variable warning path for book (strict validation already applied).
        Objects2.requireNonNull(book);
    }

    private static final class Objects2 {
        static void requireNonNull(Object value) {
            java.util.Objects.requireNonNull(value);
        }
    }
}
