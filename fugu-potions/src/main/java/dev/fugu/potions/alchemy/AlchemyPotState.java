package dev.fugu.potions.alchemy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionType;

/**
 * Runtime state for an active physical Forbidden Alchemy Cauldron.
 */
public final class AlchemyPotState {
    public static final int MAX_BASE_BOTTLES = 3;
    public static final int MAX_INGREDIENTS = AlchemyRecipeCatalog.MAX_CAULDRON_INGREDIENTS;

    private PotionType baseType = PotionType.WATER;
    private AlchemyRecipeCatalog.VanillaForm baseForm = AlchemyRecipeCatalog.VanillaForm.NORMAL;
    private final List<ItemStack> baseSnapshots = new ArrayList<>();
    private final List<String> ingredients = new ArrayList<>();
    private final List<ItemStack> ingredientSnapshots = new ArrayList<>();
    private final List<UUID> itemDisplayUuids = new ArrayList<>();
    private UUID textDisplayUuid;
    private UUID ownerUuid;
    private boolean stirring;
    private boolean autoStir;
    private AlchemyStirMinigame stirMinigame;
    private long stirStartedAtMs;
    private long stirTick;
    private int plannedOutputCount = 1;

    public boolean isEmpty() {
        return baseSnapshots.isEmpty() && ingredients.isEmpty();
    }

    public PotionType baseType() {
        return baseType;
    }

    public AlchemyRecipeCatalog.VanillaForm baseForm() {
        return baseForm;
    }

    public AlchemyRecipeCatalog.BaseSpec baseSpec() {
        return new AlchemyRecipeCatalog.BaseSpec(baseType, baseForm, false);
    }

    public int baseBottleCount() {
        return baseSnapshots.size();
    }

    public boolean canAddBaseBottle(PotionType type, AlchemyRecipeCatalog.VanillaForm form) {
        if (type == null || form == null || baseSnapshots.size() >= MAX_BASE_BOTTLES) {
            return false;
        }
        if (baseSnapshots.isEmpty()) {
            return true;
        }
        return baseType == type && baseForm == form;
    }

    public void addBaseBottle(
            PotionType type, AlchemyRecipeCatalog.VanillaForm form, ItemStack snapshot, UUID displayUuid) {
        if (baseSnapshots.isEmpty()) {
            this.baseType = type;
            this.baseForm = form;
        }
        baseSnapshots.add(snapshot.clone());
        if (displayUuid != null) {
            itemDisplayUuids.add(displayUuid);
        }
    }

    public boolean canAddIngredient() {
        return ingredients.size() < MAX_INGREDIENTS;
    }

    public void addIngredient(String normalizedKey, ItemStack snapshot, UUID displayUuid) {
        ingredients.add(normalizedKey);
        ingredientSnapshots.add(snapshot.clone());
        if (displayUuid != null) {
            itemDisplayUuids.add(displayUuid);
        }
    }

    public List<String> ingredients() {
        return Collections.unmodifiableList(ingredients);
    }

    public int ingredientCount() {
        return ingredients.size();
    }

    public int totalVisualCount() {
        return itemDisplayUuids.size();
    }

    public List<UUID> itemDisplayUuids() {
        return Collections.unmodifiableList(itemDisplayUuids);
    }

    public UUID textDisplayUuid() {
        return textDisplayUuid;
    }

    public void setTextDisplayUuid(UUID textDisplayUuid) {
        this.textDisplayUuid = textDisplayUuid;
    }

    public UUID ownerUuid() {
        return ownerUuid;
    }

    public void setOwnerUuid(UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
    }

    public boolean isStirring() {
        return stirring;
    }

    public boolean isAutoStir() {
        return autoStir;
    }

    public AlchemyStirMinigame stirMinigame() {
        return stirMinigame;
    }

    public long stirStartedAtMs() {
        return stirStartedAtMs;
    }

    public long incrementStirTick() {
        return ++stirTick;
    }

    public int plannedOutputCount() {
        return plannedOutputCount;
    }

    public void beginStir(
            UUID ownerUuid, long nowMs, boolean autoStir, int plannedOutputCount) {
        this.ownerUuid = ownerUuid;
        this.stirring = true;
        this.autoStir = autoStir;
        this.stirStartedAtMs = nowMs;
        this.stirTick = 0L;
        this.plannedOutputCount = Math.max(1, Math.min(MAX_BASE_BOTTLES, plannedOutputCount));
        this.stirMinigame = autoStir ? null : new AlchemyStirMinigame(nowMs);
    }

    public List<ItemStack> refundSnapshots() {
        ArrayList<ItemStack> out = new ArrayList<>(baseSnapshots.size() + ingredientSnapshots.size());
        for (ItemStack base : baseSnapshots) {
            out.add(base.clone());
        }
        for (ItemStack ing : ingredientSnapshots) {
            out.add(ing.clone());
        }
        return out;
    }

    public void clearAll() {
        baseType = PotionType.WATER;
        baseForm = AlchemyRecipeCatalog.VanillaForm.NORMAL;
        baseSnapshots.clear();
        ingredients.clear();
        ingredientSnapshots.clear();
        itemDisplayUuids.clear();
        textDisplayUuid = null;
        stirring = false;
        autoStir = false;
        stirMinigame = null;
        stirStartedAtMs = 0L;
        stirTick = 0L;
        plannedOutputCount = 1;
    }
}
