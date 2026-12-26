# Phase 2 — point-of-contact paywall + reprice + Stripe (API)

Branch `phase-2-paywall`. Nothing here merges/deploys itself; pricing
and Stripe ship **off** behind flags. The paywall itself ships on
(it is more generous than the old all-or-nothing gate), with an env
kill switch.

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

Paid member: unlimited. Paid status is now read from the **DB user
row**, not the JWT claim (30-day tokens were stale after both
purchase and lapse).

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

## Pricing

Exact Phase 2 catalog (USD), in `Phase2Pricing.java`:
**1mo $19.99 · 3mo $49.99 ($16.66/mo) · 6mo $79.99 ($13.33/mo,
featured) · 12mo $99.99 ($8.33/mo anchor).** Entry stays ~$19 (the
landing page advertises it); the raise is on longer plans, previously
$9.67/mo and $6.50/mo effective.

Prices are DB-driven (`product_prices`); PayPal IPN validates against
the row named by `item_number`, so the code catalog is never served
directly (synthetic prices would make IPN reject purchases).
`PHASE2_PRICING_ENABLED` defaults **false** and changes nothing alone.

Go-live: apply `docs/phase-2-pricing.sql` (snapshot first; insert new
rows disabled, then one transaction disables old + enables new), set
`PHASE2_PRICING_ENABLED=true`, verify `GET /api/payment/request`,
test a purchase + IPN. If the flag is on but rows don't match the
catalog, the API logs an error and keeps serving DB rows.

Two behaviour changes to know:
- `/api/payment/request` now serves **enabled rows only** (the client
  renders everything it receives). Before deploying, confirm the
  currently-selling prod rows have `is_enabled='Y'` — step 0 of the
  SQL. The response also gains `phase2PricingEnabled` and
  `stripeEnabled` booleans.
- **Grandfathering:** old rows are disabled, never repriced/deleted,
  so existing PayPal subscriptions keep renewing against their
  original row/price/duration. As a second line, `PayPalService`
  accepts a renewal of an existing subscription at no less than its
  historical amount even if its row was repriced in place; a first
  purchase gets no such pass, so the tiny-payment attack still fails.

## Stripe (stub, off)

`STRIPE_ENABLED=false` by default; endpoints return explicit
`501 STRIPE_NOT_ENABLED` / `503 STRIPE_NOT_CONFIGURED` so the client
can hide the card option and keep PayPal.

- `POST /api/payment/stripe/checkout-session` (auth,
  `{productPriceId}`) → `{sessionId, url}`. Hosted Checkout
  (cards + Apple/Google Pay), subscription mode with
  `interval_count` = plan months, inline `price_data` from the DB
  row. No SDK dependency.
- `POST /api/payment/stripe/webhook` — signature verified
  (HMAC-SHA256, 5-min tolerance). `checkout.session.completed`
  validates amount/currency against the DB row, is idempotent on
  session id, records subscription+transaction, sets paid.
  `customer.subscription.deleted` sets unpaid.

Enablement checklist (needs Joey): create Stripe account/products
tax settings, set env `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`,
`STRIPE_SUCCESS_URL`, `STRIPE_CANCEL_URL`, register the webhook URL
in Stripe, test end-to-end in Stripe test mode (checkout, webhook,
cancel, failed renewal), decide dunning/grace behaviour for
`invoice.payment_failed` (not handled yet), then
`STRIPE_ENABLED=true`. **This path has not been exercised against a
real or sandbox Stripe account.**

## Config summary (env wins over properties)

| Env | Default | Effect |
|---|---|---|
| `PAYWALL_ENABLED` | `true` | `false` = legacy unpaid-can't-send |
| `FREE_INTRO_LIMIT` | `1` | free intros per free member, total |
| `PHASE2_PRICING_ENABLED` | `false` | signals new catalog live (SQL first) |
| `STRIPE_ENABLED` | `false` | enables Stripe endpoints |
| `STRIPE_SECRET_KEY` / `STRIPE_WEBHOOK_SECRET` | unset | env only, never in code/properties |
| `STRIPE_SUCCESS_URL` / `STRIPE_CANCEL_URL` | unset | hosted-checkout return URLs |

## Tests

`PaywallServiceTest`, `RecipientProfilePaywallTest` (incl. 402 shape,
free mark-read, DB-paid-beats-JWT), `Phase2PaywallIntegrationTest`
(H2 wiring + intro-count query), `Phase2PricingTest` (catalog,
enabled-only serving), grandfathering cases in
`PayPalServiceValidationTest`, `StripeCheckoutServiceTest`
(disabled/config, signature, completed/duplicate/amount/deleted).
