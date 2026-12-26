package com.joe.dating.domain.entitlement;

import com.joe.dating.domain.message.MessageRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Phase 2 point-of-contact paywall (see docs/PHASE-2.md).
 *
 * Rules for a free (unpaid) member:
 *   - Browse / like (flirt) / favourite / receive messages / read and
 *     mark-read received messages: always free (enforced elsewhere by
 *     simply not gating those endpoints).
 *   - Intro: the first message to a person who has never messaged them
 *     is free while they have used fewer than {@code freeIntroLimit}
 *     intros in total (default 1). A total cap, not per-recipient, is
 *     the anti-spam choice: one genuine intro, not a free blast to
 *     every profile. Raise FREE_INTRO_LIMIT (e.g. to 3) without a
 *     deploy if 1 proves too stingy.
 *   - Reply: the first reply to a person who messaged them first is
 *     free and does not consume an intro. The recipient chose them, so
 *     this is liquidity, not spam, and it gives paid senders a real
 *     answer.
 *   - Continue: any further message to a person they have already
 *     messaged requires paid. This is the paywall moment, aimed at a
 *     specific person ("Continue conversation with X").
 *
 * Paid members are unlimited. Paid status must be read from the DB
 * user row, not the JWT claim (tokens live 30 days, so the claim is
 * stale in both directions after purchase/lapse).
 *
 * Kill switch: PAYWALL_ENABLED=false restores the legacy rule
 * (unpaid cannot send at all) without a code change.
 */
@Component
public class PaywallService {

    private final MessageRepository messageRepository;
    private final boolean enabled;
    private final int freeIntroLimit;

    public PaywallService(MessageRepository messageRepository,
                          @Value("${PAYWALL_ENABLED:${paywall.enabled:true}}") boolean enabled,
                          @Value("${FREE_INTRO_LIMIT:${paywall.free-intro-limit:1}}") int freeIntroLimit) {
        this.messageRepository = messageRepository;
        this.enabled = enabled;
        this.freeIntroLimit = Math.max(0, freeIntroLimit);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int getFreeIntroLimit() {
        return freeIntroLimit;
    }

    public long freeIntrosUsed(Long userId) {
        Long used = messageRepository.countFreeIntrosUsed(userId);
        return used == null ? 0 : used;
    }

    /**
     * @param paid DB paid status of the sender (not the JWT claim)
     */
    public PaywallDecision checkSend(Long senderId, Long recipientId, boolean paid) {
        if (paid) {
            return new PaywallDecision(true, PaywallDecision.Reason.PAID, freeIntroLimit, 0);
        }
        if (!enabled) {
            return new PaywallDecision(false, PaywallDecision.Reason.LEGACY_UNPAID_BLOCKED,
                    freeIntroLimit, freeIntrosUsed(senderId));
        }

        long alreadySentToRecipient = messageRepository.countByFromUserIdAndToUserId(senderId, recipientId);
        if (alreadySentToRecipient > 0) {
            // They have had their free first word with this person.
            return new PaywallDecision(false, PaywallDecision.Reason.CONTINUE_CONVERSATION,
                    freeIntroLimit, freeIntrosUsed(senderId));
        }

        long receivedFromRecipient = messageRepository.countByFromUserIdAndToUserId(recipientId, senderId);
        if (receivedFromRecipient > 0) {
            return new PaywallDecision(true, PaywallDecision.Reason.FREE_REPLY,
                    freeIntroLimit, freeIntrosUsed(senderId));
        }

        long introsUsed = freeIntrosUsed(senderId);
        if (introsUsed < freeIntroLimit) {
            return new PaywallDecision(true, PaywallDecision.Reason.FREE_INTRO,
                    freeIntroLimit, introsUsed);
        }
        return new PaywallDecision(false, PaywallDecision.Reason.FREE_INTRO_LIMIT_REACHED,
                freeIntroLimit, introsUsed);
    }
}
