package dev.fugu.map.pin;

import dev.fugu.api.party.PartyService;
import dev.fugu.map.config.FuguMapConfig;
import dev.fugu.map.core.party.PartyPinRulesEngine;
import dev.fugu.map.core.protocol.MapDyeColor;
import dev.fugu.map.core.protocol.MapProtocolConstants;
import dev.fugu.map.db.MapDatabase;
import dev.fugu.map.party.FuguPartyManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Personal / party / shared-coordinate pins for FuguMap (B-242b section 2.2).
 *
 * <p>Personal pins are capped at 50 per player (enforced transactionally in
 * {@link MapDatabase}); the quick-create ({@code B} key) path auto-numbers {@code ピン #N}
 * with the default {@code forest_green} dye and {@code pin} icon. Party pins follow
 * {@link PartyPinRulesEngine} (3 per player FIFO, 12 per party, no expiry, cleared on
 * disband). Shared-coordinate pins live for {@code sharedCoordPinTtlMs()} and are
 * only created in mapped worlds. All pin creation is rejected in unmapped worlds
 * (Fail-Closed allowlist).
 *
 * <p>On success {@link PinOpResult#errorCode()} is {@code null}; on failure it is a stable
 * machine-readable code and {@link PinOpResult#pinId()} is {@code null}.
 */
public final class MapPinService {
    public static final String ERROR_INVALID_ARGUMENT = "INVALID_ARGUMENT";
    public static final String ERROR_INVALID_NAME = "INVALID_NAME";
    public static final String ERROR_INVALID_DYE_COLOR = "INVALID_DYE_COLOR";
    public static final String ERROR_PIN_LIMIT_EXCEEDED = "PIN_LIMIT_EXCEEDED";
    public static final String ERROR_NOT_FOUND = "NOT_FOUND";
    public static final String ERROR_NOT_IN_PARTY = "NOT_IN_PARTY";
    public static final String ERROR_NOT_OWNER = "NOT_OWNER";
    public static final String ERROR_UNMAPPED_WORLD = "UNMAPPED_WORLD";
    public static final String ERROR_PARTY_PIN_LIMIT = "PARTY_PIN_LIMIT";

    public record SharedCoordPin(
            UUID pinId,
            UUID sharerUuid,
            String sharerName,
            String world,
            double x,
            double y,
            double z,
            long createdAtMs,
            long expiresAtMs) {
    }

    public record PinOpResult(boolean ok, String errorCode, String message, UUID pinId) {
    }

    private final MapDatabase database;
    private final FuguPartyManager partyManager;
    private final Supplier<FuguMapConfig> configSupplier;
    private final Map<UUID, PartyPinRulesEngine> partyPinEngines = new ConcurrentHashMap<>();
    private final Map<UUID, SharedCoordPin> sharedCoordPins = new ConcurrentHashMap<>();

    public MapPinService(MapDatabase database, FuguPartyManager partyManager, FuguMapConfig config) {
        this(database, partyManager, () -> {
            Objects.requireNonNull(config, "config");
            return config;
        });
    }

    public MapPinService(
            MapDatabase database, FuguPartyManager partyManager, Supplier<FuguMapConfig> configSupplier) {
        this.database = Objects.requireNonNull(database, "database");
        this.partyManager = Objects.requireNonNull(partyManager, "partyManager");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        // Restore party-pin rule state from persisted pins with a single load
        // (section 3.7: no expiry column). Engines are registered directly here;
        // partyPinEngine() never re-reads the database.
        for (MapDatabase.PartyPinRow row : database.loadAllPartyPins()) {
            partyPinEngines
                    .computeIfAbsent(row.partyId(), PartyPinRulesEngine::new)
                    .addPin(toEnginePin(row));
        }
        // Auto-clear pin state whenever a party disappears (disband or last member leaving),
        // so per-party rule engines cannot leak after the party is gone.
        partyManager.addListener((partyId, affected) -> {
            if (partyManager.findPartyById(partyId).isEmpty()) {
                onPartyDisbanded(partyId);
            }
        });
    }

    private FuguMapConfig config() {
        return configSupplier.get();
    }

    // ---- personal pins ----

    /**
     * {@code B}-key instant create at the current location: auto-numbered, default dye/icon.
     * Synchronized so concurrent quick-creates cannot compute the same {@code ピン #N}.
     */
    public synchronized PinOpResult createQuickPersonalPin(
            UUID ownerUuid, String world, double x, double y, double z, long nowMs) {
        if (!validCommon(ownerUuid, world, x, y, z)) {
            return invalidCommonResult(world);
        }
        if (!config().isMappedWorld(world)) {
            return unmappedWorldResult();
        }
        Set<String> existingNames = new java.util.HashSet<>();
        for (MapDatabase.PersonalPinRow existing : database.loadPersonalPins(ownerUuid)) {
            existingNames.add(existing.name());
        }
        int n = existingNames.size() + 1;
        String name = "ピン #" + n;
        while (existingNames.contains(name)) {
            n++;
            name = "ピン #" + n;
        }
        return createPersonalPin(ownerUuid, world, x, y, z, name, "pin", MapDyeColor.FOREST_GREEN.id(), nowMs);
    }

    public PinOpResult createPersonalPin(
            UUID ownerUuid,
            String world,
            double x,
            double y,
            double z,
            String name,
            String icon,
            String dyeColorId,
            long nowMs) {
        if (!validCommon(ownerUuid, world, x, y, z)) {
            return invalidCommonResult(world);
        }
        if (!config().isMappedWorld(world)) {
            return unmappedWorldResult();
        }
        String cleanName = sanitize(name, MapProtocolConstants.MAX_PIN_NAME_CHARS);
        if (cleanName.isEmpty()) {
            return new PinOpResult(false, ERROR_INVALID_NAME, "ピン名が空です。", null);
        }
        String cleanIcon = sanitize(icon, MapProtocolConstants.MAX_PIN_NAME_CHARS);
        if (cleanIcon.isEmpty()) {
            cleanIcon = "pin";
        }
        String cleanDye = dyeColorId == null || dyeColorId.isBlank() ? MapDyeColor.FOREST_GREEN.id() : dyeColorId.trim();
        if (!MapDyeColor.isValidId(cleanDye)) {
            return new PinOpResult(false, ERROR_INVALID_DYE_COLOR, "染料色IDが不正です: " + dyeColorId, null);
        }
        UUID pinId = UUID.randomUUID();
        var row = new MapDatabase.PersonalPinRow(
                pinId, ownerUuid, world, x, y, z, cleanName, cleanIcon, cleanDye, nowMs, nowMs);
        boolean inserted = database.insertPersonalPinIfUnderLimit(row, MapProtocolConstants.MAX_PERSONAL_PINS);
        if (!inserted) {
            return new PinOpResult(
                    false,
                    ERROR_PIN_LIMIT_EXCEEDED,
                    "個人ピンは1人あたり最大" + MapProtocolConstants.MAX_PERSONAL_PINS + "個までです。",
                    null);
        }
        return new PinOpResult(true, null, "ピンを作成しました: " + cleanName, pinId);
    }

    public PinOpResult updatePersonalPin(
            UUID ownerUuid, UUID pinId, String name, String icon, String dyeColorId, long nowMs) {
        if (ownerUuid == null || pinId == null) {
            return new PinOpResult(false, ERROR_INVALID_ARGUMENT, "引数が不正です。", null);
        }
        String cleanName = sanitize(name, MapProtocolConstants.MAX_PIN_NAME_CHARS);
        if (cleanName.isEmpty()) {
            return new PinOpResult(false, ERROR_INVALID_NAME, "ピン名が空です。", null);
        }
        String cleanIcon = sanitize(icon, MapProtocolConstants.MAX_PIN_NAME_CHARS);
        if (cleanIcon.isEmpty()) {
            cleanIcon = "pin";
        }
        String cleanDye = dyeColorId == null || dyeColorId.isBlank() ? MapDyeColor.FOREST_GREEN.id() : dyeColorId.trim();
        if (!MapDyeColor.isValidId(cleanDye)) {
            return new PinOpResult(false, ERROR_INVALID_DYE_COLOR, "染料色IDが不正です: " + dyeColorId, null);
        }
        boolean updated = database.updatePersonalPin(pinId, ownerUuid, cleanName, cleanIcon, cleanDye, nowMs);
        if (!updated) {
            return new PinOpResult(false, ERROR_NOT_FOUND, "更新するピンが見つかりません。", null);
        }
        return new PinOpResult(true, null, "ピンを更新しました: " + cleanName, pinId);
    }

    public PinOpResult deletePersonalPin(UUID ownerUuid, UUID pinId) {
        if (ownerUuid == null || pinId == null) {
            return new PinOpResult(false, ERROR_INVALID_ARGUMENT, "引数が不正です。", null);
        }
        boolean deleted = database.deletePersonalPin(pinId, ownerUuid);
        if (!deleted) {
            return new PinOpResult(false, ERROR_NOT_FOUND, "削除するピンが見つかりません。", null);
        }
        return new PinOpResult(true, null, "ピンを削除しました。", pinId);
    }

    public List<MapDatabase.PersonalPinRow> listPersonalPins(UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return database.loadPersonalPins(ownerUuid);
    }

    // ---- party pins ----

    /**
     * Places a party pin under {@link PartyPinRulesEngine}: at most 3 per player (oldest is
     * FIFO-replaced) and 12 per party. When the party already holds 12 pins and the actor
     * holds fewer than 3, placement is refused and nobody else's pin is removed.
     */
    public synchronized PinOpResult placePartyPin(
            UUID actorUuid,
            String world,
            double x,
            double y,
            double z,
            String label,
            String dyeColorId,
            long nowMs) {
        if (!validCommon(actorUuid, world, x, y, z)) {
            return invalidCommonResult(world);
        }
        if (!config().isMappedWorld(world)) {
            return unmappedWorldResult();
        }
        Optional<PartyService.PartySnapshot> party = partyManager.findPartyByMember(actorUuid);
        if (party.isEmpty()) {
            return new PinOpResult(false, ERROR_NOT_IN_PARTY, "パーティに所属していません。", null);
        }
        String cleanLabel = sanitize(label, MapProtocolConstants.MAX_PIN_NAME_CHARS);
        if (cleanLabel.isEmpty()) {
            return new PinOpResult(false, ERROR_INVALID_NAME, "ピン名が空です。", null);
        }
        String cleanDye = dyeColorId == null || dyeColorId.isBlank() ? MapDyeColor.FOREST_GREEN.id() : dyeColorId.trim();
        if (!MapDyeColor.isValidId(cleanDye)) {
            return new PinOpResult(false, ERROR_INVALID_DYE_COLOR, "染料色IDが不正です: " + dyeColorId, null);
        }
        UUID partyId = party.get().partyId();
        UUID pinId = UUID.randomUUID();
        var enginePin = new PartyPinRulesEngine.PartyPin(
                pinId, partyId, actorUuid, world, x, y, z, cleanLabel, cleanDye, nowMs);
        var result = partyPinEngine(partyId).addPin(enginePin);
        if (!result.ok()) {
            return new PinOpResult(
                    false,
                    ERROR_PARTY_PIN_LIMIT,
                    "パーティのピンが上限(" + MapProtocolConstants.MAX_PARTY_PINS_TOTAL
                            + "個)に達しています。誰かのピンを手動で削除してください。",
                    null);
        }
        UUID evictedPinId = result.replacedPin().map(PartyPinRulesEngine.PartyPin::pinId).orElse(null);
        database.replacePartyPinAtomic(evictedPinId, new MapDatabase.PartyPinRow(
                pinId, partyId, actorUuid, world, x, y, z, cleanLabel, cleanDye, nowMs));
        String message = result.replacedPin().isPresent()
                ? "パーティピンを設置しました(最古の自ピンを置き換え)。"
                : "パーティピンを設置しました。";
        return new PinOpResult(true, null, message, pinId);
    }

    /** Removes a party pin. Only the pin owner or the party leader may remove it. */
    public synchronized PinOpResult removePartyPin(UUID actorUuid, UUID pinId) {
        if (actorUuid == null || pinId == null) {
            return new PinOpResult(false, ERROR_INVALID_ARGUMENT, "引数が不正です。", null);
        }
        Optional<PartyService.PartySnapshot> party = partyManager.findPartyByMember(actorUuid);
        if (party.isEmpty()) {
            return new PinOpResult(false, ERROR_NOT_IN_PARTY, "パーティに所属していません。", null);
        }
        MapDatabase.PartyPinRow row = database.findPartyPin(pinId).orElse(null);
        if (row == null || !row.partyId().equals(party.get().partyId())) {
            return new PinOpResult(false, ERROR_NOT_FOUND, "削除するパーティピンが見つかりません。", null);
        }
        boolean isOwner = row.ownerUuid().equals(actorUuid);
        boolean isLeader = party.get().leaderUuid().equals(actorUuid);
        if (!isOwner && !isLeader) {
            return new PinOpResult(false, ERROR_NOT_OWNER, "他人のパーティピンは削除できません。", null);
        }
        PartyPinRulesEngine engine = partyPinEngines.get(row.partyId());
        if (engine != null) {
            if (isOwner) {
                engine.removePin(actorUuid, pinId);
            } else {
                engine.removePin(pinId);
            }
        }
        database.deletePartyPin(pinId);
        return new PinOpResult(true, null, "パーティピンを削除しました。", pinId);
    }

    public List<MapDatabase.PartyPinRow> listPartyPins(UUID partyId) {
        Objects.requireNonNull(partyId, "partyId");
        return database.loadPartyPins(partyId);
    }

    /**
     * Clears every party pin of a disbanded party (in-memory rules and database).
     * Deliberately not synchronized on this service: it is invoked from the party
     * membership listener while the party manager lock is held, and the engine map and
     * engine themselves are internally thread-safe.
     */
    public void onPartyDisbanded(UUID partyId) {
        Objects.requireNonNull(partyId, "partyId");
        PartyPinRulesEngine engine = partyPinEngines.remove(partyId);
        if (engine != null) {
            engine.onPartyDisbanded();
        }
        database.deletePartyPinsByParty(partyId);
    }

    // ---- shared-coordinate pins ----

    /**
     * Records a temporary shared-coordinate pin (TTL from config, default 3 minutes).
     * Returns {@link Optional#empty()} in unmapped worlds or for non-finite coordinates.
     */
    public Optional<SharedCoordPin> recordSharedCoord(
            UUID sharerUuid, String sharerName, String world, double x, double y, double z, long nowMs) {
        if (sharerUuid == null || world == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return Optional.empty();
        }
        if (!config().isMappedWorld(world)) {
            return Optional.empty();
        }
        String cleanSharerName = sanitize(
                sharerName, MapProtocolConstants.MAX_PIN_NAME_CHARS);
        if (cleanSharerName.isEmpty()) {
            cleanSharerName = sharerUuid.toString();
        }
        SharedCoordPin pin = new SharedCoordPin(
                UUID.randomUUID(),
                sharerUuid,
                cleanSharerName,
                world,
                x,
                y,
                z,
                nowMs,
                nowMs + config().sharedCoordPinTtlMs());
        sharedCoordPins.put(pin.pinId(), pin);
        purgeExpiredSharedCoords(nowMs);
        return Optional.of(pin);
    }

    public List<SharedCoordPin> activeSharedCoordPins(long nowMs) {
        purgeExpiredSharedCoords(nowMs);
        List<SharedCoordPin> out = new ArrayList<>(sharedCoordPins.values());
        out.sort(Comparator.comparingLong(SharedCoordPin::createdAtMs)
                .thenComparing(SharedCoordPin::pinId));
        return List.copyOf(out);
    }

    // ---- helpers ----

    private PartyPinRulesEngine partyPinEngine(UUID partyId) {
        // Persisted pins were loaded exactly once in the constructor; never re-read here.
        return partyPinEngines.computeIfAbsent(partyId, PartyPinRulesEngine::new);
    }

    private static PartyPinRulesEngine.PartyPin toEnginePin(MapDatabase.PartyPinRow row) {
        return new PartyPinRulesEngine.PartyPin(
                row.pinId(),
                row.partyId(),
                row.ownerUuid(),
                row.world(),
                row.x(),
                row.y(),
                row.z(),
                row.label(),
                row.dyeColorId(),
                row.createdAtMs());
    }

    private void purgeExpiredSharedCoords(long nowMs) {
        sharedCoordPins.values().removeIf(pin -> nowMs >= pin.expiresAtMs());
    }

    private PinOpResult invalidCommonResult(String world) {
        if (world != null && !config().isMappedWorld(world)) {
            return unmappedWorldResult();
        }
        return new PinOpResult(false, ERROR_INVALID_ARGUMENT, "引数または座標が不正です。", null);
    }

    private PinOpResult unmappedWorldResult() {
        return new PinOpResult(false, ERROR_UNMAPPED_WORLD, "このワールドではピンを作成できません。", null);
    }

    private static boolean validCommon(UUID uuid, String world, double x, double y, double z) {
        return uuid != null
                && world != null
                && !world.isBlank()
                && Double.isFinite(x)
                && Double.isFinite(y)
                && Double.isFinite(z);
    }

    private static final Pattern ANSI_CSI_PATTERN = Pattern.compile("\\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern LEGACY_COLOR_PATTERN = Pattern.compile("&[0-9a-fk-orxA-FK-ORX]");

    /**
     * Neutralizes player-controlled text for safe display/storage:
     * <ul>
     *   <li>removes ANSI CSI escape sequences, Minecraft {@code §x} codes (section sign plus
     *       the following character) and legacy {@code &[0-9a-fk-orx]} color codes;</li>
     *   <li>removes characters of Unicode type {@link Character#CONTROL} and
     *       {@link Character#FORMAT} (zero-width, BiDi controls, soft hyphen, …);</li>
     *   <li>collapses runs of whitespace to a single space and trims;</li>
     *   <li>truncates to at most {@code maxCodePoints} Unicode code points.</li>
     * </ul>
     * {@code null} becomes an empty string.
     */
    public static String sanitize(String value, int maxCodePoints) {
        if (value == null) {
            return "";
        }
        String withoutAnsi = ANSI_CSI_PATTERN.matcher(value).replaceAll("");
        String withoutLegacy = LEGACY_COLOR_PATTERN.matcher(withoutAnsi).replaceAll("");
        StringBuilder out = new StringBuilder(withoutLegacy.length());
        boolean pendingSpace = false;
        boolean seenAny = false;
        int[] codePoints = withoutLegacy.codePoints().toArray();
        for (int i = 0; i < codePoints.length; i++) {
            int cp = codePoints[i];
            if (cp == '§') {
                // Minecraft legacy code: section sign plus exactly one following character.
                i++;
                continue;
            }
            int type = Character.getType(cp);
            if (type == Character.CONTROL || type == Character.FORMAT) {
                continue;
            }
            if (Character.isWhitespace(cp)) {
                if (seenAny) {
                    pendingSpace = true;
                }
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            out.appendCodePoint(cp);
            seenAny = true;
        }
        String cleaned = out.toString();
        if (maxCodePoints < 0 || cleaned.codePointCount(0, cleaned.length()) <= maxCodePoints) {
            return cleaned;
        }
        int endIndex = cleaned.offsetByCodePoints(0, maxCodePoints);
        return cleaned.substring(0, endIndex);
    }
}
