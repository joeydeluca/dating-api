# Photo rating (public entertainment tool)

Public endpoint: `POST /api/photo-rating` with multipart field `file`.

- No login.
- JPEG or PNG only, 5 MB max, 80–4096 px.
- Rate limit: 8 requests / hour / IP and 180 / hour globally (in-memory, same limiter as login).
- Photos are read into memory, scored, then discarded. Nothing is stored in S3 or the database.
- Production scoring uses the existing AWS Rekognition account already used for member-photo moderation (`DetectModerationLabels` + `DetectFaces` on image bytes).
- Age, gender, and other sensitive Rekognition attributes are ignored and never returned.
- Score is entertainment based on lighting, sharpness, framing, and expression — not a beauty measurement.
- Kill switch: `PHOTO_RATING_ENABLED=false`.
- Local-only fallback: `PHOTO_RATING_LOCAL_FALLBACK=true` (pixel analysis, not for production).

Enable Rekognition on the Elastic Beanstalk instance role (already required for photo moderation). No new paid vendor.

Rollback: set `PHOTO_RATING_ENABLED=false` or revert the merge.
