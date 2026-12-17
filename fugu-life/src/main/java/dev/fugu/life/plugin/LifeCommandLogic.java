package dev.fugu.life.plugin;

import java.util.List;
import java.util.Locale;
import dev.fugu.life.core.LifeWireCodec;

/**
 * Pure command parsing for Wave 3 Lane 4b (no Bukkit types): decides what
 * {@code /life}, {@code /life vfx}, {@code /life1} and {@code /life2} mean,
 * the fixed verification messages, and the fixed-offset FLV1 verification
 * coordinates. Real skill effects stay OFF (Wave 2 is not connected here).
 */
public final class LifeCommandLogic {

    public static final String UI_UNAVAILABLE_MESSAGE = "生活職カタログ未設定のため表示できません";
    public static final String VFX_UNAVAILABLE_MESSAGE =
            "FLV1 描画検証コマンドは verification-fixture=true の検証時のみ利用できます";
    public static final String PLAYER_ONLY_MESSAGE = "このコマンドはプレイヤーのみ使用できます";
    public static final String BUSY_MESSAGE =
            "生活職コマンドが混雑しています。しばらくしてから再試行してください";

    public static final int SONAR_TTL_MS = 15_000;
    public static final int WAND_TTL_MS = 5_000;
    public static final int VERIFICATION_JOB_ID = 0;

    public enum LifeAction {
        OPEN_UI,
        VFX_VERIFICATION,
        VFX_UNAVAILABLE
    }

    /** Parsed {@code /life1|2}: consent verification only when fixture is on and a target name is given. */
    public record SkillCommand(int slot, boolean consentVerification, String targetPlayerName) {
    }

    private LifeCommandLogic() {
    }

    public static LifeAction parseLifeArgs(String[] args, boolean verificationFixture) {
        if (args != null && args.length > 0 && "vfx".equalsIgnoreCase(args[0])) {
            return verificationFixture ? LifeAction.VFX_VERIFICATION : LifeAction.VFX_UNAVAILABLE;
        }
        return LifeAction.OPEN_UI;
    }

    /** Slot 1/2 for {@code life1}/{@code life2}, otherwise {@code -1}. */
    public static int slotForCommandName(String commandName) {
        if (commandName == null) {
            return -1;
        }
        return switch (commandName.toLowerCase(Locale.ROOT)) {
            case "life1" -> 1;
            case "life2" -> 2;
            default -> -1;
        };
    }

    public static SkillCommand parseSkillCommand(int slot, String[] args, boolean verificationFixture) {
        if (slot != 1 && slot != 2) {
            throw new IllegalArgumentException("skill slot must be 1 or 2: " + slot);
        }
        if (verificationFixture && args != null && args.length > 0
                && args[0] != null && !args[0].isBlank()) {
            return new SkillCommand(slot, true, args[0].trim());
        }
        return new SkillCommand(slot, false, null);
    }

    public static String skillPreparingMessage(int slot) {
        return "生活技スロット" + slot + "は準備中（Wave 2 接続前・実効果 OFF）";
    }

    /** Five fixed-offset sonar points around the executor (verification only, no effect). */
    public static List<LifeWireCodec.SonarPoint> verificationSonarPoints(int x, int y, int z) {
        return List.of(
                new LifeWireCodec.SonarPoint(x, y, z, 1),
                new LifeWireCodec.SonarPoint(x + 2, y, z, 1),
                new LifeWireCodec.SonarPoint(x - 2, y, z, 1),
                new LifeWireCodec.SonarPoint(x, y, z + 2, 2),
                new LifeWireCodec.SonarPoint(x, y, z - 2, 2));
    }

    /** Three fixed-offset wand ghost cells around the executor (verification only, no effect). */
    public static List<LifeWireCodec.WandCell> verificationWandCells(int x, int y, int z) {
        return List.of(
                new LifeWireCodec.WandCell(x, y, z, 0),
                new LifeWireCodec.WandCell(x + 1, y, z, 0),
                new LifeWireCodec.WandCell(x, y, z + 1, 0));
    }
}
