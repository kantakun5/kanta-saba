package dev.fugu.rpg.jobskill;

import java.util.Locale;
import java.util.Optional;

/** Job skills (D-052 base identities, 2026-08-18 daily-work retune). */
public enum JobSkillType {
    WOODCUTTER("Woodcutter", "一伐", "原木1本で木が倒れる（2分）", 180, 120),
    MINER("Miner", "鉱脈", "採掘加速＋鉱石の一括破壊（2分）", 180, 120),
    DIGGER("Digger", "地ならし", "土・砂・砂利の一括破壊（1分）", 120, 60),
    BUILDER("Builder", "速築", "置くと視線方向へ最大2個追加（2分）", 180, 120),
    FARMER("Farmer", "再生の種", "味方回復ゾーン＋作物が1段階育つ", 180, 0),
    FISHERMAN("Fisherman", "投網", "水面に網を投げて魚をまとめて獲る", 180, 0),
    HUNTER("Hunter", "威嚇", "敵の注目を自分へ＋短い軽減", 180, 0),
    EXPLORER("Explorer", "洞窟見え", "暗視＋近くの敵が発光（2分）", 180, 120),
    CRAFTER("Crafter", "応急", "自分に耐性", 180, 0),
    WEAPONSMITH("Weaponsmith", "砥ぎ", "次の3打だけ与ダメ増", 180, 0),
    ENCHANTER("Enchanter", "魔力の膜", "味方に吸収の膜", 180, 0),
    BREWER("Brewer", "調合の雨", "ランダムなバフポーションをばらまく", 180, 0),
    GENERIC("Generic", "応急（汎用）", "自分に耐性", 180, 0);

    private final String jobName;
    private final String displayJa;
    private final String summaryJa;
    private final int cooldownSec;
    private final int modeDurationSec;

    JobSkillType(String jobName, String displayJa, String summaryJa, int cooldownSec, int modeDurationSec) {
        this.jobName = jobName;
        this.displayJa = displayJa;
        this.summaryJa = summaryJa;
        this.cooldownSec = cooldownSec;
        this.modeDurationSec = modeDurationSec;
    }

    public String jobName() {
        return jobName;
    }

    public String displayJa() {
        return displayJa;
    }

    public String summaryJa() {
        return summaryJa;
    }

    public int cooldownSec() {
        return cooldownSec;
    }

    public int modeDurationSec() {
        return modeDurationSec;
    }

    public boolean timedMode() {
        return modeDurationSec > 0;
    }

    /** Gatherer daily modes that must not run during a hunt. */
    public boolean huntSwaps() {
        return this == WOODCUTTER || this == MINER || this == DIGGER || this == BUILDER;
    }

    public String displayJa(boolean hunt) {
        if (!hunt) {
            return displayJa;
        }
        return switch (this) {
            case WOODCUTTER -> "薙ぎ";
            case MINER -> "急所";
            case DIGGER -> "足元崩し";
            case BUILDER -> "支え";
            case HUNTER -> "囮";
            case BREWER -> "解毒";
            default -> displayJa;
        };
    }

    public String summaryJa(boolean hunt) {
        if (!hunt) {
            return summaryJa;
        }
        return switch (this) {
            case WOODCUTTER -> "予告円の中の眷属を払え。ブロックは出さない";
            case MINER -> "雄叫び／ビームの予告を消す。柱は出さない";
            case DIGGER -> "瞬移の着地予告を消す。地形は触らない";
            case BUILDER -> "地割れ／回転の打ち上げを ind。足場は出さない";
            case FARMER -> "円の中にゾーンを置いて踏みとどまれ";
            case FISHERMAN -> "眷属を一箇所へ寄せる。魚は出さない";
            case HUNTER -> "8秒、ボスの視線を自分へ";
            case EXPLORER -> "潜伏眷属を光らせる";
            case CRAFTER, GENERIC -> "次の着弾1発を個人で大きく減らす";
            case WEAPONSMITH -> "技の隙に次の5打を強化";
            case ENCHANTER -> "味方に吸収の膜";
            case BREWER -> "雄叫びの鈍足・弱体を消す";
        };
    }

    public int cooldownSec(boolean hunt) {
        if (!hunt) {
            return cooldownSec;
        }
        return switch (this) {
            case WOODCUTTER, FISHERMAN -> 25;
            case HUNTER -> 20;
            case EXPLORER -> 30;
            case MINER, DIGGER -> 50;
            case WEAPONSMITH -> 60;
            default -> 45;
        };
    }

    public String cooldownKey() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<JobSkillType> fromJobName(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String n = JobsMembership.normalize(raw);
        for (JobSkillType t : values()) {
            if (t == GENERIC) {
                continue;
            }
            if (JobsMembership.normalize(t.jobName).equals(n) || n.contains(JobsMembership.normalize(t.jobName))) {
                return Optional.of(t);
            }
        }
        return switch (n) {
            case "木こり", "woodcutter", "伐採" -> Optional.of(WOODCUTTER);
            case "鉱夫", "miner", "採掘" -> Optional.of(MINER);
            case "掘削", "digger", "土掘り" -> Optional.of(DIGGER);
            case "建築", "builder" -> Optional.of(BUILDER);
            case "農家", "farmer" -> Optional.of(FARMER);
            case "漁師", "fisherman", "釣り" -> Optional.of(FISHERMAN);
            case "狩人", "hunter", "ハンター" -> Optional.of(HUNTER);
            case "探検家", "explorer" -> Optional.of(EXPLORER);
            case "職人", "crafter", "クラフター" -> Optional.of(CRAFTER);
            case "武器鍛冶", "weaponsmith", "鍛冶" -> Optional.of(WEAPONSMITH);
            case "エンチャント", "enchanter" -> Optional.of(ENCHANTER);
            case "醸造", "brewer" -> Optional.of(BREWER);
            default -> Optional.empty();
        };
    }
}
