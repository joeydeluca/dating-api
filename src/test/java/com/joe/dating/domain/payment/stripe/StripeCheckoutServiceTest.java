package com.joe.dating.domain.payment.stripe;

import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.payment.ProductPrice;
import com.joe.dating.domain.payment.ProductPriceRepository;
import com.joe.dating.domain.payment.Subscription;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.rest.StripeResource;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpStatus;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class StripeCheckoutServiceTest {

    private ProductPriceRepository productPriceRepository;
    private SubscriptionRepository subscriptionRepository;
    private UserRepository userRepository;
    private UserService userService;
    private User user;
    private ProductPrice price;

    @Before
    public void setup() {
        productPriceRepository = mock(ProductPriceRepository.class);
        subscriptionRepository = mock(SubscriptionRepository.class);
        userRepository = mock(UserRepository.class);
        userService = mock(UserService.class);
        user = new User();
        user.setId(7L);
        user.setIsPaid(false);
        when(userRepository.findOne(7L)).thenReturn(user);
        price = new ProductPrice();
        price.setId(3L);
        price.setPrice(79.99);
        price.setCurrency("USD");
        price.setDurationDays(180);
        price.setDurationText("6 Months");
        price.setIsEnabled(true);
        when(productPriceRepository.findOne(3L)).thenReturn(price);
        when(subscriptionRepository.save(any(Subscription.class)))
                .thenAnswer(inv -> (Subscription) inv.getArguments()[0]);
    }

    private StripeCheckoutService service(boolean enabled, String secret, String webhookSecret) {
        return new StripeCheckoutService(productPriceRepository, subscriptionRepository,
                userRepository, userService, mock(CacheConfig.class),
                enabled, secret, webhookSecret, "https://example.invalid/ok", "https://example.invalid/cancel");
    }

    private String sign(String payload, String secret, long timestamp) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal((timestamp + "." + payload).getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) {
            hex.append(String.format("%02x", b));
        }
        return "t=" + timestamp + ",v1=" + hex;
    }

    @Test
    public void disabledByDefault_endpointsRefuse() throws Exception {
        StripeCheckoutService disabled = service(false, "", "");
        assertFalse(disabled.isEnabled());
        assertFalse(disabled.isCheckoutConfigured());
        assertFalse(disabled.isWebhookConfigured());

        StripeResource resource = new StripeResource(mock(com.joe.dating.security.AuthService.class),
                userService, productPriceRepository, disabled);
        assertEquals(HttpStatus.NOT_IMPLEMENTED,
                resource.webhook("{}", "t=1,v1=abc").getStatusCode());
    }

    @Test
    public void enabledWithoutKeys_notConfigured() {
        StripeCheckoutService s = service(true, "", "");
        assertFalse(s.isCheckoutConfigured());
        assertFalse(s.isWebhookConfigured());
    }

    @Test
    public void signatureVerification_acceptsValid_rejectsTamperedAndStale() throws Exception {
        String payload = "{\"type\":\"checkout.session.completed\"}";
        long now = 1700000000L;
        String header = sign(payload, "whsec_test", now);
        assertTrue(StripeCheckoutService.verifySignature(payload, header, "whsec_test", now));
        assertFalse(StripeCheckoutService.verifySignature(payload + " ", header, "whsec_test", now));
        assertFalse(StripeCheckoutService.verifySignature(payload, header, "whsec_wrong", now));
        assertFalse(StripeCheckoutService.verifySignature(payload, header, "whsec_test", now + 3600));
        assertFalse(StripeCheckoutService.verifySignature(payload, null, "whsec_test", now));
    }

    private String checkoutCompletedPayload(long amountTotalCents) {
        return "{\"type\":\"checkout.session.completed\",\"data\":{\"object\":{"
                + "\"id\":\"cs_test_1\",\"subscription\":\"sub_test_1\","
                + "\"amount_total\":" + amountTotalCents + ",\"currency\":\"usd\","
                + "\"metadata\":{\"user_id\":\"7\",\"product_price_id\":\"3\"}}}}";
    }

    @Test
    public void checkoutCompleted_setsPaid_andIsIdempotent() throws Exception {
        StripeCheckoutService s = service(true, "sk_test", "whsec_test");
        assertEquals("paid", s.handleEvent(checkoutCompletedPayload(7999)));
        assertTrue(user.isPaid());

        // Stripe retries webhooks: same session must not double-credit.
        Subscription existing = new Subscription();
        existing.setUser(user);
        existing.setProcessorSubscriptionId("sub_test_1");
        com.joe.dating.domain.payment.Transaction prior = new com.joe.dating.domain.payment.Transaction();
        prior.setProcessorTransactionId("cs_test_1");
        existing.getTransactions().add(prior);
        when(subscriptionRepository.findByProcessorSubscriptionId("sub_test_1")).thenReturn(existing);
        assertEquals("duplicate", s.handleEvent(checkoutCompletedPayload(7999)));
    }

    @Test
    public void checkoutCompleted_amountTooLow_rejected() throws Exception {
        StripeCheckoutService s = service(true, "sk_test", "whsec_test");
        assertEquals("amount_mismatch", s.handleEvent(checkoutCompletedPayload(100)));
        assertFalse(user.isPaid());
    }

    @Test
    public void subscriptionDeleted_setsUnpaid() throws Exception {
        user.setIsPaid(true);
        Subscription existing = new Subscription();
        existing.setUser(user);
        existing.setProcessorSubscriptionId("sub_test_1");
        when(subscriptionRepository.findByProcessorSubscriptionId("sub_test_1")).thenReturn(existing);
        StripeCheckoutService s = service(true, "sk_test", "whsec_test");
        String payload = "{\"type\":\"customer.subscription.deleted\",\"data\":{\"object\":{\"id\":\"sub_test_1\"}}}";
        assertEquals("subscription_deleted_unpaid", s.handleEvent(payload));
        assertFalse(user.isPaid());
    }
}
