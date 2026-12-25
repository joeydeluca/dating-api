-- Ugly Schmucks Phase 1 (onboarding / block / report) migration.
--
-- Prod runs spring.jpa.hibernate.ddl-auto=none (application-prod.properties),
-- so Hibernate will NOT create these tables/column. Run this against the
-- prod RDS database BEFORE deploying the phase-1-onboarding API build:
-- the new code queries blocks/profile_reports and users.email_verified
-- on ordinary requests (search, profile view), so deploying first would
-- break those endpoints until the DDL lands. Snapshot RDS first.
-- All changes are additive; no existing table or data is altered except
-- the new email_verified column (defaults to 'N' = not verified).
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

-- Run once. If it errors with "Duplicate column name", it already ran.
-- 'Y' is set at registration only when email.validation.enable=true and
-- the deliverability check passed; existing users stay 'N'.
ALTER TABLE users ADD COLUMN email_verified varchar(1) NOT NULL DEFAULT 'N';
