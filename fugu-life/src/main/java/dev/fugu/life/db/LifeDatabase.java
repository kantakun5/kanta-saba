package dev.fugu.life.db;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Sandbox SQLite persistence for Fugu Life (spec 3.2 / 3.9, B-245a-sandbox).
 *
 * <p>Owns the disposable-file connection, mandatory PRAGMAs, the complete 27-table DDL
 * (24 Life tables + 3 mock-authority tables), the 6 monotonicity/immutability triggers,
 * the {@code life_clock_state} watermark upsert ({@code ON CONFLICT DO UPDATE} only;
 * {@code INSERT OR REPLACE} is forbidden by contract) and monotonic boot-epoch allocation.
 * Only ever pointed at a caller-supplied disposable sandbox file by the sandbox code.
 */
public final class LifeDatabase implements AutoCloseable {

    /** Clock watermark row of {@code life_clock_state}. */
    public record ClockWatermark(long maxAcceptedAtMs, String maxDayKey) {
    }

    private static String uuidCheck(String col) {
        return "length(" + col + ")=36"
                + " AND substr(" + col + ",9,1)='-'"
                + " AND substr(" + col + ",14,1)='-'"
                + " AND substr(" + col + ",19,1)='-'"
                + " AND substr(" + col + ",24,1)='-'"
                + " AND replace(" + col + ",'-','') NOT GLOB '*[^0-9a-f]*'"
                + " AND length(replace(" + col + ",'-',''))=32";
    }

    private static String dayCheck(String col) {
        return "length(" + col + ")=10"
                + " AND " + col + " GLOB '[0-9][0-9][0-9][0-9]-[0-1][0-9]-[0-3][0-9]'"
                + " AND CAST(substr(" + col + ",6,2) AS INTEGER) BETWEEN 1 AND 12"
                + " AND CAST(substr(" + col + ",9,2) AS INTEGER) BETWEEN 1 AND 31";
    }

    private static String hex64Check(String col) {
        return "length(" + col + ")=64 AND " + col + " NOT GLOB '*[^0-9a-f]*'";
    }

    private static String intCheck(String col) {
        return "typeof(" + col + ")='integer'";
    }

    /** The 27 table names in creation order (parents before FK children). */
    public static final List<String> TABLE_NAMES = List.of(
            "life_profiles", "life_job_progress", "life_free_switch_usage",
            "life_daily_quest_sets", "life_daily_quests", "life_quest_claim_acceptances",
            "life_quest_bonus_reservations", "life_activity_parents",
            "life_activity_branch_reservations", "life_activity_branch_claims",
            "life_first_discovery_chunks", "life_pending_switches", "life_payout_outbox",
            "life_unsent_switch_blocks", "life_tx_phase_evidence", "life_request_journal",
            "life_clock_state", "life_boot_epochs", "life_consent_safety_revocations",
            "life_audit_log", "mock_fence_registry", "mock_ledger_entries", "mock_absent_proofs",
            "life_mastery_progress", "life_mastery_ledger", "life_weekly_trials",
            "life_mastery_collection");

    /** The 6 monotonicity / immutability trigger names (clock 3 + boot epochs 3). */
    public static final List<String> TRIGGER_NAMES = List.of(
            "trg_life_clock_no_regress", "trg_life_clock_no_delete", "trg_life_clock_no_regress_insert",
            "trg_life_boot_epochs_no_regress", "trg_life_boot_epochs_no_delete",
            "trg_life_boot_epochs_no_update");

    /** Complete schema: 27 CREATE TABLE statements and 6 CREATE TRIGGER statements. */
    public static final List<String> SCHEMA_STATEMENTS = buildSchema();

