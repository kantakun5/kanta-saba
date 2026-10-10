-- Fugu Core V5: login reward cumulative milestones (D-032)
-- 7 days Rare once, 30 days Epic once.

CREATE TABLE login_reward_milestones (
  player_id TEXT NOT NULL,
  milestone_days INTEGER NOT NULL,
  period_id TEXT NOT NULL,
  idempotency_key TEXT NOT NULL UNIQUE,
  claimed_at_utc TEXT NOT NULL,
  PRIMARY KEY (player_id, milestone_days)
) STRICT;
