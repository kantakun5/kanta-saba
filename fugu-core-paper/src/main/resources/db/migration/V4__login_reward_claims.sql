-- Fugu Core V4: login reward eligibility + claims (D-032 / D-050)
-- period_id = Asia/Tokyo calendar date that rolls at 02:00.
-- A period becomes claimable only after the player joins during it (opened).

CREATE TABLE login_reward_eligible (
  player_id TEXT NOT NULL,
  period_id TEXT NOT NULL,
  opened_at_utc TEXT NOT NULL,
  PRIMARY KEY (player_id, period_id)
) STRICT;

CREATE TABLE login_reward_claims (
  player_id TEXT NOT NULL,
  period_id TEXT NOT NULL,
  idempotency_key TEXT NOT NULL UNIQUE,
  amount_minor INTEGER NOT NULL CHECK (amount_minor >= 0),
  definition_id TEXT NOT NULL,
  definition_version INTEGER NOT NULL,
  claimed_at_utc TEXT NOT NULL,
  PRIMARY KEY (player_id, period_id)
) STRICT;

CREATE INDEX idx_login_reward_claims_player_claimed
  ON login_reward_claims (player_id, claimed_at_utc);
