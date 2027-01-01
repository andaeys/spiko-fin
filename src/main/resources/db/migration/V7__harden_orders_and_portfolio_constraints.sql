-- V7: Harden investment_orders integrity constraints and persist currency on portfolio_holdings

-- investment_orders: enforce valid statuses, ISO currency codes, arithmetic net-amount invariants,
-- ledger linkage for executed orders, and add a partial index for ledger reconciliation lookups.
ALTER TABLE investment_orders
    ADD CONSTRAINT chk_investment_orders_status
        CHECK (status IN ('EXECUTED', 'REJECTED')),
    ADD CONSTRAINT chk_investment_orders_currency
        CHECK (currency ~ '^[A-Z]{3}$'),
    ADD CONSTRAINT chk_investment_orders_net_amount
        CHECK (
            (side = 'BUY' AND net_amount = gross_amount + fee_amount)
            OR (side = 'SELL' AND net_amount = gross_amount - fee_amount)
        ),
    ADD CONSTRAINT chk_investment_orders_executed_ledger_tx
        CHECK (status <> 'EXECUTED' OR ledger_tx_id IS NOT NULL);

CREATE INDEX idx_investment_orders_ledger_tx_id
    ON investment_orders (ledger_tx_id)
    WHERE ledger_tx_id IS NOT NULL;

-- portfolio_holdings: persist authoritative currency directly on the holding row,
-- backfill existing rows from investment_products, and enforce currency & zero-unit invariants.
ALTER TABLE portfolio_holdings
    ADD COLUMN currency VARCHAR(3) NOT NULL DEFAULT 'USD';

UPDATE portfolio_holdings ph
SET currency = p.currency
FROM investment_products p
WHERE p.id = ph.product_id;

ALTER TABLE portfolio_holdings
    ADD CONSTRAINT chk_portfolio_holdings_currency
        CHECK (currency ~ '^[A-Z]{3}$'),
    ADD CONSTRAINT chk_portfolio_holdings_zero_unit_consistency
        CHECK (units > 0 OR (avg_cost_basis = 0 AND total_cost_basis = 0));
