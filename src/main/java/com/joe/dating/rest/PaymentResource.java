package com.joe.dating.rest;

import com.joe.dating.domain.entitlement.PaidEntitlementService;
import com.joe.dating.domain.payment.Phase2Pricing;
import com.joe.dating.domain.payment.ProductPrice;
import com.joe.dating.domain.payment.ProductPriceRepository;
import com.joe.dating.domain.paypal.PayPalService;
import com.joe.dating.domain.timedoffer.TimedOfferService;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import javax.servlet.http.HttpServletRequest;
import java.util.Enumeration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;


@RestController
@RequestMapping("/api/payment")
public class PaymentResource {
    private final Logger logger = LoggerFactory.getLogger(PaymentResource.class);
    private final static String RESP_VERIFIED = "VERIFIED";
    private final static String PARAM_NAME_CMD = "cmd";
    private final static String PARAM_VAL_CMD = "_notify-validate";
    private String paypalVerifyUrl;
    private boolean enablePaypalIpnVerification;

    private final PayPalService payPalService;
    private final AuthService authService;
    private final ProductPriceRepository productPriceRepository;
    private final PayPalProperties payPalProperties;
    private final Phase2Pricing phase2Pricing;
    private final TimedOfferService timedOfferService;
    private final PaidEntitlementService paidEntitlementService;
    private final UserRepository userRepository;

    @Autowired
    public PaymentResource(PayPalService payPalService,
                           AuthService authService,
                           ProductPriceRepository productPriceRepository,
                           PayPalProperties payPalProperties,
                           Phase2Pricing phase2Pricing,
                           TimedOfferService timedOfferService,
                           PaidEntitlementService paidEntitlementService,
                           UserRepository userRepository,
                           @Value("${paypal.verify-url}") String paypalVerifyUrl,
                           @Value("${paypal.enable-ipn-verification}") boolean enablePaypalIpnVerification) {
        this.payPalService = payPalService;
        this.authService = authService;
        this.productPriceRepository = productPriceRepository;
        this.payPalProperties = payPalProperties;
        this.phase2Pricing = phase2Pricing;
        this.timedOfferService = timedOfferService;
        this.paidEntitlementService = paidEntitlementService;
        this.userRepository = userRepository;
        this.paypalVerifyUrl = paypalVerifyUrl;
        this.enablePaypalIpnVerification = enablePaypalIpnVerification;
    }

    // Test/legacy constructor: no timed offer wired (offer inactive).
    public PaymentResource(PayPalService payPalService,
                           AuthService authService,
                           ProductPriceRepository productPriceRepository,
                           PayPalProperties payPalProperties,
                           Phase2Pricing phase2Pricing,
                           String paypalVerifyUrl,
                           boolean enablePaypalIpnVerification) {
        this(payPalService, authService, productPriceRepository, payPalProperties,
                phase2Pricing, null, null, null, paypalVerifyUrl, enablePaypalIpnVerification);
    }

    @PostMapping("/ipn")
    public ResponseEntity<Void> ipn(@RequestBody String rawBody, HttpServletRequest request) {
        // Do not log the raw body: it contains payer PII. txn_id/type are enough.
        String txnId = request.getParameter("txn_id");
        logger.info("IPN received. txn_type={} txn_id={}", request.getParameter("txn_type"), txnId);

        try {
            Map<String, String> paramsForService = new HashMap<>();
            Enumeration<String> names = request.getParameterNames();
            while (names.hasMoreElements()) {
                String param = names.nextElement();
                paramsForService.put(param, request.getParameter(param));
            }

            if (verifyWithPayPal(rawBody)) {
                payPalService.processIPN(rawBody, paramsForService);
            } else {
                logger.error("IPN verification failed. txn_id={}", txnId);
            }

        } catch (Exception e) {
            // Still return 200 (PayPal retries/disables IPN on failures), but
            // make the failure impossible to miss in logs/alerting.
            logger.error("IPN processing FAILED. txn_id={} error={}", txnId, e.getMessage(), e);
        }

        return ResponseEntity.ok().build();
    }

