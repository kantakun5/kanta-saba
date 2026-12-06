package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
import org.junit.jupiter.api.Test;

/** B-133: Raid / Hunt bosses keep their own name; the text display only appends HP. */
final class HealthNametagExternalBossTest {
    private static final class MobStub {
        final Set<String> tags = new LinkedHashSet<>();
        final AtomicReference<Component> name = new AtomicReference<>();
        final AtomicInteger nameWrites = new AtomicInteger();
        final AtomicInteger visibilityWrites = new AtomicInteger();
        final UUID id = UUID.randomUUID();
        double health = 50.0;
        LivingEntity entity;

        MobStub(String... tags) {
            this.tags.addAll(Set.of(tags));
            entity =
                    (LivingEntity)
                            Proxy.newProxyInstance(
                                    LivingEntity.class.getClassLoader(),
                                    new Class<?>[] {LivingEntity.class, Enemy.class},
                                    (p, m, a) -> handle(m.getName(), a));
        }

        private Object handle(String method, Object[] args) {
            switch (method) {
                case "getScoreboardTags":
                    return tags;
                case "hasScoreboardTag":
                    return tags.contains((String) args[0]);
                case "customName":
                    if (args == null || args.length == 0) {
                        return name.get();
                    }
                    name.set((Component) args[0]);
                    nameWrites.incrementAndGet();
                    return null;
                case "setCustomNameVisible":
                    visibilityWrites.incrementAndGet();
                    return null;
                case "isDead":
                    return false;
                case "isValid":
                    return true;
                case "getHealth":
                    return health;
                case "getUniqueId":
                    return id;
                case "getAttribute":
                    return null;
                case "getType":
                    return org.bukkit.entity.EntityType.ZOMBIE;
                case "hashCode":
                    return id.hashCode();
                case "equals":
                    return false;
                case "toString":
                    return "MobStub";
                default:
                    return defaultValue(findReturnType(method));
            }
        }
    }

    private static Class<?> findReturnType(String method) {
        try {
            return LivingEntity.class.getMethod(method).getReturnType();
        } catch (NoSuchMethodException | SecurityException ex) {
            return Object.class;
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    @Test
    void externalTagsAreRecognised() {
        assertTrue(HealthNametag.isExternallyManagedBoss(new MobStub("fugu_raid_mob").entity));
        assertTrue(HealthNametag.isExternallyManagedBoss(new MobStub("fugu_raid_elite").entity));
        assertTrue(HealthNametag.isExternallyManagedBoss(new MobStub("fugu_hunt_boss").entity));
        assertTrue(
                HealthNametag.isExternallyManagedBoss(
                        new MobStub("unrelated", "fugu_hunt_boss").entity),
                "extra tags must not hide the boss tag");
        assertFalse(HealthNametag.isExternallyManagedBoss(new MobStub("fugu_crazy_mob").entity));
        assertFalse(HealthNametag.isExternallyManagedBoss(new MobStub().entity));
        assertFalse(HealthNametag.isExternallyManagedBoss(null));
    }

    @Test
    void refreshNeverOverwritesAnExternalBossName() {
        MobStub raid = new MobStub("fugu_raid_elite");
        raid.name.set(Component.text("レイドエリート"));
        HealthNametag.refreshEntityName(raid.entity);
        assertEquals(0, raid.nameWrites.get(), "raid names must stay untouched");
        assertEquals(0, raid.visibilityWrites.get(), "customNameVisible must stay untouched");
        assertEquals("レイドエリート", plain(raid.name.get()));

        HealthNametag.refreshEntityName(raid.entity, Component.text("❤ 10/20"));
        assertEquals(0, raid.nameWrites.get());
        assertEquals(0, raid.visibilityWrites.get());
    }

    @Test
    void refreshStillLabelsOrdinaryMobs() {
        MobStub plainMob = new MobStub();
        HealthNametag.refreshEntityName(plainMob.entity, Component.text("❤ 50/50"));
        assertEquals(1, plainMob.nameWrites.get());
        assertEquals(1, plainMob.visibilityWrites.get());
        assertEquals("❤ 50/50", plain(plainMob.name.get()));
    }

    @Test
    void displayLabelPrefixesTheOriginalBossName() {
        assertEquals(
                "チョガス ❤ 50/50",
                plain(HealthNametag.bossLabel(Component.text("チョガス"), 50, 50)));
        assertEquals("❤ 50/50", plain(HealthNametag.bossLabel(null, 50, 50)));
        assertEquals(
                "レイドエリート ❤ 3/250",
                plain(HealthNametag.bossLabel(Component.text("レイドエリート"), 3, 250)));
    }

    private static String plain(Component component) {
        StringBuilder sb = new StringBuilder();
        if (component != null) {
            appendPlain(component, sb);
        }
        return sb.toString();
    }

    private static void appendPlain(Component component, StringBuilder sb) {
        if (component instanceof TextComponent text) {
            sb.append(text.content());
        }
        for (Component child : component.children()) {
            appendPlain(child, sb);
        }
    }
}
