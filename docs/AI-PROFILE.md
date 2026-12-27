# AI Profile Fix
Flags OFF. No LLM key yet, no spend.
Enable (EB env): AI_PROFILE_ENABLED=true, AI_API_KEY=<provider key>, AI_MODEL=<model>, AI_BASE_URL=<OpenAI-compatible base, default https://api.openai.com/v1>
Endpoints (auth): GET /api/ai-profile/status, POST /rewrite {text}, POST /first-message {text}
Free: 1 teaser preview (in-memory, resets on restart — persist before scale), then 402 paywall. Paid: full bio+prompts, first-message suggestions.
Rate limit 20/hr/user. Moderation: contact/link/handle/phone blocklist in+out, length, prompt-injection framing.
Rollback: AI_PROFILE_ENABLED=false (instant) or revert merge.
