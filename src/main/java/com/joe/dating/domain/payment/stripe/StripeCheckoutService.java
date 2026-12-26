package com.joe.dating.domain.payment.stripe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.payment.ProductPrice;
import com.joe.dating.domain.payment.ProductPriceRepository;
import com.joe.dating.domain.payment.Subscription;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.payment.Transaction;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.domain.user.UserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.transaction.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Calendar;
import java.util.Date;

/**
 * Stripe Checkout + webhook, behind STRIPE_ENABLED (default false).
 *
 * No SDK dependency: Checkout Sessions are created with a form-encoded
 * HTTPS call, which also enables Apple Pay / Google Pay / cards on
 * Stripe's hosted page. Keys come only from the environment
 * (STRIPE_SECRET_KEY, STRIPE_WEBHOOK_SECRET); nothing is in code or
 * properties files. With the flag off (or keys absent) the endpoints
 * refuse and PayPal remains the only checkout. See docs/PHASE-2.md
 * for the enablement checklist; this path has NOT been exercised
 * against a live/sandbox Stripe account yet.
 */
@Transactional(dontRollbackOn = Exception.class)
@Component
public class StripeCheckoutService {

    private final Logger logger = LoggerFactory.getLogger(StripeCheckoutService.class);
    private static final String CHECKOUT_SESSIONS_URL = "https://api.stripe.com/v1/checkout/sessions";
    private static final long SIGNATURE_TOLERANCE_SECONDS = 300;

