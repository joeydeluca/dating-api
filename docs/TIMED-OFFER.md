# Timed offer: 10% off first period, 30 minutes, once per user

Joey approved: an additional 10% off the **first period of any plan**,
for **30 minutes from the member's first paywall/upgrade view**,
server-set, **once per user ever (v1)**, never resets, renewal at the
regular price.

Discounted first-period prices (10% off, floored to `.99`:
`discounted = ceil(price * 0.9) - 0.01`):

| Plan | Regular | First period |
|---|---|---|
| 1 month | 19.99 | **17.99** |
| 3 months | 49.99 | **44.99** |
| 6 months | 79.99 | **71.99** |
| 12 months | 99.99 | **89.99** |

## Client contract

`GET /api/payment/request` (`PaymentPageData`) gains:

- `offerActive` boolean
- `offerExpiresAtEpochMs` Long — expiry of the member's unredeemed
  offer, whether active or expired; null when there is no
  unredeemed offer to surface (none / redeemed / disabled /
  already paid / table missing). `offerActive=false` with
  `offerExpiresAtEpochMs` in the past is the expired-banner signal;
  null expiry means no banner.
- `offerServerNowEpochMs` long — countdown = expires − serverNow,
  ticked down locally; never trust the device clock for the deadline
- `offerDiscountPercent` int = 10
- each `ProductPrice` gains transient `discountedPrice` Double —
  null unless `offerActive`

Client renders the PayPal subscription form with trial terms
`a1=discountedPrice, p1=durationMonths, t1=M` **only** while
`offerActive` and countdown > 0; `a3/p3/t3` always carry the regular
price/period, `src=1`, `custom=<userId>`, `item_number=<productPriceId>`
as today. After expiry it must render the plain regular form (no
`a1/p1/t1`, `discountedPrice` null) and may show the expired banner
from the past `offerExpiresAtEpochMs`.

The clock starts on the first `GET /api/payment/request` while the
member is **not paid-entitled** (live entitlement check, not the JWT
claim). A paid member viewing upgrade options does not start or see
an offer, so the once-ever offer is not burned. Later views return
the same row; expiry/redeemed never resets.

## IPN validation (PayPal only, existing receiver validation)

`subscr_signup` is now receiver-validated like other state-changing
IPNs. Trial vs regular: `mc_amount1` absent or equal to the regular
price = regular signup, logged and ignored as before.
`mc_amount1` present and different = trial attempt, validated
strictly (`TimedOfferService.validateAndRecordSignup`):

- offer row exists for `custom` user, unredeemed
- `subscr_id` present; a new `subscr_id` before redemption replaces
  the recorded one (abandoned checkout retry), duplicate signup for
  the same validated terms is idempotent
- signup time ≤ `expires_at_ms` + 15 min IPN grace (checkout in
  flight when the countdown hit zero)
- `mc_amount1` = exact discounted price, `mc_amount3` = exact
  regular price, `period1`/`period3` months = plan months
  (`"1 M"` format), currency = product currency, `recurring=1` if
  present

Any mismatch throws, records nothing, credits nothing.

`subscr_payment` below the regular price at exactly the discounted
amount credits only with a validated signup for the same
`subscr_id` + user + product, unredeemed, first transaction for that
subscription; redemption is claimed atomically
(`UPDATE ... WHERE redeemed_at_ms IS NULL`). A discounted renewal
(offer already redeemed) is rejected. Regular-amount payments take
the existing path unchanged, including grandfathering — except the
grandfather floor excludes the discounted first transaction and is
floored at the offer's exact regular amount, so the discount cannot
become the renewal price after an in-place reprice.

Payment before signup (IPN reordering): the exact-discount payment
is stored as pending (`pending_*` columns, loud log, **not**
credited, HTTP 200 as always) and credited when the matching
validated signup arrives. A pending payment that does not match the
validated signup is logged for manual reconciliation, never credited
blindly.

GA purchase value is the actual gross; offer purchases carry
`trigger=timed_offer_10pct` (original paywall trigger preserved as
`paywall_trigger`).

## Flags and deploy sequence

Both flags default **false**:

1. Snapshot RDS. (Never rebuild/terminate the Beanstalk environment:
   RDS is coupled to it.)
2. Deploy API with `TIMED_OFFER_MIGRATION_ENABLED=true` for one
   deploy — creates `timed_offers` only
   (`docs/timed-offer-migration.sql`), verified at startup. Then
   disable the migration flag.
3. Deploy the client rendering the contract above. With
   `TIMED_OFFER_ENABLED=false` the API returns `offerActive=false`,
   `offerExpiresAtEpochMs=null` and regular prices, so client-first
   is also safe.
4. Set `TIMED_OFFER_ENABLED=true`. Offers start on first unpaid
   paywall view from that moment.

Kill switch: `TIMED_OFFER_ENABLED=false` stops starting/surfacing
offers immediately (expiry null too, so no expired banner).
IPN deliberately does **not** check the flag:
already-issued offers (validated signup) are still honoured so a
member mid-checkout gets the price they were shown. A missing
`timed_offers` table likewise degrades to inactive on the payment
page and can never break regular payments.

Rollback: flag off (above). Drop the table only if the feature is
abandoned and no issued offer can still redeem.

## Schema notes

`timed_offers`: `id`, `user_id` UNIQUE (once ever v1), `campaign`,
`started_at_ms`, `expires_at_ms`, `redeemed_at_ms`,
`redeemed_txn_id`, `subscr_id`, `product_price_id`,
`discount_amount`, `regular_amount`, `signup_validated_at_ms`,
`pending_txn_id`, `pending_amount`, `pending_at_ms`,
`pending_subscr_id`, `pending_product_price_id`. All timestamps are
BIGINT epoch milliseconds — no timezone/DST handling anywhere.

## Sandbox proof still needed before enabling

Unit tests cover the validation matrix with synthetic IPNs. Before
`TIMED_OFFER_ENABLED=true` in prod, run one PayPal **sandbox**
subscription with trial terms end to end and confirm: the real
`subscr_signup` field formats (`mc_amount1`, `period1="1 M"`,
`recurring`), signup-then-payment ordering, the discounted first
charge, and that the sandbox renewal is scheduled at `a3` regular.
No sandbox credentials were used in this PR.
