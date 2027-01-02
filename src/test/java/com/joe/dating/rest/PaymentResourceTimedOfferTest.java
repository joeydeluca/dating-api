package com.joe.dating.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.entitlement.PaidEntitlementService;
import com.joe.dating.domain.payment.Phase2Pricing;
import com.joe.dating.domain.payment.ProductPrice;
import com.joe.dating.domain.payment.ProductPriceRepository;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.paypal.PayPalService;
import com.joe.dating.domain.timedoffer.TimedOfferService;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * GET /api/payment/request timed-offer contract (docs/TIMED-OFFER.md).
 */
public class PaymentResourceTimedOfferTest {

    private ProductPriceRepository priceRepo;
    private AuthService authService;
    private UserRepository userRepository;
    private TimedOfferService timedOffer;
    private PaymentResource resource;
    private User user;
    private AtomicLong clock;

    private static final long T0 = 1_800_000_000_000L;

    private ProductPrice row(long id, double price, int days) {
        ProductPrice p = new ProductPrice();
        p.setId(id);
        p.setPrice(price);
        p.setCurrency("USD");
        p.setDurationDays(days);
        p.setDurationText(days + " days");
        p.setIsEnabled(true);
        return p;
    }

    @Before
    public void setup() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:topay" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute(TimedOfferService.DDL.replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8", ""));
        clock = new AtomicLong(T0);
        timedOffer = new TimedOfferService(jdbc, true, clock::get);

        priceRepo = mock(ProductPriceRepository.class);
        when(priceRepo.findAll()).thenReturn(Arrays.asList(
                row(11, 19.99, 31), row(12, 49.99, 92),
                row(13, 79.99, 184), row(14, 99.99, 366)));

        authService = mock(AuthService.class);
        AuthContext auth = new AuthContext();
        auth.setUserId(7L);
        auth.setPaid(false);
        when(authService.verifyToken("token")).thenReturn(auth);

        user = new User();
        user.setId(7L);
        user.setIsPaid(false);
        userRepository = mock(UserRepository.class);
        when(userRepository.findOne(7L)).thenReturn(user);

        SubscriptionRepository subRepo = mock(SubscriptionRepository.class);
        when(subRepo.findByUserId(7L)).thenReturn(Collections.emptyList());
        PaidEntitlementService entitlement = new PaidEntitlementService(
                subRepo, userRepository, mock(CacheConfig.class), 5);

        resource = new PaymentResource(mock(PayPalService.class), authService, priceRepo,
                new PayPalProperties(), new Phase2Pricing(true),
                timedOffer, entitlement, userRepository,
                "https://example.invalid/verify", true);
    }

    @Test
    public void firstUnpaidView_offerActiveWithDiscountedPrices() throws Exception {
        PaymentPageData data = resource.request("token").getBody();
        assertTrue(data.isOfferActive());
        assertEquals(Long.valueOf(T0 + 30L * 60 * 1000), data.getOfferExpiresAtEpochMs());
        assertEquals(T0, data.getOfferServerNowEpochMs());
        assertEquals(10, data.getOfferDiscountPercent());
        assertEquals(17.99, data.getProductPrices().get(0).getDiscountedPrice(), 0.0001);
        assertEquals(44.99, data.getProductPrices().get(1).getDiscountedPrice(), 0.0001);
        assertEquals(71.99, data.getProductPrices().get(2).getDiscountedPrice(), 0.0001);
        assertEquals(89.99, data.getProductPrices().get(3).getDiscountedPrice(), 0.0001);
        // Regular prices untouched (a3), contract fields serialize.
        assertEquals(19.99, data.getProductPrices().get(0).getPrice(), 0.0001);
        String json = new ObjectMapper().writeValueAsString(data);
        assertTrue(json, json.contains("\"offerActive\":true"));
        assertTrue(json, json.contains("\"offerExpiresAtEpochMs\":" + (T0 + 30L * 60 * 1000)));
        assertTrue(json, json.contains("\"offerServerNowEpochMs\":" + T0));
        assertTrue(json, json.contains("\"offerDiscountPercent\":10"));
        assertTrue(json, json.contains("\"discountedPrice\":17.99"));
    }

    @Test
    public void secondView_sameExpiry() {
        Long expiry = resource.request("token").getBody().getOfferExpiresAtEpochMs();
        clock.addAndGet(5L * 60 * 1000);
        PaymentPageData data = resource.request("token").getBody();
        assertTrue(data.isOfferActive());
        assertEquals(expiry, data.getOfferExpiresAtEpochMs());
        assertEquals(T0 + 5L * 60 * 1000, data.getOfferServerNowEpochMs());
    }

    @Test
    public void expiredView_inactivePastExpiryNullDiscounts() throws Exception {
        resource.request("token");
        clock.set(T0 + 31L * 60 * 1000);
        PaymentPageData data = resource.request("token").getBody();
        assertFalse(data.isOfferActive());
        // Past expiry + offerActive=false is the client's
        // expired-banner signal; discounted prices stay null.
        assertEquals(Long.valueOf(T0 + 30L * 60 * 1000), data.getOfferExpiresAtEpochMs());
        assertEquals(T0 + 31L * 60 * 1000, data.getOfferServerNowEpochMs());
        for (ProductPrice p : data.getProductPrices()) {
            assertNull(p.getDiscountedPrice());
        }
        String json = new ObjectMapper().writeValueAsString(data);
        assertTrue(json, json.contains("\"offerActive\":false"));
        assertTrue(json, json.contains(
                "\"offerExpiresAtEpochMs\":" + (T0 + 30L * 60 * 1000)));
        assertFalse(json, json.contains("\"discountedPrice\":17.99"));
    }

    @Test
    public void redeemedView_inactiveNullExpiryNullDiscounts() {
        resource.request("token");
        assertTrue(timedOffer.markRedeemed(7L, "TXN1"));
        clock.set(T0 + 31L * 60 * 1000);
        PaymentPageData data = resource.request("token").getBody();
        assertFalse(data.isOfferActive());
        assertNull(data.getOfferExpiresAtEpochMs());
        for (ProductPrice p : data.getProductPrices()) {
            assertNull(p.getDiscountedPrice());
        }
    }

    @Test
    public void paidMember_noOfferStarted() {
        user.setIsPaid(true); // entitled, no subscription end known
        PaymentPageData data = resource.request("token").getBody();
        assertFalse(data.isOfferActive());
        assertNull(data.getOfferExpiresAtEpochMs());
        assertNull(timedOffer.findByUser(7L));
        for (ProductPrice p : data.getProductPrices()) {
            assertNull(p.getDiscountedPrice());
        }
    }
}
