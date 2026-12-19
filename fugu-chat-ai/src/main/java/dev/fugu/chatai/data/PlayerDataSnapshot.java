package dev.fugu.chatai.data;

import dev.fugu.chatai.consent.ConsentPolicy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The asking player's projected data for one accepted request (design section 4.6,
 * additional-design section 2.1). Every section is {@link Section#available} or explicitly
 * unavailable; an unavailable/unknown value is never rendered as {@code 0}. This snapshot
 * holds no name, UUID, coordinates or free-form metadata, and conversation history/persona
 * are not part of it. The recent Life quest history section ({@code lifeHistory}, last 7
 * days) is local-only: {@link #formatForModel} projects it solely for
 * {@code LOCAL_VERIFIED} sends that need {@code LIFE_QUESTS}, never for external sends.
 */
public record PlayerDataSnapshot(
        String dayKey,
        long capturedAtMs,
        Section<Long> balanceMinor,
        Section<List<JobLevel>> lifeJobs,
        Section<LifeQuestSet> lifeQuests,
        Section<CombatSummary> combat,
        Section<JobLevel> combatHunter,
        Section<List<JobLevel>> jobsJobs,
        Section<RpgSummary> rpg,
        Section<AdvancementSummary> advancements,
        Section<FishingSummary> fishing,
        Section<CookingSummary> cooking,
        Section<RaidSummary> raid,
        Section<HuntSummary> hunt,
        Section<List<MaterialCount>> inventoryMaterials,
        Section<List<LifeHistoryEntry>> lifeHistory) {

    /**
     * Backward-compatible constructor without the life-history section (history unavailable).
     * Existing 15-argument call sites (records built before the history section existed)
     * keep compiling and simply carry no history.
     */
    public PlayerDataSnapshot(
            String dayKey,
            long capturedAtMs,
            Section<Long> balanceMinor,
            Section<List<JobLevel>> lifeJobs,
            Section<LifeQuestSet> lifeQuests,
            Section<CombatSummary> combat,
            Section<JobLevel> combatHunter,
            Section<List<JobLevel>> jobsJobs,
            Section<RpgSummary> rpg,
            Section<AdvancementSummary> advancements,
            Section<FishingSummary> fishing,
            Section<CookingSummary> cooking,
            Section<RaidSummary> raid,
            Section<HuntSummary> hunt,
            Section<List<MaterialCount>> inventoryMaterials) {
        this(
                dayKey,
                capturedAtMs,
                balanceMinor,
                lifeJobs,
                lifeQuests,
                combat,
                combatHunter,
                jobsJobs,
                rpg,
                advancements,
                fishing,
                cooking,
                raid,
                hunt,
                inventoryMaterials,
                Section.unavailable());
    }

    /** Availability wrapper: {@code value} is meaningful only when {@code available}. */
    public record Section<T>(boolean available, T value) {
        public static <T> Section<T> available(T value) {
            return new Section<>(true, value);
        }

        public static <T> Section<T> unavailable() {
            return new Section<>(false, null);
        }
    }

    public record JobLevel(String catalogName, long level, long xpInLevel, Long xpToNext) {}

    public enum LifeQuestStatus {
        ACTIVE,
        COMPLETED,
        CLAIMING,
        CLAIMED,
        UNKNOWN_PENDING,
        QUARANTINED,
        UNCONFIRMED
    }

    public record LifeQuestSlot(
            String jobCatalogName,
            String tierCatalogName,
            String templateCatalogName,
            long progress,
            long goal,
            long rewardMinor,
            long rewardXp,
            LifeQuestStatus status) {}

    /** Acceptance-day set (Tokyo 02:00). A quarantined whole set must never invite a claim. */
    public record LifeQuestSet(String dayKey, List<LifeQuestSlot> slots, boolean wholeSetQuarantined) {}

    /**
     * One past-day Life quest outcome for the local-only recent-history section
     * (additional-design section 2.1: date, job catalog name, template catalog name and
     * status only — no tier, progress or rewards).
     */
    public record LifeHistoryEntry(
            String dayKey,
            String jobCatalogName,
            String templateCatalogName,
            LifeQuestStatus status) {}

    public record CombatSummary(
            String jobCatalogName,
            Map<String, Long> jobXpByCatalogName,
            long combatXp,
            long lifeXp,
            long jobSp,
            long combatSp,
            long lifetimeSp,
            int unlockedSkillCount) {}

    public record RpgSummary(long lifetimeXp, long skillPoints, int unlockedAttackNodes) {}

    public record AdvancementSummary(int doneCount, List<String> titleCatalogNames) {}

    public record FishingSummary(
            int dexOwned,
            int dexTotal,
            Map<String, Integer> rarityCatalogCounts,
            double bestSizeCm,
            double bestWeightKg,
            int tournamentWins) {}

    public record CookingSummary(
            int dexOwned,
            int dexTotal,
            long profileXp,
            int chefRankLevel,
            int threeStarCooks,
            long feastGuestsServed) {}

    public record RaidSummary(
            long runsStarted,
            long extractions,
            long deaths,
            long bossKills,
            long totalLootCoins,
            long bestRunCoins,
            Long fastestClearMs) {}

    public record HuntSummary(long residueCollected, String catalogDetail) {}

    public record MaterialCount(String materialCatalogName, long amount) {}

    /** All-unavailable snapshot for an acceptance day; used when collection cannot run. */
    public static PlayerDataSnapshot empty(String dayKey, long capturedAtMs) {
        return new PlayerDataSnapshot(
                dayKey,
                capturedAtMs,
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable(),
                Section.unavailable());
    }

    /** Job-pool SP thresholds copied from FuguCombat {@code CombatXpCurve} (JOB_THRESHOLDS). */
    private static final long[] JOB_SP_THRESHOLDS = {
        150L, 450L, 900L, 1_600L, 2_600L, 4_000L, 6_000L, 8_500L, 11_500L, 15_000L
    };

    /** Mirrors {@code CombatXpCurve.jobPoolTotalSp}: base 5, +1 per threshold, +1 per 4000 past the last, cap 60. */
    static long jobPoolTotalSp(long jobXp) {
        long xp = Math.max(0L, jobXp);
        int sp = 5;
        for (long threshold : JOB_SP_THRESHOLDS) {
            if (xp >= threshold) {
                sp++;
            }
        }
        long tailStart = JOB_SP_THRESHOLDS[JOB_SP_THRESHOLDS.length - 1];
        if (xp > tailStart) {
            long extra = (xp - tailStart) / 4_000L;
            if (extra > 60L) {
                return 60L;
            }
            sp += (int) extra;
        }
        return Math.min(60, sp);
    }

    /** Typed allow-listed fields for this snapshot before scope filtering. L3 implements. */
    public List<FieldAllowList.AllowedField> allowedFields() {
        List<FieldAllowList.AllowedField> out = new ArrayList<>();
        if (balanceMinor != null && balanceMinor.available() && balanceMinor.value() != null) {
            add(out, ConsentPolicy.Category.BALANCE, "balance.minor",
                    TypedValue.ofLong(balanceMinor.value()));
        }
        if (lifeJobs != null && lifeJobs.available() && lifeJobs.value() != null) {
            List<JobLevel> jobs = lifeJobs.value();
            for (int i = 0; i < jobs.size(); i++) {
                JobLevel job = jobs.get(i);
                if (job == null) {
                    continue;
                }
                addCatalog(out, ConsentPolicy.Category.LIFE_JOBS, "lifejob." + i + ".name",
                        job.catalogName());
                add(out, ConsentPolicy.Category.LIFE_JOBS, "lifejob." + i + ".level",
                        TypedValue.ofLong(job.level()));
                add(out, ConsentPolicy.Category.LIFE_JOBS, "lifejob." + i + ".xp_in_level",
                        TypedValue.ofLong(job.xpInLevel()));
                if (job.xpToNext() != null) {
                    add(out, ConsentPolicy.Category.LIFE_JOBS, "lifejob." + i + ".xp_to_next",
                            TypedValue.ofLong(job.xpToNext()));
                }
            }
        }
        if (lifeQuests != null && lifeQuests.available() && lifeQuests.value() != null) {
            LifeQuestSet set = lifeQuests.value();
            addCatalog(out, ConsentPolicy.Category.LIFE_QUESTS, "lifequest.day_key",
                    set.dayKey() == null ? dayKey : set.dayKey());
            add(out, ConsentPolicy.Category.LIFE_QUESTS, "lifequest.whole_quarantined",
                    TypedValue.ofBoolean(set.wholeSetQuarantined()));
            List<LifeQuestSlot> slots = set.slots() == null ? List.of() : set.slots();
            for (int i = 0; i < slots.size() && i < 3; i++) {
                LifeQuestSlot slot = slots.get(i);
                if (slot == null) {
                    continue;
                }
                String prefix = "lifequest." + i + ".";
                addCatalog(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "job_name",
                        slot.jobCatalogName());
                addCatalog(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "tier_name",
                        slot.tierCatalogName());
                addCatalog(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "template_name",
                        slot.templateCatalogName());
                addCatalog(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "status",
                        slot.status() == null ? null : slot.status().name());
                add(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "progress",
                        TypedValue.ofLong(slot.progress()));
                add(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "goal",
                        TypedValue.ofLong(slot.goal()));
                add(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "reward_minor",
                        TypedValue.ofLong(slot.rewardMinor()));
                add(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "reward_xp",
                        TypedValue.ofLong(slot.rewardXp()));
            }
        }
        if (lifeHistory != null && lifeHistory.available() && lifeHistory.value() != null) {
            List<LifeHistoryEntry> entries = lifeHistory.value();
            for (int i = 0; i < entries.size(); i++) {
                LifeHistoryEntry entry = entries.get(i);
                if (entry == null) {
                    continue;
                }
                String prefix = "lifehistory." + i + ".";
                addCatalog(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "day_key",
                        entry.dayKey());
                addCatalog(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "job_name",
                        entry.jobCatalogName());
                addCatalog(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "template_name",
                        entry.templateCatalogName());
                addCatalog(out, ConsentPolicy.Category.LIFE_QUESTS, prefix + "status",
                        entry.status() == null ? null : entry.status().name());
            }
        }
        if (combat != null && combat.available() && combat.value() != null) {
            CombatSummary summary = combat.value();
            addCatalog(out, ConsentPolicy.Category.COMBAT, "combat.job_name",
                    summary.jobCatalogName());
            Map<String, Long> byJob = summary.jobXpByCatalogName() == null
                    ? Map.of()
                    : summary.jobXpByCatalogName();
            List<String> jobNames = new ArrayList<>(byJob.keySet());
            jobNames.sort(Comparator.nullsFirst(Comparator.naturalOrder()));
            int index = 0;
            for (String name : jobNames) {
                Long xp = byJob.get(name);
                if (xp == null) {
                    continue;
                }
                addCatalog(out, ConsentPolicy.Category.COMBAT, "combatjob." + index + ".name", name);
                add(out, ConsentPolicy.Category.COMBAT, "combatjob." + index + ".xp",
                        TypedValue.ofLong(xp));
                index++;
            }
            add(out, ConsentPolicy.Category.COMBAT, "combat.combat_xp",
                    TypedValue.ofLong(summary.combatXp()));
            add(out, ConsentPolicy.Category.COMBAT, "combat.life_xp",
                    TypedValue.ofLong(summary.lifeXp()));
            add(out, ConsentPolicy.Category.COMBAT, "combat.job_sp",
                    TypedValue.ofLong(summary.jobSp()));
            add(out, ConsentPolicy.Category.COMBAT, "combat.combat_sp",
                    TypedValue.ofLong(summary.combatSp()));
            add(out, ConsentPolicy.Category.COMBAT, "combat.lifetime_sp",
                    TypedValue.ofLong(summary.lifetimeSp()));
            add(out, ConsentPolicy.Category.COMBAT, "combat.unlocked_skills",
                    TypedValue.ofLong(summary.unlockedSkillCount()));
        }
        if (combatHunter != null && combatHunter.available() && combatHunter.value() != null) {
            JobLevel hunter = combatHunter.value();
            addCatalog(out, ConsentPolicy.Category.COMBAT, "combathunter.name",
                    hunter.catalogName());
            add(out, ConsentPolicy.Category.COMBAT, "combathunter.xp",
                    TypedValue.ofLong(hunter.xpInLevel()));
            add(out, ConsentPolicy.Category.COMBAT, "combathunter.sp",
                    TypedValue.ofLong(jobPoolTotalSp(hunter.xpInLevel())));
        }
        if (jobsJobs != null && jobsJobs.available() && jobsJobs.value() != null) {
            List<JobLevel> jobs = jobsJobs.value();
            for (int i = 0; i < jobs.size(); i++) {
                JobLevel job = jobs.get(i);
                if (job == null) {
                    continue;
                }
                String prefix = "jobs." + i + ".";
                addCatalog(out, ConsentPolicy.Category.JOBS, prefix + "name", job.catalogName());
                add(out, ConsentPolicy.Category.JOBS, prefix + "level",
                        TypedValue.ofLong(job.level()));
                add(out, ConsentPolicy.Category.JOBS, prefix + "xp",
                        TypedValue.ofLong(job.xpInLevel()));
                if (job.xpToNext() != null) {
                    add(out, ConsentPolicy.Category.JOBS, prefix + "xp_to_next",
                            TypedValue.ofLong(job.xpToNext()));
                    try {
                        add(out, ConsentPolicy.Category.JOBS, prefix + "max_xp",
                                TypedValue.ofLong(Math.addExact(job.xpInLevel(), job.xpToNext())));
                    } catch (ArithmeticException ignored) {
                        // Overflow: max is simply not emitted (rendered as unconfirmed).
                    }
                }
            }
        }
        if (rpg != null && rpg.available() && rpg.value() != null) {
            RpgSummary summary = rpg.value();
            add(out, ConsentPolicy.Category.RPG, "rpg.lifetime_xp",
                    TypedValue.ofLong(summary.lifetimeXp()));
            add(out, ConsentPolicy.Category.RPG, "rpg.skill_points",
                    TypedValue.ofLong(summary.skillPoints()));
            add(out, ConsentPolicy.Category.RPG, "rpg.unlocked_nodes",
                    TypedValue.ofLong(summary.unlockedAttackNodes()));
        }
        if (advancements != null && advancements.available() && advancements.value() != null) {
            AdvancementSummary summary = advancements.value();
            add(out, ConsentPolicy.Category.ADVANCEMENTS, "adv.done_count",
                    TypedValue.ofLong(summary.doneCount()));
            List<String> titles =
                    summary.titleCatalogNames() == null ? List.of() : summary.titleCatalogNames();
            int index = 0;
            for (String title : titles) {
                if (title != null) {
                    addCatalog(out, ConsentPolicy.Category.ADVANCEMENTS,
                            "adv.title." + index, title);
                    index++;
                }
            }
        }
        if (fishing != null && fishing.available() && fishing.value() != null) {
            FishingSummary summary = fishing.value();
            add(out, ConsentPolicy.Category.FISHING, "fishing.dex_owned",
                    TypedValue.ofLong(summary.dexOwned()));
            add(out, ConsentPolicy.Category.FISHING, "fishing.dex_total",
                    TypedValue.ofLong(summary.dexTotal()));
            add(out, ConsentPolicy.Category.FISHING, "fishing.tournament_wins",
                    TypedValue.ofLong(summary.tournamentWins()));
            addTenths(out, "fishing.best_size_x10", summary.bestSizeCm());
            addTenths(out, "fishing.best_weight_x10", summary.bestWeightKg());
            Map<String, Integer> rarities = summary.rarityCatalogCounts() == null
                    ? Map.of()
                    : summary.rarityCatalogCounts();
            List<String> names = new ArrayList<>(rarities.keySet());
            names.sort(Comparator.nullsFirst(Comparator.naturalOrder()));
            int index = 0;
            for (String name : names) {
                Integer count = rarities.get(name);
                if (count == null) {
                    continue;
                }
                addCatalog(out, ConsentPolicy.Category.FISHING,
                        "fishing.rarity." + index + ".name", name);
                add(out, ConsentPolicy.Category.FISHING,
                        "fishing.rarity." + index + ".count", TypedValue.ofLong(count));
                index++;
            }
        }
        if (cooking != null && cooking.available() && cooking.value() != null) {
            CookingSummary summary = cooking.value();
            add(out, ConsentPolicy.Category.COOKING, "cooking.dex_owned",
                    TypedValue.ofLong(summary.dexOwned()));
            add(out, ConsentPolicy.Category.COOKING, "cooking.dex_total",
                    TypedValue.ofLong(summary.dexTotal()));
            add(out, ConsentPolicy.Category.COOKING, "cooking.profile_xp",
                    TypedValue.ofLong(summary.profileXp()));
            add(out, ConsentPolicy.Category.COOKING, "cooking.chef_rank",
                    TypedValue.ofLong(summary.chefRankLevel()));
            add(out, ConsentPolicy.Category.COOKING, "cooking.three_star",
                    TypedValue.ofLong(summary.threeStarCooks()));
            add(out, ConsentPolicy.Category.COOKING, "cooking.feast_guests",
                    TypedValue.ofLong(summary.feastGuestsServed()));
        }
        if (raid != null && raid.available() && raid.value() != null) {
            RaidSummary summary = raid.value();
            add(out, ConsentPolicy.Category.RAID, "raid.runs_started",
                    TypedValue.ofLong(summary.runsStarted()));
            add(out, ConsentPolicy.Category.RAID, "raid.extractions",
                    TypedValue.ofLong(summary.extractions()));
            add(out, ConsentPolicy.Category.RAID, "raid.deaths",
                    TypedValue.ofLong(summary.deaths()));
            add(out, ConsentPolicy.Category.RAID, "raid.boss_kills",
                    TypedValue.ofLong(summary.bossKills()));
            add(out, ConsentPolicy.Category.RAID, "raid.total_loot_coins",
                    TypedValue.ofLong(summary.totalLootCoins()));
            add(out, ConsentPolicy.Category.RAID, "raid.best_run_coins",
                    TypedValue.ofLong(summary.bestRunCoins()));
            if (summary.fastestClearMs() != null) {
                add(out, ConsentPolicy.Category.RAID, "raid.fastest_clear_ms",
                        TypedValue.ofLong(summary.fastestClearMs()));
            }
        }
        if (hunt != null && hunt.available() && hunt.value() != null) {
            HuntSummary summary = hunt.value();
            add(out, ConsentPolicy.Category.HUNT, "hunt.residue_collected",
                    TypedValue.ofLong(summary.residueCollected()));
            addCatalog(out, ConsentPolicy.Category.HUNT, "hunt.detail", summary.catalogDetail());
        }
        if (inventoryMaterials != null && inventoryMaterials.available()
                && inventoryMaterials.value() != null) {
            List<MaterialCount> materials = inventoryMaterials.value();
            for (int i = 0; i < materials.size(); i++) {
                MaterialCount material = materials.get(i);
                if (material == null) {
                    continue;
                }
                addCatalog(out, ConsentPolicy.Category.INVENTORY,
                        "inventory." + i + ".material", material.materialCatalogName());
                add(out, ConsentPolicy.Category.INVENTORY, "inventory." + i + ".amount",
                        TypedValue.ofLong(material.amount()));
            }
        }
        return List.copyOf(out);
    }

    /** Model-facing text for one scope (at most {@link FieldAllowList#MAX_SNAPSHOT_CHARS}). */
    public String formatForModel(
            ConsentPolicy.Scope scope,
            Set<ConsentPolicy.Category> approvedExternalCategories,
            Set<ConsentPolicy.Category> neededCategories) {
        if (scope == null) {
            return "";
        }
        Set<ConsentPolicy.Category> needed =
                neededCategories == null ? Set.of() : neededCategories;
        Set<ConsentPolicy.Category> active;
        if (scope == ConsentPolicy.Scope.LOCAL_VERIFIED) {
            active = needed;
        } else {
            Set<ConsentPolicy.Category> approved =
                    approvedExternalCategories == null ? Set.of() : approvedExternalCategories;
            java.util.EnumSet<ConsentPolicy.Category> intersection =
                    java.util.EnumSet.noneOf(ConsentPolicy.Category.class);
            for (ConsentPolicy.Category category : needed) {
                if (category != null && approved.contains(category)) {
                    intersection.add(category);
                }
            }
            active = intersection;
        }
        if (active.isEmpty()) {
            return "";
        }
        List<FieldAllowList.AllowedField> filtered =
                FieldAllowList.filter(allowedFields(), scope, approvedExternalCategories, needed);
        Map<ConsentPolicy.Category, List<FieldAllowList.AllowedField>> byCategory =
                new EnumMap<>(ConsentPolicy.Category.class);
        for (FieldAllowList.AllowedField field : filtered) {
            byCategory.computeIfAbsent(field.category(), ignored -> new ArrayList<>()).add(field);
        }
        List<String> blocks = new ArrayList<>();
        for (ConsentPolicy.Category category : ConsentPolicy.Category.values()) {
            if (!active.contains(category)) {
                continue;
            }
            List<FieldAllowList.AllowedField> fields =
                    byCategory.getOrDefault(category, List.of());
            blocks.add(renderCategory(category, fields));
            if (category == ConsentPolicy.Category.LIFE_QUESTS
                    && scope == ConsentPolicy.Scope.LOCAL_VERIFIED) {
                // Recent Life history is local-only (like conversation history): it is
                // projected only here, never through the external category gate.
                blocks.add(renderHistory(fields));
            }
        }
        return joinTruncated(blocks);
    }

    private static void add(
            List<FieldAllowList.AllowedField> out,
            ConsentPolicy.Category category,
            String key,
            TypedValue value) {
        FieldAllowList.of(category, key, value).ifPresent(out::add);
    }

    private static void addCatalog(
            List<FieldAllowList.AllowedField> out,
            ConsentPolicy.Category category,
            String key,
            String text) {
        TypedValue.catalogText(text)
                .ifPresent(value -> add(out, category, key, value));
    }

    private static void addTenths(
            List<FieldAllowList.AllowedField> out, String key, double value) {
        if (!Double.isFinite(value) || value < 0.0d) {
            return;
        }
        double scaled = value * 10.0d;
        if (scaled > (double) Long.MAX_VALUE) {
            return;
        }
        add(out, ConsentPolicy.Category.FISHING, key, TypedValue.ofLong(Math.round(scaled)));
    }

    private String renderCategory(
            ConsentPolicy.Category category, List<FieldAllowList.AllowedField> fields) {
        Map<String, TypedValue> byKey = new LinkedHashMap<>();
        for (FieldAllowList.AllowedField field : fields) {
            byKey.put(field.key(), field.value());
        }
        return switch (category) {
            case BALANCE -> {
                if (!isAvailable(balanceMinor)) {
                    yield DataFormats.section("所持金", List.of(), false);
                }
                List<String> lines = new ArrayList<>();
                Long minor = intValue(byKey, "balance.minor");
                lines.add("・所持金（最小単位）: "
                        + (minor == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(minor)));
                yield DataFormats.section("所持金", lines, true);
            }
            case LIFE_JOBS -> {
                if (!isAvailable(lifeJobs)) {
                    yield DataFormats.section("生活職", List.of(), false);
                }
                List<String> lines = new ArrayList<>();
                for (int i = 0; ; i++) {
                    String prefix = "lifejob." + i + ".";
                    if (!byKey.containsKey(prefix + "level") && !byKey.containsKey(prefix + "name")) {
                        break;
                    }
                    String name = catalogValue(byKey, prefix + "name");
                    Long level = intValue(byKey, prefix + "level");
                    Long xp = intValue(byKey, prefix + "xp_in_level");
                    Long remaining = intValue(byKey, prefix + "xp_to_next");
                    String remainingText = remaining != null
                            ? DataFormats.formatInt(remaining)
                            : (level != null && level >= 100L
                                    ? "最大レベル"
                                    : DataFormats.UNCONFIRMED_TEXT);
                    lines.add("・" + (name == null ? "不明な職" : name)
                            + ": レベル" + (level == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(level))
                            + "、レベル内XP" + (xp == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(xp))
                            + "、次レベルまで残り" + remainingText);
                }
                yield DataFormats.section("生活職", lines, true);
            }
            case LIFE_QUESTS -> {
                if (!isAvailable(lifeQuests)) {
                    yield DataFormats.section("本日の依頼", List.of(), false);
                }
                String day = catalogValue(byKey, "lifequest.day_key");
                String heading = "本日の依頼（" + (day == null ? "日付未確認" : day) + "）";
                List<String> lines = new ArrayList<>();
                boolean anySlot = false;
                for (int slot = 0; slot < 3; slot++) {
                    String prefix = "lifequest." + slot + ".";
                    if (!byKey.containsKey(prefix + "status")
                            && !byKey.containsKey(prefix + "progress")) {
                        continue;
                    }
                    anySlot = true;
                    String jobName = orUnconfirmed(catalogValue(byKey, prefix + "job_name"));
                    String tierName = orUnconfirmed(catalogValue(byKey, prefix + "tier_name"));
                    String templateName = orUnconfirmed(catalogValue(byKey, prefix + "template_name"));
                    Long progress = intValue(byKey, prefix + "progress");
                    Long goal = intValue(byKey, prefix + "goal");
                    Long rewardMinor = intValue(byKey, prefix + "reward_minor");
                    Long rewardXp = intValue(byKey, prefix + "reward_xp");
                    String statusLabel = lifeQuestStatusLabel(catalogValue(byKey, prefix + "status"));
                    lines.add("・" + (slot + 1) + "枠目 " + jobName + "／" + tierName + "："
                            + templateName + " "
                            + (progress == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(progress))
                            + "/"
                            + (goal == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(goal))
                            + "（報酬 "
                            + (rewardMinor == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(rewardMinor))
                            + "・"
                            + (rewardXp == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(rewardXp))
                            + "XP）［" + statusLabel + "］");
                }
                if (!anySlot) {
                    lines.add("・" + DataFormats.UNCONFIRMED_TEXT);
                }
                TypedValue quarantined = byKey.get("lifequest.whole_quarantined");
                if (quarantined != null && quarantined.kind() == TypedValue.Kind.BOOLEAN
                        && quarantined.booleanValue()) {
                    lines.add("・依頼セット全体が隔離されています。再受取は勧めません。");
                }
                yield DataFormats.section(heading, lines, true);
            }
            case COMBAT -> renderCombat(byKey);
            case JOBS -> {
                if (!isAvailable(jobsJobs)) {
                    yield DataFormats.section("Jobsの職業", List.of(), false);
                }
                List<String> lines = new ArrayList<>();
                for (int i = 0; ; i++) {
                    String prefix = "jobs." + i + ".";
                    if (!byKey.containsKey(prefix + "level") && !byKey.containsKey(prefix + "name")) {
                        break;
                    }
                    String name = orUnconfirmed(catalogValue(byKey, prefix + "name"));
                    Long level = intValue(byKey, prefix + "level");
                    Long xp = intValue(byKey, prefix + "xp");
                    Long max = intValue(byKey, prefix + "max_xp");
                    Long remaining = intValue(byKey, prefix + "xp_to_next");
                    lines.add("・" + name
                            + ": レベル" + (level == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(level))
                            + "、現在XP" + (xp == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(xp))
                            + "、最大XP" + (max == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(max))
                            + "、次レベルまで残り"
                            + (remaining == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(remaining)));
                }
                if (lines.isEmpty()) {
                    lines.add("・参加中のジョブはありません");
                }
                yield DataFormats.section("Jobsの職業", lines, true);
            }
            case RPG -> {
                if (!isAvailable(rpg)) {
                    yield DataFormats.section("RPG", List.of(), false);
                }
                List<String> lines = new ArrayList<>();
                lines.add(intLine(byKey, "rpg.lifetime_xp", "生涯XP"));
                lines.add(intLine(byKey, "rpg.skill_points", "スキルポイント（残り）"));
                lines.add(intLine(byKey, "rpg.unlocked_nodes", "解放攻撃ノード数"));
                yield DataFormats.section("RPG", lines, true);
            }
            case ADVANCEMENTS -> {
                if (!isAvailable(advancements)) {
                    yield DataFormats.section("MC進捗", List.of(), false);
                }
                List<String> lines = new ArrayList<>();
                lines.add(intLine(byKey, "adv.done_count", "達成数"));
                List<String> titles = new ArrayList<>();
                List<Integer> titleIndexes = new ArrayList<>();
                for (String key : byKey.keySet()) {
                    if (key.startsWith("adv.title.")) {
                        try {
                            titleIndexes.add(Integer.parseInt(key.substring("adv.title.".length())));
                        } catch (NumberFormatException ignored) {
                            // Not a title field key; ignore.
                        }
                    }
                }
                titleIndexes.sort(Comparator.naturalOrder());
                for (Integer index : titleIndexes) {
                    String title = catalogValue(byKey, "adv.title." + index);
                    if (title != null) {
                        titles.add(title);
                    }
                }
                if (!titles.isEmpty()) {
                    lines.add("・代表タイトル: " + String.join("、", titles));
                }
                yield DataFormats.section("MC進捗", lines, true);
            }
            case FISHING -> {
                if (!isAvailable(fishing)) {
                    yield DataFormats.section("釣り", List.of(), false);
                }
                List<String> lines = new ArrayList<>();
                Long owned = intValue(byKey, "fishing.dex_owned");
                Long total = intValue(byKey, "fishing.dex_total");
                lines.add("・図鑑: " + (owned == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(owned))
                        + "/" + (total == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(total)));
                for (int i = 0; ; i++) {
                    String name = catalogValue(byKey, "fishing.rarity." + i + ".name");
                    Long count = intValue(byKey, "fishing.rarity." + i + ".count");
                    if (name == null && count == null) {
                        break;
                    }
                    lines.add("・" + orUnconfirmed(name) + ": "
                            + (count == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(count)));
                }
                Long sizeTenths = intValue(byKey, "fishing.best_size_x10");
                if (sizeTenths != null) {
                    lines.add("・最大サイズ: " + formatTenths(sizeTenths) + "cm");
                }
                Long weightTenths = intValue(byKey, "fishing.best_weight_x10");
                if (weightTenths != null) {
                    lines.add("・最大重量: " + formatTenths(weightTenths) + "kg");
                }
                lines.add(intLine(byKey, "fishing.tournament_wins", "大会入賞回数"));
                yield DataFormats.section("釣り", lines, true);
            }
            case COOKING -> {
                if (!isAvailable(cooking)) {
                    yield DataFormats.section("料理", List.of(), false);
                }
                List<String> lines = new ArrayList<>();
                Long owned = intValue(byKey, "cooking.dex_owned");
                Long total = intValue(byKey, "cooking.dex_total");
                lines.add("・図鑑: " + (owned == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(owned))
                        + "/" + (total == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(total)));
                lines.add(intLine(byKey, "cooking.profile_xp", "料理XP"));
                lines.add(intLine(byKey, "cooking.chef_rank", "シェフランク"));
                lines.add(intLine(byKey, "cooking.three_star", "3つ星回数"));
                lines.add(intLine(byKey, "cooking.feast_guests", "来客数"));
                yield DataFormats.section("料理", lines, true);
            }
            case RAID -> {
                if (!isAvailable(raid)) {
                    yield DataFormats.section("レイド", List.of(), false);
                }
                List<String> lines = new ArrayList<>();
                lines.add(intLine(byKey, "raid.runs_started", "出走回数"));
                lines.add(intLine(byKey, "raid.extractions", "生還回数"));
                lines.add(intLine(byKey, "raid.deaths", "死亡回数"));
                lines.add(intLine(byKey, "raid.boss_kills", "ボス討伐数"));
                lines.add(intLine(byKey, "raid.total_loot_coins", "総戦利品コイン"));
                lines.add(intLine(byKey, "raid.best_run_coins", "最高戦利品コイン"));
                Long fastest = intValue(byKey, "raid.fastest_clear_ms");
                if (fastest != null) {
                    lines.add("・最速クリア（ミリ秒）: " + DataFormats.formatInt(fastest));
                }
                yield DataFormats.section("レイド", lines, true);
            }
            case HUNT -> {
                if (!isAvailable(hunt)) {
                    yield DataFormats.section("ハント", List.of(), false);
                }
                List<String> lines = new ArrayList<>();
                lines.add(intLine(byKey, "hunt.residue_collected", "直近（当日+前日保持）の残滓受取記録数"));
                String detail = catalogValue(byKey, "hunt.detail");
                if (detail != null) {
                    lines.add("・" + detail);
                }
                yield DataFormats.section("ハント", lines, true);
            }
            case INVENTORY -> {
                if (!isAvailable(inventoryMaterials)) {
                    yield DataFormats.section("所持品の集計", List.of(), false);
                }
                List<String[]> rows = new ArrayList<>();
                for (int i = 0; ; i++) {
                    String material = catalogValue(byKey, "inventory." + i + ".material");
                    Long amount = intValue(byKey, "inventory." + i + ".amount");
                    if (material == null && amount == null) {
                        break;
                    }
                    rows.add(new String[]{
                        material == null ? DataFormats.UNCONFIRMED_TEXT : material,
                        amount == null ? "0" : Long.toString(amount)
                    });
                }
                rows.sort((a, b) -> {
                    long amountA = Long.parseLong(a[1]);
                    long amountB = Long.parseLong(b[1]);
                    int byAmount = Long.compare(amountB, amountA);
                    return byAmount != 0 ? byAmount : a[0].compareTo(b[0]);
                });
                List<String> lines = new ArrayList<>();
                for (String[] row : rows) {
                    lines.add("・" + row[0] + " ×" + DataFormats.formatInt(Long.parseLong(row[1])));
                }
                if (lines.isEmpty()) {
                    lines.add("・所持品はありません");
                }
                yield DataFormats.section("所持品の集計", lines, true);
            }
        };
    }

    /**
     * Local-only recent Life history block (last 7 days). Each line carries only the day,
     * job catalog name, template catalog name and status label. Fields arriving here have
     * already passed the typed projection gate including the local-only history rule.
     */
    private String renderHistory(List<FieldAllowList.AllowedField> fields) {
        String heading = "過去の依頼履歴（直近7日）";
        if (!isAvailable(lifeHistory)) {
            return DataFormats.section(heading, List.of(), false);
        }
        Map<String, TypedValue> byKey = new LinkedHashMap<>();
        for (FieldAllowList.AllowedField field : fields) {
            byKey.put(field.key(), field.value());
        }
        List<String> lines = new ArrayList<>();
        for (int i = 0; ; i++) {
            String prefix = "lifehistory." + i + ".";
            if (!byKey.containsKey(prefix + "day_key")
                    && !byKey.containsKey(prefix + "status")
                    && !byKey.containsKey(prefix + "job_name")) {
                break;
            }
            String day = orUnconfirmed(catalogValue(byKey, prefix + "day_key"));
            String jobName = orUnconfirmed(catalogValue(byKey, prefix + "job_name"));
            String templateName = orUnconfirmed(catalogValue(byKey, prefix + "template_name"));
            String statusLabel = lifeHistoryStatusLabel(catalogValue(byKey, prefix + "status"));
            lines.add("・" + day + " " + jobName + "／" + templateName + "［" + statusLabel + "］");
        }
        if (lines.isEmpty()) {
            lines.add("・直近7日の完了・受取履歴はありません");
        }
        return DataFormats.section(heading, lines, true);
    }

    private static String lifeHistoryStatusLabel(String status) {
        if (status == null) {
            return DataFormats.UNCONFIRMED_TEXT;
        }
        return switch (status) {
            case "COMPLETED" -> "完了（受取未完了）";
            case "CLAIMED" -> "受取済み";
            default -> DataFormats.UNCONFIRMED_TEXT;
        };
    }

    private String renderCombat(Map<String, TypedValue> byKey) {
        boolean combatAvailable = isAvailable(combat);
        boolean hunterAvailable = isAvailable(combatHunter);
        if (!combatAvailable && !hunterAvailable) {
            return DataFormats.section("戦闘職", List.of(), false);
        }
        List<String> lines = new ArrayList<>();
        if (combatAvailable) {
            String jobName = catalogValue(byKey, "combat.job_name");
            if (jobName != null) {
                lines.add("・現在の職: " + jobName);
            }
            for (int i = 0; ; i++) {
                String name = catalogValue(byKey, "combatjob." + i + ".name");
                Long xp = intValue(byKey, "combatjob." + i + ".xp");
                if (name == null && xp == null) {
                    break;
                }
                lines.add("・" + orUnconfirmed(name) + " XP: "
                        + (xp == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(xp)));
            }
            lines.add(intLine(byKey, "combat.combat_xp", "戦闘XP"));
            lines.add(intLine(byKey, "combat.life_xp", "生活XP"));
            lines.add(intLine(byKey, "combat.job_sp", "職SP（算出）"));
            lines.add(intLine(byKey, "combat.combat_sp", "戦闘SP（算出）"));
            lines.add(intLine(byKey, "combat.lifetime_sp", "生涯SP（算出）"));
            lines.add(intLine(byKey, "combat.unlocked_skills", "解放スキル数"));
        }
        if (hunterAvailable) {
            String hunterName = catalogValue(byKey, "combathunter.name");
            Long hunterXp = intValue(byKey, "combathunter.xp");
            Long hunterSp = intValue(byKey, "combathunter.sp");
            lines.add("・戦闘職" + (hunterName == null ? "ハンター" : hunterName)
                    + ": XP " + (hunterXp == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(hunterXp))
                    + "、算出SP " + (hunterSp == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(hunterSp))
                    + "、次レベルまで残り" + DataFormats.UNCONFIRMED_TEXT);
        } else {
            lines.add("・戦闘職ハンター: " + DataFormats.UNCONFIRMED_TEXT);
        }
        lines.add("・※戦闘職データは定期保存のため、最大20秒程度遅延する場合があります。");
        return DataFormats.section("戦闘職", lines, true);
    }

    private static boolean isAvailable(Section<?> section) {
        return section != null && section.available() && section.value() != null;
    }

    private static Long intValue(Map<String, TypedValue> byKey, String key) {
        TypedValue value = byKey.get(key);
        return value != null && value.kind() == TypedValue.Kind.INTEGER
                ? value.numericValue()
                : null;
    }

    private static String catalogValue(Map<String, TypedValue> byKey, String key) {
        TypedValue value = byKey.get(key);
        return value != null && value.kind() == TypedValue.Kind.CATALOG_TEXT
                ? value.textValue()
                : null;
    }

    private static String orUnconfirmed(String text) {
        return text == null || text.isBlank() ? DataFormats.UNCONFIRMED_TEXT : text;
    }

    private static String intLine(Map<String, TypedValue> byKey, String key, String label) {
        Long value = intValue(byKey, key);
        return "・" + label + ": "
                + (value == null ? DataFormats.UNCONFIRMED_TEXT : DataFormats.formatInt(value));
    }

    private static String lifeQuestStatusLabel(String status) {
        if (status == null) {
            return DataFormats.UNCONFIRMED_TEXT;
        }
        return switch (status) {
            case "ACTIVE" -> "進行中";
            case "COMPLETED" -> "完了（受取案内のみ）";
            case "CLAIMING" -> "受取処理中（案内のみ）";
            case "CLAIMED" -> "受取済み";
            case "UNKNOWN_PENDING" -> "確認中（案内のみ）";
            case "QUARANTINED" -> "隔離中（案内のみ）";
            default -> DataFormats.UNCONFIRMED_TEXT;
        };
    }

    private static String formatTenths(long tenths) {
        long sign = tenths < 0 ? -1L : 1L;
        long abs = Math.abs(tenths);
        return (sign < 0 ? "-" : "") + (abs / 10L) + "." + (abs % 10L);
    }

    private static String joinTruncated(List<String> blocks) {
        int max = FieldAllowList.MAX_SNAPSHOT_CHARS;
        StringBuilder out = new StringBuilder();
        for (String block : blocks) {
            if (block == null || block.isEmpty()) {
                continue;
            }
            int separator = out.length() == 0 ? 0 : 2;
            if (out.length() + separator + block.length() <= max) {
                if (separator == 2) {
                    out.append("\n\n");
                }
                out.append(block);
                continue;
            }
            int remaining = max - out.length() - separator;
            if (remaining < 40) {
                continue;
            }
            if (separator == 2) {
                out.append("\n\n");
            }
            out.append(truncateToFit(block, remaining));
            break;
        }
        return out.toString();
    }

    private static String truncateToFit(String text, int budget) {
        if (text.length() <= budget) {
            return text;
        }
        int end = Math.max(0, budget - 1);
        while (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }
}
