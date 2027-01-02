package com.joe.dating.domain.timedoffer;

import com.joe.dating.domain.payment.ProductPrice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Timed offer (Joey approved 2026-12-31/2027-01-01): an additional
 * 10% off the FIRST period of any plan, for 30 minutes from the
 * member's first paywall/upgrade view (first GET /api/payment/request
 * while unpaid). Server-set, once per user EVER (v1: UNIQUE(user_id)),
 * never resets, renewal at the regular price. See docs/TIMED-OFFER.md.
 *
 * Mechanics: the client renders the PayPal subscription form with a
 * trial period (a1=discountedPrice, p1=durationMonths, t1=M) and the
 * regular terms (a3=regular price, p3=durationMonths, t3=M, src=1).
 * PayPal then sends subscr_signup carrying mc_amount1/period1 and
 * mc_amount3/period3, followed by subscr_payment for the discounted
 * first period. Both IPNs are validated here against the offer row
 * before any discounted amount can credit access.
 *
 * Storage: JdbcTemplate against timed_offers (additive table created
 * by the gated TimedOfferMigrationRunner / docs/timed-offer-migration.sql;
 * this service never runs DDL). All timestamps are BIGINT epoch
 * milliseconds -- no timezone/DST interpretation anywhere, and the
 * client countdown is driven by offerExpiresAtEpochMs vs
 * offerServerNowEpochMs from the same response.
 *
 * Flag semantics (TIMED_OFFER_ENABLED, default false):
 * - Disabled: getOrStart() never starts an offer and never surfaces
 *   one (kill switch), and a missing table is indistinguishable from
 *   "no offer" -- the payment page can never break because of this
 *   feature.
 * - IPN validation deliberately does NOT check the flag: an offer
 *   already issued (row exists, signup validated) is honoured even if
 *   the flag is later turned off, so a member mid-checkout at
 *   kill-switch time still gets the price they were shown.
 */
@Service
public class TimedOfferService {
    private static final Logger log = LoggerFactory.getLogger(TimedOfferService.class);

    public static final String CAMPAIGN = "timed_offer_10pct_v1";
    public static final int DISCOUNT_PERCENT = 10;
    public static final long OFFER_WINDOW_MS = 30L * 60L * 1000L;
    /**
     * IPN grace: a member who clicks through to PayPal inside the
     * window can take a few minutes to finish checkout, and PayPal
     * IPNs can lag. Signup/payment validation accepts up to 15 minutes
     * past expiry. The client stops OFFERING the discount at expiry;
     * this only honours checkouts already in flight.
     */
    public static final long IPN_GRACE_MS = 15L * 60L * 1000L;

    /** Shared with TimedOfferMigrationRunner + docs/timed-offer-migration.sql. */
    public static final String DDL =
            "CREATE TABLE IF NOT EXISTS timed_offers (" +
            " id bigint(20) NOT NULL AUTO_INCREMENT," +
            " user_id bigint(20) NOT NULL," +
            " campaign varchar(64) NOT NULL DEFAULT '" + CAMPAIGN + "'," +
            " started_at_ms bigint(20) NOT NULL," +
            " expires_at_ms bigint(20) NOT NULL," +
            " redeemed_at_ms bigint(20) DEFAULT NULL," +
            " redeemed_txn_id varchar(64) DEFAULT NULL," +
            " subscr_id varchar(64) DEFAULT NULL," +
            " product_price_id bigint(20) DEFAULT NULL," +
            " discount_amount decimal(10,2) DEFAULT NULL," +
            " regular_amount decimal(10,2) DEFAULT NULL," +
            " signup_validated_at_ms bigint(20) DEFAULT NULL," +
            " pending_txn_id varchar(64) DEFAULT NULL," +
            " pending_amount decimal(10,2) DEFAULT NULL," +
            " pending_at_ms bigint(20) DEFAULT NULL," +
            " pending_subscr_id varchar(64) DEFAULT NULL," +
            " pending_product_price_id bigint(20) DEFAULT NULL," +
            " PRIMARY KEY (id)," +
            " UNIQUE KEY uq_timed_offer_user (user_id)," +
            " KEY idx_timed_offer_subscr (subscr_id)" +
            ") ENGINE=InnoDB DEFAULT CHARSET=utf8";

