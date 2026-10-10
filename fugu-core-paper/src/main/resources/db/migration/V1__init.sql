-- Fugu Core V1 schema (STRICT)
PRAGMA foreign_keys = ON;

CREATE TABLE schema_history (
  version INTEGER NOT NULL PRIMARY KEY,
  description TEXT NOT NULL,
  applied_at_utc TEXT NOT NULL
) STRICT;

CREATE TABLE control_contract (
  id INTEGER NOT NULL PRIMARY KEY CHECK (id = 1),
  deployment_id TEXT NOT NULL,
  control_epoch INTEGER NOT NULL CHECK (control_epoch >= 1),
  core_local_state TEXT NOT NULL,
  updated_at_utc TEXT NOT NULL
) STRICT;

CREATE TABLE currencies (
  currency_id TEXT NOT NULL PRIMARY KEY,
  scale INTEGER NOT NULL CHECK (scale = 2),
  amount_contract_version INTEGER NOT NULL CHECK (amount_contract_version >= 1)
) STRICT;

CREATE TABLE accounts (
  account_id TEXT NOT NULL PRIMARY KEY,
  player_id TEXT,
  account_kind TEXT NOT NULL CHECK (account_kind IN ('PLAYER', 'SOURCE', 'SINK', 'SYSTEM')),
  currency_id TEXT NOT NULL REFERENCES currencies(currency_id)
) STRICT;

CREATE TABLE operations (
  operation_id TEXT NOT NULL PRIMARY KEY,
  idempotency_key TEXT NOT NULL UNIQUE,
  payload_hash TEXT NOT NULL,
  status TEXT NOT NULL,
  deployment_id TEXT NOT NULL,
  control_epoch INTEGER NOT NULL,
  player_id TEXT,
  created_at_utc TEXT NOT NULL
) STRICT;

CREATE TABLE postings (
  posting_id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
  operation_id TEXT NOT NULL REFERENCES operations(operation_id),
  account_id TEXT NOT NULL REFERENCES accounts(account_id),
  currency_id TEXT NOT NULL REFERENCES currencies(currency_id),
  amount_minor INTEGER NOT NULL,
  leg_kind TEXT NOT NULL CHECK (leg_kind IN ('SOURCE', 'SINK', 'TRANSFER'))
) STRICT;

CREATE TABLE balance_projections (
  account_id TEXT NOT NULL,
  currency_id TEXT NOT NULL,
  balance_minor INTEGER NOT NULL,
  PRIMARY KEY (account_id, currency_id),
  FOREIGN KEY (account_id) REFERENCES accounts(account_id),
  FOREIGN KEY (currency_id) REFERENCES currencies(currency_id)
) STRICT;

CREATE TABLE entitlements (
  entitlement_id TEXT NOT NULL PRIMARY KEY,
  operation_id TEXT NOT NULL REFERENCES operations(operation_id),
  player_id TEXT NOT NULL,
  entitlement_type TEXT NOT NULL,
  payload_json TEXT NOT NULL,
  status TEXT NOT NULL,
  created_at_utc TEXT NOT NULL
) STRICT;

CREATE TABLE claim_attempts (
  claim_attempt_id TEXT NOT NULL PRIMARY KEY,
  entitlement_id TEXT NOT NULL REFERENCES entitlements(entitlement_id),
  player_id TEXT NOT NULL,
  status TEXT NOT NULL,
  deployment_id TEXT NOT NULL,
  control_epoch INTEGER NOT NULL,
  created_at_utc TEXT NOT NULL,
  updated_at_utc TEXT NOT NULL
) STRICT;

-- At most one active claim per entitlement (CLAIMING/PENDING_RETRY/DELIVERED).
CREATE UNIQUE INDEX uq_claim_attempts_active
  ON claim_attempts(entitlement_id)
  WHERE status IN ('CLAIMING', 'PENDING_RETRY', 'DELIVERED');

CREATE INDEX idx_entitlements_player_status ON entitlements(player_id, status);
CREATE INDEX idx_postings_operation ON postings(operation_id);
