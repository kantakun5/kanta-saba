package dev.fugu.cooking.station;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.RecipeMatcher;
import dev.fugu.cooking.items.ItemTokenResolver;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.inventory.ItemStack;

/**
 * Mutable per-station cooking state holding added ingredients (up to 5 main + 2 seasonings),
 * active cook session metadata, async AI recipe future, and the 10s Epic/Legendary fish guard.
 */
public final class CookingPotState {
    public static final int MAX_MAIN_INGREDIENTS = 5;
    public static final int MAX_SEASONINGS = 2;
    public static final long FISH_CONFIRM_TIMEOUT_MS = 10_000L;
    public static final long FISH_CONFIRM_MIN_DELAY_MS = 250L;

    public record AddedIngredient(
            ItemTokenResolver.ResolvedItem resolved,
            ItemStack returnSnapshot,
            boolean refundable,
            UUID displayEntityUuid) {

        public AddedIngredient {
            Objects.requireNonNull(resolved, "resolved");
            returnSnapshot = returnSnapshot == null ? null : singleClone(returnSnapshot);
        }

        public boolean isSeasoning() {
            return resolved.token().kind() == IngredientToken.Kind.SEASONING;
        }

        private static ItemStack singleClone(ItemStack stack) {
            ItemStack copy = stack.clone();
            copy.setAmount(1);
            return copy;
        }
    }

    public record PendingFishConfirm(
            UUID playerUuid,
            IngredientToken fishToken,
            String fishDisplayName,
            ItemStack itemSnapshot,
            boolean fromDrop,
            long createdAtMs,
            long expiresAtMs) {

        public PendingFishConfirm {
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(fishToken, "fishToken");
            fishDisplayName = Objects.requireNonNullElse(fishDisplayName, "");
            itemSnapshot = itemSnapshot == null ? null : itemSnapshot.clone();
        }

        public boolean isExpired(long nowMs) {
            return nowMs > expiresAtMs;
        }

        public boolean isReadyToConfirm(long nowMs) {
            return nowMs >= createdAtMs + FISH_CONFIRM_MIN_DELAY_MS;
        }

        public boolean matches(UUID playerUuid, IngredientToken token, long nowMs) {
            return !isExpired(nowMs)
                    && isReadyToConfirm(nowMs)
                    && Objects.equals(this.playerUuid, playerUuid)
                    && Objects.equals(this.fishToken, token);
        }
    }

    private final List<AddedIngredient> ingredients = new ArrayList<>();
    private boolean cooking;
    private UUID ownerUuid;
    private String ownerName = "";
    private long startedAtMs;
    private boolean soulCampfire;
    private RecipeMatcher.MatchResult matchResult;
    private FishBonusLogic.FishEvaluation fishEvaluation = FishBonusLogic.FishEvaluation.NONE;
    private CompletableFuture<AiRecipeRecord> aiFuture;
    private PendingFishConfirm pendingFishConfirm;

    public List<AddedIngredient> ingredients() {
        return Collections.unmodifiableList(ingredients);
    }

    public int totalCount() {
        return ingredients.size();
    }

    public int mainIngredientCount() {
        int count = 0;
        for (AddedIngredient item : ingredients) {
            if (!item.isSeasoning()) {
                count++;
            }
        }
        return count;
    }

    public int seasoningCount() {
        int count = 0;
        for (AddedIngredient item : ingredients) {
            if (item.isSeasoning()) {
                count++;
            }
        }
        return count;
    }

    public boolean isEmpty() {
        return ingredients.isEmpty();
    }

    public boolean canAdd(ItemTokenResolver.ResolvedItem resolved) {
        if (cooking || resolved == null) {
            return false;
        }
        if (resolved.token().kind() == IngredientToken.Kind.SEASONING) {
            return seasoningCount() < MAX_SEASONINGS;
        }
        return mainIngredientCount() < MAX_MAIN_INGREDIENTS;
    }

    public boolean addIngredient(
            ItemTokenResolver.ResolvedItem resolved,
            ItemStack returnSnapshot,
            boolean refundable,
            UUID displayEntityUuid) {
        if (!canAdd(resolved)) {
            return false;
        }
        ingredients.add(new AddedIngredient(resolved, returnSnapshot, refundable, displayEntityUuid));
        return true;
    }

    public List<IngredientToken> tokens() {
        List<IngredientToken> out = new ArrayList<>(ingredients.size());
        for (AddedIngredient item : ingredients) {
            out.add(item.resolved().token());
        }
        return List.copyOf(out);
    }

    public List<FishBonusLogic.FishInput> fishInputs() {
        List<FishBonusLogic.FishInput> out = new ArrayList<>();
        for (AddedIngredient item : ingredients) {
            item.resolved().fishInput().ifPresent(fi -> {
                if (fi.catcherName().isEmpty() && !item.resolved().catcherName().isEmpty()) {
                    out.add(new FishBonusLogic.FishInput(
                            fi.fishId(),
                            fi.rarity(),
                            fi.sizeCm(),
                            fi.weightKg(),
                            fi.catcherUuid(),
                            item.resolved().catcherName(),
                            fi.caughtAtMs()));
                } else {
                    out.add(fi);
                }
            });
        }
        return List.copyOf(out);
    }

