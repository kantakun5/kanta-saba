-- Fugu Core V8: operating-day counter for mob difficulty (I-063 / D-043)
-- Advances only while the Paper process is running. Immune to /time set.

CREATE TABLE server_day_state (
  id INTEGER NOT NULL PRIMARY KEY CHECK (id = 1),
  cumulative_uptime_ms INTEGER NOT NULL,
  current_day INTEGER NOT NULL,
  updated_at_utc TEXT NOT NULL
) STRICT;

INSERT INTO server_day_state(id, cumulative_uptime_ms, current_day, updated_at_utc)
VALUES (1, 0, 1, '1970-01-01T00:00:00Z');
