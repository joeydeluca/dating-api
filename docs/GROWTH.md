# Signup return, activity, moderation, testimonials

Additive follow-up to Phase 1/2. Does not change prices, paid entitlements,
Profile Fix checkout, or lifecycle email sending.

## Returning members

Soft-deleted accounts keep their unique email. Signup with that email no
longer dead-ends:

- Active email: same uniqueness failure, now with a clear message pointing
  to login and password reset.
- Closed, not banned: the same generic taken-email message is returned
  (no extra enumeration beyond the existing uniqueness check) **and** a
  restore email is sent. Completing the emailed link sets a password and
  reopens the account. Logging in with the old password also reopens it.
- Banned accounts never restore, never receive restore/reset mail, and
  cannot log in.

Restore does **not** rewrite `is_paid`. Current paid access still comes
from `PaidEntitlementService` (flag + subscription period + grace).

## Public activity

`GET /api/public/site-activity` returns `{windowDays}` and, only when the
count is at least `ACTIVITY_MIN_VISIBLE_COUNT` (default 5),
`recentlyActiveMembers`: distinct non-deleted, non-banned members who
viewed a profile, sent a flirt, or sent a message in the last
`ACTIVITY_WINDOW_DAYS` (default 7). Failures omit the count. No names,
photos, or ids.

## Moderation

`profile_reports` gains `status`, `resolved_at`, `resolution`,
`resolution_note`. Owner APIs (header `X-Admin-Token`):

- `GET /api/admin/reports?status=open`
- `POST /api/admin/reports/{id}/resolve` `{action: dismiss|delete|ban, note}`
- `GET /api/admin/testimonials?status=pending`
- `POST /api/admin/testimonials/{id}/review` `{approve: true|false}`

Token: `MODERATION_ADMIN_TOKEN`, else `WINBACK_ADMIN_TOKEN`. Unset = 403.

Ban sets `is_banned=Y` and `is_deleted=Y`.

## Testimonials

No historical testimonials are published. Members may submit one with
explicit consent. Status starts `pending`. Public
`GET /api/public/testimonials` returns approved + consented rows only
(`displayName`, `body`).

## Schema

`GrowthMigrationRunner` applies additive DDL on startup
(`GROWTH_MIGRATION_ENABLED`, default true). Snapshot RDS before the first
deploy. H2 tests skip the runner.

Manual SQL: `docs/growth-migration.sql`.
