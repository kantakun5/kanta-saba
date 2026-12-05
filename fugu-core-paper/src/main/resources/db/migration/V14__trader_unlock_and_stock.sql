-- Fugu Core V14: per-player trader visit unlocks and shared global stock.

CREATE TABLE trader_player_unlock (
  player_id TEXT NOT NULL,
  trader_id TEXT NOT NULL,
  unlocked_at_utc TEXT NOT NULL,
  PRIMARY KEY (player_id, trader_id)
) STRICT;

CREATE TABLE trader_global_stock (
  period_id TEXT NOT NULL,
  trader_id TEXT NOT NULL,
  item_key TEXT NOT NULL,
  used INTEGER NOT NULL DEFAULT 0 CHECK (used >= 0),
  updated_at_utc TEXT NOT NULL,
  PRIMARY KEY (period_id, trader_id, item_key)
) STRICT;
