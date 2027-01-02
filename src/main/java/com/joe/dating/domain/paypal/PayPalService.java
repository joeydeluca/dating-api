package com.joe.dating.domain.paypal;

import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.entitlement.PaidEntitlementService;
import com.joe.dating.domain.payment.*;
import com.joe.dating.domain.profilefix.ProfileFixOrderService;
import com.joe.dating.domain.timedoffer.TimedOfferService;
import com.joe.dating.domain.analytics.GaPurchaseTracker;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.domain.user.UserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.transaction.Transactional;
import java.util.Calendar;
import java.util.Date;
import java.util.Map;

@Transactional(dontRollbackOn = Exception.class)
@Component
public class PayPalService {
    private final Logger logger = LoggerFactory.getLogger(PayPalService.class);
    private final IPNRepository ipnRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final ProductPriceRepository productPriceRepository;
    private final UserRepository userRepository;
    private final UserService userService;
    private final CacheConfig cacheConfig;
    private final PaidEntitlementService paidEntitlementService;
    private final String expectedReceiverEmail;
    private final ProfileFixOrderService profileFixOrders;
    private final GaPurchaseTracker gaTracker;
    private final TimedOfferService timedOfferService;

    @org.springframework.beans.factory.annotation.Autowired
    public PayPalService(IPNRepository ipnRepository, SubscriptionRepository subscriptionRepository, ProductPriceRepository productPriceRepository, UserRepository userRepository, UserService userService, CacheConfig cacheConfig,
                         PaidEntitlementService paidEntitlementService, ProfileFixOrderService profileFixOrders,
                         GaPurchaseTracker gaTracker, TimedOfferService timedOfferService,
                         @Value("${paypal.business-email:${paypal.business-name:}}") String expectedReceiverEmail) {
        this.ipnRepository = ipnRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.productPriceRepository = productPriceRepository;
        this.userRepository = userRepository;
        this.userService = userService;
        this.cacheConfig = cacheConfig;
        this.paidEntitlementService = paidEntitlementService;
        this.expectedReceiverEmail = expectedReceiverEmail;
        this.profileFixOrders = profileFixOrders;
        this.gaTracker = gaTracker;
        this.timedOfferService = timedOfferService;
    }
    // Test/legacy constructor: no profile-fix orders / timed offer wired.
    public PayPalService(IPNRepository a, SubscriptionRepository b, ProductPriceRepository c, UserRepository d, UserService e, CacheConfig f,
                         PaidEntitlementService g, String expectedReceiverEmail) {
        this(a,b,c,d,e,f,g,null,null,null,expectedReceiverEmail);
    }

