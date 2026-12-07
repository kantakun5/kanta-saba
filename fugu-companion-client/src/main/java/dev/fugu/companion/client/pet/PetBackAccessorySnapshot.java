package dev.fugu.companion.client.pet;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable protocol snapshot for B-183 3D pet back accessories pushed from Paper over
 * {@code fugu:pet_back_s2c} ({@code FPB1} v1).
 */
public record PetBackAccessorySnapshot(int version, List<BackEntry> entries) {

    public static final String STYLE_BONESY_CRATE = "BONESY_CRATE";
    public static final String STYLE_WOVEN_BASKET = "WOVEN_BASKET";
    public static final String STYLE_AQUARIUM_TANK = "AQUARIUM_TANK";
    public static final String STYLE_PERCH_CAGE = "PERCH_CAGE";
    public static final String STYLE_FAIRY_LANTERN = "FAIRY_LANTERN";
    public static final String STYLE_FRONT_CRADLE = "FRONT_CRADLE";

    public static final String SPECIES_WOLF = "WOLF";
    public static final String SPECIES_CAT = "CAT";
    public static final String SPECIES_FOX = "FOX";
    public static final String SPECIES_PARROT = "PARROT";
    public static final String SPECIES_ALLAY = "ALLAY";
    public static final String SPECIES_AXOLOTL = "AXOLOTL";
    public static final String SPECIES_TROPICAL_FISH = "TROPICAL_FISH";

    public static final int PROTOCOL_VERSION = 1;
    public static final int MAX_ENTRIES = 64;
    public static final int MAX_FALLBACK_UUIDS = 16;
    public static final int MAX_NAME_CHARS = 32;
    public static final int MAX_VARIANT_CHARS = 32;
    public static final int MAX_WEAPON_CHARS = 32;

    public static final PetBackAccessorySnapshot EMPTY =
            new PetBackAccessorySnapshot(PROTOCOL_VERSION, List.of());

    public PetBackAccessorySnapshot {
        version = version <= 0 ? PROTOCOL_VERSION : version;
        entries =
                entries == null || entries.isEmpty()
                        ? List.of()
                        : entries.stream()
                                .filter(Objects::nonNull)
                                .limit(MAX_ENTRIES)
                                .toList();
    }

    public static String defaultCarrierStyle(String species) {
        if (species == null || species.isBlank()) {
            return STYLE_BONESY_CRATE;
        }
        return switch (species.trim().toUpperCase(Locale.ROOT)) {
            case SPECIES_CAT, SPECIES_FOX -> STYLE_WOVEN_BASKET;
            case SPECIES_AXOLOTL, SPECIES_TROPICAL_FISH -> STYLE_AQUARIUM_TANK;
            case SPECIES_PARROT -> STYLE_PERCH_CAGE;
            case SPECIES_ALLAY -> STYLE_FAIRY_LANTERN;
            case SPECIES_WOLF -> STYLE_BONESY_CRATE;
            default -> STYLE_BONESY_CRATE;
        };
    }

    public static String normalizeCarrierStyle(String style, String species) {
        if (style == null || style.isBlank()) {
            return defaultCarrierStyle(species);
        }
        return switch (style.trim().toUpperCase(Locale.ROOT)) {
            case STYLE_BONESY_CRATE -> STYLE_BONESY_CRATE;
            case STYLE_WOVEN_BASKET -> STYLE_WOVEN_BASKET;
            case STYLE_AQUARIUM_TANK -> STYLE_AQUARIUM_TANK;
            case STYLE_PERCH_CAGE -> STYLE_PERCH_CAGE;
            case STYLE_FAIRY_LANTERN -> STYLE_FAIRY_LANTERN;
            case STYLE_FRONT_CRADLE -> STYLE_FRONT_CRADLE;
            default -> defaultCarrierStyle(species);
        };
    }

    public static boolean isFrontCradle(String style) {
        return STYLE_FRONT_CRADLE.equals(style);
    }

    private static String normalizeSpecies(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
    }

    private static String safe(String raw) {
        return raw == null ? "" : raw;
    }

    private static String safeTrim(String raw) {
        return raw == null ? "" : raw.trim();
    }

    private static String clampChars(String value, int maxChars) {
        if (value.length() <= maxChars) {
            return value;
        }
        int end = maxChars;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }

    public record BackEntry(
            String playerUuid,
            String petEntityUuid,
            String species,
            String carrierStyle,
            String petName,
            int bondLevel,
            int primaryColor,
            int secondaryColor,
            int accentColor,
            String variantKey,
            boolean hasHelmet,
            int helmetColor,
            boolean hasWeapon,
            String weaponMaterial,
            List<String> fallbackDisplayUuids) {

        public BackEntry {
            playerUuid = safeTrim(playerUuid);
            petEntityUuid = safeTrim(petEntityUuid);
            species = normalizeSpecies(species);
            carrierStyle = normalizeCarrierStyle(carrierStyle, species);
            petName = clampChars(safe(petName), MAX_NAME_CHARS);
            bondLevel = Math.max(1, Math.min(20, bondLevel));
            primaryColor = primaryColor & 0xFFFFFF;
            secondaryColor = secondaryColor & 0xFFFFFF;
            accentColor = accentColor & 0xFFFFFF;
            variantKey = clampChars(safeTrim(variantKey), MAX_VARIANT_CHARS);
            helmetColor = helmetColor & 0xFFFFFF;
            weaponMaterial = clampChars(safeTrim(weaponMaterial), MAX_WEAPON_CHARS);
            fallbackDisplayUuids =
                    fallbackDisplayUuids == null || fallbackDisplayUuids.isEmpty()
                            ? List.of()
                            : fallbackDisplayUuids.stream()
                                    .filter(Objects::nonNull)
                                    .map(String::trim)
                                    .filter(s -> !s.isEmpty())
                                    .limit(MAX_FALLBACK_UUIDS)
                                    .toList();
        }
    }
}
