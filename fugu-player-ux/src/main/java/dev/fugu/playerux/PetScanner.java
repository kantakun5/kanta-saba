package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sittable;
import org.bukkit.entity.Tameable;

/** Scans owned loaded pets in the player's world and safely recalls them. */
final class PetScanner {
    private PetScanner() {}

    record PetInfo(
            UUID entityId,
            String name,
            String speciesJa,
            double health,
            double maxHealth,
            double distance,
            boolean sitting,
            boolean horseFamily,
            boolean canGear,
            Material icon) {}

    record CallResult(boolean ok, String message) {}

    static List<PetInfo> scanSameWorld(Player player) {
        if (player == null || player.getWorld() == null) {
            return List.of();
        }
        World world = player.getWorld();
        UUID ownerId = player.getUniqueId();
        var origin = player.getLocation();
        List<PetInfo> list = new ArrayList<>();
        for (LivingEntity living : world.getLivingEntities()) {
            if (living == null || living.isDead() || !living.isValid()) {
                continue;
            }
            if (!PetInteractListener.isOwner(living, ownerId)) {
                continue;
            }
            String speciesJa = speciesNameJa(living.getType());
            String name = resolveName(living, speciesJa);
            AttributeInstance maxAttr = living.getAttribute(Attribute.MAX_HEALTH);
            double maxHp = maxAttr != null ? maxAttr.getValue() : 20.0d;
            double hp = Math.min(maxHp, Math.max(0.0d, living.getHealth()));
            double dist = living.getLocation().distance(origin);
            boolean sitting = living instanceof Sittable s && s.isSitting();
            boolean horseFamily = living instanceof AbstractHorse || PetSpecies.isHorseFamily(living.getType());
            boolean canGear = !horseFamily && PetSpecies.canHaveGear(living.getType(), living instanceof Tameable);
            list.add(
                    new PetInfo(
                            living.getUniqueId(),
                            name,
                            speciesJa,
                            hp,
                            maxHp,
                            dist,
                            sitting,
                            horseFamily,
                            canGear,
                            iconFor(living.getType(), horseFamily)));
        }
        list.sort(Comparator.comparingDouble(PetInfo::distance));
        return List.copyOf(list);
    }

    static CallResult callPet(Player player, UUID petId) {
        if (player == null || petId == null) {
            return new CallResult(false, "ペットが選択されていません");
        }
        Entity entity = Bukkit.getEntity(petId);
        if (!(entity instanceof LivingEntity living) || living.isDead() || !living.isValid()) {
            return new CallResult(false, "選択中のペットがロードされていないか生存していません");
        }
        if (!PetInteractListener.isOwner(living, player.getUniqueId())) {
            return new CallResult(false, "あなたのペットではありません");
        }
        if (player.getWorld() == null || !living.getWorld().equals(player.getWorld())) {
            return new CallResult(false, "同じワールドにいるペットのみ呼び寄せできます");
        }
        if (living instanceof Sittable sittable && sittable.isSitting()) {
            sittable.setSitting(false);
        }
        if (living.isInsideVehicle()) {
            living.leaveVehicle();
        }
        if (!living.teleport(player.getLocation())) {
            return new CallResult(false, "ペットの呼び寄せテレポートに失敗しました");
        }
        String name = resolveName(living, speciesNameJa(living.getType()));
        return new CallResult(true, name + " を足元へ呼び寄せました");
    }

    static LivingEntity resolveOwnedGearPet(Player player, UUID petId) {
        if (player == null || petId == null) {
            return null;
        }
        Entity entity = Bukkit.getEntity(petId);
        if (!(entity instanceof LivingEntity living) || living.isDead() || !living.isValid()) {
            return null;
        }
        if (!PetInteractListener.isOwner(living, player.getUniqueId())) {
            return null;
        }
        if (living instanceof AbstractHorse || PetSpecies.isHorseFamily(living.getType())) {
            return null;
        }
        if (!PetSpecies.canHaveGear(living.getType(), living instanceof Tameable)) {
            return null;
        }
        return living;
    }

    static String resolveName(LivingEntity living, String fallback) {
        Component custom = living.customName();
        if (custom != null) {
            String plain = PlainTextComponentSerializer.plainText().serialize(custom).trim();
            if (!plain.isEmpty()) {
                return plain;
            }
        }
        return fallback;
    }

    static String speciesNameJa(EntityType type) {
        if (type == null) {
            return "ペット";
        }
        return switch (type) {
            case WOLF -> "オオカミ";
            case CAT -> "ネコ";
            case PARROT -> "オウム";
            case FOX -> "キツネ";
            case HORSE -> "ウマ";
            case DONKEY -> "ロバ";
            case MULE -> "ラバ";
            case LLAMA -> "ラマ";
            case TRADER_LLAMA -> "行商ラマ";
            case CAMEL -> "ラクダ";
            case SKELETON_HORSE -> "スケルトンホース";
            case ZOMBIE_HORSE -> "ゾンビホース";
            default -> type.name();
        };
    }

    private static Material iconFor(EntityType type, boolean horseFamily) {
        if (horseFamily) {
            return Material.SADDLE;
        }
        if (type == null) {
            return Material.LEAD;
        }
        return switch (type) {
            case WOLF -> Material.BONE;
            case CAT -> Material.COD;
            case PARROT -> Material.FEATHER;
            case FOX -> Material.SWEET_BERRIES;
            default -> Material.LEAD;
        };
    }
}
