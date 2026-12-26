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
 * own. Go-live order (docs/PHASE-2.md): snapshot, seed the new rows
 * DISABLED (PHASE2_PRICING_SEED_ENABLED), verify, flip in one
 * statement (PHASE2_PRICING_FLIP_ENABLED; old rows disabled, never
 * repriced/deleted, so existing PayPal subscriptions keep renewing
 * against their original row), set PHASE2_PRICING_ENABLED=true,
 * verify /api/payment/request. Manual SQL equivalent and rollback
 * are in docs/phase-2-pricing.sql.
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
     * Exact Phase 2 prices (USD), approved by Joey 2026-12-26.
     *   1mo $19.99 | 3mo $49.99 ($16.66/mo, featured / "Most
     *   popular", matching the client) | 6mo $79.99 ($13.33/mo) |
     *   12mo $99.99 ($8.33/mo anchor / "Best value").
     * positionWeight sorts descending in the client, so weights give
     * 1 / 3 / 6 / 12 month display order.
     *
     * durationDays is calendar-safe, NOT 30/90/180/360: PayPal
     * charges every p3 calendar months (p3 = durationDays/30, so
     * 31/92/184/366 still yields 1/3/6/12), while subscription
     * end_date = payment date + durationDays. 360 days for a
     * 12-month plan would expire access 5-6 days before the annual
     * renewal charge; 366 covers a leap year. Same logic: 31/92/184
     * are the longest possible 1/3/6 calendar-month spans.
     */
    public static final List<CatalogEntry> CATALOG;
    static {
        List<CatalogEntry> entries = new ArrayList<>();
        entries.add(new CatalogEntry("1 Month", 19.99, "USD", 31, 4, false));
        entries.add(new CatalogEntry("3 Months", 49.99, "USD", 92, 3, true));
        entries.add(new CatalogEntry("6 Months", 79.99, "USD", 184, 2, false));
        entries.add(new CatalogEntry("12 Months", 99.99, "USD", 366, 1, false));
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

    /**
     * True when the enabled DB rows are EXACTLY the catalog: every
     * entry present and nothing else enabled. A leftover enabled old
     * row would be served (and sold) alongside the new prices, so
     * "contains the catalog" is not good enough.
     */
    public boolean matchesEnabledRows(List<ProductPrice> enabledRows) {
        if (enabledRows == null || enabledRows.size() != CATALOG.size()) {
            return false;
        }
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