    public void processIPN(String rawIPN, Map<String, String> paypalParams) {
        recordIPN(rawIPN, paypalParams);

        IPNPayment ipnPayment = new IPNPayment(paypalParams);
        TransactionType txnType = ipnPayment.getTransactionType();
        PaymentStatus status = ipnPayment.getPaymentStatus();

        // Every state-changing IPN must prove it was paid TO us, not
        // just subscr_payment: the notify_url is public, so without
        // this anyone could point their own PayPal subscription's
        // IPNs at us with custom=<victimId> and unpay (cancel/refund)
        // or free-pay (canceled reversal) arbitrary accounts. The
        // postback in PaymentResource proves PayPal sent it; this
        // proves it is about OUR merchant account.
        boolean stateChanging = TransactionType.subscr_cancel.equals(txnType)
                || TransactionType.subscr_eot.equals(txnType)
                || PaymentStatus.Refunded.equals(status)
                || PaymentStatus.Reversed.equals(status)
                || PaymentStatus.Canceled_Reversal.equals(status)
                || TransactionType.subscr_payment.equals(txnType)
                // subscr_signup records timed-offer trial terms that a
                // later discounted payment is validated against, so it
                // is state-changing and must prove it was paid TO us.
                || TransactionType.subscr_signup.equals(txnType)
                || TransactionType.web_accept.equals(txnType);
        if (stateChanging) {
            validateReceiver(ipnPayment);
        }

        // Schmuck Profile Fix one-off: isolated branch. A refund here
        // must NEVER unpay a membership, and a payment here must never
        // create/extend a subscription.
        if (profileFixOrders != null && profileFixOrders.handleIpn(
                ipnPayment.getRawItemNumber(), ipnPayment.getRawCustom(),
                txnType == null ? null : txnType.name(),
                status == null ? null : status.name(),
                ipnPayment.getPaymentGross(), ipnPayment.getCurrency(), ipnPayment.getTxnId())) {
            // GA tracking only; handleIpn already validated amount/status.
            if (gaTracker != null) {
                if (PaymentStatus.Refunded.equals(status) || PaymentStatus.Reversed.equals(status)) {
                    gaTracker.refund(null, ipnPayment.getPaymentGross(), ipnPayment.getCurrency(),
                            ipnPayment.getTxnId(), ProfileFixOrderService.ITEM_NUMBER, "Schmuck Profile Fix");
                } else if (TransactionType.web_accept.equals(txnType) && PaymentStatus.Completed.equals(status)) {
                    gaTracker.purchaseProfileFix(ipnPayment.getPaymentGross(), ipnPayment.getCurrency(),
                            ipnPayment.getTxnId());
                }
            }
            return;
        }
        // Subscription signup: only the timed-offer trial terms need
        // action (record validated mc_amount1/mc_amount3 so the
        // discounted first payment can credit). A regular signup is
        // logged and ignored exactly as before this feature.
        if (TransactionType.subscr_signup.equals(txnType)) {
            handleSignup(ipnPayment);
            return;
        }
        // Cancel (Joey, 2026-12-26): access continues until the end
        // of the period already paid for. Do NOT flip is_paid while
        // end_date (+grace) is still in the future --
        // PaidEntitlementService enforces expiry at read time and
        // lazily flips the flag then; subscr_eot flips it eagerly.
        // If the period is already over (or no end_date is known, so
        // there is no period to honour), unpay now.
        if (TransactionType.subscr_cancel.equals(txnType)) {
            User user = resolveUser(ipnPayment);
            if (user != null && paidEntitlementService.isWithinPaidPeriod(user.getId())) {
                logger.info("Subscription cancelled; access kept until period end. user={} endDate={} subscr_id={}",
                        user.getId(), paidEntitlementService.latestSubscriptionEnd(user.getId()),
                        ipnPayment.getSubscrId());
            } else if (user != null) {
                setUserAsUnpaid(user, ipnPayment, "subscr_cancel (period already ended)");
            }
            return;
        }
        // End of term: the paid period is over. Unpay -- unless a
        // newer payment (resubscribe/renewal) has already pushed
        // end_date into the future, in which case this eot is for
        // the old subscription and must not cut the new period.
        if (TransactionType.subscr_eot.equals(txnType)) {
            User user = resolveUser(ipnPayment);
            if (user != null && paidEntitlementService.isWithinPaidPeriod(user.getId())) {
                logger.info("subscr_eot ignored: newer paid period still running. user={} endDate={} subscr_id={}",
                        user.getId(), paidEntitlementService.latestSubscriptionEnd(user.getId()),
                        ipnPayment.getSubscrId());
            } else if (user != null) {
                setUserAsUnpaid(user, ipnPayment, "subscr_eot");
            }
            return;
        }
        // Refund / chargeback reversal: money went back, access ends
        // immediately even mid-period. No grace.
        if (PaymentStatus.Refunded.equals(status) || PaymentStatus.Reversed.equals(status)) {
            User user = resolveUser(ipnPayment);
            if (user != null) {
                setUserAsUnpaid(user, ipnPayment, "payment_status=" + status);
                if (gaTracker != null) {
                    gaTracker.refund(user.getId(), ipnPayment.getPaymentGross(), ipnPayment.getCurrency(),
                            ipnPayment.getTxnId(), "membership", "Membership");
                }
            }
            return;
        }
        // Reversal overturned in our favour: the money is ours again,
        // so restore paid access -- but only for a period that has
        // not already ended. Restoring after end_date would resurrect
        // an expired membership (the entitlement check would reject
        // it anyway; keep the flag honest too). Unknown end_date
        // (legacy row) restores, matching the lenient read path.
        if (PaymentStatus.Canceled_Reversal.equals(status)) {
            User user = resolveUser(ipnPayment);
            if (user != null) {
                java.util.Date end = paidEntitlementService.latestSubscriptionEnd(user.getId());
                if (end == null || paidEntitlementService.isWithinPaidPeriod(user.getId())) {
                    setUserAsPaid(user);
                    this.cacheConfig.evictUserId(user.getId());
                } else {
                    logger.info("Canceled reversal after period end; not restoring paid. user={} endDate={}",
                            user.getId(), end);
                }
            }
            return;
        }
        // Failed renewal payment: PayPal retries; access continues
        // through end_date + grace (PaidEntitlementService), then
        // expires there or on subscr_eot. Loud log for dunning.
        if (TransactionType.subscr_failed.equals(txnType)) {
            logger.warn("PayPal subscription payment FAILED (will retry; grace applies). custom={} subscr_id={} txn_id={}",
                    ipnPayment.getUserId(), ipnPayment.getSubscrId(), ipnPayment.getTxnId());
            return;
        }

        if(!TransactionType.subscr_payment.equals(txnType)) {
            logger.info("Not processing paypal transaction type: {} txn_id={}", txnType, ipnPayment.getTxnId());
            return;
        }
        if(!PaymentStatus.Completed.equals(status)) {
            logger.info("Paypal payment status is not Complete: {} txn_id={}", status, ipnPayment.getTxnId());
            return;
        }

        User user = getUser(ipnPayment.getUserId());
        ProductPrice productPrice = getProductPrice(ipnPayment.getItemNumber());
        validateCurrency(ipnPayment, productPrice);
        Double gross = ipnPayment.getPaymentGross();
        double regular = productPrice.getPrice() == null ? 0 : productPrice.getPrice();

        // Timed-offer discounted first period: exact discount amount,
        // below regular. Checked BEFORE grandfathering: a member with
        // a low historical floor buying at the discount must redeem
        // the offer, not slip through as a "grandfathered renewal"
        // and keep the discount for later. Note the feature flag is
        // NOT consulted here -- issued offers are honoured even if
        // TIMED_OFFER_ENABLED was later turned off.
        if (timedOfferService != null && gross != null && gross < regular - 0.01
                && TimedOfferService.amountsEqual(gross, TimedOfferService.discountedPrice(regular))) {
            if (handleDiscountedPayment(ipnPayment, user, productPrice, gross)) {
                return; // credited, or stored pending its signup IPN
            }
            // handleDiscountedPayment returns false only when there is
            // no offer to honour (none / expired past grace): fall
            // through to grandfathering, then rejection.
        }

        validateAmount(ipnPayment, productPrice, user);
        creditSubscription(user, productPrice, gross, ipnPayment.getCurrency(),
                ipnPayment.getTxnId(), ipnPayment.getSubscrId(), null);
    }