    private static final String SELECT_BY_USER =
            "SELECT user_id, campaign, started_at_ms, expires_at_ms, redeemed_at_ms," +
            " redeemed_txn_id, subscr_id, product_price_id, discount_amount, regular_amount," +
            " signup_validated_at_ms, pending_txn_id, pending_amount, pending_at_ms," +
            " pending_subscr_id, pending_product_price_id FROM timed_offers WHERE user_id=?";
    private static final String SELECT_BY_SUBSCR =
            "SELECT user_id, campaign, started_at_ms, expires_at_ms, redeemed_at_ms," +
            " redeemed_txn_id, subscr_id, product_price_id, discount_amount, regular_amount," +
            " signup_validated_at_ms, pending_txn_id, pending_amount, pending_at_ms," +
            " pending_subscr_id, pending_product_price_id FROM timed_offers WHERE subscr_id=?";

    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final Supplier<Long> nowMs;

    @Autowired
    public TimedOfferService(DataSource dataSource,
                             @Value("${TIMED_OFFER_ENABLED:${timed.offer.enabled:false}}") boolean enabled) {
        this(new JdbcTemplate(dataSource), enabled, System::currentTimeMillis);
    }

    /** Test constructor: injectable clock. */
    public TimedOfferService(JdbcTemplate jdbc, boolean enabled, Supplier<Long> nowMs) {
        this.jdbc = jdbc;
        this.enabled = enabled;
        this.nowMs = nowMs;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public long nowMs() {
        return nowMs.get();
    }

    /**
     * 10% off, floored to a .99 price point:
     *   discounted = ceil(price * 0.9) - 0.01
     * 19.99 -> 17.99 | 49.99 -> 44.99 | 79.99 -> 71.99 | 99.99 -> 89.99
     * (each is slightly MORE than 10% off; the .99 ending is the point).
     * BigDecimal throughout: 79.99 * 0.9 in double is 71.991000... and
     * ceil() must never see a value a hair above an integer boundary
     * that exact decimal arithmetic would put on it.
     */
    public static double discountedPrice(double regularPrice) {
        return BigDecimal.valueOf(regularPrice)
                .multiply(new BigDecimal("0.9"))
                .setScale(0, RoundingMode.CEILING)
                .subtract(new BigDecimal("0.01"))
                .setScale(2, RoundingMode.UNNECESSARY)
                .doubleValue();
    }

    /**
     * Exact-cent comparison (PayPal sends 2dp): 17.98 != 17.99.
     * Compared in rounded cents, NOT Math.abs(a-b) < 0.01 -- in
     * floating point 17.99 - 17.98 is 0.009999..., which would wave
     * a one-cent-short amount through.
     */
    public static boolean amountsEqual(Double a, double b) {
        return a != null && Math.round(a * 100) == Math.round(b * 100);
    }

    /** What GET /api/payment/request surfaces to the client. */
    public static class OfferState {
        private final boolean active;
        private final Long expiresAtEpochMs;
        private final long serverNowEpochMs;

        OfferState(boolean active, Long expiresAtEpochMs, long serverNowEpochMs) {
            this.active = active;
            this.expiresAtEpochMs = expiresAtEpochMs;
            this.serverNowEpochMs = serverNowEpochMs;
        }

        static OfferState inactive(long serverNowEpochMs) {
            return new OfferState(false, null, serverNowEpochMs);
        }

        /** Expired but unredeemed: inactive, expiry still surfaced. */
        static OfferState expired(long expiresAtEpochMs, long serverNowEpochMs) {
            return new OfferState(false, expiresAtEpochMs, serverNowEpochMs);
        }

        public boolean isActive() { return active; }
        /**
         * Expiry of the user's unredeemed offer, active or expired
         * (the client shows its expired banner only when this is in
         * the past with active=false). Null when there is no
         * unredeemed offer to surface: none / redeemed / disabled /
         * paid / missing table.
         */
        public Long getExpiresAtEpochMs() { return expiresAtEpochMs; }
        public long getServerNowEpochMs() { return serverNowEpochMs; }
        public int getDiscountPercent() { return DISCOUNT_PERCENT; }
    }

    /** One timed_offers row. */
    public static class Offer {
        private Long userId;
        private String campaign;
        private long startedAtMs;
        private long expiresAtMs;
        private Long redeemedAtMs;
        private String redeemedTxnId;
        private String subscrId;
        private Long productPriceId;
        private Double discountAmount;
        private Double regularAmount;
        private Long signupValidatedAtMs;
        private String pendingTxnId;
        private Double pendingAmount;
        private Long pendingAtMs;
        private String pendingSubscrId;
        private Long pendingProductPriceId;

        public Long getUserId() { return userId; }
        public String getCampaign() { return campaign; }
        public long getStartedAtMs() { return startedAtMs; }
        public long getExpiresAtMs() { return expiresAtMs; }
        public Long getRedeemedAtMs() { return redeemedAtMs; }
        public String getRedeemedTxnId() { return redeemedTxnId; }
        public String getSubscrId() { return subscrId; }
        public Long getProductPriceId() { return productPriceId; }
        public Double getDiscountAmount() { return discountAmount; }
        public Double getRegularAmount() { return regularAmount; }
        public Long getSignupValidatedAtMs() { return signupValidatedAtMs; }
        public String getPendingTxnId() { return pendingTxnId; }
        public Double getPendingAmount() { return pendingAmount; }
        public Long getPendingAtMs() { return pendingAtMs; }
        public String getPendingSubscrId() { return pendingSubscrId; }
        public Long getPendingProductPriceId() { return pendingProductPriceId; }
        public boolean isRedeemed() { return redeemedAtMs != null; }
    }

    /**
     * First unpaid paywall view starts the clock; every later view
     * returns the same row. Never resets, never throws: disabled,
     * already-paid, expired, redeemed, unknown user and missing-table
     * all return inactive so the payment page renders regular prices.
     * An expired-but-unredeemed offer still surfaces its expiry
     * (active=false, expiresAt in the past) so the client can show
     * its expired banner; every other inactive case has a null
     * expiry, and discounted prices are only ever set while active.
     *
     * Already-paid members do not start (and are not shown) an offer:
     * their upgrade view must not burn the once-ever offer, and a
     * discounted second subscription stacked on a paid period is not
     * the offer Joey approved. An offer started while unpaid stays
     * redeemable via IPN even if the member pays regular in another
     * tab meanwhile (checkout already in flight is honoured).
     */
    public OfferState getOrStart(Long userId, boolean paidEntitled) {
        long now = nowMs();
        if (!enabled || userId == null || paidEntitled) {
            return OfferState.inactive(now);
        }
        try {
            Offer offer = findByUser(userId);
            if (offer == null) {
                try {
                    jdbc.update("INSERT INTO timed_offers (user_id, campaign, started_at_ms, expires_at_ms)"
                                    + " VALUES (?,?,?,?)",
                            userId, CAMPAIGN, now, now + OFFER_WINDOW_MS);
                    log.info("Timed offer started. user={} expiresAtMs={}", userId, now + OFFER_WINDOW_MS);
                } catch (DuplicateKeyException race) {
                    // Concurrent first views: the other request's row wins.
                    log.info("Timed offer start race; using existing row. user={}", userId);
                }
                offer = findByUser(userId);
            }
            if (offer == null || offer.isRedeemed()) {
                return OfferState.inactive(now);
            }
            if (now >= offer.getExpiresAtMs()) {
                return OfferState.expired(offer.getExpiresAtMs(), now);
            }
            return new OfferState(true, offer.getExpiresAtMs(), now);
        } catch (RuntimeException e) {
            // Missing table (migration not run yet) or DB hiccup: the
            // payment page must still serve regular prices.
            log.error("Timed offer getOrStart failed; serving inactive. user={} error={}",
                    userId, e.getMessage());
            return OfferState.inactive(now);
        }
    }

    /** Row for the user, or null. Throws if the table is missing. */
    public Offer findByUser(Long userId) {
        if (userId == null) {
            return null;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT_BY_USER, userId);
        return rows.isEmpty() ? null : toOffer(rows.get(0));
    }

    /** Like findByUser but null on any DB error (grandfather path). */
    public Offer findByUserQuietly(Long userId) {
        try {
            return findByUser(userId);
        } catch (RuntimeException e) {
            log.warn("Timed offer lookup failed (table missing?): {}", e.getMessage());
            return null;
        }
    }

    /** Row by PayPal subscr_id, or null; null on any DB error. */
    public Offer findBySubscrIdQuietly(String subscrId) {
        if (StringUtils.isEmpty(subscrId)) {
            return null;
        }
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(SELECT_BY_SUBSCR, subscrId);
            return rows.isEmpty() ? null : toOffer(rows.get(0));
        } catch (RuntimeException e) {
            log.warn("Timed offer subscr lookup failed (table missing?): {}", e.getMessage());
            return null;
        }
    }

