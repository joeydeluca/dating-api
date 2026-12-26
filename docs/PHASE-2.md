# Phase 2 — point-of-contact paywall + reprice (API, PayPal only)

Branch `phase-2-paywall`. Nothing here merges/deploys itself;
pricing ships **off** behind flags. The paywall itself ships on
(it is more generous than the old all-or-nothing gate), with an env
kill switch. Joey approved 2026-12-26: prices below, 1 free intro,
cancel = access until period end. **Stripe removed 2026-12-26 per
Joey (Stripe cannot serve online dating)** — stub code, endpoints,
config and tests deleted; PayPal is the only processor. No Stripe
account/keys steps exist.

## Entitlement design (chosen, documented)

Free member:
- **Browse / flirt (like) / favourite / receive / read / mark-read:**
  free, always. (Mark-read previously blocked unpaid; that gate is
  removed — the paywall is on sending, not on reading what someone
  sent you.)
- **1 free intro total** (`FREE_INTRO_LIMIT`, default 1): first
  message to a person who has never messaged them. A *total* cap, not
  per-recipient, is the anti-spam choice — per-recipient would be a
  free blast to every profile. If 1 proves too stingy (first-message
  rate down >20%, per the deep-dive kill criteria), raise
  `FREE_INTRO_LIMIT=3` in the Beanstalk env, no deploy needed.
- **First reply free, per inbound conversation**, and it does not
  consume the intro: the other person chose them, so this is
  liquidity (paid senders get a real answer), not spam.
- **Continuing any conversation they have already messaged in:
  paid.** This is the paywall moment, aimed at a specific person
  ("Continue conversation with X").

Paid member: unlimited. Paid status is read from the **DB**, not
the JWT claim (30-day tokens were stale after both purchase and
lapse), via `PaidEntitlementService` — see Cancel / expiry below.

Notes / edges:
- Intros are counted from message history (conversations the user
  started), so a lapsed payer does not get a fresh free intro, and
  existing free members who somehow already sent messages count those.
- Empty messages are rejected (400) before they can burn the intro;
  messaging yourself is rejected.
- Kill switch: `PAYWALL_ENABLED=false` restores legacy behaviour
  (unpaid cannot send, plain 403).

## Client contract

Send: `POST /api/recipient-profile/{id}/message` — unchanged on
success. On paywall: **HTTP 402** with a structured body:

```json
{
  "error": "PAYWALL",
  "reason": "CONTINUE_CONVERSATION",
  "message": "Upgrade to continue messaging.",
  "recipientUserId": 123,
  "freeIntroLimit": 1,
  "freeIntrosUsed": 1,
  "freeIntrosRemaining": 0,
  "upgradePath": "/upgrade"
}
```

`reason` is `CONTINUE_CONVERSATION` or `FREE_INTRO_LIMIT_REACHED`.
Client should: show the contextual paywall (person's name for
CONTINUE_CONVERSATION), log GA `paywall_viewed` with
`trigger=<reason>`, and `checkout_started` / `purchase` from the
upgrade page as already instrumented.

Pre-checks (render state before composing):
- `GET /api/recipient-profile/entitlement` →
  `{paid, paywallEnabled, freeIntroLimit, freeIntrosUsed, freeIntrosRemaining}`
- `GET /api/recipient-profile/{id}/entitlement` → same plus
  `{recipientUserId, canSendToRecipient, reason}` where reason is
  `PAID | FREE_INTRO | FREE_REPLY | CONTINUE_CONVERSATION |
  FREE_INTRO_LIMIT_REACHED | LEGACY_UNPAID_BLOCKED`.

## Cancel / expiry (access until period end)

Approved policy: cancelling keeps access until the end of the
period already paid for. Mechanics:

- `subscr_cancel`: if `subscriptions.end_date` (+ grace) is still in
  the future, `is_paid` stays `Y` and access continues. If the
  period already ended (or no end_date is known), unpay now.
- Expiry enforcement is at read time in `PaidEntitlementService`:
  paid ⇔ `is_paid='Y'` AND (no end_date known OR latest
  end_date + `PAID_GRACE_DAYS` ≥ now). Past that, the member is
  unpaid and the stale flag is lazily flipped to `N` (+ cache
  evict), so paywall, entitlement endpoints, payment-status, login
  / refresh / chat JWT claims all converge with no scheduled job.
  No subscription row / null end_date trusts the flag (legacy or
  comped accounts are not cut by a missing row).
- `subscr_eot`: unpay, unless a newer payment already pushed
  end_date into the future (resubscribe) — then the old sub's eot
  is ignored.
- Refund / reversal: immediate unpay, mid-period, no grace
  (flag `N` wins over a future end_date everywhere).
- `Canceled_Reversal`: restore paid only if the period has not
  ended (or end_date unknown); never resurrect an expired period.
- `subscr_failed`: logged loudly, no state change; PayPal retries
  inside the grace window, then expiry/eot applies.
- Every state-changing IPN (payment, cancel, eot, refund,
  reversal, canceled reversal) validates `receiver_email` against
  the configured merchant. The notify_url is public; without this,
  anyone could point their own subscription's IPNs at us with
  `custom=<victimId>` to unpay or free-pay arbitrary accounts.
