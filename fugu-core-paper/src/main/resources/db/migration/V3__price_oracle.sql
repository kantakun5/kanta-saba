CREATE TABLE IF NOT EXISTS price_oracle_catalog (
  target_id TEXT NOT NULL PRIMARY KEY,
  price REAL NOT NULL,
  version INTEGER NOT NULL,
  updated_epoch_sec INTEGER NOT NULL,
  last_proposal_id TEXT NOT NULL,
  updated_by TEXT NOT NULL
) STRICT;

CREATE TABLE IF NOT EXISTS price_oracle_apply_log (
  apply_id TEXT NOT NULL PRIMARY KEY,
  proposal_id TEXT NOT NULL,
  deployment_id TEXT NOT NULL,
  applied_epoch_sec INTEGER NOT NULL,
  detail_json TEXT NOT NULL
) STRICT;