    /**
     * Validate a trial subscr_signup IPN and record its terms.
     * Caller has already verified the receiver and that mc_amount1 is
     * present and differs from the regular price (i.e. this is a trial
     * attempt, not a regular signup). Throws IllegalArgumentException
     * on any mismatch; nothing is recorded for a tampered signup.
     *
     * Duplicate signup IPNs for the same validated terms are
     * idempotent (accepted even after expiry+grace: PayPal retries).
     * A NEW subscr_id before redemption replaces the recorded one --
     * a member who abandons a PayPal checkout and retries inside the
     * window must not be locked out -- but only one subscr_id is ever
     * validated at a time, and redemption ends all of it.
     */
    public Offer validateAndRecordSignup(Long userId, ProductPrice product,
                                         Double mcAmount1, Integer period1Months,
                                         Double mcAmount3, Integer period3Months,
                                         String currency, String subscrId, String recurring) {
        long now = nowMs();
        Offer offer = findByUser(userId);
        if (offer == null) {
            throw reject("no timed offer row for user", userId, subscrId);
        }
        if (offer.isRedeemed()) {
            throw reject("timed offer already redeemed", userId, subscrId);
        }
        if (StringUtils.isEmpty(subscrId)) {
            throw reject("subscr_signup missing subscr_id", userId, subscrId);
        }
        double regular = product.getPrice();
        double discount = discountedPrice(regular);
        // Idempotent duplicate: same subscr, same product, terms as recorded.
        if (offer.getSignupValidatedAtMs() != null
                && subscrId.equals(offer.getSubscrId())
                && product.getId().equals(offer.getProductPriceId())
                && amountsEqual(mcAmount1, discount)
                && amountsEqual(mcAmount3, regular)) {
            log.info("Timed offer duplicate subscr_signup ignored. user={} subscr_id={}", userId, subscrId);
            return offer;
        }
        if (now > offer.getExpiresAtMs() + IPN_GRACE_MS) {
            throw reject("timed offer expired before signup (incl. grace)", userId, subscrId);
        }
        String expectedCurrency = StringUtils.isEmpty(product.getCurrency()) ? "USD" : product.getCurrency();
        if (currency == null || !expectedCurrency.equalsIgnoreCase(currency)) {
            throw reject("signup currency mismatch expected=" + expectedCurrency + " actual=" + currency,
                    userId, subscrId);
        }
        if (!amountsEqual(mcAmount1, discount)) {
            throw reject("mc_amount1 mismatch expected=" + discount + " actual=" + mcAmount1, userId, subscrId);
        }
        if (!amountsEqual(mcAmount3, regular)) {
            throw reject("mc_amount3 mismatch expected=" + regular + " actual=" + mcAmount3, userId, subscrId);
        }
        int months = product.getDurationMonths();
        if (period1Months == null || period1Months != months) {
            throw reject("period1 mismatch expected=" + months + "M actual=" + period1Months, userId, subscrId);
        }
        if (period3Months == null || period3Months != months) {
            throw reject("period3 mismatch expected=" + months + "M actual=" + period3Months, userId, subscrId);
        }
        if (recurring != null && !"1".equals(recurring.trim())) {
            throw reject("recurring mismatch expected=1 actual=" + recurring, userId, subscrId);
        }
        jdbc.update("UPDATE timed_offers SET subscr_id=?, product_price_id=?, discount_amount=?,"
                        + " regular_amount=?, signup_validated_at_ms=? WHERE user_id=? AND redeemed_at_ms IS NULL",
                subscrId, product.getId(), discount, regular, now, userId);
        log.info("Timed offer signup validated. user={} subscr_id={} product={} discount={} regular={}",
                userId, subscrId, product.getId(), discount, regular);
        return findByUser(userId);
    }

