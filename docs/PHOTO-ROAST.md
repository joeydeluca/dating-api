# Photo roast

Public endpoint for the Ugly Schmucks comedy photo roast. The model is prompted to be sharp, punchy, and absurd, with low joke scores allowed.

- `GET /api/photo-roast/status` — `{enabled, provider, storesPhotos:false, maxBytes, accept}`
- `POST /api/photo-roast` — multipart field `file` (JPEG or PNG, 5 MB max)

Uses the existing AI Profile settings: `AI_PROFILE_ENABLED`, `AI_API_KEY`, `AI_MODEL`, `AI_BASE_URL`. No new paid service.

Privacy: the photo is decoded in memory, sent to the configured AI provider for the roast, then wiped. It is not written to disk, S3, or the database.

Abuse / cost: JPEG/PNG magic-byte check, 5 MB cap, downscale to 1024px, 6 requests/hour/IP, 12/day/IP, and `PHOTO_ROAST_DAILY_CAP` (default 200) per instance.

`PHOTO_ROAST_MOCK=true` is for local testing only. Leave it unset/false in production.

Rollback: disable by turning off `AI_PROFILE_ENABLED` or revert the merge. The frontend page can stay up and will show a friendly error if scoring is unavailable.
