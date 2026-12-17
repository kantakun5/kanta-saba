package dev.fugu.companion.client.combat;

import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.jukebox.JukeboxHudStyle;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Properties;

/** Persistent combat camera, FOV, and HUD hint settings in {@code config/fugu-companion/combat.properties}. */
public final class CombatClientSettings {
    public static final int MIN_CUSTOM_FOV = 50;
    public static final int MAX_CUSTOM_FOV = 120;
    public static final int DEFAULT_LIFE_FOV = 0;
    public static final int DEFAULT_COMBAT_FOV = 90;
    public static final double MIN_SHOULDER_DISTANCE = 1.5;
    public static final double MAX_SHOULDER_DISTANCE = 4.5;
    public static final double DEFAULT_SHOULDER_DISTANCE = 2.6;
    public static final double MIN_SHOULDER_OFFSET = 0.3;
    public static final double MAX_SHOULDER_OFFSET = 1.2;
    public static final double DEFAULT_SHOULDER_OFFSET = 0.68;
    public static final double MIN_SHOULDER_HEIGHT = 0.0;
    public static final double MAX_SHOULDER_HEIGHT = 0.6;
    public static final double DEFAULT_SHOULDER_HEIGHT = 0.22;

    private static final CombatClientSettings INSTANCE = new CombatClientSettings();

    public enum Perspective {
        FIRST_PERSON,
        THIRD_PERSON_BACK
    }

    public enum ShoulderSide {
        RIGHT,
        LEFT
    }

    public enum HintMode {
        FULL,
        COMPACT,
        OFF
    }

    public enum VfxDensity {
        CLEAN,
        FULL,
        LOW
    }

    private int lifeFov = DEFAULT_LIFE_FOV;
    private int combatFov = DEFAULT_COMBAT_FOV;
    private boolean rememberCombatPerspective = true;
    private Perspective lastCombatPerspective = Perspective.THIRD_PERSON_BACK;
    private ShoulderSide shoulderSide = ShoulderSide.RIGHT;
    private double shoulderDistance = DEFAULT_SHOULDER_DISTANCE;
    private double shoulderOffset = DEFAULT_SHOULDER_OFFSET;
    private double shoulderHeight = DEFAULT_SHOULDER_HEIGHT;
    private String motionDir = "";
    private HintMode hintMode = HintMode.FULL;
    private boolean autoSwitchPerspective = true;
    private boolean showInventoryStatsOverlay = true;
    private VfxDensity vfxDensity = VfxDensity.CLEAN;
    private boolean showVirtualOffhand = true;
    private boolean showDamagePopups = true;
    private boolean showRangeTelegraphs = true;
    private boolean showJobAuras = true;
    private boolean showReticleHud = true;
    private boolean cdReadyAudio = true;
    private boolean peerVfxDimming = true;
    private JukeboxHudStyle jukeboxHudStyle = JukeboxHudStyle.STONE_FULL;
    private boolean jukeboxHudShowCover = true;
    private boolean jukeboxHudShowVisualizer = true;
    private boolean jukeboxHudCustomPosition = false;
    private final EnumMap<HudPart, HudPartConfig> hudLayouts = createDefaultHudLayouts();
    private Path file;
    private boolean loaded;

    public CombatClientSettings() {}

    public static CombatClientSettings get() {
        return INSTANCE;
    }

    public synchronized void ensureLoaded(Path gameDir) {
        if (loaded || gameDir == null) {
            return;
        }
        Path target = gameDir.resolve("config").resolve("fugu-companion").resolve("combat.properties");
        loadFromFile(target);
    }

