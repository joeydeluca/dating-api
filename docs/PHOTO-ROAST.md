# Photo roast

Public endpoint for the Ugly Schmucks comedy photo roast. The model is prompted to be sharp, punchy, and absurd, with low joke scores allowed.

- `GET /api/photo-roast/status` — `{enabled, provider, storesPhotos:false, shareEnabled, shareRetentionDays, maxBytes, accept}`
- `POST /api/photo-roast` — multipart field `file` (JPEG or PNG, 5 MB max). The photo is scored and discarded. The response includes a short-lived `shareProof`.
- `POST /api/photo-roast/share` — multipart `file`, `shareProof`, `result`, `consent=true`. Stores the photo only after the user opts in.
- `GET /api/photo-roast/share/{token}` — shared score and roast
- `GET /api/photo-roast/share/{token}/photo` — shared JPEG, EXIF stripped
- `GET /api/photo-roast/share/{token}/preview` — 1200x630 branded preview card (photo, score, headline, Ugly Schmucks URL). Served by the API; the share bucket stays private.
- `GET /api/photo-roast/share/{token}/card` — HTML card with roast-specific Open Graph tags and `twitter:card=summary_large_image`. Missing or expired tokens return the generic photo-roast preview.

Social crawlers that open `https://www.uglyschmucks.com/photo-roast?share=<token>` are redirected by the frontend CloudFront function to the card URL. Normal browsers still receive the Angular app.

Uses the existing AI Profile settings: `AI_PROFILE_ENABLED`, `AI_API_KEY`, `AI_MODEL`, `AI_BASE_URL`. No new paid service.

Privacy: scoring decodes the photo in memory, sends it to the configured AI provider, then wipes it. A photo is stored only if the user chooses to share it. Shared photos use unguessable tokens, are re-encoded as JPEG to strip location and other EXIF metadata, and expire after 30 days. Expired shares are deleted on read and by an hourly cleanup.

Storage: set `PHOTO_ROAST_SHARE_SECRET` and `PHOTO_ROAST_SHARE_BUCKET` to a new private bucket in the API account. Do not use `dating-bucket` or `trojan-faces`. Local testing can use `PHOTO_ROAST_SHARE_DIR` instead of S3. If neither store is configured, photo sharing stays off and score-only links still work.

Abuse / cost: JPEG/PNG magic-byte check, 5 MB cap, downscale to 1024px, 6 roast requests/hour/IP, 12/day/IP, the same limits for creating shares, a share-count cap (`PHOTO_ROAST_SHARE_MAX`, default 500), and `PHOTO_ROAST_DAILY_CAP` (default 200) per instance.

`PHOTO_ROAST_MOCK=true` is for local testing only. Leave it unset/false in production.

Deploy order: deploy this API before the frontend that creates photo share links. Creating the private share bucket is a separate infrastructure step and is not part of this change.

Rollback: disable photo sharing by unsetting `PHOTO_ROAST_SHARE_BUCKET` / `PHOTO_ROAST_SHARE_DIR`, or revert the merge. Scoring can stay up if sharing is off.
