package com.joe.dating.domain.paypal;

import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.payment.ProductPrice;
import com.joe.dating.domain.payment.ProductPriceRepository;
import com.joe.dating.domain.payment.Subscription;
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
        service = new PayPalService(ipnRepository, subscriptionRepository, productPriceRepository,
                userRepository, userService, mock(CacheConfig.class), "owner@example.com");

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

    @Test
    public void cancel_unsetsPaid_evenWithoutItemNumber() {
        user.setIsPaid(true);
        Map<String, String> p = new HashMap<>();
        p.put("txn_type", "subscr_cancel");
        p.put("custom", "7");
        p.put("subscr_id", "I-123");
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
}
