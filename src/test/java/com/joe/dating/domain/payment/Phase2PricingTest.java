package com.joe.dating.domain.payment;

import com.joe.dating.domain.paypal.PayPalService;
import com.joe.dating.rest.PaymentPageData;
import com.joe.dating.rest.PaymentResource;
import com.joe.dating.rest.PayPalProperties;
import com.joe.dating.security.AuthService;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class Phase2PricingTest {

    private ProductPrice row(long id, double price, int days, boolean enabled) {
        ProductPrice p = new ProductPrice();
        p.setId(id);
        p.setPrice(price);
        p.setCurrency("USD");
        p.setDurationDays(days);
        p.setDurationText(days + " days");
        p.setIsEnabled(enabled);
        return p;
    }

    @Test
    public void catalog_hasExactPhase2Prices() {
        List<Phase2Pricing.CatalogEntry> catalog = Phase2Pricing.CATALOG;
        assertEquals(4, catalog.size());
        assertEquals(19.99, catalog.get(0).getPrice(), 0.001);
        assertEquals(30, catalog.get(0).getDurationDays());
        assertEquals(49.99, catalog.get(1).getPrice(), 0.001);
        assertEquals(90, catalog.get(1).getDurationDays());
        assertEquals(79.99, catalog.get(2).getPrice(), 0.001);
        assertEquals(180, catalog.get(2).getDurationDays());
        assertTrue(catalog.get(2).isFeatured());
        assertEquals(99.99, catalog.get(3).getPrice(), 0.001);
        assertEquals(360, catalog.get(3).getDurationDays());
    }

    @Test
    public void matchesEnabledRows_requiresEveryCatalogPrice() {
        Phase2Pricing pricing = new Phase2Pricing(true);
        assertFalse(pricing.matchesEnabledRows(Arrays.asList(
                row(1, 19.0, 30, true), row(2, 29.0, 90, true), row(3, 39.0, 180, true))));
        assertTrue(pricing.matchesEnabledRows(Arrays.asList(
                row(11, 19.99, 30, true), row(12, 49.99, 90, true),
                row(13, 79.99, 180, true), row(14, 99.99, 360, true))));
    }

    @Test
    public void paymentRequest_servesEnabledRowsOnly_andReportsFlagsOffByDefault() {
        ProductPriceRepository repo = mock(ProductPriceRepository.class);
        // Old enabled prices + Phase 2 rows inserted but still disabled:
        // the client must keep seeing only the old prices.
        when(repo.findAll()).thenReturn(Arrays.asList(
                row(1, 19.0, 30, true), row(2, 29.0, 90, true), row(3, 39.0, 180, true),
                row(11, 19.99, 30, false), row(12, 49.99, 90, false),
                row(13, 79.99, 180, false), row(14, 99.99, 360, false)));
        PaymentResource resource = new PaymentResource(
                mock(PayPalService.class), mock(AuthService.class), repo,
                new PayPalProperties(), new Phase2Pricing(false), false,
                "https://example.invalid/verify", true);

        PaymentPageData data = resource.request("token").getBody();
        assertEquals(3, data.getProductPrices().size());
        for (ProductPrice served : data.getProductPrices()) {
            assertTrue(served.getIsEnabled());
            assertTrue(served.getPrice() < 40.0);
        }
        assertFalse(data.isPhase2PricingEnabled());
        assertFalse(data.isStripeEnabled());
    }
}
