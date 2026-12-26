package com.joe.dating.domain.entitlement;

import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.payment.Subscription;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.List;

/**
 * Single source of truth for "is this member paid right now?"
 * (Phase 2, docs/PHASE-2.md).
 *
 * Joey's approved policy (2026-12-26): cancelling a PayPal
 * subscription keeps access until the end of the period already
 * paid for; it does not cut access immediately. That only works if
 * expiry is enforced somewhere, because a cancelled subscription
 * sends no further payment IPN. Enforcement is here, at read time:
 *
 *   paid  <=>  users.is_paid = 'Y'
 *              AND (no subscription end_date is known
 *                   OR latest end_date + grace >= now)
 *
 * - is_paid='N' always wins, even with a future end_date: refund /
 *   reversal IPNs flip it immediately, and that must revoke access
 *   mid-period.
 * - No subscription row / null end_date: trust is_paid. Legacy or
 *   manually-comped accounts must not be cut off by a missing row;
 *   payer reconciliation owns those, not the paywall.
 * - End date in the past (beyond grace): unpaid, and the stale
 *   is_paid flag is lazily flipped to 'N' (+ cache evict) so search
 *   ordering, JWT claims at next login, and payment-status all
 *   converge without a scheduled job. subscr_eot does the same flip
 *   eagerly when PayPal sends it; this is the backstop for missed
 *   IPNs, failed renewals, and cancellations (which deliberately do
 *   NOT flip the flag while the period is still running).
 *
 * Grace (PAID_GRACE_DAYS, default 5): PayPal charges every p3
 * calendar months, but end_date is payment-date + duration_days,
 * and the grandfathered rows use 30/90/180 days -- up to 4 days
 * short of a 6-calendar-month period. Without grace, an active
 * 6-month subscriber would be paywalled for up to 4 days before
 * each renewal IPN lands. Grace also covers PayPal's failed-payment
 * retries. New Phase 2 rows use calendar-safe 31/92/184/366 days,
 * so for them grace is almost entirely dunning cover. The cost is
 * that a cancelled member keeps access until end_date + grace;
 * set PAID_GRACE_DAYS=0 only once no grandfathered 30/90/180-day
 * subscriptions remain.
 */
@Component
public class PaidEntitlementService {

    private final Logger logger = LoggerFactory.getLogger(PaidEntitlementService.class);

    private final SubscriptionRepository subscriptionRepository;
    private final UserRepository userRepository;
    private final CacheConfig cacheConfig;
    private final int graceDays;

    public PaidEntitlementService(SubscriptionRepository subscriptionRepository,
                                  UserRepository userRepository,
                                  CacheConfig cacheConfig,
                                  @Value("${PAID_GRACE_DAYS:${paid.grace-days:5}}") int graceDays) {
        this.subscriptionRepository = subscriptionRepository;
        this.userRepository = userRepository;
        this.cacheConfig = cacheConfig;
        this.graceDays = Math.max(0, graceDays);
    }

    public int getGraceDays() {
        return graceDays;
    }

    /** Latest subscription end_date for the user, or null if none known. */
    public Date latestSubscriptionEnd(Long userId) {
        if (userId == null) {
            return null;
        }
        List<Subscription> subscriptions = subscriptionRepository.findByUserId(userId);
        Date latest = null;
        if (subscriptions != null) {
            for (Subscription subscription : subscriptions) {
                Date end = subscription == null ? null : subscription.getEndDate();
                if (end != null && (latest == null || end.after(latest))) {
                    latest = end;
                }
            }
        }
        return latest;
    }

    /**
     * True while the paid period (plus grace) is still running.
     * Unknown end_date returns false here: callers handling
     * termination signals (cancel/eot) must not keep access forever
     * on a missing row. isPaidEntitled() is the lenient read path.
     */
    public boolean isWithinPaidPeriod(Long userId) {
        Date end = latestSubscriptionEnd(userId);
        return end != null && !endWithGrace(end).before(new Date());
    }

    public boolean isPaidEntitled(User user) {
        if (user == null || !user.isPaid()) {
            return false;
        }
        Date end = latestSubscriptionEnd(user.getId());
        if (end == null) {
            return true;
        }
        if (!endWithGrace(end).before(new Date())) {
            return true;
        }
        // Period (plus grace) is over but the flag was never flipped:
        // cancelled-then-expired, missed subscr_eot, or failed renewal.
        logger.info("Paid period expired; setting user unpaid. user={} endDate={} graceDays={}",
                user.getId(), end, graceDays);
        user.setIsPaid(false);
        userRepository.save(user);
        cacheConfig.evictUserId(user.getId());
        return false;
    }

    private Date endWithGrace(Date end) {
        return new Date(end.getTime() + graceDays * 24L * 60L * 60L * 1000L);
    }
}
