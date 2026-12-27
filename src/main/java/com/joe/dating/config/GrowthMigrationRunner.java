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
 * Additive schema for account restore, bans, report resolution, and
 * consented testimonials. Prod Hibernate is ddl-auto=none, so this
 * runner applies idempotent DDL on startup (CREATE TABLE IF NOT EXISTS /
 * ADD COLUMN when missing). Failures abort startup so Beanstalk keeps
 * the previous version. H2 tests skip this runner; Hibernate creates
 * the entity mapping instead.
 *
 * Snapshot RDS before the first deploy that includes this class.
 */
@Component
public class GrowthMigrationRunner {
    private static final Logger log = LoggerFactory.getLogger(GrowthMigrationRunner.class);

    static final String CREATE_TESTIMONIALS =
            "CREATE TABLE IF NOT EXISTS testimonials (" +
            "  id bigint(20) NOT NULL AUTO_INCREMENT," +
            "  user_id int(11) NOT NULL," +
            "  display_name varchar(40) NOT NULL," +
            "  body varchar(500) NOT NULL," +
            "  consent char(1) NOT NULL DEFAULT 'N'," +
            "  status varchar(16) NOT NULL DEFAULT 'pending'," +
            "  created_at datetime DEFAULT NULL," +
            "  reviewed_at datetime DEFAULT NULL," +
            "  PRIMARY KEY (id)," +
            "  KEY idx_testimonials_status (status)," +
            "  KEY idx_testimonials_user (user_id)" +
            ") ENGINE=InnoDB DEFAULT CHARSET=utf8";

    private static final String TABLE_EXISTS =
            "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?";
    private static final String COLUMN_EXISTS =
            "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?";

    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final boolean h2;

    @Autowired
    public GrowthMigrationRunner(DataSource dataSource,
                                 @Value("${growth.migration.enabled:${GROWTH_MIGRATION_ENABLED:true}}") boolean enabled) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.enabled = enabled;
        this.h2 = detectH2(dataSource);
    }

    GrowthMigrationRunner(JdbcTemplate jdbc, boolean enabled, boolean h2) {
        this.jdbc = jdbc;
        this.enabled = enabled;
        this.h2 = h2;
    }

    @PostConstruct
    public void init() {
        if (!enabled) {
            log.debug("GrowthMigrationRunner disabled; skipping");
            return;
        }
        if (h2) {
            log.debug("GrowthMigrationRunner skipped on H2");
            return;
        }
        runMigration();
    }

    void runMigration() {
        log.warn("GrowthMigrationRunner: applying additive restore/moderation/testimonial schema");
        try {
            addColumnIfMissing("users", "is_banned",
                    "ALTER TABLE users ADD COLUMN is_banned char(1) NOT NULL DEFAULT 'N'");
            addColumnIfMissing("profile_reports", "status",
                    "ALTER TABLE profile_reports ADD COLUMN status varchar(16) NOT NULL DEFAULT 'open'");
            addColumnIfMissing("profile_reports", "resolved_at",
                    "ALTER TABLE profile_reports ADD COLUMN resolved_at datetime DEFAULT NULL");
            addColumnIfMissing("profile_reports", "resolution",
                    "ALTER TABLE profile_reports ADD COLUMN resolution varchar(32) DEFAULT NULL");
            addColumnIfMissing("profile_reports", "resolution_note",
                    "ALTER TABLE profile_reports ADD COLUMN resolution_note varchar(500) DEFAULT NULL");
            createTableIfMissing("testimonials", CREATE_TESTIMONIALS);
            verify();
            log.warn("GrowthMigrationRunner complete");
        } catch (RuntimeException e) {
            log.error("Growth migration FAILED; failing startup so this version does not serve traffic", e);
            throw new IllegalStateException("Growth schema migration failed", e);
        }
    }

    private void addColumnIfMissing(String table, String column, String ddl) {
        if (!tableExists(table)) {
            log.warn("Growth migration: table {} missing; skipping column {}", table, column);
            return;
        }
        if (columnExists(table, column)) {
            log.info("Growth migration: {}.{} already exists; skipping", table, column);
        } else {
            jdbc.execute(ddl);
            log.info("Growth migration: added {}.{}", table, column);
        }
    }

    private void createTableIfMissing(String table, String ddl) {
        if (tableExists(table)) {
            log.info("Growth migration: table {} already exists; skipping", table);
        } else {
            jdbc.execute(ddl);
            log.info("Growth migration: created table {}", table);
        }
    }

    private void verify() {
        if (!columnExists("users", "is_banned")
                || (tableExists("profile_reports") && !columnExists("profile_reports", "status"))
                || !tableExists("testimonials")) {
            throw new IllegalStateException("Growth migration verification failed");
        }
    }

    private boolean tableExists(String table) {
        Integer count = jdbc.queryForObject(TABLE_EXISTS, Integer.class, table);
        return count != null && count > 0;
    }

    private boolean columnExists(String table, String column) {
        Integer count = jdbc.queryForObject(COLUMN_EXISTS, Integer.class, table, column);
        return count != null && count > 0;
    }

    private static boolean detectH2(DataSource dataSource) {
        try {
            String url = dataSource.getConnection().getMetaData().getURL();
            return url != null && url.toLowerCase().contains("jdbc:h2:");
        } catch (Exception e) {
            return false;
        }
    }
}
