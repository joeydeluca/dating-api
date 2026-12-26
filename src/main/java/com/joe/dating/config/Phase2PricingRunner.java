package com.joe.dating.config;

import com.joe.dating.domain.payment.Phase2Pricing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Gated Phase 2 pricing seed/flip (docs/PHASE-2.md,
 * docs/phase-2-pricing.sql), following the Phase1MigrationRunner
 * pattern: the app applies the change through its own datasource,
 * only when explicitly enabled, at startup before serving traffic,
 * and any failure fails startup (Beanstalk keeps the old version
 * serving) instead of serving half-flipped prices.
 *
 * Two separate flags, both OFF by default, so the launch is two
 * deliberate steps with a verification gap between them:
 *
 *   PHASE2_PRICING_SEED_ENABLED=true   insert the 4 Phase 2 rows
 *                                      DISABLED (no user-visible
 *                                      change; /api/payment/request
 *                                      serves enabled rows only)
 *   ... verify rows in DB / logs, turn seed flag off ...
 *   PHASE2_PRICING_FLIP_ENABLED=true   one atomic UPDATE: Phase 2
 *                                      rows enabled, every other
 *                                      row disabled
 *   ... verify /api/payment/request, turn flip flag off, set
 *       PHASE2_PRICING_ENABLED=true ...
 *
 * Setting both in the same restart also works (seed, then flip),
 * but the two-step route is preferred. Take an RDS snapshot before
 * either flag; never rebuild/terminate the Beanstalk environment
 * (RDS is coupled to it).
 *
 * Grandfathering: old rows are disabled, never repriced or deleted,
 * so existing PayPal subscriptions keep renewing with
 * item_number = their original row id and IPN keeps validating
 * against the original price. The flip logs the previously-enabled
 * row ids -- that log line is the rollback record (re-enable those
 * ids, disable the Phase 2 rows; SQL in docs/phase-2-pricing.sql).
 *
 * Idempotent: re-running seed inserts nothing; re-running flip when
 * the enabled set already equals the catalog is a no-op. A mixed
 * state (some Phase 2 rows enabled alongside old rows, or duplicate
 * catalog rows) fails startup loudly rather than guessing.
 */
@Component
public class Phase2PricingRunner {

    private static final Logger log = LoggerFactory.getLogger(Phase2PricingRunner.class);

    static final String SELECT_ALL_ROWS =
            "SELECT id, price, currency, durration_days, is_enabled FROM product_prices";

    static final String INSERT_ROW =
            "INSERT INTO product_prices " +
            "(durration_text, price, currency, durration_days, position_weight, is_featured, is_enabled) " +
            "SELECT ?, ?, ?, ?, ?, ?, 'N' WHERE NOT EXISTS (" +
            "SELECT 1 FROM product_prices WHERE price = ? AND durration_days = ? AND currency = ?)";

    private final JdbcTemplate jdbc;
    private final boolean seedEnabled;
    private final boolean flipEnabled;

    @Autowired
    public Phase2PricingRunner(DataSource dataSource,
                               @Value("${phase2.pricing.seed.enabled:${PHASE2_PRICING_SEED_ENABLED:false}}")
                               boolean seedEnabled,
                               @Value("${phase2.pricing.flip.enabled:${PHASE2_PRICING_FLIP_ENABLED:false}}")
                               boolean flipEnabled) {
        this(new JdbcTemplate(dataSource), seedEnabled, flipEnabled);
    }

    Phase2PricingRunner(JdbcTemplate jdbc, boolean seedEnabled, boolean flipEnabled) {
        this.jdbc = jdbc;
        this.seedEnabled = seedEnabled;
        this.flipEnabled = flipEnabled;
    }

    @PostConstruct
    public void init() {
        if (!seedEnabled && !flipEnabled) {
            log.debug("Phase2PricingRunner disabled (seed/flip flags off); skipping");
            return;
        }
        try {
            if (seedEnabled) {
                seed();
            }
            if (flipEnabled) {
                flip();
            }
        } catch (RuntimeException e) {
            log.error("Phase 2 pricing runner FAILED; failing startup so this version does not serve traffic", e);
            throw new IllegalStateException("Phase 2 pricing seed/flip failed", e);
        }
    }

    void seed() {
        log.warn("Phase2PricingRunner SEED enabled: inserting Phase 2 product_prices rows DISABLED");
        for (Phase2Pricing.CatalogEntry entry : Phase2Pricing.CATALOG) {
            int inserted = jdbc.update(INSERT_ROW,
                    entry.getDurationText(), entry.getPrice(), entry.getCurrency(),
                    entry.getDurationDays(), entry.getPositionWeight(),
                    entry.isFeatured() ? "Y" : "N",
                    entry.getPrice(), entry.getDurationDays(), entry.getCurrency());
            log.info("Phase 2 seed: {} ${} {}d -> {}",
                    entry.getDurationText(), entry.getPrice(), entry.getDurationDays(),
                    inserted > 0 ? "inserted (disabled)" : "already present, skipped");
        }
        requireExactlyOneRowPerCatalogEntry(allRows());
        log.warn("Phase2PricingRunner seed complete. Verify the 4 disabled rows, then disable "
                + "PHASE2_PRICING_SEED_ENABLED. Prices served to users are unchanged.");
    }

