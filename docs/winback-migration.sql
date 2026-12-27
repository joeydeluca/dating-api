-- Win-back/lifecycle additive schema. Applied by WinbackMigrationRunner
-- when WINBACK_MIGRATION_ENABLED=true (snapshot RDS first, disable after).
-- Consent is NEVER backfilled: historical users stay 'none'.
ALTER TABLE users ADD COLUMN marketing_consent_status varchar(16) NOT NULL DEFAULT 'none';
ALTER TABLE users ADD COLUMN marketing_consent_at datetime DEFAULT NULL;
ALTER TABLE users ADD COLUMN marketing_consent_source varchar(32) DEFAULT NULL;
ALTER TABLE users ADD COLUMN marketing_consent_wording varchar(32) DEFAULT NULL;
CREATE TABLE IF NOT EXISTS email_campaigns (
  id bigint(20) NOT NULL AUTO_INCREMENT, campaign_key varchar(64) NOT NULL,
  segment varchar(32) DEFAULT NULL, template varchar(32) DEFAULT NULL,
  status varchar(16) NOT NULL DEFAULT 'draft', created_at datetime DEFAULT NULL,
  PRIMARY KEY (id), UNIQUE KEY uq_campaign_key (campaign_key)) ENGINE=InnoDB DEFAULT CHARSET=utf8;
CREATE TABLE IF NOT EXISTS email_sends (
  id bigint(20) NOT NULL AUTO_INCREMENT, campaign_key varchar(64) NOT NULL,
  user_id int(11) NOT NULL, email_hash varchar(64) DEFAULT NULL,
  status varchar(16) NOT NULL DEFAULT 'sent', sent_at datetime DEFAULT NULL,
  PRIMARY KEY (id), UNIQUE KEY uq_send_campaign_user (campaign_key, user_id),
  KEY idx_sends_sent_at (sent_at)) ENGINE=InnoDB DEFAULT CHARSET=utf8;
CREATE TABLE IF NOT EXISTS email_suppressions (
  id bigint(20) NOT NULL AUTO_INCREMENT, email_hash varchar(64) NOT NULL,
  reason varchar(32) DEFAULT NULL, created_at datetime DEFAULT NULL,
  PRIMARY KEY (id), UNIQUE KEY uq_suppression_hash (email_hash)) ENGINE=InnoDB DEFAULT CHARSET=utf8;
-- Rollback: DROP TABLE email_sends, email_campaigns, email_suppressions;
-- (consent columns can stay; dropping loses consent evidence)