    public synchronized void loadFromFile(Path propertiesFile) {
        this.file = propertiesFile;
        this.loaded = true;
        if (propertiesFile == null) {
            return;
        }
        try {
            Path parent = propertiesFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (!Files.isRegularFile(propertiesFile)) {
                writeFile();
                return;
            }
            Properties p = new Properties();
            try (Reader reader = Files.newBufferedReader(propertiesFile, StandardCharsets.UTF_8)) {
                p.load(reader);
            }
            lifeFov = parseFov(p.getProperty("lifeFov"), DEFAULT_LIFE_FOV);
            combatFov = parseFov(p.getProperty("combatFov"), DEFAULT_COMBAT_FOV);
            rememberCombatPerspective =
                    parseBoolean(p.getProperty("rememberCombatPerspective"), true);
            lastCombatPerspective =
                    parseEnum(
                            p.getProperty("lastCombatPerspective"),
                            Perspective.class,
                            Perspective.THIRD_PERSON_BACK);
            shoulderSide =
                    parseEnum(p.getProperty("shoulderSide"), ShoulderSide.class, ShoulderSide.RIGHT);
            shoulderDistance =
                    parseClampedDouble(
                            p.getProperty("shoulderDistance"),
                            DEFAULT_SHOULDER_DISTANCE,
                            MIN_SHOULDER_DISTANCE,
                            MAX_SHOULDER_DISTANCE);
            shoulderOffset =
                    parseClampedDouble(
                            p.getProperty("shoulderOffset"),
                            DEFAULT_SHOULDER_OFFSET,
                            MIN_SHOULDER_OFFSET,
                            MAX_SHOULDER_OFFSET);
            shoulderHeight =
                    parseClampedDouble(
                            p.getProperty("shoulderHeight"),
                            DEFAULT_SHOULDER_HEIGHT,
                            MIN_SHOULDER_HEIGHT,
                            MAX_SHOULDER_HEIGHT);
            motionDir = normalizeMotionDir(p.getProperty("motionDir"));
            hintMode = parseEnum(p.getProperty("hintMode"), HintMode.class, HintMode.FULL);
            autoSwitchPerspective =
                    parseBoolean(p.getProperty("autoSwitchPerspective"), true);
            showInventoryStatsOverlay =
                    parseBoolean(p.getProperty("showInventoryStatsOverlay"), true);
            vfxDensity = parseEnum(p.getProperty("vfxDensity"), VfxDensity.class, VfxDensity.CLEAN);
            showVirtualOffhand = parseBoolean(p.getProperty("showVirtualOffhand"), true);
            showDamagePopups = parseBoolean(p.getProperty("showDamagePopups"), true);
            showRangeTelegraphs = parseBoolean(p.getProperty("showRangeTelegraphs"), true);
            showJobAuras = parseBoolean(p.getProperty("showJobAuras"), true);
            showReticleHud = parseBoolean(p.getProperty("showReticleHud"), true);
            cdReadyAudio = parseBoolean(p.getProperty("cdReadyAudio"), true);
            peerVfxDimming = parseBoolean(p.getProperty("peerVfxDimming"), true);
            jukeboxHudStyle = JukeboxHudStyle.fromKey(p.getProperty("jukeboxHudStyle"));
            jukeboxHudShowCover = parseBoolean(p.getProperty("jukeboxHudShowCover"), true);
            jukeboxHudShowVisualizer = parseBoolean(p.getProperty("jukeboxHudShowVisualizer"), true);
            jukeboxHudCustomPosition = parseBoolean(p.getProperty("jukeboxHudCustomPosition"), false);
            for (HudPart part : HudPart.values()) {
                hudLayouts.put(part, parseHudPart(p, part));
            }
        } catch (IOException ignored) {
            // Keep safe defaults on corrupt/unreadable config
        }
    }

    public synchronized int lifeFov() {
        return lifeFov;
    }

    public synchronized int combatFov() {
        return combatFov;
    }

    public synchronized boolean rememberCombatPerspective() {
        return rememberCombatPerspective;
    }

    public synchronized Perspective lastCombatPerspective() {
        return lastCombatPerspective;
    }

    public synchronized ShoulderSide shoulderSide() {
        return shoulderSide;
    }

    public synchronized double shoulderDistance() {
        return shoulderDistance;
    }

    public synchronized double shoulderOffset() {
        return shoulderOffset;
    }

    public synchronized double shoulderHeight() {
        return shoulderHeight;
    }

    public synchronized String motionDir() {
        return motionDir;
    }

    public synchronized HintMode hintMode() {
        return hintMode;
    }

    public synchronized boolean autoSwitchPerspective() {
        return autoSwitchPerspective;
    }

