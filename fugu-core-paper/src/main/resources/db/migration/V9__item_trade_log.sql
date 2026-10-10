-- Fugu Core V9: anonymous item trade log (aggregate itemFlows)

CREATE TABLE item_trade_log (
  id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
  target_id TEXT NOT NULL,
  channel TEXT NOT NULL CHECK (channel IN ('server_shop', 'sign_shop', 'villager')),
  direction TEXT NOT NULL CHECK (direction IN ('buy', 'sell')),
  quantity INTEGER NOT NULL CHECK (quantity > 0),
  amount_minor INTEGER NOT NULL CHECK (amount_minor >= 0),
  created_at_utc TEXT NOT NULL
) STRICT;

CREATE INDEX idx_item_trade_log_created_at ON item_trade_log(created_at_utc);