    void flip() {
        log.warn("Phase2PricingRunner FLIP enabled: enabling Phase 2 prices, disabling all other rows");
        List<Map<String, Object>> rows = allRows();
        requireExactlyOneRowPerCatalogEntry(rows);

        List<Object> previouslyEnabledIds = new ArrayList<>();
        int catalogEnabled = 0;
        for (Map<String, Object> row : rows) {
            if (isEnabled(row)) {
                previouslyEnabledIds.add(row.get("id"));
                if (catalogEntryFor(row) != null) {
                    catalogEnabled++;
                }
            }
        }
        // Rollback record: keep this line.
        log.warn("Phase 2 flip: previously enabled product_prices ids={} (rollback = re-enable these, "
                + "disable the Phase 2 rows)", previouslyEnabledIds);

        if (catalogEnabled == Phase2Pricing.CATALOG.size()
                && previouslyEnabledIds.size() == Phase2Pricing.CATALOG.size()) {
            log.warn("Phase 2 flip: enabled set already equals the catalog; no-op. "
                    + "Disable PHASE2_PRICING_FLIP_ENABLED now.");
            return;
        }
        if (catalogEnabled > 0) {
            throw new IllegalStateException("Phase 2 flip aborted: mixed state, " + catalogEnabled
                    + " of " + Phase2Pricing.CATALOG.size() + " Phase 2 rows enabled alongside old rows "
                    + previouslyEnabledIds + ". Resolve manually (docs/phase-2-pricing.sql), then retry.");
        }

        // One statement = atomic in InnoDB: there is no instant where
        // both old and new prices (or neither) are enabled.
        StringBuilder sql = new StringBuilder("UPDATE product_prices SET is_enabled = CASE WHEN ");
        List<Object> params = new ArrayList<>();
        for (int i = 0; i < Phase2Pricing.CATALOG.size(); i++) {
            Phase2Pricing.CatalogEntry entry = Phase2Pricing.CATALOG.get(i);
            if (i > 0) {
                sql.append(" OR ");
            }
            sql.append("(price = ? AND durration_days = ? AND currency = ?)");
            params.add(entry.getPrice());
            params.add(entry.getDurationDays());
            params.add(entry.getCurrency());
        }
        sql.append(" THEN 'Y' ELSE 'N' END");
        int updated = jdbc.update(sql.toString(), params.toArray());
        log.info("Phase 2 flip: updated {} product_prices rows", updated);

        verifyEnabledEqualsCatalog();
        log.warn("Phase2PricingRunner flip complete. Verify GET /api/payment/request shows exactly "
                + "19.99/49.99/79.99/99.99, set PHASE2_PRICING_ENABLED=true, then disable "
                + "PHASE2_PRICING_FLIP_ENABLED.");
    }

    private void verifyEnabledEqualsCatalog() {
        List<Map<String, Object>> rows = allRows();
        int enabled = 0;
        for (Map<String, Object> row : rows) {
            if (isEnabled(row)) {
                enabled++;
                if (catalogEntryFor(row) == null) {
                    throw new IllegalStateException("Phase 2 flip verification failed: non-catalog row "
                            + "still enabled: id=" + row.get("id") + " price=" + row.get("price"));
                }
            }
        }
        if (enabled != Phase2Pricing.CATALOG.size()) {
            throw new IllegalStateException("Phase 2 flip verification failed: " + enabled
                    + " rows enabled, expected " + Phase2Pricing.CATALOG.size());
        }
    }

    private void requireExactlyOneRowPerCatalogEntry(List<Map<String, Object>> rows) {
        for (Phase2Pricing.CatalogEntry entry : Phase2Pricing.CATALOG) {
            int matches = 0;
            for (Map<String, Object> row : rows) {
                if (matches(entry, row)) {
                    matches++;
                }
            }
            if (matches != 1) {
                throw new IllegalStateException("Phase 2 pricing: expected exactly 1 product_prices row for "
                        + entry.getDurationText() + " $" + entry.getPrice() + "/" + entry.getDurationDays()
                        + "d, found " + matches + ". Seed first / remove duplicates manually.");
            }
        }
    }

    private Phase2Pricing.CatalogEntry catalogEntryFor(Map<String, Object> row) {
        for (Phase2Pricing.CatalogEntry entry : Phase2Pricing.CATALOG) {
            if (matches(entry, row)) {
                return entry;
            }
        }
        return null;
    }

    private boolean matches(Phase2Pricing.CatalogEntry entry, Map<String, Object> row) {
        Object price = row.get("price");
        Object days = row.get("durration_days");
        Object currency = row.get("currency");
        if (price == null || days == null || currency == null) {
            return false;
        }
        double rowPrice = price instanceof BigDecimal
                ? ((BigDecimal) price).doubleValue()
                : ((Number) price).doubleValue();
        return Math.abs(rowPrice - entry.getPrice()) < 0.01
                && ((Number) days).intValue() == entry.getDurationDays()
                && entry.getCurrency().equalsIgnoreCase(String.valueOf(currency));
    }

    private boolean isEnabled(Map<String, Object> row) {
        return "Y".equalsIgnoreCase(String.valueOf(row.get("is_enabled")));
    }

    private List<Map<String, Object>> allRows() {
        return jdbc.queryForList(SELECT_ALL_ROWS);
    }
}
