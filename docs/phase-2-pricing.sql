-- Phase 2 pricing: $19.99/1mo, $49.99/3mo, $79.99/6mo (featured),
-- $99.99/12mo USD. Catalog source of truth: Phase2Pricing.java.
--
-- DO NOT RUN BLINDLY. This changes what new buyers are charged.
-- Runbook (docs/PHASE-2.md):
--   1. Snapshot/backup the DB first (RDS snapshot). Never rebuild or
--      terminate the Beanstalk environment; RDS is coupled to it.
--   2. Inspect current rows (step 0) and confirm which are enabled.
--      PaymentResource now serves enabled rows only, and the client
--      renders everything it is given -- if a currently-selling row
--      has is_enabled <> 'Y', fix that before deploying Phase 2 code.
--   3. Run step 1 (inserts new rows DISABLED; no user-visible change).
--   4. In one transaction run step 2 (disable old, enable new).
--   5. Set PHASE2_PRICING_ENABLED=true and verify
--      GET /api/payment/request shows exactly the 4 new prices.
--   6. Test a PayPal sandbox/live purchase + IPN before announcing.
--
-- Grandfathering: old rows are DISABLED, never repriced or deleted.
-- Existing PayPal subscriptions renew with item_number = their
-- original row id, so IPN keeps validating against the original
-- price/duration. PayPalService also accepts a renewal at its
-- historical amount if a row was repriced in place by mistake.

-- Step 0: inspect.
SELECT id, durration_text, price, currency, durration_days,
       position_weight, is_featured, is_enabled
FROM product_prices ORDER BY position_weight DESC;

-- Step 1: insert Phase 2 rows disabled (idempotent: skips a row if
-- an identical price+duration row already exists).
INSERT INTO product_prices
  (durration_text, price, currency, durration_days, position_weight, is_featured, is_enabled)
SELECT '1 Month', 19.99, 'USD', 30, 4, 'N', 'N'
WHERE NOT EXISTS (SELECT 1 FROM product_prices WHERE price = 19.99 AND durration_days = 30);

INSERT INTO product_prices
  (durration_text, price, currency, durration_days, position_weight, is_featured, is_enabled)
SELECT '3 Months', 49.99, 'USD', 90, 3, 'N', 'N'
WHERE NOT EXISTS (SELECT 1 FROM product_prices WHERE price = 49.99 AND durration_days = 90);

INSERT INTO product_prices
  (durration_text, price, currency, durration_days, position_weight, is_featured, is_enabled)
SELECT '6 Months', 79.99, 'USD', 180, 2, 'Y', 'N'
WHERE NOT EXISTS (SELECT 1 FROM product_prices WHERE price = 79.99 AND durration_days = 180);

INSERT INTO product_prices
  (durration_text, price, currency, durration_days, position_weight, is_featured, is_enabled)
SELECT '12 Months', 99.99, 'USD', 360, 1, 'N', 'N'
WHERE NOT EXISTS (SELECT 1 FROM product_prices WHERE price = 99.99 AND durration_days = 360);

-- Step 2: go live. REVIEW the ids from step 0/1 first; the WHERE
-- clauses below match on price+duration, so confirm no unrelated row
-- shares those values. Run as one transaction.
-- START TRANSACTION;
-- UPDATE product_prices SET is_enabled = 'N' WHERE is_enabled = 'Y';
-- UPDATE product_prices SET is_enabled = 'Y'
--  WHERE (price = 19.99 AND durration_days = 30)
--     OR (price = 49.99 AND durration_days = 90)
--     OR (price = 79.99 AND durration_days = 180)
--     OR (price = 99.99 AND durration_days = 360);
-- COMMIT;

-- Rollback: disable the Phase 2 rows, re-enable the exact old row
-- ids recorded in step 0, set PHASE2_PRICING_ENABLED=false.
-- START TRANSACTION;
-- UPDATE product_prices SET is_enabled = 'N'
--  WHERE (price = 19.99 AND durration_days = 30)
--     OR (price = 49.99 AND durration_days = 90)
--     OR (price = 79.99 AND durration_days = 180)
--     OR (price = 99.99 AND durration_days = 360);
-- UPDATE product_prices SET is_enabled = 'Y' WHERE id IN (/* old ids from step 0 */);
-- COMMIT;
