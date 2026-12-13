package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.HunterSkills;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Server-side combat VFX signatures (B-171 V3) for bystander readability across all 6 jobs x 8 skills
 * plus 6 evolved ultimates (54 distinct profiles), Hunter long-dodge gale wake, and Hunter 5-shot rapid fire.
 */
public final class CombatSkillVfxEffects {
    public record SkillVfxProfile(
            String skillId,
            String archetype,
            int primaryRgb,
            int accentRgb,
            String description) {}

    /** Subtle job-specific sound cue played for hit feedback and mode draw transitions. */
    public record JobSoundCue(String soundKey, float volume, float pitch) {}

    /** Layered combo/impact audio cue for Phase C melee cadence and combat triggers. */
    public record ComboAudioLayer(String soundKey, float volume, float pitch) {
        public ComboAudioLayer {
            volume = clampVolume(volume, MAX_COMBO_AUDIO_VOLUME);
            pitch = clampPitch(pitch);
        }
    }

    public static final float MAX_COMBO_AUDIO_VOLUME = 0.70f;

    private static final Map<String, SkillVfxProfile> PROFILES = buildProfiles();

    private CombatSkillVfxEffects() {}

    private static Map<String, SkillVfxProfile> buildProfiles() {
        Map<String, SkillVfxProfile> map = new LinkedHashMap<>();
        // Hunter (8 base + 1 evolved ult)
        put(map, HunterSkills.RAPID, "RAPID_VOLLEY", 0x22D3EE, 0xFDE047, "高速シアン〜黄金の五連射ボルト弾道");
        put(map, HunterSkills.TRAP, "TRAP_GEAR", 0x22C55E, 0xA3E635, "足元の緑歯車ルーン陣");
        put(map, HunterSkills.MARK, "HUNTER_MARK_RETICLE", 0xA855F7, 0xF472B6, "前方・頭上の紫十字レティクル環");
        put(map, HunterSkills.BACKSTEP, "BACKSTEP_JET", 0x38BDF8, 0xE0F2FE, "前方噴射の蒼白風翼ジェット");
        put(map, HunterSkills.RAIN, "ARROW_RAIN", 0x84CC16, 0xFACC15, "上空から斜めに降る緑金矢柱");
        put(map, HunterSkills.NET, "EMERALD_NET", 0x10B981, 0x6EE7B7, "前方3.5Bに広がる4x4エメラルド格子網");
        put(map, HunterSkills.BLAST, "BLAST_SHARDS", 0xEF4444, 0xF59E0B, "前方紅蓮爆縮と金破片リング");
        put(map, HunterSkills.ULT, "BEAST_BARRAGE_RAIN", 0xF59E0B, 0x10B981, "百獣斉射の広角金緑矢柱バラージ");
        put(map, HunterSkills.ULT + "_evolved", "SOVEREIGN_BARRAGE_RAIN", 0xFDE047, 0x22D3EE, "百獣の王・雷光黄金の覇王斉射");

        // Warrior (8 base + 1 evolved ult)
        put(map, CombatSkills.WARRIOR_CLEAVE, "CLEAVE_FLAME_ARC", 0xF97316, 0xFDE047, "前方180度の紅蓮炎大薙ぎ弧");
        put(map, CombatSkills.WARRIOR_CHARGE, "CHARGE_CONE", 0x38BDF8, 0xFDE047, "雷光を纏う前方突撃衝撃円錐");
        put(map, CombatSkills.WARRIOR_GUARD, "GOLDEN_DOME", 0xFACC15, 0xFEF08A, "鉄壁の黄金立体ドーム結界");
        put(map, CombatSkills.WARRIOR_SLAM, "EARTH_FISSURE", 0xB45309, 0xEF4444, "放射状に裂ける大地亀裂と溶岩噴出");
        put(map, CombatSkills.WARRIOR_WHIRLWIND, "DOUBLE_HELIX", 0x60A5FA, 0xE0F2FE, "蒼雷が巻き上がる旋風二重螺旋柱");
        put(map, CombatSkills.WARRIOR_WARCRY, "WARCRY_HELIX", 0xF59E0B, 0xFFFBEB, "覇者の黄金咆哮螺旋と衝撃波環");
        put(map, CombatSkills.WARRIOR_COUNTER, "COUNTER_CROSS", 0xDC2626, 0xFBBF24, "真紅と黄金の交差十字カウンター");
        put(map, CombatSkills.WARRIOR_ULT, "HEAVEN_CLEAVE", 0xEA580C, 0xFEF08A, "天を裂く朱金の縦断大斬撃");
        put(map, CombatSkills.WARRIOR_ULT + "_evolved", "SOVEREIGN_HEAVEN_CLEAVE", 0xFF3B30, 0xFDE047, "覇王覚醒・深紅黄金の天裂断");

        // Mage (8 base + 1 evolved ult)
        put(map, CombatSkills.MAGE_FIREBALL, "FIREBALL_COMET", 0xF97316, 0xFDE047, "紅蓮の彗星弾道と爆炎輪");
        put(map, CombatSkills.MAGE_FROST_NOVA, "ICE_SHARD_FLOWER", 0x38BDF8, 0xE0F2FE, "足元から放射展開する氷晶花と雪片");
        put(map, CombatSkills.MAGE_SANCTUARY, "SANCTUARY_DOME", 0x34D399, 0xFEF08A, "翠光を宿す聖域の立体ドーム");
        put(map, CombatSkills.MAGE_CHAIN_LIGHTNING, "ZIGZAG_LIGHTNING", 0xFACC15, 0x60A5FA, "前方を貫くジグザグ連鎖稲妻折れ線");
        put(map, CombatSkills.MAGE_BLINK, "BLINK_RUNE", 0xA855F7, 0xC084FC, "足元に刻まれる紫の空間転移魔法陣");
        put(map, CombatSkills.MAGE_ARCANE_ORB, "DOUBLE_HELIX", 0x818CF8, 0xFDE68A, "前方へ推進する星辰魔力の二重螺旋");
        put(map, CombatSkills.MAGE_GRAVITY, "GRAVITY_WELL", 0x581C87, 0x1E1B4B, "内向きに収束吸引する黒紫の重力井戸");
        put(map, CombatSkills.MAGE_ULT, "METEOR_SHOWER", 0xEF4444, 0x60A5FA, "上空から斜め落下する炎と星辰の流星群");
        put(map, CombatSkills.MAGE_ULT + "_evolved", "CATACLYSM_METEOR_SHOWER", 0xFF4500, 0x38BDF8, "星墜覚醒・三属性大災厄メテオ");

        // Assassin (8 base + 1 evolved ult)
        put(map, CombatSkills.ASSASSIN_SHADOW_STEP, "SHADOW_CROSS", 0x7E22CE, 0xC084FC, "背後へ抜ける紫煙と交差影刃");
        put(map, CombatSkills.ASSASSIN_VENOM, "DOUBLE_HELIX", 0x22C55E, 0xA3E635, "猛毒の翠緑が絡みつく二重螺旋");
        put(map, CombatSkills.ASSASSIN_FLURRY, "FLURRY_X", 0x38BDF8, 0xF8FAFC, "雷速で刻まれる多角X字連閃光");
        put(map, CombatSkills.ASSASSIN_SMOKE, "SMOKE_DOME", 0x475569, 0x94A3B8, "周囲を覆い隠す灰闇の立体煙幕ドーム");
        put(map, CombatSkills.ASSASSIN_SHURIKEN, "SHURIKEN_FAN", 0x6366F1, 0xE2E8F0, "3方向へ広がる藍銀の影手裏剣扇");
        put(map, CombatSkills.ASSASSIN_DETONATE, "VENOM_DETONATE", 0x84CC16, 0xF97316, "毒霧を起爆する黄緑と橙の爆散リング");
        put(map, CombatSkills.ASSASSIN_CULL, "GUILLOTINE_DROP", 0xB91C1C, 0xFCA5A5, "頭上から深紅に振り下ろす縦断ギロチン");
        put(map, CombatSkills.ASSASSIN_ULT, "PHANTOM_BLOSSOM", 0xEC4899, 0x9333EA, "百花繚乱の桜紫花弁と幻影交差斬");
        put(map, CombatSkills.ASSASSIN_ULT + "_evolved", "ECLIPSE_PHANTOM_BLOSSOM", 0xF43F5E, 0xC084FC, "無影覚醒・紅月百花の幻影乱斬");

        // Priest (8 base + 1 evolved ult)
        put(map, CombatSkills.PRIEST_HEAL, "HEAL_PETALS", 0x4ADE80, 0xFDE68A, "ふんわり舞い上がる癒やしの翠金花弁");
        put(map, CombatSkills.PRIEST_SMITE, "SMITE_PILLAR", 0xFACC15, 0xFFFFFF, "天空から降り注ぐ天罰の黄金光柱");
        put(map, CombatSkills.PRIEST_AEGIS, "AEGIS_DOME", 0x38BDF8, 0xFDE047, "蒼白と黄金に輝く聖盾イージスドーム");
        put(map, CombatSkills.PRIEST_BLOOM, "BLOOM_FOUNTAIN", 0x10B981, 0xF9A8D4, "生命が湧き上がる翠桃の祝福噴水");
        put(map, CombatSkills.PRIEST_PURIFY, "PURIFY_WAVE", 0xF8FAFC, 0xBAE6FD, "純白に広がる二重の浄化波動環");
        put(map, CombatSkills.PRIEST_BLESSING, "DOUBLE_HELIX", 0xF59E0B, 0xFEF3C7, "戦女神の琥珀光が昇る祝福二重螺旋");
        put(map, CombatSkills.PRIEST_LANCE, "JUDGMENT_LANCE", 0xE2E8F0, 0xFDE047, "前方を貫く白金と黄金の審判光槍");
        put(map, CombatSkills.PRIEST_ULT, "SERAPHIM_WINGS", 0xFEF08A, 0xFFFFFF, "背後に展開する熾天使の6枚光翼と光輪");
        put(map, CombatSkills.PRIEST_ULT + "_evolved", "ARCHANGEL_SERAPHIM_WINGS", 0xFDE047, 0x38BDF8, "天光覚醒・蒼穹黄金の大天使6枚光翼");

        // Necromancer (8 base + 1 evolved ult)
        put(map, CombatSkills.NECROMANCER_SUMMON, "SOUL_SKULLS", 0x2DD4BF, 0xA855F7, "緑紫陣から漂い上がる青緑の霊魂群");
        put(map, CombatSkills.NECROMANCER_CURSE, "CURSE_SIGIL", 0x9333EA, 0x1E1B4B, "紫黒の呪印が回転する五芒星シジル");
        put(map, CombatSkills.NECROMANCER_DRAIN, "DOUBLE_HELIX", 0x14B8A6, 0xC084FC, "魂魄を引き寄せる青緑紫の吸引二重螺旋");
        put(map, CombatSkills.NECROMANCER_FROST_SCYTHE, "ICE_SHARD_FLOWER", 0x38BDF8, 0xA5F3FC, "氷獄大鎌の凍裂弧と放射氷晶");
        put(map, CombatSkills.NECROMANCER_BONE_PRISON, "BONE_CAGE", 0xE7E5E4, 0x67E8F9, "前方標的を囲う白骨6本柱と氷結横環");
        put(map, CombatSkills.NECROMANCER_CORPSE_BURST, "CORPSE_ERUPTION", 0x84CC16, 0x7E22CE, "疫緑と暗紫が噴き上がる死霊爆裂");
        put(map, CombatSkills.NECROMANCER_WRAITH_ARMOR, "WRAITH_DOME", 0x0F766E, 0x6366F1, "冥府の深青霊衣が包む立体ドーム");
        put(map, CombatSkills.NECROMANCER_ULT, "LICH_KING_ASCENT", 0x6D28D9, 0x2DD4BF, "冥界召喚陣と死霊王の昇天霊魂柱");
        put(map, CombatSkills.NECROMANCER_ULT + "_evolved", "ABYSS_LICH_KING_ASCENT", 0x4C1D95, 0x38BDF8, "冥王覚醒・深淵凍魂の四柱大召喚陣");

        return Map.copyOf(map);
    }

