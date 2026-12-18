package dev.fugu.life.placed;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java furnace / brewing lot ledger (B-245b Slice 2A, spec 3.10).
 *
 * <p>Manual input is recorded as a lot keyed by owner, container id and input
 * material. Smelting / brewing completion adds to {@code producedCount} only up
 * to the recorded input / bottle count. Only hand-claimed actual moved counts
 * increment {@code claimedCount}, and never beyond
 * {@code producedCount - claimedCount}; therefore partial claims, re-insertion,
 * splitting and merging cannot double-count or over-claim. Automation,
 * non-player transfers and unstamped items never create or consume a lot in
 * this model (listeners enforce those gates before calling it).
 *
 * <p>Encoding is one lot per line, {@code |}-separated (container ids may
 * contain {@code :} but never {@code |} or a newline):
 * <pre>
 * F|&lt;lotId&gt;|&lt;owner&gt;|&lt;furnaceId&gt;|&lt;inputKey&gt;|&lt;outputKey or -&gt;|&lt;inputCount&gt;|&lt;availableInput&gt;|&lt;produced&gt;|&lt;claimed&gt;
 * B|&lt;lotId&gt;|&lt;owner&gt;|&lt;standId&gt;|&lt;ingredientKey&gt;|&lt;bottleCount&gt;|&lt;produced&gt;|&lt;claimed&gt;
 * </pre>
 * A furnace lot also tracks {@code availableInput}: manually inserted input
 * still physically present in the furnace. Manual removal decrements it, so a
 * hopper refill after a manual take-out cannot be attributed to the manual
 * lot when smelting completes. Invariants per lot are
 * {@code 0 <= availableInput}, {@code producedCount + availableInput <= inputCount},
 * {@code producedCount <= inputCount} and {@code claimedCount <= producedCount};
 * lines violating them (including the old 9-field furnace format) are skipped
 * on decode. Completion recording walks lots newest-to-oldest and attributes
 * to the first lot with remaining capacity. When a tick's manual diff cannot
 * be applied (conflict/automation), listeners instead call
 * {@link #invalidateFurnaceAvailable(String)} / {@link #invalidateBrewAvailable(String)}
 * so stale available/manual capacity can never be re-attributed later.
 * Material keys are normalised to upper case ({@link Locale#ROOT}); UUIDs are
 * written via {@link UUID#toString()} (lower case) and parsed leniently.
 * {@code null}/blank input decodes to an empty model; malformed lines,
 * bad numbers and unknown record kinds are skipped (fail-closed, no throw).
 * At most {@link #MAX_LOTS_PER_MODEL} furnace lots and the same number of
 * brewing lots are kept; overflow registration returns {@code null} and never
 * evicts an existing lot.
 */
public final class LifeContainerLotModel {

    /** Ore inputs from LifeMiningRules (19) plus raw iron / copper / gold (22 total). */
    public static final Set<String> DEFAULT_FURNACE_INPUTS = Set.of(
            "COAL_ORE", "DEEPSLATE_COAL_ORE",
            "COPPER_ORE", "DEEPSLATE_COPPER_ORE",
            "IRON_ORE", "DEEPSLATE_IRON_ORE",
            "NETHER_QUARTZ_ORE",
            "GOLD_ORE", "DEEPSLATE_GOLD_ORE", "NETHER_GOLD_ORE",
            "REDSTONE_ORE", "DEEPSLATE_REDSTONE_ORE",
            "LAPIS_ORE", "DEEPSLATE_LAPIS_ORE",
            "DIAMOND_ORE", "DEEPSLATE_DIAMOND_ORE",
            "EMERALD_ORE", "DEEPSLATE_EMERALD_ORE",
            "ANCIENT_DEBRIS",
            "RAW_IRON", "RAW_COPPER", "RAW_GOLD");

    public static final int MAX_FURNACE_INPUT_PER_LOT = 64;
    public static final int MAX_BREW_BOTTLES_PER_LOT = 3;

    /** Per-kind cap (furnace lots and brew lots separately); overflow is rejected, never evicted. */
    public static final int MAX_LOTS_PER_MODEL = 256;

    private static final String DELIMITER = "|";
    private static final String NO_OUTPUT = "-";

    /** One furnace lot. Mutable counters are only mutated by the owning model. */
    public static final class FurnaceLot {
        private final UUID lotId;
        private final UUID owner;
        private final String furnaceId;
        private final String inputKey;
        private String outputKey;
        private int inputCount;
        private int availableInput;
        private int producedCount;
        private int claimedCount;

        private FurnaceLot(UUID lotId, UUID owner, String furnaceId, String inputKey,
                           String outputKey, int inputCount, int availableInput,
                           int producedCount, int claimedCount) {
            this.lotId = lotId;
            this.owner = owner;
            this.furnaceId = furnaceId;
            this.inputKey = inputKey;
            this.outputKey = outputKey;
            this.inputCount = inputCount;
            this.availableInput = availableInput;
            this.producedCount = producedCount;
            this.claimedCount = claimedCount;
        }

        private FurnaceLot(UUID owner, String furnaceId, String inputKey, int inputCount) {
            this(UUID.randomUUID(), owner, furnaceId, inputKey, null, inputCount, inputCount, 0, 0);
        }

        public UUID lotId() {
            return lotId;
        }

        public UUID owner() {
            return owner;
        }

        public String furnaceId() {
            return furnaceId;
        }

        public String inputKey() {
            return inputKey;
        }

        /** Output material key, or {@code null} until a smelt completes. */
        public String outputKey() {
            return outputKey;
        }

        public int inputCount() {
            return inputCount;
        }

        /** Manually inserted input still present in the furnace (not yet smelted or taken out). */
        public int availableInput() {
            return availableInput;
        }

        public int producedCount() {
            return producedCount;
        }

        public int claimedCount() {
            return claimedCount;
        }

        public int remainingUnclaimed() {
            return producedCount - claimedCount;
        }
    }

    /** One brewing lot. Mutable counters are only mutated by the owning model. */
    public static final class BrewLot {
        private final UUID lotId;
        private final UUID owner;
        private final String standId;
        private final String ingredientKey;
        private int bottleCount;
        private int producedCount;
        private int claimedCount;

        private BrewLot(UUID lotId, UUID owner, String standId, String ingredientKey,
                        int bottleCount, int producedCount, int claimedCount) {
            this.lotId = lotId;
            this.owner = owner;
            this.standId = standId;
            this.ingredientKey = ingredientKey;
            this.bottleCount = bottleCount;
            this.producedCount = producedCount;
            this.claimedCount = claimedCount;
        }

        private BrewLot(UUID owner, String standId, String ingredientKey, int bottleCount) {
            this(UUID.randomUUID(), owner, standId, ingredientKey, bottleCount, 0, 0);
        }

        public UUID lotId() {
            return lotId;
        }

        public UUID owner() {
            return owner;
        }

        public String standId() {
            return standId;
        }

        public String ingredientKey() {
            return ingredientKey;
        }

        public int bottleCount() {
            return bottleCount;
        }

        public int producedCount() {
            return producedCount;
        }

        public int claimedCount() {
            return claimedCount;
        }

        public int remainingUnclaimed() {
            return producedCount - claimedCount;
        }
    }

    private final List<FurnaceLot> furnaceLots = new ArrayList<>();
    private final List<BrewLot> brewLots = new ArrayList<>();

    public LifeContainerLotModel() {
    }

    // ---- encoding ---------------------------------------------------------

    public synchronized String encode() {
        List<String> lines = new ArrayList<>(furnaceLots.size() + brewLots.size());
        for (FurnaceLot lot : furnaceLots) {
            lines.add(String.join(DELIMITER,
                    "F",
                    lot.lotId.toString(),
                    lot.owner.toString(),
                    lot.furnaceId,
                    lot.inputKey,
                    lot.outputKey == null ? NO_OUTPUT : lot.outputKey,
                    Integer.toString(lot.inputCount),
                    Integer.toString(lot.availableInput),
                    Integer.toString(lot.producedCount),
                    Integer.toString(lot.claimedCount)));
        }
        for (BrewLot lot : brewLots) {
            lines.add(String.join(DELIMITER,
                    "B",
                    lot.lotId.toString(),
                    lot.owner.toString(),
                    lot.standId,
                    lot.ingredientKey,
                    Integer.toString(lot.bottleCount),
                    Integer.toString(lot.producedCount),
                    Integer.toString(lot.claimedCount)));
        }
        return String.join("\n", lines);
    }

    /** Decodes {@link #encode()} output; {@code null}/blank yields an empty model, bad lines are skipped. */
    public static LifeContainerLotModel decode(String encoded) {
        LifeContainerLotModel model = new LifeContainerLotModel();
        if (encoded == null || encoded.isBlank()) {
            return model;
        }
        for (String rawLine : encoded.split("\n")) {
            String line = rawLine.strip();
            if (line.isEmpty()) {
                continue;
            }
            try {
                String[] parts = line.split("\\|", -1);
                if ("F".equals(parts[0])) {
                    FurnaceLot lot = parseFurnaceLot(parts);
                    if (lot != null && model.furnaceLots.size() < MAX_LOTS_PER_MODEL
                            && model.findFurnaceLot(lot.lotId) == null) {
                        model.furnaceLots.add(lot);
                    }
                } else if ("B".equals(parts[0])) {
                    BrewLot lot = parseBrewLot(parts);
                    if (lot != null && model.brewLots.size() < MAX_LOTS_PER_MODEL
                            && model.findBrewLot(lot.lotId) == null) {
                        model.brewLots.add(lot);
                    }
                }
                // unknown kinds are skipped (fail-closed)
            } catch (RuntimeException skipped) {
                // malformed line: skip this line only, never throw
            }
        }
        return model;
    }

    private static FurnaceLot parseFurnaceLot(String[] parts) {
        if (parts.length != 10) {
            return null;
        }
        UUID lotId = parseUuid(parts[1]);
        UUID owner = parseUuid(parts[2]);
        String furnaceId = parts[3].strip();
        String inputKey = normalizeMaterialKey(parts[4]);
        String outputKey = NO_OUTPUT.equals(parts[5].strip()) ? null : normalizeMaterialKey(parts[5]);
        Integer inputCount = parseCount(parts[6]);
        Integer availableInput = parseCount(parts[7]);
        Integer produced = parseCount(parts[8]);
        Integer claimed = parseCount(parts[9]);
        if (lotId == null || owner == null || furnaceId.isEmpty() || !isEncodableId(furnaceId)
                || inputKey == null || !DEFAULT_FURNACE_INPUTS.contains(inputKey)
                || inputCount == null || availableInput == null || produced == null || claimed == null
                || inputCount < 1 || inputCount > MAX_FURNACE_INPUT_PER_LOT
                || availableInput < 0
                || produced < 0 || produced > inputCount
                || (long) produced + availableInput > inputCount
                || claimed < 0 || claimed > produced) {
            return null;
        }
        return new FurnaceLot(lotId, owner, furnaceId, inputKey, outputKey,
                inputCount, availableInput, produced, claimed);
    }

    private static BrewLot parseBrewLot(String[] parts) {
        if (parts.length != 8) {
            return null;
        }
        UUID lotId = parseUuid(parts[1]);
        UUID owner = parseUuid(parts[2]);
        String standId = parts[3].strip();
        String ingredientKey = normalizeMaterialKey(parts[4]);
        Integer bottleCount = parseCount(parts[5]);
        Integer produced = parseCount(parts[6]);
        Integer claimed = parseCount(parts[7]);
        if (lotId == null || owner == null || standId.isEmpty() || !isEncodableId(standId)
                || ingredientKey == null
                || bottleCount == null || produced == null || claimed == null
                || bottleCount < 0 || bottleCount > MAX_BREW_BOTTLES_PER_LOT
                || produced < 0 || produced > bottleCount
                || claimed < 0 || claimed > produced) {
            return null;
        }
        return new BrewLot(lotId, owner, standId, ingredientKey, bottleCount, produced, claimed);
    }

    private static UUID parseUuid(String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value.strip());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Integer parseCount(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(value.strip());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    // ---- furnace lots -----------------------------------------------------

    /**
     * Records manually inserted furnace input. Returns {@code null} (never throws)
     * for a null/blank owner, container id or input key, a non-eligible input,
     * {@code addedCount <= 0}, an unencodable container id, or a full ledger.
     * The latest lot for the same owner + furnace + input is extended when the
     * total stays within {@link #MAX_FURNACE_INPUT_PER_LOT} (checked in
     * {@code long} so huge counts cannot overflow); both {@code inputCount} and
     * {@code availableInput} grow by the added amount. Otherwise a new lot is
     * appended with its input clamped to that cap.
     */
    public synchronized FurnaceLot registerOrExtendFurnaceLot(
            UUID owner, String furnaceId, String inputKey, int addedCount) {
        String containerId = normalizeContainerId(furnaceId);
        String material = normalizeMaterialKey(inputKey);
        if (owner == null || containerId == null || material == null || addedCount <= 0
                || !DEFAULT_FURNACE_INPUTS.contains(material)) {
            return null;
        }
        FurnaceLot latest = latestFurnaceLot(containerId, material, owner);
        if (latest != null && (long) latest.inputCount + addedCount <= MAX_FURNACE_INPUT_PER_LOT) {
            latest.inputCount += addedCount;
            latest.availableInput += addedCount;
            return latest;
        }
        if (furnaceLots.size() >= MAX_LOTS_PER_MODEL) {
            return null;
        }
        int clamped = (int) Math.min((long) addedCount, (long) MAX_FURNACE_INPUT_PER_LOT);
        if (clamped <= 0) {
            return null;
        }
        FurnaceLot lot = new FurnaceLot(owner, containerId, material, clamped);
        furnaceLots.add(lot);
        return lot;
    }

    /**
     * Records input manually taken back out of the furnace input slot: walks
     * lots for furnace + input newest-to-oldest and decrements
     * {@code availableInput} (never below 0). {@code inputCount} and
     * {@code producedCount} are unchanged, so a later automation refill of the
     * slot cannot be attributed to this manual lot. Returns the total amount
     * actually decremented (0 for invalid arguments or nothing available).
     */
    public synchronized int recordManualFurnaceRemoval(String furnaceId, String inputKey, int removedCount) {
        String containerId = normalizeContainerId(furnaceId);
        String material = normalizeMaterialKey(inputKey);
        if (containerId == null || material == null || removedCount <= 0
                || !DEFAULT_FURNACE_INPUTS.contains(material)) {
            return 0;
        }
        long remaining = removedCount;
        long removed = 0;
        for (int i = furnaceLots.size() - 1; i >= 0 && remaining > 0; i--) {
            FurnaceLot lot = furnaceLots.get(i);
            if (!lot.furnaceId.equals(containerId) || !lot.inputKey.equals(material)) {
                continue;
            }
            int taken = (int) Math.min(remaining, (long) lot.availableInput);
            lot.availableInput -= taken;
            removed += taken;
            remaining -= taken;
        }
        return (int) removed;
    }

    /**
     * Invalidates all still-available manual input for a furnace: sets
     * {@code availableInput} to 0 on every lot of the furnace (conflict /
     * automation-touch skip path, where that tick's manual removals could not
     * be applied). {@code inputCount}, {@code producedCount} and
     * {@code claimedCount} are unchanged, so later automation refills can no
     * longer be attributed to these lots; a fresh manual insertion via
     * {@link #registerOrExtendFurnaceLot} recreates available input. Returns
     * the total amount invalidated (sum of the previous available counts).
     */
    public synchronized int invalidateFurnaceAvailable(String furnaceId) {
        String containerId = normalizeContainerId(furnaceId);
        if (containerId == null) {
            return 0;
        }
        long invalidated = 0;
        for (FurnaceLot lot : furnaceLots) {
            if (lot.furnaceId.equals(containerId) && lot.availableInput > 0) {
                invalidated += lot.availableInput;
                lot.availableInput = 0;
            }
        }
        return (int) invalidated;
    }

    /**
     * Adds completed smelt output to the newest lot for furnace + input that
     * still has physically available manual input ({@code availableInput >= count}
     * and production within {@code inputCount}); when the newest lot has no
     * available input left, older lots with capacity are used. On success
     * {@code availableInput} decreases and {@code producedCount} increases by
     * {@code count}. Returns {@code null} without any (partial) addition when
     * no lot qualifies. A non-blank {@code outputKey} (case-normalised)
     * replaces the lot output key.
     */
    public synchronized FurnaceLot recordFurnaceProduced(
            String furnaceId, String inputKey, String outputKey, int count) {
        String containerId = normalizeContainerId(furnaceId);
        String material = normalizeMaterialKey(inputKey);
        if (containerId == null || material == null || count <= 0) {
            return null;
        }
        for (int i = furnaceLots.size() - 1; i >= 0; i--) {
            FurnaceLot lot = furnaceLots.get(i);
            if (!lot.furnaceId.equals(containerId) || !lot.inputKey.equals(material)) {
                continue;
            }
            if (lot.availableInput >= count
                    && (long) lot.producedCount + count <= lot.inputCount) {
                lot.availableInput -= count;
                lot.producedCount += count;
                String output = normalizeMaterialKey(outputKey);
                if (output != null) {
                    lot.outputKey = output;
                }
                return lot;
            }
        }
        return null;
    }

    /**
     * Consumes hand-claimed smelt output: only the lot owner at the lot furnace
     * may claim, at most the still-unclaimed produced count. Returns the amount
     * actually consumed (0 for unknown lot, wrong furnace/owner, or no remainder).
     */
    public synchronized int claimFurnace(UUID lotId, String furnaceId, UUID claimant, int movedCount) {
        String containerId = normalizeContainerId(furnaceId);
        if (lotId == null || containerId == null || claimant == null || movedCount <= 0) {
            return 0;
        }
        FurnaceLot lot = findFurnaceLot(lotId);
        if (lot == null || !lot.furnaceId.equals(containerId) || !lot.owner.equals(claimant)) {
            return 0;
        }
        int claimed = (int) Math.min((long) movedCount, (long) lot.remainingUnclaimed());
        if (claimed <= 0) {
            return 0;
        }
        lot.claimedCount += claimed;
        return claimed;
    }

    // ---- brewing lots -----------------------------------------------------

    /**
     * Ensures a brewing lot for manually staged bottles / ingredient. A
     * negative {@code currentBottleCount} is invalid ({@code null}); values
     * above {@link #MAX_BREW_BOTTLES_PER_LOT} are clamped. When the latest lot
     * for stand + owner + ingredient has produced nothing yet, its bottle
     * count is set to the current staged count (not a monotonic max), so a
     * manual bottle take-out is reflected and a later automation refill
     * cannot exceed the recorded capacity. When only an already-produced lot
     * matches, a new lot is appended with the clamped count. Returns
     * {@code null} for invalid arguments or a full ledger.
     */
    public synchronized BrewLot ensureBrewLot(
            UUID owner, String standId, String ingredientKey, int currentBottleCount) {
        String containerId = normalizeContainerId(standId);
        String ingredient = normalizeMaterialKey(ingredientKey);
        if (owner == null || containerId == null || ingredient == null || currentBottleCount < 0) {
            return null;
        }
        int clamped = Math.min(currentBottleCount, MAX_BREW_BOTTLES_PER_LOT);
        BrewLot latest = latestBrewLot(containerId, ingredient, owner);
        if (latest != null && latest.producedCount == 0) {
            latest.bottleCount = clamped;
            return latest;
        }
        if (brewLots.size() >= MAX_LOTS_PER_MODEL) {
            return null;
        }
        BrewLot lot = new BrewLot(owner, containerId, ingredient, clamped);
        brewLots.add(lot);
        return lot;
    }

    /**
     * Records unstamped bottles manually taken out of the stand: walks lots
     * for the stand newest-to-oldest and decrements {@code bottleCount} for
     * lots that still have unproduced capacity ({@code bottleCount > producedCount}),
     * never below {@code producedCount}. Returns the total actually decremented.
     */
    public synchronized int recordManualBrewBottleRemoval(String standId, int removedCount) {
        String containerId = normalizeContainerId(standId);
        if (containerId == null || removedCount <= 0) {
            return 0;
        }
        long remaining = removedCount;
        long removed = 0;
        for (int i = brewLots.size() - 1; i >= 0 && remaining > 0; i--) {
            BrewLot lot = brewLots.get(i);
            if (!lot.standId.equals(containerId)) {
                continue;
            }
            long capacity = (long) lot.bottleCount - lot.producedCount;
            if (capacity <= 0) {
                continue;
            }
            int taken = (int) Math.min(remaining, capacity);
            lot.bottleCount -= taken;
            removed += taken;
            remaining -= taken;
        }
        return (int) removed;
    }

    /**
     * Invalidates all unproduced bottle capacity for a stand: lowers every
     * lot's {@code bottleCount} to its {@code producedCount} (conflict /
     * automation-touch skip path). {@code producedCount} and
     * {@code claimedCount} are unchanged and the count never drops below
     * produced, so later automation bottle refills cannot be attributed to
     * these lots; fresh manual staging via {@link #ensureBrewLot} recreates
     * capacity. Returns the total amount invalidated (sum of the reductions).
     */
    public synchronized int invalidateBrewAvailable(String standId) {
        String containerId = normalizeContainerId(standId);
        if (containerId == null) {
            return 0;
        }
        long invalidated = 0;
        for (BrewLot lot : brewLots) {
            if (lot.standId.equals(containerId) && lot.bottleCount > lot.producedCount) {
                invalidated += (long) lot.bottleCount - lot.producedCount;
                lot.bottleCount = lot.producedCount;
            }
        }
        return (int) invalidated;
    }

    /**
     * Adds completed brewing output to the newest lot for stand + ingredient
     * that still has bottle capacity; older lots are used when the newest is
     * full. Returns {@code null} without partial addition when no lot
     * qualifies, the count is not positive, or capacity would be exceeded.
     */
    public synchronized BrewLot recordBrewProduced(String standId, String ingredientKey, int count) {
        String containerId = normalizeContainerId(standId);
        String ingredient = normalizeMaterialKey(ingredientKey);
        if (containerId == null || ingredient == null || count <= 0) {
            return null;
        }
        for (int i = brewLots.size() - 1; i >= 0; i--) {
            BrewLot lot = brewLots.get(i);
            if (!lot.standId.equals(containerId) || !lot.ingredientKey.equals(ingredient)) {
                continue;
            }
            if ((long) lot.producedCount + count <= lot.bottleCount) {
                lot.producedCount += count;
                return lot;
            }
        }
        return null;
    }

    /**
     * Stand-only variant of completed brewing output: the newest lot for the
     * stand (any ingredient) with remaining capacity is used, falling back to
     * older lots. {@code outputKeyOptional} is accepted for caller convenience
     * and ignored (bottle output type is not tracked).
     */
    public synchronized BrewLot recordBrewProduced(String standId, int count, String outputKeyOptional) {
        String containerId = normalizeContainerId(standId);
        if (containerId == null || count <= 0) {
            return null;
        }
        for (int i = brewLots.size() - 1; i >= 0; i--) {
            BrewLot lot = brewLots.get(i);
            if (!lot.standId.equals(containerId)) {
                continue;
            }
            if ((long) lot.producedCount + count <= lot.bottleCount) {
                lot.producedCount += count;
                return lot;
            }
        }
        return null;
    }

    /**
     * Consumes hand-claimed brewed bottles: only the lot owner at the lot stand
     * may claim, at most the still-unclaimed produced count.
     */
    public synchronized int claimBrew(UUID lotId, String standId, UUID claimant, int movedCount) {
        String containerId = normalizeContainerId(standId);
        if (lotId == null || containerId == null || claimant == null || movedCount <= 0) {
            return 0;
        }
        BrewLot lot = findBrewLot(lotId);
        if (lot == null || !lot.standId.equals(containerId) || !lot.owner.equals(claimant)) {
            return 0;
        }
        int claimed = (int) Math.min((long) movedCount, (long) lot.remainingUnclaimed());
        if (claimed <= 0) {
            return 0;
        }
        lot.claimedCount += claimed;
        return claimed;
    }

    // ---- queries / removal ------------------------------------------------

    public synchronized FurnaceLot findFurnaceLot(UUID lotId) {
        if (lotId == null) {
            return null;
        }
        for (FurnaceLot lot : furnaceLots) {
            if (lot.lotId.equals(lotId)) {
                return lot;
            }
        }
        return null;
    }

    public synchronized BrewLot findBrewLot(UUID lotId) {
        if (lotId == null) {
            return null;
        }
        for (BrewLot lot : brewLots) {
            if (lot.lotId.equals(lotId)) {
                return lot;
            }
        }
        return null;
    }

    /** Furnace lots in registration order (live lot objects, unmodifiable list copy). */
    public synchronized List<FurnaceLot> furnaceLots() {
        return Collections.unmodifiableList(new ArrayList<>(furnaceLots));
    }

    /** Brew lots in registration order (live lot objects, unmodifiable list copy). */
    public synchronized List<BrewLot> brewLots() {
        return Collections.unmodifiableList(new ArrayList<>(brewLots));
    }

    /** Total still-unclaimed produced count for {@code owner} at {@code furnaceId}. */
    public synchronized int remainingUnclaimedFor(UUID owner, String furnaceId) {
        String containerId = normalizeContainerId(furnaceId);
        if (owner == null || containerId == null) {
            return 0;
        }
        long total = 0;
        for (FurnaceLot lot : furnaceLots) {
            if (lot.owner.equals(owner) && lot.furnaceId.equals(containerId)) {
                total += Math.max(0, lot.remainingUnclaimed());
            }
        }
        return (int) Math.min(total, (long) Integer.MAX_VALUE);
    }

    /** Total still-unclaimed produced count for {@code owner} at {@code standId}. */
    public synchronized int remainingUnclaimedBrewFor(UUID owner, String standId) {
        String containerId = normalizeContainerId(standId);
        if (owner == null || containerId == null) {
            return 0;
        }
        long total = 0;
        for (BrewLot lot : brewLots) {
            if (lot.owner.equals(owner) && lot.standId.equals(containerId)) {
                total += Math.max(0, lot.remainingUnclaimed());
            }
        }
        return (int) Math.min(total, (long) Integer.MAX_VALUE);
    }

    /** Removes every furnace lot for a container (block-break cleanup); returns the removed count. */
    public synchronized int removeFurnaceLotsFor(String furnaceId) {
        String containerId = normalizeContainerId(furnaceId);
        if (containerId == null) {
            return 0;
        }
        int before = furnaceLots.size();
        furnaceLots.removeIf(lot -> lot.furnaceId.equals(containerId));
        return before - furnaceLots.size();
    }

    /** Removes every brew lot for a container (block-break cleanup); returns the removed count. */
    public synchronized int removeBrewLotsFor(String standId) {
        String containerId = normalizeContainerId(standId);
        if (containerId == null) {
            return 0;
        }
        int before = brewLots.size();
        brewLots.removeIf(lot -> lot.standId.equals(containerId));
        return before - brewLots.size();
    }

    // ---- internals --------------------------------------------------------

    private FurnaceLot latestFurnaceLot(String furnaceId, String inputKey, UUID owner) {
        for (int i = furnaceLots.size() - 1; i >= 0; i--) {
            FurnaceLot lot = furnaceLots.get(i);
            if (lot.furnaceId.equals(furnaceId) && lot.inputKey.equals(inputKey)
                    && (owner == null || lot.owner.equals(owner))) {
                return lot;
            }
        }
        return null;
    }

    private BrewLot latestBrewLot(String standId, String ingredientKey, UUID owner) {
        for (int i = brewLots.size() - 1; i >= 0; i--) {
            BrewLot lot = brewLots.get(i);
            if (lot.standId.equals(standId)
                    && (ingredientKey == null || lot.ingredientKey.equals(ingredientKey))
                    && (owner == null || lot.owner.equals(owner))) {
                return lot;
            }
        }
        return null;
    }

    /** Trims and upper-cases a material key; {@code null} when blank or containing {@code |}/newline. */
    static String normalizeMaterialKey(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.strip().toUpperCase(Locale.ROOT);
        return normalized.isEmpty() || !isEncodableId(normalized) ? null : normalized;
    }

    private static String normalizeContainerId(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.strip();
        return normalized.isEmpty() || !isEncodableId(normalized) ? null : normalized;
    }

    private static boolean isEncodableId(String value) {
        return value.indexOf('|') < 0 && value.indexOf('\n') < 0 && value.indexOf('\r') < 0;
    }
}
