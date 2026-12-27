-- Additive schema for account restore / moderation / testimonials.
-- GrowthMigrationRunner applies the same statements on startup.

ALTER TABLE users ADD COLUMN is_banned char(1) NOT NULL DEFAULT 'N';

ALTER TABLE profile_reports ADD COLUMN status varchar(16) NOT NULL DEFAULT 'open';
ALTER TABLE profile_reports ADD COLUMN resolved_at datetime DEFAULT NULL;
ALTER TABLE profile_reports ADD COLUMN resolution varchar(32) DEFAULT NULL;
ALTER TABLE profile_reports ADD COLUMN resolution_note varchar(500) DEFAULT NULL;

CREATE TABLE IF NOT EXISTS testimonials (
  id bigint(20) NOT NULL AUTO_INCREMENT,
  user_id int(11) NOT NULL,
  display_name varchar(40) NOT NULL,
  body varchar(500) NOT NULL,
  consent char(1) NOT NULL DEFAULT 'N',
  status varchar(16) NOT NULL DEFAULT 'pending',
  created_at datetime DEFAULT NULL,
  reviewed_at datetime DEFAULT NULL,
  PRIMARY KEY (id),
  KEY idx_testimonials_status (status),
  KEY idx_testimonials_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;
