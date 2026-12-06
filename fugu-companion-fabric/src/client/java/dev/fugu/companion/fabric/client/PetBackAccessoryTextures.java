package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Procedural 128x128 pixel-art texture atlas (8x8 grid of 16x16 tiles) for B-183 3D pet back
 * accessories, registered lazily with nearest-neighbor sampling.
 */
public final class PetBackAccessoryTextures {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier ATLAS_ID =
            Identifier.fromNamespaceAndPath("fugu", "textures/entity/pet_back_atlas.png");
    public static final int ATLAS_SIZE = 128;
    public static final int TILE_SIZE = 16;
    private static final float UV_INSET = 0.06f / ATLAS_SIZE;

    public record Tile(int tx, int ty) {
        public float u0() {
            return (tx * (float) TILE_SIZE) / ATLAS_SIZE + UV_INSET;
        }

        public float v0() {
            return (ty * (float) TILE_SIZE) / ATLAS_SIZE + UV_INSET;
        }

        public float u1() {
            return ((tx + 1) * (float) TILE_SIZE) / ATLAS_SIZE - UV_INSET;
        }

        public float v1() {
            return ((ty + 1) * (float) TILE_SIZE) / ATLAS_SIZE - UV_INSET;
        }

        public float subU(float px) {
            return (tx * TILE_SIZE + px) / ATLAS_SIZE;
        }

        public float subV(float py) {
            return (ty * TILE_SIZE + py) / ATLAS_SIZE;
        }
    }

    // Row 0: Carrier materials & fur
    public static final Tile OAK_PLANKS = new Tile(0, 0);
    public static final Tile DARK_OAK_FRAME = new Tile(1, 0);
    public static final Tile LEATHER_STRAP = new Tile(2, 0);
    public static final Tile BRASS_BUCKLE = new Tile(3, 0);
    public static final Tile QUILTED_CUSHION = new Tile(4, 0);
    public static final Tile WICKER_WEAVE = new Tile(5, 0);
    public static final Tile OXIDIZED_COPPER = new Tile(6, 0);
    public static final Tile FUR_BASE = new Tile(7, 0);

    // Row 1: Aquarium, water, seabed, flora, eye & bone
    public static final Tile AQUA_GLASS = new Tile(0, 1);
    public static final Tile AQUA_WATER = new Tile(1, 1);
    public static final Tile SEABED_SAND = new Tile(2, 1);
    public static final Tile CORAL_POLYP = new Tile(3, 1);
    public static final Tile KELP_LEAF = new Tile(4, 1);
    public static final Tile AIR_BUBBLE = new Tile(5, 1);
    public static final Tile CUTE_EYE = new Tile(6, 1);
    public static final Tile BONE_IVORY = new Tile(7, 1);

    // Row 2: Crystals, metal, scales, snout & accents
    public static final Tile AMETHYST = new Tile(0, 2);
    public static final Tile IRON_METAL = new Tile(1, 2);
    public static final Tile FISH_SCALE = new Tile(2, 2);
    public static final Tile SNOUT_NOSE = new Tile(3, 2);
    public static final Tile CHARCOAL_DARK = new Tile(4, 2);
    public static final Tile FAIRY_WING = new Tile(5, 2);
    public static final Tile BERRY_CHARM = new Tile(6, 2);
    public static final Tile SEED_POUCH = new Tile(7, 2);

    private static boolean loaded;
    private static boolean failed;
    private static AtlasDynamicTexture texture;

    private PetBackAccessoryTextures() {}

