-- Fugu Core V7: daily challenges (D-033 / D-052) MVP easy pool

CREATE TABLE daily_shared_assignment (
  period_id TEXT NOT NULL PRIMARY KEY,
  objective_key TEXT NOT NULL,
  target_n INTEGER NOT NULL CHECK (target_n > 0),
  assigned_at_utc TEXT NOT NULL
) STRICT;

CREATE TABLE daily_personal_assignment (
  period_id TEXT NOT NULL,
  player_id TEXT NOT NULL,
  slot_index INTEGER NOT NULL CHECK (slot_index IN (0, 1)),
  objective_key TEXT NOT NULL,
  target_n INTEGER NOT NULL CHECK (target_n > 0),
  assigned_at_utc TEXT NOT NULL,
  PRIMARY KEY (period_id, player_id, slot_index)
) STRICT;

CREATE TABLE daily_progress (
  period_id TEXT NOT NULL,
  player_id TEXT NOT NULL,
  slot TEXT NOT NULL CHECK (slot IN ('shared', 'personal0', 'personal1')),
  progress INTEGER NOT NULL DEFAULT 0 CHECK (progress >= 0),
  completed_at_utc TEXT,
  PRIMARY KEY (period_id, player_id, slot)
) STRICT;

CREATE TABLE daily_claims (
  period_id TEXT NOT NULL,
  player_id TEXT NOT NULL,
  claim_key TEXT NOT NULL CHECK (claim_key IN (
    'shared', 'personal0', 'personal1', 'bonus_all3')),
  idempotency_key TEXT NOT NULL UNIQUE,
  claimed_at_utc TEXT NOT NULL,
  PRIMARY KEY (period_id, player_id, claim_key)
) STRICT;