    private static void put(
            Map<String, SkillVfxProfile> map,
            String skillId,
            String archetype,
            int primaryRgb,
            int accentRgb,
            String description) {
        map.put(skillId, new SkillVfxProfile(skillId, archetype, primaryRgb, accentRgb, description));
    }

    /** Resolves the VFX profile for any of the 48 skills (or 6 evolved ultimates). */
    public static SkillVfxProfile profileFor(String skillId, boolean evolved) {
        if (skillId == null || skillId.isBlank()) {
            return null;
        }
        if (evolved) {
            SkillVfxProfile evolvedProfile = PROFILES.get(skillId + "_evolved");
            if (evolvedProfile != null) {
                return evolvedProfile;
            }
        }
        return PROFILES.get(skillId);
    }

    /** Returns an immutable map of all 54 registered VFX profiles (48 base + 6 evolved ultimates). */
    public static Map<String, SkillVfxProfile> allProfiles() {
        return PROFILES;
    }

    /**
     * Computes the monotonically rising crossbow pitch for Hunter rapid fire.
     * Shots 1-4 climb smoothly (1.05 -> 1.16 -> 1.27 -> 1.38) and the 5th evolved finisher hits 1.55.
     */
    public static float rapidShotPitch(int index, int shots) {
        int safeShots = Math.max(1, shots);
        int clamped = Math.max(0, Math.min(index, safeShots - 1));
        if (safeShots >= 5 && clamped == safeShots - 1) {
            return Math.min(2.0f, Math.max(1.55f, 1.05f + clamped * 0.11f + 0.06f));
        }
        return Math.min(2.0f, 1.05f + clamped * 0.11f);
    }