    public synchronized boolean showInventoryStatsOverlay() {
        return showInventoryStatsOverlay;
    }

    public synchronized VfxDensity vfxDensity() {
        return vfxDensity;
    }

    public synchronized boolean showVirtualOffhand() {
        return showVirtualOffhand;
    }

    public synchronized boolean showDamagePopups() {
        return showDamagePopups;
    }

    public synchronized boolean showRangeTelegraphs() {
        return showRangeTelegraphs;
    }

    public synchronized boolean showJobAuras() {
        return showJobAuras;
    }

    public synchronized boolean showReticleHud() {
        return showReticleHud;
    }

    public synchronized boolean cdReadyAudio() {
        return cdReadyAudio;
    }

    public synchronized boolean peerVfxDimming() {
        return peerVfxDimming;
    }

    public synchronized void setLifeFov(int value) {
        int clamped = clampFov(value);
        if (this.lifeFov != clamped) {
            this.lifeFov = clamped;
            save();
        }
    }

    public synchronized void setCombatFov(int value) {
        int clamped = clampFov(value);
        if (this.combatFov != clamped) {
            this.combatFov = clamped;
            save();
        }
    }

    public synchronized void stepLifeFov(int delta) {
        setLifeFov(stepFov(this.lifeFov, delta));
    }

    public synchronized void stepCombatFov(int delta) {
        setCombatFov(stepFov(this.combatFov, delta));
    }

    public synchronized void setRememberCombatPerspective(boolean value) {
        if (this.rememberCombatPerspective != value) {
            this.rememberCombatPerspective = value;
            save();
        }
    }

    public synchronized boolean toggleRememberCombatPerspective() {
        this.rememberCombatPerspective = !this.rememberCombatPerspective;
        save();
        return this.rememberCombatPerspective;
    }

    public synchronized void setLastCombatPerspective(Perspective value) {
        if (value != null && this.lastCombatPerspective != value) {
            this.lastCombatPerspective = value;
            save();
        }
    }

    public synchronized void setShoulderSide(ShoulderSide value) {
        if (value != null && this.shoulderSide != value) {
            this.shoulderSide = value;
            save();
        }
    }

    public synchronized ShoulderSide toggleShoulderSide() {
        this.shoulderSide =
                this.shoulderSide == ShoulderSide.RIGHT ? ShoulderSide.LEFT : ShoulderSide.RIGHT;
        save();
        return this.shoulderSide;
    }

    public synchronized void setShoulderDistance(double value) {
        double clamped = clampShoulderDistance(value);
        if (Double.compare(this.shoulderDistance, clamped) != 0) {
            this.shoulderDistance = clamped;
            save();
        }
    }

    public synchronized double stepShoulderDistance(double delta) {
        if (Double.isFinite(delta)) {
            setShoulderDistance(this.shoulderDistance + delta);
        }
        return this.shoulderDistance;
    }

    public synchronized void setShoulderOffset(double value) {
        double clamped = clampShoulderOffset(value);
        if (Double.compare(this.shoulderOffset, clamped) != 0) {
            this.shoulderOffset = clamped;
            save();
        }
    }

    public synchronized void setShoulderHeight(double value) {
        double clamped = clampShoulderHeight(value);
        if (Double.compare(this.shoulderHeight, clamped) != 0) {
            this.shoulderHeight = clamped;
            save();
        }
    }

    public synchronized void setMotionDir(String value) {
        String normalized = normalizeMotionDir(value);
        if (!this.motionDir.equals(normalized)) {
            this.motionDir = normalized;
            save();
        }
    }

    public synchronized void setHintMode(HintMode value) {
        if (value != null && this.hintMode != value) {
            this.hintMode = value;
            save();
        }
    }

    public synchronized HintMode cycleHintMode() {
        this.hintMode =
                switch (this.hintMode) {
                    case FULL -> HintMode.COMPACT;
                    case COMPACT -> HintMode.OFF;
                    case OFF -> HintMode.FULL;
                };
        save();
        return this.hintMode;
    }

    public synchronized void setAutoSwitchPerspective(boolean value) {
        if (this.autoSwitchPerspective != value) {
            this.autoSwitchPerspective = value;
            save();
        }
    }

