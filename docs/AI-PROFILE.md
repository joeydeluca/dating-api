# AI Profile Fix
Enabled 2026-12-26 with Anthropic Claude Haiku.
Enable (EB env): AI_PROFILE_ENABLED=true, AI_API_KEY=<provider key>, AI_MODEL=claude-haiku-4-5, AI_BASE_URL=https://api.anthropic.com/v1 (native Messages API when base contains anthropic.com; otherwise OpenAI-compatible /chat/completions)
Endpoints (auth): GET /api/ai-profile/status, POST /rewrite {text}, POST /first-message {text}
Free: 1 teaser preview (in-memory, resets on restart — persist before scale), then 402 paywall. Paid: full bio+prompts, first-message suggestions.
Rate limit 20/hr/user. Moderation: contact/link/handle/phone blocklist in+out, length, prompt-injection framing.
Rollback: AI_PROFILE_ENABLED=false (instant) or revert merge.