    /**
     * PayPal requires the verification postback to echo the IPN message
     * EXACTLY as received (same fields, same encoding/order), prefixed with
     * cmd=_notify-validate. Re-encoding parsed params can yield INVALID.
     */
    private boolean verifyWithPayPal(String rawBody) {
        if(!enablePaypalIpnVerification) {
            logger.warn("Paypal IPN verification is disabled. Skipping verification.");
            return true;
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        HttpEntity<String> httpEntity = new HttpEntity<>(PARAM_NAME_CMD + "=" + PARAM_VAL_CMD + "&" + rawBody, headers);
        ResponseEntity<String> response = new RestTemplate().postForEntity( paypalVerifyUrl, httpEntity , String.class);

        if(response == null) {
            logger.error("No response from paypal when validating IPN");
            return false;
        }

        if(!RESP_VERIFIED.equals(response.getBody())) {
            logger.error("Paypal IPN validation failed: {}", response.getBody());
            return false;
        }

        return true;
    }

    // NOTE: do not @Cacheable this method. The cache proxy would serve the
    // cached response without running verifyToken, letting any bogus token in
    // (observed live 2026-12-24).
    @GetMapping("/request")
    public ResponseEntity<PaymentPageData> request(@RequestHeader(value = "authorization") String authToken) {
        AuthContext auth = this.authService.verifyToken(authToken);

        PaymentPageData paymentPageData = new PaymentPageData();
        // Enabled rows only. The client renders every row it is given,
        // so disabled rows (e.g. grandfathered old prices, or Phase 2
        // rows inserted before go-live) must never leave the server.
        List<ProductPrice> enabledPrices = new ArrayList<>();
        for (ProductPrice price : productPriceRepository.findAll()) {
            if (price.getIsEnabled()) {
                enabledPrices.add(price);
            }
        }
        if (phase2Pricing.isEnabled() && !phase2Pricing.matchesEnabledRows(enabledPrices)) {
            // Flag flipped before docs/phase-2-pricing.sql was applied.
            // Keep serving the DB rows (never synthetic prices IPN
            // would reject) and make the mismatch loud in logs.
            logger.error("PHASE2_PRICING_ENABLED=true but enabled product_prices rows do not match "
                    + "the Phase 2 catalog; apply docs/phase-2-pricing.sql. Serving DB rows as-is.");
        }
        applyTimedOffer(auth, enabledPrices, paymentPageData);
        paymentPageData.setProductPrices(enabledPrices);
        paymentPageData.setPhase2PricingEnabled(phase2Pricing.isEnabled());
        paymentPageData.setPaypalBusinessName(payPalProperties.getPaypalBusinessName());
        paymentPageData.setPaypalCancelUrl(payPalProperties.getPaypalCancelUrl());
        paymentPageData.setPaypalNotifyUrl(payPalProperties.getPaypalNotifyUrl());
        paymentPageData.setPaypalPurchaseUrl(payPalProperties.getPaypalPurchaseUrl());
        paymentPageData.setPaypalReturnUrl(payPalProperties.getPaypalReturnUrl());
        paymentPageData.setPaypalUnsubscribeUrl(payPalProperties.getPaypalUnsubscribeUrl());

        return ResponseEntity.ok(paymentPageData);

    }

    /**
     * Timed offer (docs/TIMED-OFFER.md): this GET is the first
     * paywall/upgrade view that starts the member's once-ever
     * 30-minute clock -- but only while unpaid. A paid member viewing
     * upgrade options must not burn the offer (and is not shown one).
     * Entitlement is checked live (PaidEntitlementService), not from
     * the JWT isPaid claim, which can be up to 30 days stale.
     * Any failure here leaves the offer inactive and regular prices
     * serving; it must never break the payment page.
     */
    private void applyTimedOffer(AuthContext auth, List<ProductPrice> enabledPrices,
                                 PaymentPageData paymentPageData) {
        paymentPageData.setOfferActive(false);
        paymentPageData.setOfferExpiresAtEpochMs(null);
        paymentPageData.setOfferServerNowEpochMs(System.currentTimeMillis());
        paymentPageData.setOfferDiscountPercent(TimedOfferService.DISCOUNT_PERCENT);
        for (ProductPrice price : enabledPrices) {
            price.setDiscountedPrice(null);
        }
        if (timedOfferService == null || auth == null || auth.getUserId() == null) {
            return;
        }
        try {
            boolean paidEntitled = false;
            if (userRepository != null && paidEntitlementService != null) {
                User user = userRepository.findOne(auth.getUserId());
                // Unknown user (deleted account, stale token): no offer.
                paidEntitled = user == null || paidEntitlementService.isPaidEntitled(user);
            } else {
                paidEntitled = auth.isPaid();
            }
            TimedOfferService.OfferState offer =
                    timedOfferService.getOrStart(auth.getUserId(), paidEntitled);
            paymentPageData.setOfferServerNowEpochMs(offer.getServerNowEpochMs());
            paymentPageData.setOfferDiscountPercent(offer.getDiscountPercent());
            paymentPageData.setOfferActive(offer.isActive());
            // Expiry surfaces for an unredeemed offer active OR
            // expired (expired banner); null otherwise. Discounted
            // prices only while active.
            paymentPageData.setOfferExpiresAtEpochMs(offer.getExpiresAtEpochMs());
            if (offer.isActive()) {
                for (ProductPrice price : enabledPrices) {
                    if (price.getPrice() != null) {
                        price.setDiscountedPrice(
                                TimedOfferService.discountedPrice(price.getPrice()));
                    }
                }
            }
        } catch (RuntimeException e) {
            logger.error("Timed offer apply failed; serving regular prices. user={} error={}",
                    auth.getUserId(), e.getMessage());
            paymentPageData.setOfferActive(false);
            paymentPageData.setOfferExpiresAtEpochMs(null);
            for (ProductPrice price : enabledPrices) {
                price.setDiscountedPrice(null);
            }
        }
    }
}
