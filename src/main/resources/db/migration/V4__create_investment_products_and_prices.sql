-- V4: Investment product catalog, historical NAV price series, and initial USD sample products

CREATE TABLE investment_products (
    id UUID PRIMARY KEY,
    code VARCHAR(64) NOT NULL UNIQUE,
    name VARCHAR(255) NOT NULL,
    product_type VARCHAR(32) NOT NULL,
    currency VARCHAR(3) NOT NULL DEFAULT 'USD',
    current_nav NUMERIC(19, 8) NOT NULL CHECK (current_nav > 0),
    min_investment_amount NUMERIC(19, 4) NOT NULL CHECK (min_investment_amount > 0),
    fee_bps INTEGER NOT NULL CHECK (fee_bps >= 0 AND fee_bps <= 10000),
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    version BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE product_price_history (
    id UUID PRIMARY KEY,
    product_id UUID NOT NULL REFERENCES investment_products (id),
    nav_price NUMERIC(19, 8) NOT NULL CHECK (nav_price > 0),
    effective_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_product_price_history_product_effective
    ON product_price_history (product_id, effective_at DESC);

-- Seed initial USD sample products across all product types
INSERT INTO investment_products (
    id, code, name, product_type, currency, current_nav, min_investment_amount, fee_bps, status, version, updated_at
)
VALUES
    ('00000000-0000-7000-8000-000000000101', 'SPIKO-MMF-USD', 'Spiko USD Money Market Fund', 'MONEY_MARKET', 'USD', 100.25000000, 10.0000, 10, 'ACTIVE', 0, NOW()),
    ('00000000-0000-7000-8000-000000000102', 'SPIKO-BND-USD', 'Spiko US Treasury Bond Fund', 'BOND', 'USD', 102.50000000, 50.0000, 15, 'ACTIVE', 0, NOW()),
    ('00000000-0000-7000-8000-000000000103', 'SPIKO-MF-USD', 'Spiko Global Balanced Mutual Fund', 'MUTUAL_FUND', 'USD', 125.00000000, 25.0000, 25, 'ACTIVE', 0, NOW()),
    ('00000000-0000-7000-8000-000000000104', 'SPIKO-EQ-USD', 'Spiko US Large Cap Equity ETF', 'EQUITY', 'USD', 210.75000000, 50.0000, 20, 'ACTIVE', 0, NOW()),
    ('00000000-0000-7000-8000-000000000105', 'SPIKO-GLD-USD', 'Spiko Physical Gold Trust', 'GOLD', 'USD', 85.40000000, 25.0000, 30, 'ACTIVE', 0, NOW());

-- Seed matching initial price history points
INSERT INTO product_price_history (id, product_id, nav_price, effective_at)
VALUES
    ('00000000-0000-7000-8000-000000000201', '00000000-0000-7000-8000-000000000101', 100.25000000, NOW()),
    ('00000000-0000-7000-8000-000000000202', '00000000-0000-7000-8000-000000000102', 102.50000000, NOW()),
    ('00000000-0000-7000-8000-000000000203', '00000000-0000-7000-8000-000000000103', 125.00000000, NOW()),
    ('00000000-0000-7000-8000-000000000204', '00000000-0000-7000-8000-000000000104', 210.75000000, NOW()),
    ('00000000-0000-7000-8000-000000000205', '00000000-0000-7000-8000-000000000105', 85.40000000, NOW());