    public synchronized void setShowInventoryStatsOverlay(boolean value) {
        if (this.showInventoryStatsOverlay != value) {
            this.showInventoryStatsOverlay = value;
            save();
        }
    }

    public synchronized boolean toggleInventoryStatsOverlay() {
        this.showInventoryStatsOverlay = !this.showInventoryStatsOverlay;
        save();
        return this.showInventoryStatsOverlay;
    }

    public synchronized void setVfxDensity(VfxDensity value) {
        if (value != null && this.vfxDensity != value) {
            this.vfxDensity = value;
            save();
        }
    }

    public synchronized VfxDensity cycleVfxDensity() {
        this.vfxDensity =
                switch (this.vfxDensity) {
                    case CLEAN -> VfxDensity.FULL;
                    case FULL -> VfxDensity.LOW;
                    case LOW -> VfxDensity.CLEAN;
                };
        save();
        return this.vfxDensity;
    }

    public synchronized void setShowVirtualOffhand(boolean value) {
        if (this.showVirtualOffhand != value) {
            this.showVirtualOffhand = value;
            save();
        }
    }

    public synchronized boolean toggleShowVirtualOffhand() {
        this.showVirtualOffhand = !this.showVirtualOffhand;
        save();
        return this.showVirtualOffhand;
    }

    public synchronized void setShowDamagePopups(boolean value) {
        if (this.showDamagePopups != value) {
            this.showDamagePopups = value;
            save();
        }
    }

    public synchronized boolean toggleShowDamagePopups() {
        this.showDamagePopups = !this.showDamagePopups;
        save();
        return this.showDamagePopups;
    }

    public synchronized void setShowRangeTelegraphs(boolean value) {
        if (this.showRangeTelegraphs != value) {
            this.showRangeTelegraphs = value;
            save();
        }
    }

    public synchronized boolean toggleShowRangeTelegraphs() {
        this.showRangeTelegraphs = !this.showRangeTelegraphs;
        save();
        return this.showRangeTelegraphs;
    }

    public synchronized void setShowJobAuras(boolean value) {
        if (this.showJobAuras != value) {
            this.showJobAuras = value;
            save();
        }
    }

    public synchronized boolean toggleShowJobAuras() {
        this.showJobAuras = !this.showJobAuras;
        save();
        return this.showJobAuras;
    }

    public synchronized void setShowReticleHud(boolean value) {
        if (this.showReticleHud != value) {
            this.showReticleHud = value;
            save();
        }
    }

    public synchronized boolean toggleShowReticleHud() {
        this.showReticleHud = !this.showReticleHud;
        save();
        return this.showReticleHud;
    }

    public synchronized void setCdReadyAudio(boolean value) {
        if (this.cdReadyAudio != value) {
            this.cdReadyAudio = value;
            save();
        }
    }

    public synchronized boolean toggleCdReadyAudio() {
        this.cdReadyAudio = !this.cdReadyAudio;
        save();
        return this.cdReadyAudio;
    }

    public synchronized void setPeerVfxDimming(boolean value) {
        if (this.peerVfxDimming != value) {
            this.peerVfxDimming = value;
            save();
        }
    }

    public synchronized boolean togglePeerVfxDimming() {
        this.peerVfxDimming = !this.peerVfxDimming;
        save();
        return this.peerVfxDimming;
    }

    public synchronized HudPartConfig hudLayout(HudPart part) {
        if (part == null) {
            return HudPart.SKILL_BAR.defaultConfig();
        }
        return hudLayouts.getOrDefault(part, part.defaultConfig());
    }

    public synchronized void setHudLayout(HudPart part, HudPartConfig config) {
        if (part == null || config == null) {
            return;
        }
        HudPartConfig previous = hudLayouts.get(part);
        if (!config.equals(previous)) {
            hudLayouts.put(part, config);
            save();
        }
    }

    public synchronized HudPartConfig stepHudScale(HudPart part, float delta) {
        if (part == null) {
            return HudPart.SKILL_BAR.defaultConfig();
        }
        HudPartConfig current = hudLayout(part);
        setHudLayout(part, current.withScale(CombatHudLayout.stepScale(current.scale(), delta)));
        return hudLayout(part);
    }

