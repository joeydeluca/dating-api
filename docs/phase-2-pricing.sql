-- Phase 2 pricing: $19.99/1mo, $49.99/3mo (featured), $79.99/6mo,
-- $99.99/12mo USD. Approved by Joey 2026-12-26. Catalog source of
-- truth: Phase2Pricing.java. PayPal is the only processor (Stripe
-- cannot serve online dating; stub removed 2026-12-26).
--
-- PREFERRED ROUTE: gated startup runner (Phase2PricingRunner),
-- following the Phase 1 pattern, so no prod DB credentials are
-- handled outside Beanstalk:
--   1. RDS snapshot (confirm completed) -- GATE. Never rebuild or
--      terminate DatingApiPrd-env3; RDS is coupled to it.
--   2. Deploy Phase 2 API with all pricing flags OFF. Verify health
--      + GET /api/payment/request still shows old prices, and that
--      currently-selling rows have is_enabled='Y' (the API now
--      serves enabled rows only).
--   3. Set PHASE2_PRICING_SEED_ENABLED=true (EB config update =
--      restart; runner inserts the 4 rows below DISABLED before
--      serving traffic, fails startup on duplicates/mismatch).
--      Verify log "seed complete" + rows present disabled.
--   4. Set PHASE2_PRICING_SEED_ENABLED=false.
--   5. Set PHASE2_PRICING_FLIP_ENABLED=true (restart; one atomic
--      UPDATE enables Phase 2 rows, disables every other row;
--      logs previously-enabled ids = rollback record; verifies the
--      enabled set equals the catalog exactly, else fails startup).
--   6. Verify GET /api/payment/request = exactly
--      19.99 / 49.99 / 79.99 / 99.99. Set PHASE2_PRICING_ENABLED=true
--      and PHASE2_PRICING_FLIP_ENABLED=false. Flip the client flag.
--   7. Test purchase + IPN (sandbox or a real $19.99 + refund):
--      is_paid flips, subscription end_date ~31d out, cancel keeps
--      access until period end.
--
-- This file is the exact manual equivalent / fallback. DO NOT RUN
-- BLINDLY: step 2 changes what new buyers are charged.
--
-- Grandfathering: old rows are DISABLED, never repriced or deleted.
-- Existing PayPal subscriptions renew with item_number = their
-- original row id, so IPN keeps validating against the original
-- price/duration. PayPalService also accepts a renewal at its
-- historical amount if a row was repriced in place by mistake.
--
-- No PayPal plan/product creation is needed: checkout is the classic
-- _xclick-subscriptions button built by the client from DB rows
-- (item_number=product_prices.id, a3=price, p3=durationDays/30
-- months, t3=M, currency_code=currency, custom=userId). New rows
-- therefore sell at the new prices automatically once enabled.
-- durationDays is calendar-safe (31/92/184/366, not 30/90/180/360):
-- p3 still yields 1/3/6/12 months, but end_date = payment + days no
-- longer expires 5-6 days before an annual renewal charge.

-- Step 0: inspect. Record the enabled ids (rollback record) and
-- confirm selling rows have is_enabled='Y'.
SELECT id, durration_text, price, currency, durration_days,
       position_weight, is_featured, is_enabled
FROM product_prices ORDER BY position_weight DESC;

-- Step 1: insert Phase 2 rows disabled (idempotent).
INSERT INTO product_prices
  (durration_text, price, currency, durration_days, position_weight, is_featured, is_enabled)
SELECT '1 Month', 19.99, 'USD', 31, 4, 'N', 'N'
WHERE NOT EXISTS (SELECT 1 FROM product_prices
                  WHERE price = 19.99 AND durration_days = 31 AND currency = 'USD');

INSERT INTO product_prices
  (durration_text, price, currency, durration_days, position_weight, is_featured, is_enabled)
SELECT '3 Months', 49.99, 'USD', 92, 3, 'Y', 'N'
WHERE NOT EXISTS (SELECT 1 FROM product_prices
                  WHERE price = 49.99 AND durration_days = 92 AND currency = 'USD');

INSERT INTO product_prices
  (durration_text, price, currency, durration_days, position_weight, is_featured, is_enabled)
SELECT '6 Months', 79.99, 'USD', 184, 2, 'N', 'N'
WHERE NOT EXISTS (SELECT 1 FROM product_prices
                  WHERE price = 79.99 AND durration_days = 184 AND currency = 'USD');

INSERT INTO product_prices
  (durration_text, price, currency, durration_days, position_weight, is_featured, is_enabled)
SELECT '12 Months', 99.99, 'USD', 366, 1, 'N', 'N'
WHERE NOT EXISTS (SELECT 1 FROM product_prices
                  WHERE price = 99.99 AND durration_days = 366 AND currency = 'USD');

-- Verify seed: exactly 4 rows, all disabled (before flip).
SELECT id, durration_text, price, durration_days, is_featured, is_enabled
FROM product_prices
WHERE (price = 19.99 AND durration_days = 31)
   OR (price = 49.99 AND durration_days = 92)
   OR (price = 79.99 AND durration_days = 184)
   OR (price = 99.99 AND durration_days = 366);

-- Step 2: go live. REVIEW ids from step 0/1 first. One atomic
-- statement (same as the runner).
-- UPDATE product_prices SET is_enabled = CASE WHEN
--      (price = 19.99 AND durration_days = 31 AND currency = 'USD')
--   OR (price = 49.99 AND durration_days = 92 AND currency = 'USD')
--   OR (price = 79.99 AND durration_days = 184 AND currency = 'USD')
--   OR (price = 99.99 AND durration_days = 366 AND currency = 'USD')
--   THEN 'Y' ELSE 'N' END;

-- Verify flip: exactly the 4 Phase 2 rows enabled.
-- SELECT id, durration_text, price, durration_days FROM product_prices
-- WHERE is_enabled = 'Y' ORDER BY position_weight DESC;

-- Rollback: disable Phase 2 rows, re-enable exact old ids from
-- step 0 (or the runner flip log), PHASE2_PRICING_ENABLED=false,
-- client flag off. Subscribers on either set keep renewing against
-- their own row either way.
-- START TRANSACTION;
-- UPDATE product_prices SET is_enabled = 'N'
--  WHERE (price = 19.99 AND durration_days = 31)
--     OR (price = 49.99 AND durration_days = 92)
--     OR (price = 79.99 AND durration_days = 184)
--     OR (price = 99.99 AND durration_days = 366);
-- UPDATE product_prices SET is_enabled = 'Y' WHERE id IN (/* old ids */);
-- COMMIT;
