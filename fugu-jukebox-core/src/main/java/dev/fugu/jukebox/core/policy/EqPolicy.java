package dev.fugu.jukebox.core.policy;

import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.EqBand;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.model.PlayerEqState;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Pure immutable state machine governing 10-band EQ profile selection,
 * Copy-on-Write editing of built-in defaults, others-override latching/resetting,
 * emitter EQ bypass, and monotonic revision sync (JB-08).
 */
public final class EqPolicy {
    private EqPolicy() {
    }

    public static PlayerEqState editOwnBand(
            PlayerEqState state,
            int index,
            double gainDb,
            double q,
            EqBand.FilterType filterType
    ) {
        return editOwnBand(state, index, gainDb, q, filterType, null);
    }

    public static PlayerEqState editOwnBand(
            PlayerEqState state,
            int index,
            double gainDb,
            double q,
            EqBand.FilterType filterType,
            String customIdHint
    ) {
        Objects.requireNonNull(state, "state");
        validateBandIndex(index);
        EqProfile active = state.activeOwnProfile();
        EqBand existingBand = active.bands().get(index);
        EqBand updatedBand = existingBand.withParams(gainDb, q, filterType);
        return applyOwnProfileMutation(state, active, p -> p.withBand(index, updatedBand), customIdHint);
    }

    public static PlayerEqState editOwnPreamp(PlayerEqState state, double preampDb) {
        return editOwnPreamp(state, preampDb, null);
    }

    public static PlayerEqState editOwnPreamp(PlayerEqState state, double preampDb, String customIdHint) {
        Objects.requireNonNull(state, "state");
        EqProfile active = state.activeOwnProfile();
        return applyOwnProfileMutation(state, active, p -> p.withPreamp(preampDb), customIdHint);
    }

    public static PlayerEqState selectOwnProfile(PlayerEqState state, String profileId) {
        Objects.requireNonNull(state, "state");
        findProfileOrThrow(state, profileId);
        if (state.activeProfileId().equals(profileId)) {
            return state;
        }
        return new PlayerEqState(
                state.revision() + 1L,
                profileId,
                state.customProfiles(),
                state.othersOverrideEnabled(),
                state.othersProfile(),
                state.bypassEmitterEq()
        );
    }

    public static PlayerEqState createCustomProfile(
            PlayerEqState state,
            String id,
            String name,
            String baseProfileId
    ) {
        Objects.requireNonNull(state, "state");
        validateNewCustomId(state, id);
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        EqProfile base = baseProfileId == null
                ? DefaultEqProfiles.FLAT
                : findProfileOrThrow(state, baseProfileId);
        EqProfile created = base.asCustomCopy(id, name);
        Map<String, EqProfile> updated = new LinkedHashMap<>(state.customProfiles());
        updated.put(id, created);
        return new PlayerEqState(
                state.revision() + 1L,
                id,
                updated,
                state.othersOverrideEnabled(),
                state.othersProfile(),
                state.bypassEmitterEq()
        );
    }

    public static PlayerEqState duplicateProfile(PlayerEqState state, String newId, String sourceId) {
        Objects.requireNonNull(state, "state");
        validateNewCustomId(state, newId);
        EqProfile source = findProfileOrThrow(state, sourceId);
        String copyName = uniqueCustomName(state, source.name() + " (Copy)");
        EqProfile copy = source.asCustomCopy(newId, copyName);
        Map<String, EqProfile> updated = new LinkedHashMap<>(state.customProfiles());
        updated.put(newId, copy);
        return new PlayerEqState(
                state.revision() + 1L,
                newId,
                updated,
                state.othersOverrideEnabled(),
                state.othersProfile(),
                state.bypassEmitterEq()
        );
    }

