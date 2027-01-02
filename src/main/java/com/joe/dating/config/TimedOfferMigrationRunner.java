package com.joe.dating.config;

import com.joe.dating.domain.timedoffer.TimedOfferService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.sql.DataSource;

/**
 * Gated additive migration for the timed offer (docs/TIMED-OFFER.md,
 * docs/timed-offer-migration.sql). Pattern: WinbackMigrationRunner.
 * Enable only in the deploy window, after an RDS snapshot:
 *   TIMED_OFFER_MIGRATION_ENABLED=true
 * Creates ONLY the new timed_offers table (IF NOT EXISTS, verified
 * after); touches no existing table or row. Disable after the deploy
 * that creates it. TIMED_OFFER_ENABLED (the feature flag) stays false
 * until the client rendering the offer is live.
 */
@Component
public class TimedOfferMigrationRunner {
    private static final Logger log = LoggerFactory.getLogger(TimedOfferMigrationRunner.class);

    static final String CREATE_TIMED_OFFERS = TimedOfferService.DDL;

    private static final String TABLE_EXISTS =
            "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?";

    private final JdbcTemplate jdbc;
    private final boolean enabled;

    @Autowired
    public TimedOfferMigrationRunner(DataSource dataSource,
            @Value("${timed.offer.migration.enabled:${TIMED_OFFER_MIGRATION_ENABLED:false}}") boolean enabled) {
        this(new JdbcTemplate(dataSource), enabled);
    }

    TimedOfferMigrationRunner(JdbcTemplate jdbc, boolean enabled) {
        this.jdbc = jdbc;
        this.enabled = enabled;
    }

    @PostConstruct
    public void init() {
        if (!enabled) {
            log.debug("TimedOfferMigrationRunner disabled; skipping");
            return;
        }
        runMigration();
    }

    void runMigration() {
        log.warn("TimedOfferMigrationRunner ENABLED: creating timed_offers if missing (additive only)");
        try {
            if (!tableExists("timed_offers")) {
                jdbc.execute(CREATE_TIMED_OFFERS);
                log.info("Timed offer migration: created timed_offers");
            }
            if (!tableExists("timed_offers")) {
                throw new IllegalStateException("timed_offers missing after migration");
            }
            log.warn("TimedOfferMigrationRunner complete. Disable TIMED_OFFER_MIGRATION_ENABLED now.");
        } catch (RuntimeException e) {
            log.error("Timed offer migration FAILED; failing startup", e);
            throw new IllegalStateException("Timed offer schema migration failed", e);
        }
    }

    private boolean tableExists(String t) {
        Integer n = jdbc.queryForObject(TABLE_EXISTS, Integer.class, t);
        return n != null && n > 0;
    }
}
