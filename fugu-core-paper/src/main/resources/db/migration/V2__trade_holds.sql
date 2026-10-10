-- Fugu Core V2: trade holds
-- Note: do not recreate `accounts` here. Writer tasks run inside BEGIN IMMEDIATE,
-- so PRAGMA foreign_keys=OFF is a no-op and DROP TABLE accounts fails on live DBs.
-- Escrow ledgers use account_id prefix escrow:* with account_kind SYSTEM (V1 CHECK).

CREATE TABLE holds (
  operation_id TEXT NOT NULL PRIMARY KEY REFERENCES operations(operation_id),
  buyer_player_id TEXT NOT NULL,
  seller_player_id TEXT NOT NULL,
  buyer_account_id TEXT NOT NULL,
  seller_account_id TEXT NOT NULL,
  escrow_account_id TEXT NOT NULL,
  currency_id TEXT NOT NULL REFERENCES currencies(currency_id),
  amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
  status TEXT NOT NULL CHECK (status IN ('HELD', 'CAPTURED', 'RELEASED')),
  quote_id TEXT,
  reason TEXT NOT NULL,
  settlement_idempotency_key TEXT,
  created_at_utc TEXT NOT NULL,
  updated_at_utc TEXT NOT NULL
) STRICT;
