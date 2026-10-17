CREATE TABLE IF NOT EXISTS price_oracle_control (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  jev_paused_until_epoch_sec INTEGER NOT NULL
) STRICT;

INSERT OR IGNORE INTO price_oracle_control(id, jev_paused_until_epoch_sec) VALUES (1, 0);

CREATE TABLE IF NOT EXISTS price_oracle_dirty (
  target_id TEXT PRIMARY KEY,
  marked_epoch_sec INTEGER NOT NULL
) STRICT;

-- Minion autosell uses the same log. SQLite cannot alter a CHECK, so rebuild the table.
CREATE TABLE item_trade_log_v12 (
  id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
  target_id TEXT NOT NULL,
  channel TEXT NOT NULL CHECK (channel IN ('server_shop', 'sign_shop', 'villager', 'minion')),
  direction TEXT NOT NULL CHECK (direction IN ('buy', 'sell')),
  quantity INTEGER NOT NULL CHECK (quantity > 0),
  amount_minor INTEGER NOT NULL CHECK (amount_minor >= 0),
  created_at_utc TEXT NOT NULL
) STRICT;

INSERT INTO item_trade_log_v12(id, target_id, channel, direction, quantity, amount_minor, created_at_utc)
SELECT id, target_id, channel, direction, quantity, amount_minor, created_at_utc FROM item_trade_log;

DROP TABLE item_trade_log;
ALTER TABLE item_trade_log_v12 RENAME TO item_trade_log;
CREATE INDEX idx_item_trade_log_created_at ON item_trade_log(created_at_utc);
