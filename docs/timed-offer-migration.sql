-- Timed offer additive schema (docs/TIMED-OFFER.md).
-- Applied by TimedOfferMigrationRunner when
-- TIMED_OFFER_MIGRATION_ENABLED=true (snapshot RDS first, disable
-- after), or manually with this file. New table only: no existing
-- table or row is touched. All timestamps are BIGINT epoch
-- milliseconds (no timezone interpretation).
CREATE TABLE IF NOT EXISTS timed_offers (
  id bigint(20) NOT NULL AUTO_INCREMENT,
  user_id bigint(20) NOT NULL,
  campaign varchar(64) NOT NULL DEFAULT 'timed_offer_10pct_v1',
  started_at_ms bigint(20) NOT NULL,
  expires_at_ms bigint(20) NOT NULL,
  redeemed_at_ms bigint(20) DEFAULT NULL,
  redeemed_txn_id varchar(64) DEFAULT NULL,
  subscr_id varchar(64) DEFAULT NULL,
  product_price_id bigint(20) DEFAULT NULL,
  discount_amount decimal(10,2) DEFAULT NULL,
  regular_amount decimal(10,2) DEFAULT NULL,
  signup_validated_at_ms bigint(20) DEFAULT NULL,
  pending_txn_id varchar(64) DEFAULT NULL,
  pending_amount decimal(10,2) DEFAULT NULL,
  pending_at_ms bigint(20) DEFAULT NULL,
  pending_subscr_id varchar(64) DEFAULT NULL,
  pending_product_price_id bigint(20) DEFAULT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_timed_offer_user (user_id),
  KEY idx_timed_offer_subscr (subscr_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;
-- UNIQUE(user_id) is the once-per-user-ever (v1) guarantee: the
-- first unpaid paywall view inserts the row, nothing ever resets it.
-- Rollback: set TIMED_OFFER_ENABLED=false (stops new offers; IPN
-- still honours issued ones). DROP TABLE timed_offers only if the
-- feature is abandoned AND no issued offer can still be redeemed --
-- dropping it makes validated trial signups uncreditable.
