-- Fugu Core V11: Jobs daily gross and tax (D-050).
-- day_key matches the login-reward period: Asia/Tokyo calendar date, rolls at 02:00.
-- gross_minor is pre-tax Jobs income. tax_minor is the marginal tax already assessed (FLOOR).

CREATE TABLE jobs_daily_income (
  player_id TEXT NOT NULL,
  day_key TEXT NOT NULL,
  gross_minor INTEGER NOT NULL CHECK (gross_minor >= 0),
  tax_minor INTEGER NOT NULL CHECK (tax_minor >= 0),
  updated_at_utc TEXT NOT NULL,
  PRIMARY KEY (player_id, day_key),
  CHECK (tax_minor <= gross_minor)
) STRICT;
