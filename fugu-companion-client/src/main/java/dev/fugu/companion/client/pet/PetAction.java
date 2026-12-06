package dev.fugu.companion.client.pet;

import java.util.Locale;
import java.util.Set;

/** Client-to-server pet terminal action sent over {@code fugu:pet_c2s} ({@code FPA1} v1). */
public record PetAction(String type, String petId, String arg, long generation) {

    public static final int MAX_PET_ID_CHARS = 64;
    public static final int MAX_ARG_CHARS = 64;

    public static final String TYPE_SELECT_PET = "SELECT_PET";
    public static final String TYPE_SET_TAB = "SET_TAB";
    public static final String TYPE_SET_BEHAVIOR = "SET_BEHAVIOR";
    public static final String TYPE_TOGGLE_SIT = "TOGGLE_SIT";
    public static final String TYPE_CALL_PET = "CALL_PET";
    public static final String TYPE_CARRY = "CARRY";
    public static final String TYPE_BACKPACK = "BACKPACK";
    public static final String TYPE_DISMOUNT = "DISMOUNT";
    public static final String TYPE_FEED_TREAT = "FEED_TREAT";
    public static final String TYPE_OPEN_GEAR = "OPEN_GEAR";
    public static final String TYPE_REVIVE_PET = "REVIVE_PET";
    public static final String TYPE_RECLAIM_SOUL_GEAR = "RECLAIM_SOUL_GEAR";
    public static final String TYPE_RELEASE_PET = "RELEASE_PET";
    public static final String TYPE_TOGGLE_HUD = "TOGGLE_HUD";
    public static final String TYPE_SWITCH_CLASSIC = "SWITCH_CLASSIC";
    public static final String TYPE_CLOSE = "CLOSE";

    private static final Set<String> VALID_TYPES =
            Set.of(
                    TYPE_SELECT_PET,
                    TYPE_SET_TAB,
                    TYPE_SET_BEHAVIOR,
                    TYPE_TOGGLE_SIT,
                    TYPE_CALL_PET,
                    TYPE_CARRY,
                    TYPE_BACKPACK,
                    TYPE_DISMOUNT,
                    TYPE_FEED_TREAT,
                    TYPE_OPEN_GEAR,
                    TYPE_REVIVE_PET,
                    TYPE_RECLAIM_SOUL_GEAR,
                    TYPE_RELEASE_PET,
                    TYPE_TOGGLE_HUD,
                    TYPE_SWITCH_CLASSIC,
                    TYPE_CLOSE);

    private static final Set<String> VALID_TABS =
            Set.of(
                    PetSnapshot.TAB_OVERVIEW,
                    PetSnapshot.TAB_GEAR,
                    PetSnapshot.TAB_SKILL,
                    PetSnapshot.TAB_SOUL);

    private static final Set<String> VALID_BEHAVIORS =
            Set.of(
                    PetSnapshot.BEHAVIOR_AGGRESSIVE,
                    PetSnapshot.BEHAVIOR_DEFENSIVE,
                    PetSnapshot.BEHAVIOR_PASSIVE,
                    PetSnapshot.BEHAVIOR_STAY);

    public PetAction {
        type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        petId = petId == null ? "" : petId.trim();
        String normalizedArg = arg == null ? "" : arg.trim();
        if (TYPE_SET_TAB.equals(type)
                || TYPE_SET_BEHAVIOR.equals(type)
                || TYPE_TOGGLE_HUD.equals(type)) {
            normalizedArg = normalizedArg.toUpperCase(Locale.ROOT);
        }
        arg = normalizedArg;
    }

    public boolean isValid() {
        if (!VALID_TYPES.contains(type)) {
            return false;
        }
        if (petId.length() > MAX_PET_ID_CHARS || arg.length() > MAX_ARG_CHARS) {
            return false;
        }
        if (generation < 0L) {
            return false;
        }
        return switch (type) {
            case TYPE_SET_TAB -> VALID_TABS.contains(arg);
            case TYPE_SET_BEHAVIOR -> !petId.isEmpty() && VALID_BEHAVIORS.contains(arg);
            case TYPE_TOGGLE_HUD -> arg.isEmpty() || "ON".equals(arg) || "OFF".equals(arg);
            case TYPE_SELECT_PET,
                    TYPE_TOGGLE_SIT,
                    TYPE_CALL_PET,
                    TYPE_CARRY,
                    TYPE_BACKPACK,
                    TYPE_FEED_TREAT,
                    TYPE_OPEN_GEAR,
                    TYPE_REVIVE_PET,
                    TYPE_RECLAIM_SOUL_GEAR,
                    TYPE_RELEASE_PET ->
                    !petId.isEmpty();
            default -> true;
        };
    }

