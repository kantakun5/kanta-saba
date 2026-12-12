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

    // Row 1 (y = 256..512): Pauldrons, tattered cape, greatsword blade (512x256 wide tile)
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

    /** Generates deterministic ARGB pixels for {@code ashvald_emissive} (black = non-emissive in eyes pass). */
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
                int argb = 0xFF000000; // black = zero additive contribution in RenderTypes.eyes
                if (ty == 0 && tx == 2) {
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
                } else if (ty == 2 && tx == 1) {
                    argb = sampleFissureDecal(u, v, true);
                } else if (ty == 2 && tx == 2) {
                    argb = sampleRockDebris(u, v, true);
                } else if (ty == 2 && tx == 3) {
                    argb = sampleSlashTrail(u, v, true);
                }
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

        // Directional cool blue-steel metallic specular band
        float specBand = (float) Math.exp(-Math.pow((u * 0.72f + v * 0.68f - 0.62f + (warp1 - 0.5f) * 0.22f) * 4.2f, 2.0));
        float base = 24.0f + damascus * 24.0f + hammerPits * 14.0f + microGrain * 7.0f + specBand * 28.0f;

        // Plate perimeter beveled AO seam + inner specular rim
        float edge = Math.min(Math.min(u, 1.0f - u), Math.min(v, 1.0f - v));
        if (edge < 0.036f) {
            // Deep recessed seam AO
            float t = edge / 0.036f;
            base *= (0.34f + 0.36f * t);
        } else if (edge < 0.062f) {
            // Raised beveled lip highlight (stronger on top/left light-facing edges)
            boolean lightSide = (u < 0.062f || v < 0.062f);
            base += lightSide ? 28.0f : 12.0f;
        } else if (edge < 0.082f) {
            // Inner bevel crease AO
            base *= 0.78f;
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
            base *= (1.0f - sootFactor * 0.42f);
        }
        float ashDust = fbm3(u * 10.5f + 2.4f, v * 10.5f + 8.1f, 73);
        float ashTint = (edge < 0.12f && ashDust > 0.62f) ? (ashDust - 0.62f) * 45.0f : 0.0f;

        float r = base * 0.96f + ashTint * 1.05f;
        float g = base * 0.99f + ashTint * 1.00f;
        float b = base * 1.14f + specBand * 16.0f + ashTint * 0.96f;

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
        float rad = 0.020f;
        float outerRad = 0.027f;
        if (r2 > outerRad * outerRad) {
            return 0.0f;
        }
        if (r2 > rad * rad) {
            // Recessed AO collar ring around the rivet
            return -18.0f;
        }
        float nx = du / rad;
        float ny = dv / rad;
        float nz = (float) Math.sqrt(Math.max(0.0f, 1.0f - nx * nx - ny * ny));
        // Top-left key light shading on domed rivet head
        float ndotl = Math.max(0.0f, -nx * 0.55f - ny * 0.55f + nz * 0.63f);
        float spec = (float) Math.pow(Math.max(0.0f, -nx * 0.48f - ny * 0.48f + nz * 0.73f), 6.0);
        return -10.0f + ndotl * 42.0f + spec * 52.0f;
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
            return (1.0f - absMod / width) * 44.0f * strength;
        }
        // Subtle shadow groove right beside the scratch
        return -14.0f * (1.0f - (absMod - width) / (width * 1.2f)) * strength;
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

        float goldR = (152.0f + metalGrain * 34.0f) * light + spec * 82.0f;
        float goldG = (114.0f + metalGrain * 26.0f) * light + spec * 64.0f;
        float goldB = (48.0f + metalGrain * 14.0f) * light + spec * 24.0f;

        float patR = 32.0f + patinaNoise * 14.0f;
        float patG = 28.0f + patinaNoise * 16.0f;
        float patB = 20.0f + patinaNoise * 12.0f;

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

        float base = (34.0f + h * 34.0f + grain * 18.0f + fine * 6.0f) * light + spec * 30.0f;
        if (tearChannel) {
            base *= 0.46f;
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
            r = r * 0.45f + 88.0f * light;
            g = g * 0.45f + 64.0f * light;
            b = b * 0.45f + 28.0f * light;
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

        // Razor-sharp incandescent central vertical visor slit (white-hot core -> orange -> crimson)
        float slitV = 0.0f;
        if (v > 0.17f && v < 0.85f) {
            float vFade = smoothstep(0.17f, 0.23f, v) * smoothstep(0.85f, 0.77f, v);
            float slitHalfW = 0.048f * (1.0f - Math.abs(v - 0.50f) * 0.35f);
            slitV = Math.max(0.0f, 1.0f - dx / slitHalfW) * vFade;
        }

        // Twin blazing eye slits angled fiercely beneath the brow + white-hot iris flames
        float eyeV = 0.365f + (dx - 0.14f) * 0.24f;
        float eyeSlit = 0.0f;
        if (dx > 0.055f && dx < 0.275f) {
            float xFade = smoothstep(0.055f, 0.095f, dx) * smoothstep(0.275f, 0.225f, dx);
            float yGlow = Math.max(0.0f, 1.0f - Math.abs(v - eyeV) / 0.034f);
            eyeSlit = yGlow * xFade * 1.10f;
        }
        // Concentrated white-hot twin eye cores
        float eyeCoreDist = (float) Math.sqrt((dx - 0.155f) * (dx - 0.155f) * 1.2f
                + (v - 0.368f) * (v - 0.368f) * 2.8f);
        float eyeCore = Math.max(0.0f, 1.0f - eyeCoreDist / 0.048f) * 1.35f;

        // Subtle smoldering ember bleed down the tear channels
        float tearGlow = 0.0f;
        if (v > 0.39f && v < 0.70f) {
            float td = Math.abs(dx - 0.148f);
            if (td < 0.018f) {
                tearGlow = (1.0f - td / 0.018f) * smoothstep(0.70f, 0.40f, v) * 0.42f;
            }
        }

        float glow = Math.min(1.0f, Math.max(Math.max(slitV * 1.12f, eyeSlit), Math.max(eyeCore, tearGlow)));
        if (glow <= 0.015f) {
            return 0xFF000000;
        }
        return moltenGradient(glow);
    }

    // -------------------------------------------------------------------------
    // 4. Shattered Black-Iron Chest Core with Voronoi Lava Furnace
    // -------------------------------------------------------------------------

    private static int sampleChestCore(float u, float v) {
        float dx = u - 0.5f;
        float dy = (v - 0.46f) * 1.12f;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);

        // Voronoi shattered armor shell plates radiating from the furnace center
        float warp = (fbm3(u * 9.0f, v * 9.0f, 83) - 0.5f) * 0.42f;
        float cellEdge = voronoiEdge(u * 6.5f + warp, v * 6.5f - warp, 89);
        float lavaField = fbm4(u * 12.0f + warp * 1.5f, v * 12.0f + warp, 97);

        // Open central furnace cavity + radial fracture cracks
        boolean inCoreCavity = dist < 0.21f + (lavaField - 0.5f) * 0.06f;
        float crackThreshold = Math.max(0.0f, (0.44f - dist) * 0.32f);
        boolean inCrack = dist < 0.43f && cellEdge < crackThreshold;

        if (inCoreCavity || inCrack) {
            float heat = inCoreCavity
                    ? Math.clamp(1.0f - dist / 0.24f + lavaField * 0.32f, 0.25f, 1.0f)
                    : Math.clamp((1.0f - cellEdge / Math.max(0.01f, crackThreshold)) * (1.0f - dist / 0.45f), 0.15f, 0.90f);
            // Darkened cooled magma crust floating inside the furnace cavity
            if (inCoreCavity && lavaField < 0.32f && dist > 0.09f) {
                return packArgb(255, 24, 15, 16);
            }
            int glowArgb = moltenGradient(heat * 0.72f);
            // Slightly deeper albedo tone so additive emissive pass pops dramatically
            int r = ((glowArgb >>> 16) & 0xFF) * 3 / 4;
            int g = ((glowArgb >>> 8) & 0xFF) * 3 / 4;
            int b = (glowArgb & 0xFF) * 3 / 4;
            return packArgb(255, r, g, b);
        }

        // Outer fractured black iron darkened with intense furnace scorch near rim
        int iron = sampleBlackIron(u, v, false);
        if (dist < 0.48f) {
            float scorch = smoothstep(0.48f, 0.22f, dist);
            int r = clampByte(((iron >>> 16) & 0xFF) * (1.0f - scorch * 0.45f) + scorch * 18.0f);
            int g = clampByte(((iron >>> 8) & 0xFF) * (1.0f - scorch * 0.55f));
            int b = clampByte((iron & 0xFF) * (1.0f - scorch * 0.58f));
            return packArgb(255, r, g, b);
        }
        return iron;
    }

    private static int sampleChestCoreEmissive(float u, float v) {
        float dx = u - 0.5f;
        float dy = (v - 0.46f) * 1.12f;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);
        if (dist > 0.46f) {
            return 0xFF000000;
        }

        float warp = (fbm3(u * 9.0f, v * 9.0f, 83) - 0.5f) * 0.42f;
        float cellEdge = voronoiEdge(u * 6.5f + warp, v * 6.5f - warp, 89);
        float lavaField = fbm4(u * 12.0f + warp * 1.5f, v * 12.0f + warp, 97);

        // Multi-layer furnace glow: incandescent white-hot heart -> molten lava cells -> radiating cracks
        float coreBase = Math.max(0.0f, 1.0f - dist / 0.24f);
        float coreGlow = (float) Math.pow(coreBase, 1.35) * (0.85f + 0.40f * lavaField);
        if (dist > 0.08f && lavaField < 0.30f) {
            coreGlow *= 0.28f; // dark floating iron slag crust
        }

        float crackThreshold = Math.max(0.0f, (0.45f - dist) * 0.34f);
        float veinGlow = 0.0f;
        if (crackThreshold > 0.01f && cellEdge < crackThreshold) {
            float c = 1.0f - cellEdge / crackThreshold;
            veinGlow = (float) Math.pow(c, 1.2) * (1.0f - dist / 0.46f) * 1.08f;
        }

        // Soft ambient crimson furnace halo bleeding around the cavity
        float halo = Math.max(0.0f, 1.0f - dist / 0.38f) * 0.24f;
        float glow = Math.min(1.0f, Math.max(coreGlow, veinGlow) + halo * coreBase);
        if (glow <= 0.02f) {
            return 0xFF000000;
        }
        return moltenGradient(glow);
    }

    private static int samplePauldronEmissive(float u, float v) {
        float crack = pauldronCrackIntensity(u, v);
        if (crack <= 0.02f) {
            return 0xFF000000;
        }
        return moltenGradient(crack);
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
        float foldFine = (float) Math.sin((u * 9.0f + foldLarge * 2.4f) * Math.PI) * 0.5f + 0.5f;
        float drapeShade = 0.64f + foldLarge * 0.34f + foldFine * 0.20f;

        // Deep regal crimson upper cloth charring smoothly to ash-black charcoal at the hem
        float charFactor = smoothstep(0.42f, 0.88f, v + (foldLarge - 0.5f) * 0.14f);
        float r = (104.0f + weave * 14.0f) * drapeShade * (1.0f - charFactor * 0.78f);
        float g = (17.0f + weave * 5.0f) * drapeShade * (1.0f - charFactor * 0.58f);
        float b = (22.0f + weave * 6.0f) * drapeShade * (1.0f - charFactor * 0.58f);

        // Smoked antique-gold gothic embroidered border band near v = 0.60..0.72
        float embroidery = capeGoldEmbroidery(u, v);
        if (embroidery > 0.0f) {
            float survive = 1.0f - charFactor * 0.62f;
            float embLight = drapeShade * (0.85f + 0.30f * weave);
            r = lerp(r, 152.0f * embLight * survive, embroidery);
            g = lerp(g, 114.0f * embLight * survive, embroidery);
            b = lerp(b, 48.0f * embLight * survive, embroidery);
        }

        // Ash-gray scorch dust & glowing ember singe right along the torn hem
        float nearHem = hemLimit - v;
        if (nearHem < 0.045f) {
            float edgeT = 1.0f - nearHem / 0.045f;
            float emberNoise = fbm3(u * 24.0f, v * 24.0f, 149);
            r = r * (1.0f - edgeT * 0.5f) + edgeT * (48.0f + emberNoise * 85.0f);
            g = g * (1.0f - edgeT * 0.6f) + edgeT * (14.0f + emberNoise * 30.0f);
            b = b * (1.0f - edgeT * 0.7f);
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
        if (v < 0.58f || v > 0.73f) {
            return 0.0f;
        }
        // Double parallel trim lines
        float lineTop = smoothstep(0.011f, 0.003f, Math.abs(v - 0.602f));
        float lineBot = smoothstep(0.011f, 0.003f, Math.abs(v - 0.708f));
        // Gothic diamond & lancet zig-zag motif between the trim lines
        float periodU = positiveMod(u * 10.0f, 1.0f) - 0.5f;
        float localV = (v - 0.655f) / 0.048f;
        float diamond = smoothstep(0.18f, 0.04f, Math.abs(Math.abs(periodU * 2.0f) + Math.abs(localV) - 0.85f));
        float centerDot = smoothstep(0.28f, 0.08f, (float) Math.sqrt(periodU * periodU * 4.0f + localV * localV));
        return Math.max(Math.max(lineTop, lineBot), Math.max(diamond * 0.92f, centerDot * 0.85f));
    }

    private static int sampleCapeEmissive(float u, float v) {
        float hemLimit = capeHemLimit(u);
        float nearHem = hemLimit - v;
        if (nearHem > 0.0f && nearHem < 0.058f) {
            float edgeT = 1.0f - nearHem / 0.058f;
            float cinder = fbm4(u * 26.0f, v * 26.0f, 149);
            float spark = edgeT * (0.45f + 0.85f * cinder);
            if (spark > 0.22f) {
                float normalized = Math.clamp((spark - 0.22f) / 0.78f, 0.0f, 1.0f);
                return moltenGradient(normalized * 0.95f);
            }
        }
        return 0xFF000000;
    }

    // -------------------------------------------------------------------------
    // 6. 512x256 Colossal Greatsword Blade (Damascus Flats, Honed Bevel, Runic Fuller)
    // -------------------------------------------------------------------------

    private static int sampleSwordBlade(float u, float v) {
        // u = 0..1 across blade width (0.5 = central fuller), v = 0 (guard) .. 1 (tip)
        float distCenter = Math.abs(u - 0.5f) * 2.0f; // 0 at center, 1 at cutting edge

        // Domain-warped fine Damascus steel pattern across the flats
        float warp = fbm4(u * 9.0f, v * 5.0f, 163);
        float damascus = 0.5f + 0.5f * (float) Math.sin((u * 24.0f + v * 12.0f + warp * 5.5f) * Math.PI);
        float polishStreak = fbm3(u * 42.0f, v * 8.0f, 173);
        float fine = valueNoise(u * 120.0f, v * 60.0f, 179);

        // Dark forged steel base rising sharply toward the honed cutting bevel
        float steel = 36.0f + damascus * 26.0f + polishStreak * 18.0f + fine * 8.0f;
        if (distCenter > 0.72f) {
            // Sharp angled bevel plane with bright metallic specular catch
            float bevelT = (distCenter - 0.72f) / 0.28f;
            steel += 48.0f + bevelT * 74.0f + (float) Math.pow(bevelT, 2.5) * 42.0f;
            // Crisp ridge highlight where flat meets cutting bevel
            if (distCenter < 0.76f) {
                steel += 32.0f;
            }
        } else {
            // Subtle directional metallic sheen across the flat
            steel += distCenter * 34.0f;
        }

        // Deep recessed central blood-groove (fuller) from guard to near tip
        boolean inFuller = distCenter < 0.21f && v < 0.89f;
        boolean onFullerRim = distCenter >= 0.21f && distCenter < 0.25f && v < 0.90f;
        if (inFuller) {
            // Concave shadow inside fuller, darkest at center
            float grooveCurve = distCenter / 0.21f;
            steel *= (0.30f + 0.28f * grooveCurve);
            // Engraved ancient runes inside the blood-groove
            if (isBladeRune(u, v)) {
                steel = Math.max(12.0f, steel * 0.45f);
            }
        } else if (onFullerRim) {
            // Sharp machined edge highlight framing the fuller channel
            steel += 34.0f;
        }

        // Battle-worn cutting-edge nicks & chips
        if (distCenter > 0.82f) {
            float nick = fbm3(v * 34.0f + 1.4f, u * 6.0f, 191);
            if (nick > 0.75f && distCenter > 0.88f) {
                steel *= 0.26f; // dark chipped notch
            } else if (nick > 0.70f && distCenter <= 0.88f) {
                steel += 22.0f; // stressed bright edge burr beside chip
            }
        }

        // Subtle heat-blued temper and furnace soot near the crossguard (v -> 0)
        float guardSoot = smoothstep(0.28f, 0.0f, v);
        steel *= (1.0f - guardSoot * 0.30f);

        float r = steel * 0.96f;
        float g = steel * 1.00f;
        float b = steel * 1.12f + guardSoot * 14.0f;
        return packArgb(255, clampByte(r), clampByte(g), clampByte(b));
    }

    private static int sampleSwordBladeEmissive(float u, float v) {
        float distCenter = Math.abs(u - 0.5f) * 2.0f;

        // Incandescent molten fuller channel from hilt (v=0) to near tip (v=0.91)
        float fuller = 0.0f;
        if (v < 0.93f) {
            float tipFade = smoothstep(0.93f, 0.84f, v);
            float channel = Math.max(0.0f, 1.0f - distCenter / 0.22f);
            fuller = (float) Math.pow(channel, 1.25) * 0.92f * tipFade;
        }

        // Blazing white-hot ancient runes etched along the fuller
        float runeBoost = (v < 0.88f && distCenter < 0.19f && isBladeRune(u, v)) ? 1.0f : 0.0f;

        // Heat-fracture molten veins branching from the fuller across the Damascus flats
        float warp = (fbm3(u * 10.0f, v * 12.0f, 211) - 0.5f) * 0.45f;
        float veinEdge = voronoiEdge(u * 7.5f + warp, v * 14.0f - warp, 227);
        float branchFade = smoothstep(0.66f, 0.14f, distCenter) * smoothstep(0.95f, 0.05f, v);
        float veinThreshold = 0.105f * branchFade;
        float branch = 0.0f;
        if (veinThreshold > 0.01f && veinEdge < veinThreshold) {
            branch = (float) Math.pow(1.0f - veinEdge / veinThreshold, 1.3) * 0.88f * branchFade;
        }

        float glow = Math.min(1.0f, Math.max(Math.max(fuller, runeBoost), branch));
        if (glow <= 0.02f) {
            return 0xFF000000;
        }
        return moltenGradient(glow);
    }

    private static boolean isBladeRune(float u, float v) {
        if (v < 0.06f || v > 0.86f) {
            return false;
        }
        float localU = (u - 0.5f) / 0.085f; // -1..1 across central rune band
        if (Math.abs(localU) > 1.0f) {
            return false;
        }
        float cellV = v * 14.0f;
        int glyphIndex = (int) Math.floor(cellV);
        float ly = cellV - glyphIndex; // 0..1 within glyph cell
        if (ly < 0.14f || ly > 0.86f) {
            return false;
        }
        float gy = (ly - 0.14f) / 0.72f; // 0..1
        float absX = Math.abs(localU);
        int variant = Math.floorMod(glyphIndex * 7 + 3, 4);

        // Central spine stroke common to runic scripts
        boolean spine = absX < 0.13f;
        return switch (variant) {
            case 0 -> spine || Math.abs(absX - (1.0f - gy) * 0.78f) < 0.14f; // Ansuz / Algiz fork
            case 1 -> spine || Math.abs(absX + Math.abs(gy - 0.5f) * 1.3f - 0.72f) < 0.14f; // Othala diamond
            case 2 -> spine || Math.abs((localU * 0.65f) - (gy - 0.5f)) < 0.14f
                    || Math.abs(gy - 0.25f) < 0.09f && absX < 0.65f; // Naudiz cross
            default -> Math.abs(absX - 0.45f) < 0.13f && gy > 0.15f && gy < 0.85f
                    || Math.abs(gy - 0.5f) < 0.11f && absX < 0.55f; // Hagalaz bar
        };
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
            // Deep dark gambeson backing visible through ring holes
            int bg = clampByte(10.0f + grime * 8.0f);
            return packArgb(255, bg, bg, clampByte(bg * 1.12f));
        }

        float metal = (28.0f + ring * 68.0f) * (0.76f + 0.24f * grime);
        float spec = (float) Math.pow(Math.max(0.0f, ring - 0.45f) / 0.55f, 2.0) * 44.0f;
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
            return emissive ? 0xFF000000 : 0x00000000;
        }
        float jag = (fbm4(v * 11.0f, 2.3f, 239) - 0.5f) * 0.34f;
        float fineJag = (fbm3(v * 28.0f, u * 10.0f, 241) - 0.5f) * 0.08f;
        float d = Math.abs((u - 0.5f) + jag + fineJag) * 2.0f;

        // Secondary branching micro-fissures off the main chasm
        float branchEdge = voronoiEdge(u * 8.0f, v * 12.0f, 247);
        float maxW = 0.62f * endFade;
        boolean onBranch = d < maxW * 1.15f && branchEdge < 0.075f * endFade;

        if (d > maxW && !onBranch) {
            return emissive ? 0xFF000000 : 0x00000000;
        }
        float core = Math.max(0.0f, 1.0f - d / Math.max(0.04f, maxW * 0.42f));
        float branchGlow = onBranch ? (1.0f - branchEdge / (0.075f * endFade)) * (1.0f - d / (maxW * 1.25f)) * 0.82f : 0.0f;
        float heat = Math.min(1.0f, Math.max(core, branchGlow) * endFade);

        if (emissive) {
            return heat > 0.04f ? moltenGradient(heat) : 0xFF000000;
        }
        if (heat > 0.28f) {
            return moltenGradient(heat);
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
            return glow > 0.03f ? moltenGradient(glow) : 0xFF000000;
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
        // u = 0..1 along trail age (1 = fresh leading edge), v = 0 (blade base) .. 1 (blade tip)
        float edgeProfile = (float) Math.sin(Math.pow(v, 0.72) * Math.PI);
        float ageFade = (float) Math.pow(Math.clamp(u * 1.12f, 0.0f, 1.0f), 1.25);
        // Incandescent flame streaks trailing behind the blade arc
        float streaks = 0.78f + 0.22f * fbm3(u * 6.0f, v * 26.0f, 281);
        // Razor-bright outer blade tip edge
        float outerEdge = smoothstep(0.62f, 0.90f, v) * smoothstep(1.0f, 0.93f, v);
        float intensity = Math.clamp(edgeProfile * ageFade * streaks + outerEdge * ageFade * 0.35f, 0.0f, 1.0f);

        if (emissive) {
            float core = Math.max(0.0f, (intensity - 0.18f) / 0.82f);
            int c = clampByte((float) Math.pow(core, 0.9) * 255.0f);
            return packArgb(255, c, c, c);
        }
        int alpha = clampByte(intensity * 245.0f);
        return packArgb(alpha, 255, 255, 255);
    }

    // -------------------------------------------------------------------------
    // Procedural Noise, Voronoi, Color & Math Utilities (Zero-Allocation)
    // -------------------------------------------------------------------------

    private static int moltenGradient(float t) {
        float c = Math.clamp(t, 0.0f, 1.0f);
        // Deep crimson -> fiery molten orange -> incandescent white-gold core
        int r = clampByte(Math.min(1.0f, c * 1.75f) * 255.0f);
        int g = clampByte((float) (Math.pow(c, 1.48) * 244.0));
        int b = clampByte((float) (Math.pow(c, 2.95) * 218.0));
        return packArgb(255, r, g, b);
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
