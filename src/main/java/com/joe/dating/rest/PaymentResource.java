package com.joe.dating.rest;

import com.joe.dating.domain.payment.Phase2Pricing;
import com.joe.dating.domain.payment.ProductPrice;
import com.joe.dating.domain.payment.ProductPriceRepository;
import com.joe.dating.domain.paypal.PayPalService;
import com.joe.dating.security.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    private final boolean stripeEnabled;

    public PaymentResource(PayPalService payPalService,
                           AuthService authService,
                           ProductPriceRepository productPriceRepository,
                           PayPalProperties payPalProperties,
                           Phase2Pricing phase2Pricing,
                           @Value("${STRIPE_ENABLED:${stripe.enabled:false}}") boolean stripeEnabled,
                           @Value("${paypal.verify-url}") String paypalVerifyUrl,
                           @Value("${paypal.enable-ipn-verification}") boolean enablePaypalIpnVerification) {
        this.payPalService = payPalService;
        this.authService = authService;
        this.productPriceRepository = productPriceRepository;
        this.payPalProperties = payPalProperties;
        this.phase2Pricing = phase2Pricing;
        this.stripeEnabled = stripeEnabled;
        this.paypalVerifyUrl = paypalVerifyUrl;
        this.enablePaypalIpnVerification = enablePaypalIpnVerification;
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
        this.authService.verifyToken(authToken);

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
        paymentPageData.setProductPrices(enabledPrices);
        paymentPageData.setPhase2PricingEnabled(phase2Pricing.isEnabled());
        paymentPageData.setStripeEnabled(stripeEnabled);
        paymentPageData.setPaypalBusinessName(payPalProperties.getPaypalBusinessName());
        paymentPageData.setPaypalCancelUrl(payPalProperties.getPaypalCancelUrl());
        paymentPageData.setPaypalNotifyUrl(payPalProperties.getPaypalNotifyUrl());
        paymentPageData.setPaypalPurchaseUrl(payPalProperties.getPaypalPurchaseUrl());
        paymentPageData.setPaypalReturnUrl(payPalProperties.getPaypalReturnUrl());
        paymentPageData.setPaypalUnsubscribeUrl(payPalProperties.getPaypalUnsubscribeUrl());

        return ResponseEntity.ok(paymentPageData);

    }
}
