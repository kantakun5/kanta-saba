-- Fugu Core V16: offline player directory for TAB / pay (B-134, B-215R renumbered from V15).
-- Rows are written from login/quit only. playerdata is never read, and there is no backfill:
-- players who joined before this migration are simply absent until their next join.

CREATE TABLE IF NOT EXISTS player_directory (
  player_uuid TEXT NOT NULL PRIMARY KEY,
  current_name TEXT NOT NULL,
  name_lower TEXT NOT NULL,
  first_seen_utc INTEGER NOT NULL CHECK (first_seen_utc > 0),
  last_seen_utc INTEGER NOT NULL CHECK (last_seen_utc > 0),
  updated_utc INTEGER NOT NULL CHECK (updated_utc > 0)
) STRICT;

CREATE INDEX IF NOT EXISTS idx_player_directory_name ON player_directory(name_lower);