    /**
     * subscr_signup handling. Distinguishing trial from regular:
     * mc_amount1 absent, or equal to the regular price, is a regular
     * signup (log + ignore, as before). mc_amount1 present and
     * different from regular is a trial attempt and is validated
     * strictly; any mismatch throws and records nothing.
     */
    private void handleSignup(IPNPayment ipnPayment) {
        if (ipnPayment.getMcAmount1() == null) {
            logger.info("subscr_signup (regular, no trial terms) ignored. custom={} subscr_id={}",
                    ipnPayment.getUserId(), ipnPayment.getSubscrId());
            return;
        }
        // Trial terms present: we must be able to identify the plan
        // and member to validate them. Fail closed.
        ProductPrice productPrice = getProductPrice(ipnPayment.getItemNumber());
        double regular = productPrice.getPrice() == null ? 0 : productPrice.getPrice();
        if (TimedOfferService.amountsEqual(ipnPayment.getMcAmount1(), regular)) {
            if (ipnPayment.getMcAmount3() != null
                    && !TimedOfferService.amountsEqual(ipnPayment.getMcAmount3(), regular)) {
                // Regular first period but off-price renewal terms:
                // today's behaviour (renewal IPN amount validation is
                // the backstop); warn so it is visible, do not break
                // the regular flow.
                logger.warn("subscr_signup regular mc_amount1 but mc_amount3={} != regular={}. "
                                + "custom={} subscr_id={}",
                        ipnPayment.getMcAmount3(), regular,
                        ipnPayment.getUserId(), ipnPayment.getSubscrId());
            } else {
                logger.info("subscr_signup (regular) ignored. custom={} subscr_id={}",
                        ipnPayment.getUserId(), ipnPayment.getSubscrId());
            }
            return;
        }
        if (timedOfferService == null) {
            throw new IllegalArgumentException(
                    "Trial subscr_signup but timed offer not wired. subscr_id=" + ipnPayment.getSubscrId());
        }
        User user = getUser(ipnPayment.getUserId());
        TimedOfferService.Offer offer = timedOfferService.validateAndRecordSignup(
                user.getId(), productPrice,
                ipnPayment.getMcAmount1(), ipnPayment.getPeriod1Months(),
                ipnPayment.getMcAmount3(), ipnPayment.getPeriod3Months(),
                ipnPayment.getCurrency(), ipnPayment.getSubscrId(), ipnPayment.getRecurring());

        // Payment-before-signup reconciliation: a discounted payment
        // stored pending for this exact subscription credits now that
        // its terms are validated.
        if (offer.getPendingTxnId() != null
                && ipnPayment.getSubscrId().equals(offer.getPendingSubscrId())
                && productPrice.getId().equals(offer.getPendingProductPriceId())
                && TimedOfferService.amountsEqual(offer.getPendingAmount(), offer.getDiscountAmount())) {
            logger.info("Timed offer pending payment crediting on signup. user={} txn_id={} subscr_id={}",
                    user.getId(), offer.getPendingTxnId(), ipnPayment.getSubscrId());
            redeemAndCredit(user, productPrice, offer.getPendingAmount(),
                    productPrice.getCurrency(), offer.getPendingTxnId(), ipnPayment.getSubscrId());
            timedOfferService.clearPending(user.getId(), offer.getPendingTxnId());
        } else if (offer.getPendingTxnId() != null) {
            logger.error("TIMED OFFER PENDING MISMATCH: pending txn={} subscr={} product={} amount={} "
                            + "does not match validated signup subscr={} product={}; NOT credited, "
                            + "manual reconciliation needed. user={}",
                    offer.getPendingTxnId(), offer.getPendingSubscrId(),
                    offer.getPendingProductPriceId(), offer.getPendingAmount(),
                    ipnPayment.getSubscrId(), productPrice.getId(), user.getId());
        }
    }

