package com.joe.dating.domain.paypal;

import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.entitlement.PaidEntitlementService;
import com.joe.dating.domain.payment.ProductPrice;
import com.joe.dating.domain.payment.ProductPriceRepository;
import com.joe.dating.domain.payment.Subscription;
import com.joe.dating.domain.payment.Transaction;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.domain.user.UserService;
import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;

public class PayPalServiceValidationTest {

    private IPNRepository ipnRepository;
    private SubscriptionRepository subscriptionRepository;
    private ProductPriceRepository productPriceRepository;
    private UserRepository userRepository;
    private UserService userService;
    private PayPalService service;
    private User user;

    @Before
    public void setup() {
        ipnRepository = mock(IPNRepository.class);
        subscriptionRepository = mock(SubscriptionRepository.class);
        productPriceRepository = mock(ProductPriceRepository.class);
        userRepository = mock(UserRepository.class);
        userService = mock(UserService.class);
        PaidEntitlementService entitlement = new PaidEntitlementService(
                subscriptionRepository, userRepository, mock(CacheConfig.class), 5);
        service = new PayPalService(ipnRepository, subscriptionRepository, productPriceRepository,
                userRepository, userService, mock(CacheConfig.class), entitlement, "owner@example.com");

        user = new User();
        user.setId(7L);
        user.setIsPaid(false);
        when(userRepository.findOne(7L)).thenReturn(user);

        ProductPrice price = new ProductPrice();
        price.setId(2L);
        price.setPrice(39.0);
        price.setCurrency("USD");
        price.setDurationDays(180);
        when(productPriceRepository.findOne(2L)).thenReturn(price);
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> (Subscription) inv.getArguments()[0]);
    }

    private Map<String, String> paymentParams() {
        Map<String, String> p = new HashMap<>();
        p.put("txn_type", "subscr_payment");
        p.put("payment_status", "Completed");
        p.put("custom", "7");
        p.put("item_number", "2");
        p.put("subscr_id", "I-123");
        p.put("txn_id", "TXN1");
        p.put("payment_gross", "39.00");
        p.put("mc_currency", "USD");
        p.put("receiver_email", "owner@example.com");
        return p;
    }

    @Test
    public void validPayment_setsPaid() {
        service.processIPN("raw", paymentParams());
        assertTrue(user.isPaid());
    }

    @Test(expected = IllegalArgumentException.class)
    public void wrongReceiver_rejected() {
        Map<String, String> p = paymentParams();
        p.put("receiver_email", "attacker@example.com");
        service.processIPN("raw", p);
    }

    @Test(expected = IllegalArgumentException.class)
    public void tinyAmount_rejected() {
        Map<String, String> p = paymentParams();
        p.put("payment_gross", "0.01");
        service.processIPN("raw", p);
    }

    @Test(expected = IllegalArgumentException.class)
    public void wrongCurrency_rejected() {
        Map<String, String> p = paymentParams();
        p.put("mc_currency", "CAD");
        service.processIPN("raw", p);
    }

    private Map<String, String> cancelParams(String txnType) {
        Map<String, String> p = new HashMap<>();
        p.put("txn_type", txnType);
        p.put("custom", "7");
        p.put("subscr_id", "I-123");
        p.put("receiver_email", "owner@example.com");
        return p;
    }

    private void subscriptionEndingInDays(int days) {
        Subscription sub = new Subscription();
        sub.setUser(user);
        sub.setProcessorSubscriptionId("I-123");
        sub.setEndDate(new java.util.Date(System.currentTimeMillis() + days * 24L * 3600 * 1000));
        when(subscriptionRepository.findByUserId(7L))
                .thenReturn(java.util.Collections.singletonList(sub));
        when(userService.getSubscription(7L)).thenReturn(sub);
    }

    @Test
    public void cancel_withFuturePeriodEnd_keepsPaidUntilPeriodEnd() {
        // Joey 2026-12-26: access until period end, not cut on cancel.
        user.setIsPaid(true);
        subscriptionEndingInDays(20);
        service.processIPN("raw", cancelParams("subscr_cancel"));
        assertTrue(user.isPaid());
    }

    @Test
    public void cancel_withPeriodAlreadyEnded_unsetsPaid() {
        user.setIsPaid(true);
        subscriptionEndingInDays(-30);
        service.processIPN("raw", cancelParams("subscr_cancel"));
        assertFalse(user.isPaid());
    }

    @Test
    public void cancel_withoutKnownPeriod_unsetsPaid_evenWithoutItemNumber() {
        user.setIsPaid(true);
        service.processIPN("raw", cancelParams("subscr_cancel"));
        assertFalse(user.isPaid());
    }

    @Test(expected = IllegalArgumentException.class)
    public void cancel_wrongReceiver_rejected() {
        // Someone else's subscription IPN pointed at our notify_url
        // must not unpay our member.
        user.setIsPaid(true);
        Map<String, String> p = cancelParams("subscr_cancel");
        p.put("receiver_email", "attacker@example.com");
        service.processIPN("raw", p);
    }

    @Test
    public void eot_withPeriodEnded_unsetsPaid() {
        user.setIsPaid(true);
        subscriptionEndingInDays(-1);
        // -1d is inside the 5d grace: still paid. Use -30 for ended.
        subscriptionEndingInDays(-30);
        service.processIPN("raw", cancelParams("subscr_eot"));
        assertFalse(user.isPaid());
    }

    @Test
    public void eot_withNewerPaymentPeriodRunning_keepsPaid() {
        // Resubscribed: old sub's eot must not cut the new period.
        user.setIsPaid(true);
        subscriptionEndingInDays(90);
        service.processIPN("raw", cancelParams("subscr_eot"));
        assertTrue(user.isPaid());
    }

    @Test
    public void reversal_unsetsPaidImmediately_evenMidPeriod() {
        user.setIsPaid(true);
        subscriptionEndingInDays(90);
        Map<String, String> p = paymentParams();
        p.put("payment_status", "Reversed");
        service.processIPN("raw", p);
        assertFalse(user.isPaid());
    }

    @Test
    public void canceledReversal_restoresPaid_withinPeriod() {
        user.setIsPaid(false);
        subscriptionEndingInDays(90);
        Map<String, String> p = paymentParams();
        p.put("payment_status", "Canceled_Reversal");
        service.processIPN("raw", p);
        assertTrue(user.isPaid());
    }

    @Test
    public void canceledReversal_afterPeriodEnd_doesNotRestore() {
        user.setIsPaid(false);
        subscriptionEndingInDays(-30);
        Map<String, String> p = paymentParams();
        p.put("payment_status", "Canceled_Reversal");
        service.processIPN("raw", p);
        assertFalse(user.isPaid());
    }

    @Test(expected = IllegalArgumentException.class)
    public void canceledReversal_wrongReceiver_rejected() {
        // Free-membership attack: own sub, custom=victim, reversal
        // canceled -> must not credit.
        user.setIsPaid(false);
        Map<String, String> p = paymentParams();
        p.put("payment_status", "Canceled_Reversal");
        p.put("receiver_email", "attacker@example.com");
        service.processIPN("raw", p);
    }

    @Test
    public void refund_unsetsPaidImmediately_evenMidPeriod() {
        user.setIsPaid(true);
        subscriptionEndingInDays(90);
        Map<String, String> p = paymentParams();
        p.put("payment_status", "Refunded");
        p.put("payment_gross", "-39.00");
        service.processIPN("raw", p);
        assertFalse(user.isPaid());
    }

    @Test
    public void refund_unsetsPaid() {
        user.setIsPaid(true);
        Map<String, String> p = paymentParams();
        p.put("payment_status", "Refunded");
        p.put("payment_gross", "-39.00");
        service.processIPN("raw", p);
        assertFalse(user.isPaid());
    }

    // --- Phase 2 grandfathering ---

    private void existingSubscriptionPaidAt(int amountPaid, User owner) {
        Subscription existing = new Subscription();
        existing.setUser(owner);
        existing.setProcessorSubscriptionId("I-123");
        Transaction prior = new Transaction();
        prior.setAmountPaid(amountPaid);
        prior.setProcessorTransactionId("TXN-OLD");
        existing.getTransactions().add(prior);
        when(subscriptionRepository.findByProcessorSubscriptionId("I-123")).thenReturn(existing);
        when(userService.getSubscription(7L)).thenReturn(existing);
    }

    private void raiseProductPriceTo(double newPrice) {
        ProductPrice raised = new ProductPrice();
        raised.setId(2L);
        raised.setPrice(newPrice);
        raised.setCurrency("USD");
        raised.setDurationDays(180);
        when(productPriceRepository.findOne(2L)).thenReturn(raised);
    }

    @Test
    public void grandfatheredRenewal_atHistoricalAmount_acceptedAfterReprice() {
        // Subscriber bought 6mo at $39; row now says $79.99. Their
        // $39 PayPal renewal must still credit.
        raiseProductPriceTo(79.99);
        existingSubscriptionPaidAt(39, user);
        service.processIPN("raw", paymentParams()); // payment_gross=39.00
        assertTrue(user.isPaid());
    }

    @Test(expected = IllegalArgumentException.class)
    public void grandfatheredRenewal_belowHistoricalAmount_rejected() {
        raiseProductPriceTo(79.99);
        existingSubscriptionPaidAt(39, user);
        Map<String, String> p = paymentParams();
        p.put("payment_gross", "20.00");
        service.processIPN("raw", p);
    }

    @Test(expected = IllegalArgumentException.class)
    public void tinyFirstPurchase_stillRejectedAfterReprice() {
        // No existing subscription: grandfathering must not become a
        // discount loophole for new buyers.
        raiseProductPriceTo(79.99);
        Map<String, String> p = paymentParams();
        p.put("payment_gross", "39.00");
        service.processIPN("raw", p);
    }

    @Test(expected = IllegalArgumentException.class)
    public void grandfathering_requiresSubscriptionBelongsToPayer() {
        raiseProductPriceTo(79.99);
        User someoneElse = new User();
        someoneElse.setId(99L);
        existingSubscriptionPaidAt(39, someoneElse);
        service.processIPN("raw", paymentParams());
    }

    // --- Phase 2 annual / resubscribe handling ---

    @Test
    public void annualPurchase_endDate366DaysOut() {
        ProductPrice annual = new ProductPrice();
        annual.setId(14L);
        annual.setPrice(99.99);
        annual.setCurrency("USD");
        annual.setDurationDays(366);
        when(productPriceRepository.findOne(14L)).thenReturn(annual);
        final Subscription[] saved = new Subscription[1];
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> {
            saved[0] = (Subscription) inv.getArguments()[0];
            return saved[0];
        });
        Map<String, String> p = paymentParams();
        p.put("item_number", "14");
        p.put("payment_gross", "99.99");
        long before = System.currentTimeMillis();
        service.processIPN("raw", p);
        assertTrue(user.isPaid());
        long days = (saved[0].getEndDate().getTime() - before) / (24L * 3600 * 1000);
        assertTrue("annual end ~366d, was " + days, days >= 365 && days <= 366);
    }

    @Test
    public void resubscribe_updatesProcessorSubscriptionId_andNeverShortensPeriod() {
        // Existing row from a dead subscription, period still running
        // for 90 more days; buying the 180d plan extends, and the
        // current subscr_id replaces the stale one.
        Subscription existing = new Subscription();
        existing.setUser(user);
        existing.setProcessorSubscriptionId("I-OLD-DEAD");
        java.util.Date existingEnd = new java.util.Date(
                System.currentTimeMillis() + 90L * 24 * 3600 * 1000);
        existing.setEndDate(existingEnd);
        when(userService.getSubscription(7L)).thenReturn(existing);
        service.processIPN("raw", paymentParams()); // I-123, 180d, $39
        assertTrue(user.isPaid());
        org.junit.Assert.assertEquals("I-123", existing.getProcessorSubscriptionId());
        assertTrue(existing.getEndDate().after(existingEnd));
    }

    @Test
    public void shortPurchase_doesNotShortenLongerRemainingPeriod() {
        Subscription existing = new Subscription();
        existing.setUser(user);
        existing.setProcessorSubscriptionId("I-123");
        java.util.Date existingEnd = new java.util.Date(
                System.currentTimeMillis() + 300L * 24 * 3600 * 1000);
        existing.setEndDate(existingEnd);
        when(userService.getSubscription(7L)).thenReturn(existing);
        service.processIPN("raw", paymentParams()); // 180d plan
        org.junit.Assert.assertEquals(existingEnd, existing.getEndDate());
    }
}