    /**
     * True when a discounted subscr_payment may credit: validated
     * signup for this exact subscr_id + user + product, exact discount
     * amount, not yet redeemed. (First-transaction-for-subscr and
     * duplicate-txn checks live in PayPalService, which owns the
     * subscription rows.)
     */
    public boolean isValidatedDiscountPayment(Offer offer, String subscrId,
                                              Long productPriceId, Double gross) {
        return offer != null
                && !offer.isRedeemed()
                && offer.getSignupValidatedAtMs() != null
                && subscrId != null && subscrId.equals(offer.getSubscrId())
                && productPriceId != null && productPriceId.equals(offer.getProductPriceId())
                && offer.getDiscountAmount() != null
                && amountsEqual(gross, offer.getDiscountAmount());
    }

    /** Claim redemption exactly once. Returns false if already redeemed. */
    public boolean markRedeemed(Long userId, String txnId) {
        int updated = jdbc.update(
                "UPDATE timed_offers SET redeemed_at_ms=?, redeemed_txn_id=?"
                        + " WHERE user_id=? AND redeemed_at_ms IS NULL",
                nowMs(), txnId, userId);
        if (updated == 1) {
            log.info("Timed offer redeemed. user={} txn_id={}", userId, txnId);
            return true;
        }
        log.warn("Timed offer markRedeemed lost race / already redeemed. user={} txn_id={}", userId, txnId);
        return false;
    }

