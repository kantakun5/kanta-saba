package dev.fugu.rpg.jobskill;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import org.bukkit.entity.Player;

public final class JobSkillService {
    private final EncounterGate encounter;
    private final JobsMembership jobs;
    private final JobSkillCooldownStore cooldown;
    private final JobSkillEffects effects;
    private final JobSkillBindStore binds;
    private volatile BiConsumer<Player, JobSkillType> huntHook;

    public JobSkillService(
            EncounterGate encounter,
            JobsMembership jobs,
            JobSkillCooldownStore cooldown,
            JobSkillEffects effects,
            JobSkillBindStore binds) {
        this.encounter = Objects.requireNonNull(encounter);
        this.jobs = Objects.requireNonNull(jobs);
        this.cooldown = Objects.requireNonNull(cooldown);
        this.effects = Objects.requireNonNull(effects);
        this.binds = Objects.requireNonNull(binds);
    }

    public EncounterGate encounter() {
        return encounter;
    }

    public JobsMembership jobs() {
        return jobs;
    }

    public JobSkillBindStore binds() {
        return binds;
    }

    public void setHuntHook(BiConsumer<Player, JobSkillType> huntHook) {
        this.huntHook = huntHook;
    }

    public UseResult use(Player caster, Player targetOrNull) {
        return use(caster, targetOrNull, null);
    }

    public UseResult useSlot(Player caster, int slot, Player targetOrNull) {
        if (slot != 1 && slot != 2) {
            return UseResult.fail("スロットは 1 か 2");
        }
        Optional<JobSkillType> bound = binds.get(caster.getUniqueId(), slot);
        JobSkillType skill =
                bound.orElseGet(() -> defaultForSlot(caster, slot));
        return use(caster, targetOrNull, skill);
    }

    public UseResult bind(Player caster, int slot, JobSkillType skill) {
        if (slot != 1 && slot != 2) {
            return UseResult.fail("スロットは 1 か 2");
        }
        List<JobSkillType> owned = listSkills(caster);
        if (!owned.contains(skill)) {
            return UseResult.fail("未加入の職スキル: " + skill.jobName());
        }
        binds.set(caster.getUniqueId(), slot, skill);
        return UseResult.okBind(slot, skill);
    }

    public UseResult use(Player caster, Player targetOrNull, JobSkillType preferred) {
        boolean hunt = encounter.isInEncounter(caster.getUniqueId());
        List<JobSkillType> owned = listSkills(caster);
        JobSkillType skill;
        if (preferred != null) {
            if (!owned.contains(preferred)) {
                return UseResult.fail("未加入の職スキル: " + preferred.jobName());
            }
            skill = preferred;
        } else if (owned.size() == 1) {
            skill = owned.get(0);
        } else {
            skill =
                    owned.stream()
                            .filter(s -> cooldown.ready(caster.getUniqueId(), s, hunt))
                            .findFirst()
                            .orElse(null);
            if (skill == null) {
                return UseResult.fail("全スキル CD 中 — /jobskill info または /js1 /js2");
            }
        }
        long rem = cooldown.remainingMs(caster.getUniqueId(), skill, hunt);
        if (rem > 0) {
            long sec = (rem + 999) / 1000;
            return UseResult.fail("クールダウン中: " + skill.displayJa(hunt) + " あと " + sec + "s");
        }
        effects.apply(caster, targetOrNull, skill, hunt);
        cooldown.markUsed(caster.getUniqueId(), skill, hunt);
        BiConsumer<Player, JobSkillType> hook = huntHook;
        if (hook != null) {
            hook.accept(caster, skill);
        }
        return UseResult.ok(skill, hunt);
    }

    public JobSkillType resolveSkill(Player caster) {
        Optional<JobSkillType> joined = jobs.resolveSkill(caster);
        return joined.orElse(JobSkillType.GENERIC);
    }

    public List<JobSkillType> listSkills(Player caster) {
        List<JobSkillType> all = jobs.resolveAllSkills(caster);
        if (all.isEmpty()) {
            return List.of(JobSkillType.GENERIC);
        }
        return all;
    }

    public long cooldownRemainingMs(Player caster, JobSkillType skill) {
        boolean hunt = encounter.isInEncounter(caster.getUniqueId());
        return cooldown.remainingMs(caster.getUniqueId(), skill, hunt);
    }

    public boolean huntActive(Player caster) {
        return encounter.isInEncounter(caster.getUniqueId());
    }

    private JobSkillType defaultForSlot(Player caster, int slot) {
        List<JobSkillType> owned = listSkills(caster);
        if (owned.isEmpty()) {
            return JobSkillType.GENERIC;
        }
        if (slot == 1) {
            return owned.get(0);
        }
        return owned.size() >= 2 ? owned.get(1) : owned.get(0);
    }

    public record UseResult(boolean ok, String message, JobSkillType skill) {
        public static UseResult ok(JobSkillType skill, boolean hunt) {
            String tag = hunt ? "ハント " : "";
            return new UseResult(true, "発動: " + tag + skill.displayJa(hunt) + "（" + skill.jobName() + "）", skill);
        }

        public static UseResult ok(JobSkillType skill) {
            return ok(skill, false);
        }

        public static UseResult okBind(int slot, JobSkillType skill) {
            return new UseResult(
                    true,
                    "スロット"
                            + slot
                            + " ← "
                            + skill.displayJa()
                            + "（"
                            + skill.jobName()
                            + "）— キーは設定→キー割り当てで変更可",
                    skill);
        }

        public static UseResult fail(String message) {
            return new UseResult(false, message, null);
        }
    }
}