    /**
     * Exact-discount subscr_payment. Returns true when handled
     * (credited, or stored pending its signup); false when there is
     * no live offer to honour and the caller should fall through to
     * grandfathering/rejection. Throws when an offer exists but the
     * payment must not credit (already redeemed = discounted renewal
     * attempt; prior transaction on this subscription).
     */
    private boolean handleDiscountedPayment(IPNPayment ipnPayment, User user,
                                            ProductPrice productPrice, double gross) {
        TimedOfferService.Offer offer = timedOfferService.findByUserQuietly(user.getId());
        if (offer == null) {
            return false;
        }
        if (offer.isRedeemed()) {
            // Renewal (or second purchase) at the discounted amount:
            // the discount was first-period only.
            logger.error("Timed offer discounted payment REJECTED: offer already redeemed. "
                            + "user={} subscr_id={} txn_id={} gross={}",
                    user.getId(), ipnPayment.getSubscrId(), ipnPayment.getTxnId(), gross);
            throw new IllegalArgumentException(
                    "Discounted payment after timed offer redeemed, txn_id=" + ipnPayment.getTxnId());
        }
        if (timedOfferService.isValidatedDiscountPayment(
                offer, ipnPayment.getSubscrId(), productPrice.getId(), gross)) {
            // First transaction for this PayPal subscription only: if
            // our subscription row already carries this subscr_id with
            // transactions, a payment on it already credited.
            Subscription existing = subscriptionRepository
                    .findByProcessorSubscriptionId(ipnPayment.getSubscrId());
            if (existing != null && existing.getUser() != null
                    && user.getId().equals(existing.getUser().getId())
                    && !existing.getTransactions().isEmpty()) {
                logger.error("Timed offer discounted payment REJECTED: subscription already has "
                                + "transactions. user={} subscr_id={} txn_id={}",
                        user.getId(), ipnPayment.getSubscrId(), ipnPayment.getTxnId());
                throw new IllegalArgumentException(
                        "Discounted payment is not first for subscription, txn_id=" + ipnPayment.getTxnId());
            }
            redeemAndCredit(user, productPrice, gross, ipnPayment.getCurrency(),
                    ipnPayment.getTxnId(), ipnPayment.getSubscrId());
            return true;
        }
        // No validated signup (yet) for this payment. If the offer is
        // still inside its window + IPN grace, this is most likely IPN
        // reordering: store pending and credit on the signup. Past
        // grace there is nothing to honour -- fall through.
        if (timedOfferService.nowMs() <= offer.getExpiresAtMs() + TimedOfferService.IPN_GRACE_MS) {
            timedOfferService.storePending(user.getId(), ipnPayment.getTxnId(), gross,
                    ipnPayment.getSubscrId(), productPrice.getId());
            return true;
        }
        logger.error("Timed offer discounted payment past expiry+grace with no validated signup. "
                        + "user={} subscr_id={} txn_id={} gross={}",
                user.getId(), ipnPayment.getSubscrId(), ipnPayment.getTxnId(), gross);
        return false;
    }

