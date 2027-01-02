package com.joe.dating.domain.paypal;

import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.analytics.GaPurchaseTracker;
import com.joe.dating.domain.entitlement.PaidEntitlementService;
import com.joe.dating.domain.payment.ProductPrice;
import com.joe.dating.domain.payment.ProductPriceRepository;
import com.joe.dating.domain.payment.Subscription;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.payment.Transaction;
import com.joe.dating.domain.timedoffer.TimedOfferService;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.domain.user.UserService;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * Timed-offer IPN matrix (docs/TIMED-OFFER.md). Real TimedOfferService
 * on H2, mocked repositories like PayPalServiceValidationTest.
 * Plan: product 11, 1 month, regular 19.99, discounted 17.99.
 */
public class PayPalServiceTimedOfferTest {

    private SubscriptionRepository subscriptionRepository;
    private ProductPriceRepository productPriceRepository;
    private UserRepository userRepository;
    private UserService userService;
    private GaPurchaseTracker gaTracker;
    private TimedOfferService timedOffer;
    private PayPalService service;
    private User user;
    private AtomicLong clock;

    private static final long T0 = 1_800_000_000_000L;

    @Before
    public void setup() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:toipn" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute(TimedOfferService.DDL.replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8", ""));
        clock = new AtomicLong(T0);
        timedOffer = new TimedOfferService(jdbc, true, clock::get);

        subscriptionRepository = mock(SubscriptionRepository.class);
        productPriceRepository = mock(ProductPriceRepository.class);
        userRepository = mock(UserRepository.class);
        userService = mock(UserService.class);
        gaTracker = mock(GaPurchaseTracker.class);
        PaidEntitlementService entitlement = new PaidEntitlementService(
                subscriptionRepository, userRepository, mock(CacheConfig.class), 5);
        service = new PayPalService(mock(IPNRepository.class), subscriptionRepository,
                productPriceRepository, userRepository, userService, mock(CacheConfig.class),
                entitlement, null, gaTracker, timedOffer, "owner@example.com");

        user = new User();
        user.setId(7L);
        user.setIsPaid(false);
        when(userRepository.findOne(7L)).thenReturn(user);

        ProductPrice price = new ProductPrice();
        price.setId(11L);
        price.setPrice(19.99);
        price.setCurrency("USD");
        price.setDurationDays(31);
        price.setDurationText("1 Month");
        when(productPriceRepository.findOne(11L)).thenReturn(price);
        when(subscriptionRepository.save(any(Subscription.class)))
                .thenAnswer(inv -> (Subscription) inv.getArguments()[0]);

        timedOffer.getOrStart(7L, false); // first paywall view at T0
    }

    private Map<String, String> signupParams() {
        Map<String, String> p = new HashMap<>();
        p.put("txn_type", "subscr_signup");
        p.put("custom", "7");
        p.put("item_number", "11");
        p.put("subscr_id", "I-123");
        p.put("mc_amount1", "17.99");
        p.put("period1", "1 M");
        p.put("mc_amount3", "19.99");
        p.put("period3", "1 M");
        p.put("mc_currency", "USD");
        p.put("recurring", "1");
        p.put("receiver_email", "owner@example.com");
        return p;
    }

    private Map<String, String> paymentParams(String gross, String txnId) {
        Map<String, String> p = new HashMap<>();
        p.put("txn_type", "subscr_payment");
        p.put("payment_status", "Completed");
        p.put("custom", "7");
        p.put("item_number", "11");
        p.put("subscr_id", "I-123");
        p.put("txn_id", txnId);
        p.put("payment_gross", gross);
        p.put("mc_currency", "USD");
        p.put("receiver_email", "owner@example.com");
        return p;
    }

    /** Subscription row as it exists after the discounted payment credited. */
    private Subscription creditedSubscription(int amountPaid, String txnId) {
        Subscription sub = new Subscription();
        sub.setUser(user);
        sub.setProcessorSubscriptionId("I-123");
        sub.setEndDate(new java.util.Date(System.currentTimeMillis() + 31L * 24 * 3600 * 1000));
        Transaction txn = new Transaction();
        txn.setAmountPaid(amountPaid);
        txn.setProcessorTransactionId(txnId);
        sub.getTransactions().add(txn);
        when(subscriptionRepository.findByProcessorSubscriptionId("I-123")).thenReturn(sub);
        when(userService.getSubscription(7L)).thenReturn(sub);
        return sub;
    }

    @Test
    public void signupThenDiscountedPayment_creditsAndRedeems() {
        service.processIPN("raw", signupParams());
        assertFalse(user.isPaid()); // signup alone grants nothing
        service.processIPN("raw", paymentParams("17.99", "TXN1"));
        assertTrue(user.isPaid());
        TimedOfferService.Offer offer = timedOffer.findByUser(7L);
        assertTrue(offer.isRedeemed());
        assertEquals("TXN1", offer.getRedeemedTxnId());
        // GA value = actual discounted gross, offer trigger attached.
        verify(gaTracker).purchaseSubscription(eq(7L), eq(17.99), eq("USD"), eq("TXN1"),
                eq("11"), anyString(), eq(1), eq(false), eq(TimedOfferService.CAMPAIGN));
    }

    @Test
    public void paymentBeforeSignup_pendingThenSignupCredits() {
        service.processIPN("raw", paymentParams("17.99", "TXN1"));
        assertFalse("pending must not credit before signup validation", user.isPaid());
        assertEquals("TXN1", timedOffer.findByUser(7L).getPendingTxnId());

        service.processIPN("raw", signupParams());
        assertTrue(user.isPaid());
        TimedOfferService.Offer offer = timedOffer.findByUser(7L);
        assertTrue(offer.isRedeemed());
        assertEquals("TXN1", offer.getRedeemedTxnId());
        assertNull(offer.getPendingTxnId());
    }

    @Test(expected = IllegalArgumentException.class)
    public void tamperedAmount1_signupRejected() {
        Map<String, String> p = signupParams();
        p.put("mc_amount1", "1.99");
        service.processIPN("raw", p);
    }

    @Test(expected = IllegalArgumentException.class)
    public void tamperedAmount3_signupRejected() {
        Map<String, String> p = signupParams();
        p.put("mc_amount3", "17.99"); // discount forever attempt
        service.processIPN("raw", p);
    }

    @Test
    public void tamperedSignup_thenDiscountedPaymentDoesNotCredit() {
        Map<String, String> p = signupParams();
        p.put("mc_amount3", "17.99");
        try {
            service.processIPN("raw", p);
            fail("tampered signup must throw");
        } catch (IllegalArgumentException expected) {
            // recorded nothing
        }
        assertNull(timedOffer.findByUser(7L).getSignupValidatedAtMs());
        // Payment lands anyway: stored pending (reconciliation), NOT credited.
        service.processIPN("raw", paymentParams("17.99", "TXN1"));
        assertFalse(user.isPaid());
        assertFalse(timedOffer.findByUser(7L).isRedeemed());
    }

    @Test(expected = IllegalArgumentException.class)
    public void expiredSignup_rejected() {
        clock.set(T0 + 46L * 60 * 1000); // past 30m window + 15m grace
        service.processIPN("raw", signupParams());
    }

    @Test(expected = IllegalArgumentException.class)
    public void signup_wrongReceiver_rejected() {
        Map<String, String> p = signupParams();
        p.put("receiver_email", "attacker@example.com");
        service.processIPN("raw", p);
    }

    @Test
    public void regularSignup_ignored_regularPaymentUnchanged() {
        Map<String, String> signup = signupParams();
        signup.remove("mc_amount1");
        signup.remove("period1");
        service.processIPN("raw", signup); // no throw, no record
        assertNull(timedOffer.findByUser(7L).getSignupValidatedAtMs());
        service.processIPN("raw", paymentParams("19.99", "TXN1"));
        assertTrue(user.isPaid());
        assertFalse("regular purchase does not redeem the offer",
                timedOffer.findByUser(7L).isRedeemed());
    }

    @Test
    public void renewalAtRegular_acceptedAfterRedemption() {
        service.processIPN("raw", signupParams());
        service.processIPN("raw", paymentParams("17.99", "TXN1"));
        assertTrue(user.isPaid());
        creditedSubscription(17, "TXN1"); // amount_paid int truncation
        service.processIPN("raw", paymentParams("19.99", "TXN2"));
        assertTrue(user.isPaid());
    }

    @Test(expected = IllegalArgumentException.class)
    public void renewalAtDiscount_rejectedAfterRedemption() {
        service.processIPN("raw", signupParams());
        service.processIPN("raw", paymentParams("17.99", "TXN1"));
        creditedSubscription(17, "TXN1");
        service.processIPN("raw", paymentParams("17.99", "TXN2"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void grandfatherFloor_discountedTxnDoesNotLowerIt() {
        // Redeemed at 17.99 (stored int 17). Product later repriced
        // in place to 24.99. A renewal at 18.50 sits above the naive
        // floor (17-1) but below the offer's regular 19.99: reject.
        service.processIPN("raw", signupParams());
        service.processIPN("raw", paymentParams("17.99", "TXN1"));
        creditedSubscription(17, "TXN1");
        ProductPrice raised = new ProductPrice();
        raised.setId(11L);
        raised.setPrice(24.99);
        raised.setCurrency("USD");
        raised.setDurationDays(31);
        raised.setDurationText("1 Month");
        when(productPriceRepository.findOne(11L)).thenReturn(raised);
        service.processIPN("raw", paymentParams("18.50", "TXN2"));
    }

    @Test
    public void grandfatherFloor_renewalAtOfferRegular_stillGrandfathersAfterReprice() {
        service.processIPN("raw", signupParams());
        service.processIPN("raw", paymentParams("17.99", "TXN1"));
        creditedSubscription(17, "TXN1");
        ProductPrice raised = new ProductPrice();
        raised.setId(11L);
        raised.setPrice(24.99);
        raised.setCurrency("USD");
        raised.setDurationDays(31);
        raised.setDurationText("1 Month");
        when(productPriceRepository.findOne(11L)).thenReturn(raised);
        service.processIPN("raw", paymentParams("19.99", "TXN2"));
        assertTrue(user.isPaid());
    }

    @Test(expected = IllegalArgumentException.class)
    public void discountedPayment_noOfferRow_rejected() {
        // User 8 never saw the paywall / flag was off for them.
        User other = new User();
        other.setId(8L);
        other.setIsPaid(false);
        when(userRepository.findOne(8L)).thenReturn(other);
        Map<String, String> p = paymentParams("17.99", "TXN9");
        p.put("custom", "8");
        service.processIPN("raw", p);
    }

    @Test
    public void duplicateDiscountedPayment_rejectedNotDoubleCredited() {
        service.processIPN("raw", signupParams());
        service.processIPN("raw", paymentParams("17.99", "TXN1"));
        creditedSubscription(17, "TXN1");
        try {
            service.processIPN("raw", paymentParams("17.99", "TXN1"));
            fail("duplicate discounted payment must throw");
        } catch (IllegalArgumentException expected) {
            // already redeemed
        }
        assertEquals("TXN1", timedOffer.findByUser(7L).getRedeemedTxnId());
    }

    @Test
    public void cancelAndRefund_unchangedForOfferSubscriber() {
        service.processIPN("raw", signupParams());
        service.processIPN("raw", paymentParams("17.99", "TXN1"));
        Subscription credited = creditedSubscription(17, "TXN1");
        // Cancel inside paid period: access kept until period end.
        Map<String, String> cancel = new HashMap<>();
        cancel.put("txn_type", "subscr_cancel");
        cancel.put("custom", "7");
        cancel.put("subscr_id", "I-123");
        cancel.put("receiver_email", "owner@example.com");
        when(subscriptionRepository.findByUserId(7L)).thenReturn(
                java.util.Collections.singletonList(credited));
        service.processIPN("raw", cancel);
        assertTrue(user.isPaid());
        // Refund: access ends immediately.
        Map<String, String> refund = paymentParams("-17.99", "TXN-R");
        refund.put("payment_status", "Refunded");
        service.processIPN("raw", refund);
        assertFalse(user.isPaid());
    }
}
