package com.joe.dating.domain.payment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Phase 2 price catalog (see docs/PHASE-2.md and
 * docs/phase-2-pricing.sql).
 *
 * Prices are DB-driven (product_prices rows; PayPal IPN validates the
 * amount against the row named by item_number), so this catalog is
 * NOT served directly: serving synthetic prices with no DB row would
 * make IPN reject every purchase. The catalog is the source of truth
 * for the SQL seed and for the sanity check in PaymentResource.
 *
 * PHASE2_PRICING_ENABLED defaults to false and changes nothing on its
 * own. Go-live order: (1) apply docs/phase-2-pricing.sql, which
 * inserts the new rows and disables (never reprices/deletes) the old
 * ones so existing PayPal subscriptions keep renewing against their
 * original row; (2) set PHASE2_PRICING_ENABLED=true; (3) verify
 * /api/payment/request. Rollback is the reverse SQL in that file.
 */
@Component
public class Phase2Pricing {

    public static class CatalogEntry {
        private final String durationText;
        private final double price;
        private final String currency;
        private final int durationDays;
        private final int positionWeight;
        private final boolean featured;

        public CatalogEntry(String durationText, double price, String currency,
                            int durationDays, int positionWeight, boolean featured) {
            this.durationText = durationText;
            this.price = price;
            this.currency = currency;
            this.durationDays = durationDays;
            this.positionWeight = positionWeight;
            this.featured = featured;
        }

        public String getDurationText() { return durationText; }
        public double getPrice() { return price; }
        public String getCurrency() { return currency; }
        public int getDurationDays() { return durationDays; }
        public int getPositionWeight() { return positionWeight; }
        public boolean isFeatured() { return featured; }
    }

    /**
     * Exact Phase 2 prices (USD). Entry stays ~$19 to protect the
     * conversion the landing page already advertises; the raise is on
     * the longer plans, which were priced at $9.67/mo (3mo) and
     * $6.50/mo (6mo) vs a direct competitor at ~$21/mo effective.
     *   1mo $19.99 | 3mo $49.99 ($16.66/mo) | 6mo $79.99 ($13.33/mo,
     *   featured) | 12mo $99.99 ($8.33/mo anchor).
     * positionWeight sorts descending in the client, so weights give
     * 1 / 3 / 6 / 12 month display order.
     */
    public static final List<CatalogEntry> CATALOG;
    static {
        List<CatalogEntry> entries = new ArrayList<>();
        entries.add(new CatalogEntry("1 Month", 19.99, "USD", 30, 4, false));
        entries.add(new CatalogEntry("3 Months", 49.99, "USD", 90, 3, false));
        entries.add(new CatalogEntry("6 Months", 79.99, "USD", 180, 2, true));
        entries.add(new CatalogEntry("12 Months", 99.99, "USD", 360, 1, false));
        CATALOG = Collections.unmodifiableList(entries);
    }

    private final boolean enabled;

    public Phase2Pricing(@Value("${PHASE2_PRICING_ENABLED:${phase2.pricing.enabled:false}}") boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public List<CatalogEntry> catalog() {
        return CATALOG;
    }

    /** True when an enabled DB row exists for every catalog entry. */
    public boolean matchesEnabledRows(List<ProductPrice> enabledRows) {
        for (CatalogEntry entry : CATALOG) {
            boolean found = false;
            for (ProductPrice row : enabledRows) {
                if (row.getDurationDays() == entry.getDurationDays()
                        && row.getPrice() != null
                        && Math.abs(row.getPrice() - entry.getPrice()) < 0.01
                        && entry.getCurrency().equalsIgnoreCase(row.getCurrency())) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }
}