    public List<ItemStack> refundSnapshots() {
        List<ItemStack> out = new ArrayList<>();
        for (AddedIngredient item : ingredients) {
            if (item.refundable() && item.returnSnapshot() != null) {
                out.add(item.returnSnapshot().clone());
            }
        }
        return List.copyOf(out);
    }

    public List<UUID> displayEntityUuids() {
        List<UUID> out = new ArrayList<>();
        for (AddedIngredient item : ingredients) {
            if (item.displayEntityUuid() != null) {
                out.add(item.displayEntityUuid());
            }
        }
        return List.copyOf(out);
    }

    public List<AddedIngredient> clearIngredients() {
        List<AddedIngredient> copy = List.copyOf(ingredients);
        ingredients.clear();
        return copy;
    }

    public boolean isCooking() {
        return cooking;
    }

    public UUID ownerUuid() {
        return ownerUuid;
    }

    public void setOwnerUuid(UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
    }

    public String ownerName() {
        return ownerName;
    }

    public long startedAtMs() {
        return startedAtMs;
    }

    public boolean isSoulCampfire() {
        return soulCampfire;
    }

    public RecipeMatcher.MatchResult matchResult() {
        return matchResult;
    }

    public FishBonusLogic.FishEvaluation fishEvaluation() {
        return fishEvaluation;
    }

    public CompletableFuture<AiRecipeRecord> aiFuture() {
        return aiFuture;
    }

    public void beginCooking(
            UUID ownerUuid,
            String ownerName,
            long startedAtMs,
            boolean soulCampfire,
            RecipeMatcher.MatchResult matchResult,
            FishBonusLogic.FishEvaluation fishEvaluation,
            CompletableFuture<AiRecipeRecord> aiFuture) {
        this.cooking = true;
        this.ownerUuid = Objects.requireNonNull(ownerUuid, "ownerUuid");
        this.ownerName = Objects.requireNonNullElse(ownerName, "");
        this.startedAtMs = startedAtMs;
        this.soulCampfire = soulCampfire;
        this.matchResult = Objects.requireNonNull(matchResult, "matchResult");
        this.fishEvaluation = fishEvaluation == null ? FishBonusLogic.FishEvaluation.NONE : fishEvaluation;
        this.aiFuture = aiFuture;
        this.pendingFishConfirm = null;
    }

    public void resetCookingState() {
        this.cooking = false;
        this.startedAtMs = 0L;
        this.soulCampfire = false;
        this.matchResult = null;
        this.fishEvaluation = FishBonusLogic.FishEvaluation.NONE;
        this.aiFuture = null;
    }

    public PendingFishConfirm setPendingFishConfirm(
            UUID playerUuid,
            IngredientToken fishToken,
            String fishDisplayName,
            ItemStack itemSnapshot,
            boolean fromDrop,
            long nowMs) {
        this.pendingFishConfirm = new PendingFishConfirm(
                playerUuid,
                fishToken,
                fishDisplayName,
                itemSnapshot,
                fromDrop,
                nowMs,
                nowMs + FISH_CONFIRM_TIMEOUT_MS);
        return this.pendingFishConfirm;
    }

    public Optional<PendingFishConfirm> validPendingFishConfirm(UUID playerUuid, long nowMs) {
        if (pendingFishConfirm == null) {
            return Optional.empty();
        }
        if (pendingFishConfirm.isExpired(nowMs)) {
            pendingFishConfirm = null;
            return Optional.empty();
        }
        if (playerUuid != null && !playerUuid.equals(pendingFishConfirm.playerUuid())) {
            return Optional.empty();
        }
        return Optional.of(pendingFishConfirm);
    }

    public boolean consumeValidPendingFishConfirm(
            UUID playerUuid, IngredientToken fishToken, long nowMs) {
        if (pendingFishConfirm == null) {
            return false;
        }
        if (pendingFishConfirm.isExpired(nowMs)) {
            pendingFishConfirm = null;
            return false;
        }
        if (pendingFishConfirm.matches(playerUuid, fishToken, nowMs)) {
            pendingFishConfirm = null;
            return true;
        }
        return false;
    }

    public boolean clearPendingFishConfirmFor(UUID playerUuid) {
        if (pendingFishConfirm != null && pendingFishConfirm.playerUuid().equals(playerUuid)) {
            pendingFishConfirm = null;
            return true;
        }
        return false;
    }

    public void clearPendingFishConfirm() {
        this.pendingFishConfirm = null;
    }

    public static boolean requiresFishGuard(ItemTokenResolver.ResolvedItem resolved) {
        if (resolved == null || resolved.fishInput().isEmpty()) {
            return false;
        }
        return FishBonusLogic.requiresConfirmationGuard(resolved.fishInput().get());
    }
}