    /**
     * Plays a single Hunter rapid-fire tracer, muzzle flash, and pitch-escalating shot audio.
     * Fires forward even when {@code target} is null or already dead so dry-fires show all 3/5 shots.
     */
    public static void playRapidShot(
            Player player, LivingEntity target, int index, int shots, boolean evolved) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return;
        }
        try {
            Location eye = player.getEyeLocation();
            if (eye == null || eye.getWorld() == null) {
                return;
            }
            World world = eye.getWorld();
            int safeShots = Math.max(1, shots);
            int safeIndex = Math.max(0, Math.min(index, safeShots - 1));
            boolean finisher = evolved && safeIndex == safeShots - 1;

            Vector forward = safeNormalized(eye.getDirection(), new Vector(0, 0, 1));
            Vector right = horizontalRight(forward);
            double lateral = 0.0;
            if (!finisher) {
                double magnitude = safeIndex < 2 ? 0.22 : 0.14;
                lateral = (safeIndex % 2 == 0 ? -1.0 : 1.0) * magnitude;
            }
            Location muzzle =
                    eye.clone()
                            .add(forward.clone().multiply(0.55))
                            .add(right.clone().multiply(lateral))
                            .add(0.0, -0.12, 0.0);

            Location end;
            if (target != null
                    && target.isValid()
                    && !target.isDead()
                    && target.getLocation() != null
                    && world.equals(target.getWorld())) {
                Location aim =
                        target.getLocation()
                                .clone()
                                .add(0.0, Math.max(0.8, target.getHeight() * 0.55), 0.0);
                Vector toAim = aim.toVector().subtract(muzzle.toVector());
                double dist = Math.max(1.2, Math.min(28.0, toAim.length()));
                Vector shotDir = safeNormalized(toAim, forward);
                end = muzzle.clone().add(shotDir.multiply(dist));
            } else {
                double fallbackDist = finisher ? 16.0 : 13.5;
                end = muzzle.clone().add(forward.clone().multiply(fallbackDist));
            }

            int points = 14;
            float pitch = rapidShotPitch(safeIndex, safeShots);
            if (!finisher) {
                int[] shotColors = {0x22D3EE, 0x38BDF8, 0x67E8F9, 0xA5F3FC};
                int rgb = shotColors[Math.min(safeIndex, shotColors.length - 1)];
                Particle.DustOptions dust = dustOf(rgb, 1.15f + safeIndex * 0.05f);
                spawn(world, Particle.ELECTRIC_SPARK, muzzle, 4, 0.08, 0.08, 0.08, 0.05, null);
                for (int p = 1; p <= points; p++) {
                    Location pt = lerp(muzzle, end, p / (double) points);
                    spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, dust);
                    if (p % 2 == 0) {
                        spawn(world, Particle.CRIT, pt, 1, 0.03, 0.03, 0.03, 0.01, null);
                    }
                }
                spawn(world, Particle.CRIT, end, 4, 0.16, 0.16, 0.16, 0.06, null);
                world.playSound(muzzle, Sound.ITEM_CROSSBOW_SHOOT, 0.95f, pitch);
            } else {
                Particle.DustOptions goldDust = dustOf(0xFDE047, 1.6f);
                Particle.DustOptions whiteDust = dustOf(0xFFFFFF, 1.35f);
                spawn(world, Particle.ELECTRIC_SPARK, muzzle, 6, 0.14, 0.14, 0.14, 0.08, null);
                spawn(world, Particle.FLAME, muzzle, 4, 0.10, 0.10, 0.10, 0.04, null);
                for (int p = 1; p <= points; p++) {
                    Location pt = lerp(muzzle, end, p / (double) points);
                    spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, goldDust);
                    if (p % 2 == 0) {
                        spawn(world, Particle.END_ROD, pt, 1, 0.02, 0.02, 0.02, 0.01, null);
                    }
                    if (p % 3 == 0) {
                        spawn(world, Particle.ELECTRIC_SPARK, pt, 1, 0.04, 0.04, 0.04, 0.02, null);
                    }
                }
                spawn(world, Particle.END_ROD, end, 8, 0.28, 0.28, 0.28, 0.12, null);
                spawn(world, Particle.ELECTRIC_SPARK, end, 10, 0.35, 0.35, 0.35, 0.14, null);
                spawn(world, Particle.FLAME, end, 6, 0.22, 0.22, 0.22, 0.08, null);
                spawn(world, Particle.DUST, end, 4, 0.25, 0.25, 0.25, 0.0, whiteDust);
                world.playSound(muzzle, Sound.ITEM_CROSSBOW_SHOOT, 1.0f, pitch);
                world.playSound(muzzle, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 0.65f, 1.45f);
                if (muzzle.distanceSquared(end) > 36.0) {
                    world.playSound(end, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 0.5f, 1.45f);
                }
            }
        } catch (RuntimeException ignored) {
            // Never disrupt skill execution with VFX failures.
        }
    }

    /**
     * Plays a high-visibility gale-wake particle trail for Hunter's extended +3B dodge.
     */
    public static void playHunterDodgeWake(JavaPlugin plugin, Player player, Vector moveDirection) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return;
        }
        try {
            Location start = player.getLocation();
            if (start == null || start.getWorld() == null) {
                return;
            }
            World world = start.getWorld();
            Vector dir = horizontalDir(moveDirection != null ? moveDirection : start.getDirection());
            Vector right = horizontalRight(dir);
            Particle.DustOptions gale = dustOf(0x34D399, 1.25f);
            Particle.DustOptions wind = dustOf(0x67E8F9, 1.15f);

            for (int i = 0; i < 6; i++) {
                double dist = i * 0.45;
                double side = (i % 2 == 0 ? 0.35 : -0.35);
                Location pt = start.clone().add(dir.clone().multiply(dist)).add(right.clone().multiply(side)).add(0.0, 0.45 + i * 0.06, 0.0);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, i % 2 == 0 ? gale : wind);
                if (i % 2 == 0) {
                    spawn(world, Particle.END_ROD, pt, 1, 0.04, 0.04, 0.04, 0.02, null);
                }
            }
            spawn(world, Particle.CLOUD, start.clone().add(0.0, 0.35, 0.0), 6, 0.35, 0.15, 0.35, 0.05, null);

            if (plugin != null && plugin.isEnabled() && plugin.getServer() != null) {
                long[] delays = {2L, 4L, 6L};
                for (int idx = 0; idx < delays.length; idx++) {
                    int step = idx;
                    plugin.getServer()
                            .getScheduler()
                            .runTaskLater(
                                    plugin,
                                    () -> {
                                        if (!player.isOnline() || player.isDead()) {
                                            return;
                                        }
                                        try {
                                            Location cur = player.getLocation();
                                            if (cur == null || !world.equals(cur.getWorld())) {
                                                return;
                                            }
                                            Location behind = cur.clone().add(dir.clone().multiply(-0.35)).add(0.0, 0.65, 0.0);
                                            spawn(world, Particle.END_ROD, behind, 2, 0.18, 0.14, 0.18, 0.02, null);
                                            spawn(world, Particle.CLOUD, behind, 2, 0.22, 0.10, 0.22, 0.02, null);
                                            double spread = 0.42 - step * 0.08;
                                            spawn(world, Particle.DUST, behind.clone().add(right.clone().multiply(spread)), 1, 0.0, 0.0, 0.0, 0.0, gale);
                                            spawn(world, Particle.DUST, behind.clone().add(right.clone().multiply(-spread)), 1, 0.0, 0.0, 0.0, 0.0, wind);
                                        } catch (RuntimeException ignoredInner) {
                                            // Never disrupt gameplay.
                                        }
                                    },
                                    delays[idx]);
                }
            }
        } catch (RuntimeException ignored) {
            // Never disrupt dodge execution.
        }
    }

    /**
     * Renders the bystander-distinguishable geometric particle signature for the given skill.
     */
    public static void playSkillSignature(
            JavaPlugin plugin, Player player, String skillId, boolean evolved) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return;
        }
        SkillVfxProfile profile = profileFor(skillId, evolved);
        if (profile == null) {
            return;
        }
        try {
            Location base = player.getLocation();
            if (base == null || base.getWorld() == null) {
                return;
            }
            World world = base.getWorld();
            Location origin = base.clone();
            Vector forward = horizontalDir(origin.getDirection());
            Vector right = horizontalRight(forward);
            Particle.DustOptions primary = dustOf(profile.primaryRgb(), evolved ? 1.45f : 1.3f);
            Particle.DustOptions accent = dustOf(profile.accentRgb(), evolved ? 1.3f : 1.15f);

            renderArchetype(world, origin, forward, right, profile, primary, accent);

            if (profile.skillId().endsWith("_evolved")
                    && plugin != null
                    && plugin.isEnabled()
                    && plugin.getServer() != null) {
                plugin.getServer()
                        .getScheduler()
                        .runTaskLater(
                                plugin,
                                () -> {
                                    if (!player.isOnline() || player.isDead()) {
                                        return;
                                    }
                                    try {
                                        Location cur = player.getLocation();
                                        if (cur == null || !world.equals(cur.getWorld())) {
                                            return;
                                        }
                                        drawHorizontalRing(world, cur.clone().add(0.0, 0.25, 0.0), 2.8, 12, accent);
                                        spawn(world, Particle.END_ROD, cur.clone().add(0.0, 1.5, 0.0), 6, 0.8, 0.6, 0.8, 0.06, null);
                                    } catch (RuntimeException ignoredInner) {
                                        // Ignore VFX errors.
                                    }
                                },
                                4L);
            }
        } catch (RuntimeException ignored) {
            // Never disrupt skill execution.
        }
    }

    private static void renderArchetype(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            SkillVfxProfile profile,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        switch (profile.archetype()) {
            case "RAPID_VOLLEY" -> drawRapidVolley(world, origin, forward, right, primary, accent);
            case "ARROW_RAIN" -> drawArrowRain(world, origin, forward, right, primary, accent, 5, 3.0);
            case "BEAST_BARRAGE_RAIN", "SOVEREIGN_BARRAGE_RAIN" ->
                    drawArrowRain(world, origin, forward, right, primary, accent, 7, 4.5);
            case "EMERALD_NET" -> drawEmeraldNet(world, origin, forward, right, primary, accent);
            case "TRAP_GEAR" -> drawTrapGear(world, origin, primary, accent);
            case "HUNTER_MARK_RETICLE" -> drawMarkReticle(world, origin, forward, right, primary, accent);
            case "BACKSTEP_JET" -> drawBackstepJet(world, origin, forward, right, primary, accent);
            case "BLAST_SHARDS" -> drawBlastShards(world, origin, forward, right, primary, accent, Particle.FLAME);
            case "VENOM_DETONATE" -> drawBlastShards(world, origin, forward, right, primary, accent, Particle.WITCH);
            case "GOLDEN_DOME" -> drawDome(world, origin, 2.2, primary, accent, Particle.TOTEM_OF_UNDYING);
            case "AEGIS_DOME" -> drawDome(world, origin, 2.4, primary, accent, Particle.END_ROD);
            case "SANCTUARY_DOME" -> drawDome(world, origin, 2.8, primary, accent, Particle.HAPPY_VILLAGER);
            case "SMOKE_DOME" -> drawDome(world, origin, 2.5, primary, accent, Particle.LARGE_SMOKE);
            case "WRAITH_DOME" -> drawDome(world, origin, 2.1, primary, accent, Particle.SOUL_FIRE_FLAME);
            case "DOUBLE_HELIX" -> {
                boolean horizontal =
                        CombatSkills.MAGE_ARCANE_ORB.equals(profile.skillId())
                                || CombatSkills.NECROMANCER_DRAIN.equals(profile.skillId());
                if (horizontal) {
                    drawForwardHelix(world, origin, forward, right, primary, accent);
                } else {
                    drawVerticalHelix(world, origin, primary, accent, false);
                }
            }
            case "WARCRY_HELIX" -> drawVerticalHelix(world, origin, primary, accent, true);
            case "ZIGZAG_LIGHTNING" -> drawZigzagLightning(world, origin, forward, right, primary, accent);
            case "ICE_SHARD_FLOWER" ->
                    drawIceShardFlower(
                            world,
                            origin,
                            forward,
                            right,
                            primary,
                            accent,
                            CombatSkills.NECROMANCER_FROST_SCYTHE.equals(profile.skillId()));
            case "FIREBALL_COMET" -> drawFireballComet(world, origin, forward, right, primary, accent);
            case "METEOR_SHOWER", "CATACLYSM_METEOR_SHOWER" ->
                    drawMeteorShower(
                            world,
                            origin,
                            forward,
                            right,
                            primary,
                            accent,
                            "CATACLYSM_METEOR_SHOWER".equals(profile.archetype()));
            case "GRAVITY_WELL" -> drawGravityWell(world, origin, forward, primary, accent);
            case "BLINK_RUNE" -> drawBlinkRune(world, origin, primary, accent);
            case "BONE_CAGE" -> drawBoneCage(world, origin, forward, primary, accent);
            case "SOUL_SKULLS" -> drawSoulSkulls(world, origin, primary, accent, false);
            case "CORPSE_ERUPTION" -> drawSoulSkulls(world, origin, primary, accent, true);
            case "LICH_KING_ASCENT", "ABYSS_LICH_KING_ASCENT" ->
                    drawLichAscent(world, origin, primary, accent);
            case "CURSE_SIGIL" -> drawCurseSigil(world, origin, forward, primary, accent);
            case "HEAL_PETALS" -> drawHealPetals(world, origin, primary, accent);
            case "BLOOM_FOUNTAIN" -> drawBloomFountain(world, origin, primary, accent);
            case "PURIFY_WAVE" -> drawPurifyWave(world, origin, primary, accent);
            case "SMITE_PILLAR" -> drawSmitePillar(world, origin, forward, primary, accent);
            case "JUDGMENT_LANCE" -> drawJudgmentLance(world, origin, forward, right, primary, accent);
            case "SERAPHIM_WINGS", "ARCHANGEL_SERAPHIM_WINGS" ->
                    drawSeraphimWings(world, origin, forward, right, primary, accent);
            case "SHADOW_CROSS" -> drawShadowCross(world, origin, forward, right, primary, accent);
            case "SHURIKEN_FAN" -> drawShurikenFan(world, origin, forward, right, primary, accent);
            case "FLURRY_X" -> drawFlurryX(world, origin, forward, right, primary, accent);
            case "GUILLOTINE_DROP" -> drawGuillotineDrop(world, origin, forward, primary, accent);
            case "PHANTOM_BLOSSOM", "ECLIPSE_PHANTOM_BLOSSOM" ->
                    drawPhantomBlossom(world, origin, forward, right, primary, accent);
            case "CHARGE_CONE" -> drawChargeCone(world, origin, forward, right, primary, accent);
            case "CLEAVE_FLAME_ARC" -> drawCleaveFlameArc(world, origin, forward, right, primary, accent);
            case "COUNTER_CROSS" -> drawCounterCross(world, origin, forward, right, primary, accent);
            case "EARTH_FISSURE" -> drawEarthFissure(world, origin, forward, right, primary, accent);
            case "HEAVEN_CLEAVE", "SOVEREIGN_HEAVEN_CLEAVE" ->
                    drawHeavenCleave(world, origin, forward, primary, accent);
            default -> drawHorizontalRing(world, origin.clone().add(0.0, 1.0, 0.0), 2.0, 16, primary);
        }
    }

    private static void drawRapidVolley(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location muzzle = origin.clone().add(0.0, 1.35, 0.0).add(forward.clone().multiply(0.6));
        for (int p = 1; p <= 14; p++) {
            double t = p / 14.0;
            double offset = (p % 2 == 0 ? 0.14 : -0.14) * (1.0 - t);
            Location pt = muzzle.clone().add(forward.clone().multiply(t * 10.0)).add(right.clone().multiply(offset));
            spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, p >= 12 ? accent : primary);
            if (p % 2 == 0) {
                spawn(world, Particle.CRIT, pt, 1, 0.02, 0.02, 0.02, 0.01, null);
            }
        }
        spawn(world, Particle.ELECTRIC_SPARK, muzzle, 5, 0.12, 0.12, 0.12, 0.05, null);
    }

    private static void drawArrowRain(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent,
            int columns,
            double spread) {
        Location center = origin.clone().add(forward.clone().multiply(4.0));
        for (int c = 0; c < columns; c++) {
            double frac = columns <= 1 ? 0.0 : (c / (double) (columns - 1) - 0.5) * 2.0;
            double depthOffset = (c % 2 == 0 ? 0.7 : -0.7);
            Location land =
                    center.clone()
                            .add(right.clone().multiply(frac * spread * 0.55))
                            .add(forward.clone().multiply(depthOffset));
            Location sky = land.clone().add(forward.clone().multiply(-1.2)).add(0.0, 5.2, 0.0);
            for (int s = 0; s < 5; s++) {
                Location pt = lerp(sky, land, s / 4.0);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, s == 4 ? accent : primary);
            }
            spawn(world, Particle.END_ROD, land.clone().add(0.0, 0.3, 0.0), 1, 0.08, 0.08, 0.08, 0.02, null);
        }
    }

    private static void drawEmeraldNet(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location center = origin.clone().add(forward.clone().multiply(3.5)).add(0.0, 0.35, 0.0);
        for (int gx = 0; gx < 4; gx++) {
            for (int gz = 0; gz < 4; gz++) {
                double u = (gx - 1.5) * 0.95;
                double v = (gz - 1.5) * 0.95;
                double arch = 0.45 - 0.08 * (u * u + v * v);
                Location pt =
                        center.clone()
                                .add(right.clone().multiply(u))
                                .add(forward.clone().multiply(v))
                                .add(0.0, Math.max(0.05, arch), 0.0);
                boolean border = gx == 0 || gx == 3 || gz == 0 || gz == 3;
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, border ? primary : accent);
            }
        }
        for (int i = 0; i < 4; i++) {
            double sx = (i % 2 == 0 ? -1.4 : 1.4);
            double sz = (i < 2 ? -1.4 : 1.4);
            Location corner = center.clone().add(right.clone().multiply(sx)).add(forward.clone().multiply(sz));
            spawn(world, Particle.HAPPY_VILLAGER, corner, 2, 0.15, 0.15, 0.15, 0.02, null);
        }
    }

    private static void drawTrapGear(
            World world, Location origin, Particle.DustOptions primary, Particle.DustOptions accent) {
        Location ground = origin.clone().add(0.0, 0.18, 0.0);
        drawHorizontalRing(world, ground, 1.5, 16, primary);
        for (int i = 0; i < 8; i++) {
            double a = i * (Math.PI / 4.0);
            Location tooth = ground.clone().add(Math.cos(a) * 2.05, 0.05, Math.sin(a) * 2.05);
            spawn(world, Particle.DUST, tooth, 1, 0.0, 0.0, 0.0, 0.0, accent);
        }
        spawn(world, Particle.HAPPY_VILLAGER, ground, 5, 0.45, 0.08, 0.45, 0.02, null);
    }

    private static void drawMarkReticle(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location center = origin.clone().add(forward.clone().multiply(4.2)).add(0.0, 1.7, 0.0);
        for (int i = 0; i < 14; i++) {
            double a = i * (Math.PI * 2.0 / 14.0);
            Location pt =
                    center.clone()
                            .add(right.clone().multiply(Math.cos(a) * 1.15))
                            .add(0.0, Math.sin(a) * 1.15, 0.0);
            spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, primary);
        }
        for (int k = -2; k <= 2; k++) {
            if (k == 0) {
                continue;
            }
            double step = k * 0.45;
            spawn(world, Particle.DUST, center.clone().add(right.clone().multiply(step)), 1, 0.0, 0.0, 0.0, 0.0, accent);
            spawn(world, Particle.DUST, center.clone().add(0.0, step, 0.0), 1, 0.0, 0.0, 0.0, 0.0, accent);
        }
        spawn(world, Particle.WITCH, center, 5, 0.25, 0.25, 0.25, 0.02, null);
    }

    private static void drawBackstepJet(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location waist = origin.clone().add(0.0, 0.9, 0.0);
        for (int side : new int[] {-1, 1}) {
            for (int i = 1; i <= 10; i++) {
                double t = i / 10.0;
                Location pt =
                        waist.clone()
                                .add(forward.clone().multiply(0.3 + t * 2.6))
                                .add(right.clone().multiply(side * (0.25 + t * 1.35)))
                                .add(0.0, Math.sin(t * Math.PI) * 0.45, 0.0);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, i % 3 == 0 ? accent : primary);
            }
        }
        spawn(world, Particle.CLOUD, waist.clone().add(forward.clone().multiply(1.0)), 6, 0.4, 0.2, 0.4, 0.04, null);
        spawn(world, Particle.END_ROD, waist.clone().add(forward.clone().multiply(1.4)), 4, 0.3, 0.2, 0.3, 0.03, null);
    }

    private static void drawBlastShards(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent,
            Particle accentParticle) {
        Location center = origin.clone().add(forward.clone().multiply(3.8)).add(0.0, 1.0, 0.0);
        drawHorizontalRing(world, center, 1.65, 12, primary);
        for (int i = 0; i < 8; i++) {
            double a = i * (Math.PI / 4.0);
            Vector ray =
                    right.clone()
                            .multiply(Math.cos(a))
                            .add(forward.clone().multiply(Math.sin(a) * 0.85))
                            .add(new Vector(0.0, (i % 2 == 0 ? 0.35 : -0.2), 0.0));
            spawn(world, Particle.DUST, center.clone().add(ray.clone().multiply(1.1)), 1, 0.0, 0.0, 0.0, 0.0, primary);
            spawn(world, Particle.DUST, center.clone().add(ray.clone().multiply(2.0)), 1, 0.0, 0.0, 0.0, 0.0, accent);
        }
        spawn(world, accentParticle, center, 6, 0.45, 0.4, 0.45, 0.06, null);
    }

    private static void drawDome(
            World world,
            Location origin,
            double radius,
            Particle.DustOptions primary,
            Particle.DustOptions accent,
            Particle accentParticle) {
        drawHorizontalRing(world, origin.clone().add(0.0, 0.2, 0.0), radius, 12, primary);
        drawHorizontalRing(world, origin.clone().add(0.0, radius * 0.55, 0.0), radius * 0.78, 10, accent);
        drawHorizontalRing(world, origin.clone().add(0.0, radius * 0.92, 0.0), radius * 0.42, 6, primary);
        spawn(world, Particle.DUST, origin.clone().add(0.0, radius * 1.05, 0.0), 1, 0.0, 0.0, 0.0, 0.0, accent);
        spawn(world, accentParticle, origin.clone().add(0.0, 1.1, 0.0), 6, radius * 0.45, 0.45, radius * 0.45, 0.03, null);
    }

    private static void drawVerticalHelix(
            World world,
            Location origin,
            Particle.DustOptions primary,
            Particle.DustOptions accent,
            boolean withShockRing) {
        int steps = withShockRing ? 10 : 14;
        for (int i = 0; i < steps; i++) {
            double t = i / (double) Math.max(1, steps - 1);
            double y = 0.2 + t * 2.8;
            double a = t * Math.PI * 3.0;
            double r = 1.25 + (withShockRing ? t * 0.35 : 0.0);
            Location p1 = origin.clone().add(Math.cos(a) * r, y, Math.sin(a) * r);
            Location p2 = origin.clone().add(Math.cos(a + Math.PI) * r, y, Math.sin(a + Math.PI) * r);
            spawn(world, Particle.DUST, p1, 1, 0.0, 0.0, 0.0, 0.0, primary);
            spawn(world, Particle.DUST, p2, 1, 0.0, 0.0, 0.0, 0.0, accent);
        }
        if (withShockRing) {
            drawHorizontalRing(world, origin.clone().add(0.0, 0.9, 0.0), 2.9, 14, primary);
        } else {
            spawn(world, Particle.END_ROD, origin.clone().add(0.0, 1.4, 0.0), 5, 0.65, 0.7, 0.65, 0.03, null);
        }
    }

    private static void drawForwardHelix(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location start = origin.clone().add(0.0, 1.15, 0.0);
        for (int i = 0; i < 14; i++) {
            double t = i / 13.0;
            double dist = 0.8 + t * 5.2;
            double a = t * Math.PI * 3.5;
            double r = 0.55;
            Location axis = start.clone().add(forward.clone().multiply(dist));
            Location p1 = axis.clone().add(right.clone().multiply(Math.cos(a) * r)).add(0.0, Math.sin(a) * r, 0.0);
            Location p2 = axis.clone().add(right.clone().multiply(-Math.cos(a) * r)).add(0.0, -Math.sin(a) * r, 0.0);
            spawn(world, Particle.DUST, p1, 1, 0.0, 0.0, 0.0, 0.0, primary);
            spawn(world, Particle.DUST, p2, 1, 0.0, 0.0, 0.0, 0.0, accent);
        }
        spawn(world, Particle.END_ROD, start.clone().add(forward.clone().multiply(6.0)), 4, 0.25, 0.25, 0.25, 0.03, null);
    }

    private static void drawZigzagLightning(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location[] knots = new Location[5];
        double[] zig = {0.0, 0.75, -0.85, 0.65, 0.0};
        double[] rise = {1.2, 1.55, 1.0, 1.45, 1.1};
        for (int k = 0; k < 5; k++) {
            knots[k] =
                    origin.clone()
                            .add(forward.clone().multiply(0.8 + k * 1.45))
                            .add(right.clone().multiply(zig[k]))
                            .add(0.0, rise[k], 0.0);
        }
        for (int seg = 0; seg < 4; seg++) {
            for (int p = 0; p < 6; p++) {
                Location pt = lerp(knots[seg], knots[seg + 1], p / 6.0);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, p % 2 == 0 ? primary : accent);
            }
            spawn(world, Particle.ELECTRIC_SPARK, knots[seg + 1], 2, 0.12, 0.12, 0.12, 0.04, null);
        }
    }

    private static void drawIceShardFlower(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent,
            boolean forwardScythe) {
        if (forwardScythe) {
            Location center = origin.clone().add(forward.clone().multiply(2.0)).add(0.0, 1.1, 0.0);
            for (int i = 0; i < 14; i++) {
                double a = -Math.PI * 0.45 + (i / 13.0) * (Math.PI * 0.9);
                Location pt =
                        origin.clone()
                                .add(forward.clone().multiply(Math.cos(a) * 2.8))
                                .add(right.clone().multiply(Math.sin(a) * 2.8))
                                .add(0.0, 1.05 + Math.sin(a) * 0.35, 0.0);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, i % 2 == 0 ? primary : accent);
            }
            for (int s = 0; s < 4; s++) {
                double a = (s - 1.5) * 0.55;
                Location tip =
                        center.clone()
                                .add(forward.clone().multiply(Math.cos(a) * 1.8))
                                .add(right.clone().multiply(Math.sin(a) * 1.8));
                spawn(world, Particle.SNOWFLAKE, tip, 3, 0.22, 0.25, 0.22, 0.03, null);
            }
            return;
        }
        Location ground = origin.clone().add(0.0, 0.25, 0.0);
        for (int petal = 0; petal < 6; petal++) {
            double a = petal * (Math.PI / 3.0);
            for (int r = 1; r <= 4; r++) {
                double dist = r * 0.72;
                Location pt = ground.clone().add(Math.cos(a) * dist, (r == 4 ? 0.55 : r * 0.1), Math.sin(a) * dist);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, r == 4 ? accent : primary);
            }
        }
        spawn(world, Particle.SNOWFLAKE, origin.clone().add(0.0, 0.85, 0.0), 10, 1.6, 0.45, 1.6, 0.04, null);
    }

    private static void drawFireballComet(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location start = origin.clone().add(0.0, 1.35, 0.0);
        Location tip = start.clone().add(forward.clone().multiply(5.4));
        for (int i = 1; i <= 12; i++) {
            Location pt = lerp(start, tip, i / 12.0).add(0.0, Math.sin((i / 12.0) * Math.PI) * 0.35, 0.0);
            spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, i % 3 == 0 ? accent : primary);
        }
        for (int i = 0; i < 12; i++) {
            double a = i * (Math.PI * 2.0 / 12.0);
            Location ring = tip.clone().add(right.clone().multiply(Math.cos(a) * 0.95)).add(0.0, Math.sin(a) * 0.95, 0.0);
            spawn(world, Particle.DUST, ring, 1, 0.0, 0.0, 0.0, 0.0, primary);
        }
        spawn(world, Particle.FLAME, tip, 8, 0.35, 0.35, 0.35, 0.06, null);
    }

    private static void drawMeteorShower(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent,
            boolean cataclysm) {
        Location center = origin.clone().add(forward.clone().multiply(4.2));
        int count = cataclysm ? 6 : 5;
        for (int m = 0; m < count; m++) {
            double angle = m * (Math.PI * 2.0 / count);
            double r = 1.6 + (m % 2) * 0.9;
            Location impact = center.clone().add(right.clone().multiply(Math.cos(angle) * r)).add(forward.clone().multiply(Math.sin(angle) * r));
            Location sky = impact.clone().add(forward.clone().multiply(-2.2)).add(0.0, 6.0, 0.0);
            for (int s = 0; s < 5; s++) {
                Location pt = lerp(sky, impact, s / 4.0);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, s >= 3 ? primary : accent);
            }
            spawn(world, Particle.FLAME, impact.clone().add(0.0, 0.3, 0.0), 2, 0.18, 0.18, 0.18, 0.04, null);
        }
    }

    private static void drawGravityWell(
            World world, Location origin, Vector forward, Particle.DustOptions primary, Particle.DustOptions accent) {
        Location center = origin.clone().add(forward.clone().multiply(3.8)).add(0.0, 0.45, 0.0);
        drawHorizontalRing(world, center, 2.5, 14, primary);
        drawHorizontalRing(world, center.clone().add(0.0, 0.55, 0.0), 1.35, 10, accent);
        for (int i = 0; i < 6; i++) {
            double a = i * (Math.PI / 3.0);
            Location spoke = center.clone().add(Math.cos(a) * 1.9, 0.25, Math.sin(a) * 1.9);
            spawn(world, Particle.DUST, spoke, 1, 0.0, 0.0, 0.0, 0.0, primary);
        }
        spawn(world, Particle.PORTAL, center.clone().add(0.0, 0.7, 0.0), 8, 0.8, 0.45, 0.8, 0.25, null);
    }

    private static void drawBlinkRune(
            World world, Location origin, Particle.DustOptions primary, Particle.DustOptions accent) {
        Location ground = origin.clone().add(0.0, 0.18, 0.0);
        drawHorizontalRing(world, ground, 1.9, 16, primary);
        for (int tri = 0; tri < 2; tri++) {
            double offset = tri * (Math.PI / 3.0);
            for (int v = 0; v < 3; v++) {
                double a1 = offset + v * (Math.PI * 2.0 / 3.0);
                double a2 = offset + ((v + 1) % 3) * (Math.PI * 2.0 / 3.0);
                Location p1 = ground.clone().add(Math.cos(a1) * 1.75, 0.05, Math.sin(a1) * 1.75);
                Location p2 = ground.clone().add(Math.cos(a2) * 1.75, 0.05, Math.sin(a2) * 1.75);
                spawn(world, Particle.DUST, lerp(p1, p2, 0.5), 1, 0.0, 0.0, 0.0, 0.0, accent);
                spawn(world, Particle.DUST, p1, 1, 0.0, 0.0, 0.0, 0.0, accent);
            }
        }
        spawn(world, Particle.PORTAL, origin.clone().add(0.0, 1.0, 0.0), 8, 0.5, 0.6, 0.5, 0.15, null);
    }

    private static void drawBoneCage(
            World world, Location origin, Vector forward, Particle.DustOptions primary, Particle.DustOptions accent) {
        Location center = origin.clone().add(forward.clone().multiply(3.6));
        for (int bar = 0; bar < 6; bar++) {
            double a = bar * (Math.PI / 3.0);
            double x = Math.cos(a) * 1.45;
            double z = Math.sin(a) * 1.45;
            for (int h = 0; h < 4; h++) {
                Location pt = center.clone().add(x, 0.2 + h * 0.72, z);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, primary);
            }
        }
        drawHorizontalRing(world, center.clone().add(0.0, 1.45, 0.0), 1.45, 12, accent);
    }

    private static void drawSoulSkulls(
            World world,
            Location origin,
            Particle.DustOptions primary,
            Particle.DustOptions accent,
            boolean eruption) {
        Location ground = origin.clone().add(0.0, 0.25, 0.0);
        drawHorizontalRing(world, ground, eruption ? 2.4 : 1.9, 12, accent);
        for (int s = 0; s < 6; s++) {
            double a = s * (Math.PI / 3.0);
            double r = eruption ? 1.5 : 1.15;
            for (int h = 1; h <= 3; h++) {
                double sway = Math.sin(h * 1.2 + s) * 0.25;
                Location pt =
                        ground.clone()
                                .add(
                                        Math.cos(a) * (r + (eruption ? h * 0.25 : 0.0)) + sway,
                                        h * 0.8,
                                        Math.sin(a) * (r + (eruption ? h * 0.25 : 0.0)));
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, primary);
            }
        }
        spawn(
                world,
                eruption ? Particle.SOUL_FIRE_FLAME : Particle.SOUL,
                origin.clone().add(0.0, 1.4, 0.0),
                6,
                0.9,
                0.6,
                0.9,
                0.04,
                null);
    }

    private static void drawLichAscent(
            World world, Location origin, Particle.DustOptions primary, Particle.DustOptions accent) {
        Location ground = origin.clone().add(0.0, 0.2, 0.0);
        drawHorizontalRing(world, ground, 2.8, 16, primary);
        for (int p = 0; p < 4; p++) {
            double a = p * (Math.PI / 2.0) + Math.PI / 4.0;
            double x = Math.cos(a) * 2.5;
            double z = Math.sin(a) * 2.5;
            for (int h = 0; h < 5; h++) {
                spawn(world, Particle.DUST, ground.clone().add(x, 0.3 + h * 0.8, z), 1, 0.0, 0.0, 0.0, 0.0, h % 2 == 0 ? accent : primary);
            }
        }
        spawn(world, Particle.SOUL, origin.clone().add(0.0, 2.0, 0.0), 6, 1.2, 0.9, 1.2, 0.05, null);
        spawn(world, Particle.SOUL_FIRE_FLAME, origin.clone().add(0.0, 1.2, 0.0), 6, 1.2, 0.6, 1.2, 0.04, null);
    }

    private static void drawCurseSigil(
            World world, Location origin, Vector forward, Particle.DustOptions primary, Particle.DustOptions accent) {
        Location center = origin.clone().add(forward.clone().multiply(3.2)).add(0.0, 0.25, 0.0);
        drawHorizontalRing(world, center, 2.0, 12, accent);
        Location[] star = new Location[5];
        for (int i = 0; i < 5; i++) {
            double a = i * (Math.PI * 2.0 / 5.0);
            star[i] = center.clone().add(Math.cos(a) * 1.9, 0.06, Math.sin(a) * 1.9);
        }
        for (int i = 0; i < 5; i++) {
            Location a = star[i];
            Location b = star[(i + 2) % 5];
            for (int p = 0; p < 4; p++) {
                spawn(world, Particle.DUST, lerp(a, b, p / 4.0), 1, 0.0, 0.0, 0.0, 0.0, primary);
            }
        }
        spawn(world, Particle.WITCH, center.clone().add(0.0, 0.7, 0.0), 5, 0.6, 0.35, 0.6, 0.03, null);
    }

    private static void drawHealPetals(
            World world, Location origin, Particle.DustOptions primary, Particle.DustOptions accent) {
        for (int i = 0; i < 18; i++) {
            double t = i / 17.0;
            double a = t * Math.PI * 3.0;
            double r = 0.8 + t * 1.35;
            Location pt = origin.clone().add(Math.cos(a) * r, 0.25 + t * 2.3, Math.sin(a) * r);
            spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, i % 3 == 0 ? accent : primary);
        }
        spawn(world, Particle.HEART, origin.clone().add(0.0, 1.5, 0.0), 5, 0.8, 0.5, 0.8, 0.02, null);
        spawn(world, Particle.HAPPY_VILLAGER, origin.clone().add(0.0, 1.0, 0.0), 6, 0.9, 0.5, 0.9, 0.02, null);
    }

    private static void drawBloomFountain(
            World world, Location origin, Particle.DustOptions primary, Particle.DustOptions accent) {
        for (int h = 0; h < 6; h++) {
            spawn(world, Particle.DUST, origin.clone().add(0.0, 0.3 + h * 0.45, 0.0), 1, 0.0, 0.0, 0.0, 0.0, primary);
        }
        for (int ray = 0; ray < 6; ray++) {
            double a = ray * (Math.PI / 3.0);
            for (int step = 1; step <= 4; step++) {
                double t = step / 4.0;
                double r = t * 2.2;
                double y = 2.6 - (t - 0.35) * (t - 0.35) * 3.2;
                Location pt = origin.clone().add(Math.cos(a) * r, Math.max(0.25, y), Math.sin(a) * r);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, step >= 3 ? accent : primary);
            }
        }
        spawn(world, Particle.HAPPY_VILLAGER, origin.clone().add(0.0, 1.8, 0.0), 6, 1.0, 0.5, 1.0, 0.02, null);
    }

    private static void drawPurifyWave(
            World world, Location origin, Particle.DustOptions primary, Particle.DustOptions accent) {
        drawHorizontalRing(world, origin.clone().add(0.0, 0.95, 0.0), 3.1, 18, primary);
        drawHorizontalRing(world, origin.clone().add(0.0, 0.45, 0.0), 1.9, 10, accent);
        spawn(world, Particle.END_ROD, origin.clone().add(0.0, 1.2, 0.0), 6, 1.4, 0.4, 1.4, 0.05, null);
    }

    private static void drawSmitePillar(
            World world, Location origin, Vector forward, Particle.DustOptions primary, Particle.DustOptions accent) {
        Location center = origin.clone().add(forward.clone().multiply(4.0));
        for (int h = 0; h < 16; h++) {
            double y = 0.25 + h * 0.4;
            double r = (h % 2 == 0) ? 0.35 : 0.15;
            double a = h * 0.8;
            Location pt = center.clone().add(Math.cos(a) * r, y, Math.sin(a) * r);
            spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, h % 3 == 0 ? accent : primary);
        }
        drawHorizontalRing(world, center.clone().add(0.0, 0.2, 0.0), 1.8, 12, primary);
        spawn(world, Particle.END_ROD, center.clone().add(0.0, 2.5, 0.0), 6, 0.35, 1.8, 0.35, 0.03, null);
    }

    private static void drawJudgmentLance(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location start = origin.clone().add(0.0, 1.25, 0.0).add(forward.clone().multiply(0.6));
        Location tip = start.clone().add(forward.clone().multiply(7.0));
        for (int i = 0; i < 16; i++) {
            Location pt = lerp(start, tip, i / 15.0);
            spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, i >= 12 ? accent : primary);
        }
        Location guard = start.clone().add(forward.clone().multiply(2.0));
        for (int s : new int[] {-2, -1, 1, 2}) {
            spawn(world, Particle.DUST, guard.clone().add(right.clone().multiply(s * 0.35)), 1, 0.0, 0.0, 0.0, 0.0, accent);
        }
        spawn(world, Particle.END_ROD, tip, 6, 0.25, 0.25, 0.25, 0.08, null);
    }

    private static void drawSeraphimWings(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location back = origin.clone().add(forward.clone().multiply(-0.45)).add(0.0, 1.35, 0.0);
        double[] wingLift = {0.75, 0.15, -0.35};
        double[] wingSpan = {2.4, 2.8, 2.0};
        for (int pair = 0; pair < 3; pair++) {
            for (int side : new int[] {-1, 1}) {
                for (int f = 1; f <= 5; f++) {
                    double t = f / 5.0;
                    Location pt =
                            back.clone()
                                    .add(right.clone().multiply(side * (0.3 + t * wingSpan[pair])))
                                    .add(forward.clone().multiply(-0.2 - t * 0.65))
                                    .add(0.0, wingLift[pair] * t + Math.sin(t * Math.PI) * 0.45, 0.0);
                    spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, f >= 4 ? accent : primary);
                }
            }
        }
        drawHorizontalRing(world, origin.clone().add(0.0, 2.65, 0.0), 0.75, 8, accent);
        spawn(world, Particle.END_ROD, origin.clone().add(0.0, 1.8, 0.0), 6, 1.1, 0.7, 1.1, 0.04, null);
    }

    private static void drawShadowCross(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location center = origin.clone().add(forward.clone().multiply(2.0)).add(0.0, 1.15, 0.0);
        for (int i = -4; i <= 4; i++) {
            double t = i * 0.28;
            Location d1 = center.clone().add(right.clone().multiply(t)).add(0.0, t * 0.85, 0.0);
            Location d2 = center.clone().add(right.clone().multiply(t)).add(0.0, -t * 0.85, 0.0);
            spawn(world, Particle.DUST, d1, 1, 0.0, 0.0, 0.0, 0.0, primary);
            spawn(world, Particle.DUST, d2, 1, 0.0, 0.0, 0.0, 0.0, accent);
        }
        spawn(world, Particle.WITCH, center, 6, 0.45, 0.45, 0.45, 0.03, null);
        spawn(world, Particle.LARGE_SMOKE, origin.clone().add(0.0, 0.9, 0.0), 5, 0.45, 0.45, 0.45, 0.03, null);
    }

    private static void drawShurikenFan(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location start = origin.clone().add(0.0, 1.2, 0.0);
        double[] angles = {-0.45, 0.0, 0.45};
        for (double a : angles) {
            Vector ray = forward.clone().multiply(Math.cos(a)).add(right.clone().multiply(Math.sin(a)));
            for (int p = 1; p <= 8; p++) {
                Location pt = start.clone().add(ray.clone().multiply(p * 0.72));
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, p % 2 == 0 ? accent : primary);
            }
            spawn(world, Particle.CRIT, start.clone().add(ray.clone().multiply(5.8)), 3, 0.15, 0.15, 0.15, 0.04, null);
        }
    }

    private static void drawFlurryX(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        double[] depths = {1.5, 2.3, 3.1};
        double[] tilts = {0.7, -0.7, 0.25};
        for (int s = 0; s < 3; s++) {
            Location center = origin.clone().add(forward.clone().multiply(depths[s])).add(0.0, 1.15, 0.0);
            for (int k = -4; k <= 4; k++) {
                double u = k * 0.26;
                Location pt = center.clone().add(right.clone().multiply(u)).add(0.0, u * tilts[s], 0.0);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, (s + k) % 2 == 0 ? primary : accent);
            }
        }
        spawn(world, Particle.ELECTRIC_SPARK, origin.clone().add(forward.clone().multiply(2.3)).add(0.0, 1.15, 0.0), 6, 0.65, 0.45, 0.65, 0.06, null);
    }

    private static void drawGuillotineDrop(
            World world, Location origin, Vector forward, Particle.DustOptions primary, Particle.DustOptions accent) {
        Location impact = origin.clone().add(forward.clone().multiply(2.6));
        for (int i = 0; i < 16; i++) {
            double t = i / 15.0;
            double y = 3.8 * (1.0 - t) + 0.15;
            double curve = Math.sin(t * Math.PI) * 0.7;
            Location pt = impact.clone().add(forward.clone().multiply(curve)).add(0.0, y, 0.0);
            spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, i >= 12 ? accent : primary);
        }
        drawHorizontalRing(world, impact.clone().add(0.0, 0.2, 0.0), 1.35, 10, primary);
        spawn(world, Particle.SWEEP_ATTACK, impact.clone().add(0.0, 1.1, 0.0), 3, 0.35, 0.4, 0.35, 0.0, null);
    }

    private static void drawPhantomBlossom(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        for (int i = 0; i < 20; i++) {
            double t = i / 19.0;
            double a = t * Math.PI * 4.0;
            double r = 1.2 + Math.sin(t * Math.PI) * 2.0;
            Location pt = origin.clone().add(Math.cos(a) * r, 0.35 + t * 2.2, Math.sin(a) * r);
            spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, i % 2 == 0 ? primary : accent);
        }
        Location front = origin.clone().add(forward.clone().multiply(2.4)).add(0.0, 1.2, 0.0);
        for (int k = -3; k <= 3; k++) {
            double u = k * 0.38;
            spawn(world, Particle.DUST, front.clone().add(right.clone().multiply(u)).add(0.0, u * 0.65, 0.0), 1, 0.0, 0.0, 0.0, 0.0, primary);
            spawn(world, Particle.DUST, front.clone().add(right.clone().multiply(u)).add(0.0, -u * 0.65, 0.0), 1, 0.0, 0.0, 0.0, 0.0, accent);
        }
        spawn(world, Particle.END_ROD, origin.clone().add(0.0, 1.4, 0.0), 6, 1.2, 0.6, 1.2, 0.05, null);
    }

    private static void drawChargeCone(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location center = origin.clone().add(0.0, 1.05, 0.0);
        double[] dists = {2.8, 1.7, 0.7};
        double[] radii = {0.45, 0.95, 1.45};
        int[] counts = {6, 10, 12};
        for (int ring = 0; ring < 3; ring++) {
            Location ringCenter = center.clone().add(forward.clone().multiply(dists[ring]));
            for (int i = 0; i < counts[ring]; i++) {
                double a = i * (Math.PI * 2.0 / counts[ring]);
                Location pt =
                        ringCenter.clone()
                                .add(right.clone().multiply(Math.cos(a) * radii[ring]))
                                .add(0.0, Math.sin(a) * radii[ring] * 0.8, 0.0);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, ring == 0 ? accent : primary);
            }
        }
        spawn(world, Particle.ELECTRIC_SPARK, center.clone().add(forward.clone().multiply(2.0)), 6, 0.45, 0.4, 0.45, 0.08, null);
    }

    private static void drawCleaveFlameArc(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        for (int i = 0; i < 18; i++) {
            double a = -Math.PI * 0.5 + (i / 17.0) * Math.PI;
            Location inner =
                    origin.clone()
                            .add(forward.clone().multiply(Math.cos(a) * 2.7))
                            .add(right.clone().multiply(Math.sin(a) * 2.7))
                            .add(0.0, 1.05, 0.0);
            spawn(world, Particle.DUST, inner, 1, 0.0, 0.0, 0.0, 0.0, i % 3 == 0 ? accent : primary);
            if (i % 2 == 0) {
                Location outer =
                        origin.clone()
                                .add(forward.clone().multiply(Math.cos(a) * 3.35))
                                .add(right.clone().multiply(Math.sin(a) * 3.35))
                                .add(0.0, 1.15, 0.0);
                spawn(world, Particle.DUST, outer, 1, 0.0, 0.0, 0.0, 0.0, primary);
            }
        }
        spawn(world, Particle.FLAME, origin.clone().add(forward.clone().multiply(2.4)).add(0.0, 1.0, 0.0), 6, 1.0, 0.25, 1.0, 0.04, null);
    }

    private static void drawCounterCross(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        Location front = origin.clone().add(forward.clone().multiply(1.75)).add(0.0, 1.2, 0.0);
        for (int k = -4; k <= 4; k++) {
            double u = k * 0.28;
            spawn(world, Particle.DUST, front.clone().add(right.clone().multiply(u)).add(0.0, u, 0.0), 1, 0.0, 0.0, 0.0, 0.0, primary);
            spawn(world, Particle.DUST, front.clone().add(right.clone().multiply(u)).add(0.0, -u, 0.0), 1, 0.0, 0.0, 0.0, 0.0, accent);
        }
        for (int i = 0; i < 10; i++) {
            double a = -Math.PI * 0.35 + (i / 9.0) * (Math.PI * 0.7);
            Location arc =
                    origin.clone()
                            .add(forward.clone().multiply(Math.cos(a) * 2.1))
                            .add(right.clone().multiply(Math.sin(a) * 2.1))
                            .add(0.0, 1.1, 0.0);
            spawn(world, Particle.DUST, arc, 1, 0.0, 0.0, 0.0, 0.0, primary);
        }
        spawn(world, Particle.CRIT, front, 6, 0.45, 0.45, 0.45, 0.08, null);
    }

    private static void drawEarthFissure(
            World world,
            Location origin,
            Vector forward,
            Vector right,
            Particle.DustOptions primary,
            Particle.DustOptions accent) {
        double[] angles = {-0.5, 0.0, 0.5};
        for (double a : angles) {
            Vector ray = forward.clone().multiply(Math.cos(a)).add(right.clone().multiply(Math.sin(a)));
            Vector perp = new Vector(-ray.getZ(), 0.0, ray.getX());
            for (int step = 1; step <= 8; step++) {
                double jag = (step % 2 == 0 ? 0.22 : -0.22);
                Location pt =
                        origin.clone()
                                .add(ray.clone().multiply(step * 0.62))
                                .add(perp.clone().multiply(jag))
                                .add(0.0, 0.16 + (step >= 6 ? 0.35 : 0.0), 0.0);
                spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, step % 3 == 0 ? accent : primary);
            }
        }
        spawn(world, Particle.LAVA, origin.clone().add(forward.clone().multiply(2.8)).add(0.0, 0.4, 0.0), 6, 1.2, 0.3, 1.2, 0.05, null);
    }

    private static void drawHeavenCleave(
            World world, Location origin, Vector forward, Particle.DustOptions primary, Particle.DustOptions accent) {
        for (int i = 0; i < 18; i++) {
            double t = i / 17.0;
            double dist = 1.0 + t * 6.0;
            double height = 0.2 + Math.sin(t * Math.PI) * 4.2;
            Location blade = origin.clone().add(forward.clone().multiply(dist)).add(0.0, height, 0.0);
            spawn(world, Particle.DUST, blade, 1, 0.0, 0.0, 0.0, 0.0, i % 3 == 0 ? accent : primary);
            if (i % 2 == 0) {
                Location ground = origin.clone().add(forward.clone().multiply(dist)).add(0.0, 0.25, 0.0);
                spawn(world, Particle.DUST, ground, 1, 0.0, 0.0, 0.0, 0.0, primary);
            }
        }
        spawn(world, Particle.FLAME, origin.clone().add(forward.clone().multiply(3.8)).add(0.0, 1.8, 0.0), 6, 0.6, 1.4, 0.6, 0.06, null);
        spawn(world, Particle.END_ROD, origin.clone().add(forward.clone().multiply(4.2)).add(0.0, 2.2, 0.0), 6, 0.4, 1.5, 0.4, 0.05, null);
    }

    private static void drawHorizontalRing(
            World world, Location center, double radius, int points, Particle.DustOptions dust) {
        int n = Math.max(6, points);
        for (int i = 0; i < n; i++) {
            double a = i * (Math.PI * 2.0 / n);
            Location pt = center.clone().add(Math.cos(a) * radius, 0.0, Math.sin(a) * radius);
            spawn(world, Particle.DUST, pt, 1, 0.0, 0.0, 0.0, 0.0, dust);
        }
    }

    private static Particle.DustOptions dustOf(int rgb, float size) {
        return new Particle.DustOptions(Color.fromRGB(rgb & 0x00FFFFFF), size);
    }

    private static Location lerp(Location a, Location b, double t) {
        double clamped = Math.max(0.0, Math.min(1.0, t));
        return new Location(
                a.getWorld(),
                a.getX() + (b.getX() - a.getX()) * clamped,
                a.getY() + (b.getY() - a.getY()) * clamped,
                a.getZ() + (b.getZ() - a.getZ()) * clamped);
    }

    private static Vector safeNormalized(Vector v, Vector fallback) {
        if (v == null || v.lengthSquared() < 1.0e-6) {
            return fallback.clone();
        }
        return v.clone().normalize();
    }

    private static Vector horizontalDir(Vector v) {
        if (v == null) {
            return new Vector(0.0, 0.0, 1.0);
        }
        Vector flat = v.clone().setY(0.0);
        if (flat.lengthSquared() < 1.0e-6) {
            return new Vector(0.0, 0.0, 1.0);
        }
        return flat.normalize();
    }

    private static Vector horizontalRight(Vector forward) {
        Vector cross = forward.clone().crossProduct(new Vector(0.0, 1.0, 0.0));
        if (cross.lengthSquared() < 1.0e-6) {
            return new Vector(1.0, 0.0, 0.0);
        }
        return cross.normalize();
    }

    private static void spawn(
            World world,
            Particle particle,
            Location loc,
            int count,
            double ox,
            double oy,
            double oz,
            double extra,
            Object data) {
        if (world == null || particle == null || loc == null) {
            return;
        }
        try {
            Class<?> need = particle.getDataType();
            if (need == null || need == Void.class) {
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra, null, true);
            } else if (Particle.DustOptions.class.equals(need) && data instanceof Particle.DustOptions dust) {
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra, dust, true);
            } else if (data != null && need.isInstance(data)) {
                world.spawnParticle(particle, loc, count, ox, oy, oz, extra, data, true);
            }
        } catch (RuntimeException ignored) {
            // Never fail gameplay on particle spawn issues.
        }
    }

    public static java.util.List<JobSoundCue> jobHitAudioSpec(
            CombatJob job, boolean crit, boolean backstab) {
        if (job == null) {
            return java.util.List.of();
        }
        java.util.List<JobSoundCue> cues = new java.util.ArrayList<>(4);
        switch (job) {
            case WARRIOR -> {
                cues.add(new JobSoundCue("block.anvil.land", 0.38f, 1.25f));
                cues.add(new JobSoundCue("entity.player.attack.sweep", 0.45f, 0.78f));
            }
            case ASSASSIN -> {
                cues.add(new JobSoundCue("entity.player.attack.sweep", 0.45f, 1.65f));
                cues.add(new JobSoundCue("entity.phantom.bite", 0.38f, 1.55f));
            }
            case HUNTER -> {
                cues.add(new JobSoundCue("entity.arrow.hit_player", 0.48f, 1.35f));
                cues.add(new JobSoundCue("item.crossbow.shoot", 0.36f, 1.55f));
            }
            case MAGE -> {
                cues.add(new JobSoundCue("block.amethyst_block.chime", 0.55f, 1.45f));
                cues.add(new JobSoundCue("entity.blaze.shoot", 0.35f, 1.60f));
            }
            case PRIEST -> {
                cues.add(new JobSoundCue("block.amethyst_block.chime", 0.55f, 1.80f));
                cues.add(new JobSoundCue("entity.experience_orb.pickup", 0.40f, 1.70f));
            }
            case NECROMANCER -> {
                cues.add(new JobSoundCue("block.bone_block.break", 0.50f, 0.85f));
                cues.add(new JobSoundCue("entity.wither.hurt", 0.36f, 1.35f));
            }
        }
        if (backstab) {
            cues.add(new JobSoundCue(
                    "entity.phantom.bite", 0.45f, job == CombatJob.ASSASSIN ? 1.95f : 1.80f));
        }
        if (crit) {
            cues.add(new JobSoundCue("entity.player.attack.crit", 0.50f, 1.45f));
        }
        return java.util.List.copyOf(cues);
    }

    public static java.util.List<JobSoundCue> modeDrawAudioSpec(
            CombatJob job, boolean toCombat) {
        if (job == null) {
            return toCombat
                    ? java.util.List.of(new JobSoundCue("entity.experience_orb.pickup", 0.42f, 1.35f))
                    : java.util.List.of(new JobSoundCue("entity.experience_orb.pickup", 0.35f, 0.95f));
        }
        if (toCombat) {
            return switch (job) {
                case WARRIOR -> java.util.List.of(
                        new JobSoundCue("item.shield.block", 0.55f, 1.05f),
                        new JobSoundCue("block.anvil.land", 0.38f, 1.45f));
                case ASSASSIN -> java.util.List.of(
                        new JobSoundCue("entity.player.attack.sweep", 0.50f, 1.75f),
                        new JobSoundCue("entity.enderman.teleport", 0.36f, 1.65f));
                case HUNTER -> java.util.List.of(
                        new JobSoundCue("item.crossbow.shoot", 0.50f, 1.35f),
                        new JobSoundCue("item.trident.return", 0.42f, 1.55f));
                case MAGE -> java.util.List.of(
                        new JobSoundCue("block.amethyst_block.chime", 0.58f, 1.35f),
                        new JobSoundCue("block.beacon.activate", 0.40f, 1.65f));
                case PRIEST -> java.util.List.of(
                        new JobSoundCue("block.amethyst_block.chime", 0.58f, 1.65f),
                        new JobSoundCue("entity.experience_orb.pickup", 0.45f, 1.60f));
                case NECROMANCER -> java.util.List.of(
                        new JobSoundCue("block.bone_block.break", 0.52f, 0.78f),
                        new JobSoundCue("entity.wither.shoot", 0.38f, 1.25f));
            };
        }
        return switch (job) {
            case WARRIOR -> java.util.List.of(new JobSoundCue("item.shield.block", 0.42f, 0.78f));
            case ASSASSIN -> java.util.List.of(new JobSoundCue("entity.player.attack.sweep", 0.38f, 1.15f));
            case HUNTER -> java.util.List.of(new JobSoundCue("item.crossbow.shoot", 0.38f, 0.90f));
            case MAGE -> java.util.List.of(new JobSoundCue("block.amethyst_block.chime", 0.44f, 0.95f));
            case PRIEST -> java.util.List.of(new JobSoundCue("block.amethyst_block.chime", 0.44f, 1.15f));
            case NECROMANCER -> java.util.List.of(new JobSoundCue("block.bone_block.break", 0.40f, 0.62f));
        };
    }

    public static void playJobHitSound(
            Player attacker, Location at, CombatJob job, boolean crit, boolean backstab) {
        if (job == null) {
            return;
        }
        Location loc = at != null ? at : (attacker != null ? attacker.getLocation() : null);
        if (loc == null) {
            return;
        }
        playCueList(attacker, loc, jobHitAudioSpec(job, crit, backstab));
    }

    public static void playModeDrawSound(Player player, CombatJob job, boolean toCombat) {
        if (player == null) {
            return;
        }
        Location loc = player.getLocation();
        if (loc == null) {
            return;
        }
        playCueList(player, loc, modeDrawAudioSpec(job, toCombat));
    }

    /**
     * Resolves escalating combo hit & 2-layer impact audio cues with job pitch nuance and trigger
     * overlays (crit, backstab, elemental reaction).
     */
    public static List<ComboAudioLayer> comboHitCues(
            CombatJob job,
            int comboIndex,
            boolean heavyCombo,
            boolean crit,
            boolean backstab,
            boolean reaction) {
        float jobOffset = jobPitchOffset(job);
        List<ComboAudioLayer> layers = new ArrayList<>(5);
        if (heavyCombo) {
            layers.add(new ComboAudioLayer("entity.player.attack.strong", 0.62f, 0.62f + jobOffset));
            layers.add(new ComboAudioLayer("item.trident.return", 0.48f, 1.26f + jobOffset));
        } else if (comboIndex >= 2) {
            layers.add(new ComboAudioLayer("entity.player.attack.strong", 0.58f, 0.68f + jobOffset));
            layers.add(new ComboAudioLayer("block.anvil.land", 0.45f, 1.32f + jobOffset));
        } else if (comboIndex == 1) {
            layers.add(new ComboAudioLayer("entity.player.attack.sweep", 0.52f, 1.10f + jobOffset));
        } else {
            layers.add(new ComboAudioLayer("entity.player.attack.sweep", 0.48f, 0.96f + jobOffset));
        }
        if (crit) {
            layers.add(new ComboAudioLayer("block.amethyst_block.chime", 0.48f, 1.65f));
        }
        if (backstab) {
            layers.add(new ComboAudioLayer("item.trident.throw", 0.46f, 1.45f));
        }
        if (reaction) {
            layers.add(reactionChimeCue());
        }
        return List.copyOf(layers);
    }

    /** Returns the crisp harmonic overlay played on elemental reaction triggers. */
    public static ComboAudioLayer reactionChimeCue() {
        return new ComboAudioLayer("block.amethyst_cluster.break", 0.48f, 1.35f);
    }

    /** Returns the crisp 2-layer time-slice chime for Just-Dodge counter triggers. */
    public static List<ComboAudioLayer> justDodgeCues() {
        return List.of(
                new ComboAudioLayer("block.amethyst_block.chime", 0.52f, 1.85f),
                new ComboAudioLayer("entity.player.attack.sweep", 0.46f, 1.45f));
    }

    public static void playComboHitAudio(
            Player attacker,
            Location hitLoc,
            CombatJob job,
            int comboIndex,
            boolean heavyCombo,
            boolean crit,
            boolean backstab,
            boolean reaction) {
        Location loc = hitLoc != null ? hitLoc : (attacker != null ? attacker.getLocation() : null);
        if (loc == null) {
            return;
        }
        playComboAudioLayers(
                attacker,
                loc,
                comboHitCues(job, comboIndex, heavyCombo, crit, backstab, reaction));
    }

    public static void playReactionChime(Player attacker, Location hitLoc) {
        Location loc = hitLoc != null ? hitLoc : (attacker != null ? attacker.getLocation() : null);
        if (loc == null) {
            return;
        }
        playComboAudioLayers(attacker, loc, List.of(reactionChimeCue()));
    }

    public static void playJustDodgeAudio(Player player) {
        if (player == null) {
            return;
        }
        Location loc = player.getLocation();
        if (loc == null) {
            return;
        }
        playComboAudioLayers(player, loc, justDodgeCues());
    }

    private static float jobPitchOffset(CombatJob job) {
        if (job == null) {
            return 0.0f;
        }
        return switch (job) {
            case WARRIOR, NECROMANCER -> -0.06f;
            case ASSASSIN -> 0.08f;
            case HUNTER -> 0.04f;
            case MAGE -> 0.0f;
            case PRIEST -> 0.02f;
        };
    }

    private static float clampVolume(float volume, float maxVolume) {
        if (!Float.isFinite(volume)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(maxVolume, volume));
    }

    private static float clampPitch(float pitch) {
        if (!Float.isFinite(pitch)) {
            return 1.0f;
        }
        return Math.max(0.5f, Math.min(2.0f, pitch));
    }

    private static Sound resolveSound(String key) {
        if (key == null) {
            return null;
        }
        return switch (key) {
            case "block.anvil.land" -> Sound.BLOCK_ANVIL_LAND;
            case "entity.player.attack.sweep" -> Sound.ENTITY_PLAYER_ATTACK_SWEEP;
            case "entity.player.attack.strong" -> Sound.ENTITY_PLAYER_ATTACK_STRONG;
            case "entity.phantom.bite" -> Sound.ENTITY_PHANTOM_BITE;
            case "entity.arrow.hit_player" -> Sound.ENTITY_ARROW_HIT_PLAYER;
            case "item.crossbow.shoot" -> Sound.ITEM_CROSSBOW_SHOOT;
            case "block.amethyst_block.chime" -> Sound.BLOCK_AMETHYST_BLOCK_CHIME;
            case "block.amethyst_cluster.break" -> Sound.BLOCK_AMETHYST_CLUSTER_BREAK;
            case "entity.blaze.shoot" -> Sound.ENTITY_BLAZE_SHOOT;
            case "entity.experience_orb.pickup" -> Sound.ENTITY_EXPERIENCE_ORB_PICKUP;
            case "block.bone_block.break" -> Sound.BLOCK_BONE_BLOCK_BREAK;
            case "entity.wither.hurt" -> Sound.ENTITY_WITHER_HURT;
            case "entity.player.attack.crit" -> Sound.ENTITY_PLAYER_ATTACK_CRIT;
            case "item.shield.block" -> Sound.ITEM_SHIELD_BLOCK;
            case "entity.enderman.teleport" -> Sound.ENTITY_ENDERMAN_TELEPORT;
            case "item.trident.return" -> Sound.ITEM_TRIDENT_RETURN;
            case "item.trident.throw" -> Sound.ITEM_TRIDENT_THROW;
            case "block.beacon.activate" -> Sound.BLOCK_BEACON_ACTIVATE;
            case "entity.wither.shoot" -> Sound.ENTITY_WITHER_SHOOT;
            default -> null;
        };
    }

    private static void playCueList(
            Player fallbackPlayer, Location loc, List<JobSoundCue> cues) {
        if (cues == null || cues.isEmpty()) {
            return;
        }
        for (JobSoundCue cue : cues) {
            if (cue != null) {
                playSoundCue(fallbackPlayer, loc, cue.soundKey(), cue.volume(), cue.pitch(), 1.0f);
            }
        }
    }

    private static void playComboAudioLayers(
            Player fallbackPlayer, Location loc, List<ComboAudioLayer> layers) {
        if (layers == null || layers.isEmpty()) {
            return;
        }
        for (ComboAudioLayer layer : layers) {
            if (layer != null) {
                playSoundCue(
                        fallbackPlayer,
                        loc,
                        layer.soundKey(),
                        layer.volume(),
                        layer.pitch(),
                        MAX_COMBO_AUDIO_VOLUME);
            }
        }
    }

    private static void playSoundCue(
            Player fallbackPlayer,
            Location loc,
            String soundKey,
            float volume,
            float pitch,
            float maxVolume) {
        if (soundKey == null || loc == null || org.bukkit.Bukkit.getServer() == null) {
            return;
        }
        try {
            Sound sound = resolveSound(soundKey);
            if (sound == null) {
                return;
            }
            float safeVol = clampVolume(volume, maxVolume);
            float safePitch = clampPitch(pitch);
            World world = loc.getWorld();
            if (world != null) {
                world.playSound(loc, sound, safeVol, safePitch);
            } else if (fallbackPlayer != null && fallbackPlayer.isOnline()) {
                fallbackPlayer.playSound(loc, sound, safeVol, safePitch);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Never fail gameplay on sound playback issues.
        }
    }
}
