package dev.fugu.potions.alchemy;

import dev.fugu.potions.PotionItems;
import dev.fugu.potions.PotionKind;
import dev.fugu.potions.PotionTuning;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Bridge interface between {@code dev.fugu.potions.alchemy} and package-private core classes in
 * {@code dev.fugu.potions} ({@code PotionService}, {@code PotionCatalog}, {@code PotionBrewRules}).
 */
public interface AlchemyHost {
    JavaPlugin plugin();

    PotionItems items();

    PotionTuning tuning();

    ItemStack createFuguPotion(PotionKind kind, int count, boolean concentrated);

    PotionKind kindOf(ItemStack stack);

    boolean isConcentrated(ItemStack stack);

    ItemStack createCauldronItem(int count);

    boolean isAlchemyCauldronItem(ItemStack stack);

    boolean blocksVanillaModifier(boolean fuguPotion, String ingredientMaterial);

    boolean isKindEnabled(PotionKind kind);

    long shopPrice(PotionKind kind);

    void drink(Player player, PotionKind kind, boolean concentrated);

    List<PotionKind> discardAll(Player player);

    boolean clearKind(Player player, PotionKind kind);

    Map<PotionKind, Long> activeRemainingMillis(Player player);

    Component chatComponent(String text);

    default int maxFurnacesPerPlayer() {
        return AlchemyCauldronManager.DEFAULT_MAX_FURNACES_PER_PLAYER;
    }

    boolean grantCompletionReward(
            UUID playerId,
            String playerName,
            Consumer<Boolean> onConfirmedAnyThread,
            Consumer<Boolean> onGrantedMain,
            Runnable onFailedMain);
}
