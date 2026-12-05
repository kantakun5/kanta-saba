package dev.fugu.rpg.hunt;

import java.util.List;
import java.util.UUID;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Fired when a Hunt boss encounter concludes in defeat (including scripted death clips). */
public final class HuntBossDefeatedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final String encounterId;
    private final UUID bossId;
    private final LivingEntity boss;
    private final HuntKitKind kitKind;
    private final boolean scriptedDefeat;
    private final List<UUID> eligiblePlayers;

    public HuntBossDefeatedEvent(
            String encounterId,
            UUID bossId,
            LivingEntity boss,
            HuntKitKind kitKind,
            boolean scriptedDefeat,
            List<UUID> eligiblePlayers) {
        this.encounterId = encounterId;
        this.bossId = bossId;
        this.boss = boss;
        this.kitKind = kitKind;
        this.scriptedDefeat = scriptedDefeat;
        this.eligiblePlayers = eligiblePlayers == null ? List.of() : List.copyOf(eligiblePlayers);
    }

    public String encounterId() {
        return encounterId;
    }

    public UUID bossId() {
        return bossId;
    }

    public LivingEntity boss() {
        return boss;
    }

    public HuntKitKind kitKind() {
        return kitKind;
    }

    public boolean scriptedDefeat() {
        return scriptedDefeat;
    }

    public List<UUID> eligiblePlayers() {
        return eligiblePlayers;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
