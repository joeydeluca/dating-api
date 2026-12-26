package com.joe.dating.rest;

import com.joe.dating.domain.entitlement.PaywallDecision;

/**
 * Client-facing entitlement state, so the UI can show "1 free intro"
 * or the contextual paywall before the member composes a message
 * instead of only reacting to a 402 after sending.
 */
public class EntitlementDto {
    private boolean paid;
    private boolean paywallEnabled;
    private int freeIntroLimit;
    private long freeIntrosUsed;
    private long freeIntrosRemaining;
    /** Null on the account-level endpoint; set per-recipient. */
    private Long recipientUserId;
    private Boolean canSendToRecipient;
    /** PaywallDecision.Reason name, per-recipient only. */
    private String reason;

    public static EntitlementDto account(boolean paid, boolean paywallEnabled,
                                         int freeIntroLimit, long freeIntrosUsed) {
        EntitlementDto dto = new EntitlementDto();
        dto.paid = paid;
        dto.paywallEnabled = paywallEnabled;
        dto.freeIntroLimit = freeIntroLimit;
        dto.freeIntrosUsed = freeIntrosUsed;
        dto.freeIntrosRemaining = Math.max(0, freeIntroLimit - freeIntrosUsed);
        return dto;
    }

    public static EntitlementDto forRecipient(boolean paid, boolean paywallEnabled,
                                              Long recipientUserId, PaywallDecision decision) {
        EntitlementDto dto = account(paid, paywallEnabled,
                decision.getFreeIntroLimit(), decision.getFreeIntrosUsed());
        dto.recipientUserId = recipientUserId;
        dto.canSendToRecipient = decision.isAllowed();
        dto.reason = decision.getReason().name();
        return dto;
    }

    public boolean isPaid() { return paid; }
    public boolean isPaywallEnabled() { return paywallEnabled; }
    public int getFreeIntroLimit() { return freeIntroLimit; }
    public long getFreeIntrosUsed() { return freeIntrosUsed; }
    public long getFreeIntrosRemaining() { return freeIntrosRemaining; }
    public Long getRecipientUserId() { return recipientUserId; }
    public Boolean getCanSendToRecipient() { return canSendToRecipient; }
    public String getReason() { return reason; }
}
