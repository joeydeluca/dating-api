package com.joe.dating.domain.paypal;

import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.entitlement.PaidEntitlementService;
import com.joe.dating.domain.payment.*;
import com.joe.dating.domain.profilefix.ProfileFixOrderService;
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

    @org.springframework.beans.factory.annotation.Autowired
    public PayPalService(IPNRepository ipnRepository, SubscriptionRepository subscriptionRepository, ProductPriceRepository productPriceRepository, UserRepository userRepository, UserService userService, CacheConfig cacheConfig,
                         PaidEntitlementService paidEntitlementService, ProfileFixOrderService profileFixOrders,
                         GaPurchaseTracker gaTracker,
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
    }
    // Test/legacy constructor: no profile-fix orders wired.
    public PayPalService(IPNRepository a, SubscriptionRepository b, ProductPriceRepository c, UserRepository d, UserService e, CacheConfig f,
                         PaidEntitlementService g, String expectedReceiverEmail) {
        this(a,b,c,d,e,f,g,null,null,expectedReceiverEmail);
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
        validateAmountAndCurrency(ipnPayment, productPrice, user);

        logger.info("executing: getSubscription");
        Subscription subscription = getSubscription(user, productPrice, ipnPayment.getSubscrId());

        boolean recurring = !subscription.getTransactions().isEmpty();
        logger.info("executing: checkForDuplicateTransaction");
        checkForDuplicateTransaction(subscription, ipnPayment.getTxnId());

        logger.info("executing: getNewTransaction");
        Transaction transaction = getNewTransaction(user, subscription, ipnPayment,productPrice);

        logger.info("executing: saveSubscriptionWithNewTransaction");
        saveSubscriptionWithNewTransaction(subscription, transaction);

        logger.info("executing: setUserAsPaid");
        setUserAsPaid(user);

        this.cacheConfig.evictUserId(user.getId());

        // Server-side GA purchase (async, deduped by txn_id, never
        // blocks/fails IPN). Client-side purchase removed to avoid
        // double-counting with a different transaction_id.
        if (gaTracker != null) {
            gaTracker.purchaseSubscription(user.getId(), ipnPayment.getPaymentGross(),
                    ipnPayment.getCurrency(), ipnPayment.getTxnId(),
                    String.valueOf(productPrice.getId()),
                    productPrice.getDurationText() + " Membership",
                    productPrice.getDurationMonths(), recurring);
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

    private void validateAmountAndCurrency(IPNPayment ipnPayment, ProductPrice productPrice, User user) {
        String expectedCurrency = StringUtils.isEmpty(productPrice.getCurrency()) ? "USD" : productPrice.getCurrency();
        if (ipnPayment.getCurrency() == null || !expectedCurrency.equalsIgnoreCase(ipnPayment.getCurrency())) {
            logger.error("IPN currency mismatch: expected={} actual={} txn_id={}", expectedCurrency, ipnPayment.getCurrency(), ipnPayment.getTxnId());
            throw new IllegalArgumentException("IPN currency mismatch, txn_id=" + ipnPayment.getTxnId());
        }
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
        int historicalFloor = Integer.MAX_VALUE;
        for (Transaction prior : existing.getTransactions()) {
            historicalFloor = Math.min(historicalFloor, prior.getAmountPaid());
        }
        // amount_paid is an int column (19.99 was stored as 19), so
        // allow $1 of truncation slack under the historical floor.
        return gross >= historicalFloor - 1.00;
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

    private Transaction getNewTransaction(User user, Subscription subscription, IPNPayment ipnPayment, ProductPrice productPrice) {
        Transaction transaction = new Transaction();
        transaction.setDate(subscription.getStartDate());
        transaction.setUser(user);
        transaction.setAmountPaid(ipnPayment.getPaymentGross().intValue());
        transaction.setCurrency(ipnPayment.getCurrency());
        transaction.setProductPrice(productPrice);
        transaction.setProcessorTransactionId(ipnPayment.getTxnId());
        transaction.setSubscription(subscription);
        return transaction;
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
