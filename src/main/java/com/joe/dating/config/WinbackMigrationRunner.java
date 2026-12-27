package com.joe.dating.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.sql.DataSource;

/**
 * Gated additive migration for express marketing consent + lifecycle
 * tooling (docs/winback-migration.sql). Enable only in deploy window:
 *   WINBACK_MIGRATION_ENABLED=true
 * Consent columns default 'none' and are NEVER backfilled: historical
 * members gave no express marketing consent. Snapshot RDS first.
 */
@Component
public class WinbackMigrationRunner {
    private static final Logger log = LoggerFactory.getLogger(WinbackMigrationRunner.class);

    static final String[] ADD_COLUMNS = {
        "ALTER TABLE users ADD COLUMN marketing_consent_status varchar(16) NOT NULL DEFAULT 'none'",
        "ALTER TABLE users ADD COLUMN marketing_consent_at datetime DEFAULT NULL",
        "ALTER TABLE users ADD COLUMN marketing_consent_source varchar(32) DEFAULT NULL",
        "ALTER TABLE users ADD COLUMN marketing_consent_wording varchar(32) DEFAULT NULL"
    };
    static final String[] COLUMN_NAMES = {
        "marketing_consent_status", "marketing_consent_at",
        "marketing_consent_source", "marketing_consent_wording"
    };
    static final String CREATE_CAMPAIGNS =
        "CREATE TABLE IF NOT EXISTS email_campaigns (" +
        " id bigint(20) NOT NULL AUTO_INCREMENT, campaign_key varchar(64) NOT NULL," +
        " segment varchar(32) DEFAULT NULL, template varchar(32) DEFAULT NULL," +
        " status varchar(16) NOT NULL DEFAULT 'draft', created_at datetime DEFAULT NULL," +
        " PRIMARY KEY (id), UNIQUE KEY uq_campaign_key (campaign_key)" +
        ") ENGINE=InnoDB DEFAULT CHARSET=utf8";
    static final String CREATE_SENDS =
        "CREATE TABLE IF NOT EXISTS email_sends (" +
        " id bigint(20) NOT NULL AUTO_INCREMENT, campaign_key varchar(64) NOT NULL," +
        " user_id int(11) NOT NULL, email_hash varchar(64) DEFAULT NULL," +
        " status varchar(16) NOT NULL DEFAULT 'sent', sent_at datetime DEFAULT NULL," +
        " PRIMARY KEY (id), UNIQUE KEY uq_send_campaign_user (campaign_key, user_id)," +
        " KEY idx_sends_sent_at (sent_at)" +
        ") ENGINE=InnoDB DEFAULT CHARSET=utf8";
    static final String CREATE_SUPPRESSIONS =
        "CREATE TABLE IF NOT EXISTS email_suppressions (" +
        " id bigint(20) NOT NULL AUTO_INCREMENT, email_hash varchar(64) NOT NULL," +
        " reason varchar(32) DEFAULT NULL, created_at datetime DEFAULT NULL," +
        " PRIMARY KEY (id), UNIQUE KEY uq_suppression_hash (email_hash)" +
        ") ENGINE=InnoDB DEFAULT CHARSET=utf8";

    private static final String TABLE_EXISTS =
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?";
    private static final String COLUMN_EXISTS =
        "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?";

    private final JdbcTemplate jdbc;
    private final boolean enabled;

    @Autowired
    public WinbackMigrationRunner(DataSource dataSource,
            @Value("${winback.migration.enabled:${WINBACK_MIGRATION_ENABLED:false}}") boolean enabled) {
        this(new JdbcTemplate(dataSource), enabled);
    }
    WinbackMigrationRunner(JdbcTemplate jdbc, boolean enabled) {
        this.jdbc = jdbc; this.enabled = enabled;
    }

    @PostConstruct
    public void init() {
        if (!enabled) { log.debug("WinbackMigrationRunner disabled; skipping"); return; }
        runMigration();
    }

    void runMigration() {
        log.warn("WinbackMigrationRunner ENABLED: applying consent/lifecycle schema (no consent backfill)");
        try {
            for (int i = 0; i < COLUMN_NAMES.length; i++) {
                if (!columnExists("users", COLUMN_NAMES[i])) {
                    jdbc.execute(ADD_COLUMNS[i]);
                    log.info("Winback migration: added users.{}", COLUMN_NAMES[i]);
                }
            }
            createIfMissing("email_campaigns", CREATE_CAMPAIGNS);
            createIfMissing("email_sends", CREATE_SENDS);
            createIfMissing("email_suppressions", CREATE_SUPPRESSIONS);
            for (String c : COLUMN_NAMES) {
                if (!columnExists("users", c)) throw new IllegalStateException("missing users." + c);
            }
            if (!tableExists("email_campaigns") || !tableExists("email_sends") || !tableExists("email_suppressions")) {
                throw new IllegalStateException("winback tables missing after migration");
            }
            log.warn("WinbackMigrationRunner complete. Disable WINBACK_MIGRATION_ENABLED now.");
        } catch (RuntimeException e) {
            log.error("Winback migration FAILED; failing startup", e);
            throw new IllegalStateException("Winback schema migration failed", e);
        }
    }

    private void createIfMissing(String table, String ddl) {
        if (!tableExists(table)) { jdbc.execute(ddl); log.info("Winback migration: created {}", table); }
    }
    private boolean tableExists(String t) {
        Integer n = jdbc.queryForObject(TABLE_EXISTS, Integer.class, t);
        return n != null && n > 0;
    }
    private boolean columnExists(String t, String c) {
        Integer n = jdbc.queryForObject(COLUMN_EXISTS, Integer.class, t, c);
        return n != null && n > 0;
    }
}
