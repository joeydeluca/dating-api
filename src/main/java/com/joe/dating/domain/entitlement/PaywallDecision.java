package com.joe.dating.domain.entitlement;

/**
 * Outcome of a messaging-entitlement check. {@code reason} is a stable
 * machine-readable code the client keys its paywall UI and analytics
 * (paywall_viewed trigger) off; do not rename values casually.
 */
public class PaywallDecision {

    public enum Reason {
        /** Paid member: unlimited messaging. */
        PAID,
        /** Free member using one of their free intro messages. */
        FREE_INTRO,
        /** Free member's first reply to someone who messaged them first. */
        FREE_REPLY,
        /** Free member already messaged this person; continuing is paid. */
        CONTINUE_CONVERSATION,
        /** Free member has used every free intro; a new intro is paid. */
        FREE_INTRO_LIMIT_REACHED,
        /** Paywall disabled by config: legacy behaviour (unpaid cannot send). */
        LEGACY_UNPAID_BLOCKED
    }

    private final boolean allowed;
    private final Reason reason;
    private final int freeIntroLimit;
    private final long freeIntrosUsed;

    public PaywallDecision(boolean allowed, Reason reason, int freeIntroLimit, long freeIntrosUsed) {
        this.allowed = allowed;
        this.reason = reason;
        this.freeIntroLimit = freeIntroLimit;
        this.freeIntrosUsed = freeIntrosUsed;
    }

    public boolean isAllowed() {
        return allowed;
    }

    public Reason getReason() {
        return reason;
    }

    public int getFreeIntroLimit() {
        return freeIntroLimit;
    }

    public long getFreeIntrosUsed() {
        return freeIntrosUsed;
    }

    public long getFreeIntrosRemaining() {
        return Math.max(0, freeIntroLimit - freeIntrosUsed);
    }
}
