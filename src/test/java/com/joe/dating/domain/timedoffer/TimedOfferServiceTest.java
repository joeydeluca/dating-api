package com.joe.dating.domain.timedoffer;

import com.joe.dating.domain.payment.ProductPrice;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class TimedOfferServiceTest {

    private JdbcTemplate jdbc;
    private AtomicLong clock;
    private TimedOfferService service;       // enabled
    private TimedOfferService disabled;      // flag off
    private ProductPrice monthly;            // 19.99, 1 month
    private ProductPrice annual;             // 99.99, 12 months

    private static final long T0 = 1_800_000_000_000L;

    @Before
    public void setup() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:timedoffer" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute(TimedOfferService.DDL.replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8", ""));
        clock = new AtomicLong(T0);
        service = new TimedOfferService(jdbc, true, clock::get);
        disabled = new TimedOfferService(jdbc, false, clock::get);
        monthly = product(11L, 19.99, 31);
        annual = product(14L, 99.99, 366);
    }

    private ProductPrice product(long id, double price, int days) {
        ProductPrice p = new ProductPrice();
        p.setId(id);
        p.setPrice(price);
        p.setCurrency("USD");
        p.setDurationDays(days);
        p.setDurationText(days + " days");
        return p;
    }

    // --- discount formula: ceil(price*0.9)-0.01, floored to .99 ---

    @Test
    public void discountedPrice_exactApprovedPrices() {
        assertEquals(17.99, TimedOfferService.discountedPrice(19.99), 0.0001);
        assertEquals(44.99, TimedOfferService.discountedPrice(49.99), 0.0001);
        assertEquals(71.99, TimedOfferService.discountedPrice(79.99), 0.0001);
        assertEquals(89.99, TimedOfferService.discountedPrice(99.99), 0.0001);
    }

    // --- getOrStart ---

    @Test
    public void firstUnpaidView_startsThirtyMinuteClock() {
        TimedOfferService.OfferState state = service.getOrStart(7L, false);
        assertTrue(state.isActive());
        assertEquals(Long.valueOf(T0 + 30L * 60 * 1000), state.getExpiresAtEpochMs());
        assertEquals(T0, state.getServerNowEpochMs());
        assertEquals(10, state.getDiscountPercent());
    }

    @Test
    public void laterViews_neverResetTheClock() {
        Long expiry = service.getOrStart(7L, false).getExpiresAtEpochMs();
        clock.addAndGet(10L * 60 * 1000);
        TimedOfferService.OfferState again = service.getOrStart(7L, false);
        assertTrue(again.isActive());
        assertEquals(expiry, again.getExpiresAtEpochMs());
        assertEquals(T0 + 10L * 60 * 1000, again.getServerNowEpochMs());
    }

    @Test
    public void expiredOffer_inactiveAndNeverRestarts() {
        service.getOrStart(7L, false);
        clock.set(T0 + 31L * 60 * 1000);
        TimedOfferService.OfferState state = service.getOrStart(7L, false);
        assertFalse(state.isActive());
        // Expired but unredeemed: expiry still surfaced (past, with
        // active=false) so the client can show its expired banner.
        assertEquals(Long.valueOf(T0 + 30L * 60 * 1000), state.getExpiresAtEpochMs());
        // Once ever: a much later view still does not start a new one,
        // and still surfaces the same past expiry.
        clock.set(T0 + 365L * 24 * 3600 * 1000);
        TimedOfferService.OfferState later = service.getOrStart(7L, false);
        assertFalse(later.isActive());
        assertEquals(Long.valueOf(T0 + 30L * 60 * 1000), later.getExpiresAtEpochMs());
        assertEquals(T0, service.findByUser(7L).getStartedAtMs());
    }

    @Test
    public void redeemedOffer_inactive() {
        service.getOrStart(7L, false);
        assertTrue(service.markRedeemed(7L, "TXN1"));
        assertFalse(service.markRedeemed(7L, "TXN2")); // claim exactly once
        TimedOfferService.OfferState state = service.getOrStart(7L, false);
        assertFalse(state.isActive());
        assertNull(state.getExpiresAtEpochMs()); // redeemed: no banner
    }

    @Test
    public void paidMember_doesNotStartOrSeeOffer() {
        TimedOfferService.OfferState state = service.getOrStart(7L, true);
        assertFalse(state.isActive());
        assertNull(state.getExpiresAtEpochMs());
        assertNull(service.findByUser(7L)); // clock not burned
        // ...so when their period later ends, the offer is still there.
        assertTrue(service.getOrStart(7L, false).isActive());
    }

    @Test
    public void disabledFlag_neverStartsOrSurfaces() {
        TimedOfferService.OfferState none = disabled.getOrStart(7L, false);
        assertFalse(none.isActive());
        assertNull(none.getExpiresAtEpochMs());
        assertNull(service.findByUser(7L));
        // Kill switch also hides an already-issued offer on the page,
        // expiry included (no expired banner while disabled)...
        service.getOrStart(7L, false);
        clock.set(T0 + 31L * 60 * 1000); // issued offer now expired
        TimedOfferService.OfferState hidden = disabled.getOrStart(7L, false);
        assertFalse(hidden.isActive());
        assertNull(hidden.getExpiresAtEpochMs());
        // ...but the row survives for IPN honouring.
        assertNotNull(service.findByUser(7L));
    }

    @Test
    public void missingTable_inactiveNeverThrows() {
        jdbc.execute("DROP TABLE timed_offers");
        TimedOfferService.OfferState state = service.getOrStart(7L, false);
        assertFalse(state.isActive());
        assertNull(state.getExpiresAtEpochMs());
        assertNull(service.findByUserQuietly(7L));
        assertNull(service.redeemedRegularAmountForSubscr("I-123"));
    }

    // --- signup validation ---

    private TimedOfferService.Offer validSignup() {
        service.getOrStart(7L, false);
        return service.validateAndRecordSignup(7L, monthly,
                17.99, 1, 19.99, 1, "USD", "I-123", "1");
    }

    @Test
    public void validSignup_recordsTerms() {
        TimedOfferService.Offer offer = validSignup();
        assertEquals("I-123", offer.getSubscrId());
        assertEquals(Long.valueOf(11L), offer.getProductPriceId());
        assertEquals(17.99, offer.getDiscountAmount(), 0.0001);
        assertEquals(19.99, offer.getRegularAmount(), 0.0001);
        assertEquals(Long.valueOf(T0), offer.getSignupValidatedAtMs());
        assertTrue(service.isValidatedDiscountPayment(offer, "I-123", 11L, 17.99));
        assertFalse(service.isValidatedDiscountPayment(offer, "I-OTHER", 11L, 17.99));
        assertFalse(service.isValidatedDiscountPayment(offer, "I-123", 14L, 17.99));
        assertFalse(service.isValidatedDiscountPayment(offer, "I-123", 11L, 17.98));
    }

    @Test
    public void duplicateSignup_idempotentEvenAfterGrace() {
        validSignup();
        clock.set(T0 + 60L * 60 * 1000); // past expiry + grace: PayPal retry
        TimedOfferService.Offer again = service.validateAndRecordSignup(7L, monthly,
                17.99, 1, 19.99, 1, "USD", "I-123", "1");
        assertEquals(Long.valueOf(T0), again.getSignupValidatedAtMs());
    }

    @Test
    public void abandonedCheckout_newSubscrReplacesBeforeRedemption() {
        validSignup();
        TimedOfferService.Offer replaced = service.validateAndRecordSignup(7L, annual,
                89.99, 12, 99.99, 12, "USD", "I-456", "1");
        assertEquals("I-456", replaced.getSubscrId());
        assertEquals(Long.valueOf(14L), replaced.getProductPriceId());
    }

    @Test(expected = IllegalArgumentException.class)
    public void tamperedAmount1_rejected() {
        service.getOrStart(7L, false);
        service.validateAndRecordSignup(7L, monthly, 0.99, 1, 19.99, 1, "USD", "I-123", "1");
    }

    @Test(expected = IllegalArgumentException.class)
    public void tamperedAmount3_discountedRenewal_rejected() {
        service.getOrStart(7L, false);
        // a3 at the discount too = discount forever. Must reject.
        service.validateAndRecordSignup(7L, monthly, 17.99, 1, 17.99, 1, "USD", "I-123", "1");
    }

    @Test(expected = IllegalArgumentException.class)
    public void wrongPeriod_rejected() {
        service.getOrStart(7L, false);
        // 12-month trial period on a 1-month plan.
        service.validateAndRecordSignup(7L, monthly, 17.99, 12, 19.99, 1, "USD", "I-123", "1");
    }

    @Test(expected = IllegalArgumentException.class)
    public void wrongCurrency_rejected() {
        service.getOrStart(7L, false);
        service.validateAndRecordSignup(7L, monthly, 17.99, 1, 19.99, 1, "CAD", "I-123", "1");
    }

    @Test(expected = IllegalArgumentException.class)
    public void nonRecurring_rejected() {
        service.getOrStart(7L, false);
        service.validateAndRecordSignup(7L, monthly, 17.99, 1, 19.99, 1, "USD", "I-123", "0");
    }

    @Test(expected = IllegalArgumentException.class)
    public void signupWithoutOfferRow_rejected() {
        // Never saw the paywall (or flag was off): no discount.
        service.validateAndRecordSignup(7L, monthly, 17.99, 1, 19.99, 1, "USD", "I-123", "1");
    }

    @Test
    public void signupWithinGrace_accepted() {
        service.getOrStart(7L, false);
        clock.set(T0 + 30L * 60 * 1000 + 14L * 60 * 1000); // expiry + 14m
        TimedOfferService.Offer offer = service.validateAndRecordSignup(7L, monthly,
                17.99, 1, 19.99, 1, "USD", "I-123", "1");
        assertNotNull(offer.getSignupValidatedAtMs());
    }

    @Test(expected = IllegalArgumentException.class)
    public void signupAfterGrace_rejected() {
        service.getOrStart(7L, false);
        clock.set(T0 + 30L * 60 * 1000 + 16L * 60 * 1000); // expiry + 16m
        service.validateAndRecordSignup(7L, monthly, 17.99, 1, 19.99, 1, "USD", "I-123", "1");
    }

    @Test(expected = IllegalArgumentException.class)
    public void signupAfterRedemption_rejected() {
        validSignup();
        service.markRedeemed(7L, "TXN1");
        service.validateAndRecordSignup(7L, monthly, 17.99, 1, 19.99, 1, "USD", "I-999", "1");
    }

    // --- pending reconciliation storage ---

    @Test
    public void pending_firstWins_duplicateIgnored_clearWorks() {
        service.getOrStart(7L, false);
        service.storePending(7L, "TXN-P", 17.99, "I-123", 11L);
        service.storePending(7L, "TXN-P", 17.99, "I-123", 11L); // duplicate IPN
        service.storePending(7L, "TXN-Q", 17.99, "I-123", 11L); // conflict: keep first
        TimedOfferService.Offer offer = service.findByUser(7L);
        assertEquals("TXN-P", offer.getPendingTxnId());
        assertEquals(17.99, offer.getPendingAmount(), 0.0001);
        service.clearPending(7L, "TXN-P");
        assertNull(service.findByUser(7L).getPendingTxnId());
    }
}