    /** Claim redemption, then credit. Duplicate txn is checked first. */
    private void redeemAndCredit(User user, ProductPrice productPrice, Double gross,
                                 String currency, String txnId, String subscrId) {
        Subscription existing = userService.getSubscription(user.getId());
        if (existing != null) {
            checkForDuplicateTransaction(existing, txnId);
        }
        if (!timedOfferService.markRedeemed(user.getId(), txnId)) {
            throw new IllegalArgumentException(
                    "Timed offer redemption race lost, txn_id=" + txnId);
        }
        try {
            creditSubscription(user, productPrice, gross, currency, txnId, subscrId,
                    TimedOfferService.CAMPAIGN);
        } catch (RuntimeException e) {
            // Redemption is claimed but credit failed: redeemed_txn_id
            // is the reconciliation handle. Loud, then propagate.
            logger.error("TIMED OFFER REDEEMED BUT CREDIT FAILED: user={} txn_id={} subscr_id={} "
                    + "error={} -- manual reconciliation needed",
                    user.getId(), txnId, subscrId, e.getMessage(), e);
            throw e;
        }
    }

    /** Shared credit path: subscription row, transaction, paid flag, GA. */
    private void creditSubscription(User user, ProductPrice productPrice, Double gross,
                                    String currency, String txnId, String subscrId,
                                    String gaTriggerOverride) {
        logger.info("executing: getSubscription");
        Subscription subscription = getSubscription(user, productPrice, subscrId);

        boolean recurring = !subscription.getTransactions().isEmpty();
        logger.info("executing: checkForDuplicateTransaction");
        checkForDuplicateTransaction(subscription, txnId);

        logger.info("executing: build transaction");
        Transaction transaction = new Transaction();
        transaction.setDate(subscription.getStartDate());
        transaction.setUser(user);
        // Actual amount paid (discounted first period stores e.g. 17);
        // grandfather floor exclusion handles the rest -- never fake
        // the regular amount here, accounting must stay truthful.
        transaction.setAmountPaid(gross.intValue());
        transaction.setCurrency(currency);
        transaction.setProductPrice(productPrice);
        transaction.setProcessorTransactionId(txnId);
        transaction.setSubscription(subscription);

        logger.info("executing: saveSubscriptionWithNewTransaction");
        saveSubscriptionWithNewTransaction(subscription, transaction);

        logger.info("executing: setUserAsPaid");
        setUserAsPaid(user);

        this.cacheConfig.evictUserId(user.getId());

        // Server-side GA purchase (async, deduped by txn_id, never
        // blocks/fails IPN). Client-side purchase removed to avoid
        // double-counting with a different transaction_id. Value is
        // the actual gross, discounted or not.
        if (gaTracker != null) {
            gaTracker.purchaseSubscription(user.getId(), gross,
                    currency, txnId,
                    String.valueOf(productPrice.getId()),
                    productPrice.getDurationText() + " Membership",
                    productPrice.getDurationMonths(), recurring, gaTriggerOverride);
        }
    }

    /**
     * The payment must have been made TO us. Configured via
     * paypal.business-email (env PAYPAL_BUSINESS_EMAIL), falling back to the
     * existing paypal.business-name. If neither is set we log loudly and skip
     * (so a missing config cannot silently break renewals), but it MUST be
     * set in production.
     */
    private void validateReceiver(IPNPayment ipnPayment) {
        if (StringUtils.isEmpty(expectedReceiverEmail)) {
            logger.error("IPN receiver validation SKIPPED: paypal.business-email/business-name not configured. txn_id={}", ipnPayment.getTxnId());
            return;
        }
        String receiver = ipnPayment.getReceiverEmail();
        if (receiver == null || !expectedReceiverEmail.trim().equalsIgnoreCase(receiver.trim())) {
            logger.error("IPN receiver mismatch: expected={} actual={} txn_id={}", expectedReceiverEmail, receiver, ipnPayment.getTxnId());
            throw new IllegalArgumentException("IPN receiver_email mismatch, txn_id=" + ipnPayment.getTxnId());
        }
    }

