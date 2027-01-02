package com.joe.dating.domain.analytics;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.annotation.PostConstruct;
import javax.sql.DataSource;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Server-side GA4 purchase/refund tracking via Measurement Protocol.
 *
 * Why: client-side purchase only fired if the buyer returned to
 * /verify-payment after PayPal, so real payments (e.g. 2026-12-28)
 * never reached GA. The IPN handler is the source of truth.
 *
 * Safety contract (Joey: never risk the IPN flow):
 * - Called only AFTER existing IPN validation + entitlement update.
 * - Fire-and-forget on a daemon thread, 3s timeouts; every failure is
 *   caught and logged here, never propagated to the IPN response.
 * - No api_secret configured = no-op (flag-ready). Set env
 *   GA_MP_API_SECRET (GA Admin > Data Streams > Measurement Protocol
 *   API secrets) to enable. Measurement id defaults to the live one.
 * - Deduped by (event_name, txn_id) claim row in ga_events_sent, so
 *   duplicate IPNs cannot double-count. A failed send releases the
 *   claim so a PayPal IPN retry can re-attempt; GA also dedupes
 *   purchase by transaction_id.
 * - No PII to GA: user_id is the internal numeric id only.
 *
 * Schema is additive new tables only (CREATE TABLE IF NOT EXISTS),
 * same pattern as profile_fix_orders; no users-table migration.
 */
@Service
public class GaPurchaseTracker {
    private static final Logger log = LoggerFactory.getLogger(GaPurchaseTracker.class);

    static final String DDL_EVENTS =
            "CREATE TABLE IF NOT EXISTS ga_events_sent (" +
            " event_name varchar(32) NOT NULL, txn_id varchar(64) NOT NULL," +
            " user_id bigint DEFAULT NULL, value decimal(10,2) DEFAULT NULL," +
            " created_at datetime DEFAULT NULL," +
            " PRIMARY KEY (event_name, txn_id)" +
            ") ENGINE=InnoDB DEFAULT CHARSET=utf8";
    static final String DDL_ATTRIBUTION =
            "CREATE TABLE IF NOT EXISTS user_attribution (" +
            " user_id bigint NOT NULL," +
            " utm_source varchar(120) DEFAULT NULL, utm_medium varchar(120) DEFAULT NULL," +
            " utm_campaign varchar(120) DEFAULT NULL, referrer varchar(255) DEFAULT NULL," +
            " landing_page varchar(255) DEFAULT NULL, paywall_trigger varchar(64) DEFAULT NULL," +
            " ga_client_id varchar(64) DEFAULT NULL, ga_session_id varchar(32) DEFAULT NULL," +
            " captured_at datetime DEFAULT NULL, updated_at datetime DEFAULT NULL," +
            " PRIMARY KEY (user_id)" +
            ") ENGINE=InnoDB DEFAULT CHARSET=utf8";

    private final JdbcTemplate jdbc;
    private final String measurementId;
    private final String apiSecret;
    private final String collectUrl;
    private final ExecutorService executor;
    private final ObjectMapper mapper = new ObjectMapper();
    private volatile boolean ready = false;

