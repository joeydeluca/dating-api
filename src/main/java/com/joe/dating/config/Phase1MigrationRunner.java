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
 * One-shot, gated Phase 1 schema migration (docs/phase-1-migration.sql).
 *
 * Prod Hibernate runs ddl-auto=none, and Muse has no direct prod DB access,
 * so the safest route is letting the app apply its own additive DDL through
 * its existing datasource connection -- but only when explicitly enabled:
 *
 *   PHASE1_MIGRATION_ENABLED=true   (Beanstalk env var, deploy window only)
 *
 * Disabled by default: normal boots do nothing. When enabled this runs in
 * @PostConstruct, i.e. during context startup before the embedded web
 * server accepts traffic, so no request can hit the new code paths before
 * the schema exists. Any failure throws and fails startup (fail-safe:
 * Beanstalk health check fails, old version keeps serving / rollback),
 * rather than serving a half-migrated app.
 *
 * Idempotent: existence is checked in information_schema before every DDL
 * statement. The email_verified backfill to 'Y' runs ONLY when the column
 * was newly added by this run -- at that moment every existing row is a
 * historical member who could not have joined without passing the prod
 * email deliverability check. On any later re-run the column already
 * exists, so the backfill is skipped and new unverified registrations
 * can never be flipped. Still: disable the env var after the deploy.
 *
 * All DDL is additive (two new tables, one new column). Rollback SQL is
 * in docs/phase-1-migration.sql. Take an RDS snapshot before enabling.
 */
@Component
public class Phase1MigrationRunner {

    private static final Logger log = LoggerFactory.getLogger(Phase1MigrationRunner.class);

    static final String CREATE_BLOCKS =
            "CREATE TABLE IF NOT EXISTS blocks (" +
            "  id          bigint(20) NOT NULL AUTO_INCREMENT," +
            "  blocker_id  int(11)    NOT NULL," +
            "  blocked_id  int(11)    NOT NULL," +
            "  created_at  datetime   DEFAULT NULL," +
            "  PRIMARY KEY (id)," +
            "  UNIQUE KEY uq_blocks_pair (blocker_id, blocked_id)," +
            "  KEY idx_blocks_blocked (blocked_id)" +
            ") ENGINE=InnoDB DEFAULT CHARSET=utf8";

    static final String CREATE_PROFILE_REPORTS =
            "CREATE TABLE IF NOT EXISTS profile_reports (" +
            "  id          bigint(20)   NOT NULL AUTO_INCREMENT," +
            "  reporter_id int(11)      NOT NULL," +
            "  reported_id int(11)      NOT NULL," +
            "  reason      varchar(32)  NOT NULL," +
            "  details     varchar(1000) DEFAULT NULL," +
            "  created_at  datetime     DEFAULT NULL," +
            "  PRIMARY KEY (id)," +
            "  KEY idx_reports_reported (reported_id, created_at)," +
            "  KEY idx_reports_reporter (reporter_id, created_at)" +
            ") ENGINE=InnoDB DEFAULT CHARSET=utf8";

    static final String ADD_EMAIL_VERIFIED =
            "ALTER TABLE users ADD COLUMN email_verified varchar(1) NOT NULL DEFAULT 'N'";

    static final String BACKFILL_EMAIL_VERIFIED =
            "UPDATE users SET email_verified = 'Y' WHERE email_verified <> 'Y'";

    private static final String TABLE_EXISTS =
            "SELECT COUNT(*) FROM information_schema.tables " +
            "WHERE table_schema = DATABASE() AND table_name = ?";

    private static final String COLUMN_EXISTS =
            "SELECT COUNT(*) FROM information_schema.columns " +
            "WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?";

    private final JdbcTemplate jdbc;
    private final boolean enabled;

    @Autowired
    public Phase1MigrationRunner(DataSource dataSource,
                                 @Value("${phase1.migration.enabled:${PHASE1_MIGRATION_ENABLED:false}}")
                                 boolean enabled) {
        this(new JdbcTemplate(dataSource), enabled);
    }

    Phase1MigrationRunner(JdbcTemplate jdbc, boolean enabled) {
        this.jdbc = jdbc;
        this.enabled = enabled;
    }

    @PostConstruct
    public void init() {
        if (!enabled) {
            log.debug("Phase1MigrationRunner disabled (PHASE1_MIGRATION_ENABLED not true); skipping");
            return;
        }
        runMigration();
    }

    void runMigration() {
        log.warn("Phase1MigrationRunner ENABLED: applying Phase 1 schema migration");
        try {
            createTableIfMissing("blocks", CREATE_BLOCKS);
            createTableIfMissing("profile_reports", CREATE_PROFILE_REPORTS);
            if (columnExists("users", "email_verified")) {
                log.info("Phase 1 migration: users.email_verified already exists; skipping add + backfill");
            } else {
                jdbc.execute(ADD_EMAIL_VERIFIED);
                log.info("Phase 1 migration: added users.email_verified (default 'N')");
                int updated = jdbc.update(BACKFILL_EMAIL_VERIFIED);
                log.info("Phase 1 migration: backfilled email_verified='Y' for {} existing users", updated);
            }
            verify();
            log.warn("Phase1MigrationRunner complete. Disable PHASE1_MIGRATION_ENABLED now.");
        } catch (RuntimeException e) {
            log.error("Phase 1 migration FAILED; failing startup so this version does not serve traffic", e);
            throw new IllegalStateException("Phase 1 schema migration failed", e);
        }
    }

    private void createTableIfMissing(String table, String ddl) {
        if (tableExists(table)) {
            log.info("Phase 1 migration: table {} already exists; skipping", table);
        } else {
            jdbc.execute(ddl);
            log.info("Phase 1 migration: created table {}", table);
        }
    }

    private void verify() {
        if (!tableExists("blocks") || !tableExists("profile_reports")
                || !columnExists("users", "email_verified")) {
            throw new IllegalStateException(
                    "Phase 1 migration verification failed: blocks/profile_reports/users.email_verified missing");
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
}