- Grace `PAID_GRACE_DAYS=5` (default): PayPal charges every p3
  calendar months but grandfathered rows are 30/90/180 days — up to
  4 days short of a 6-calendar-month period — so without grace an
  active 6-month subscriber would be paywalled before each renewal
  IPN. Cost: a cancelled member keeps access until end_date+5d.
  Set `0` only once no 30/90/180-day subscriptions remain.
- A payment never shortens `end_date` (early renewal / buying a
  shorter plan while a longer period remains), and the reused
  subscription row now always records the current PayPal
  `subscr_id` (resubscribes previously left a dead id, breaking
  cancel resolution and grandfather lookup).

## Pricing

Exact Phase 2 catalog (USD), in `Phase2Pricing.java`, approved by
Joey 2026-12-26: **1mo $19.99 · 3mo $49.99 ($16.66/mo, featured /
"Most popular") · 6mo $79.99 ($13.33/mo) · 12mo $99.99
($8.33/mo, "Best value" anchor).**

`durationDays` is calendar-safe **31/92/184/366** (not
30/90/180/360): the client builds the classic PayPal
`_xclick-subscriptions` button from DB rows
(`item_number=product_prices.id`, `a3=price`,
`p3=durationDays/30` months → still 1/3/6/12, `t3=M`,
`currency_code`, `custom=userId`), so **no PayPal plan/product
creation is needed** — enabled rows sell at the new prices
automatically. But `end_date = payment + durationDays`, and 360d
would expire annual access 5–6 days before the 12-month renewal
charge; 366 covers a leap year.

Prices are DB-driven (`product_prices`); PayPal IPN validates
against the row named by `item_number`, so the code catalog is
never served directly (synthetic prices would make IPN reject
purchases). `PHASE2_PRICING_ENABLED` defaults **false** and changes
nothing alone. `/api/payment/request` serves **enabled rows only**
(the client renders everything it receives) and reports
`phase2PricingEnabled`. If the flag is on but the enabled set is
not exactly the catalog (missing row OR leftover old row), the API
logs an error and keeps serving DB rows.

**Grandfathering:** old rows are disabled, never repriced/deleted,
so existing PayPal subscriptions keep renewing against their
original row/price/duration. As a second line, `PayPalService`
accepts a renewal of an existing subscription at no less than its
historical amount even if its row was repriced in place; a first
purchase gets no such pass, so the tiny-payment attack still fails.

### Launch sequence (separate approval; snapshot first)

Gated runner `Phase2PricingRunner` (Phase 1 pattern; both flags
default off, idempotent, fail-startup on mismatch/duplicate/mixed
state; manual SQL equivalent in `docs/phase-2-pricing.sql`):

1. RDS snapshot, confirmed. Never rebuild/terminate
   DatingApiPrd-env3 (RDS coupled).
2. Merge/deploy API with all pricing flags OFF. Verify health,
   `/api/payment/request` = old prices, selling rows
   `is_enabled='Y'`. (Paywall + cancel-grace behaviour go live
   here; prices unchanged.)
3. `PHASE2_PRICING_SEED_ENABLED=true` → restart inserts 4 new rows
   **disabled**; verify log/rows; set flag back to `false`.
4. `PHASE2_PRICING_FLIP_ENABLED=true` → restart runs one atomic
   UPDATE (new enabled, all else disabled), logs previously
   enabled ids (rollback record), verifies enabled set = catalog;
   set flag back to `false`.
5. `PHASE2_PRICING_ENABLED=true` + client flag flip together.
   Verify `/api/payment/request` = exactly the 4 new prices.
6. Test purchase + IPN (sandbox, or real $19.99 + refund): paid
   flips, end_date ≈ +31d, cancel keeps access to period end,
   refund unpays immediately.

Rollback: client flag off + `PHASE2_PRICING_ENABLED=false`, then
SQL in `docs/phase-2-pricing.sql` (disable Phase 2 rows, re-enable
the recorded old ids). Subscribers on either price set keep
renewing against their own row. Paywall kill switch:
`PAYWALL_ENABLED=false` (legacy gate; note cancel-grace expiry
still applies to payment-status/JWT).

## Config summary (env wins over properties)

| Env | Default | Effect |
|---|---|---|
| `PAYWALL_ENABLED` | `true` | `false` = legacy unpaid-can't-send |
| `FREE_INTRO_LIMIT` | `1` | free intros per free member, total |
| `PAID_GRACE_DAYS` | `5` | days past end_date access continues (renewal drift/dunning) |
| `PHASE2_PRICING_ENABLED` | `false` | signals new catalog live (flip first) |
| `PHASE2_PRICING_SEED_ENABLED` | `false` | launch window only: insert new rows disabled |
| `PHASE2_PRICING_FLIP_ENABLED` | `false` | launch window only: atomic enable-new/disable-old |

## Tests

`PaywallServiceTest`, `RecipientProfilePaywallTest` (incl. 402
shape, free mark-read, DB-paid-beats-JWT),
`Phase2PaywallIntegrationTest` (H2 wiring + intro-count query),
`PaidEntitlementServiceTest` (flag/period/grace/lazy-flip),
`Phase2PricingTest` (catalog, calendar-safe days, exact enabled
set, enabled-only serving), `Phase2PricingRunnerTest`
(seed/flip/idempotent/mixed-state), grandfathering + cancel/eot/
refund/reversal/canceled-reversal/receiver/annual cases in
`PayPalServiceValidationTest`. Stripe tests removed with the stub.