    /**
     * Payment arrived before its subscr_signup (IPN ordering is not
     * guaranteed). Store it for reconciliation instead of rejecting:
     * processIPN returns 200 to PayPal either way, so a throw would
     * lose the payment permanently. The later validated signup
     * credits it (PayPalService). First pending wins; a second
     * different pending txn is logged loud for manual reconciliation.
     */
    public void storePending(Long userId, String txnId, Double amount,
                             String subscrId, Long productPriceId) {
        Offer offer = findByUser(userId);
        if (offer == null || offer.isRedeemed()) {
            log.error("Timed offer pending store skipped (no unredeemed offer). user={} txn_id={}",
                    userId, txnId);
            return;
        }
        if (txnId != null && txnId.equals(offer.getPendingTxnId())) {
            log.info("Timed offer duplicate pending payment ignored. user={} txn_id={}", userId, txnId);
            return;
        }
        if (offer.getPendingTxnId() != null) {
            log.error("TIMED OFFER PENDING CONFLICT: keeping first pending txn={} , "
                            + "ignoring second txn={} user={} amount={} -- manual reconciliation needed",
                    offer.getPendingTxnId(), txnId, userId, amount);
            return;
        }
        jdbc.update("UPDATE timed_offers SET pending_txn_id=?, pending_amount=?, pending_at_ms=?,"
                        + " pending_subscr_id=?, pending_product_price_id=?"
                        + " WHERE user_id=? AND redeemed_at_ms IS NULL AND pending_txn_id IS NULL",
                txnId, amount, nowMs(), subscrId, productPriceId, userId);
        log.error("TIMED OFFER PAYMENT BEFORE SIGNUP: stored pending, NOT credited yet. "
                        + "user={} txn_id={} amount={} subscr_id={} (credits when validated signup arrives)",
                userId, txnId, amount, subscrId);
    }

    public void clearPending(Long userId, String txnId) {
        jdbc.update("UPDATE timed_offers SET pending_txn_id=NULL, pending_amount=NULL,"
                        + " pending_at_ms=NULL, pending_subscr_id=NULL, pending_product_price_id=NULL"
                        + " WHERE user_id=? AND pending_txn_id=?",
                userId, txnId);
    }

    /**
     * Regular amount of a REDEEMED offer for this subscr_id, or null.
     * Used to keep the discounted first transaction from lowering the
     * grandfathered-renewal floor (PayPalService.isGrandfatheredRenewal).
     */
    public Double redeemedRegularAmountForSubscr(String subscrId) {
        Offer offer = findBySubscrIdQuietly(subscrId);
        if (offer != null && offer.isRedeemed() && offer.getRegularAmount() != null) {
            return offer.getRegularAmount();
        }
        return null;
    }

    private IllegalArgumentException reject(String reason, Long userId, String subscrId) {
        log.error("Timed offer signup REJECTED: {} user={} subscr_id={}", reason, userId, subscrId);
        return new IllegalArgumentException("Timed offer signup rejected: " + reason);
    }

    private Offer toOffer(Map<String, Object> row) {
        Offer o = new Offer();
        o.userId = asLong(row.get("user_id"));
        o.campaign = (String) row.get("campaign");
        o.startedAtMs = asLong(row.get("started_at_ms"));
        o.expiresAtMs = asLong(row.get("expires_at_ms"));
        o.redeemedAtMs = asLong(row.get("redeemed_at_ms"));
        o.redeemedTxnId = (String) row.get("redeemed_txn_id");
        o.subscrId = (String) row.get("subscr_id");
        o.productPriceId = asLong(row.get("product_price_id"));
        o.discountAmount = asDouble(row.get("discount_amount"));
        o.regularAmount = asDouble(row.get("regular_amount"));
        o.signupValidatedAtMs = asLong(row.get("signup_validated_at_ms"));
        o.pendingTxnId = (String) row.get("pending_txn_id");
        o.pendingAmount = asDouble(row.get("pending_amount"));
        o.pendingAtMs = asLong(row.get("pending_at_ms"));
        o.pendingSubscrId = (String) row.get("pending_subscr_id");
        o.pendingProductPriceId = asLong(row.get("pending_product_price_id"));
        return o;
    }

    private static Long asLong(Object v) {
        return v == null ? null : ((Number) v).longValue();
    }

    private static Double asDouble(Object v) {
        return v == null ? null : ((Number) v).doubleValue();
    }
}