    public static PetAction selectPet(String petId) {
        return selectPet(petId, 0L);
    }

    public static PetAction selectPet(String petId, long generation) {
        return new PetAction(TYPE_SELECT_PET, petId, "", Math.max(0L, generation));
    }

    public static PetAction setTab(String tab) {
        return setTab(tab, 0L);
    }

    public static PetAction setTab(String tab, long generation) {
        return new PetAction(TYPE_SET_TAB, "", tab, Math.max(0L, generation));
    }

    public static PetAction setBehavior(String petId, String behavior) {
        return setBehavior(petId, behavior, 0L);
    }

    public static PetAction setBehavior(String petId, String behavior, long generation) {
        return new PetAction(TYPE_SET_BEHAVIOR, petId, behavior, Math.max(0L, generation));
    }

    public static PetAction toggleSit(String petId) {
        return toggleSit(petId, 0L);
    }

    public static PetAction toggleSit(String petId, long generation) {
        return new PetAction(TYPE_TOGGLE_SIT, petId, "", Math.max(0L, generation));
    }

    public static PetAction callPet(String petId) {
        return callPet(petId, 0L);
    }

    public static PetAction callPet(String petId, long generation) {
        return new PetAction(TYPE_CALL_PET, petId, "", Math.max(0L, generation));
    }

    public static PetAction carry(String petId) {
        return carry(petId, 0L);
    }

    public static PetAction carry(String petId, long generation) {
        return new PetAction(TYPE_CARRY, petId, "", Math.max(0L, generation));
    }

    public static PetAction backpack(String petId) {
        return backpack(petId, 0L);
    }

    public static PetAction backpack(String petId, long generation) {
        return new PetAction(TYPE_BACKPACK, petId, "", Math.max(0L, generation));
    }

    public static PetAction dismount() {
        return dismount(0L);
    }

    public static PetAction dismount(long generation) {
        return new PetAction(TYPE_DISMOUNT, "", "", Math.max(0L, generation));
    }

    public static PetAction feedTreat(String petId) {
        return feedTreat(petId, 0L);
    }

    public static PetAction feedTreat(String petId, long generation) {
        return new PetAction(TYPE_FEED_TREAT, petId, "", Math.max(0L, generation));
    }

    public static PetAction openGear(String petId) {
        return openGear(petId, 0L);
    }

    public static PetAction openGear(String petId, long generation) {
        return new PetAction(TYPE_OPEN_GEAR, petId, "", Math.max(0L, generation));
    }

    public static PetAction revivePet(String petId) {
        return revivePet(petId, 0L);
    }

    public static PetAction revivePet(String petId, long generation) {
        return new PetAction(TYPE_REVIVE_PET, petId, "", Math.max(0L, generation));
    }

    public static PetAction reclaimSoulGear(String petId) {
        return reclaimSoulGear(petId, 0L);
    }

    public static PetAction reclaimSoulGear(String petId, long generation) {
        return new PetAction(TYPE_RECLAIM_SOUL_GEAR, petId, "", Math.max(0L, generation));
    }

    public static PetAction releasePet(String petId) {
        return releasePet(petId, 0L);
    }

    public static PetAction releasePet(String petId, long generation) {
        return new PetAction(TYPE_RELEASE_PET, petId, "", Math.max(0L, generation));
    }

    public static PetAction toggleHud() {
        return toggleHud(0L);
    }

    public static PetAction toggleHud(long generation) {
        return new PetAction(TYPE_TOGGLE_HUD, "", "", Math.max(0L, generation));
    }

    public static PetAction toggleHud(boolean enabled) {
        return toggleHud(enabled, 0L);
    }

    public static PetAction toggleHud(boolean enabled, long generation) {
        return new PetAction(
                TYPE_TOGGLE_HUD, "", enabled ? "ON" : "OFF", Math.max(0L, generation));
    }

    public static PetAction switchClassic() {
        return switchClassic(0L);
    }

    public static PetAction switchClassic(long generation) {
        return new PetAction(TYPE_SWITCH_CLASSIC, "", "", Math.max(0L, generation));
    }

    public static PetAction close() {
        return close(0L);
    }

    public static PetAction close(long generation) {
        return new PetAction(TYPE_CLOSE, "", "", Math.max(0L, generation));
    }
}
