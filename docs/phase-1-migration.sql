-- Ugly Schmucks Phase 1 (onboarding / block / report) migration.
--
-- Prod runs spring.jpa.hibernate.ddl-auto=none (application-prod.properties),
-- so Hibernate will NOT create these tables/column. The new code queries
-- blocks/profile_reports and users.email_verified on ordinary requests
-- (search, profile view), so the DDL must land before/with the API build.
--
-- CHOSEN ROUTE (2026-12-25): gated startup migration in the API itself
-- (Phase1MigrationRunner), using the app's existing DB connection, so no
-- prod DB credentials need to be handled outside Beanstalk. Sequence:
--   1. RDS snapshot (confirm completed) -- GATE, do not proceed without it.
--   2. Set Beanstalk env var PHASE1_MIGRATION_ENABLED=true on
--      DatingApiPrd-env3 (config update restarts old code; runner is not
--      in old code, so this alone changes nothing).
--   3. Merge/deploy phase-1-onboarding API. On startup, before serving
--      traffic, the runner applies the DDL below idempotently
--      (information_schema checks; backfill only if the column was newly
--      added by that run) and fails startup on any error.
--   4. Verify API health + logs ("Phase1MigrationRunner complete").
--   5. Set PHASE1_MIGRATION_ENABLED=false (or remove it).
--   6. Merge/deploy client.
-- This file remains the exact DDL reference and the manual fallback
-- (RDS Query Editor / bastion) if the runner route is abandoned.
-- All changes are additive. The new email_verified column defaults to
-- 'N' for NEW registrations (the API sets 'Y' only after the registration
-- deliverability check passes), and existing rows are backfilled to 'Y':
-- historically nobody could join without passing that check in prod
-- (Joey, 2026-12-25), so every existing account is verified by definition.
--
-- Rollback (only if the API build is also rolled back):
--   DROP TABLE IF EXISTS profile_reports;
--   DROP TABLE IF EXISTS blocks;
--   ALTER TABLE users DROP COLUMN email_verified;

CREATE TABLE IF NOT EXISTS blocks (
  id          bigint(20) NOT NULL AUTO_INCREMENT,
  blocker_id  int(11)    NOT NULL,
  blocked_id  int(11)    NOT NULL,
  created_at  datetime   DEFAULT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_blocks_pair (blocker_id, blocked_id),
  KEY idx_blocks_blocked (blocked_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

CREATE TABLE IF NOT EXISTS profile_reports (
  id          bigint(20)   NOT NULL AUTO_INCREMENT,
  reporter_id int(11)      NOT NULL,
  reported_id int(11)      NOT NULL,
  reason      varchar(32)  NOT NULL,
  details     varchar(1000) DEFAULT NULL,
  created_at  datetime     DEFAULT NULL,
  PRIMARY KEY (id),
  KEY idx_reports_reported (reported_id, created_at),
  KEY idx_reports_reporter (reporter_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- Run once. If it errors with "Duplicate column name", it already ran;
-- in that case still run the UPDATE below if it has not run yet.
-- New registrations: column default 'N'; API sets 'Y' at registration
-- when email.validation.enable=true (prod) and the Mailgun
-- deliverability check passes -- failing it blocks joining entirely.
-- Existing users: backfilled 'Y' (see header). Idempotent.
ALTER TABLE users ADD COLUMN email_verified varchar(1) NOT NULL DEFAULT 'N';
UPDATE users SET email_verified = 'Y' WHERE email_verified <> 'Y';
