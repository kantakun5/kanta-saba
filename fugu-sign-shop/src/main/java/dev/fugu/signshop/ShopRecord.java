package dev.fugu.signshop;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

public final class ShopRecord {
    private final UUID shopId;
    private final UUID ownerId;
    private final String ownerName;
    private final String worldName;
    private final int chestX;
    private final int chestY;
    private final int chestZ;
    private final int signX;
    private final int signY;
    private final int signZ;
    private final ItemStack template;
    private final long unitPriceMinor;
    private final ShopMode mode;
    private final PricingMode pricingMode;
    private final UUID displayEntityId;
    private final UUID priceLabelEntityId;
    private final boolean soldOutNotified;
    private final int cachedStock;

    public ShopRecord(
            UUID shopId,
            UUID ownerId,
            String ownerName,
            String worldName,
            int chestX,
            int chestY,
            int chestZ,
            int signX,
            int signY,
            int signZ,
            ItemStack template,
            long unitPriceMinor,
            ShopMode mode,
            PricingMode pricingMode,
            UUID displayEntityId,
            UUID priceLabelEntityId,
            boolean soldOutNotified) {
        this(
                shopId,
                ownerId,
                ownerName,
                worldName,
                chestX,
                chestY,
                chestZ,
                signX,
                signY,
                signZ,
                template,
                unitPriceMinor,
                mode,
                pricingMode,
                displayEntityId,
                priceLabelEntityId,
                soldOutNotified,
                0);
    }

    public ShopRecord(
            UUID shopId,
            UUID ownerId,
            String ownerName,
            String worldName,
            int chestX,
            int chestY,
            int chestZ,
            int signX,
            int signY,
            int signZ,
            ItemStack template,
            long unitPriceMinor,
            ShopMode mode,
            PricingMode pricingMode,
            UUID displayEntityId,
            UUID priceLabelEntityId,
            boolean soldOutNotified,
            int cachedStock) {
        this.shopId = Objects.requireNonNull(shopId, "shopId");
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId");
        this.ownerName = Objects.requireNonNull(ownerName, "ownerName");
        this.worldName = Objects.requireNonNull(worldName, "worldName");
        this.chestX = chestX;
        this.chestY = chestY;
        this.chestZ = chestZ;
        this.signX = signX;
        this.signY = signY;
        this.signZ = signZ;
        this.template = template == null ? null : template.clone();
        this.unitPriceMinor = unitPriceMinor;
        this.mode = mode == null ? ShopMode.SELL : mode;
        this.pricingMode = pricingMode == null ? PricingMode.MANUAL : pricingMode;
        this.displayEntityId = displayEntityId;
        this.priceLabelEntityId = priceLabelEntityId;
        this.soldOutNotified = soldOutNotified;
        this.cachedStock = Math.max(0, cachedStock);
    }

    public ShopRecord withSign(int x, int y, int z) {
        return new ShopRecord(
                shopId,
                ownerId,
                ownerName,
                worldName,
                chestX,
                chestY,
                chestZ,
                x,
                y,
                z,
                template,
                unitPriceMinor,
                mode,
                pricingMode,
                displayEntityId,
                priceLabelEntityId,
                soldOutNotified,
                cachedStock);
    }

    public ShopRecord withFloatingEntities(UUID itemDisplayId, UUID priceLabelId) {
        return new ShopRecord(
                shopId,
                ownerId,
                ownerName,
                worldName,
                chestX,
                chestY,
                chestZ,
                signX,
                signY,
                signZ,
                template,
                unitPriceMinor,
                mode,
                pricingMode,
                itemDisplayId,
                priceLabelId,
                soldOutNotified,
                cachedStock);
    }

    public ShopRecord withMode(ShopMode newMode) {
        return new ShopRecord(
                shopId,
                ownerId,
                ownerName,
                worldName,
                chestX,
                chestY,
                chestZ,
                signX,
                signY,
                signZ,
                template,
                unitPriceMinor,
                newMode == null ? ShopMode.SELL : newMode,
                pricingMode,
                displayEntityId,
                priceLabelEntityId,
                soldOutNotified,
                0);
    }

    public ShopRecord withOffer(ItemStack newTemplate, long newUnitPriceMinor, PricingMode newPricing) {
        return new ShopRecord(
                shopId,
                ownerId,
                ownerName,
                worldName,
                chestX,
                chestY,
                chestZ,
                signX,
                signY,
                signZ,
                newTemplate,
                newUnitPriceMinor,
                mode,
                newPricing == null ? PricingMode.MANUAL : newPricing,
                displayEntityId,
                priceLabelEntityId,
                soldOutNotified,
                0);
    }

    public UUID shopId() {
        return shopId;
    }

    public boolean soldOutNotified() {
        return soldOutNotified;
    }

    public int cachedStock() {
        return cachedStock;
    }

    public ShopRecord withCachedStock(int stock) {
        int safe = Math.max(0, stock);
        if (safe == this.cachedStock) {
            return this;
        }
        return new ShopRecord(
                shopId,
                ownerId,
                ownerName,
                worldName,
                chestX,
                chestY,
                chestZ,
                signX,
                signY,
                signZ,
                template,
                unitPriceMinor,
                mode,
                pricingMode,
                displayEntityId,
                priceLabelEntityId,
                soldOutNotified,
                safe);
    }

    public ShopRecord withSoldOutNotified(boolean notified) {
        return new ShopRecord(
                shopId,
                ownerId,
                ownerName,
                worldName,
                chestX,
                chestY,
                chestZ,
                signX,
                signY,
                signZ,
                template,
                unitPriceMinor,
                mode,
                pricingMode,
                displayEntityId,
                priceLabelEntityId,
                notified,
                cachedStock);
    }

    public UUID ownerId() {
        return ownerId;
    }

    public String ownerName() {
        return ownerName;
    }

    public String worldName() {
        return worldName;
    }

    public int chestX() {
        return chestX;
    }

    public int chestY() {
        return chestY;
    }

    public int chestZ() {
        return chestZ;
    }

    public int signX() {
        return signX;
    }

    public int signY() {
        return signY;
    }

    public int signZ() {
        return signZ;
    }

    public ItemStack template() {
        return template == null ? null : template.clone();
    }

    public long unitPriceMinor() {
        return unitPriceMinor;
    }

    public ShopMode mode() {
        return mode;
    }

    public PricingMode pricingMode() {
        return pricingMode;
    }

    public Optional<UUID> displayEntityId() {
        return Optional.ofNullable(displayEntityId);
    }

    public Optional<UUID> priceLabelEntityId() {
        return Optional.ofNullable(priceLabelEntityId);
    }

    public Location chestLocation() {
        if (Bukkit.getServer() == null) {
            return null;
        }
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            return null;
        }
        return new Location(world, chestX, chestY, chestZ);
    }

    public Location signLocation() {
        if (Bukkit.getServer() == null) {
            return null;
        }
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            return null;
        }
        return new Location(world, signX, signY, signZ);
    }

    public boolean isChest(Block block) {
        return block != null
                && block.getWorld().getName().equals(worldName)
                && block.getX() == chestX
                && block.getY() == chestY
                && block.getZ() == chestZ;
    }

    public boolean isSign(Block block) {
        return block != null
                && block.getWorld().getName().equals(worldName)
                && block.getX() == signX
                && block.getY() == signY
                && block.getZ() == signZ
                && !(signX == chestX && signY == chestY && signZ == chestZ);
    }

    public boolean hasDistinctSign() {
        return !(signX == chestX && signY == chestY && signZ == chestZ);
    }
}
