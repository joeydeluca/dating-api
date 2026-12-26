package com.joe.dating.rest;

import com.joe.dating.domain.payment.ProductPrice;
import com.joe.dating.domain.payment.ProductPriceRepository;
import com.joe.dating.domain.payment.stripe.StripeCheckoutService;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stripe endpoints, inert until STRIPE_ENABLED=true and keys are set
 * in the environment (see docs/PHASE-2.md). Disabled/unconfigured
 * responses are explicit so the client can hide the card option and
 * keep showing PayPal.
 */
@RestController
@RequestMapping("/api/payment/stripe")
public class StripeResource {

    private final Logger logger = LoggerFactory.getLogger(StripeResource.class);
    private final AuthService authService;
    private final UserService userService;
    private final ProductPriceRepository productPriceRepository;
    private final StripeCheckoutService stripeCheckoutService;

    public StripeResource(AuthService authService, UserService userService,
                          ProductPriceRepository productPriceRepository,
                          StripeCheckoutService stripeCheckoutService) {
        this.authService = authService;
        this.userService = userService;
        this.productPriceRepository = productPriceRepository;
        this.stripeCheckoutService = stripeCheckoutService;
    }

    public static class CheckoutRequest {
        private Long productPriceId;
        public Long getProductPriceId() { return productPriceId; }
        public void setProductPriceId(Long productPriceId) { this.productPriceId = productPriceId; }
    }

    @PostMapping("/checkout-session")
    public ResponseEntity<Map<String, Object>> checkoutSession(
            @RequestHeader(value = "authorization") String authToken,
            @RequestBody CheckoutRequest request) throws Exception {
        AuthContext authContext = this.authService.verifyToken(authToken);
        if (!stripeCheckoutService.isEnabled()) {
            return error(HttpStatus.NOT_IMPLEMENTED, "STRIPE_NOT_ENABLED");
        }
        if (!stripeCheckoutService.isCheckoutConfigured()) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "STRIPE_NOT_CONFIGURED");
        }
        ProductPrice productPrice = request == null || request.getProductPriceId() == null
                ? null : productPriceRepository.findOne(request.getProductPriceId());
        if (productPrice == null || !productPrice.getIsEnabled()) {
            return error(HttpStatus.BAD_REQUEST, "UNKNOWN_PRODUCT_PRICE");
        }
        User user = userService.findOne(authContext.getUserId());
        StripeCheckoutService.CheckoutSession session =
                stripeCheckoutService.createCheckoutSession(user, productPrice);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sessionId", session.getId());
        body.put("url", session.getUrl());
        return ResponseEntity.ok(body);
    }

    @PostMapping("/webhook")
    public ResponseEntity<Map<String, Object>> webhook(
            @RequestBody String rawBody,
            @RequestHeader(value = "Stripe-Signature", required = false) String signature) throws Exception {
        if (!stripeCheckoutService.isEnabled()) {
            return error(HttpStatus.NOT_IMPLEMENTED, "STRIPE_NOT_ENABLED");
        }
        if (!stripeCheckoutService.isWebhookConfigured()) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "STRIPE_NOT_CONFIGURED");
        }
        if (!stripeCheckoutService.verifyWebhook(rawBody, signature)) {
            logger.error("Stripe webhook signature verification failed");
            return error(HttpStatus.BAD_REQUEST, "INVALID_SIGNATURE");
        }
        String result = stripeCheckoutService.handleEvent(rawBody);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("received", true);
        body.put("result", result);
        return ResponseEntity.ok(body);
    }

    private ResponseEntity<Map<String, Object>> error(HttpStatus status, String code) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        return new ResponseEntity<>(body, status);
    }
}
