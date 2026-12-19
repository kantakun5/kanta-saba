package dev.fugu.chatai.data;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only FuguFishing SQLite reader ({@code fishing.db}): dex, records and tournaments.
 *
 * <p>Reads only {@code fish_dex} and {@code tourney_history} rows belonging to the asking
 * player (schema verified against {@code fugu-fishing FishingDatabase}). The tournament
 * winner name is never selected. Species totals rarities mirror the shared 67-species
 * catalog in {@code fugu-fishing-core FishCoreCatalog} / {@code fugu-fishing FishRarity}
 * Japanese labels (this module has no compile dependency on the fishing modules, so the
 * id-to-rarity table is replicated here and must be kept in sync with that catalog).
 * A fish id outside the catalog still counts toward the owned count and the personal-best
 * records, but is bucketed under the fixed {@code 不明} rarity label so that no raw
 * internal id from the file reaches the snapshot.
 *
 * <p>The file is opened with SQLite {@code mode=ro} plus {@code PRAGMA query_only=ON}; the
 * source file is never created, modified or journalled by this reader. Any missing file,
 * missing table, driver absence or corrupt data yields {@link Optional#empty()} (the
 * collector renders that section unavailable, never zero).
 */
public final class FishingDataReader {

    /** Total species in the shared catalog ({@code FishCoreCatalog.TOTAL_SPECIES}). */
    static final int DEX_TOTAL = 67;

    static final String UNKNOWN_RARITY = "不明";

    private static final List<String> RARITY_ORDER =
            List.of("コモン", "アンコモン", "レア", "エピック", "レジェンダリー", UNKNOWN_RARITY);

    private static final Map<String, String> RARITY_BY_FISH;

    static {
        Map<String, String> map = new LinkedHashMap<>();
        putGroup(map, "コモン",
                "funa", "aji", "iwashi", "kawa_fugu", "kasago", "dojou", "namazu", "piranha",
                "wakasagi", "mekura_uo", "sango_haze", "magma_medaka", "fish_bone",
                "shouyu_sashi", "kingyo", "guppy", "mizukurage", "demekin", "ika", "tanago");
        putGroup(map, "アンコモン",
                "king_salmon", "madai", "unagi", "hirame", "torafugu", "black_bass", "arowana",
                "koori_uo", "cave_trout", "magma_kasago", "suzuki", "akagani",
                "nyuudou_kajika", "ise_ebi", "nishikigoi", "kinsyake", "tako", "kame",
                "pinkkurage");
        putGroup(map, "レア",
                "kuromaguro", "itou", "chochin_anko", "golden_koi", "angel_emperor",
                "magma_maguro", "ender_ray", "ecchi_gani", "kajiki", "robofish",
                "omaewo_kesu_houhou", "akaika", "tatunootoshigo", "ushigaeru");
        putGroup(map, "エピック",
                "ryugu_no_tsukai", "megalodon_pup", "lava_utsubo_king", "chorus_coelacanth",
                "hoojirozame", "uo_wara", "mirabo_ankou", "gyaku_ningyo", "kanta_fish",
                "manbo", "kurione");
        putGroup(map, "レジェンダリー",
                "golden_fugu_king", "starlight_whale", "gold_kanta_fish");
        RARITY_BY_FISH = Map.copyOf(map);
    }

    private static void putGroup(Map<String, String> map, String rarityJa, String... fishIds) {
        for (String fishId : fishIds) {
            map.put(fishId, rarityJa);
        }
    }

    private final Path fishingDb;

    public FishingDataReader(Path fishingDb) {
        this.fishingDb = fishingDb;
    }

    public Optional<PlayerDataSnapshot.FishingSummary> read(UUID playerId) {
        if (playerId == null || fishingDb == null) {
            return Optional.empty();
        }
        try {
            if (!Files.isRegularFile(fishingDb)) {
                return Optional.empty();
            }
            Class.forName("org.sqlite.JDBC");
            String url = "jdbc:sqlite:" + fishingDb.toAbsolutePath().toUri() + "?mode=ro";
            try (Connection conn = DriverManager.getConnection(url)) {
                try (Statement st = conn.createStatement()) {
                    st.execute("PRAGMA busy_timeout=2000");
                    st.execute("PRAGMA query_only=ON");
                }
                Map<String, Integer> counts = new LinkedHashMap<>();
                for (String rarityJa : RARITY_ORDER) {
                    counts.put(rarityJa, 0);
                }
                int owned = 0;
                double bestSizeCm = 0.0d;
                double bestWeightKg = 0.0d;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT fish_id, best_size_cm, best_weight_kg FROM fish_dex"
                                + " WHERE player_uuid = ?")) {
                    ps.setString(1, playerId.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            owned++;
                            String fishId = rs.getString(1);
                            String rarityJa = fishId == null
                                    ? UNKNOWN_RARITY
                                    : RARITY_BY_FISH.getOrDefault(fishId.trim(), UNKNOWN_RARITY);
                            counts.merge(rarityJa, 1, Integer::sum);
                            bestSizeCm = Math.max(bestSizeCm, sanitized(rs.getDouble(2)));
                            bestWeightKg = Math.max(bestWeightKg, sanitized(rs.getDouble(3)));
                        }
                    }
                }
                int tournamentWins = 0;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT COUNT(*) FROM tourney_history WHERE winner_uuid = ?")) {
                    ps.setString(1, playerId.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            tournamentWins = Math.max(0, rs.getInt(1));
                        }
                    }
                }
                Map<String, Integer> rarityCounts = new LinkedHashMap<>();
                for (String rarityJa : RARITY_ORDER) {
                    int count = counts.get(rarityJa);
                    if (count > 0) {
                        rarityCounts.put(rarityJa, count);
                    }
                }
                return Optional.of(new PlayerDataSnapshot.FishingSummary(
                        owned, DEX_TOTAL, Map.copyOf(rarityCounts),
                        bestSizeCm, bestWeightKg, tournamentWins));
            }
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    private static double sanitized(double value) {
        return Double.isFinite(value) && value > 0.0d ? value : 0.0d;
    }

    public Path fishingDb() {
        return fishingDb;
    }
}
