-- Fugu Core V13: per-player trader reputation, daily delivery, and purchase limits.
-- period_id uses the 02:00 JST day key, same as trader restock.

CREATE TABLE trader_player_state (
  player_id TEXT NOT NULL,
  trader_id TEXT NOT NULL,
  reputation INTEGER NOT NULL DEFAULT 0 CHECK (reputation >= 0),
  delivery_period TEXT,
  delivery_key TEXT,
  delivery_completed_at_utc TEXT,
  updated_at_utc TEXT NOT NULL,
  PRIMARY KEY (player_id, trader_id)
) STRICT;

CREATE TABLE trader_purchase_count (
  period_id TEXT NOT NULL,
  player_id TEXT NOT NULL,
  trader_id TEXT NOT NULL,
  item_key TEXT NOT NULL,
  count INTEGER NOT NULL DEFAULT 0 CHECK (count >= 0),
  updated_at_utc TEXT NOT NULL,
  PRIMARY KEY (period_id, player_id, trader_id, item_key)
) STRICT;