    public static Identifier ensureLoaded() {
        if (loaded || failed) {
            return ATLAS_ID;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.getTextureManager() == null) {
            return ATLAS_ID;
        }
        NativeImage img = null;
        AtlasDynamicTexture dyn = null;
        try {
            img = buildAtlas();
            dyn = new AtlasDynamicTexture(img);
            client.getTextureManager().register(ATLAS_ID, dyn);
            texture = dyn;
            loaded = true;
        } catch (Throwable t) {
            failed = true;
            if (dyn != null) {
                try {
                    dyn.close();
                } catch (Throwable ignored) {
                }
            } else if (img != null && !img.isClosed()) {
                try {
                    img.close();
                } catch (Throwable ignored) {
                }
            }
            LOG.warn("pet back atlas registration failed", t);
        }
        return ATLAS_ID;
    }

    public static void closeIfLoaded() {
        failed = false;
        if (!loaded && texture == null) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        Runnable releaseTask =
                () -> {
                    loaded = false;
                    failed = false;
                    AtlasDynamicTexture prev = texture;
                    texture = null;
                    if (client != null && client.getTextureManager() != null) {
                        try {
                            client.getTextureManager().release(ATLAS_ID);
                        } catch (Throwable t) {
                            LOG.debug("pet back atlas release ignored", t);
                        }
                    }
                    if (prev != null) {
                        try {
                            prev.close();
                        } catch (Throwable ignored) {
                        }
                    }
                };
        if (client == null || client.isSameThread()) {
            releaseTask.run();
        } else {
            client.execute(releaseTask);
        }
    }

    private static NativeImage buildAtlas() {
        NativeImage img = new NativeImage(ATLAS_SIZE, ATLAS_SIZE, false);
        for (int y = 0; y < ATLAS_SIZE; y++) {
            for (int x = 0; x < ATLAS_SIZE; x++) {
                img.setPixel(x, y, 0x00000000);
            }
        }
        paintOakPlanks(img, OAK_PLANKS);
        paintDarkOakFrame(img, DARK_OAK_FRAME);
        paintLeatherStrap(img, LEATHER_STRAP);
        paintBrassBuckle(img, BRASS_BUCKLE);
        paintQuiltedCushion(img, QUILTED_CUSHION);
        paintWickerWeave(img, WICKER_WEAVE);
        paintOxidizedCopper(img, OXIDIZED_COPPER);
        paintFurBase(img, FUR_BASE);

        paintAquaGlass(img, AQUA_GLASS);
        paintAquaWater(img, AQUA_WATER);
        paintSeabedSand(img, SEABED_SAND);
        paintCoralPolyp(img, CORAL_POLYP);
        paintKelpLeaf(img, KELP_LEAF);
        paintAirBubble(img, AIR_BUBBLE);
        paintCuteEye(img, CUTE_EYE);
        paintBoneIvory(img, BONE_IVORY);

        paintAmethyst(img, AMETHYST);
        paintIronMetal(img, IRON_METAL);
        paintFishScale(img, FISH_SCALE);
        paintSnoutNose(img, SNOUT_NOSE);
        paintCharcoalDark(img, CHARCOAL_DARK);
        paintFairyWing(img, FAIRY_WING);
        paintBerryCharm(img, BERRY_CHARM);
        paintSeedPouch(img, SEED_POUCH);
        return img;
    }

    private static void setTilePixel(NativeImage img, Tile t, int lx, int ly, int argb) {
        img.setPixel(t.tx() * TILE_SIZE + lx, t.ty() * TILE_SIZE + ly, argb);
    }

    private static int hash(int x, int y, int seed) {
        int h = x * 374761393 + y * 668265263 + seed * 1442695041;
        h = (h ^ (h >>> 13)) * 1274126177;
        return h ^ (h >>> 16);
    }

