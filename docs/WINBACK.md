# Win-back / lifecycle — built flags-off (2026-12-26)

## Historical consent evidence (exact)
- Join-completion checkbox: "I have read and agree to the Terms & Conditions
  and Privacy Policy, and I am at least 18 years old." (`agreeToTerms`,
  transient, not persisted; no marketing wording, no separate checkbox.)
- Privacy policy (`src/assets/static/privacy.html`, since 2020-11-11):
  "By using our website, you hereby consent to our Privacy Policy" and use
  includes "marketing and promotional purposes" / "Send you emails".
- Verdict: bundled privacy-policy consent, NOT Mailgun-AUP express opt-in.
  Historical users stay `marketing_consent_status='none'`, never emailed
  marketing by this system. No backfill.

## What was built
- Express opt-in: unchecked signup checkbox + Settings toggle, wording
  v1-2026-12 "Email me occasional Ugly Schmucks news, tips and offers.
  Unsubscribe anytime." Status/timestamp/source/wording stored.
- Lifecycle drip (opted-in only): Day1 incomplete/photo, Day3 real
  near-count (skip 0), Day7 first-intro (skip if messaged), Day14 value
  (skip paid), Day30 win-back inactive (skip active/paid). Idempotent
  email_sends, suppression check, quota 8000/mo + daily cap 2000,
  auto-pause thresholds under Mailgun AUP, UTM, lifecycle one-click
  unsubscribe (separate from alert unsubscribe), click tracking off.
- Admin counts/dry-run: GET /api/admin/winback/counts,
  POST /api/admin/winback/dry-run, header X-Admin-Token =
  WINBACK_ADMIN_TOKEN (403 when unset). Counts only.

## Deploy sequence (additive, flags off)
1. RDS snapshot. 2. EB env WINBACK_MIGRATION_ENABLED=true, deploy API,
   health Ok, set false. 3. Deploy client. 4. Verify signup/settings.
Sending stays OFF until Joey sets WINBACK_MAILING_ADDRESS +
WINBACK_ENABLED=true + WINBACK_LIFECYCLE_ENABLED=true.

## Joey-only remaining
Mailing address, admin token value, enable decision, news. subdomain/DNS
+ Mailgun plan check, suppression import, historical-pool consent path
(Mailgun compliance ask / other sender) if he wants old users mailed.
