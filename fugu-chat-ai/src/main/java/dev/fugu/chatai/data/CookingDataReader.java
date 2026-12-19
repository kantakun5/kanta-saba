package dev.fugu.chatai.data;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Read-only FuguCooking SQLite reader ({@code cooking.db}): dish dex and chef profile.
 *
 * <p>Reads only {@code cook_dex} and {@code cook_profile} rows belonging to the asking
 * player (schema verified against {@code fugu-cooking CookingDatabase}). The dex total is
 * the 40 standard dishes of {@code fugu-cooking DishCatalog}; AI-discovered dishes stored
 * under generated dish ids are not standard-dish dex entries and are ignored (their raw
 * ids never reach the snapshot). This module has no compile dependency on fugu-cooking,
 * so the standard dish id set is replicated here and must be kept in sync with that
 * catalog. The free-form profile {@code title} column is never selected.
 *
 * <p>Older databases without the {@code three_star_cooks} / {@code feast_guests_served}
 * columns (added by the B-185 v2 migration) report zero for those two counters. A player
 * with dex rows but no profile row reports the insert-time defaults of the cooking store
 * (xp 0, rank level 1). The file is opened with SQLite {@code mode=ro} plus
 * {@code PRAGMA query_only=ON} and is never created or modified by this reader. Any
 * missing file, missing table, driver absence or corrupt data yields
 * {@link Optional#empty()}.
 */
public final class CookingDataReader {

    /** Standard dishes in the cooking catalog ({@code DishCatalog.allDishes()}, exactly 40). */
    static final int DEX_TOTAL = 40;

    private static final Set<String> STANDARD_DISH_IDS = Set.of(
            "fugu_sashimi", "kaisendon", "unaju", "miso_soup", "grilled_salmon_set",
            "taimeshi", "nigiri_sushi", "seafood_carpaccio", "smoked_salmon", "fugu_ramen",
            "lava_steak", "cheeseburger", "katsudon", "secret_curry", "yakitori_platter",
            "margherita_pizza", "aged_smoked_bacon", "miners_stew", "lumberjack_pancake",
            "honey_toast", "adventurer_bento", "apple_pie", "mushroom_cream", "shrimp_doria",
            "herb_focaccia", "rich_pudding", "berry_tart", "golden_apple_juice",
            "matcha_parfait", "hot_cocoa", "rainbow_soda", "matcha_latte", "fruit_crepe",
            "strawberry_shortcake", "demon_king_feast", "fugu_nabe_party",
            "roast_beef_platter", "seafood_funamori", "celebration_cake", "starlight_tea_set");

    private final Path cookingDb;

    public CookingDataReader(Path cookingDb) {
        this.cookingDb = cookingDb;
    }

    public Optional<PlayerDataSnapshot.CookingSummary> read(UUID playerId) {
        if (playerId == null || cookingDb == null) {
            return Optional.empty();
        }
        try {
            if (!Files.isRegularFile(cookingDb)) {
                return Optional.empty();
            }
            Class.forName("org.sqlite.JDBC");
            String url = "jdbc:sqlite:" + cookingDb.toAbsolutePath().toUri() + "?mode=ro";
            try (Connection conn = DriverManager.getConnection(url)) {
                try (Statement st = conn.createStatement()) {
                    st.execute("PRAGMA busy_timeout=2000");
                    st.execute("PRAGMA query_only=ON");
                }
                int dexOwned = 0;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT dish_id FROM cook_dex WHERE player_uuid = ?")) {
                    ps.setString(1, playerId.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String dishId = rs.getString(1);
                            if (dishId != null && STANDARD_DISH_IDS.contains(dishId.trim())) {
                                dexOwned++;
                            }
                        }
                    }
                }
                Set<String> profileColumns = profileColumns(conn);
                StringBuilder sql = new StringBuilder(
                        "SELECT xp, rank_level");
                if (profileColumns.contains("three_star_cooks")) {
                    sql.append(", three_star_cooks");
                }
                if (profileColumns.contains("feast_guests_served")) {
                    sql.append(", feast_guests_served");
                }
                sql.append(" FROM cook_profile WHERE player_uuid = ?");
                long profileXp = 0L;
                int chefRankLevel = 1;
                int threeStarCooks = 0;
                long feastGuestsServed = 0L;
                try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                    ps.setString(1, playerId.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            profileXp = Math.max(0L, rs.getLong("xp"));
                            chefRankLevel = Math.max(0, rs.getInt("rank_level"));
                            if (profileColumns.contains("three_star_cooks")) {
                                threeStarCooks = Math.max(0, rs.getInt("three_star_cooks"));
                            }
                            if (profileColumns.contains("feast_guests_served")) {
                                feastGuestsServed = Math.max(0L, rs.getLong("feast_guests_served"));
                            }
                        }
                    }
                }
                return Optional.of(new PlayerDataSnapshot.CookingSummary(
                        dexOwned, DEX_TOTAL, profileXp, chefRankLevel,
                        threeStarCooks, feastGuestsServed));
            }
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    private static Set<String> profileColumns(Connection conn) throws Exception {
        Set<String> columns = new LinkedHashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(cook_profile)")) {
            while (rs.next()) {
                String name = rs.getString(2);
                if (name != null) {
                    columns.add(name.trim());
                }
            }
        }
        return columns;
    }

    public Path cookingDb() {
        return cookingDb;
    }
}
