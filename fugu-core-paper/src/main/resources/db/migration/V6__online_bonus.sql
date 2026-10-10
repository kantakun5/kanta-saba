-- Fugu Core V6: online connection bonus (D-025 / D-056)

CREATE TABLE online_bonus_state (
  player_id TEXT NOT NULL PRIMARY KEY,
  cumulative_online_ms INTEGER NOT NULL,
  pending_15 INTEGER NOT NULL,
  pending_60 INTEGER NOT NULL
) STRICT;

CREATE TABLE online_bonus_day (
  player_id TEXT NOT NULL,
  period_id TEXT NOT NULL,
  claimed_15 INTEGER NOT NULL,
  claimed_60 INTEGER NOT NULL,
  PRIMARY KEY (player_id, period_id)
) STRICT;
