package com.joe.dating.rest;

import com.joe.dating.domain.payment.ProductPrice;
import com.joe.dating.domain.timedoffer.TimedOfferService;

import java.util.List;

public class PaymentPageData {
    private List<ProductPrice> productPrices;
    private String paypalPurchaseUrl;
    private String paypalNotifyUrl;
    private String paypalCancelUrl;
    private String paypalReturnUrl;
    private String paypalUnsubscribeUrl;
    private String paypalBusinessName;
    private boolean phase2PricingEnabled;
    // Timed offer contract (docs/TIMED-OFFER.md): client renders the
    // PayPal trial terms (a1=discountedPrice, p1=durationMonths, t1=M)
    // only while offerActive and its countdown from
    // offerExpiresAtEpochMs - offerServerNowEpochMs is > 0; a3/p3/t3
    // always carry the regular price. offerExpiresAtEpochMs carries
    // the expiry of an unredeemed offer whether active or expired
    // (past + offerActive=false is the client's expired-banner
    // signal); it is null when there is no unredeemed offer to
    // surface (none / redeemed / disabled / paid / no table).
    // discountedPrice is set only while offerActive.
    private boolean offerActive;
    private Long offerExpiresAtEpochMs;
    private long offerServerNowEpochMs;
    private int offerDiscountPercent = TimedOfferService.DISCOUNT_PERCENT;

    public List<ProductPrice> getProductPrices() {
        return productPrices;
    }

    public void setProductPrices(List<ProductPrice> productPrices) {
        this.productPrices = productPrices;
    }

    public String getPaypalPurchaseUrl() {
        return paypalPurchaseUrl;
    }

    public void setPaypalPurchaseUrl(String paypalPurchaseUrl) {
        this.paypalPurchaseUrl = paypalPurchaseUrl;
    }

    public String getPaypalNotifyUrl() {
        return paypalNotifyUrl;
    }

    public void setPaypalNotifyUrl(String paypalNotifyUrl) {
        this.paypalNotifyUrl = paypalNotifyUrl;
    }

    public String getPaypalCancelUrl() {
        return paypalCancelUrl;
    }

    public void setPaypalCancelUrl(String paypalCancelUrl) {
        this.paypalCancelUrl = paypalCancelUrl;
    }

    public String getPaypalReturnUrl() {
        return paypalReturnUrl;
    }

    public void setPaypalReturnUrl(String paypalReturnUrl) {
        this.paypalReturnUrl = paypalReturnUrl;
    }

    public String getPaypalBusinessName() {
        return paypalBusinessName;
    }

    public void setPaypalBusinessName(String paypalBusinessName) {
        this.paypalBusinessName = paypalBusinessName;
    }

    public boolean isPhase2PricingEnabled() {
        return phase2PricingEnabled;
    }

    public void setPhase2PricingEnabled(boolean phase2PricingEnabled) {
        this.phase2PricingEnabled = phase2PricingEnabled;
    }


    public boolean isOfferActive() {
        return offerActive;
    }

    public void setOfferActive(boolean offerActive) {
        this.offerActive = offerActive;
    }

    public Long getOfferExpiresAtEpochMs() {
        return offerExpiresAtEpochMs;
    }

    public void setOfferExpiresAtEpochMs(Long offerExpiresAtEpochMs) {
        this.offerExpiresAtEpochMs = offerExpiresAtEpochMs;
    }

    public long getOfferServerNowEpochMs() {
        return offerServerNowEpochMs;
    }

    public void setOfferServerNowEpochMs(long offerServerNowEpochMs) {
        this.offerServerNowEpochMs = offerServerNowEpochMs;
    }

    public int getOfferDiscountPercent() {
        return offerDiscountPercent;
    }

    public void setOfferDiscountPercent(int offerDiscountPercent) {
        this.offerDiscountPercent = offerDiscountPercent;
    }

    public String getPaypalUnsubscribeUrl() {
        return paypalUnsubscribeUrl;
    }

    public void setPaypalUnsubscribeUrl(String paypalUnsubscribeUrl) {
        this.paypalUnsubscribeUrl = paypalUnsubscribeUrl;
    }
}