    @Autowired
    public GaPurchaseTracker(DataSource ds,
                             @Value("${ga.mp.measurement-id:${GA_MP_MEASUREMENT_ID:G-EEL1578QMR}}") String measurementId,
                             @Value("${ga.mp.api-secret:${GA_MP_API_SECRET:}}") String apiSecret,
                             @Value("${ga.mp.collect-url:https://www.google-analytics.com/mp/collect}") String collectUrl) {
        this.jdbc = new JdbcTemplate(ds);
        this.measurementId = measurementId;
        this.apiSecret = apiSecret;
        this.collectUrl = collectUrl;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "ga-mp-sender");
            t.setDaemon(true);
            return t;
        });
    }

    // Test constructor: synchronous executor, stub collect URL.
    GaPurchaseTracker(JdbcTemplate jdbc, String measurementId, String apiSecret,
                      String collectUrl, ExecutorService executor) {
        this.jdbc = jdbc;
        this.measurementId = measurementId;
        this.apiSecret = apiSecret;
        this.collectUrl = collectUrl;
        this.executor = executor;
    }

    @PostConstruct
    public void init() {
        try {
            try {
                jdbc.execute(DDL_EVENTS);
                jdbc.execute(DDL_ATTRIBUTION);
            } catch (Exception mysqlDialect) {
                // H2 (tests) rejects ENGINE=...; plain DDL there.
                jdbc.execute(DDL_EVENTS.replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8", ""));
                jdbc.execute(DDL_ATTRIBUTION.replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8", ""));
            }
            // Additive nullable columns for tables created before 2026-12-29.
            // Each ALTER is independent; duplicate-column / dialect errors are
            // ignored so DDL can never disable IPN or subscriptions.
            for (String alter : new String[]{
                    "ALTER TABLE user_attribution ADD COLUMN ga_client_id varchar(64) DEFAULT NULL",
                    "ALTER TABLE user_attribution ADD COLUMN ga_session_id varchar(32) DEFAULT NULL",
                    "ALTER TABLE user_attribution ADD COLUMN captured_at datetime DEFAULT NULL"}) {
                try { jdbc.execute(alter); } catch (Exception ignored) {}
            }
            ready = true;
            log.info("GA purchase tracker ready; MP secret configured={}", !StringUtils.isEmpty(apiSecret));
        } catch (Exception e) {
            log.error("GA tracker DDL failed; purchase tracking disabled, IPN unaffected", e);
        }
    }

    public boolean isConfigured() {
        return ready && !StringUtils.isEmpty(apiSecret) && !StringUtils.isEmpty(measurementId);
    }

    /** Persist first-touch attribution / latest paywall trigger for a user. Never throws. */
    public void recordAttribution(Long userId, Map<String, String> fields) {
        if (!ready || userId == null || fields == null) return;
        try {
            // First-touch acquisition wins; paywall_trigger always updates.
            Object[] vals = {userId, clean(fields.get("utm_source"), 120), clean(fields.get("utm_medium"), 120),
                    clean(fields.get("utm_campaign"), 120), clean(fields.get("referrer"), 255),
                    clean(fields.get("landing_page"), 255), clean(fields.get("paywall_trigger"), 64),
                    cleanGaId(fields.get("ga_client_id")), cleanGaId(fields.get("ga_session_id"))};
            try {
                jdbc.update("INSERT INTO user_attribution (user_id,utm_source,utm_medium,utm_campaign,referrer,landing_page,paywall_trigger,ga_client_id,ga_session_id,captured_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,CASE WHEN ? IS NULL THEN NULL ELSE NOW() END,NOW())",
                        vals[0], vals[1], vals[2], vals[3], vals[4], vals[5], vals[6], vals[7], vals[8], vals[7]);
            } catch (org.springframework.dao.DuplicateKeyException dup) {
                // First-touch acquisition wins; trigger and GA ids are latest-wins
                // (the checkout session is the one the purchase must stitch to).
                jdbc.update("UPDATE user_attribution SET " +
                        "utm_source=COALESCE(utm_source,?),utm_medium=COALESCE(utm_medium,?)," +
                        "utm_campaign=COALESCE(utm_campaign,?),referrer=COALESCE(referrer,?)," +
                        "landing_page=COALESCE(landing_page,?)," +
                        "paywall_trigger=COALESCE(?,paywall_trigger)," +
                        "ga_client_id=COALESCE(?,ga_client_id),ga_session_id=COALESCE(?,ga_session_id)," +
                        "captured_at=CASE WHEN ? IS NULL THEN captured_at ELSE NOW() END," +
                        "updated_at=NOW() WHERE user_id=?",
                        vals[1], vals[2], vals[3], vals[4], vals[5], vals[6], vals[7], vals[8], vals[7], userId);
            }
        } catch (Exception e) {
            log.warn("recordAttribution failed user={}: {}", userId, e.getMessage());
        }
    }

    public void purchaseSubscription(Long userId, Double gross, String currency, String txnId,
                                     String itemId, String itemName, Integer planMonths, boolean recurring) {
        purchaseSubscription(userId, gross, currency, txnId, itemId, itemName, planMonths, recurring, null);
    }

    /**
     * Timed-offer variant: value stays the actual discounted gross.
     * triggerOverride (e.g. "timed_offer_10pct") replaces the paywall
     * trigger so offer conversions are separable in GA; the original
     * paywall trigger is kept as paywall_trigger, and source keeps the
     * attribution trigger when one exists.
     */
    public void purchaseSubscription(Long userId, Double gross, String currency, String txnId,
                                     String itemId, String itemName, Integer planMonths, boolean recurring,
                                     String triggerOverride) {
        Map<String, Object> params = baseParams(txnId, gross, currency, itemId, itemName);
        if (planMonths != null) params.put("plan_months", planMonths);
        params.put("recurring", recurring ? "yes" : "no");
        Map<String, Object> attribution = addAttributionParams(userId, params, recurring);
        if (!StringUtils.isEmpty(triggerOverride)) {
            params.put("paywall_trigger", params.get("trigger"));
            params.put("trigger", triggerOverride);
            params.put("timed_offer", "yes");
            if ("unknown".equals(params.get("source"))) {
                params.put("source", triggerOverride);
            }
        }
        send("purchase", userId, txnId, gross, params, attribution);
    }

    public void purchaseProfileFix(Double gross, String currency, String txnId) {
        Map<String, Object> params = baseParams(txnId, gross, currency,
                "schmuck-profile-fix", "Schmuck Profile Fix");
        params.put("trigger", "profile_fix");
        params.put("source", "profile_fix");
        params.put("recurring", "no");
        send("purchase", null, txnId, gross, params, null);
    }

    public void refund(Long userId, Double gross, String currency, String txnId,
                       String itemId, String itemName) {
        double value = gross == null ? 0 : Math.abs(gross);
        Map<String, Object> params = baseParams(txnId, value, currency, itemId, itemName);
        Map<String, Object> attribution = addAttributionParams(userId, params, false);
        send("refund", userId, txnId, value, params, attribution);
    }

    private Map<String, Object> baseParams(String txnId, Double gross, String currency,
                                           String itemId, String itemName) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("item_id", itemId);
        item.put("item_name", itemName);
        item.put("price", gross);
        item.put("quantity", 1);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("transaction_id", txnId);
        params.put("value", gross);
        params.put("currency", StringUtils.isEmpty(currency) ? "USD" : currency);
        params.put("items", java.util.Collections.singletonList(item));
        return params;
    }

    private Map<String, Object> addAttributionParams(Long userId, Map<String, Object> params, boolean recurring) {
        Map<String, Object> a = attributionFor(userId);
        String trigger = str(a.get("paywall_trigger"));
        // Renewals often have no recent checkout attribution. Label them
        // honestly instead of unknown; never invent a trigger/source.
        if (StringUtils.isEmpty(trigger) && recurring) {
            trigger = "recurring_renewal";
            a.remove("ga_session_id");
        }
        params.put("trigger", StringUtils.isEmpty(trigger) ? "unknown" : trigger);
        params.put("source", StringUtils.isEmpty(trigger) ? "unknown" : trigger);
        putIf(params, "acquisition_source", a.get("utm_source"));
        putIf(params, "acquisition_medium", a.get("utm_medium"));
        putIf(params, "acquisition_campaign", a.get("utm_campaign"));
        putIf(params, "referrer", a.get("referrer"));
        return a;
    }

    private Map<String, Object> attributionFor(Long userId) {
        if (!ready || userId == null) return new HashMap<>();
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT utm_source,utm_medium,utm_campaign,referrer,landing_page,paywall_trigger,ga_client_id,ga_session_id " +
                    "FROM user_attribution WHERE user_id=?", userId);
            return rows.isEmpty() ? new HashMap<>() : rows.get(0);
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    /** Claim-then-send async. Returns immediately; never throws. */
    void send(String eventName, Long userId, String txnId, Double value, Map<String, Object> params,
              Map<String, Object> attribution) {
        try {
            if (!isConfigured()) {
                log.info("GA MP not configured (no api_secret); skipping {} txn={}", eventName, txnId);
                return;
            }
            if (StringUtils.isEmpty(txnId)) {
                log.warn("GA MP {} skipped: no txn_id", eventName);
                return;
            }
            int claimed;
            try {
                claimed = jdbc.update(
                        "INSERT INTO ga_events_sent (event_name,txn_id,user_id,value,created_at) VALUES (?,?,?,?,NOW())",
                        eventName, txnId, userId, value);
            } catch (org.springframework.dao.DuplicateKeyException dup) {
                claimed = 0;
            }
            if (claimed == 0) {
                log.info("GA MP {} duplicate ignored txn={}", eventName, txnId);
                return;
            }
            final String payload = buildPayload(userId, eventName, params, attribution);
            executor.submit(() -> {
                try {
                    int code = post(payload);
                    if (code >= 200 && code < 300) {
                        log.info("GA MP {} sent txn={} http={}", eventName, txnId, code);
                    } else {
                        log.error("GA MP {} failed txn={} http={}; releasing claim", eventName, txnId, code);
                        releaseClaim(eventName, txnId);
                    }
                } catch (Exception e) {
                    log.error("GA MP {} send error txn={}: {}; releasing claim", eventName, txnId, e.getMessage());
                    releaseClaim(eventName, txnId);
                }
            });
        } catch (Exception e) {
            log.error("GA MP {} enqueue failed txn={}: {}", eventName, txnId, e.getMessage());
        }
    }

    private void releaseClaim(String eventName, String txnId) {
        try {
            jdbc.update("DELETE FROM ga_events_sent WHERE event_name=? AND txn_id=?", eventName, txnId);
        } catch (Exception ignored) {
        }
    }

    String buildPayload(Long userId, String eventName, Map<String, Object> params,
                        Map<String, Object> attribution) throws Exception {
        // Real browser client_id/session_id stitch the MP event to the
        // session that signed up / checked out. Invented id is fallback only
        // (revenue still counts, channel will be Unassigned).
        String gaClientId = attribution == null ? null : cleanGaId(str(attribution.get("ga_client_id")));
        String gaSessionId = attribution == null ? null : cleanGaId(str(attribution.get("ga_session_id")));
        if (gaSessionId != null) {
            try { params.put("session_id", Long.parseLong(gaSessionId)); }
            catch (NumberFormatException e) { params.put("session_id", gaSessionId); }
        }
        params.put("engagement_time_msec", 1000);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("name", eventName);
        event.put("params", params);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("client_id", gaClientId != null ? gaClientId
                : (userId == null ? "server.profilefix" : "server." + userId));
        if (userId != null) root.put("user_id", String.valueOf(userId));
        root.put("events", java.util.Collections.singletonList(event));
        return mapper.writeValueAsString(root);
    }

    /** GA ids only: digits/dots/word chars, bounded. Rejects PII-shaped junk. */
    static String cleanGaId(String v) {
        if (v == null) return null;
        v = v.trim();
        if (v.isEmpty() || v.length() > 64 || !v.matches("[A-Za-z0-9._-]+")) return null;
        return v;
    }

    int post(String payload) throws Exception {
        String url = collectUrl + "?measurement_id=" + URLEncoder.encode(measurementId, "UTF-8")
                + "&api_secret=" + URLEncoder.encode(apiSecret, "UTF-8");
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload.getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        conn.disconnect();
        return code;
    }

    private static String clean(String v, int max) {
        if (v == null) return null;
        v = v.trim();
        if (v.isEmpty()) return null;
        return v.length() > max ? v.substring(0, max) : v;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static void putIf(Map<String, Object> params, String key, Object value) {
        if (value != null && !String.valueOf(value).isEmpty()) params.put(key, String.valueOf(value));
    }
}