    public synchronized HudPartConfig stepHudOpacity(HudPart part, float delta) {
        if (part == null) {
            return HudPart.SKILL_BAR.defaultConfig();
        }
        HudPartConfig current = hudLayout(part);
        setHudLayout(part, current.withOpacity(CombatHudLayout.stepOpacity(current.opacity(), delta)));
        return hudLayout(part);
    }

    public synchronized JukeboxHudStyle jukeboxHudStyle() {
        return jukeboxHudStyle;
    }

    public synchronized boolean jukeboxHudShowCover() {
        return jukeboxHudShowCover;
    }

    public synchronized boolean jukeboxHudShowVisualizer() {
        return jukeboxHudShowVisualizer;
    }

    public synchronized boolean jukeboxHudCustomPosition() {
        return jukeboxHudCustomPosition;
    }

    public synchronized void setJukeboxHudStyle(JukeboxHudStyle style) {
        if (style != null && this.jukeboxHudStyle != style) {
            this.jukeboxHudStyle = style;
            save();
        }
    }

    public synchronized JukeboxHudStyle cycleJukeboxHudStyle() {
        this.jukeboxHudStyle = this.jukeboxHudStyle.next();
        save();
        return this.jukeboxHudStyle;
    }

    public synchronized void setJukeboxHudShowCover(boolean value) {
        if (this.jukeboxHudShowCover != value) {
            this.jukeboxHudShowCover = value;
            save();
        }
    }

    public synchronized boolean toggleJukeboxHudShowCover() {
        this.jukeboxHudShowCover = !this.jukeboxHudShowCover;
        save();
        return this.jukeboxHudShowCover;
    }

    public synchronized void setJukeboxHudShowVisualizer(boolean value) {
        if (this.jukeboxHudShowVisualizer != value) {
            this.jukeboxHudShowVisualizer = value;
            save();
        }
    }

    public synchronized boolean toggleJukeboxHudShowVisualizer() {
        this.jukeboxHudShowVisualizer = !this.jukeboxHudShowVisualizer;
        save();
        return this.jukeboxHudShowVisualizer;
    }

    public synchronized void setJukeboxHudCustomPosition(boolean value) {
        if (this.jukeboxHudCustomPosition != value) {
            this.jukeboxHudCustomPosition = value;
            save();
        }
    }

    public synchronized boolean toggleJukeboxHudCustomPosition() {
        this.jukeboxHudCustomPosition = !this.jukeboxHudCustomPosition;
        save();
        return this.jukeboxHudCustomPosition;
    }

    public synchronized void setJukeboxHudCustomPositionTransient(boolean value) {
        this.jukeboxHudCustomPosition = value;
    }

    public synchronized HudPartConfig setHudPosition(HudPart part, float xRatio, float yRatio) {
        if (part == null) {
            return HudPart.SKILL_BAR.defaultConfig();
        }
        HudPartConfig next = hudLayout(part).withPosition(xRatio, yRatio);
        boolean changed = !next.equals(hudLayouts.get(part));
        hudLayouts.put(part, next);
        if (part == HudPart.JUKEBOX_HUD && !this.jukeboxHudCustomPosition) {
            this.jukeboxHudCustomPosition = true;
            changed = true;
        }
        if (changed) {
            save();
        }
        return hudLayout(part);
    }

    public synchronized HudPartConfig setHudPositionTransient(
            HudPart part, float xRatio, float yRatio) {
        if (part == null) {
            return HudPart.SKILL_BAR.defaultConfig();
        }
        HudPartConfig next = hudLayout(part).withPosition(xRatio, yRatio);
        hudLayouts.put(part, next);
        if (part == HudPart.JUKEBOX_HUD) {
            this.jukeboxHudCustomPosition = true;
        }
        return next;
    }

    public synchronized void flush() {
        save();
    }

    public synchronized HudPartConfig alignHudX(HudPart part, float xRatio) {
        if (part == null) {
            return HudPart.SKILL_BAR.defaultConfig();
        }
        return setHudPosition(part, xRatio, hudLayout(part).yRatio());
    }

