package com.joe.dating.common;

import com.joe.dating.domain.entitlement.PaywallDecision;

/**
 * Thrown when a free member hits the messaging paywall. Mapped to a
 * structured HTTP 402 body by GlobalExceptionHandler so the client can
 * show the contextual paywall ("Continue conversation with X") and log
 * paywall_viewed with {@code reason} as the trigger.
 */
public class PaywallException extends RuntimeException {

    private final PaywallDecision decision;
    private final Long recipientUserId;

    public PaywallException(PaywallDecision decision, Long recipientUserId) {
        super("Paywall: " + decision.getReason());
        this.decision = decision;
        this.recipientUserId = recipientUserId;
    }

    public PaywallDecision getDecision() {
        return decision;
    }

    public Long getRecipientUserId() {
        return recipientUserId;
    }
}
