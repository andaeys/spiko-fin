-- V2: Cash accounts, double-entry ledger tables, and seeded USD system control accounts

CREATE TABLE cash_accounts (
    id UUID PRIMARY KEY,
    user_id UUID NULL REFERENCES users (id),
    account_type VARCHAR(40) NOT NULL,
    currency VARCHAR(3) NOT NULL DEFAULT 'USD',
    balance NUMERIC(19, 4) NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    version BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_cash_accounts_user_balance CHECK (account_type <> 'USER_CASH' OR balance >= 0)
);

CREATE UNIQUE INDEX uq_cash_accounts_user_currency
    ON cash_accounts (user_id, currency)
    WHERE account_type = 'USER_CASH';

CREATE UNIQUE INDEX uq_cash_accounts_system_currency
    ON cash_accounts (account_type, currency)
    WHERE user_id IS NULL;

CREATE TABLE ledger_transactions (
    id UUID PRIMARY KEY,
    reference_type VARCHAR(32) NOT NULL,
    reference_id UUID NOT NULL,
    description VARCHAR(500) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_ledger_transactions_reference
    ON ledger_transactions (reference_type, reference_id);

CREATE TABLE ledger_entries (
    id UUID PRIMARY KEY,
    transaction_id UUID NOT NULL REFERENCES ledger_transactions (id),
    account_id UUID NOT NULL REFERENCES cash_accounts (id),
    entry_type VARCHAR(10) NOT NULL CHECK (entry_type IN ('DEBIT', 'CREDIT')),
    amount NUMERIC(19, 4) NOT NULL CHECK (amount > 0),
    currency VARCHAR(3) NOT NULL DEFAULT 'USD',
    balance_after NUMERIC(19, 4) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_ledger_entries_account_created_at
    ON ledger_entries (account_id, created_at DESC);

CREATE INDEX idx_ledger_entries_transaction_id
    ON ledger_entries (transaction_id);

-- Seed deterministic USD system control accounts
INSERT INTO cash_accounts (id, user_id, account_type, currency, balance, status, version, updated_at)
VALUES
    ('00000000-0000-7000-8000-000000000001', NULL, 'SYSTEM_CASH_CLEARING', 'USD', 0.0000, 'ACTIVE', 0, NOW()),
    ('00000000-0000-7000-8000-000000000002', NULL, 'SYSTEM_INVESTMENT_POOL', 'USD', 0.0000, 'ACTIVE', 0, NOW()),
    ('00000000-0000-7000-8000-000000000003', NULL, 'SYSTEM_FEE_REVENUE', 'USD', 0.0000, 'ACTIVE', 0, NOW());
