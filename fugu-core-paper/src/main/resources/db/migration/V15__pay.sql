-- Fugu Core V15: player-to-player pay intents and notifications (B-136).
-- Only UUIDs, amounts, timestamps and the currency id are stored. No display names, IPs or
-- Discord ids: the player_directory row is the only place a name lives.
-- Money still lives in operations/postings/balance_projections (this file adds no ledger).

CREATE TABLE IF NOT EXISTS pay_intent (
  intent_id TEXT NOT NULL PRIMARY KEY,
  idempotency_key TEXT NOT NULL UNIQUE,
  from_uuid TEXT NOT NULL,
  to_uuid TEXT NOT NULL,
  amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
  currency_id TEXT NOT NULL,
  reason TEXT NOT NULL,
  state TEXT NOT NULL CHECK (
    state IN ('PENDING','AWAITING_CONFIRM','SENDING','COMMITTED','FAILED','UNKNOWN','EXPIRED','CANCELLED')
  ),
  created_utc INTEGER NOT NULL CHECK (created_utc > 0),
  execute_after_utc INTEGER NOT NULL CHECK (execute_after_utc > 0),
  confirmed_utc INTEGER,
  updated_utc INTEGER NOT NULL CHECK (updated_utc > 0),
  operation_id TEXT,
  last_error TEXT,
  CHECK (from_uuid <> to_uuid)
) STRICT;

CREATE INDEX IF NOT EXISTS idx_pay_intent_from ON pay_intent(from_uuid, created_utc DESC);
CREATE INDEX IF NOT EXISTS idx_pay_intent_to ON pay_intent(to_uuid, created_utc DESC);
CREATE INDEX IF NOT EXISTS idx_pay_intent_state ON pay_intent(state, created_utc DESC);

-- At most one notification row per (intent, kind). kind RECEIPT goes to the recipient,
-- SENDER_RESULT tells the sender about an outcome they could not see live (UNKNOWN recovery).
-- Rows are never deleted and have no TTL.
CREATE TABLE IF NOT EXISTS pay_notification (
  notification_id TEXT NOT NULL PRIMARY KEY,
  intent_id TEXT NOT NULL,
  kind TEXT NOT NULL DEFAULT 'RECEIPT' CHECK (kind IN ('RECEIPT','SENDER_RESULT')),
  recipient_uuid TEXT NOT NULL,
  from_uuid TEXT NOT NULL,
  amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
  currency_id TEXT NOT NULL,
  created_utc INTEGER NOT NULL CHECK (created_utc > 0),
  delivered_utc INTEGER,
  delivery_channel TEXT CHECK (delivery_channel IS NULL OR delivery_channel IN ('CHAT','LOGIN','NONE')),
  UNIQUE (intent_id, kind)
) STRICT;

CREATE INDEX IF NOT EXISTS idx_pay_notification_pending
  ON pay_notification(recipient_uuid, delivered_utc);
CREATE INDEX IF NOT EXISTS idx_pay_notification_intent ON pay_notification(intent_id);
