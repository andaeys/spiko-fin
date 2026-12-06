-- V5: Investment orders and investor portfolio holdings

CREATE TABLE investment_orders (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id),
    product_id UUID NOT NULL REFERENCES investment_products (id),
    side VARCHAR(10) NOT NULL CHECK (side IN ('BUY', 'SELL')),
    units NUMERIC(19, 8) NOT NULL CHECK (units > 0),
    executed_nav NUMERIC(19, 8) NOT NULL CHECK (executed_nav > 0),
    gross_amount NUMERIC(19, 4) NOT NULL CHECK (gross_amount > 0),
    fee_amount NUMERIC(19, 4) NOT NULL CHECK (fee_amount >= 0),
    net_amount NUMERIC(19, 4) NOT NULL CHECK (net_amount > 0),
    currency VARCHAR(3) NOT NULL DEFAULT 'USD',
    status VARCHAR(20) NOT NULL,
    ledger_tx_id UUID NULL REFERENCES ledger_transactions (id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_investment_orders_user_created_at
    ON investment_orders (user_id, created_at DESC);

CREATE INDEX idx_investment_orders_product_id
    ON investment_orders (product_id);

CREATE TABLE portfolio_holdings (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users (id),
    product_id UUID NOT NULL REFERENCES investment_products (id),
    units NUMERIC(19, 8) NOT NULL CHECK (units >= 0),
    avg_cost_basis NUMERIC(19, 8) NOT NULL CHECK (avg_cost_basis >= 0),
    total_cost_basis NUMERIC(19, 4) NOT NULL CHECK (total_cost_basis >= 0),
    realized_pnl NUMERIC(19, 4) NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_portfolio_holdings_user_product UNIQUE (user_id, product_id)
);