    private static List<String> buildSchema() {
        List<String> s = new ArrayList<>(33);
        // 1) life_profiles (spec 3.1)
        s.add("CREATE TABLE life_profiles("
                + "player_uuid TEXT NOT NULL PRIMARY KEY CHECK(" + uuidCheck("player_uuid") + "), "
                + "main_job_0 INTEGER NULL CHECK(main_job_0 IS NULL OR (typeof(main_job_0)='integer' AND main_job_0 BETWEEN 0 AND 6)), "
                + "main_job_1 INTEGER NULL CHECK(main_job_1 IS NULL OR (typeof(main_job_1)='integer' AND main_job_1 BETWEEN 0 AND 6)), "
                + "state_version INTEGER NOT NULL DEFAULT 0 CHECK(typeof(state_version)='integer' AND state_version>=0), "
                + "main_jobs_version INTEGER NOT NULL DEFAULT 0 CHECK(typeof(main_jobs_version)='integer' AND main_jobs_version>=0), "
                + "payout_carry_rem INTEGER NOT NULL DEFAULT 0 CHECK(typeof(payout_carry_rem)='integer' AND payout_carry_rem BETWEEN 0 AND 999999999999), "
                + "updated_at_ms INTEGER NOT NULL CHECK(typeof(updated_at_ms)='integer' AND updated_at_ms>=0), "
                + "CHECK(main_job_1 IS NULL OR (main_job_0 IS NOT NULL AND main_job_0 < main_job_1)))");
        // 2) life_job_progress (spec 3.1)
        s.add("CREATE TABLE life_job_progress("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6), "
                + "level INTEGER NOT NULL DEFAULT 1 CHECK(typeof(level)='integer' AND level BETWEEN 1 AND 100), "
                + "xp_in_level INTEGER NOT NULL DEFAULT 0 CHECK(typeof(xp_in_level)='integer' AND xp_in_level>=0), "
                + "total_xp INTEGER NOT NULL DEFAULT 0 CHECK(typeof(total_xp)='integer' AND total_xp>=0), "
                + "xp_carry_rem INTEGER NOT NULL DEFAULT 0 CHECK(typeof(xp_carry_rem)='integer' AND xp_carry_rem BETWEEN 0 AND 9999), "
                + "slot1_skill_ord INTEGER NOT NULL DEFAULT 0 CHECK(typeof(slot1_skill_ord)='integer' AND slot1_skill_ord IN (0,1)), "
                + "slot2_skill_ord INTEGER NOT NULL DEFAULT 0 CHECK(typeof(slot2_skill_ord)='integer' AND slot2_skill_ord IN (0,1)), "
                + "skill_assign_version INTEGER NOT NULL DEFAULT 0 CHECK(typeof(skill_assign_version)='integer' AND skill_assign_version>=0), "
                + "CHECK((level=100 AND xp_in_level=0 AND xp_carry_rem=0) OR (level<100)), "
                + "CHECK((level<25 AND slot1_skill_ord=0 AND slot2_skill_ord=0) OR (level>=25 AND slot1_skill_ord!=slot2_skill_ord)), "
                + "PRIMARY KEY (player_uuid, job_id), "
                + "FOREIGN KEY (player_uuid) REFERENCES life_profiles(player_uuid))");
        // 3) life_free_switch_usage (spec 3.1 S3 addendum)
        s.add("CREATE TABLE life_free_switch_usage("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "request_id TEXT NOT NULL CHECK(length(request_id)>0), "
                + "accepted_at_ms INTEGER NOT NULL CHECK(typeof(accepted_at_ms)='integer' AND accepted_at_ms>=0), "
                + "PRIMARY KEY (player_uuid, day_key))");
        // 4) life_daily_quest_sets (spec 3.2.3 S6)
        s.add("CREATE TABLE life_daily_quest_sets("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "quest_def_version INTEGER NOT NULL CHECK(typeof(quest_def_version)='integer' AND quest_def_version>=1), "
                + "catalog_fingerprint_sha256 TEXT NOT NULL CHECK(" + hex64Check("catalog_fingerprint_sha256") + "), "
                + "tax_policy_version TEXT NOT NULL CHECK(length(tax_policy_version)>0 AND tax_policy_version!='NONE'), "
                + "initial_main_job_0 INTEGER NULL CHECK(initial_main_job_0 IS NULL OR (typeof(initial_main_job_0)='integer' AND initial_main_job_0 BETWEEN 0 AND 6)), "
                + "initial_main_job_1 INTEGER NULL CHECK(initial_main_job_1 IS NULL OR (typeof(initial_main_job_1)='integer' AND initial_main_job_1 BETWEEN 0 AND 6)), "
                + "bonus_target_job INTEGER NOT NULL CHECK(typeof(bonus_target_job)='integer' AND bonus_target_job BETWEEN 0 AND 6), "
                + "reroll_used INTEGER NOT NULL DEFAULT 0 CHECK(typeof(reroll_used)='integer' AND reroll_used IN (0,1)), "
                + "rerolled_slot INTEGER NULL CHECK(rerolled_slot IS NULL OR (typeof(rerolled_slot)='integer' AND rerolled_slot IN (0,1,2))), "
                + "reroll_used_at_ms INTEGER NULL CHECK(reroll_used_at_ms IS NULL OR (typeof(reroll_used_at_ms)='integer' AND reroll_used_at_ms>=0)), "
                + "quarantined INTEGER NOT NULL DEFAULT 0 CHECK(typeof(quarantined)='integer' AND quarantined IN (0,1)), "
                + "CHECK(initial_main_job_1 IS NULL OR (initial_main_job_0 IS NOT NULL AND initial_main_job_1 IS NOT NULL AND initial_main_job_0 < initial_main_job_1)), "
                + "CHECK((reroll_used=0 AND rerolled_slot IS NULL AND reroll_used_at_ms IS NULL) OR (reroll_used=1 AND rerolled_slot IS NOT NULL AND rerolled_slot IN (0,1,2) AND reroll_used_at_ms IS NOT NULL)), "
                + "PRIMARY KEY (player_uuid, day_key))");
        // 5) life_daily_quests (spec 3.2.3 S6)
        s.add("CREATE TABLE life_daily_quests("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "slot INTEGER NOT NULL CHECK(typeof(slot)='integer' AND slot IN (0,1,2)), "
                + "tier INTEGER NOT NULL CHECK(typeof(tier)='integer' AND tier=slot), "
                + "job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6), "
                + "initial_template_id TEXT NOT NULL CHECK(length(initial_template_id) BETWEEN 1 AND 64 AND initial_template_id NOT GLOB '*[^a-z0-9_.-]*'), "
                + "template_id TEXT NOT NULL CHECK(length(template_id) BETWEEN 1 AND 64 AND template_id NOT GLOB '*[^a-z0-9_.-]*'), "
                + "goal INTEGER NOT NULL CHECK(typeof(goal)='integer' AND goal>=1), "
                + "progress INTEGER NOT NULL CHECK(typeof(progress)='integer' AND progress>=0 AND progress<=goal), "
                + "reward_minor INTEGER NOT NULL CHECK(typeof(reward_minor)='integer' AND reward_minor>=0), "
                + "reward_xp INTEGER NOT NULL CHECK(typeof(reward_xp)='integer' AND reward_xp>=0), "
                + "status INTEGER NOT NULL CHECK(typeof(status)='integer' AND status BETWEEN 0 AND 5), "
                + "quest_slot_version INTEGER NOT NULL DEFAULT 0 CHECK(typeof(quest_slot_version)='integer' AND quest_slot_version>=0), "
                + "PRIMARY KEY (player_uuid, day_key, slot), "
                + "FOREIGN KEY (player_uuid, day_key) REFERENCES life_daily_quest_sets(player_uuid, day_key))");
        // 6) life_quest_claim_acceptances (spec 3.2.3 N1, append-only)
        s.add("CREATE TABLE life_quest_claim_acceptances("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "slot INTEGER NOT NULL CHECK(typeof(slot)='integer' AND slot IN (0,1,2)), "
                + "quest_def_version INTEGER NOT NULL CHECK(typeof(quest_def_version)='integer' AND quest_def_version>=1), "
                + "template_id TEXT NOT NULL CHECK(length(template_id) BETWEEN 1 AND 64 AND template_id NOT GLOB '*[^a-z0-9_.-]*'), "
                + "quest_slot_version INTEGER NOT NULL CHECK(typeof(quest_slot_version)='integer' AND quest_slot_version>=0), "
                + "claim_request_id TEXT NOT NULL CHECK(length(claim_request_id)>0), "
                + "payout_business_id TEXT NOT NULL UNIQUE CHECK(length(payout_business_id)>0), "
                + "accepted_at_ms INTEGER NOT NULL CHECK(typeof(accepted_at_ms)='integer' AND accepted_at_ms>=0), "
                + "tax_policy_version TEXT NOT NULL CHECK(length(tax_policy_version)>0 AND tax_policy_version!='NONE'), "
                + "bonus_target_job INTEGER NOT NULL CHECK(typeof(bonus_target_job)='integer' AND bonus_target_job BETWEEN 0 AND 6), "
                + "PRIMARY KEY (player_uuid, day_key, slot), "
                + "FOREIGN KEY (player_uuid, day_key, slot) REFERENCES life_daily_quests(player_uuid, day_key, slot))");
        // 7) life_quest_bonus_reservations (spec 3.2.3 N1)
        s.add("CREATE TABLE life_quest_bonus_reservations("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "quest_def_version INTEGER NOT NULL CHECK(typeof(quest_def_version)='integer' AND quest_def_version>=1), "
                + "bonus_target_job INTEGER NOT NULL CHECK(typeof(bonus_target_job)='integer' AND bonus_target_job BETWEEN 0 AND 6), "
                + "bonus_business_id TEXT NOT NULL UNIQUE CHECK(length(bonus_business_id)>0), "
                + "tax_policy_version TEXT NOT NULL CHECK(length(tax_policy_version)>0 AND tax_policy_version!='NONE'), "
                + "reserved_at_ms INTEGER NOT NULL CHECK(typeof(reserved_at_ms)='integer' AND reserved_at_ms>=0), "
                + "trigger_slot INTEGER NOT NULL CHECK(typeof(trigger_slot)='integer' AND trigger_slot IN (0,1,2)), "
                + "status TEXT NOT NULL CHECK(status IN ('WAITING_SLOT_SETTLEMENT','OUTBOX_ENQUEUED','VOIDED')), "
                + "PRIMARY KEY (player_uuid, day_key), "
                + "FOREIGN KEY (player_uuid, day_key) REFERENCES life_daily_quest_sets(player_uuid, day_key))");
        // 8) life_activity_parents (spec 3.4 S4)
        s.add("CREATE TABLE life_activity_parents("
                + "canonical_parent_id TEXT NOT NULL PRIMARY KEY CHECK(length(canonical_parent_id) BETWEEN 1 AND 326), "
                + "source_id TEXT NOT NULL CHECK(length(source_id) BETWEEN 2 AND 24 AND source_id GLOB '[a-z]*' AND source_id NOT GLOB '*[^a-z0-9_-]*'), "
                + "operation_id TEXT NOT NULL CHECK(length(operation_id)>0), "
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6), "
                + "action_key TEXT NOT NULL CHECK(length(action_key)>0), "
                + "count INTEGER NOT NULL CHECK(typeof(count)='integer' AND count>=1), "
                + "evidence_version INTEGER NOT NULL CHECK(typeof(evidence_version)='integer' AND evidence_version>=1), "
                + "evidence_digest TEXT NOT NULL CHECK(" + hex64Check("evidence_digest") + "), "
                + "pricing_version INTEGER NOT NULL CHECK(typeof(pricing_version)='integer' AND pricing_version>=1), "
                + "lv_start INTEGER NOT NULL CHECK(typeof(lv_start)='integer' AND lv_start BETWEEN 1 AND 100), "
                + "main_bps INTEGER NOT NULL CHECK(typeof(main_bps)='integer' AND main_bps IN (10000,12000)), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "tax_policy_version TEXT NOT NULL CHECK(length(tax_policy_version)>0 AND tax_policy_version!='NONE'), "
                + "activity_seq INTEGER NOT NULL UNIQUE CHECK(typeof(activity_seq)='integer' AND activity_seq>=1), "
                + "accepted_at_ms INTEGER NOT NULL CHECK(typeof(accepted_at_ms)='integer' AND accepted_at_ms>=0), "
                + "frozen_eligible_branches_csv TEXT NOT NULL CHECK(length(frozen_eligible_branches_csv)>0), "
                + "parent_status TEXT NOT NULL CHECK(parent_status IN ('ACTIVE','QUARANTINED_CONFLICT','UNKNOWN_QUARANTINED')), "
                + "UNIQUE(source_id, operation_id))");
        // 9) life_activity_branch_reservations (spec 3.4 S4)
        s.add("CREATE TABLE life_activity_branch_reservations("
                + "canonical_parent_id TEXT NOT NULL CHECK(length(canonical_parent_id) BETWEEN 1 AND 326), "
                + "reward_branch TEXT NOT NULL CHECK(reward_branch IN ('BYPRODUCT','COIN_PAYOUT','JOB_XP','QUEST_PROGRESS','RUNE_XP')), "
                + "reserved_payout_minor INTEGER NOT NULL DEFAULT 0 CHECK(typeof(reserved_payout_minor)='integer' AND reserved_payout_minor>=0), "
                + "reserved_gained_xp INTEGER NOT NULL DEFAULT 0 CHECK(typeof(reserved_gained_xp)='integer' AND reserved_gained_xp>=0), "
                + "reserved_quest_items_json TEXT NOT NULL DEFAULT '[]' CHECK(length(reserved_quest_items_json)>0), "
                + "reserved_rune_xp INTEGER NOT NULL DEFAULT 0 CHECK(typeof(reserved_rune_xp)='integer' AND reserved_rune_xp>=0), "
                + "reserved_byproduct_key TEXT NULL CHECK(reserved_byproduct_key IS NULL OR length(reserved_byproduct_key)>0), "
                + "PRIMARY KEY (canonical_parent_id, reward_branch), "
                + "FOREIGN KEY (canonical_parent_id) REFERENCES life_activity_parents(canonical_parent_id))");
        // 10) life_activity_branch_claims (spec 3.4 S4)
        s.add("CREATE TABLE life_activity_branch_claims("
                + "canonical_parent_id TEXT NOT NULL CHECK(length(canonical_parent_id) BETWEEN 1 AND 326), "
                + "reward_branch TEXT NOT NULL CHECK(reward_branch IN ('BYPRODUCT','COIN_PAYOUT','JOB_XP','QUEST_PROGRESS','RUNE_XP')), "
                + "claim_source_id TEXT NOT NULL CHECK(length(claim_source_id) BETWEEN 2 AND 24 AND claim_source_id GLOB '[a-z]*' AND claim_source_id NOT GLOB '*[^a-z0-9_-]*'), "
                + "result_id TEXT NOT NULL CHECK(length(result_id)>0), "
                + "claimed_at_ms INTEGER NOT NULL CHECK(typeof(claimed_at_ms)='integer' AND claimed_at_ms>=0), "
                + "PRIMARY KEY (canonical_parent_id, reward_branch), "
                + "FOREIGN KEY (canonical_parent_id, reward_branch) REFERENCES life_activity_branch_reservations(canonical_parent_id, reward_branch))");
        // 11) life_first_discovery_chunks (spec 3.9 P1-09)
        s.add("CREATE TABLE life_first_discovery_chunks("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "world_uuid TEXT NOT NULL CHECK(" + uuidCheck("world_uuid") + "), "
                + "chunk_x INTEGER NOT NULL CHECK(typeof(chunk_x)='integer'), "
                + "chunk_z INTEGER NOT NULL CHECK(typeof(chunk_z)='integer'), "
                + "canonical_parent_id TEXT NOT NULL CHECK(length(canonical_parent_id) BETWEEN 1 AND 326), "
                + "discovered_at_ms INTEGER NOT NULL CHECK(typeof(discovered_at_ms)='integer' AND discovered_at_ms>=0), "
                + "PRIMARY KEY (player_uuid, world_uuid, chunk_x, chunk_z), "
                + "FOREIGN KEY (canonical_parent_id) REFERENCES life_activity_parents(canonical_parent_id))");
        // 12) life_pending_switches (spec 3.2.4)
        s.add("CREATE TABLE life_pending_switches("
                + "business_id TEXT NOT NULL PRIMARY KEY CHECK(length(business_id)>0), "
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "switch_seq INTEGER NOT NULL UNIQUE CHECK(typeof(switch_seq)='integer' AND switch_seq>=1), "
                + "idempotency_key TEXT NOT NULL UNIQUE CHECK(length(idempotency_key)>0), "
                + "target_main_jobs_csv TEXT NOT NULL CHECK(target_main_jobs_csv='' OR target_main_jobs_csv GLOB '[0-6]' OR (length(target_main_jobs_csv)=3 AND target_main_jobs_csv GLOB '[0-6],[0-6]' AND substr(target_main_jobs_csv,1,1) < substr(target_main_jobs_csv,3,1))), "
                + "quote_day_key TEXT NOT NULL CHECK(" + dayCheck("quote_day_key") + "), "
                + "quote_boot_epoch INTEGER NOT NULL CHECK(typeof(quote_boot_epoch)='integer' AND quote_boot_epoch>=1), "
                + "accepted_at_ms INTEGER NOT NULL CHECK(typeof(accepted_at_ms)='integer' AND accepted_at_ms>=0), "
                + "expires_at_ms INTEGER NOT NULL CHECK(typeof(expires_at_ms)='integer' AND expires_at_ms>accepted_at_ms), "
                + "expired_observed_at_ms INTEGER NULL CHECK(expired_observed_at_ms IS NULL OR (typeof(expired_observed_at_ms)='integer' AND expired_observed_at_ms>=0)), "
                + "quoted_minor INTEGER NOT NULL CHECK(typeof(quoted_minor)='integer' AND quoted_minor>0), "
                + "tax_policy_version TEXT NOT NULL CHECK(tax_policy_version='NONE'), "
                + "deployment_id TEXT NOT NULL CHECK(length(deployment_id)>0), "
                + "control_epoch INTEGER NOT NULL CHECK(typeof(control_epoch)='integer' AND control_epoch>=1), "
                + "origin_state_version INTEGER NOT NULL CHECK(typeof(origin_state_version)='integer' AND origin_state_version>=0), "
                + "expected_main_jobs_version INTEGER NOT NULL CHECK(typeof(expected_main_jobs_version)='integer' AND expected_main_jobs_version>=0), "
                + "committed_prev_main_jobs_version INTEGER NULL CHECK(committed_prev_main_jobs_version IS NULL OR (typeof(committed_prev_main_jobs_version)='integer' AND committed_prev_main_jobs_version>=0)), "
                + "committed_post_main_jobs_version INTEGER NULL CHECK(committed_post_main_jobs_version IS NULL OR (typeof(committed_post_main_jobs_version)='integer' AND committed_post_main_jobs_version>=1)), "
                + "amount_set_hash TEXT NOT NULL CHECK(" + hex64Check("amount_set_hash") + "), "
                + "fingerprint_sha256 TEXT NOT NULL CHECK(" + hex64Check("fingerprint_sha256") + "), "
                + "status TEXT NOT NULL CHECK(status IN ('PENDING_SEND','EXPIRED_PENDING_CANCEL','IN_FLIGHT','UNKNOWN_PENDING','CONFIRMED','CANCELLED_NEVER_DISPATCHED','CANCELLED_PROVEN_UNCHARGED','UNPROVABLE_QUARANTINED')), "
                + "attempt_no INTEGER NOT NULL DEFAULT 0 CHECK(typeof(attempt_no)='integer' AND attempt_no>=0), "
                + "attempt_count INTEGER NOT NULL DEFAULT 0 CHECK(typeof(attempt_count)='integer' AND attempt_count>=0 AND attempt_no=attempt_count), "
                + "fence_epoch INTEGER NOT NULL DEFAULT 0 CHECK(typeof(fence_epoch)='integer' AND fence_epoch>=0), "
                + "in_flight_recorded_at_ms INTEGER NULL CHECK(in_flight_recorded_at_ms IS NULL OR (typeof(in_flight_recorded_at_ms)='integer' AND in_flight_recorded_at_ms>=0)), "
                + "dispatched_at_ms INTEGER NULL CHECK(dispatched_at_ms IS NULL OR (typeof(dispatched_at_ms)='integer' AND dispatched_at_ms>=0)), "
                + "CHECK((status='CONFIRMED' AND committed_prev_main_jobs_version IS NOT NULL AND committed_post_main_jobs_version IS NOT NULL AND committed_prev_main_jobs_version=expected_main_jobs_version AND committed_post_main_jobs_version=committed_prev_main_jobs_version+1) OR (status!='CONFIRMED' AND committed_prev_main_jobs_version IS NULL AND committed_post_main_jobs_version IS NULL)), "
                + "CHECK((status='PENDING_SEND' AND expired_observed_at_ms IS NULL AND attempt_no=0 AND attempt_count=0 AND fence_epoch=0 AND in_flight_recorded_at_ms IS NULL AND dispatched_at_ms IS NULL) "
                + "OR (status='EXPIRED_PENDING_CANCEL' AND expired_observed_at_ms IS NOT NULL AND attempt_no=0 AND attempt_count=0 AND fence_epoch=0 AND in_flight_recorded_at_ms IS NULL AND dispatched_at_ms IS NULL) "
                + "OR (status='CANCELLED_NEVER_DISPATCHED' AND attempt_no=0 AND attempt_count=0 AND fence_epoch=0 AND in_flight_recorded_at_ms IS NULL AND dispatched_at_ms IS NULL) "
                + "OR (status IN ('IN_FLIGHT','UNKNOWN_PENDING','CONFIRMED','CANCELLED_PROVEN_UNCHARGED','UNPROVABLE_QUARANTINED') AND expired_observed_at_ms IS NULL AND attempt_no>=1 AND attempt_count>=1 AND fence_epoch>=1 AND in_flight_recorded_at_ms IS NOT NULL)))");
        // 13) life_payout_outbox (spec 3.2.4)
        s.add("CREATE TABLE life_payout_outbox("
                + "business_id TEXT NOT NULL PRIMARY KEY CHECK(length(business_id)>0), "
                + "payout_kind TEXT NOT NULL CHECK(payout_kind IN ('LIFE_PAY','LIFE_QUEST','LIFE_QUEST_BONUS','LIFE_MILESTONE')), "
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "source_event_id TEXT NOT NULL CHECK(length(source_event_id)>0), "
                + "idempotency_key TEXT NOT NULL UNIQUE CHECK(length(idempotency_key)>0), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "accepted_at_ms INTEGER NOT NULL CHECK(typeof(accepted_at_ms)='integer' AND accepted_at_ms>=0), "
                + "tax_policy_version TEXT NOT NULL CHECK(length(tax_policy_version)>0 AND tax_policy_version!='NONE'), "
                + "deployment_id TEXT NOT NULL CHECK(length(deployment_id)>0), "
                + "control_epoch INTEGER NOT NULL CHECK(typeof(control_epoch)='integer' AND control_epoch>=1), "
                + "origin_state_version INTEGER NOT NULL CHECK(typeof(origin_state_version)='integer' AND origin_state_version>=0), "
                + "gross_minor INTEGER NOT NULL CHECK(typeof(gross_minor)='integer' AND gross_minor>0), "
                + "net_minor INTEGER NOT NULL CHECK(typeof(net_minor)='integer' AND net_minor>=0), "
                + "tax_delta_minor INTEGER NOT NULL CHECK(typeof(tax_delta_minor)='integer' AND tax_delta_minor>=0), "
                + "treasury_minor INTEGER NOT NULL CHECK(typeof(treasury_minor)='integer' AND treasury_minor>=0), "
                + "burn_minor INTEGER NOT NULL CHECK(typeof(burn_minor)='integer' AND burn_minor>=0), "
                + "amount_set_hash TEXT NOT NULL CHECK(" + hex64Check("amount_set_hash") + "), "
                + "fingerprint_sha256 TEXT NOT NULL CHECK(" + hex64Check("fingerprint_sha256") + "), "
                + "status TEXT NOT NULL CHECK(status IN ('PENDING_SEND','IN_FLIGHT','UNKNOWN_PENDING','CONFIRMED','UNPROVABLE_QUARANTINED')), "
                + "attempt_no INTEGER NOT NULL DEFAULT 0 CHECK(typeof(attempt_no)='integer' AND attempt_no>=0), "
                + "attempt_count INTEGER NOT NULL DEFAULT 0 CHECK(typeof(attempt_count)='integer' AND attempt_count>=0 AND attempt_no=attempt_count), "
                + "fence_epoch INTEGER NOT NULL DEFAULT 0 CHECK(typeof(fence_epoch)='integer' AND fence_epoch>=0), "
                + "in_flight_recorded_at_ms INTEGER NULL CHECK(in_flight_recorded_at_ms IS NULL OR (typeof(in_flight_recorded_at_ms)='integer' AND in_flight_recorded_at_ms>=0)), "
                + "dispatched_at_ms INTEGER NULL CHECK(dispatched_at_ms IS NULL OR (typeof(dispatched_at_ms)='integer' AND dispatched_at_ms>=0)), "
                + "CHECK(gross_minor=net_minor+treasury_minor+burn_minor AND tax_delta_minor=treasury_minor+burn_minor), "
                + "CHECK((status='PENDING_SEND' AND attempt_no=0 AND attempt_count=0 AND fence_epoch=0 AND in_flight_recorded_at_ms IS NULL AND dispatched_at_ms IS NULL) "
                + "OR (status IN ('IN_FLIGHT','UNKNOWN_PENDING','CONFIRMED','UNPROVABLE_QUARANTINED') AND attempt_no>=1 AND attempt_count>=1 AND fence_epoch>=1 AND in_flight_recorded_at_ms IS NOT NULL)))");
        // 14) life_unsent_switch_blocks (spec 3.2.4 V6-3)
        s.add("CREATE TABLE life_unsent_switch_blocks("
                + "business_id TEXT NOT NULL PRIMARY KEY CHECK(length(business_id)>0), "
                + "quote_boot_epoch INTEGER NOT NULL CHECK(typeof(quote_boot_epoch)='integer' AND quote_boot_epoch>=1), "
                + "block_reason TEXT NOT NULL CHECK(block_reason IN ('EXPIRY_OBSERVATION_UNPERSISTED','ATTEMPT0_OUTCOME_UNKNOWN','BOOT_EPOCH_MISMATCH')), "
                + "recorded_at_diag_ms INTEGER NOT NULL CHECK(typeof(recorded_at_diag_ms)='integer' AND recorded_at_diag_ms>=0), "
                + "FOREIGN KEY (business_id) REFERENCES life_pending_switches(business_id))");
        // 15) life_tx_phase_evidence (spec 3.2.1 S3 addendum 2 / V6-4, append-only)
        s.add("CREATE TABLE life_tx_phase_evidence("
                + "business_id TEXT NOT NULL CHECK(length(business_id)>0), "
                + "tx_attempt_token TEXT NOT NULL CHECK(length(tx_attempt_token)=36 AND substr(tx_attempt_token,9,1)='-' AND substr(tx_attempt_token,14,1)='-' AND substr(tx_attempt_token,19,1)='-' AND substr(tx_attempt_token,24,1)='-' AND substr(tx_attempt_token,15,1)='4' AND substr(tx_attempt_token,20,1) IN ('8','9','a','b') AND replace(tx_attempt_token,'-','') NOT GLOB '*[^0-9a-f]*' AND length(replace(tx_attempt_token,'-',''))=32), "
                + "phase TEXT NOT NULL CHECK(phase IN ('B2_DISPATCH_RIGHT','B2_UNSENT_EXPIRE','B2_UNSENT_CANCEL','B3_MOCK_COMMIT','B3_MOCK_EXPIRE','B4_FENCE_RETRY','B4_FENCE_CANCEL','B4_QUARANTINE','B5_LOCAL_APPLY')), "
                + "attempt_no INTEGER NOT NULL CHECK(typeof(attempt_no)='integer' AND attempt_no>=0), "
                + "fence_epoch INTEGER NOT NULL CHECK(typeof(fence_epoch)='integer' AND fence_epoch>=0), "
                + "prev_status TEXT NOT NULL CHECK(length(prev_status)>0), "
                + "post_status TEXT NOT NULL CHECK(length(post_status)>0), "
                + "prev_state_version INTEGER NULL CHECK(prev_state_version IS NULL OR (typeof(prev_state_version)='integer' AND prev_state_version>=0)), "
                + "post_state_version INTEGER NULL CHECK(post_state_version IS NULL OR (typeof(post_state_version)='integer' AND post_state_version>=0)), "
                + "recorded_at_diag_ms INTEGER NOT NULL CHECK(typeof(recorded_at_diag_ms)='integer' AND recorded_at_diag_ms>=0), "
                + "CHECK((prev_state_version IS NULL AND post_state_version IS NULL) OR (prev_state_version IS NOT NULL AND post_state_version IS NOT NULL AND post_state_version>=prev_state_version)), "
                + "CHECK((phase IN ('B2_UNSENT_EXPIRE','B2_UNSENT_CANCEL') AND attempt_no=0 AND fence_epoch=0) OR (phase NOT IN ('B2_UNSENT_EXPIRE','B2_UNSENT_CANCEL') AND attempt_no>=1 AND fence_epoch>=1)), "
                + "PRIMARY KEY (business_id, tx_attempt_token), "
                + "UNIQUE (business_id, phase, attempt_no, fence_epoch))");
        // 16) life_request_journal (spec 3.2.1 S3, append-only)
        s.add("CREATE TABLE life_request_journal("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "request_id TEXT NOT NULL CHECK(length(request_id)>0), "
                + "request_kind TEXT NOT NULL CHECK(length(request_kind)>0), "
                + "tx_attempt_token TEXT NOT NULL CHECK(length(tx_attempt_token)=36 AND substr(tx_attempt_token,9,1)='-' AND substr(tx_attempt_token,14,1)='-' AND substr(tx_attempt_token,19,1)='-' AND substr(tx_attempt_token,24,1)='-' AND substr(tx_attempt_token,15,1)='4' AND substr(tx_attempt_token,20,1) IN ('8','9','a','b') AND replace(tx_attempt_token,'-','') NOT GLOB '*[^0-9a-f]*' AND length(replace(tx_attempt_token,'-',''))=32), "
                + "request_fingerprint_sha256 TEXT NOT NULL CHECK(" + hex64Check("request_fingerprint_sha256") + "), "
                + "prev_state_version INTEGER NULL CHECK(prev_state_version IS NULL OR (typeof(prev_state_version)='integer' AND prev_state_version>=0)), "
                + "post_state_version INTEGER NULL CHECK(post_state_version IS NULL OR (typeof(post_state_version)='integer' AND post_state_version>=0)), "
                + "accepted_at_ms INTEGER NOT NULL CHECK(typeof(accepted_at_ms)='integer' AND accepted_at_ms>=0), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "result_status TEXT NOT NULL CHECK(length(result_status)>0), "
                + "result_payload_json TEXT NOT NULL CHECK(length(result_payload_json)>0), "
                + "CHECK((prev_state_version IS NULL AND post_state_version IS NULL) OR (prev_state_version IS NOT NULL AND post_state_version IS NOT NULL AND post_state_version>=prev_state_version)), "
                + "PRIMARY KEY (player_uuid, request_id))");
        // 17) life_clock_state (spec 3.2.1 S3 addendum 1, WITHOUT ROWID)
        s.add("CREATE TABLE life_clock_state("
                + "singleton_id INTEGER NOT NULL PRIMARY KEY CHECK(typeof(singleton_id)='integer' AND singleton_id=1), "
                + "max_accepted_at_ms INTEGER NOT NULL CHECK(typeof(max_accepted_at_ms)='integer' AND max_accepted_at_ms>=0), "
                + "max_day_key TEXT NOT NULL CHECK(" + dayCheck("max_day_key") + ")) WITHOUT ROWID");
        // 18) life_boot_epochs (spec 3.2.4 V6-3, append-only)
        s.add("CREATE TABLE life_boot_epochs("
                + "boot_epoch INTEGER NOT NULL PRIMARY KEY CHECK(typeof(boot_epoch)='integer' AND boot_epoch>=1), "
                + "started_at_diag_ms INTEGER NOT NULL CHECK(typeof(started_at_diag_ms)='integer' AND started_at_diag_ms>=0))");
        // 19) life_consent_safety_revocations (spec 3.6.5 N2)
        s.add("CREATE TABLE life_consent_safety_revocations("
                + "consent_id TEXT NOT NULL PRIMARY KEY CHECK(length(consent_id) BETWEEN 1 AND 64), "
                + "revocation_seq INTEGER NOT NULL UNIQUE CHECK(typeof(revocation_seq)='integer' AND revocation_seq>=1), "
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "binding_key TEXT NOT NULL CHECK(length(binding_key)>0), "
                + "trigger_kind TEXT NOT NULL CHECK(trigger_kind IN ('USER_REVOKE','PARTY_LEAVE','DISCONNECT','DEATH','WORLD_CHANGE','PROTECTION_CHANGE','PROVIDER_UNHEALTHY')), "
                + "terminated_state TEXT NOT NULL CHECK(terminated_state IN ('REVOKED','REVOKED_STOPPED')), "
                + "revoked_effect_binding_epoch INTEGER NOT NULL CHECK(typeof(revoked_effect_binding_epoch)='integer' AND revoked_effect_binding_epoch>=1))");
        // 20) life_audit_log (spec 3.2.4; audit_id surrogate exception)
        s.add("CREATE TABLE life_audit_log("
                + "audit_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "recorded_at_ms INTEGER NOT NULL CHECK(typeof(recorded_at_ms)='integer' AND recorded_at_ms>=0), "
                + "category TEXT NOT NULL CHECK(category IN ('S2_EXPIRED_OBSERVED','S2_DB_ERROR','S2_QUERY_UNAVAILABLE','S2_QUARANTINE_BRANCH_1A','S2_QUARANTINE_BRANCH_1B_FENCE_MISSING','S2_QUARANTINE_BRANCH_2_COMMITTED_CONFLICT','S2_QUARANTINE_BRANCH_3_PROOF_CONFLICT','S3_REQUEST_ID_CONFLICT','S4_PARENT_QUARANTINE','S6_CORRUPT_QUEST_SET_QUARANTINED','CLOCK_REGRESSION_DETECTED','CONSENT_SAFETY_REVOKED')), "
                + "business_or_entity_id TEXT NOT NULL CHECK(length(business_or_entity_id)>0), "
                + "player_uuid TEXT NULL CHECK(player_uuid IS NULL OR (" + uuidCheck("player_uuid") + ")), "
                + "reason_code TEXT NOT NULL CHECK(length(reason_code)>0), "
                + "detail_json TEXT NOT NULL CHECK(length(detail_json)>0))");
        // 21) mock_fence_registry (spec 3.2.4 mock authority)
        s.add("CREATE TABLE mock_fence_registry("
                + "business_id TEXT NOT NULL PRIMARY KEY CHECK(length(business_id)>0), "
                + "entry_kind TEXT NOT NULL CHECK(entry_kind IN ('PAYOUT','PAID_SWITCH_SINK')), "
                + "idempotency_key TEXT NOT NULL CHECK(length(idempotency_key)>0), "
                + "beneficiary_uuid TEXT NOT NULL CHECK(" + uuidCheck("beneficiary_uuid") + "), "
                + "active_fence_epoch INTEGER NOT NULL CHECK(typeof(active_fence_epoch)='integer' AND active_fence_epoch>=0), "
                + "active_attempt_no INTEGER NOT NULL CHECK(typeof(active_attempt_no)='integer' AND active_attempt_no>=0), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "expires_at_ms INTEGER NULL CHECK(expires_at_ms IS NULL OR (typeof(expires_at_ms)='integer' AND expires_at_ms>0)), "
                + "expired_observed_at_ms INTEGER NULL CHECK(expired_observed_at_ms IS NULL OR (typeof(expired_observed_at_ms)='integer' AND expired_observed_at_ms>=0)), "
                + "tax_policy_version TEXT NOT NULL CHECK(length(tax_policy_version)>0), "
                + "deployment_id TEXT NOT NULL CHECK(length(deployment_id)>0), "
                + "control_epoch INTEGER NOT NULL CHECK(typeof(control_epoch)='integer' AND control_epoch>=1), "
                + "origin_state_version INTEGER NOT NULL CHECK(typeof(origin_state_version)='integer' AND origin_state_version>=0), "
                + "expected_main_jobs_version INTEGER NULL CHECK(expected_main_jobs_version IS NULL OR (typeof(expected_main_jobs_version)='integer' AND expected_main_jobs_version>=0)), "
                + "amount_set_hash TEXT NOT NULL CHECK(" + hex64Check("amount_set_hash") + "), "
                + "fingerprint_sha256 TEXT NOT NULL CHECK(" + hex64Check("fingerprint_sha256") + "), "
                + "state TEXT NOT NULL CHECK(state IN ('OPEN','EXPIRED_NO_NEW_CHARGE','COMMITTED','CANCELLED_FENCED','CANCELLED_NEVER_DISPATCHED','QUARANTINED_FENCED')), "
                + "CHECK((entry_kind='PAYOUT' AND expires_at_ms IS NULL AND expired_observed_at_ms IS NULL AND expected_main_jobs_version IS NULL AND tax_policy_version!='NONE' AND state IN ('OPEN','COMMITTED','QUARANTINED_FENCED') AND active_fence_epoch>=1 AND active_attempt_no>=1) "
                + "OR (entry_kind='PAID_SWITCH_SINK' AND expires_at_ms IS NOT NULL AND expected_main_jobs_version IS NOT NULL AND tax_policy_version='NONE' AND ((state='CANCELLED_NEVER_DISPATCHED' AND active_fence_epoch=0 AND active_attempt_no=0) OR (state IN ('OPEN','COMMITTED') AND active_fence_epoch>=1 AND active_attempt_no>=1 AND expired_observed_at_ms IS NULL) OR (state='EXPIRED_NO_NEW_CHARGE' AND active_fence_epoch>=1 AND active_attempt_no>=1 AND expired_observed_at_ms IS NOT NULL) OR (state IN ('CANCELLED_FENCED','QUARANTINED_FENCED') AND active_fence_epoch>=1 AND active_attempt_no>=1)))))");
        // 22) mock_ledger_entries (spec 3.2.4 mock authority)
        s.add("CREATE TABLE mock_ledger_entries("
                + "business_id TEXT NOT NULL PRIMARY KEY CHECK(length(business_id)>0), "
                + "entry_kind TEXT NOT NULL CHECK(entry_kind IN ('PAYOUT','PAID_SWITCH_SINK')), "
                + "business_confirm_id TEXT NOT NULL UNIQUE CHECK(length(business_confirm_id)>0), "
                + "player_operation_id TEXT NULL CHECK(player_operation_id IS NULL OR length(player_operation_id)>0), "
                + "zero_net_confirm INTEGER NOT NULL CHECK(typeof(zero_net_confirm)='integer' AND zero_net_confirm IN (0,1)), "
                + "committed_attempt_no INTEGER NOT NULL CHECK(typeof(committed_attempt_no)='integer' AND committed_attempt_no>=1), "
                + "committed_fence_epoch INTEGER NOT NULL CHECK(typeof(committed_fence_epoch)='integer' AND committed_fence_epoch>=1), "
                + "idempotency_key TEXT NOT NULL CHECK(length(idempotency_key)>0), "
                + "beneficiary_uuid TEXT NOT NULL CHECK(" + uuidCheck("beneficiary_uuid") + "), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "tax_policy_version TEXT NOT NULL CHECK(length(tax_policy_version)>0), "
                + "deployment_id TEXT NOT NULL CHECK(length(deployment_id)>0), "
                + "control_epoch INTEGER NOT NULL CHECK(typeof(control_epoch)='integer' AND control_epoch>=1), "
                + "origin_state_version INTEGER NOT NULL CHECK(typeof(origin_state_version)='integer' AND origin_state_version>=0), "
                + "expected_main_jobs_version INTEGER NULL CHECK(expected_main_jobs_version IS NULL OR (typeof(expected_main_jobs_version)='integer' AND expected_main_jobs_version>=0)), "
                + "gross_minor INTEGER NOT NULL CHECK(typeof(gross_minor)='integer' AND gross_minor>=0), "
                + "net_minor INTEGER NOT NULL CHECK(typeof(net_minor)='integer' AND net_minor>=0), "
                + "tax_delta_minor INTEGER NOT NULL CHECK(typeof(tax_delta_minor)='integer' AND tax_delta_minor>=0), "
                + "treasury_minor INTEGER NOT NULL CHECK(typeof(treasury_minor)='integer' AND treasury_minor>=0), "
                + "burn_minor INTEGER NOT NULL CHECK(typeof(burn_minor)='integer' AND burn_minor>=0), "
                + "quoted_minor INTEGER NULL CHECK(quoted_minor IS NULL OR (typeof(quoted_minor)='integer' AND quoted_minor>0)), "
                + "amount_set_hash TEXT NOT NULL CHECK(" + hex64Check("amount_set_hash") + "), "
                + "fingerprint_sha256 TEXT NOT NULL CHECK(" + hex64Check("fingerprint_sha256") + "), "
                + "operation_status TEXT NOT NULL CHECK(operation_status='COMMITTED'), "
                + "CHECK((entry_kind='PAID_SWITCH_SINK' AND quoted_minor IS NOT NULL AND gross_minor=0 AND net_minor=0 AND tax_delta_minor=0 AND treasury_minor=0 AND burn_minor=0 AND zero_net_confirm=0 AND player_operation_id IS NOT NULL AND expected_main_jobs_version IS NOT NULL AND tax_policy_version='NONE') "
                + "OR (entry_kind='PAYOUT' AND quoted_minor IS NULL AND expected_main_jobs_version IS NULL AND tax_policy_version!='NONE' AND gross_minor>0 AND gross_minor=net_minor+treasury_minor+burn_minor AND tax_delta_minor=treasury_minor+burn_minor AND ((zero_net_confirm=0 AND net_minor>0 AND player_operation_id IS NOT NULL) OR (zero_net_confirm=1 AND net_minor=0 AND tax_delta_minor>0 AND player_operation_id IS NULL)))))");
        // 23) mock_absent_proofs (spec 3.2.4 mock authority)
        s.add("CREATE TABLE mock_absent_proofs("
                + "proof_id TEXT NOT NULL PRIMARY KEY CHECK(length(proof_id)>0), "
                + "issuer TEXT NOT NULL CHECK(issuer='MockLedgerAuthority'), "
                + "business_id TEXT NOT NULL CHECK(length(business_id)>0), "
                + "entry_kind TEXT NOT NULL CHECK(entry_kind IN ('PAYOUT','PAID_SWITCH_SINK')), "
                + "idempotency_key TEXT NOT NULL CHECK(length(idempotency_key)>0), "
                + "beneficiary_uuid TEXT NOT NULL CHECK(" + uuidCheck("beneficiary_uuid") + "), "
                + "terminated_attempt_no INTEGER NOT NULL CHECK(typeof(terminated_attempt_no)='integer' AND terminated_attempt_no>=1), "
                + "fenced_epoch INTEGER NOT NULL CHECK(typeof(fenced_epoch)='integer' AND fenced_epoch>=1), "
                + "next_fence_epoch INTEGER NOT NULL CHECK(typeof(next_fence_epoch)='integer' AND next_fence_epoch=fenced_epoch+1), "
                + "day_key TEXT NOT NULL CHECK(" + dayCheck("day_key") + "), "
                + "tax_policy_version TEXT NOT NULL CHECK(length(tax_policy_version)>0), "
                + "deployment_id TEXT NOT NULL CHECK(length(deployment_id)>0), "
                + "control_epoch INTEGER NOT NULL CHECK(typeof(control_epoch)='integer' AND control_epoch>=1), "
                + "origin_state_version INTEGER NOT NULL CHECK(typeof(origin_state_version)='integer' AND origin_state_version>=0), "
                + "expected_main_jobs_version INTEGER NULL CHECK(expected_main_jobs_version IS NULL OR (typeof(expected_main_jobs_version)='integer' AND expected_main_jobs_version>=0)), "
                + "amount_set_hash TEXT NOT NULL CHECK(" + hex64Check("amount_set_hash") + "), "
                + "fingerprint_sha256 TEXT NOT NULL CHECK(" + hex64Check("fingerprint_sha256") + "), "
                + "proof_state TEXT NOT NULL CHECK(proof_state IN ('ISSUED','CONSUMED','REJECTED_QUARANTINED')), "
                + "consumed INTEGER NOT NULL CHECK(typeof(consumed)='integer' AND consumed IN (0,1)), "
                + "CHECK((proof_state='CONSUMED' AND consumed=1) OR (proof_state IN ('ISSUED','REJECTED_QUARANTINED') AND consumed=0)), "
                + "CHECK((entry_kind='PAYOUT' AND expected_main_jobs_version IS NULL AND tax_policy_version!='NONE') OR (entry_kind='PAID_SWITCH_SINK' AND expected_main_jobs_version IS NOT NULL AND tax_policy_version='NONE')), "
                + "UNIQUE(business_id, fenced_epoch), UNIQUE(business_id, terminated_attempt_no))");
        // 6 triggers (spec 3.2.1 clock x3 + 3.2.4 boot epochs x3)
        s.add("CREATE TRIGGER trg_life_clock_no_regress BEFORE UPDATE ON life_clock_state "
                + "WHEN NEW.max_accepted_at_ms < OLD.max_accepted_at_ms OR NEW.max_day_key < OLD.max_day_key "
                + "BEGIN SELECT RAISE(ABORT, 'CLOCK_WATERMARK_REGRESSION'); END");
        s.add("CREATE TRIGGER trg_life_clock_no_delete BEFORE DELETE ON life_clock_state "
                + "BEGIN SELECT RAISE(ABORT, 'CLOCK_WATERMARK_DELETE_FORBIDDEN'); END");
        s.add("CREATE TRIGGER trg_life_clock_no_regress_insert BEFORE INSERT ON life_clock_state "
                + "WHEN EXISTS (SELECT 1 FROM life_clock_state WHERE max_accepted_at_ms > NEW.max_accepted_at_ms OR max_day_key > NEW.max_day_key) "
                + "BEGIN SELECT RAISE(ABORT, 'CLOCK_WATERMARK_REGRESSION_INSERT'); END");
        s.add("CREATE TRIGGER trg_life_boot_epochs_no_regress BEFORE INSERT ON life_boot_epochs "
                + "WHEN NEW.boot_epoch <= COALESCE((SELECT MAX(boot_epoch) FROM life_boot_epochs), 0) "
                + "BEGIN SELECT RAISE(ABORT, 'BOOT_EPOCH_REUSE_OR_REGRESSION'); END");
        s.add("CREATE TRIGGER trg_life_boot_epochs_no_delete BEFORE DELETE ON life_boot_epochs "
                + "BEGIN SELECT RAISE(ABORT, 'BOOT_EPOCH_DELETE_FORBIDDEN'); END");
        s.add("CREATE TRIGGER trg_life_boot_epochs_no_update BEFORE UPDATE ON life_boot_epochs "
                + "BEGIN SELECT RAISE(ABORT, 'BOOT_EPOCH_UPDATE_FORBIDDEN'); END");
        // 24) life_mastery_progress (B-283 Wave C, spec 2.4)
        s.add("CREATE TABLE life_mastery_progress("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6), "
                + "mastery_xp INTEGER NOT NULL DEFAULT 0 CHECK(typeof(mastery_xp)='integer' AND mastery_xp BETWEEN 0 AND 250000), "
                + "mastery_rank INTEGER NOT NULL DEFAULT 0 CHECK(typeof(mastery_rank)='integer' AND mastery_rank BETWEEN 0 AND 10), "
                + "proof_count INTEGER NOT NULL DEFAULT 0 CHECK(typeof(proof_count)='integer' AND proof_count BETWEEN 0 AND 1000000), "
                + "updated_at_ms INTEGER NOT NULL CHECK(typeof(updated_at_ms)='integer' AND updated_at_ms>=0), "
                + "CHECK(mastery_rank = CASE WHEN mastery_xp >= 250000 THEN 10 ELSE mastery_xp / 25000 END), "
                + "PRIMARY KEY (player_uuid, job_id), "
                + "FOREIGN KEY (player_uuid) REFERENCES life_profiles(player_uuid))");
        // 25) life_mastery_ledger (B-283 Wave C, spec 2.4)
        s.add("CREATE TABLE life_mastery_ledger("
                + "ledger_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6), "
                + "entry_kind TEXT NOT NULL CHECK(entry_kind IN ('JOB_XP','WEEKLY_TRIAL')), "
                + "source_key TEXT NOT NULL UNIQUE CHECK(length(source_key) BETWEEN 1 AND 512), "
                + "week_key TEXT NOT NULL CHECK(" + dayCheck("week_key") + "), "
                + "earned_job_xp INTEGER NOT NULL DEFAULT 0 CHECK(typeof(earned_job_xp)='integer' AND earned_job_xp BETWEEN 0 AND 1000000), "
                + "mastery_xp_delta INTEGER NOT NULL DEFAULT 0 CHECK(typeof(mastery_xp_delta)='integer' AND mastery_xp_delta BETWEEN 0 AND 250000), "
                + "proof_delta INTEGER NOT NULL DEFAULT 0 CHECK(typeof(proof_delta)='integer' AND proof_delta IN (0,1)), "
                + "recorded_at_ms INTEGER NOT NULL CHECK(typeof(recorded_at_ms)='integer' AND recorded_at_ms>=0), "
                + "evidence_sha256 TEXT NOT NULL CHECK(" + hex64Check("evidence_sha256") + "), "
                + "CHECK((entry_kind='JOB_XP' AND earned_job_xp>=1 AND proof_delta=0) "
                + "OR (entry_kind='WEEKLY_TRIAL' AND earned_job_xp=0 AND proof_delta=1)))");
        // 26) life_weekly_trials (B-283 Wave C, spec 2.4)
        s.add("CREATE TABLE life_weekly_trials("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "week_key TEXT NOT NULL CHECK(" + dayCheck("week_key") + "), "
                + "job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6), "
                + "choice TEXT NOT NULL CHECK(choice IN ('BOSS_ITEM','JOB_XP')), "
                + "status TEXT NOT NULL CHECK(status IN ('ACTIVE','COMPLETED','CLAIMED')), "
                + "delivered_kind INTEGER NULL CHECK(delivered_kind IS NULL OR (typeof(delivered_kind)='integer' AND delivered_kind IN (0,1,2))), "
                + "progress_xp INTEGER NOT NULL DEFAULT 0 CHECK(typeof(progress_xp)='integer' AND progress_xp BETWEEN 0 AND 2000), "
                + "chosen_at_ms INTEGER NOT NULL CHECK(typeof(chosen_at_ms)='integer' AND chosen_at_ms>=0), "
                + "completed_at_ms INTEGER NULL CHECK(completed_at_ms IS NULL OR (typeof(completed_at_ms)='integer' AND completed_at_ms>=0)), "
                + "claimed_at_ms INTEGER NULL CHECK(claimed_at_ms IS NULL OR (typeof(claimed_at_ms)='integer' AND claimed_at_ms>=0)), "
                + "CHECK((choice='BOSS_ITEM' AND delivered_kind IS NOT NULL AND progress_xp=0 AND status IN ('COMPLETED','CLAIMED') AND completed_at_ms IS NOT NULL) "
                + "OR (choice='JOB_XP' AND delivered_kind IS NULL AND ("
                + "(status='ACTIVE' AND progress_xp<2000 AND completed_at_ms IS NULL) "
                + "OR (status IN ('COMPLETED','CLAIMED') AND progress_xp=2000 AND completed_at_ms IS NOT NULL)))), "
                + "CHECK((status='CLAIMED' AND claimed_at_ms IS NOT NULL) OR (status IN ('ACTIVE','COMPLETED') AND claimed_at_ms IS NULL)), "
                + "PRIMARY KEY (player_uuid, week_key, job_id), "
                + "FOREIGN KEY (player_uuid) REFERENCES life_profiles(player_uuid))");
        // 27) life_mastery_collection (B-283 Wave C, spec 2.4)
        s.add("CREATE TABLE life_mastery_collection("
                + "player_uuid TEXT NOT NULL CHECK(" + uuidCheck("player_uuid") + "), "
                + "job_id INTEGER NOT NULL CHECK(typeof(job_id)='integer' AND job_id BETWEEN 0 AND 6), "
                + "slot INTEGER NOT NULL CHECK(typeof(slot)='integer' AND slot BETWEEN 0 AND 4), "
                + "entry_kind TEXT NOT NULL CHECK(entry_kind IN ('BOSS_POTION','BOSS_DISH','BOSS_TOOL','MASTERY_ITEM','WEEKLY_DELIVERY')), "
                + "unlocked_at_ms INTEGER NOT NULL CHECK(typeof(unlocked_at_ms)='integer' AND unlocked_at_ms>=0), "
                + "CHECK((slot=0 AND entry_kind='BOSS_POTION') OR (slot=1 AND entry_kind='BOSS_DISH') "
                + "OR (slot=2 AND entry_kind='BOSS_TOOL') OR (slot=3 AND entry_kind='MASTERY_ITEM') "
                + "OR (slot=4 AND entry_kind='WEEKLY_DELIVERY')), "
                + "PRIMARY KEY (player_uuid, job_id, slot), "
                + "FOREIGN KEY (player_uuid) REFERENCES life_profiles(player_uuid))");
        return List.copyOf(s);
    }

    private final Path file;
    private volatile Connection connection;
    private volatile boolean closed;

    private LifeDatabase(Path file, Connection connection) {
        this.file = file;
        this.connection = connection;
    }

    /** Opens (creating if needed) the disposable sandbox DB at {@code file} and applies schema. */
    public static LifeDatabase open(Path file) throws SQLException {
        Objects.requireNonNull(file, "file");
        Path absolute = file.toAbsolutePath();
        try {
            Path parent = absolute.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException e) {
            throw new SQLException("cannot create sandbox db directory", e);
        }
        Connection conn = openConnection(absolute);
        try {
            int version = userVersion(conn);
            if (version > 1) {
                throw new SQLException("unsupported life db user_version=" + version + " (max supported 1)");
            }
            createSchemaIfAbsent(conn);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA user_version=1");
            }
            if (userVersion(conn) != 1) {
                throw new SQLException("user_version must be 1 after migration");
            }
        } catch (SQLException | RuntimeException e) {
            try {
                conn.close();
            } catch (SQLException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
        return new LifeDatabase(absolute, conn);
    }

    /** Opens a fresh connection to the same file with all mandatory per-connection PRAGMAs. */
    public static Connection openConnection(Path file) throws SQLException {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new SQLException("org.sqlite.JDBC not on classpath", e);
        }
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
        try {
            applyRequiredPragmas(conn);
            requireIntegrityOk(conn);
        } catch (SQLException | RuntimeException e) {
            try {
                conn.close();
            } catch (SQLException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
        return conn;
    }

    /** Applies the five mandatory per-connection PRAGMAs and verifies journal_mode=WAL. */
    public static void applyRequiredPragmas(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA recursive_triggers=ON");
            st.execute("PRAGMA busy_timeout=5000");
        }
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
            if (!rs.next() || !"wal".equalsIgnoreCase(rs.getString(1))) {
                throw new SQLException("journal_mode must be wal");
            }
        }
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA synchronous")) {
            if (!rs.next() || rs.getInt(1) != 2) {
                throw new SQLException("synchronous must be FULL (2)");
            }
        }
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA foreign_keys")) {
            if (!rs.next() || rs.getInt(1) != 1) {
                throw new SQLException("foreign_keys must be ON");
            }
        }
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA recursive_triggers")) {
            if (!rs.next() || rs.getInt(1) != 1) {
                throw new SQLException("recursive_triggers must be ON");
            }
        }
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA busy_timeout")) {
            if (!rs.next() || rs.getLong(1) != 5000L) {
                throw new SQLException("busy_timeout must be 5000");
            }
        }
    }

    /** Runs {@code PRAGMA integrity_check}; only the single row {@code ok} is acceptable. */
    public static void requireIntegrityOk(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            List<String> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
            if (rows.size() != 1 || !"ok".equals(rows.get(0))) {
                throw new SQLException("integrity_check must return ok, got " + rows);
            }
        }
    }

    public static int userVersion(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            if (!rs.next()) {
                throw new SQLException("user_version query returned no row");
            }
            return rs.getInt(1);
        }
    }

    private static void createSchemaIfAbsent(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            for (String ddl : SCHEMA_STATEMENTS) {
                String idempotent = ddl
                        .replaceFirst("^CREATE TABLE ", "CREATE TABLE IF NOT EXISTS ")
                        .replaceFirst("^CREATE TRIGGER ", "CREATE TRIGGER IF NOT EXISTS ");
                st.execute(idempotent);
            }
        }
    }

    /** Creates the full schema on an already-open connection (used by tests on a raw connection). */
    public static void createSchema(Connection conn) throws SQLException {
        createSchemaIfAbsent(conn);
    }

    // ---- clock watermark (INSERT OR REPLACE is forbidden; ON CONFLICT DO UPDATE only) ----

    public static ClockWatermark readClock(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT max_accepted_at_ms, max_day_key FROM life_clock_state WHERE singleton_id=1")) {
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new ClockWatermark(rs.getLong(1), rs.getString(2));
            }
        }
    }

    public static void upsertClock(Connection conn, long acceptedAtMs, String dayKey) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_clock_state(singleton_id, max_accepted_at_ms, max_day_key) VALUES(1, ?, ?) "
                        + "ON CONFLICT(singleton_id) DO UPDATE SET "
                        + "max_accepted_at_ms=excluded.max_accepted_at_ms, max_day_key=excluded.max_day_key")) {
            ps.setLong(1, acceptedAtMs);
            ps.setString(2, dayKey);
            ps.executeUpdate();
        }
    }

    /** True when {@code acceptedAtMs}/{@code dayKey} falls behind the persisted watermark. */
    public static boolean isClockRegressed(Connection conn, long acceptedAtMs, String dayKey) throws SQLException {
        ClockWatermark watermark = readClock(conn);
        return watermark != null
                && (acceptedAtMs < watermark.maxAcceptedAtMs() || dayKey.compareTo(watermark.maxDayKey()) < 0);
    }

    // ---- boot epochs (append-only, monotonic, never reused) ----

    /**
     * Allocates the next non-reusable boot epoch ({@code MAX+1}) and persists it.
     * Throws when allocation would overflow or the result is unknown (fail closed).
     */
    public static int allocateBootEpoch(Connection conn, long startedAtDiagMs) throws SQLException {
        long max;
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(boot_epoch),0) FROM life_boot_epochs")) {
            if (!rs.next()) {
                throw new SQLException("boot epoch allocation query returned no row");
            }
            max = rs.getLong(1);
        }
        long next = Math.addExact(max, 1L);
        if (next < 1 || next > Integer.MAX_VALUE) {
            throw new SQLException("boot epoch allocation overflow/unknown: max=" + max);
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_boot_epochs(boot_epoch, started_at_diag_ms) VALUES(?, ?)")) {
            ps.setInt(1, (int) next);
            ps.setLong(2, startedAtDiagMs);
            ps.executeUpdate();
        }
        return (int) next;
    }

    public static int maxBootEpoch(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(boot_epoch),0) FROM life_boot_epochs")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    public Path file() {
        return file;
    }

    public boolean isClosed() {
        return closed;
    }

    /** Current connection; throws after close. */
    public Connection connection() {
        if (closed) {
            throw new IllegalStateException("life database closed");
        }
        return connection;
    }

    /** Swaps in a fresh connection (POISONED recovery step 1); caller closed the old one. */
    public void replaceConnection(Connection fresh) {
        Objects.requireNonNull(fresh, "fresh");
        if (closed) {
            throw new IllegalStateException("life database closed");
        }
        this.connection = fresh;
    }

    @Override
    public void close() throws SQLException {
        if (closed) {
            return;
        }
        closed = true;
        Connection conn = connection;
        if (conn != null) {
            conn.close();
        }
    }
}
