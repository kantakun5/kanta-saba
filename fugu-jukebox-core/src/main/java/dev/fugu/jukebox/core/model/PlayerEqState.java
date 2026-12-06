package dev.fugu.jukebox.core.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable per-player EQ state with monotonic revision.
 */
public record PlayerEqState(
        long revision,
        String activeProfileId,
        Map<String, EqProfile> customProfiles,
        boolean othersOverrideEnabled,
        EqProfile othersProfile,
        boolean bypassEmitterEq
) {
    public static final String DEFAULT_OTHERS_PROFILE_ID = "others_override";
    public static final String DEFAULT_OTHERS_PROFILE_NAME = "Others";

    public PlayerEqState {
        if (revision < 0L) {
            throw new IllegalArgumentException("revision must be >= 0: " + revision);
        }
        Objects.requireNonNull(activeProfileId, "activeProfileId");
        if (activeProfileId.isBlank()) {
            throw new IllegalArgumentException("activeProfileId must not be blank");
        }
        Map<String, EqProfile> copy = new LinkedHashMap<>();
        if (customProfiles != null) {
            for (Map.Entry<String, EqProfile> entry : customProfiles.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "custom profile key");
                EqProfile value = Objects.requireNonNull(entry.getValue(), "custom profile value");
                if (DefaultEqProfiles.isBuiltInId(key)) {
                    throw new IllegalArgumentException("custom profile key cannot shadow built-in id: " + key);
                }
                if (value.builtIn()) {
                    throw new IllegalArgumentException("custom profile must not have builtIn=true: " + key);
                }
                if (!key.equals(value.id())) {
                    throw new IllegalArgumentException("custom profile key mismatch: " + key + " != " + value.id());
                }
                copy.put(key, value);
            }
        }
        customProfiles = Collections.unmodifiableMap(copy);
        if (othersProfile == null) {
            othersProfile = DefaultEqProfiles.FLAT.asCustomCopy(DEFAULT_OTHERS_PROFILE_ID, DEFAULT_OTHERS_PROFILE_NAME);
        } else if (othersProfile.builtIn()) {
            othersProfile = othersProfile.asCustomCopy(DEFAULT_OTHERS_PROFILE_ID, othersProfile.name());
        }
    }

    public static PlayerEqState initial() {
        return new PlayerEqState(
                0L,
                DefaultEqProfiles.FLAT.id(),
                Map.of(),
                false,
                DefaultEqProfiles.FLAT.asCustomCopy(DEFAULT_OTHERS_PROFILE_ID, DEFAULT_OTHERS_PROFILE_NAME),
                false
        );
    }

    public Optional<EqProfile> findProfile(String profileId) {
        if (profileId == null) {
            return Optional.empty();
        }
        EqProfile builtIn = DefaultEqProfiles.BY_ID.get(profileId);
        if (builtIn != null) {
            return Optional.of(builtIn);
        }
        return Optional.ofNullable(customProfiles.get(profileId));
    }

    public EqProfile activeOwnProfile() {
        return findProfile(activeProfileId).orElse(DefaultEqProfiles.FLAT);
    }
}