    public static PlayerEqState renameCustomProfile(PlayerEqState state, String profileId, String newName) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(profileId, "profileId");
        Objects.requireNonNull(newName, "newName");
        if (newName.isBlank()) {
            throw new IllegalArgumentException("newName must not be blank");
        }
        if (DefaultEqProfiles.isBuiltInId(profileId)) {
            throw new IllegalArgumentException("Cannot rename built-in EQ profile: " + profileId);
        }
        EqProfile existing = state.customProfiles().get(profileId);
        if (existing == null) {
            throw new IllegalArgumentException("Unknown custom EQ profile: " + profileId);
        }
        Map<String, EqProfile> updated = new LinkedHashMap<>(state.customProfiles());
        updated.put(profileId, existing.withName(newName));
        return new PlayerEqState(
                state.revision() + 1L,
                state.activeProfileId(),
                updated,
                state.othersOverrideEnabled(),
                state.othersProfile(),
                state.bypassEmitterEq()
        );
    }

    public static PlayerEqState deleteCustomProfile(PlayerEqState state, String profileId) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(profileId, "profileId");
        if (DefaultEqProfiles.isBuiltInId(profileId)) {
            throw new IllegalArgumentException("Cannot delete built-in EQ profile: " + profileId);
        }
        if (!state.customProfiles().containsKey(profileId)) {
            throw new IllegalArgumentException("Unknown custom EQ profile: " + profileId);
        }
        Map<String, EqProfile> updated = new LinkedHashMap<>(state.customProfiles());
        updated.remove(profileId);
        String nextActive = state.activeProfileId().equals(profileId)
                ? DefaultEqProfiles.FLAT.id()
                : state.activeProfileId();
        return new PlayerEqState(
                state.revision() + 1L,
                nextActive,
                updated,
                state.othersOverrideEnabled(),
                state.othersProfile(),
                state.bypassEmitterEq()
        );
    }

    public static PlayerEqState editOthersBand(
            PlayerEqState state,
            int index,
            double gainDb,
            double q,
            EqBand.FilterType filterType
    ) {
        Objects.requireNonNull(state, "state");
        validateBandIndex(index);
        EqProfile base = baseForOthersEdit(state);
        EqBand updatedBand = base.bands().get(index).withParams(gainDb, q, filterType);
        EqProfile updatedOthers = base.withBand(index, updatedBand);
        return new PlayerEqState(
                state.revision() + 1L,
                state.activeProfileId(),
                state.customProfiles(),
                true,
                updatedOthers,
                state.bypassEmitterEq()
        );
    }

    public static PlayerEqState editOthersPreamp(PlayerEqState state, double preampDb) {
        Objects.requireNonNull(state, "state");
        EqProfile base = baseForOthersEdit(state);
        EqProfile updatedOthers = base.withPreamp(preampDb);
        return new PlayerEqState(
                state.revision() + 1L,
                state.activeProfileId(),
                state.customProfiles(),
                true,
                updatedOthers,
                state.bypassEmitterEq()
        );
    }

    public static PlayerEqState selectOthersProfile(PlayerEqState state, String profileId) {
        Objects.requireNonNull(state, "state");
        EqProfile source = findProfileOrThrow(state, profileId);
        EqProfile cloned = source.asCustomCopy(
                PlayerEqState.DEFAULT_OTHERS_PROFILE_ID,
                source.name()
        );
        return new PlayerEqState(
                state.revision() + 1L,
                state.activeProfileId(),
                state.customProfiles(),
                true,
                cloned,
                state.bypassEmitterEq()
        );
    }

    public static PlayerEqState resetOthersOverride(PlayerEqState state) {
        Objects.requireNonNull(state, "state");
        if (!state.othersOverrideEnabled()) {
            return state;
        }
        EqProfile resetProfile = DefaultEqProfiles.FLAT.asCustomCopy(
                PlayerEqState.DEFAULT_OTHERS_PROFILE_ID,
                PlayerEqState.DEFAULT_OTHERS_PROFILE_NAME
        );
        return new PlayerEqState(
                state.revision() + 1L,
                state.activeProfileId(),
                state.customProfiles(),
                false,
                resetProfile,
                state.bypassEmitterEq()
        );
    }

    public static PlayerEqState setBypassEmitterEq(PlayerEqState state, boolean bypass) {
        Objects.requireNonNull(state, "state");
        if (state.bypassEmitterEq() == bypass) {
            return state;
        }
        return new PlayerEqState(
                state.revision() + 1L,
                state.activeProfileId(),
                state.customProfiles(),
                state.othersOverrideEnabled(),
                state.othersProfile(),
                bypass
        );
    }

    public static EqProfile resolveListenerEq(PlayerEqState state, boolean isOwn) {
        Objects.requireNonNull(state, "state");
        if (isOwn || !state.othersOverrideEnabled()) {
            return state.activeOwnProfile();
        }
        return state.othersProfile();
    }

    public static EffectiveEq resolveEffectiveStages(
            boolean isOwn,
            PlayerEqState listenerState,
            EqProfile emitterEqOrNull
    ) {
        Objects.requireNonNull(listenerState, "listenerState");
        EqProfile listenerStage = resolveListenerEq(listenerState, isOwn);
        if (isOwn || listenerState.bypassEmitterEq()) {
            return new EffectiveEq(listenerStage, null);
        }
        return new EffectiveEq(listenerStage, emitterEqOrNull);
    }

    /**
     * Applies an authoritative server EQ state sync, rejecting stale revisions.
     */
    public static PlayerEqState applyServerSync(PlayerEqState local, PlayerEqState incoming) {
        Objects.requireNonNull(local, "local");
        Objects.requireNonNull(incoming, "incoming");
        if (incoming.revision() < local.revision()) {
            return local;
        }
        return incoming;
    }

    @FunctionalInterface
    private interface ProfileTransform {
        EqProfile apply(EqProfile profile);
    }

    private static PlayerEqState applyOwnProfileMutation(
            PlayerEqState state,
            EqProfile active,
            ProfileTransform transform,
            String customIdHint
    ) {
        Map<String, EqProfile> updated = new LinkedHashMap<>(state.customProfiles());
        String nextActiveId;
        if (active.builtIn()) {
            // Copy-on-Write ONCE from immutable built-in default into a new custom profile
            String newId = resolveCowCustomId(state, active.id(), customIdHint);
            String newName = uniqueCustomName(state, active.name() + " (Custom)");
            EqProfile cowCopy = transform.apply(active.asCustomCopy(newId, newName));
            updated.put(newId, cowCopy);
            nextActiveId = newId;
        } else {
            EqProfile mutated = transform.apply(active);
            updated.put(active.id(), mutated);
            nextActiveId = active.id();
        }
        return new PlayerEqState(
                state.revision() + 1L,
                nextActiveId,
                updated,
                state.othersOverrideEnabled(),
                state.othersProfile(),
                state.bypassEmitterEq()
        );
    }

    private static EqProfile baseForOthersEdit(PlayerEqState state) {
        if (state.othersOverrideEnabled()) {
            return state.othersProfile();
        }
        EqProfile own = state.activeOwnProfile();
        return own.asCustomCopy(
                PlayerEqState.DEFAULT_OTHERS_PROFILE_ID,
                own.name() + " (Others)"
        );
    }

    private static String resolveCowCustomId(PlayerEqState state, String builtInId, String hint) {
        if (hint != null && !hint.isBlank()) {
            validateNewCustomId(state, hint);
            return hint;
        }
        String base = "custom_" + builtInId;
        if (!DefaultEqProfiles.isBuiltInId(base) && !state.customProfiles().containsKey(base)) {
            return base;
        }
        int suffix = 2;
        while (true) {
            String candidate = base + "_" + suffix;
            if (!DefaultEqProfiles.isBuiltInId(candidate) && !state.customProfiles().containsKey(candidate)) {
                return candidate;
            }
            suffix++;
        }
    }

    private static String uniqueCustomName(PlayerEqState state, String desiredName) {
        boolean conflict = false;
        for (EqProfile p : state.customProfiles().values()) {
            if (p.name().equals(desiredName)) {
                conflict = true;
                break;
            }
        }
        if (!conflict) {
            return desiredName;
        }
        int suffix = 2;
        while (true) {
            String candidate = desiredName + " " + suffix;
            boolean taken = false;
            for (EqProfile p : state.customProfiles().values()) {
                if (p.name().equals(candidate)) {
                    taken = true;
                    break;
                }
            }
            if (!taken) {
                return candidate;
            }
            suffix++;
        }
    }

    private static void validateNewCustomId(PlayerEqState state, String id) {
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("custom profile id must not be blank");
        }
        if (DefaultEqProfiles.isBuiltInId(id)) {
            throw new IllegalArgumentException("Cannot use built-in profile id: " + id);
        }
        if (state.customProfiles().containsKey(id)) {
            throw new IllegalArgumentException("Custom profile id already exists: " + id);
        }
    }

    private static EqProfile findProfileOrThrow(PlayerEqState state, String profileId) {
        Objects.requireNonNull(profileId, "profileId");
        return state.findProfile(profileId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown EQ profile: " + profileId));
    }

    private static void validateBandIndex(int index) {
        if (index < 0 || index >= EqProfile.BAND_COUNT) {
            throw new IndexOutOfBoundsException("EQ band index out of range [0, 9]: " + index);
        }
    }
}
