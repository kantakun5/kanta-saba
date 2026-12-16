-- Fugu Core V15 (B-238): claim attempt intents, NPC encounter results, item trade log dedup.
-- Safe additive migration (no changes to V1-V14). Applied atomically with schema_history
-- inside the single-writer BEGIN IMMEDIATE transaction (see MigrationRunner).

CREATE TABLE claim_attempt_intents (
  claim_attempt_id TEXT PRIMARY KEY,
  entitlement_id TEXT NOT NULL REFERENCES entitlements(entitlement_id),
  player_id TEXT NOT NULL,
  operation_id TEXT NOT NULL,
  payload_sha256 TEXT NOT NULL,
  before_save_gen INTEGER NOT NULL,
  expected_save_gen INTEGER NOT NULL,
  before_count INTEGER NOT NULL,
  delta_count INTEGER NOT NULL,
  min_after_count INTEGER NOT NULL,
  expected_slot_deltas_json TEXT NOT NULL,
  expected_slot_deltas_sha256 TEXT NOT NULL,
  restore_checkpoint_id TEXT NOT NULL,
  dataset_fingerprint_sha256 TEXT NOT NULL,
  intent_phase TEXT NOT NULL CHECK(intent_phase IN ('FIXED','START_GRANTED','CANCELLED_PRE_START')),
  created_at_utc TEXT NOT NULL
) STRICT;

CREATE TABLE trader_npc_encounter_results (
  encounter_id TEXT PRIMARY KEY,
  player_id TEXT NOT NULL,
  trader_id TEXT NOT NULL,
  npc_entity_uuid TEXT NOT NULL,
  npc_reg_gen INTEGER NOT NULL,
  connection_epoch INTEGER NOT NULL,
  request_fingerprint_sha256 TEXT NOT NULL,
  outcome TEXT NOT NULL CHECK(outcome IN ('NEWLY_UNLOCKED','ALREADY_UNLOCKED','REJECTED_STALE_PRECONDITION')),
  recorded_at_utc TEXT NOT NULL
) STRICT;

CREATE TABLE item_trade_log_dedup (
  op_id TEXT NOT NULL,
  entry_index INTEGER NOT NULL CHECK(entry_index >= 0),
  entry_fingerprint_sha256 TEXT NOT NULL,
  recorded_at_utc TEXT NOT NULL,
  PRIMARY KEY (op_id, entry_index)
) STRICT;
