package dev.fugu.contracts.blocks;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Versioned vanilla-host archetype catalog (CATALOG_VERSION=1). Selection is physics-first:
 * candidates must match every mandatory {@link BlockPhysicsSpec} field exactly (no relaxation).
 * Among those, the smallest CIELAB delta-E76 between the input top-face mean colour and the
 * candidate's vanilla {@code mapColorRgb} wins, with a deterministic
 * {@code (deltaE76, priorityOrder, materialKey)} tie-break. Zero candidates yields
 * {@link MatchStatus#UNSUPPORTED} — explicitly distinct from a colour approximation.
 *
 * <p>All entries (MapColor values, hardness/blast tiers, tool kinds, light levels, render
 * layers, redstone conductivity and piston policies) are aligned to the measured
 * Paper 26.2-87 ({@code paper-26.2.jar}) properties (PoC-2). Tier definitions:
 * Hardness SOFT&lt;1.0, NORMAL 1.0..2.5, HARD 2.5&lt;..20.0, REINFORCED&gt;=20.0;
 * Blast FRAGILE&lt;1.5, NORMAL 1.5..5.0, STRONG 5.0&lt;..100.0, BLAST_PROOF&gt;=100.0.
 * Non-full-cube / side-effect hosts (iron bars, redstone block, ice) are excluded in favour
 * of safe full-cube hosts (mangrove roots, dirt, clay, snow block, moss block, ...).
 */
public final class BlockArchetypeCatalog {
    public static final int CATALOG_VERSION = 1;

    public enum MatchStatus {
        MATCHED_EXACT,
        MATCHED_APPROXIMATE,
        UNSUPPORTED
    }

    /**
     * @param materialKey Paper {@code Material} key, e.g. {@code minecraft:white_concrete}
     * @param topMeanRgb representative top-face sRGB colour ({@code 0xRRGGBB}); entries in this
     *                     catalog mirror {@code mapColorRgb} here, but selection always compares
     *                     the candidate {@code mapColorRgb} (see {@link #select})
     * @param mapColorRgb vanilla MapColor sRGB value ({@code 0xRRGGBB}, Paper 26.2-87 measured)
     * @param physics mandatory physical attributes of the host
     * @param priorityOrder lower wins on an exact delta-E tie
     * @param baseCraftMaterialKey material consumed as the crafting base
     */
    public record Archetype(
            String materialKey,
            int topMeanRgb,
            int mapColorRgb,
            BlockPhysicsSpec physics,
            int priorityOrder,
            String baseCraftMaterialKey) {
        public Archetype {
            Objects.requireNonNull(materialKey, "materialKey");
            Objects.requireNonNull(physics, "physics");
            Objects.requireNonNull(baseCraftMaterialKey, "baseCraftMaterialKey");
            checkRgb(topMeanRgb, "topMeanRgb");
            checkRgb(mapColorRgb, "mapColorRgb");
            if (!materialKey.startsWith("minecraft:")) {
                throw new IllegalArgumentException("materialKey must be namespaced: " + materialKey);
            }
        }
    }

    /** @param archetype null iff status is UNSUPPORTED */
    public record MatchResult(MatchStatus status, Archetype archetype, double deltaE76) {
        public MatchResult {
            Objects.requireNonNull(status, "status");
            if ((status == MatchStatus.UNSUPPORTED) != (archetype == null)) {
                throw new IllegalArgumentException(
                        "archetype must be null iff status is UNSUPPORTED: " + status);
            }
        }

        public boolean isUnsupported() {
            return status == MatchStatus.UNSUPPORTED;
        }

        public boolean isMatched() {
            return status != MatchStatus.UNSUPPORTED;
        }
    }

    private static final List<Archetype> ENTRIES = buildEntries();

    private BlockArchetypeCatalog() {}

    public static List<Archetype> entries() {
        return ENTRIES;
    }

    public static Optional<Archetype> findByMaterialKey(String materialKey) {
        if (materialKey == null) {
            return Optional.empty();
        }
        return ENTRIES.stream().filter(e -> e.materialKey().equals(materialKey)).findFirst();
    }

    /**
     * Physics-first selection. {@code topMeanRgb} is the required top-face mean sRGB colour;
     * it is compared (CIELAB delta-E76) against each candidate's {@code mapColorRgb}.
     * Exact colour match (deltaE76 &lt; 1e-6) is MATCHED_EXACT; any other candidate is
     * MATCHED_APPROXIMATE; no physics candidate is UNSUPPORTED with a null archetype.
     */
    public static MatchResult select(BlockPhysicsSpec required, int topMeanRgb) {
        Objects.requireNonNull(required, "required");
        checkRgb(topMeanRgb, "topMeanRgb");
        Archetype best = null;
        double bestDelta = Double.NaN;
        for (Archetype candidate : ENTRIES) {
            if (!required.matchesExactly(candidate.physics())) {
                continue;
            }
            double delta = deltaE76(topMeanRgb, candidate.mapColorRgb());
            if (best == null
                    || compareCandidates(delta, candidate, bestDelta, best) < 0) {
                best = candidate;
                bestDelta = delta;
            }
        }
        if (best == null) {
            return new MatchResult(MatchStatus.UNSUPPORTED, null, Double.NaN);
        }
        MatchStatus status =
                bestDelta < 1e-6 ? MatchStatus.MATCHED_EXACT : MatchStatus.MATCHED_APPROXIMATE;
        return new MatchResult(status, best, bestDelta);
    }

    private static int compareCandidates(double deltaA, Archetype a, double deltaB, Archetype b) {
        int byDelta = Double.compare(deltaA, deltaB);
        if (byDelta != 0) {
            return byDelta;
        }
        int byPriority = Integer.compare(a.priorityOrder(), b.priorityOrder());
        if (byPriority != 0) {
            return byPriority;
        }
        return a.materialKey().compareTo(b.materialKey());
    }

    // ----- CIELAB (sRGB -> linear -> XYZ D65 -> Lab), delta-E76 -----

    /** Returns {L, a, b} for an sRGB colour packed as 0xRRGGBB. */
    public static double[] rgbToLab(int rgb) {
        checkRgb(rgb, "rgb");
        double r = linearize(((rgb >> 16) & 0xFF) / 255.0);
        double g = linearize(((rgb >> 8) & 0xFF) / 255.0);
        double b = linearize((rgb & 0xFF) / 255.0);
        double x = (r * 0.4124 + g * 0.3576 + b * 0.1805) * 100.0;
        double y = (r * 0.2126 + g * 0.7152 + b * 0.0722) * 100.0;
        double z = (r * 0.0193 + g * 0.1192 + b * 0.9505) * 100.0;
        double fx = labF(x / 95.047);
        double fy = labF(y / 100.0);
        double fz = labF(z / 108.883);
        return new double[] {116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz)};
    }

    public static double deltaE76(int rgbA, int rgbB) {
        double[] a = rgbToLab(rgbA);
        double[] b = rgbToLab(rgbB);
        double dl = a[0] - b[0];
        double da = a[1] - b[1];
        double db = a[2] - b[2];
        return Math.sqrt(dl * dl + da * da + db * db);
    }

    /** Comparator exposing the documented tie-break order, for downstream reuse/tests. */
    public static Comparator<Archetype> tieBreakComparator(int topMeanRgb) {
        checkRgb(topMeanRgb, "topMeanRgb");
        return (a, b) ->
                compareCandidates(
                        deltaE76(topMeanRgb, a.mapColorRgb()), a, deltaE76(topMeanRgb, b.mapColorRgb()), b);
    }

    private static double linearize(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double labF(double t) {
        double delta = 6.0 / 29.0;
        if (t > delta * delta * delta) {
            return Math.cbrt(t);
        }
        return t / (3.0 * delta * delta) + 4.0 / 29.0;
    }

    private static void checkRgb(int rgb, String name) {
        if (rgb < 0 || rgb > 0xFFFFFF) {
            throw new IllegalArgumentException(name + " must be in 0x000000..0xFFFFFF: " + rgb);
        }
    }

    // ----- Catalog table (Paper 26.2-87 measured values) -----

    private static List<Archetype> buildEntries() {
        List<Archetype> out = new ArrayList<>();
        String[] colors = {
            "white", "light_gray", "gray", "black", "brown", "red", "orange", "yellow",
            "lime", "green", "cyan", "light_blue", "blue", "purple", "magenta", "pink"
        };
        // Concrete MapColors (Paper measured); wool and stained glass share these 16 values.
        int[] concreteRgb = {
            0xFFFFFF, 0x999999, 0x4C4C4C, 0x191919, 0x664C33, 0x993333, 0xD87F33, 0xE5E533,
            0x7FCC19, 0x667F33, 0x4C7F99, 0x6699D8, 0x334CB2, 0x7F3FB2, 0xB24CD8, 0xF27FA5
        };
        int[] terracottaRgb = {
            0xD1B1A1, 0x876B62, 0x392923, 0x251610, 0x4C3223, 0x8E3C2E, 0x9F5224, 0xBA8524,
            0x677535, 0x4C522A, 0x575C5C, 0x706C8A, 0x4C3E5C, 0x7A4958, 0x95576C, 0xA04D4E
        };
        BlockPhysicsSpec concrete = phys(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
        BlockPhysicsSpec terracotta = phys(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
        BlockPhysicsSpec wool = phys(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.SHEARS,
                BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.MOVABLE);
        BlockPhysicsSpec stainedGlass = phys(
                BlockRenderLayer.TRANSLUCENT, 0, false, BlockToolKind.ANY,
                BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.MOVABLE);

        for (int i = 0; i < colors.length; i++) {
            add(out, "minecraft:" + colors[i] + "_concrete", concreteRgb[i], concrete, 100 + i);
        }
        for (int i = 0; i < colors.length; i++) {
            add(out, "minecraft:" + colors[i] + "_terracotta", terracottaRgb[i], terracotta, 200 + i);
        }
        for (int i = 0; i < colors.length; i++) {
            add(out, "minecraft:" + colors[i] + "_wool", concreteRgb[i], wool, 300 + i);
        }
        for (int i = 0; i < colors.length; i++) {
            add(out, "minecraft:" + colors[i] + "_stained_glass", concreteRgb[i], stainedGlass, 400 + i);
        }

        BlockPhysicsSpec planks = phys(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.AXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.MOVABLE);
        String[] plankKinds = {
            "oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "bamboo"
        };
        int[] plankRgb = {
            0x8F7748, 0x815631, 0xF7E9A3, 0x976D4D, 0xD87F33, 0x664C33, 0x993333, 0xD1B1A1, 0xE5E533
        };
        for (int i = 0; i < plankKinds.length; i++) {
            add(out, "minecraft:" + plankKinds[i] + "_planks", plankRgb[i], planks, 600 + i);
        }

        // Stone-like: NORMAL hardness, STRONG blast.
        BlockPhysicsSpec stoneStrong = phys(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.NORMAL, BlockBlastTier.STRONG, BlockPistonPolicy.MOVABLE);
        add(out, "minecraft:stone", 0x707070, stoneStrong, 700);
        add(out, "minecraft:cobblestone", 0x707070, stoneStrong, 701);
        add(out, "minecraft:bricks", 0x993333, stoneStrong, 702);
        add(out, "minecraft:andesite", 0x707070, stoneStrong, 703);
        add(out, "minecraft:diorite", 0xFFFCF5, stoneStrong, 704);
        add(out, "minecraft:granite", 0x976D4D, stoneStrong, 705);

        // Metals/gems/deepslate: HARD, STRONG.
        BlockPhysicsSpec hardStrong = phys(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.HARD, BlockBlastTier.STRONG, BlockPistonPolicy.MOVABLE);
        add(out, "minecraft:deepslate", 0x646464, hardStrong, 706);
        add(out, "minecraft:iron_block", 0xA7A7A7, hardStrong, 707);
        add(out, "minecraft:gold_block", 0xFAEE4D, hardStrong, 708);
        add(out, "minecraft:diamond_block", 0x5CDBD5, hardStrong, 709);

        // Soft fragile full cubes.
        BlockPhysicsSpec softFragilePickaxe = phys(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.MOVABLE);
        add(out, "minecraft:quartz_block", 0xFFFCF5, softFragilePickaxe, 710);
        add(out, "minecraft:sandstone", 0xF7E9A3, softFragilePickaxe, 711);
        add(out, "minecraft:packed_ice", 0xA0A0FF, softFragilePickaxe, 712);

        add(out, "minecraft:obsidian", 0x191919,
                phys(BlockRenderLayer.SOLID, 0, true, BlockToolKind.PICKAXE,
                        BlockHardnessTier.REINFORCED, BlockBlastTier.BLAST_PROOF, BlockPistonPolicy.IMMOVABLE), 713);
        add(out, "minecraft:crying_obsidian", 0x191919,
                phys(BlockRenderLayer.SOLID, 10, true, BlockToolKind.PICKAXE,
                        BlockHardnessTier.REINFORCED, BlockBlastTier.BLAST_PROOF, BlockPistonPolicy.IMMOVABLE), 714);

        // Glowing hosts.
        BlockPhysicsSpec glowNoRs = phys(
                BlockRenderLayer.SOLID, 15, false, BlockToolKind.ANY,
                BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.MOVABLE);
        add(out, "minecraft:glowstone", 0xF7E9A3, glowNoRs, 715);
        add(out, "minecraft:sea_lantern", 0xFFFCF5, glowNoRs, 716);
        BlockPhysicsSpec frogGlow = phys(
                BlockRenderLayer.SOLID, 15, true, BlockToolKind.ANY,
                BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.MOVABLE);
        add(out, "minecraft:ochre_froglight", 0xF7E9A3, frogGlow, 717);
        add(out, "minecraft:verdant_froglight", 0x7FA796, frogGlow, 718);
        add(out, "minecraft:pearlescent_froglight", 0xF27FA5, frogGlow, 719);
        add(out, "minecraft:shroomlight", 0x993333,
                phys(BlockRenderLayer.SOLID, 15, true, BlockToolKind.HOE,
                        BlockHardnessTier.NORMAL, BlockBlastTier.FRAGILE, BlockPistonPolicy.MOVABLE), 720);

        // Glass hosts (both TRANSLUCENT per measured table).
        BlockPhysicsSpec glassPhys = phys(
                BlockRenderLayer.TRANSLUCENT, 0, false, BlockToolKind.ANY,
                BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.MOVABLE);
        add(out, "minecraft:glass", 0x000000, glassPhys, 721);
        add(out, "minecraft:tinted_glass", 0x4C4C4C, glassPhys, 722);

        add(out, "minecraft:oak_leaves", 0x007C00,
                phys(BlockRenderLayer.CUTOUT, 0, false, BlockToolKind.HOE,
                        BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.BREAK_ON_PUSH), 723);
        add(out, "minecraft:mangrove_roots", 0x815631,
                phys(BlockRenderLayer.CUTOUT, 0, true, BlockToolKind.AXE,
                        BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.MOVABLE), 724);
        add(out, "minecraft:copper_grate", 0xD87F33,
                phys(BlockRenderLayer.CUTOUT, 0, false, BlockToolKind.PICKAXE,
                        BlockHardnessTier.HARD, BlockBlastTier.STRONG, BlockPistonPolicy.MOVABLE), 725);

        // Safe replacement hosts for iron_bars / redstone_block / ice.
        BlockPhysicsSpec shovelSoft = phys(
                BlockRenderLayer.SOLID, 0, true, BlockToolKind.SHOVEL,
                BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.MOVABLE);
        add(out, "minecraft:dirt", 0x976D4D, shovelSoft, 726);
        add(out, "minecraft:clay", 0xA4A8B8, shovelSoft, 727);
        add(out, "minecraft:snow_block", 0xFFFFFF, shovelSoft, 728);
        add(out, "minecraft:moss_block", 0x667F33,
                phys(BlockRenderLayer.SOLID, 0, true, BlockToolKind.HOE,
                        BlockHardnessTier.SOFT, BlockBlastTier.FRAGILE, BlockPistonPolicy.BREAK_ON_PUSH), 729);

        return List.copyOf(out);
    }

    private static BlockPhysicsSpec phys(
            BlockRenderLayer layer,
            int light,
            boolean conductive,
            BlockToolKind tool,
            BlockHardnessTier hardness,
            BlockBlastTier blast,
            BlockPistonPolicy piston) {
        return new BlockPhysicsSpec(layer, light, conductive, tool, hardness, blast, piston);
    }

    private static void add(
            List<Archetype> out,
            String materialKey,
            int rgb,
            int mapColorRgb,
            BlockPhysicsSpec physics,
            int priorityOrder) {
        out.add(new Archetype(materialKey, rgb, mapColorRgb, physics, priorityOrder, materialKey));
    }

    private static void add(
            List<Archetype> out,
            String materialKey,
            int rgb,
            BlockPhysicsSpec physics,
            int priorityOrder) {
        // topMeanRgb mirrors the (Paper-measured) MapColor in this catalog; selection compares
        // mapColorRgb explicitly regardless.
        add(out, materialKey, rgb, rgb, physics, priorityOrder);
    }
}