    private final ProductPriceRepository productPriceRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final UserRepository userRepository;
    private final UserService userService;
    private final CacheConfig cacheConfig;
    private final boolean enabled;
    private final String secretKey;
    private final String webhookSecret;
    private final String successUrl;
    private final String cancelUrl;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public StripeCheckoutService(ProductPriceRepository productPriceRepository,
                                 SubscriptionRepository subscriptionRepository,
                                 UserRepository userRepository,
                                 UserService userService,
                                 CacheConfig cacheConfig,
                                 @Value("${STRIPE_ENABLED:${stripe.enabled:false}}") boolean enabled,
                                 @Value("${STRIPE_SECRET_KEY:${stripe.secret-key:}}") String secretKey,
                                 @Value("${STRIPE_WEBHOOK_SECRET:${stripe.webhook-secret:}}") String webhookSecret,
                                 @Value("${STRIPE_SUCCESS_URL:${stripe.success-url:}}") String successUrl,
                                 @Value("${STRIPE_CANCEL_URL:${stripe.cancel-url:}}") String cancelUrl) {
        this.productPriceRepository = productPriceRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.userRepository = userRepository;
        this.userService = userService;
        this.cacheConfig = cacheConfig;
        this.enabled = enabled;
        this.secretKey = secretKey;
        this.webhookSecret = webhookSecret;
        this.successUrl = successUrl;
        this.cancelUrl = cancelUrl;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isCheckoutConfigured() {
        return enabled && !StringUtils.isEmpty(secretKey)
                && !StringUtils.isEmpty(successUrl) && !StringUtils.isEmpty(cancelUrl);
    }

    public boolean isWebhookConfigured() {
        return enabled && !StringUtils.isEmpty(webhookSecret);
    }

    public static class CheckoutSession {
        private final String id;
        private final String url;
        public CheckoutSession(String id, String url) { this.id = id; this.url = url; }
        public String getId() { return id; }
        public String getUrl() { return url; }
    }

    /** Creates a hosted Checkout Session for a subscription bundle. */
    public CheckoutSession createCheckoutSession(User user, ProductPrice productPrice) throws Exception {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("mode", "subscription");
        form.add("success_url", successUrl);
        form.add("cancel_url", cancelUrl);
        form.add("client_reference_id", String.valueOf(user.getId()));
        form.add("metadata[user_id]", String.valueOf(user.getId()));
        form.add("metadata[product_price_id]", String.valueOf(productPrice.getId()));
        form.add("line_items[0][quantity]", "1");
        form.add("line_items[0][price_data][currency]",
                StringUtils.isEmpty(productPrice.getCurrency()) ? "usd" : productPrice.getCurrency().toLowerCase());
        form.add("line_items[0][price_data][unit_amount]",
                String.valueOf(Math.round(productPrice.getPrice() * 100)));
        form.add("line_items[0][price_data][product_data][name]",
                "Ugly Schmucks membership - " + productPrice.getDurationText());
        form.add("line_items[0][price_data][recurring][interval]", "month");
        form.add("line_items[0][price_data][recurring][interval_count]",
                String.valueOf(Math.max(1, productPrice.getDurationMonths())));

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        headers.set("Authorization", "Bearer " + secretKey);
        ResponseEntity<String> response = new RestTemplate()
                .postForEntity(CHECKOUT_SESSIONS_URL, new HttpEntity<>(form, headers), String.class);
        JsonNode json = objectMapper.readTree(response.getBody());
        return new CheckoutSession(json.path("id").asText(null), json.path("url").asText(null));
    }

    /**
     * Verifies a Stripe-Signature header (t=...,v1=...) as documented
     * by Stripe: HMAC-SHA256 of "{t}.{payload}" with the webhook
     * secret, 5-minute timestamp tolerance, constant-time compare.
     */
    public static boolean verifySignature(String payload, String signatureHeader,
                                          String secret, long nowEpochSeconds) {
        if (payload == null || signatureHeader == null || StringUtils.isEmpty(secret)) {
            return false;
        }
        String timestamp = null;
        String signature = null;
        for (String part : signatureHeader.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length != 2) {
                continue;
            }
            if ("t".equals(kv[0])) {
                timestamp = kv[1];
            } else if ("v1".equals(kv[0])) {
                signature = kv[1];
            }
        }
        if (timestamp == null || signature == null) {
            return false;
        }
        long t;
        try {
            t = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            return false;
        }
        if (Math.abs(nowEpochSeconds - t) > SIGNATURE_TOLERANCE_SECONDS) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestamp + "." + payload).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return MessageDigest.isEqual(hex.toString().getBytes(StandardCharsets.UTF_8),
                    signature.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    public boolean verifyWebhook(String payload, String signatureHeader) {
        return verifySignature(payload, signatureHeader, webhookSecret, System.currentTimeMillis() / 1000);
    }

    /**
     * Handles a verified webhook event. Returns a short result code
     * for logging/response. Amount and currency are validated against
     * the DB product row exactly as PayPal IPN does; the session id is
     * the idempotency key.
     */
    public String handleEvent(String payload) throws Exception {
        JsonNode event = objectMapper.readTree(payload);
        String type = event.path("type").asText("");
        JsonNode object = event.path("data").path("object");

        if ("checkout.session.completed".equals(type)) {
            return handleCheckoutCompleted(object);
        }
        if ("customer.subscription.deleted".equals(type)) {
            String stripeSubscriptionId = object.path("id").asText(null);
            Subscription subscription = stripeSubscriptionId == null ? null
                    : subscriptionRepository.findByProcessorSubscriptionId(stripeSubscriptionId);
            if (subscription != null && subscription.getUser() != null) {
                User user = subscription.getUser();
                logger.info("Stripe subscription deleted; setting user unpaid. user={}", user.getId());
                user.setIsPaid(false);
                userRepository.save(user);
                cacheConfig.evictUserId(user.getId());
                return "subscription_deleted_unpaid";
            }
            return "subscription_deleted_unknown";
        }
        logger.info("Ignoring Stripe event type={}", type);
        return "ignored";
    }

    private String handleCheckoutCompleted(JsonNode session) {
        String sessionId = session.path("id").asText(null);
        Long userId = parseLong(session.path("metadata").path("user_id").asText(null));
        Long productPriceId = parseLong(session.path("metadata").path("product_price_id").asText(null));
        User user = userId == null ? null : userRepository.findOne(userId);
        ProductPrice productPrice = productPriceId == null ? null : productPriceRepository.findOne(productPriceId);
        if (user == null || productPrice == null || sessionId == null) {
            logger.error("Stripe checkout completed but user/product/session unresolved. session={}", sessionId);
            return "unresolved";
        }
        String currency = session.path("currency").asText("");
        String expectedCurrency = StringUtils.isEmpty(productPrice.getCurrency()) ? "USD" : productPrice.getCurrency();
        long amountTotalCents = session.path("amount_total").asLong(-1);
        long expectedCents = Math.round(productPrice.getPrice() * 100);
        if (!expectedCurrency.equalsIgnoreCase(currency) || amountTotalCents < expectedCents - 1) {
            logger.error("Stripe amount/currency mismatch. session={} amount={} expected>={} currency={}",
                    sessionId, amountTotalCents, expectedCents, currency);
            return "amount_mismatch";
        }

        String stripeSubscriptionId = session.path("subscription").asText(null);
        Subscription subscription = stripeSubscriptionId == null ? null
                : subscriptionRepository.findByProcessorSubscriptionId(stripeSubscriptionId);
        if (subscription == null) {
            subscription = userService.getSubscription(user.getId());
        }
        if (subscription != null) {
            for (Transaction prior : subscription.getTransactions()) {
                if (sessionId.equals(prior.getProcessorTransactionId())) {
                    logger.info("Duplicate Stripe checkout session ignored. session={}", sessionId);
                    return "duplicate";
                }
            }
        } else {
            subscription = new Subscription();
            subscription.setUser(user);
            subscription.setStartDate(new Date());
        }
        if (!StringUtils.isEmpty(stripeSubscriptionId)) {
            subscription.setProcessorSubscriptionId(stripeSubscriptionId);
        }
        Calendar calendar = Calendar.getInstance();
        calendar.add(Calendar.DAY_OF_YEAR, productPrice.getDurationDays());
        subscription.setEndDate(calendar.getTime());
        subscription = subscriptionRepository.save(subscription);

        Transaction transaction = new Transaction();
        transaction.setDate(new Date());
        transaction.setUser(user);
        transaction.setAmountPaid((int) (amountTotalCents / 100));
        transaction.setCurrency(currency.toUpperCase());
        transaction.setProductPrice(productPrice);
        transaction.setProcessorTransactionId(sessionId);
        transaction.setSubscription(subscription);
        subscription.getTransactions().add(transaction);
        subscriptionRepository.save(subscription);

        logger.info("Stripe checkout completed; setting user paid. user={} session={}", user.getId(), sessionId);
        user.setIsPaid(true);
        userRepository.save(user);
        cacheConfig.evictUserId(user.getId());
        return "paid";
    }

    private Long parseLong(String value) {
        try {
            return StringUtils.isEmpty(value) ? null : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