    private static void paintOakPlanks(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            boolean seamY = (y == 0 || y == 5 || y == 11);
            int band = y < 5 ? 0 : (y < 11 ? 1 : 2);
            int vertSeamX = band == 0 ? 11 : (band == 1 ? 4 : 9);
            for (int x = 0; x < 16; x++) {
                if (seamY || x == vertSeamX) {
                    setTilePixel(img, t, x, y, 0xFF7D5D35);
                } else {
                    int h = Math.abs(hash(x / 2, y, 11)) % 5;
                    int col =
                            switch (h) {
                                case 0 -> 0xFFC8A56E;
                                case 1 -> 0xFFB8945F;
                                case 2 -> 0xFFAD8753;
                                case 3 -> 0xFFC09C66;
                                default -> 0xFFA27B49;
                            };
                    if (y == 1 || y == 6 || y == 12) {
                        col = 0xFFD1B07A;
                    }
                    setTilePixel(img, t, x, y, col);
                }
            }
        }
    }

    private static void paintDarkOakFrame(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean border = x == 0 || y == 0 || x == 15 || y == 15;
                int h = Math.abs(hash(x, y / 2, 22)) % 4;
                int col = border ? 0xFF312014 : (h == 0 ? 0xFF5A3F2B : (h == 1 ? 0xFF4A3321 : 0xFF3E2A1B));
                // Iron corner rivets
                if ((x == 2 || x == 13) && (y == 2 || y == 13)) {
                    col = 0xFF8C949E;
                } else if ((x == 3 && (y == 2 || y == 13)) || (x == 14 && (y == 2 || y == 13))) {
                    col = 0xFF555C65;
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintLeatherStrap(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean edge = x == 0 || x == 15 || y == 0 || y == 15;
                boolean stitch = (x == 7 || x == 8) && (y % 4 == 1 || y % 4 == 2);
                int col;
                if (edge) {
                    col = 0xFF4F2B14;
                } else if (stitch) {
                    col = 0xFFD9B786;
                } else {
                    int h = Math.abs(hash(x, y, 33)) % 3;
                    col = h == 0 ? 0xFF8C512B : (h == 1 ? 0xFF7A4523 : 0xFF6E3D1E);
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintBrassBuckle(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean outerRim = x == 0 || y == 0 || x == 15 || y == 15;
                boolean innerRecess = x >= 4 && x <= 11 && y >= 4 && y <= 11;
                boolean pinBar = x >= 6 && x <= 9 && y >= 2 && y <= 8;
                int col;
                if (outerRim) {
                    col = 0xFF8C6317;
                } else if (pinBar) {
                    col = 0xFFFFF09C;
                } else if (innerRecess) {
                    col = 0xFF5E3F12;
                } else if (x + y < 10) {
                    col = 0xFFFFEB8A;
                } else {
                    col = (x + y) % 3 == 0 ? 0xFFE5B742 : 0xFFC79228;
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintQuiltedCushion(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int d1 = (x + y) % 8;
                int d2 = (x - y + 16) % 8;
                boolean tuft = (x % 8 == 4 && y % 8 == 4);
                boolean seam = d1 == 0 || d2 == 0;
                int col;
                if (tuft) {
                    col = 0xFFB8B2AA;
                } else if (seam) {
                    col = 0xFFD8D2CA;
                } else {
                    col = (x + y) % 2 == 0 ? 0xFFF7F5F2 : 0xFFECE8E2;
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintWickerWeave(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int bx = x / 4;
                int by = y / 4;
                int lx = x % 4;
                int ly = y % 4;
                boolean horizontal = ((bx + by) & 1) == 0;
                int col;
                if (horizontal) {
                    col = (ly == 0 || ly == 3) ? 0xFF8D6432 : (ly == 1 ? 0xFFDFB97D : 0xFFC69959);
                } else {
                    col = (lx == 0 || lx == 3) ? 0xFF865E2E : (lx == 1 ? 0xFFD5AB6B : 0xFFB98B4C);
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintOxidizedCopper(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean brassRim = x == 0 || y == 0 || x == 15 || y == 15;
                boolean rivet = (x == 2 || x == 13) && (y == 2 || y == 13);
                int col;
                if (rivet) {
                    col = 0xFFD4AC56;
                } else if (brassRim) {
                    col = 0xFF6B5332;
                } else {
                    int h = Math.abs(hash(x, y, 66)) % 5;
                    col =
                            switch (h) {
                                case 0 -> 0xFF57A892;
                                case 1 -> 0xFF478F7C;
                                case 2 -> 0xFF3A7567;
                                case 3 -> 0xFF4B846E;
                                default -> 0xFF63B49C;
                            };
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintFurBase(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int h = Math.abs(hash(x, y / 2, 77)) % 5;
                int col =
                        switch (h) {
                            case 0 -> 0xFFFFFFFF;
                            case 1 -> 0xFFF6F6F8;
                            case 2 -> 0xFFEDEFF3;
                            case 3 -> 0xFFFCFCFE;
                            default -> 0xFFE6E8EE;
                        };
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintAquaGlass(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean outerRim = x == 0 || y == 0 || x == 15 || y == 15;
                boolean innerRim = x == 1 || y == 1 || x == 14 || y == 14;
                boolean cornerHighlight =
                        (x <= 3 && y <= 1)
                                || (x <= 1 && y <= 3)
                                || (x >= 12 && y >= 14)
                                || (x >= 14 && y >= 12);
                int col;
                if (cornerHighlight) {
                    col = 0xC8FFFFFF;
                } else if (outerRim) {
                    col = 0x6E9EEBFF;
                } else if (innerRim) {
                    col = 0x34C4F2FF;
                } else {
                    // Crystal-clear viewing center so aquatic pets pop with zero milky veil
                    col = 0x10DDF7FF;
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintAquaWater(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean caustic = ((x + y * 2) % 9 == 0) || ((x * 2 - y + 32) % 11 == 0);
                boolean topFoam = y == 0 || y == 1;
                // Tintable bright base (alpha 255) so vertex tint (0x0F7EC4, alpha 150) sets rich deep aqua cleanly
                int col;
                if (topFoam) {
                    col = (x % 3 == 0) ? 0xFFFFFFFF : 0xFFEAF9FF;
                } else if (caustic) {
                    col = 0xFFF7FDFF;
                } else {
                    col = 0xFFDFF4FF;
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintSeabedSand(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int h = Math.abs(hash(x, y, 102)) % 8;
                int col =
                        switch (h) {
                            case 0 -> 0xFFA49065;
                            case 1 -> 0xFFEDE0AF;
                            case 2, 3 -> 0xFFE3CF95;
                            case 4, 5 -> 0xFFD9C386;
                            case 6 -> 0xFFC5AE72;
                            default -> 0xFFE8D7A0;
                        };
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintCoralPolyp(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int h = Math.abs(hash(x, y, 130)) % 6;
                int col =
                        switch (h) {
                            case 0 -> 0xFFFFFFFF;
                            case 1 -> 0xFFD8D2CC;
                            case 2 -> 0xFFE8E4DF;
                            default -> 0xFFF5F3F0;
                        };
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintKelpLeaf(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean vein = x == 7 || x == 8;
                boolean tip = (y % 4 == 0) && (x < 3 || x > 12);
                int col;
                if (tip) {
                    col = 0xFF1F6331;
                } else if (vein) {
                    col = 0xFF47B361;
                } else {
                    int h = Math.abs(hash(x, y, 140)) % 3;
                    col = h == 0 ? 0xFF2E8B47 : (h == 1 ? 0xFF399E52 : 0xFF24753A);
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintAirBubble(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean rim = x == 0 || y == 0 || x == 15 || y == 15;
                boolean specular = x >= 2 && x <= 5 && y >= 2 && y <= 5;
                int col;
                if (specular) {
                    col = 0xEBFFFFFF;
                } else if (rim) {
                    col = 0xA89DF0FF;
                } else {
                    col = 0x55B8F6FF;
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintCuteEye(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean bigCatchlight = x >= 2 && x <= 6 && y >= 2 && y <= 6;
                boolean smallCatchlight = x >= 10 && x <= 12 && y >= 10 && y <= 12;
                int col;
                if (bigCatchlight) {
                    col = 0xFFFFFFFF;
                } else if (smallCatchlight) {
                    col = 0xFFDDE8FF;
                } else if (y >= 12) {
                    col = 0xFF282633;
                } else {
                    col = 0xFF15141B;
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintBoneIvory(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int col =
                        (x == 0 || y == 0 || x == 15 || y == 15)
                                ? 0xFFD9D0BD
                                : ((x + y) % 5 == 0 ? 0xFFFFFDF8 : 0xFFF3EFE3);
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintAmethyst(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean highlight = (x + y <= 7) || (x - y == 4) || (x == 3 && y < 10);
                boolean deep = (x + y >= 23) || (x == 15 || y == 15);
                int col = highlight ? 0xFFE5BAFF : (deep ? 0xFF6B28B8 : ((x + y) % 3 == 0 ? 0xFFAD64FA : 0xFF9144E6));
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintIronMetal(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean border = x == 0 || y == 0 || x == 15 || y == 15;
                boolean sheen = (x + y == 6 || x + y == 7);
                int col = border ? 0xFF565E68 : (sheen ? 0xFFDCE3EC : ((y % 4 == 0) ? 0xFF8A929D : 0xFFA4ACB8));
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintFishScale(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int sx = (x + ((y / 4) % 2) * 2) % 4;
                int sy = y % 4;
                boolean rim = (sy == 3) || (sx == 0 && sy >= 2) || (sx == 3 && sy >= 2);
                int col = rim ? 0xFFDDE2EB : (sy == 0 ? 0xFFFFFFFF : 0xFFF2F5FA);
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintSnoutNose(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean nose = x >= 4 && x <= 11 && y >= 2 && y <= 7;
                boolean noseShine = x >= 5 && x <= 7 && y == 3;
                boolean mouthLine = (x == 7 || x == 8) && y >= 8 && y <= 11 || (y == 12 && x >= 5 && x <= 10);
                int col;
                if (noseShine) {
                    col = 0xFF4F4649;
                } else if (nose) {
                    col = 0xFF1F191C;
                } else if (mouthLine) {
                    col = 0xFF5A4C47;
                } else {
                    col = (x + y) % 3 == 0 ? 0xFFF7F4EE : 0xFFEAE3D8;
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintCharcoalDark(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int col = (x == 2 && y == 2) ? 0xFF45424D : ((x + y) % 4 == 0 ? 0xFF28252E : 0xFF1D1B22);
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintFairyWing(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean edge = x == 0 || y == 0 || x == 15 || y == 15;
                boolean vein = (x == y) || (x + y == 15);
                int col = edge ? 0xD8E8FCFF : (vein ? 0xC8D2F5FF : 0x8AA6EAFF);
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintBerryCharm(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int col;
                if (y < 5) {
                    col = (x + y) % 2 == 0 ? 0xFF2F8C3D : 0xFF44AB52;
                } else {
                    boolean glint = (x == 5 && y == 7) || (x == 10 && y == 11);
                    col = glint ? 0xFFFFB8B8 : ((x + y) % 3 == 0 ? 0xFFD92638 : 0xFFB81B2C);
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static void paintSeedPouch(NativeImage img, Tile t) {
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int col;
                if (y == 4 || y == 5) {
                    col = 0xFF9C342B; // ribbon tie
                } else {
                    int h = Math.abs(hash(x, y, 200)) % 3;
                    col = h == 0 ? 0xFFB89668 : (h == 1 ? 0xFFA68457 : 0xFF937247);
                }
                setTilePixel(img, t, x, y, col);
            }
        }
    }

    private static final class AtlasDynamicTexture extends DynamicTexture {
        AtlasDynamicTexture(NativeImage image) {
            super(() -> "fugu-pet-back-atlas", image);
            this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        }
    }
}
