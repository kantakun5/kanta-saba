package dev.fugu.companion.fabric.client.boss;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Deterministic procedural 1024x1024 PBR-inspired texture atlas generator for Ashvald:
 * <ul>
 *   <li>{@link #ARMOR_TEX_ID}: Damascus-forged black-iron plate with directional blue-steel speculars,
 *       beveled AO seams, domed rivets, battle scratches, ash weathering, gothic antique-gold filigree
 *       with dark patina, sculpted funerary iron mask with runes and tear channels, fractured chest
 *       furnace core, twill crimson-to-charcoal tattered cloak with antique-gold embroidered hem,
 *       512x256 forged greatsword steel with honed bevels, recessed runic fuller and edge nicks,
 *       cross-wrapped leather/wire hilt, interlocking chainmail underlayer, high-contrast ground
 *       fissure, basalt rock facets, and incandescent slash ribbon.</li>
 *   <li>{@link #EMISSIVE_TEX_ID}: incandescent vertical iron mask visor slit and twin eyes, multi-layer
 *       Voronoi lava furnace chest core, synced molten pauldron crack veins, smoldering cloak hem embers,
 *       and incandescent greatsword fuller + ancient runes + heat-fracture veins.</li>
 * </ul>
 *
 * <p>All procedural samplers are UV-normalized so {@link #generateArmorPixels(int)} and
 * {@link #generateEmissivePixels(int)} produce deterministic, scale-consistent results at any resolution
 * (including unit-test 128x128 and production 1024x1024). UV atlas regions are exposed as constants and
 * shared 1:1 with {@link AshvaldMeshGeometry}.
 */
public final class AshvaldTextures {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final int ATLAS_SIZE = 1024;

    public static final Identifier ARMOR_TEX_ID =
            Identifier.fromNamespaceAndPath("fugu", "boss/ashvald_armor");
    public static final Identifier EMISSIVE_TEX_ID =
            Identifier.fromNamespaceAndPath("fugu", "boss/ashvald_emissive");

    public record UvRect(float u0, float v0, float u1, float v1) {
        public static UvRect px(int x0, int y0, int x1, int y1) {
            float inv = 1.0f / ATLAS_SIZE;
            // Half-texel inset prevents bilinear bleed across tile seams.
            return new UvRect((x0 + 0.5f) * inv, (y0 + 0.5f) * inv, (x1 - 0.5f) * inv, (y1 - 0.5f) * inv);
        }

        public float lerpU(float t) {
            return u0 + (u1 - u0) * t;
        }

        public float lerpV(float t) {
            return v0 + (v1 - v0) * t;
        }
    }

    // Row 0 (y = 0..256): Armor metals, antique-gold filigree, funerary mask, chest furnace core
    public static final UvRect UV_BLACK_IRON = UvRect.px(0, 0, 256, 256);
    public static final UvRect UV_GOLD_TRIM = UvRect.px(256, 0, 512, 256);
    public static final UvRect UV_MASK_FACE = UvRect.px(512, 0, 768, 256);
    public static final UvRect UV_CHEST_CORE = UvRect.px(768, 0, 1024, 256);

    // Row 1 (y = 256..512): Pauldrons, tattered cape, greatsword blade (512px long x 256px wide tile)
    public static final UvRect UV_PAULDRON_IRON = UvRect.px(0, 256, 256, 512);
    public static final UvRect UV_CAPE_CLOTH = UvRect.px(256, 256, 512, 512);
    public static final UvRect UV_SWORD_BLADE = UvRect.px(512, 256, 1024, 512);

    // Row 2 (y = 512..768): Sword hilt, ground fissure decal, volcanic basalt rock, slash ribbon
    public static final UvRect UV_SWORD_HILT = UvRect.px(0, 512, 256, 768);
    public static final UvRect UV_FISSURE_DECAL = UvRect.px(256, 512, 512, 768);
    public static final UvRect UV_ROCK_DEBRIS = UvRect.px(512, 512, 768, 768);
    public static final UvRect UV_SLASH_TRAIL = UvRect.px(768, 512, 1024, 768);

    // Row 3 (y = 768..1024): Interlocking chainmail underlayer
    public static final UvRect UV_DARK_UNDERLAYER = UvRect.px(0, 768, 256, 1024);
    // Row 3 emissive-only tiles (cols 1..2 were unused): alpha-feathered flame wisp + ember spark billboards.
    public static final UvRect UV_FLAME_WISP = UvRect.px(256, 768, 512, 1024);
    public static final UvRect UV_EMBER_SPARK = UvRect.px(512, 768, 768, 1024);

    // Spec-name aliases (same rects as the canonical names above; kept for B-209 V2 callers).
    public static final UvRect UV_IRON_MASK = UV_MASK_FACE;
    public static final UvRect UV_GROUND_FISSURE = UV_FISSURE_DECAL;
    public static final UvRect UV_SLASH_RIBBON = UV_SLASH_TRAIL;

    private static volatile boolean registered;
    private static DynamicTexture armorTexture;
    private static DynamicTexture emissiveTexture;

    private AshvaldTextures() {}

    public static boolean ensureRegistered(Minecraft client) {
        if (client == null || client.getTextureManager() == null) {
            return false;
        }
        if (registered && isCurrentlyBound(client)) {
            return true;
        }
        synchronized (AshvaldTextures.class) {
            if (registered && isCurrentlyBound(client)) {
                return true;
            }
            // Resource reload (e.g. F3+T) may have cleared or replaced TextureManager entries.
            if (armorTexture != null) {
                try {
                    armorTexture.close();
                } catch (Throwable ignored) {
                }
                armorTexture = null;
            }
            if (emissiveTexture != null) {
                try {
                    emissiveTexture.close();
                } catch (Throwable ignored) {
                }
                emissiveTexture = null;
            }
            registered = false;
            NativeImage armorImg = null;
            NativeImage emissiveImg = null;
            DynamicTexture armorTex = null;
            DynamicTexture emissiveTex = null;
            try {
                int[] armorPixels = generateArmorPixels(ATLAS_SIZE);
                int[] emissivePixels = generateEmissivePixels(ATLAS_SIZE);

                armorImg = new NativeImage(ATLAS_SIZE, ATLAS_SIZE, false);
                emissiveImg = new NativeImage(ATLAS_SIZE, ATLAS_SIZE, false);
                for (int y = 0; y < ATLAS_SIZE; y++) {
                    int row = y * ATLAS_SIZE;
                    for (int x = 0; x < ATLAS_SIZE; x++) {
                        armorImg.setPixel(x, y, armorPixels[row + x]);
                        emissiveImg.setPixel(x, y, emissivePixels[row + x]);
                    }
                }

                armorTex = new DynamicTexture(() -> "fugu-ashvald-armor", armorImg);
                armorImg = null; // owned by DynamicTexture
                emissiveTex = new DynamicTexture(() -> "fugu-ashvald-emissive", emissiveImg);
                emissiveImg = null;

                client.getTextureManager().register(ARMOR_TEX_ID, armorTex);
                client.getTextureManager().register(EMISSIVE_TEX_ID, emissiveTex);
                armorTexture = armorTex;
                emissiveTexture = emissiveTex;
                registered = true;
                LOG.info("Registered procedural 1024x1024 Ashvald boss textures");
                return true;
            } catch (Throwable t) {
                if (armorTex != null) {
                    armorTex.close();
                }
                if (emissiveTex != null) {
                    emissiveTex.close();
                }
                if (armorImg != null && !armorImg.isClosed()) {
                    armorImg.close();
                }
                if (emissiveImg != null && !emissiveImg.isClosed()) {
                    emissiveImg.close();
                }
                LOG.warn("Failed to register Ashvald procedural textures", t);
                return false;
            }
        }
    }

    private static boolean isCurrentlyBound(Minecraft client) {
        DynamicTexture armor = armorTexture;
        DynamicTexture emissive = emissiveTexture;
        if (armor == null || emissive == null) {
            return false;
        }
        try {
            var tm = client.getTextureManager();
            return tm.getTexture(ARMOR_TEX_ID) == armor && tm.getTexture(EMISSIVE_TEX_ID) == emissive;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void closeIfLoaded(Minecraft client) {
        synchronized (AshvaldTextures.class) {
            if (!registered) {
                return;
            }
            try {
                if (client != null && client.getTextureManager() != null) {
                    client.getTextureManager().release(ARMOR_TEX_ID);
                    client.getTextureManager().release(EMISSIVE_TEX_ID);
                }
            } catch (Throwable ignored) {
            }
            if (armorTexture != null) {
                try {
                    armorTexture.close();
                } catch (Throwable ignored) {
                }
                armorTexture = null;
            }
            if (emissiveTexture != null) {
                try {
                    emissiveTexture.close();
                } catch (Throwable ignored) {
                }
                emissiveTexture = null;
            }
            registered = false;
        }
    }

    /** Generates deterministic ARGB pixels for {@code ashvald_armor} (unit-testable without OpenGL). */
    public static int[] generateArmorPixels(int size) {
        if (size <= 0) {
            return new int[0];
        }
        int[] out = new int[size * size];
        int tile = Math.max(1, size / 4);
        float invTile = 1.0f / tile;
        float invDoubleTile = 1.0f / (2.0f * tile);
        for (int y = 0; y < size; y++) {
            int ty = Math.min(3, y / tile);
            float v = ((y - ty * tile) + 0.5f) * invTile;
            int row = y * size;
            for (int x = 0; x < size; x++) {
                int tx = Math.min(3, x / tile);
                float u = ((x - tx * tile) + 0.5f) * invTile;
                int argb;
                if (ty == 0 && tx == 0) {
                    argb = sampleBlackIron(u, v, false);
                } else if (ty == 0 && tx == 1) {
                    argb = sampleGoldTrim(u, v);
                } else if (ty == 0 && tx == 2) {
                    argb = sampleIronMask(u, v);
                } else if (ty == 0 && tx == 3) {
                    argb = sampleChestCore(u, v);
                } else if (ty == 1 && tx == 0) {
                    argb = sampleBlackIron(u, v, true);
                } else if (ty == 1 && tx == 1) {
                    argb = sampleCapeCloth(u, v);
                } else if (ty == 1 && (tx == 2 || tx == 3)) {
                    float bladeU = ((x - 2 * tile) + 0.5f) * invDoubleTile;
                    argb = sampleSwordBlade(bladeU, v);
                } else if (ty == 2 && tx == 0) {
                    argb = sampleSwordHilt(u, v);
                } else if (ty == 2 && tx == 1) {
                    argb = sampleFissureDecal(u, v, false);
                } else if (ty == 2 && tx == 2) {
                    argb = sampleRockDebris(u, v, false);
                } else if (ty == 2 && tx == 3) {
                    argb = sampleSlashTrail(u, v, false);
                } else {
                    argb = sampleUnderlayer(u, v);
                }
                out[row + x] = argb;
            }
        }
        return out;
    }

    /**
     * Generates deterministic ARGB pixels for {@code ashvald_emissive}.
     *
     * <p>MC 26.2 {@code RenderPipelines.EYES} uses {@code BlendFunction.TRANSLUCENT} (normal alpha
     * blend), not the old additive blend. Non-emissive texels must therefore be fully transparent
     * {@code 0x00000000} (alpha 0) — opaque black {@code 0xFF000000} would paint a solid black patch
     * over the armor and occlude the glow. Lit texels carry a smooth alpha ramp (see
     * {@link #moltenGradient(float)}): {@code glow <= 0.04} yields {@code 0x00000000}. No texel in
     * this atlas is ever opaque black (alpha 255 with RGB 0).
     */
    public static int[] generateEmissivePixels(int size) {
        if (size <= 0) {
            return new int[0];
        }
        int[] out = new int[size * size];
        int tile = Math.max(1, size / 4);
        float invTile = 1.0f / tile;
        float invDoubleTile = 1.0f / (2.0f * tile);
        for (int y = 0; y < size; y++) {
            int ty = Math.min(3, y / tile);
            float v = ((y - ty * tile) + 0.5f) * invTile;
            int row = y * size;
            for (int x = 0; x < size; x++) {
                int tx = Math.min(3, x / tile);
                float u = ((x - tx * tile) + 0.5f) * invTile;
                // TRANSLUCENT eyes pass: non-emissive = fully transparent, never opaque black.
                int argb = 0x00000000;
                if (ty == 0 && tx == 0) {
                    argb = sampleBlackIronEmissive(u, v);
                } else if (ty == 0 && tx == 2) {
                    argb = sampleMaskEmissive(u, v);
                } else if (ty == 0 && tx == 3) {
                    argb = sampleChestCoreEmissive(u, v);
                } else if (ty == 1 && tx == 0) {
                    argb = samplePauldronEmissive(u, v);
                } else if (ty == 1 && tx == 1) {
                    argb = sampleCapeEmissive(u, v);
                } else if (ty == 1 && (tx == 2 || tx == 3)) {
                    float bladeU = ((x - 2 * tile) + 0.5f) * invDoubleTile;
                    argb = sampleSwordBladeEmissive(bladeU, v);
                } else if (ty == 2 && tx == 0) {
                    argb = sampleSwordHiltEmissive(u, v);
                } else if (ty == 2 && tx == 1) {
                    argb = sampleFissureDecal(u, v, true);
                } else if (ty == 2 && tx == 2) {
                    argb = sampleRockDebris(u, v, true);
                } else if (ty == 2 && tx == 3) {
                    argb = sampleSlashTrail(u, v, true);
                } else if (ty == 3 && tx == 1) {
                    argb = sampleFlameWispEmissive(u, v);
                } else if (ty == 3 && tx == 2) {
                    argb = sampleEmberSparkEmissive(u, v);
                }
                // UV_GOLD_TRIM (0,1) and UV_DARK_UNDERLAYER (3,0) stay fully transparent (0x00000000);
                // Row 3 cols 1..2 carry the alpha-feathered flame wisp / ember spark (never opaque black).
                out[row + x] = argb;
            }
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // 1. Forged Damascus Black Iron & Molten-Cracked Pauldron Plate
    // -------------------------------------------------------------------------

    private static int sampleBlackIron(float u, float v, boolean withScorchCracks) {
        // Multi-octave domain-warped Damascus steel ripples
        float warp1 = fbm4(u * 5.5f + 1.3f, v * 5.5f + 2.7f, 11);
        float warp2 = fbm3(u * 13.0f + warp1 * 2.2f, v * 13.0f - warp1 * 1.9f, 19);
        float damascusWave = (float) Math.sin((u * 16.0f + v * 9.0f + warp1 * 4.8f + warp2 * 1.6f) * Math.PI);
        float damascus = 0.5f + 0.5f * damascusWave;
        float hammerPits = fbm3(u * 26.0f, v * 26.0f, 29);
        float microGrain = valueNoise(u * 96.0f, v * 96.0f, 37);

        // Directional cool metallic specular band, kept restrained so the plate reads as
        // dark forged gunmetal instead of a washed-out blue-grey slate.
        float specBand = (float) Math.exp(-Math.pow((u * 0.72f + v * 0.68f - 0.62f + (warp1 - 0.5f) * 0.22f) * 2.7f, 2.0));
        // Heavy lacquer-black forged iron (B-209 P1-3): base held low so the tile mean
        // luminance lands in the ~58..70 dark-gunmetal band (the specular band averages
        // ~0.55 over the tile, so its *34 term alone contributes ~19). The wide tonal
        // range comes from the specular band, recessed AO seams and the cold-silver
        // lip/scratch accents below, not from a bright blue-grey base (slate/pewter).
        // Crisper hammered-steel micro-relief: a zero-mean fine octave on top of the
        // grain adds tactile close-up relief (std) without shifting the tile mean.
        float microRelief = valueNoise(u * 160.0f, v * 160.0f, 331);
        float base = 24.0f + damascus * 22.0f + hammerPits * 12.0f + microGrain * 6.0f
                + (microRelief - 0.5f) * 9.0f + specBand * 34.0f;

        // Plate perimeter beveled AO seam + inner specular rim (sharpened B-209:
        // narrower, deeper seam and a tighter bevel lip so plates read forged, not flat).
        float edge = Math.min(Math.min(u, 1.0f - u), Math.min(v, 1.0f - v));
        float lipBlend = 0.0f;
        if (edge < 0.036f) {
            // Deep recessed seam AO (panel boundary reads as a hard shadow line)
            float t = edge / 0.036f;
            base *= (0.30f + 0.38f * t);
        } else if (edge < 0.062f) {
            // Raised bevel lip: blended toward tempered dark gunmetal (118,122,134) below,
            // strongest on the top/left light-facing edges.
            boolean lightSide = (u < 0.062f || v < 0.062f);
            float lipBell = Math.clamp(1.0f - Math.abs(edge - 0.049f) / 0.010f, 0.0f, 1.0f);
            lipBlend = lipBell * (lightSide ? 0.88f : 0.44f);
            base += lightSide ? 28.0f : 10.0f;
        } else if (edge < 0.082f) {
            // Inner bevel crease AO
            base *= 0.70f;
        }

        // Forged cross-plate seams at the midlines: a hairline dark groove with a
        // machined highlight just beside it, dividing the flat into four plates.
        // Narrow bands, so the tile mean moves by well under one luminance point.
        float seamU = Math.abs(u - 0.5f);
        float seamV = Math.abs(v - 0.5f);
        if (seamU < 0.007f || seamV < 0.007f) {
            base *= 0.52f;
        } else if (seamU < 0.016f || seamV < 0.016f) {
            base += 13.0f;
        }

        // Domed forged rivets along the plate perimeter
        float rivetShade = sampleRivetShade(u, v);
        if (rivetShade != 0.0f) {
            base += rivetShade;
        }

        // Multi-angle battle scratches & gouges (bright exposed steel + dark shadow edge)
        float scratch1 = battleScratch(u, v, 1.35f, 0.85f, 0.29f, 0.0042f, 43);
        float scratch2 = battleScratch(u, v, -0.75f, 1.55f, 0.41f, 0.0034f, 53);
        float scratch3 = battleScratch(u, v, 2.15f, -0.45f, 0.53f, 0.0028f, 61);
        float scratchDelta = scratch1 + scratch2 * 0.85f + scratch3 * 0.70f;
        base += scratchDelta;

        // Soot smudges and subtle ash-dust weathering in recesses
        float soot = fbm4(u * 4.2f + 7.1f, v * 4.2f + 3.4f, 67);
        if (soot < 0.36f) {
            float sootFactor = (0.36f - soot) / 0.36f;
            base *= (1.0f - sootFactor * 0.30f);
        }
        float ashDust = fbm3(u * 10.5f + 2.4f, v * 10.5f + 8.1f, 73);
        float ashTint = (edge < 0.12f && ashDust > 0.62f) ? (ashDust - 0.62f) * 45.0f : 0.0f;

        // Near-neutral dark gunmetal: only a whisper of cold-iron blue, strongest
        // inside the specular band. The band is broad (tile mean ~0.55), so its blue
        // addition is kept at *3 (not *6) to hold mean B/R ~1.14, safely under 1.18.
        float r = base * 0.95f + ashTint * 1.05f;
        float g = base * 0.97f + ashTint * 1.00f;
        float b = base * 1.06f + specBand * 3.0f + ashTint * 0.96f;
        if (lipBlend > 0.0f) {
            // Tempered dark-gunmetal bevel highlight (118,122,134): kept well below
            // the old (155,160,172) silver so plate edges (pelvis/belt) never blow
            // out into a stark white band under Fresnel rim light.
            r = lerp(r, 118.0f, lipBlend);
            g = lerp(g, 122.0f, lipBlend);
            b = lerp(b, 134.0f, lipBlend);
        }
        if (scratchDelta > 6.0f) {
            // Bright exposed-steel core inside diagonal battle scratches
            float silver = Math.clamp(scratchDelta / 70.0f, 0.0f, 1.0f) * 0.70f;
            r = lerp(r, 195.0f, silver);
            g = lerp(g, 200.0f, silver);
            b = lerp(b, 210.0f, silver);
        }

        if (withScorchCracks) {
            float crack = pauldronCrackIntensity(u, v);
            if (crack > 0.0f) {
                // Scorched obsidian rim around crack, glowing ember undertone inside
                if (crack < 0.25f) {
                    float charAmt = crack / 0.25f;
                    r *= (1.0f - charAmt * 0.55f);
                    g *= (1.0f - charAmt * 0.65f);
                    b *= (1.0f - charAmt * 0.65f);
                } else {
                    float hot = (crack - 0.25f) / 0.75f;
                    r = r * 0.35f + 165.0f * hot + 42.0f;
                    g = g * 0.25f + 62.0f * hot * hot;
                    b = b * 0.20f + 14.0f * hot * hot;
                }
            }
        }

        return packArgb(255, clampByte(r), clampByte(g), clampByte(b));
    }

    private static float sampleRivetShade(float u, float v) {
        float margin = 0.115f;
        if (u > margin && u < 1.0f - margin && v > margin && v < 1.0f - margin) {
            return 0.0f;
        }
        float step = 0.16f;
        float offset = 0.08f;
        float du = ((u - offset) - Math.round((u - offset) / step) * step);
        float dv = ((v - offset) - Math.round((v - offset) / step) * step);
        // Only keep rivets aligned along perimeter bands
        boolean onBand =
                (Math.abs(u - offset) < 0.032f || Math.abs(u - (1.0f - offset)) < 0.032f
                        || Math.abs(v - offset) < 0.032f || Math.abs(v - (1.0f - offset)) < 0.032f);
        if (!onBand) {
            return 0.0f;
        }
        float r2 = du * du + dv * dv;
        float rad = 0.022f;
        float outerRad = 0.030f;
        if (r2 > outerRad * outerRad) {
            return 0.0f;
        }
        if (r2 > rad * rad) {
            // Recessed AO collar ring around the rivet
            return -24.0f;
        }
        float nx = du / rad;
        float ny = dv / rad;
        float nz = (float) Math.sqrt(Math.max(0.0f, 1.0f - nx * nx - ny * ny));
        // Top-left key light shading on domed rivet head (B-209: stronger dome
        // contrast and a broader specular cap so rivets stay defined up close)
        float ndotl = Math.max(0.0f, -nx * 0.55f - ny * 0.55f + nz * 0.63f);
        float spec = (float) Math.pow(Math.max(0.0f, -nx * 0.48f - ny * 0.48f + nz * 0.73f), 4.0);
        return -16.0f + ndotl * 78.0f + spec * 125.0f;
    }

    private static float battleScratch(
            float u, float v, float ax, float ay, float period, float width, int seed) {
        float proj = u * ax + v * ay;
        float warp = (fbm3(u * 8.0f, v * 8.0f, seed) - 0.5f) * 0.045f;
        float mod = positiveMod(proj + warp, period) - period * 0.5f;
        float absMod = Math.abs(mod);
        if (absMod > width * 2.2f) {
            return 0.0f;
        }
        float mask = fbm3(u * 4.5f + 3.1f, v * 4.5f + 1.7f, seed + 17);
        if (mask < 0.56f) {
            return 0.0f;
        }
        float strength = (mask - 0.56f) / 0.44f;
        if (absMod < width) {
            // Bright exposed metal core of the scratch
            return (1.0f - absMod / width) * 74.0f * strength;
        }
        // Subtle shadow groove right beside the scratch
        return -24.0f * (1.0f - (absMod - width) / (width * 1.2f)) * strength;
    }

    private static float pauldronCrackIntensity(float u, float v) {
        // Voronoi fracture network warped by fBm for authentic molten-plate cracks
        float wx = u * 4.8f + (fbm3(u * 7.0f, v * 7.0f, 293) - 0.5f) * 0.65f;
        float wy = v * 4.8f + (fbm3(u * 7.0f + 5.2f, v * 7.0f + 1.9f, 307) - 0.5f) * 0.65f;
        float edgeDist = voronoiEdge(wx, wy, 311);
        float regionMask = fbm3(u * 3.2f + 2.1f, v * 3.2f + 4.7f, 317);
        // Keep perimeter bevel slightly less cracked so plate structure reads cleanly
        float borderFade = smoothstep(0.05f, 0.16f, Math.min(Math.min(u, 1.0f - u), Math.min(v, 1.0f - v)));
        float threshold = 0.085f * (0.45f + 0.75f * regionMask) * borderFade;
        if (threshold <= 0.005f || edgeDist >= threshold) {
            return 0.0f;
        }
        float core = 1.0f - (edgeDist / threshold);
        return Math.clamp((float) Math.pow(core, 1.35) * 1.25f, 0.0f, 1.0f);
    }

    // -------------------------------------------------------------------------
    // 2. Antique Gold / Smoked Brass Gothic Filigree Trim
    // -------------------------------------------------------------------------

    private static int sampleGoldTrim(float u, float v) {
        float h = goldFiligreeHeight(u, v);
        // Finite-difference normal approximation for crisp relief lighting
        float eps = 0.004f;
        float hx = goldFiligreeHeight(u + eps, v);
        float hy = goldFiligreeHeight(u, v + eps);
        float gx = (h - hx) * 16.0f;
        float gy = (h - hy) * 16.0f;
        float light = Math.clamp(0.58f + gx * 0.42f + gy * 0.52f, 0.15f, 1.55f);
        float spec = (float) Math.pow(Math.clamp(0.45f + gx * 0.55f + gy * 0.65f, 0.0f, 1.0f), 6.0);

        float metalGrain = fbm3(u * 22.0f, v * 22.0f, 59);
        float patinaNoise = fbm3(u * 9.0f + 3.2f, v * 9.0f + 1.4f, 61);

        // Recessed crevices carry dark oxidized bronze/verdigris-black patina
        float patinaFactor = smoothstep(0.46f, 0.12f, h) * (0.65f + 0.35f * patinaNoise);

        // Smoked antique brass: dull old-gold highlights toward (218,176,96) on raised relief.
        float goldR = (150.0f + metalGrain * 30.0f) * light + spec * 72.0f;
        float goldG = (112.0f + metalGrain * 24.0f) * light + spec * 62.0f;
        float goldB = (36.0f + metalGrain * 12.0f) * light + spec * 26.0f;

        // Dark bronze shadow in crevices (~58,42,20), never murky grey-brown.
        float patR = 52.0f + patinaNoise * 16.0f;
        float patG = 38.0f + patinaNoise * 13.0f;
        float patB = 19.0f + patinaNoise * 9.0f;

        float r = lerp(goldR, patR, patinaFactor);
        float g = lerp(goldG, patG, patinaFactor);
        float b = lerp(goldB, patB, patinaFactor);
        return packArgb(255, clampByte(r), clampByte(g), clampByte(b));
    }

    private static float goldFiligreeHeight(float u, float v) {
        // Top and bottom gothic beaded border moldings
        float edgeV = Math.min(v, 1.0f - v);
        if (edgeV < 0.11f) {
            float rail = (float) Math.sin((edgeV / 0.11f) * Math.PI);
            float beads = 0.5f + 0.5f * (float) Math.sin(u * Math.PI * 24.0);
            return 0.32f + rail * (0.42f + 0.24f * beads);
        }
        if (edgeV < 0.16f) {
            return 0.14f; // recessed channel inside molding
        }

        // Repeating gothic arabesque scrollwork & pointed lancet arches in central band
        float cu = positiveMod(u * 3.0f, 1.0f) - 0.5f; // -0.5..0.5 per motif repeat
        float cv = (v - 0.5f) * 1.45f;                 // -0.5..0.5 across central band
        float absU = Math.abs(cu);
        float absV = Math.abs(cv);

        // Intertwined S-scroll tendrils
        float waveA = (float) Math.sin(u * Math.PI * 6.0) * 0.26f;
        float waveB = -waveA;
        float dScrollA = Math.abs(cv - waveA);
        float dScrollB = Math.abs(cv - waveB);
        float scroll = Math.max(
                smoothstep(0.085f, 0.018f, dScrollA),
                smoothstep(0.085f, 0.018f, dScrollB));

        // Gothic pointed diamond / fleur-de-lis filigree medallion at motif center
        float diamondDist = Math.abs((absU * 1.25f + absV * 1.35f) - 0.36f);
        float diamond = smoothstep(0.065f, 0.014f, diamondDist);
        float centerBud = smoothstep(0.14f, 0.03f, (float) Math.sqrt(absU * absU + absV * absV));

        // Fine spiral volutes tucked into the scroll loops
        float spiralD = Math.abs((float) Math.sqrt((absU - 0.25f) * (absU - 0.25f) + (absV - 0.14f) * (absV - 0.14f)) - 0.10f);
        float volute = smoothstep(0.045f, 0.010f, spiralD);

        float relief = Math.max(Math.max(scroll * 0.88f, diamond * 0.92f), Math.max(centerBud * 0.95f, volute * 0.78f));
        float fineHammer = fbm3(u * 18.0f, v * 18.0f, 67) * 0.10f;
        return Math.clamp(0.12f + relief * 0.80f + fineHammer, 0.0f, 1.0f);
    }

    // -------------------------------------------------------------------------
    // 3. Sculpted Funerary Iron Mask (Albedo & Emissive)
    // -------------------------------------------------------------------------

    private static int sampleIronMask(float u, float v) {
        float dx = Math.abs(u - 0.5f);
        float grain = fbm4(u * 14.0f, v * 14.0f, 71);
        float fine = valueNoise(u * 64.0f, v * 64.0f, 79);

        // Sculpted facial relief: brow arch, cheekbones, nasal bridge, hollowed cheeks
        float h = maskHeight(u, v);
        float eps = 0.005f;
        float gx = (h - maskHeight(u + eps, v)) * 11.0f;
        float gy = (h - maskHeight(u, v + eps)) * 11.0f;
        float light = Math.clamp(0.68f + gy * 0.55f - gx * 0.22f, 0.30f, 1.48f);
        float spec = (float) Math.pow(Math.clamp(0.42f + gy * 0.65f, 0.0f, 1.0f), 5.0);

        // Central vertical visor slit recessed in dark obsidian
        float slitHalfW = 0.036f * (1.0f - Math.abs(v - 0.50f) * 0.45f);
        if (dx < slitHalfW && v > 0.17f && v < 0.86f) {
            return packArgb(255, 16, 8, 8);
        }
        // Angled menacing eye sockets under brow arch
        float eyeV = 0.365f + (dx - 0.14f) * 0.24f;
        if (dx > 0.065f && dx < 0.255f && Math.abs(v - eyeV) < 0.026f) {
            return packArgb(255, 18, 10, 10);
        }

        // Recessed vertical tear channels running down from the eye sockets
        boolean tearChannel = dx > 0.135f && dx < 0.162f && v > 0.39f && v < 0.78f;
        // Forehead and cheekbone ancient rune carvings
        boolean runeCarved = isMaskRune(dx, v);

        float base = (44.0f + h * 58.0f + grain * 12.0f + fine * 5.0f) * light + spec * 46.0f;
        if (tearChannel) {
            base *= 0.38f;
        }
        if (runeCarved) {
            base *= 0.52f;
        }

        // Subtle antique-brass inlay trim along the crown brow band (v = 0.11..0.15)
        boolean crownTrim = v > 0.11f && v < 0.155f && dx < 0.42f;
        float r = base * 1.02f;
        float g = base * 1.00f;
        float b = base * 1.12f + spec * 10.0f;

        if (crownTrim) {
            // Antique-gold forehead inlay band (blended, not merely tinted)
            r = lerp(r, 168.0f * light, 0.75f);
            g = lerp(g, 128.0f * light, 0.75f);
            b = lerp(b, 52.0f * light, 0.75f);
        }
        // Cold-silver highlight running down the nasal bridge ridges flanking the slit.
        if (v > 0.20f && v < 0.78f && dx > 0.045f && dx < 0.09f) {
            float nasal = (float) Math.exp(-Math.pow((dx - 0.065f) / 0.016f, 2.0)) * 0.55f;
            r = lerp(r, 150.0f, nasal);
            g = lerp(g, 160.0f, nasal);
            b = lerp(b, 176.0f, nasal);
        }
        if (runeCarved) {
            // Faint oxidized gold-ash residue in carved runes
            r += 18.0f;
            g += 11.0f;
            b += 5.0f;
        }

        return packArgb(255, clampByte(r), clampByte(g), clampByte(b));
    }

    private static float maskHeight(float u, float v) {
        float dx = Math.abs(u - 0.5f);
        // General oval face convexity
        float faceCurve = Math.max(0.0f, 1.0f - (dx * dx * 3.4f + (v - 0.50f) * (v - 0.50f) * 2.2f));
        // Sharp brow ridge arching above the eyes
        float browArch = 0.305f + dx * 0.16f;
        float browRidge = (dx < 0.34f) ? (float) Math.exp(-Math.pow((v - browArch) / 0.042f, 2.0)) * 0.42f : 0.0f;
        // Prominent funerary cheekbones sweeping outward and down
        float cheekCenterU = 0.22f;
        float cheekCenterV = 0.52f;
        float cheek = (float) Math.exp(-((dx - cheekCenterU) * (dx - cheekCenterU) / 0.0085f
                + (v - cheekCenterV) * (v - cheekCenterV) / 0.016f)) * 0.46f;
        // Sunken eye sockets
        float eyeV = 0.365f + (dx - 0.14f) * 0.24f;
        float eyeSocket = (float) Math.exp(-((dx - 0.16f) * (dx - 0.16f) / 0.006f
                + (v - eyeV) * (v - eyeV) / 0.0028f)) * -0.42f;
        // Hollowed gaunt lower cheeks
        float gauntHollow = (float) Math.exp(-((dx - 0.23f) * (dx - 0.23f) / 0.010f
                + (v - 0.72f) * (v - 0.72f) / 0.014f)) * -0.26f;
        // Prominent vertical nasal bridge ridge flanking the central slit
        float nasalBridge = (v > 0.20f && v < 0.78f)
                ? (float) Math.exp(-Math.pow((dx - 0.065f) / 0.025f, 2.0)) * 0.28f
                : 0.0f;

        return Math.clamp(0.25f + faceCurve * 0.42f + browRidge + cheek + eyeSocket + gauntHollow + nasalBridge, 0.0f, 1.0f);
    }

    private static boolean isMaskRune(float dx, float v) {
        // Forehead sigil above brow
        if (v > 0.175f && v < 0.265f && dx > 0.07f && dx < 0.24f) {
            float lx = (dx - 0.07f) / 0.17f;
            float ly = (v - 0.175f) / 0.09f;
            if (Math.abs(lx - 0.5f) < 0.07f || Math.abs(Math.abs(lx - 0.5f) - ly * 0.45f) < 0.065f) {
                return true;
            }
        }
        // Cheekbone rune marks
        if (v > 0.56f && v < 0.74f && dx > 0.22f && dx < 0.31f) {
            float ly = (v - 0.56f) / 0.18f;
            float lx = (dx - 0.22f) / 0.09f;
            if (Math.abs(lx - 0.5f) < 0.11f || (Math.abs(ly - 0.33f) < 0.055f && lx > 0.2f)
                    || (Math.abs(ly - 0.67f) < 0.055f && lx < 0.8f)) {
                return true;
            }
        }
        return false;
    }

    private static int sampleMaskEmissive(float u, float v) {
        float dx = Math.abs(u - 0.5f);

        // Razor-thin incandescent central visor slit: |u-0.5| < 0.032 core, v = 0.24..0.72.
        float slitV = 0.0f;
        if (v > 0.22f && v < 0.74f) {
            float vFade = smoothstep(0.22f, 0.28f, v) * smoothstep(0.74f, 0.68f, v);
            float slitHalfW = 0.032f * (1.0f - Math.abs(v - 0.48f) * 0.30f);
            slitV = Math.max(0.0f, 1.0f - dx / slitHalfW) * vFade * 1.15f;
        }

        // Twin upturned blazing eye slits: |u-0.5| = 0.11..0.28, v = 0.34..0.44 band.
        float eyeV = 0.375f + (dx - 0.19f) * 0.22f;
        float eyeSlit = 0.0f;
        if (dx > 0.10f && dx < 0.29f && v > 0.32f && v < 0.46f) {
            float xFade = smoothstep(0.10f, 0.14f, dx) * smoothstep(0.29f, 0.24f, dx);
            float yGlow = Math.max(0.0f, 1.0f - Math.abs(v - eyeV) / 0.030f);
            eyeSlit = (float) Math.pow(yGlow, 1.35) * xFade * 1.10f;
        }
        // Concentrated white-hot twin eye cores
        float eyeCoreDist = (float) Math.sqrt((dx - 0.195f) * (dx - 0.195f) * 1.2f
                + (v - 0.392f) * (v - 0.392f) * 2.8f);
        float eyeCore = Math.max(0.0f, 1.0f - eyeCoreDist / 0.046f) * 1.35f;

        // Faint smoldering ember bleed down the tear channels (only just above the alpha cutoff)
        float tearGlow = 0.0f;
        if (v > 0.42f && v < 0.70f) {
            float td = Math.abs(dx - 0.148f);
            if (td < 0.016f) {
                tearGlow = (1.0f - td / 0.016f) * smoothstep(0.70f, 0.42f, v) * 0.34f;
            }
        }

        // Very faint orange halo hugging slit/eyes only; fades to alpha 0 via moltenGradient.
        float halo = 0.0f;
        if (dx < 0.075f && v > 0.20f && v < 0.76f) {
            halo = Math.max(halo, (1.0f - dx / 0.075f) * 0.16f);
        }
        if (eyeSlit > 0.0f || eyeCore > 0.0f) {
            float hd = Math.abs(v - eyeV);
            if (hd < 0.075f && dx > 0.08f && dx < 0.32f) {
                halo = Math.max(halo, (1.0f - hd / 0.075f) * 0.10f);
            }
        }

        float glow = Math.min(1.0f, Math.max(Math.max(Math.max(slitV, eyeSlit), eyeCore), Math.max(tearGlow, halo)));
        if (glow <= 0.04f) {
            return 0x00000000;
        }
        return moltenGradient(glow);
    }

    // -------------------------------------------------------------------------
    // 4. Shattered Black-Iron Chest Core with Voronoi Lava Furnace
    // -------------------------------------------------------------------------

    private static int sampleChestCore(float u, float v) {
        // Front-projection UV (u,v in 0..1): circular furnace centered at (0.50, 0.48).
        // B-209 V2: multi-layered volcanic core — white-gold heart (r<0.14), swirling
        // convection streams, dark slag islands, forged radial heat-flues and sharp
        // magma cracks (r=0.28..0.44) in the dark iron collar. Field seeds/formulas
        // are shared verbatim with sampleChestCoreEmissive so albedo and glow align.
        float dx = u - 0.5f;
        float dy = v - 0.48f;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);

        float warp = (fbm3(u * 9.0f, v * 9.0f, 83) - 0.5f) * 0.42f;
        float cellEdge = voronoiEdge(u * 6.5f + warp, v * 6.5f - warp, 89);
        float lavaField = fbm4(u * 12.0f + warp * 1.5f, v * 12.0f + warp, 97);
        float angle = (float) Math.atan2(dy, dx);
        // Spiral convection streams winding out of the heart.
        float convection = 0.5f + 0.5f * (float) Math.sin(angle * 3.0f - dist * 22.0f - lavaField * 6.0f);
        // Dark volcanic slag islands, confined to the annulus around the heart.
        float slagField = fbm4(u * 8.0f + warp, v * 8.0f - warp, 331);
        float island = smoothstep(0.60f, 0.76f, slagField)
                * smoothstep(0.15f, 0.21f, dist) * (1.0f - smoothstep(0.30f, 0.38f, dist));
        // Radial forged heat-flues: 9 spokes in the collar band.
        float sector = (float) (Math.PI * 2.0 / 9.0);
        float sectorLocal = positiveMod(angle, sector);
        float spokeDist = Math.min(sectorLocal, sector - sectorLocal);
        float flue = smoothstep(0.16f, 0.02f, spokeDist)
                * smoothstep(0.22f, 0.30f, dist) * (1.0f - smoothstep(0.38f, 0.45f, dist));
        // Sharp Voronoi magma cracks radiating into the collar (r=0.24..0.46).
        float crackThreshold = Math.max(0.0f, (0.46f - dist) * 0.32f);
        float vein = 0.0f;
        if (dist > 0.24f && crackThreshold > 0.01f && cellEdge < crackThreshold) {
            float c = 1.0f - cellEdge / crackThreshold;
            vein = (float) Math.pow(c, 1.3) * (1.0f - dist / 0.46f) * 1.15f;
        }
        float crackHeat = Math.min(1.0f, Math.max(vein, flue * 0.85f))
                * (1.0f - smoothstep(0.40f, 0.46f, dist));

        // Scorched housing iron (also the rim blend target inside the cavity).
        int iron = sampleBlackIron(u, v, false);
        float scorch = smoothstep(0.52f, 0.26f, dist);
        int ironR = clampByte(((iron >>> 16) & 0xFF) * (1.0f - scorch * 0.26f) + scorch * 34.0f);
        int ironG = clampByte(((iron >>> 8) & 0xFF) * (1.0f - scorch * 0.34f));
        int ironB = clampByte((iron & 0xFF) * (1.0f - scorch * 0.38f));

        if (dist < 0.145f) {
            // Blazing white-gold furnace heart.
            float heat = Math.clamp(1.0f - dist * 0.8f + (lavaField - 0.5f) * 0.08f, 0.85f, 1.0f);
            int glowArgb = moltenGradient(heat);
            return packArgb(255, (glowArgb >>> 16) & 0xFF, (glowArgb >>> 8) & 0xFF, glowArgb & 0xFF);
        }

        float rim = 0.36f + (lavaField - 0.5f) * 0.05f;
        if (dist < rim + 0.035f) {
            // Convective molten body: radial falloff modulated by the spiral
            // streams and lava mottling, dimmed inside slag islands.
            float heat = Math.clamp(0.92f - dist * 0.85f + (lavaField - 0.5f) * 0.34f
                    + (convection - 0.5f) * 0.26f, 0.28f, 1.0f);
            heat *= (1.0f - 0.58f * island);
            heat = Math.max(heat, crackHeat * 0.95f);
            int glowArgb = moltenGradient(heat * 0.95f);
            float r = (glowArgb >>> 16) & 0xFF;
            float g = (glowArgb >>> 8) & 0xFF;
            float b = glowArgb & 0xFF;
            // Slag islands read as dark volcanic rock with a faint ember undertone.
            float slagMix = island * 0.65f;
            r = lerp(r, 38.0f + lavaField * 16.0f, slagMix);
            g = lerp(g, 24.0f + lavaField * 9.0f, slagMix);
            b = lerp(b, 19.0f + lavaField * 6.0f, slagMix);
            // Blend the wavy cavity rim into the scorched collar (cracks stay lit).
            float rimBlend = smoothstep(rim - 0.025f, rim + 0.035f, dist) * (1.0f - crackHeat * 0.9f);
            r = lerp(r, ironR, rimBlend);
            g = lerp(g, ironG, rimBlend);
            b = lerp(b, ironB, rimBlend);
            return packArgb(255, clampByte(r), clampByte(g), clampByte(b));
        }

        if (crackHeat > 0.03f) {
            // Glowing crack / flue bleeding into the dark collar, fading by r=0.46.
            int glowArgb = moltenGradient(crackHeat);
            float mix = Math.clamp(crackHeat * 1.15f, 0.0f, 1.0f);
            int r = clampByte(lerp(ironR, (glowArgb >>> 16) & 0xFF, mix));
            int g = clampByte(lerp(ironG, (glowArgb >>> 8) & 0xFF, mix));
            int b = clampByte(lerp(ironB, glowArgb & 0xFF, mix));
            return packArgb(255, r, g, b);
        }
        return packArgb(255, ironR, ironG, ironB);
    }

    private static int sampleChestCoreEmissive(float u, float v) {
        // Circular furnace: center (0.50, 0.48), hard zero beyond r = 0.46
        // so no rectangle edge of this tile can ever show through the TRANSLUCENT eyes pass.
        // B-209 V2: shared fields with sampleChestCore (same seeds), but the slag
        // dimming is floored by construction — worst case in the annulus at the
        // contractual mid texel (r~=0.20) is glow~=0.35 (alpha>=60, R>=200 by the
        // moltenGradient ramp), and the heart (r<0.14) is floored at 0.85.
        float dx = u - 0.5f;
        float dy = v - 0.48f;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);
        if (dist > 0.46f) {
            return 0x00000000;
        }

        float warp = (fbm3(u * 9.0f, v * 9.0f, 83) - 0.5f) * 0.42f;
        float cellEdge = voronoiEdge(u * 6.5f + warp, v * 6.5f - warp, 89);
        float lavaField = fbm4(u * 12.0f + warp * 1.5f, v * 12.0f + warp, 97);
        float angle = (float) Math.atan2(dy, dx);
        float convection = 0.5f + 0.5f * (float) Math.sin(angle * 3.0f - dist * 22.0f - lavaField * 6.0f);
        float slagField = fbm4(u * 8.0f + warp, v * 8.0f - warp, 331);
        float island = smoothstep(0.60f, 0.76f, slagField)
                * smoothstep(0.15f, 0.21f, dist) * (1.0f - smoothstep(0.30f, 0.38f, dist));
        float sector = (float) (Math.PI * 2.0 / 9.0);
        float sectorLocal = positiveMod(angle, sector);
        float spokeDist = Math.min(sectorLocal, sector - sectorLocal);
        float flue = smoothstep(0.16f, 0.02f, spokeDist)
                * smoothstep(0.22f, 0.30f, dist) * (1.0f - smoothstep(0.38f, 0.45f, dist));

        // Radial body: 1.0 at the heart easing to 0.38 at r=0.44, modulated by the
        // spiral convection streams (factor 0.82..1.12) and lava mottling.
        float radial = 1.0f - 0.62f * smoothstep(0.08f, 0.44f, dist);
        float stream = 0.82f + 0.30f * convection + (lavaField - 0.5f) * 0.08f;
        float glow = radial * stream;
        // Slag islands dim (never extinguish) the annulus glow for internal depth.
        glow *= (1.0f - 0.48f * island);
        // White-gold heart floor: r<0.14 stays >=0.85 regardless of the streams.
        if (dist < 0.14f) {
            glow = Math.max(glow, 1.0f - dist / 0.14f * 0.15f);
        }

        // Sharp radial cracks + forged flues in the collar (r = 0.24..0.46).
        float crackThreshold = Math.max(0.0f, (0.46f - dist) * 0.32f);
        float veinGlow = 0.0f;
        if (dist > 0.24f && crackThreshold > 0.01f && cellEdge < crackThreshold) {
            float c = 1.0f - cellEdge / crackThreshold;
            veinGlow = (float) Math.pow(c, 1.3) * (1.0f - dist / 0.46f) * 1.15f;
        }
        float crackGlow = Math.min(1.0f, Math.max(veinGlow, flue * 0.85f));
        glow = Math.max(glow, crackGlow);

        // Clean fade to fully transparent by r = 0.46.
        glow *= (1.0f - smoothstep(0.42f, 0.46f, dist));
        glow = Math.min(1.0f, glow);
        if (glow <= 0.04f) {
            return 0x00000000;
        }
        return moltenGradient(glow);
    }

    private static int samplePauldronEmissive(float u, float v) {
        float crack = pauldronCrackIntensity(u, v);
        if (crack <= 0.04f) {
            return 0x00000000;
        }
        return moltenGradient(crack);
    }

    /** UV_BLACK_IRON emissive: only the deep forged crack lines carry a faint molten vein. */
    private static int sampleBlackIronEmissive(float u, float v) {
        float crack = pauldronCrackIntensity(u, v);
        if (crack <= 0.04f) {
            return 0x00000000;
        }
        // Subtler than the pauldron tile so form-1 plate stays near-dark; the veins surface in form 2.
        return moltenGradient(crack * 0.82f);
    }

    /** UV_SWORD_HILT emissive: only the central crest gem (u 0.42..0.58, v 0.45..0.55) glows. */
    private static int sampleSwordHiltEmissive(float u, float v) {
        if (u < 0.42f || u > 0.58f || v < 0.45f || v > 0.55f) {
            return 0x00000000;
        }
        float ex = (u - 0.5f) / 0.08f;
        float ey = (v - 0.5f) / 0.05f;
        float ellipse = ex * ex + ey * ey;
        if (ellipse > 1.0f) {
            return 0x00000000;
        }
        float facet = fbm3(u * 18.0f, v * 18.0f, 239);
        float glow = Math.clamp((1.0f - ellipse) * 0.75f + 0.35f + facet * 0.25f, 0.0f, 1.0f);
        return moltenGradient(glow);
    }

    // -------------------------------------------------------------------------
    // 5. High-Detail Twill Crimson-to-Charcoal Tattered Cloak + Gold Embroidery
    // -------------------------------------------------------------------------

    private static int sampleCapeCloth(float u, float v) {
        float hemLimit = capeHemLimit(u);
        if (v > hemLimit) {
            return 0x00000000; // ragged alpha cutout tatters
        }
        // Small burnt-through cinder holes near lower cloak
        if (v > 0.68f && v < hemLimit - 0.02f) {
            float hole = fbm3(u * 20.0f + 4.1f, v * 20.0f + 1.3f, 137);
            if (hole > 0.83f) {
                return 0x00000000;
            }
        }

        // Fine diagonal 2/2 twill fabric weave + deep vertical cloth drape folds
        float twillPhase = positiveMod(u * 78.0f + v * 78.0f, 4.0f);
        float twill = (twillPhase < 2.0f) ? 1.0f : 0.0f;
        float crossThread = (positiveMod(u * 78.0f - v * 78.0f, 4.0f) < 2.0f) ? 1.0f : 0.0f;
        float weave = twill * 0.65f + crossThread * 0.35f;

        float foldLarge = fbm4(u * 5.2f, v * 2.0f, 109);
        // Deep fold shading phase-locked to the geometry pleats in AshvaldMeshGeometry
        // .capeWaveZ (3 waves across u, drifting with cumulative depth v*4 across segments),
        // so texture valleys sit inside geometric recesses: valley ~0.52, crest ~1.12.
        double foldPhase = u * Math.PI * 6.0 + v * 3.4 + (foldLarge - 0.5f) * 1.1;
        float foldCrest = 0.5f - 0.5f * (float) Math.sin(foldPhase);
        float foldFineCrest = 0.5f - 0.5f * (float) Math.sin(u * Math.PI * 11.0f - v * 5.2f + (foldLarge - 0.5f) * 0.8f);
        float drapeShade = (0.52f + 0.60f * foldCrest * foldCrest) * (0.90f + 0.20f * foldFineCrest);

        // Deep dark-crimson cloth charring from v > 0.50 down to charcoal at the hem;
        // explicit lerp keeps the hem neutral charcoal (never magenta-tinted).
        float charFactor = smoothstep(0.50f, 0.90f, v + (foldLarge - 0.5f) * 0.12f);
        float crimsonR = (132.0f + weave * 26.0f) * drapeShade;
        float crimsonG = (21.0f + weave * 8.0f) * drapeShade;
        float crimsonB = (27.0f + weave * 9.0f) * drapeShade;
        float r = lerp(crimsonR, 27.0f, charFactor);
        float g = lerp(crimsonG, 21.0f, charFactor);
        float b = lerp(crimsonB, 23.0f, charFactor);

        // Antique-gold gothic embroidered band at v = 0.56..0.68
        float embroidery = capeGoldEmbroidery(u, v);
        if (embroidery > 0.0f) {
            float embLight = drapeShade * (0.90f + 0.25f * weave);
            r = lerp(r, 188.0f * embLight, embroidery);
            g = lerp(g, 146.0f * embLight, embroidery);
            b = lerp(b, 68.0f * embLight, embroidery);
        }

        // Torn hem (B-209 V2): charred fiber edges and scattered cinder embers
        // instead of a uniform singe band. Fibers run along v (warp threads), so
        // the char field varies fast across u and slowly along v; ember spots are
        // clustered islands, with a little ash-grey dust caught between them.
        float nearHem = hemLimit - v;
        if (nearHem < 0.07f) {
            float edgeT = 1.0f - nearHem / 0.07f;
            float fiber = fbm3(u * 70.0f, v * 10.0f, 151);
            float emberSpot = fbm4(u * 26.0f, v * 26.0f, 149);
            float ember = smoothstep(0.60f, 0.80f, emberSpot) * edgeT;
            // Charred fiber darkening, broken up fibre by fibre.
            float charAmt = edgeT * (0.35f + 0.65f * smoothstep(0.30f, 0.55f, fiber));
            r *= (1.0f - charAmt * 0.62f);
            g *= (1.0f - charAmt * 0.68f);
            b *= (1.0f - charAmt * 0.72f);
            b += charAmt * 6.0f; // faint blue-char undertone in burnt fibres
            // Scattered glowing cinder flecks (albedo side of the emissive sparks).
            r = lerp(r, 205.0f + emberSpot * 40.0f, ember * 0.75f);
            g = lerp(g, 62.0f + emberSpot * 45.0f, ember * 0.75f);
            b = lerp(b, 18.0f, ember * 0.75f);
            // Ash-grey dust flecks settled on the char between embers.
            float ashFleck = smoothstep(0.70f, 0.86f, fbm3(u * 34.0f, v * 34.0f, 157)) * edgeT * (1.0f - ember);
            r = lerp(r, 112.0f, ashFleck * 0.5f);
            g = lerp(g, 106.0f, ashFleck * 0.5f);
            b = lerp(b, 100.0f, ashFleck * 0.5f);
        }

        return packArgb(255, clampByte(r), clampByte(g), clampByte(b));
    }

    private static float capeHemLimit(float u) {
        float macro = fbm3(u * 4.5f, 1.7f, 127);
        float mid = fbm3(u * 13.0f, 4.2f, 131);
        float spikes = Math.abs((float) Math.sin(u * Math.PI * 11.0 + macro * 3.0f));
        return 0.77f + macro * 0.13f + mid * 0.07f + spikes * 0.025f;
    }

    private static float capeGoldEmbroidery(float u, float v) {
        if (v < 0.54f || v > 0.70f) {
            return 0.0f;
        }
        // Double parallel trim lines framing the v = 0.56..0.68 embroidered band
        float lineTop = smoothstep(0.011f, 0.003f, Math.abs(v - 0.565f));
        float lineBot = smoothstep(0.011f, 0.003f, Math.abs(v - 0.675f));
        // Gothic diamond & lancet zig-zag motif between the trim lines
        float periodU = positiveMod(u * 10.0f, 1.0f) - 0.5f;
        float localV = (v - 0.620f) / 0.048f;
        float diamond = smoothstep(0.18f, 0.04f, Math.abs(Math.abs(periodU * 2.0f) + Math.abs(localV) - 0.85f));
        float centerDot = smoothstep(0.28f, 0.08f, (float) Math.sqrt(periodU * periodU * 4.0f + localV * localV));
        return Math.max(Math.max(lineTop, lineBot), Math.max(diamond * 0.92f, centerDot * 0.85f));
    }

    private static int sampleCapeEmissive(float u, float v) {
        // Hard guarantee: cloth at/below v = 0.70 (waist cloth, upper cape) is 100% transparent,
        // so it can never render as a black patch in the TRANSLUCENT eyes pass.
        if (v <= 0.70f) {
            return 0x00000000;
        }
        float hemLimit = capeHemLimit(u);
        float nearHem = hemLimit - v;
        if (nearHem > 0.0f && nearHem < 0.058f) {
            float edgeT = 1.0f - nearHem / 0.058f;
            // B-209 V2: scattered cinder ember clusters along charred warp fibres,
            // not a uniform painted outline band. The cluster mask (shared seed
            // with the albedo flecks) leaves real transparent gaps between embers;
            // the fibre break-up extinguishes the glow where fibres are unburnt.
            float emberSpot = fbm4(u * 26.0f, v * 26.0f, 149);
            float fiber = fbm3(u * 70.0f, v * 10.0f, 151);
            float cluster = smoothstep(0.55f, 0.75f, emberSpot);
            float fiberBreak = smoothstep(0.32f, 0.52f, fiber);
            float glow = (float) Math.pow(edgeT, 1.25) * (0.08f + 0.92f * cluster)
                    * (0.30f + 0.70f * fiberBreak);
            // Isolated white-hot spark cores inside the hottest clusters.
            float sparkCore = smoothstep(0.78f, 0.92f, emberSpot) * edgeT;
            glow = Math.max(glow, sparkCore);
            if (glow > 0.04f) {
                return moltenGradient(Math.min(1.0f, glow * 0.95f));
            }
        }
        return 0x00000000;
    }

    // -------------------------------------------------------------------------
    // 6. 512x256 Colossal Greatsword Blade (Damascus Flats, Honed Bevel, Runic Fuller)
    // -------------------------------------------------------------------------

    private static int sampleSwordBlade(float u, float v) {
        // B-209 V3 (512px-long x 256px-wide tile, coordinated 1:1 with the
        // AshvaldMeshGeometry V3 UVs): u = 0..1 along the blade length
        // (0 = guard, 1 = tip, 512px) and v = 0..1 across the blade width
        // (0.5 = central fuller, 0 and 1 = cutting edges, 256px). The 4.8m
        // length now gets the full 512px axis instead of being squashed onto
        // 256px, so closeups no longer show coarse staircase pixels.
        float lengthT = u;
        float widthS = v;
        float distCenter = Math.abs(widthS - 0.5f) * 2.0f; // 0 at fuller, 1 at cutting edge

        // Crisp refined forged black-Damascus steel. Low-frequency warp only
        // (no high-frequency domain smearing), a gentle long Damascus wave
        // running mostly along the blade, and fine longitudinal satin grind
        // lines (varying across the width, coherent along the length) at
        // subtle contrast. Every noise axis is swapped with the UV swap so
        // the physical pattern (fast across width, slow along length) holds.
        float warp = fbm3(widthS * 3.0f, lengthT * 1.2f, 163);
        float damascus = 0.5f + 0.5f * (float) Math.sin((widthS * 14.0f - lengthT * 2.5f + (warp - 0.5f) * 2.4f) * Math.PI);
        float satin = 0.5f + 0.5f * (float) Math.sin((widthS * 55.0f + (warp - 0.5f) * 3.0f + lengthT * 0.8f) * Math.PI);
        // Elongated polish variation: fast across width, slow along length = long streaks.
        float polish = fbm3(widthS * 18.0f, lengthT * 2.5f, 173);
        // Fine grain kept square in pixel space (180 cells over 512px length,
        // 90 over 256px width = ~2.8px cells on both axes).
        float fine = valueNoise(lengthT * 180.0f, widthS * 90.0f, 179);

        float steel = 50.0f + damascus * 20.0f + satin * 10.0f + polish * 10.0f + fine * 4.0f;
        if (distCenter > 0.74f) {
            // Clean razor-defined silver cutting bevel: a crisp angled plane
            // rising to cold silver at the edge, with a narrow ridge highlight
            // exactly where flat meets bevel (distCenter ~= 0.76).
            float bevelT = Math.clamp((distCenter - 0.74f) / 0.26f, 0.0f, 1.0f);
            float bevelMix = smoothstep(0.74f, 0.88f, distCenter);
            float bevelSteel = 120.0f + bevelT * 65.0f + (float) Math.pow(bevelT, 2.0) * 35.0f;
            steel = lerp(steel, bevelSteel, bevelMix);
            float ridge = (float) Math.exp(-Math.pow((distCenter - 0.76f) / 0.012f, 2.0));
            steel += ridge * 38.0f;
        } else {
            // Subtle directional metallic sheen across the flat
            steel += distCenter * 26.0f;
        }

        // Dark forged fuller channel (distCenter < 0.22) with a sharp machined
        // rim highlight at distCenter ~= 0.24; both fade out toward the tip.
        float fullerFade = smoothstep(0.02f, 0.08f, lengthT) * (1.0f - smoothstep(0.84f, 0.92f, lengthT));
        if (distCenter < 0.22f) {
            float grooveCurve = distCenter / 0.22f;
            float groove = 0.32f + 0.34f * (float) Math.pow(grooveCurve, 1.4);
            steel *= lerp(1.0f, groove, fullerFade);
            // Engraved runes (distance-field strokes) darken the groove smoothly.
            float runeField = bladeRuneField(lengthT, widthS);
            if (runeField > 0.0f) {
                steel *= (1.0f - 0.45f * runeField * fullerFade);
            }
        }
        float rimDist = Math.abs(distCenter - 0.24f);
        if (rimDist < 0.02f) {
            steel += (1.0f - rimDist / 0.02f) * 30.0f * fullerFade;
        }

        // Very fine subtle micro-nicks along the edge: smoothfields, never
        // blocky dark squares — a soft chip dimple plus a bright burr beside it.
        // Fast variation along the 512px length axis, slower across the width.
        float nickField = fbm3(lengthT * 90.0f + 1.4f, widthS * 18.0f, 191);
        float chip = smoothstep(0.72f, 0.86f, nickField) * smoothstep(0.86f, 0.96f, distCenter);
        steel *= (1.0f - chip * 0.35f);
        float burr = smoothstep(0.62f, 0.72f, nickField) * (1.0f - smoothstep(0.72f, 0.82f, nickField))
                * smoothstep(0.82f, 0.90f, distCenter);
        steel += burr * 18.0f;

        // Subtle heat-blued temper and furnace soot near the crossguard (lengthT -> 0)
        float guardSoot = smoothstep(0.28f, 0.0f, lengthT);
        steel *= (1.0f - guardSoot * 0.30f);

        float r = steel * 0.93f;
        float g = steel * 1.00f;
        float b = steel * 1.16f + guardSoot * 14.0f;
        return packArgb(255, clampByte(r), clampByte(g), clampByte(b));
    }

    private static int sampleSwordBladeEmissive(float u, float v) {
        // B-209 V3 axis swap (see sampleSwordBlade): u = blade length 0..1
        // (512px, 0 = guard, 1 = tip), v = blade width 0..1 (256px, 0.5 =
        // central fuller, 0 and 1 = cutting edges).
        float lengthT = u;
        float widthS = v;
        float distCenter = Math.abs(widthS - 0.5f) * 2.0f; // 0 at fuller, 1 at edge

        // Smooth molten-iron magma vein running the fuller — a broad warm
        // channel plus a brighter molten core line, modulated by a slow
        // longitudinal magma field (elongated along the length) so it flows,
        // never blocks.
        float tipFade = smoothstep(0.93f, 0.84f, lengthT) * smoothstep(0.01f, 0.06f, lengthT);
        float channel = Math.max(0.0f, 1.0f - distCenter / 0.30f);
        float vein = (float) Math.pow(channel, 2.2) * 0.78f;
        float coreLine = Math.max(0.0f, 1.0f - distCenter / 0.10f);
        vein += (float) Math.pow(coreLine, 1.5) * 0.45f;
        float magma = fbm3(widthS * 22.0f, lengthT * 10.0f, 211);
        float fuller = vein * (0.85f + 0.30f * magma) * tipFade;

        // Ancient runes embedded in the vein: smooth distance-field strokes
        // (bladeRuneField) instead of hard boolean pixel blocks, so the glyphs
        // stay crisp anti-aliased curves and never alias into sawtooth stairs.
        // The field's soft halo (out to stroke distance 0.36) gives each glyph
        // a molten-glow bleed into the surrounding fuller channel.
        float runeGlow = bladeRuneField(lengthT, widthS) * tipFade;

        // B-209 V3: flowing molten Voronoi heat-fracture veins branching out
        // of the white-hot fuller across the flats and bevels. Two warped
        // Voronoi scales (square cells in pixel space: 12 cells over the
        // 512px length, 6 over the 256px width) put gold-hot crack cores
        // inside a wider deep-orange halo. A regional mask plus the sparse
        // crack network leaves broad cooled-iron islands fully transparent,
        // so the dark forged Damascus albedo still reads between the veins
        // instead of the blade becoming a solid orange stick.
        float warpA = fbm3(lengthT * 6.0f, widthS * 3.0f, 401);
        float warpB = fbm3(lengthT * 6.0f + 3.7f, widthS * 3.0f + 1.9f, 409);
        float cellEdge = voronoiEdge(
                lengthT * 12.0f + (warpA - 0.5f) * 1.6f,
                widthS * 6.0f + (warpB - 0.5f) * 1.6f, 419);
        float fineEdge = voronoiEdge(
                lengthT * 24.0f + (warpA - 0.5f) * 2.7f,
                widthS * 12.0f + (warpB - 0.5f) * 2.7f, 431);
        // Heat cores: bright gold at the crack centreline, decaying outward.
        float crackCore = smoothstep(0.11f, 0.0f, cellEdge);
        float fineCore = smoothstep(0.07f, 0.0f, fineEdge);
        float veinHeat = Math.max(
                (float) Math.pow(crackCore, 1.4) * 0.95f,
                (float) Math.pow(fineCore, 1.6) * 0.55f);
        // Wide smoldering halo hugging each crack (deep volcanic red-orange).
        float veinHalo = smoothstep(0.26f, 0.02f, cellEdge);
        veinHeat = Math.max(veinHeat, (float) Math.pow(veinHalo, 2.0) * 0.38f);
        // Flowing brightness: streaks elongated across the width, so hot
        // segments flare gold and reach outward from fuller to bevel while
        // neighbouring segments dull to deep red.
        float flow = fbm3(lengthT * 14.0f, widthS * 5.0f, 433);
        veinHeat *= 0.65f + 0.55f * flow;
        // Branching envelope: veins emerge from the fuller (distCenter
        // ~0.15) and taper out across the bevel by distCenter = 0.82.
        float branchFade = smoothstep(0.08f, 0.24f, distCenter)
                * (1.0f - smoothstep(0.62f, 0.82f, distCenter));
        // Cooled-iron island mask, elongated along the length: where the
        // field is high the cracks go cold and dark steel takes over.
        float islandField = fbm4(lengthT * 5.0f, widthS * 2.5f, 439);
        float veinRegion = smoothstep(0.36f, 0.58f, islandField);
        float fracture = veinHeat * branchFade * (0.25f + 0.75f * veinRegion) * tipFade;

        // Richer blazing incandescent cutting-edge aura (edgeDist < 0.16):
        // a white-gold razor core exactly on the edge, fading smoothly
        // through fiery orange-amber into the bevel, with only a slow
        // low-frequency variation along the length — the aura is continuous
        // from guard to near tip, never a flickering dotted line.
        float edgeDist = Math.min(widthS, 1.0f - widthS);
        float edgeGlow = 0.0f;
        if (edgeDist < 0.16f) {
            float across = smoothstep(0.16f, 0.0f, edgeDist);
            float slowVar = 0.90f + 0.18f * fbm3(lengthT * 6.0f, edgeDist * 8.0f, 227);
            float razor = Math.max(0.0f, 1.0f - edgeDist / 0.05f);
            edgeGlow = ((float) Math.pow(across, 1.6) * 0.85f
                    + (float) Math.pow(razor, 1.5) * 0.35f) * slowVar
                    * smoothstep(0.0f, 0.03f, lengthT)
                    * (1.0f - 0.20f * smoothstep(0.92f, 1.0f, lengthT));
        }

        // Between fuller, fracture veins and edge aura the flats stay fully
        // transparent in cooled-iron islands so the forged black-steel
        // albedo shows through. In Phase 1 the renderer dims this pass to a
        // smolder; in Phase 2 (intensity 1.0) the same texels erupt.
        float glow = Math.min(1.0f, Math.max(Math.max(fuller, runeGlow), Math.max(fracture, edgeGlow)));
        if (glow <= 0.04f) {
            return 0x00000000;
        }
        return moltenGradient(glow);
    }

    /**
     * Smooth distance-field rune strokes for the fuller (B-209 V3): returns
     * 1.0 on a stroke core, 0.0 beyond a soft anti-aliasing feather, instead of
     * the old hard boolean pixel blocks that aliased into sawtooth stairs.
     *
     * <p>{@code lengthT} runs along the 512px blade-length axis and
     * {@code widthS} across the 256px width axis (0.5 = fuller centre), so the
     * glyphs march down the length of the 4.8m blade with bold, well-spaced
     * proportions at 4.2m closeup. The falloff is generous: a full-strength
     * core out to stroke distance 0.10 feathering through a molten-glow halo
     * to 0.36, drawn in vertical/horizontal/cleanly-angled strokes whose
     * distances are evaluated continuously, so diagonals stay smooth curves.
     */
    private static float bladeRuneField(float lengthT, float widthS) {
        // 11 crisp glyphs spread over lengthT 0.045..0.905 (~39px cells on the
        // 512px axis, replacing the cramped 14-glyph layout) — the cell fade
        // below closes the first/last glyphs smoothly inside this span.
        if (lengthT < 0.045f || lengthT > 0.905f) {
            return 0.0f;
        }
        float localX = (widthS - 0.5f) / 0.085f; // -1..1 across central rune band
        float absX = Math.abs(localX);
        if (absX > 1.45f) {
            return 0.0f;
        }
        float cellT = (lengthT - 0.045f) / 0.86f * 11.0f;
        int glyphIndex = (int) Math.floor(cellT);
        float ly = cellT - glyphIndex; // 0..1 within glyph cell (along the length)
        // Feather the glyph cell ends so strokes never hard-clip at cell borders.
        float cellFade = smoothstep(0.0f, 0.18f, ly) * (1.0f - smoothstep(0.82f, 1.0f, ly));
        if (cellFade <= 0.0f) {
            return 0.0f;
        }
        float gy = Math.clamp((ly - 0.14f) / 0.72f, -0.2f, 1.2f); // ~0..1 in glyph, along length
        int variant = Math.floorMod(glyphIndex * 7 + 3, 4);

        // Stroke distances (0 on the stroke centreline) in glyph-local units:
        // localX across the width, gy along the length. With the V3 pixel
        // aspect (~22px per localX unit vs ~28px per gy unit per glyph on the
        // 512px axis) the diagonals land near clean 45-60 degree strokes.
        float spine = absX; // central spine stroke, running along the length
        float stroke = spine;
        switch (variant) {
            case 0 -> stroke = Math.min(spine, Math.abs(absX - (1.0f - gy) * 0.78f)); // Ansuz fork
            case 1 -> stroke = Math.min(spine,
                    Math.abs(absX + Math.abs(gy - 0.5f) * 1.3f - 0.72f)); // Othala diamond
            case 2 -> {
                float diag = Math.abs(localX * 0.65f - (gy - 0.5f));
                float bar = Math.abs(gy - 0.25f) + Math.max(0.0f, absX - 0.65f); // Naudiz cross
                stroke = Math.min(spine, Math.min(diag, bar));
            }
            default -> {
                float upright = Math.abs(absX - 0.45f)
                        + (gy < 0.15f ? 0.15f - gy : (gy > 0.85f ? gy - 0.85f : 0.0f));
                float crossbar = Math.abs(gy - 0.5f) + Math.max(0.0f, absX - 0.55f); // Hagalaz
                stroke = Math.min(upright, crossbar);
            }
        }
        // Distance-field falloff: full core inside 0.10, soft molten halo
        // feathering out to 0.36, then gently shaped so the halo stays a
        // glow bleed instead of a second hard stroke.
        float field = smoothstep(0.36f, 0.10f, stroke);
        field = (float) Math.pow(field, 1.3);
        return field * cellFade;
    }

    // -------------------------------------------------------------------------
    // 7. Cross-Wrapped Leather Grip, Wire Binding & Ornate Crossguard Metal
    // -------------------------------------------------------------------------

    private static int sampleSwordHilt(float u, float v) {
        if (v >= 0.74f) {
            // Ornate forged black-iron & antique-gold crossguard/pommel collar band
            float localV = (v - 0.74f) / 0.26f;
            if (localV < 0.18f || localV > 0.82f) {
                return sampleGoldTrim(u, localV);
            }
            int iron = sampleBlackIron(u, localV, false);
            float ridge = 0.5f + 0.5f * (float) Math.sin(u * Math.PI * 16.0);
            int r = clampByte(((iron >>> 16) & 0xFF) + ridge * 22.0f);
            int g = clampByte(((iron >>> 8) & 0xFF) + ridge * 18.0f);
            int b = clampByte((iron & 0xFF) + ridge * 14.0f);
            return packArgb(255, r, g, b);
        }

        // Central crest gem (u 0.42..0.58, v 0.45..0.55): dark ruby albedo under the emissive gem.
        {
            float ex = (u - 0.5f) / 0.08f;
            float ey = (v - 0.5f) / 0.05f;
            float ellipse = ex * ex + ey * ey;
            if (ellipse <= 1.0f) {
                float facet = fbm3(u * 18.0f, v * 18.0f, 239);
                float glowCore = Math.clamp(1.0f - ellipse, 0.0f, 1.0f);
                int r = clampByte(86.0f + glowCore * 90.0f + facet * 26.0f);
                int g = clampByte(14.0f + glowCore * 34.0f + facet * 10.0f);
                int b = clampByte(16.0f + glowCore * 22.0f);
                return packArgb(255, r, g, b);
            }
        }

        // Cross-wrapped dark leather grip (diamond crisscross bands) + twisted brass wire in valleys
        float diagA = positiveMod(u * 4.0f + v * 11.0f, 1.0f);
        float diagB = positiveMod(u * 4.0f - v * 11.0f, 1.0f);
        float strapA = (float) Math.sin(diagA * Math.PI);
        float strapB = (float) Math.sin(diagB * Math.PI);
        float leatherHeight = Math.max(strapA, strapB);

        // Metallic wire nestled into the valley seams between leather straps
        float valleyDist = Math.min(Math.min(diagA, 1.0f - diagA), Math.min(diagB, 1.0f - diagB));
        if (valleyDist < 0.055f) {
            float wireTwist = 0.5f + 0.5f * (float) Math.sin((u * 36.0f + v * 36.0f) * Math.PI);
            float wireLight = (1.0f - valleyDist / 0.055f) * (0.65f + 0.35f * wireTwist);
            int r = clampByte(115.0f * wireLight + 32.0f);
            int g = clampByte(86.0f * wireLight + 22.0f);
            int b = clampByte(40.0f * wireLight + 12.0f);
            return packArgb(255, r, g, b);
        }

        // Fine leather pebble grain
        float pebble = fbm3(u * 38.0f, v * 38.0f, 223);
        float wear = fbm3(u * 9.0f, v * 9.0f, 229);
        float shade = 0.52f + leatherHeight * 0.56f + pebble * 0.18f;
        int r = clampByte((46.0f + wear * 16.0f) * shade);
        int g = clampByte((30.0f + wear * 10.0f) * shade);
        int b = clampByte((24.0f + wear * 8.0f) * shade);
        return packArgb(255, r, g, b);
    }

    // -------------------------------------------------------------------------
    // 8. Interlocking Chainmail Underlayer
    // -------------------------------------------------------------------------

    private static int sampleUnderlayer(float u, float v) {
        // Dense European 4-in-1 style interlocking metal chainmail rings
        float cols = 18.0f;
        float rows = 22.0f;
        float ringA = sampleChainRing(u * cols, v * rows);
        float ringB = sampleChainRing(u * cols + 0.5f, v * rows + 0.5f);
        float ring = Math.max(ringA, ringB);

        float grime = fbm3(u * 10.0f, v * 10.0f, 277);
        if (ring <= 0.01f) {
            // Near-black gambeson backing visible through ring holes (max ring-to-hole contrast)
            int bg = clampByte(8.0f + grime * 6.0f);
            return packArgb(255, bg, bg, clampByte(bg * 1.12f));
        }

        float metal = (18.0f + ring * 94.0f) * (0.78f + 0.22f * grime);
        float spec = (float) Math.pow(Math.max(0.0f, ring - 0.45f) / 0.55f, 2.0) * 62.0f;
        int r = clampByte(metal * 0.96f + spec);
        int g = clampByte(metal * 1.00f + spec);
        int b = clampByte(metal * 1.12f + spec * 1.1f);
        return packArgb(255, r, g, b);
    }

    private static float sampleChainRing(float gx, float gy) {
        float fx = gx - (float) Math.floor(gx) - 0.5f;
        float fy = gy - (float) Math.floor(gy) - 0.5f;
        // Slightly oval ring profile
        float r = (float) Math.sqrt(fx * fx * 1.05f + fy * fy * 0.92f);
        float ringCenter = 0.34f;
        float halfThickness = 0.115f;
        float distFromWire = Math.abs(r - ringCenter);
        if (distFromWire > halfThickness) {
            return 0.0f;
        }
        float wireProfile = (float) Math.sqrt(Math.max(0.0f, 1.0f - (distFromWire / halfThickness) * (distFromWire / halfThickness)));
        // Top-left directional metallic highlight around the ring wire
        float dirLight = Math.clamp(0.62f - fy * 0.85f - fx * 0.45f, 0.22f, 1.15f);
        return Math.clamp(wireProfile * dirLight, 0.0f, 1.0f);
    }

    // -------------------------------------------------------------------------
    // 9. High-Contrast Ground Fissure, Basalt Rock Debris, and Incandescent Slash Trail
    // -------------------------------------------------------------------------

    private static int sampleFissureDecal(float u, float v, boolean emissive) {
        float endFade = Math.min(1.0f, Math.min(v * 5.2f, (1.0f - v) * 5.2f));
        if (endFade <= 0.02f) {
            return 0x00000000;
        }
        float jag = (fbm4(v * 11.0f, 2.3f, 239) - 0.5f) * 0.34f;
        float fineJag = (fbm3(v * 28.0f, u * 10.0f, 241) - 0.5f) * 0.08f;
        float d = Math.abs((u - 0.5f) + jag + fineJag) * 2.0f;

        // Secondary branching micro-fissures off the main chasm
        float branchEdge = voronoiEdge(u * 8.0f, v * 12.0f, 247);
        float maxW = 0.62f * endFade;
        boolean onBranch = d < maxW * 1.15f && branchEdge < 0.075f * endFade;

        if (d > maxW && !onBranch) {
            return 0x00000000;
        }
        float core = Math.max(0.0f, 1.0f - d / Math.max(0.04f, maxW * 0.42f));
        float branchGlow = onBranch ? (1.0f - branchEdge / (0.075f * endFade)) * (1.0f - d / (maxW * 1.25f)) * 0.82f : 0.0f;
        float heat = Math.min(1.0f, Math.max(core, branchGlow) * endFade);

        if (emissive) {
            return moltenGradient(heat);
        }
        if (heat > 0.28f) {
            // Armor lava core: take the molten RGB but keep it substantially opaque so the
            // crack reads as solid lava in the albedo pass (the emissive pass carries the glow).
            int lava = moltenGradient(heat);
            int lavaAlpha = (lava >>> 24) & 0xFF;
            int alpha = clampByte(Math.max(lavaAlpha, heat * 205.0f));
            return packArgb(alpha, (lava >>> 16) & 0xFF, (lava >>> 8) & 0xFF, lava & 0xFF);
        }
        // Jagged scorched basalt crust border around the molten fissure
        float crustNoise = fbm3(u * 22.0f, v * 22.0f, 251);
        float charAlpha = Math.clamp((1.0f - d / maxW) * 2.1f + (onBranch ? 0.55f : 0.0f), 0.0f, 1.0f);
        int c = clampByte(14.0f + crustNoise * 16.0f);
        return packArgb(clampByte(charAlpha * 245.0f), c + 6, c, c);
    }

    private static int sampleRockDebris(float u, float v, boolean emissive) {
        // Sharp angular basalt facets via Voronoi + porous volcanic pitting
        float warp = (fbm3(u * 6.0f, v * 6.0f, 251) - 0.5f) * 0.35f;
        float facetEdge = voronoiEdge(u * 5.5f + warp, v * 5.5f - warp, 257);
        float vein = Math.abs(fbm4(u * 9.5f + 4.0f, v * 9.5f, 263) - 0.5f);
        boolean glowingVein = vein < 0.042f || facetEdge < 0.048f;

        if (emissive) {
            float vGlow = vein < 0.042f ? (1.0f - vein / 0.042f) : 0.0f;
            float eGlow = facetEdge < 0.048f ? (1.0f - facetEdge / 0.048f) * 0.85f : 0.0f;
            float glow = Math.max(vGlow, eGlow);
            return glow > 0.04f ? moltenGradient(glow) : 0x00000000;
        }

        float grain = fbm4(u * 14.0f, v * 14.0f, 269);
        float pores = valueNoise(u * 54.0f, v * 54.0f, 271);
        float facetHighlight = smoothstep(0.06f, 0.22f, facetEdge);
        float base = 18.0f + grain * 30.0f + facetHighlight * 22.0f - (pores > 0.78f ? 14.0f : 0.0f);
        if (glowingVein) {
            return packArgb(255, clampByte(base + 65.0f), clampByte(base * 0.65f + 16.0f), clampByte(base * 0.5f));
        }
        int r = clampByte(base * 1.04f);
        int g = clampByte(base * 0.98f);
        int b = clampByte(base * 1.06f);
        return packArgb(255, r, g, b);
    }

    private static int sampleSlashTrail(float u, float v, boolean emissive) {
        // Slash ribbon UV: u = 0 (guard/blade base) .. 1 (tip side),
        // v = 0 (leading/newest blade edge) .. 1 (trailing/oldest tail).
        //
        // B-209 V3.18: white-hot translucent crescent (no hard outline).
        // The outer edge now curves inward naturally toward the tail
        // (uOuter = 1.0 - 0.10 * v^1.75; still >= 0.965 for v <= 0.55, so the
        // belly test region is never pierced) instead of a flat tip feather.
        // Opacity and heat are separated:
        //  * white-hot cores (#FFFCE8級, heat 0.94..1.00) on (1) the leading
        //    edge just behind the moving blade (v 0.00..0.15, u 0.18..0.99)
        //    and (2) the outer slash-arc spine (u 0.76..0.90 near uOuter,
        //    v 0.00..0.42);
        //  * vivid molten-to-bright orange streak body (v 0.14..0.54)
        //    -> heat 0.54..0.84 (never sinks dark);
        //  * dying deep-crimson tail (v > 0.54) -> heat 0.14..0.44, then
        //    feather-dissolves to transparent along the streaks.
        // Longitudinal motion-streak wisps (fast across u, slow along v) feather
        // the trailing edge. Hard guarantees, by construction:
        //  * u < 0.12 and v > 0.98 are strictly 0x00000000 in BOTH passes;
        //  * the belly (u 0.55..0.88, v 0.05..0.55) can never hit alpha 0 —
        //    uInner+0.12 <= 0.37 and uOuter-0.07 >= 0.895 there, so uMask = 1,
        //    and its worst case is alphaEnv ~= 0.31 (vDecay 0.42 x wisp 0.78),
        //    still far above the 0.03 emissive cutoff; the armor backing
        //    (alphaEnv * 0.48) stays continuous, <= 122, mean >= 80.
        if (u < 0.12f || v > 0.98f) {
            return 0x00000000;
        }
        float uInner = 0.12f + 0.28f * (float) Math.pow(v, 1.40);
        float uOuter = 1.0f - 0.10f * (float) Math.pow(v, 1.75);
        float uMask = smoothstep(uInner, uInner + 0.12f, u) * smoothstep(uOuter, uOuter - 0.07f, u);
        float vDecay = (float) Math.pow(1.0f - smoothstep(0.05f, 0.98f, v), 1.05);
        // Swept arc filaments along v: two elongated streak octaves, with the
        // wisp contrast widened (0.78..1.18) so bright and shadow streaks read.
        float streakA = fbm3(u * 22.0f, v * 2.5f, 281);
        float streakB = valueNoise(u * 46.0f, v * 5.0f, 283);
        float streak = Math.clamp(0.65f * streakA + 0.35f * streakB, 0.0f, 1.0f);
        float wisp = 0.78f + 0.40f * streak;
        float alphaEnv = Math.clamp(uMask * vDecay * wisp, 0.0f, 1.0f);
        // Organic feathering of the rear edge between filaments (v > 0.45):
        // the elongated streaks lick the trailing edge irregularly, so no
        // hard contour forms behind the belly (still far above the cutoff
        // inside the pinned belly region, which ends at v = 0.55).
        alphaEnv *= (1.0f - smoothstep(0.45f, 0.96f, v) * 0.55f * (1.0f - streak));
        alphaEnv = Math.clamp(alphaEnv, 0.0f, 1.0f);

        // --- 3-band heat ramp -------------------------------------------------
        // Vivid molten-to-bright orange wind-streak body (heat 0.54..0.84);
        // the streak term separates bright filaments from shadow veins so
        // the arc reads as flame, not a solid paddle, without sinking dark.
        float midHeat = Math.clamp(0.60f + 0.22f * smoothstep(0.18f, 0.89f, u)
                * (1.0f - smoothstep(0.12f, 0.55f, v)) + (streak - 0.5f) * 0.28f, 0.54f, 0.84f);
        float heat = midHeat;
        // Deep-crimson dying tail (heat 0.14..0.44); streaks feather it away.
        float tailHeat = Math.clamp(0.36f - 0.20f * smoothstep(0.54f, 0.95f, v)
                + (streak - 0.5f) * 0.16f, 0.14f, 0.44f);
        heat = lerp(heat, tailHeat, smoothstep(0.54f, 0.68f, v));
        // White-hot cores (heat 0.94..1.00) in two sharp places:
        //  (1) leading edge just behind the moving blade, and
        //  (2) the outer slash-arc spine hugging uOuter toward the tip.
        float leadCore = (1.0f - smoothstep(0.02f, 0.15f, v))
                * smoothstep(0.18f, 0.38f, u) * smoothstep(0.99f, 0.88f, u);
        float outerArcCore = smoothstep(0.76f, 0.90f, u)
                * smoothstep(uOuter, uOuter - 0.05f, u)
                * (1.0f - smoothstep(0.18f, 0.42f, v));
        float coreMix = Math.max(leadCore, outerArcCore * 0.92f);
        float coreHeat = Math.clamp(0.94f + 0.06f * smoothstep(0.18f, 0.38f, u)
                + (streak - 0.5f) * 0.04f, 0.94f, 1.0f);
        heat = lerp(heat, coreHeat, coreMix);
        heat = Math.clamp(heat, 0.06f, 1.0f);

        if (emissive) {
            if (alphaEnv <= 0.03f) {
                return 0x00000000;
            }
            int gradient = moltenGradient(heat);
            // V3.18: NO alpha floor. smoothstep(0.03, 0.58, alphaEnv) * 245
            // converges continuously to exactly 0 at the 0.03 cutoff (no step
            // at any rim), while the belly keeps a high mean alpha.
            int alpha = clampByte(smoothstep(0.03f, 0.58f, alphaEnv) * 245.0f);
            if (alpha <= 0) {
                return 0x00000000;
            }
            return packArgb(alpha, (gradient >>> 16) & 0xFF, (gradient >>> 8) & 0xFF, gradient & 0xFF);
        }

        // Armor pass: dark smoky-crimson backing on the same envelope — kept
        // darker/cooler than the old muddy orange curtain so it adds depth
        // under the emissive crescent without flattening the 3-band contrast.
        // V3.17: 0.48 (was 0.44) restores the armor-mean margin (>= 80)
        // thinned by the softer tip feather / vDecay, while capping the
        // belly maximum at 0.48 * 255 = 122.
        float alphaF = alphaEnv * 0.48f;
        if (alphaF <= 0.01f) {
            return 0x00000000;
        }
        float heatMix = Math.clamp(heat * 1.15f, 0.0f, 1.0f);
        int r = clampByte(lerp(38.0f, 118.0f, heatMix) + (streak - 0.5f) * 22.0f);
        int g = clampByte(lerp(14.0f, 30.0f, heatMix * heatMix) + (streak - 0.5f) * 8.0f);
        int b = clampByte(lerp(18.0f, 12.0f, heatMix));
        return packArgb(clampByte(alphaF * 255.0f), r, g, b);
    }

    /**
     * Alpha-feathered organic flame wisp for {@link #UV_FLAME_WISP} ({@code v = 0} top tip ..
     * {@code v = 1} bottom base). Strict zero-alpha margin on all four borders so camera-facing
     * billboard quads never show a straight polygon edge, even at close range. The silhouette is
     * domain-warped with a bulbous base and tapering, curling licks plus weaker secondary side
     * tongues; heat runs smoky crimson at the tips to a white-gold core near the base centre.
     * Never emits opaque black.
     */
    private static int sampleFlameWispEmissive(float u, float v) {
        if (u < 0.06f || u > 0.94f || v < 0.05f || v > 0.96f) {
            return 0x00000000;
        }
        float cx = 0.50f + (fbm3(u * 3.2f, v * 4.2f, 503) - 0.5f) * 0.24f * (1.0f - v);
        // Width profile: narrow wavy tip (v 0.08..0.28), widening mid-flame, bulbous base
        // (v 0.68..0.88), then a slight rounded narrowing into the bottom margin.
        float halfW = 0.03f
                + 0.09f * smoothstep(0.08f, 0.28f, v)
                + 0.10f * smoothstep(0.28f, 0.68f, v)
                + 0.12f * smoothstep(0.68f, 0.82f, v)
                - 0.08f * smoothstep(0.88f, 0.96f, v);
        float carve = fbm4(u * 6.5f, v * 5.5f, 509);
        halfW *= 0.72f + 0.56f * carve;
        // Keep the whole silhouette inside the zero-alpha margin even after warp/carve.
        halfW = Math.min(halfW, Math.min(cx - 0.10f, 0.90f - cx));
        if (halfW <= 0.01f) {
            return 0x00000000;
        }
        float d = Math.abs(u - cx);
        float mainEnv = 1.0f - smoothstep(halfW * 0.55f, halfW, d);
        // Secondary flame tongues on both flanks, noise-gated so they are asymmetric wisps
        // that merge into the main body instead of detached blobs.
        float tongueHalf = halfW * 0.38f;
        float tongueOff = halfW * 0.92f;
        float leftCx = Math.clamp(cx - tongueOff, 0.10f + tongueHalf, 0.90f - tongueHalf);
        float rightCx = Math.clamp(cx + tongueOff, 0.10f + tongueHalf, 0.90f - tongueHalf);
        float tongueFade = smoothstep(0.10f, 0.24f, v) * (1.0f - smoothstep(0.78f, 0.92f, v));
        float leftN = fbm4(u * 6.5f + 7.31f, v * 5.5f + 2.17f, 509);
        float rightN = fbm4(u * 6.5f + 13.77f, v * 5.5f + 5.43f, 509);
        float leftEnv = (1.0f - smoothstep(tongueHalf * 0.5f, tongueHalf, Math.abs(u - leftCx)))
                * tongueFade * smoothstep(0.38f, 0.72f, leftN);
        float rightEnv = (1.0f - smoothstep(tongueHalf * 0.5f, tongueHalf, Math.abs(u - rightCx)))
                * tongueFade * smoothstep(0.38f, 0.72f, rightN);
        float env = Math.max(mainEnv, Math.max(leftEnv, rightEnv) * 0.9f);
        float vEnv = smoothstep(0.05f, 0.16f, v) * (1.0f - smoothstep(0.88f, 0.96f, v));
        float envelope = Math.clamp(env * vEnv, 0.0f, 1.0f);
        if (envelope <= 0.04f) {
            return 0x00000000;
        }
        float centre = Math.clamp(1.0f - d / Math.max(halfW, 1e-4f), 0.0f, 1.0f);
        // Heat: smoky crimson tips (0.16..0.42) -> molten orange mid-flame (0.52..0.82)
        // -> white-gold incandescent core near the base centre (0.90..1.0).
        float heat = Math.clamp(
                lerp(0.18f, 0.68f, smoothstep(0.10f, 0.78f, v))
                        + centre * 0.22f
                        + smoothstep(0.68f, 0.88f, v) * centre * 0.15f
                        + (carve - 0.5f) * 0.08f,
                0.16f,
                1.0f);
        int grad = moltenGradient(heat);
        int gradA = (grad >>> 24) & 0xFF;
        if (gradA <= 0) {
            return 0x00000000;
        }
        int alpha = clampByte(gradA * envelope);
        if (alpha <= 0) {
            return 0x00000000;
        }
        return packArgb(alpha, (grad >>> 16) & 0xFF, (grad >>> 8) & 0xFF, grad & 0xFF);
    }

    /**
     * Soft radial ember spark for {@link #UV_EMBER_SPARK}: white-gold centre fading through a
     * warm orange halo, with alpha reaching zero well before the tile edges. Never opaque black.
     */
    private static int sampleEmberSparkEmissive(float u, float v) {
        float r = (float) Math.hypot(u - 0.5f, v - 0.5f) / 0.44f;
        if (r >= 1.0f) {
            return 0x00000000;
        }
        float core = (float) Math.pow(1.0f - r, 2.3);
        if (core <= 0.01f) {
            return 0x00000000;
        }
        float heat = Math.clamp(lerp(0.32f, 1.0f, core), 0.16f, 1.0f);
        int grad = moltenGradient(heat);
        int gradA = (grad >>> 24) & 0xFF;
        if (gradA <= 0) {
            return 0x00000000;
        }
        int alpha = clampByte(gradA * core);
        if (alpha <= 0) {
            return 0x00000000;
        }
        return packArgb(alpha, (grad >>> 16) & 0xFF, (grad >>> 8) & 0xFF, grad & 0xFF);
    }

    // -------------------------------------------------------------------------
    // Procedural Noise, Voronoi, Color & Math Utilities (Zero-Allocation)
    // -------------------------------------------------------------------------

    /**
     * Maps glow intensity {@code t} to an ARGB emissive texel for the TRANSLUCENT eyes pass.
     * {@code t <= 0.04} is fully transparent ({@code 0x00000000}); above that, alpha follows
     * {@code smoothstep(0.04, 0.75, t) * 255} so faint veins fade out instead of stamping a hard
     * edge, while the color ramp runs deep-crimson (210,35,8) -> molten orange (255,128,22) ->
     * white-hot gold (255,245,235). Alpha 255 is only reached near {@code t >= 0.75}, and RGB is
     * never (0,0,0) when alpha is 255, so no opaque-black texel can be produced.
     */
    private static int moltenGradient(float t) {
        float c = Math.clamp(t, 0.0f, 1.0f);
        if (c <= 0.04f) {
            return 0x00000000;
        }
        int a = clampByte(smoothstep(0.04f, 0.75f, c) * 255.0f);
        float r;
        float g;
        float b;
        if (c < 0.55f) {
            float k = (c - 0.04f) / 0.51f;
            r = lerp(210.0f, 255.0f, k);
            g = lerp(35.0f, 128.0f, k);
            b = lerp(8.0f, 22.0f, k);
        } else {
            float k = (c - 0.55f) / 0.45f;
            r = 255.0f;
            g = lerp(128.0f, 245.0f, k);
            b = lerp(22.0f, 235.0f, k);
        }
        return packArgb(a, clampByte(r), clampByte(g), clampByte(b));
    }

    /** Returns distance difference (F2 - F1) to the nearest Voronoi cell boundary (0 on crack line). */
    private static float voronoiEdge(float x, float y, int seed) {
        int ix = (int) Math.floor(x);
        int iy = (int) Math.floor(y);
        float minD1 = 8.0f;
        float minD2 = 8.0f;
        for (int dy = -1; dy <= 1; dy++) {
            int cy = iy + dy;
            for (int dx = -1; dx <= 1; dx++) {
                int cx = ix + dx;
                float px = cx + 0.15f + 0.70f * hashNoise(cx, cy, seed);
                float py = cy + 0.15f + 0.70f * hashNoise(cx, cy, seed + 101);
                float rx = px - x;
                float ry = py - y;
                float d = (float) Math.sqrt(rx * rx + ry * ry);
                if (d < minD1) {
                    minD2 = minD1;
                    minD1 = d;
                } else if (d < minD2) {
                    minD2 = d;
                }
            }
        }
        return minD2 - minD1;
    }

    private static float fbm3(float x, float y, int seed) {
        float sum = 0.0f;
        float amp = 0.54f;
        float freq = 1.0f;
        for (int i = 0; i < 3; i++) {
            sum += valueNoise(x * freq, y * freq, seed + i * 37) * amp;
            freq *= 2.04f;
            amp *= 0.48f;
        }
        return Math.clamp(sum, 0.0f, 1.0f);
    }

    private static float fbm4(float x, float y, int seed) {
        float sum = 0.0f;
        float amp = 0.50f;
        float freq = 1.0f;
        for (int i = 0; i < 4; i++) {
            sum += valueNoise(x * freq, y * freq, seed + i * 41) * amp;
            freq *= 2.03f;
            amp *= 0.50f;
        }
        return Math.clamp(sum, 0.0f, 1.0f);
    }

    private static float valueNoise(float x, float y, int seed) {
        int ix = (int) Math.floor(x);
        int iy = (int) Math.floor(y);
        float fx = x - ix;
        float fy = y - iy;
        fx = fx * fx * (3.0f - 2.0f * fx);
        fy = fy * fy * (3.0f - 2.0f * fy);
        float a = hashNoise(ix, iy, seed);
        float b = hashNoise(ix + 1, iy, seed);
        float c = hashNoise(ix, iy + 1, seed);
        float d = hashNoise(ix + 1, iy + 1, seed);
        float ab = a + (b - a) * fx;
        float cd = c + (d - c) * fx;
        return ab + (cd - ab) * fy;
    }

    private static float hashNoise(int x, int y, int seed) {
        int h = x * 374761393 + y * 668265263 + seed * 1442695041;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= (h >>> 16);
        return (h & 0xFFFF) / 65535.0f;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        if (edge0 == edge1) {
            return x < edge0 ? 0.0f : 1.0f;
        }
        float t = Math.clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * Math.clamp(t, 0.0f, 1.0f);
    }

    private static float positiveMod(float value, float modulus) {
        float m = value % modulus;
        return m < 0.0f ? m + modulus : m;
    }

    private static int clampByte(float v) {
        if (!Float.isFinite(v)) {
            return 0;
        }
        return Math.clamp(Math.round(v), 0, 255);
    }

    private static int packArgb(int a, int r, int g, int b) {
        return ((a & 0xFF) << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }
}