    public synchronized void resetHudPart(HudPart part) {
        if (part == null) {
            return;
        }
        boolean changed = !part.defaultConfig().equals(hudLayouts.get(part));
        hudLayouts.put(part, part.defaultConfig());
        if (part == HudPart.JUKEBOX_HUD) {
            changed |= resetJukeboxHudCustomizations();
        }
        if (changed) {
            save();
        }
    }

    public synchronized void resetAllHudLayouts() {
        boolean changed = false;
        for (HudPart part : HudPart.values()) {
            HudPartConfig def = part.defaultConfig();
            if (!def.equals(hudLayouts.get(part))) {
                hudLayouts.put(part, def);
                changed = true;
            }
        }
        changed |= resetJukeboxHudCustomizations();
        if (changed) {
            save();
        }
    }

    private boolean resetJukeboxHudCustomizations() {
        boolean changed = false;
        if (jukeboxHudStyle != JukeboxHudStyle.STONE_FULL) {
            jukeboxHudStyle = JukeboxHudStyle.STONE_FULL;
            changed = true;
        }
        if (!jukeboxHudShowCover) {
            jukeboxHudShowCover = true;
            changed = true;
        }
        if (!jukeboxHudShowVisualizer) {
            jukeboxHudShowVisualizer = true;
            changed = true;
        }
        if (jukeboxHudCustomPosition) {
            jukeboxHudCustomPosition = false;
            changed = true;
        }
        return changed;
    }

    public static int clampFov(int value) {
        if (value <= 0) {
            return 0;
        }
        return Math.max(MIN_CUSTOM_FOV, Math.min(MAX_CUSTOM_FOV, value));
    }

    public static double clampShoulderDistance(double value) {
        return clampDouble(value, DEFAULT_SHOULDER_DISTANCE, MIN_SHOULDER_DISTANCE, MAX_SHOULDER_DISTANCE);
    }

    public static double clampShoulderOffset(double value) {
        return clampDouble(value, DEFAULT_SHOULDER_OFFSET, MIN_SHOULDER_OFFSET, MAX_SHOULDER_OFFSET);
    }

    public static double clampShoulderHeight(double value) {
        return clampDouble(value, DEFAULT_SHOULDER_HEIGHT, MIN_SHOULDER_HEIGHT, MAX_SHOULDER_HEIGHT);
    }

    private static double clampDouble(double value, double fallback, double min, double max) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static int stepFov(int current, int delta) {
        int base = current <= 0 ? 70 : current;
        return clampFov(base + delta);
    }

    private void save() {
        if (file == null) {
            return;
        }
        try {
            writeFile();
        } catch (IOException ignored) {
            // Non-fatal persistence failure
        }
    }

