-- Fugu Core V10: per-holder item counts (aggregate itemHoldings totals only)

CREATE TABLE item_holdings (
  holder_kind TEXT NOT NULL CHECK (holder_kind IN ('player', 'bag', 'container')),
  holder_key TEXT NOT NULL,
  target_id TEXT NOT NULL,
  quantity INTEGER NOT NULL CHECK (quantity > 0),
  updated_at_utc TEXT NOT NULL,
  PRIMARY KEY (holder_kind, holder_key, target_id)
) STRICT;

CREATE INDEX idx_item_holdings_updated_at ON item_holdings(updated_at_utc, target_id);