    private void validateCurrency(IPNPayment ipnPayment, ProductPrice productPrice) {
        String expectedCurrency = StringUtils.isEmpty(productPrice.getCurrency()) ? "USD" : productPrice.getCurrency();
        if (ipnPayment.getCurrency() == null || !expectedCurrency.equalsIgnoreCase(ipnPayment.getCurrency())) {
            logger.error("IPN currency mismatch: expected={} actual={} txn_id={}", expectedCurrency, ipnPayment.getCurrency(), ipnPayment.getTxnId());
            throw new IllegalArgumentException("IPN currency mismatch, txn_id=" + ipnPayment.getTxnId());
        }
    }

    private void validateAmount(IPNPayment ipnPayment, ProductPrice productPrice, User user) {
        // Amount must cover the product price. ">=" (not "==") so renewals of
        // subscriptions sold at an older, higher price still credit, while a
        // crafted tiny payment for an expensive tier is rejected.
        Double gross = ipnPayment.getPaymentGross();
        if (gross != null && productPrice.getPrice() != null && gross >= productPrice.getPrice() - 0.01) {
            return;
        }
        // Grandfathering (Phase 2 reprice): a renewal of a subscription
        // that already exists and has paid before, at no less than it
        // has historically paid, is accepted even if the product row
        // now costs more. The primary defence is docs/phase-2-pricing.sql
        // (insert new rows, disable old, never reprice in place, so
        // renewals keep validating against their original row); this
        // covers the in-place-reprice mistake. A first purchase has no
        // prior transaction, so a crafted tiny payment still fails.
        if (gross != null && isGrandfatheredRenewal(ipnPayment, user, gross)) {
            logger.info("IPN grandfathered renewal accepted: amount={} currentPrice={} subscr_id={} txn_id={}",
                    gross, productPrice.getPrice(), ipnPayment.getSubscrId(), ipnPayment.getTxnId());
            return;
        }
        logger.error("IPN amount too low: expected>={} actual={} txn_id={}", productPrice.getPrice(), gross, ipnPayment.getTxnId());
        throw new IllegalArgumentException("IPN amount mismatch, txn_id=" + ipnPayment.getTxnId());
    }

    private boolean isGrandfatheredRenewal(IPNPayment ipnPayment, User user, double gross) {
        if (StringUtils.isEmpty(ipnPayment.getSubscrId()) || user == null) {
            return false;
        }
        Subscription existing = subscriptionRepository.findByProcessorSubscriptionId(ipnPayment.getSubscrId());
        if (existing == null || existing.getUser() == null
                || !user.getId().equals(existing.getUser().getId())
                || existing.getTransactions().isEmpty()) {
            return false;
        }
        // Timed offer: the discounted first transaction (e.g. 17.99
        // stored as int 17) must not lower the grandfather floor, or
        // every later renewal could come in at the discount. Exclude
        // the redeemed offer's transaction from the floor, and floor
        // at the offer's exact regular amount (minus a cent): a
        // renewal at the regular amount still grandfathers after an
        // in-place reprice, anything below it does not. The $1 int
        // truncation slack below must not re-open the discount, so
        // the regular-amount floor is applied as a max(), not slack.
        TimedOfferService.Offer offer = timedOfferService == null ? null
                : timedOfferService.findBySubscrIdQuietly(ipnPayment.getSubscrId());
        String redeemedTxnId = offer != null && offer.isRedeemed()
                ? offer.getRedeemedTxnId() : null;
        int historicalFloor = Integer.MAX_VALUE;
        for (Transaction prior : existing.getTransactions()) {
            if (redeemedTxnId != null && redeemedTxnId.equals(prior.getProcessorTransactionId())) {
                continue;
            }
            historicalFloor = Math.min(historicalFloor, prior.getAmountPaid());
        }
        // amount_paid is an int column (19.99 was stored as 19), so
        // allow $1 of truncation slack under the historical floor.
        double floor = historicalFloor == Integer.MAX_VALUE
                ? Double.NEGATIVE_INFINITY : historicalFloor - 1.00;
        if (offer != null && offer.isRedeemed() && offer.getRegularAmount() != null) {
            floor = Math.max(floor, offer.getRegularAmount() - 0.01);
        }
        return floor != Double.NEGATIVE_INFINITY && gross >= floor;
    }