    private void writeFile() throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        StringBuilder body = new StringBuilder();
        body.append("lifeFov=").append(lifeFov).append('\n')
                .append("combatFov=").append(combatFov).append('\n')
                .append("rememberCombatPerspective=").append(rememberCombatPerspective).append('\n')
                .append("lastCombatPerspective=").append(lastCombatPerspective.name()).append('\n')
                .append("shoulderSide=").append(shoulderSide.name()).append('\n')
                .append("shoulderDistance=").append(shoulderDistance).append('\n')
                .append("shoulderOffset=").append(shoulderOffset).append('\n')
                .append("shoulderHeight=").append(shoulderHeight).append('\n')
                .append("motionDir=").append(escapePropertyValue(motionDir)).append('\n')
                .append("hintMode=").append(hintMode.name()).append('\n')
                .append("autoSwitchPerspective=").append(autoSwitchPerspective).append('\n')
                .append("showInventoryStatsOverlay=").append(showInventoryStatsOverlay).append('\n')
                .append("vfxDensity=").append(vfxDensity.name()).append('\n')
                .append("showVirtualOffhand=").append(showVirtualOffhand).append('\n')
                .append("showDamagePopups=").append(showDamagePopups).append('\n')
                .append("showRangeTelegraphs=").append(showRangeTelegraphs).append('\n')
                .append("showJobAuras=").append(showJobAuras).append('\n')
                .append("showReticleHud=").append(showReticleHud).append('\n')
                .append("cdReadyAudio=").append(cdReadyAudio).append('\n')
                .append("peerVfxDimming=").append(peerVfxDimming).append('\n');
        body.append("jukeboxHudStyle=").append(jukeboxHudStyle.key()).append('\n')
                .append("jukeboxHudShowCover=").append(jukeboxHudShowCover).append('\n')
                .append("jukeboxHudShowVisualizer=").append(jukeboxHudShowVisualizer).append('\n')
                .append("jukeboxHudCustomPosition=").append(jukeboxHudCustomPosition).append('\n');
        for (HudPart part : HudPart.values()) {
            HudPartConfig cfg = hudLayout(part);
            String prefix = propertyPrefix(part);
            body.append(prefix).append("Scale=").append(cfg.scale()).append('\n')
                    .append(prefix).append("Opacity=").append(cfg.opacity()).append('\n')
                    .append(prefix).append("X=").append(cfg.xRatio()).append('\n')
                    .append(prefix).append("Y=").append(cfg.yRatio()).append('\n');
        }
        Files.writeString(file, body.toString(), StandardCharsets.UTF_8);
    }

    private static EnumMap<HudPart, HudPartConfig> createDefaultHudLayouts() {
        EnumMap<HudPart, HudPartConfig> defaults = new EnumMap<>(HudPart.class);
        for (HudPart part : HudPart.values()) {
            defaults.put(part, part.defaultConfig());
        }
        return defaults;
    }

    private static String propertyPrefix(HudPart part) {
        return switch (part) {
            case SKILL_BAR -> "hudSkillBar";
            case HINT_PANEL -> "hudHint";
            case DUMMY_PANEL -> "hudDummy";
            case JUKEBOX_HUD -> "hudJukebox";
            case RAID_HUD -> "hudRaidHud";
            case RAID_BANNER -> "hudRaidBanner";
            case PET_HUD -> "hudPet";
            case TARGET_BAR -> "hudTargetBar";
            case MINIMAP_HUD -> "hudMinimap";
            case MAP_NAV_HUD -> "hudMapNav";
            case LIFE_HUD -> "hudLifeHud";
        };
    }

    private static HudPartConfig parseHudPart(Properties p, HudPart part) {
        HudPartConfig def = part.defaultConfig();
        String prefix = propertyPrefix(part);
        float scale = parseClampedFloat(
                p.getProperty(prefix + "Scale"),
                def.scale(),
                CombatHudLayout.MIN_SCALE,
                CombatHudLayout.MAX_SCALE);
        float opacity = parseClampedFloat(
                p.getProperty(prefix + "Opacity"),
                def.opacity(),
                CombatHudLayout.MIN_OPACITY,
                CombatHudLayout.MAX_OPACITY);
        float xRatio = parseClampedFloat(p.getProperty(prefix + "X"), def.xRatio(), 0.0f, 1.0f);
        float yRatio = parseClampedFloat(p.getProperty(prefix + "Y"), def.yRatio(), 0.0f, 1.0f);
        return new HudPartConfig(scale, opacity, xRatio, yRatio);
    }

    private static float parseClampedFloat(String raw, float fallback, float min, float max) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            float parsed = Float.parseFloat(raw.trim());
            if (!Float.isFinite(parsed)) {
                return fallback;
            }
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static String escapePropertyValue(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        return raw.replace("\\", "\\\\").replace("\r", "").replace("\n", "");
    }

    private static String normalizeMotionDir(String raw) {
        return raw == null ? "" : raw.trim();
    }

    private static int parseFov(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return clampFov(Integer.parseInt(raw.trim()));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static double parseClampedDouble(String raw, double fallback, double min, double max) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return clampDouble(Double.parseDouble(raw.trim()), fallback, min, max);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static boolean parseBoolean(String raw, boolean fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(trimmed)) {
            return true;
        }
        if ("false".equals(trimmed)) {
            return false;
        }
        return fallback;
    }

    private static <E extends Enum<E>> E parseEnum(String raw, Class<E> type, E fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