    /** Resolve the user from custom=userId, falling back to the subscription id. */
    private User resolveUser(IPNPayment ipnPayment) {
        if (ipnPayment.getUserId() != null) {
            User user = userRepository.findOne(ipnPayment.getUserId());
            if (user != null) {
                return user;
            }
        }
        if (!StringUtils.isEmpty(ipnPayment.getSubscrId())) {
            Subscription subscription = subscriptionRepository.findByProcessorSubscriptionId(ipnPayment.getSubscrId());
            if (subscription != null) {
                return subscription.getUser();
            }
        }
        logger.error("IPN: could not resolve user. custom={} subscr_id={} txn_id={}",
                ipnPayment.getUserId(), ipnPayment.getSubscrId(), ipnPayment.getTxnId());
        return null;
    }

    private void setUserAsUnpaid(User user, IPNPayment ipnPayment, String reason) {
        logger.info("Setting user as unpaid ({}). user: {} txn_id={}", reason, user.getId(), ipnPayment.getTxnId());
        user.setIsPaid(false);
        userRepository.save(user);
        this.cacheConfig.evictUserId(user.getId());
    }

    private User getUser(Long userId) {
        User user = userId == null ? null : userRepository.findOne(userId);
        if(user == null) {
            throw new IllegalArgumentException("Could not find user for: " + userId);
        }

        return user;
    }

    private ProductPrice getProductPrice(Long productPriceId) {
        ProductPrice productPrice = productPriceId == null ? null : productPriceRepository.findOne(productPriceId);
        if(productPrice == null) {
            throw new IllegalArgumentException("Could not find productprice: " + productPriceId);
        }
        return productPrice;
    }

    private Subscription getSubscription(User user, ProductPrice productPrice, String processorSubscriptionId) {
        Date startDate = new Date();
        Calendar calendar = Calendar.getInstance();
        calendar.setTime(startDate);
        calendar.add(Calendar.DAY_OF_YEAR, productPrice.getDurationDays());
        Date endDate = calendar.getTime();

        Subscription subscription = userService.getSubscription(user.getId());
        if(subscription == null) {
            logger.info("Creating new subscription for user {}", user.getId());
            subscription = new Subscription();
            subscription.setUser(user);
            subscription.setStartDate(startDate);
        }
        // One row per user is reused across resubscribes: always
        // record the CURRENT PayPal subscription id, or cancel/eot
        // resolution and grandfathered-renewal lookup keep pointing
        // at a dead subscription.
        if (!StringUtils.isEmpty(processorSubscriptionId)) {
            subscription.setProcessorSubscriptionId(processorSubscriptionId);
        }
        // Never shorten a period already paid for (e.g. buying a
        // 1-month plan while 6 months remain, or an early renewal):
        // end_date only moves forward.
        if (subscription.getEndDate() == null || endDate.after(subscription.getEndDate())) {
            subscription.setEndDate(endDate);
        }

        subscription = subscriptionRepository.save(subscription);

        return subscription;
    }


    private void checkForDuplicateTransaction(Subscription subscription, String paypalTransactionId) {
        if(subscription.getTransactions().stream().filter(t -> paypalTransactionId.equals(t.getProcessorTransactionId())).count() >= 1) {
            throw new RuntimeException("Duplicate paypal transaction. paypal transaction id = " + paypalTransactionId);
        }
    }

    private void setUserAsPaid(User user) {
        logger.info("Setting user as paid. user: {}", user.getId());
        user.setIsPaid(true);
        userRepository.save(user);
    }

    private void saveSubscriptionWithNewTransaction(Subscription subscription, Transaction transaction) {
        subscription.getTransactions().add(transaction);
        subscriptionRepository.save(subscription);
    }

    private void recordIPN(String rawIPN, Map<String, String> paypalParams) {
        IPNEntity ipnEntity = new IPNEntity(rawIPN, paypalParams.get(IPNPayment.PAYPAL_CUSTOM));
        ipnRepository.saveAndFlush(ipnEntity);
    }
}
