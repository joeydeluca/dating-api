package com.joe.dating.domain.lifecycle;

import com.joe.dating.email_sending.LifecycleEmail;
import com.joe.dating.email_sending.MailgunEmailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Automated post-join lifecycle drip + win-back segments.
 *
 * DISABLED by default. Sending requires ALL of:
 *   winback.enabled=true, winback.lifecycle.enabled=true (drip only),
 *   winback.mailing-address set (CASL/CAN-SPAM footer), recipient
 *   marketing_consent_status='opted_in', not suppressed, quota left.
 * Historical users are 'none' and are never emailed by this service.
 * No fake likes/matches: Day-3 counts are real DB counts, skipped at 0.
 * Idempotent: email_sends unique (campaign_key,user_id).
 * Mailgun guardrails: monthly quota (default 8000 of legacy 10k, rest
 * reserved transactional), daily cap 2000, auto-pause thresholds below
 * Mailgun AUP ceilings (bounce 5%, complaints 0.08%, unsub 1%).
 */
@Component
public class LifecycleService {
    private static final Logger log = LoggerFactory.getLogger(LifecycleService.class);

    public static final String[] STEPS = {
        "lifecycle-day1", "lifecycle-day3", "lifecycle-day7",
        "lifecycle-day14", "lifecycle-day30"
    };

    private final JdbcTemplate jdbc;
    private final MailgunEmailSender sender;
    private final boolean enabled;
    private final boolean lifecycleEnabled;
    private final String mailingAddress;
    private final int monthlyQuota;
    private final int dailyCap;

    @Autowired
    public LifecycleService(DataSource dataSource, MailgunEmailSender sender,
            @Value("${winback.enabled:${WINBACK_ENABLED:false}}") boolean enabled,
            @Value("${winback.lifecycle.enabled:${WINBACK_LIFECYCLE_ENABLED:false}}") boolean lifecycleEnabled,
            @Value("${winback.mailing-address:${WINBACK_MAILING_ADDRESS:}}") String mailingAddress,
            @Value("${winback.monthly-quota:8000}") int monthlyQuota,
            @Value("${winback.daily-cap:2000}") int dailyCap) {
        this(new JdbcTemplate(dataSource), sender, enabled, lifecycleEnabled,
             mailingAddress, monthlyQuota, dailyCap);
    }

    LifecycleService(JdbcTemplate jdbc, MailgunEmailSender sender, boolean enabled,
                     boolean lifecycleEnabled, String mailingAddress, int monthlyQuota, int dailyCap) {
        this.jdbc = jdbc; this.sender = sender; this.enabled = enabled;
        this.lifecycleEnabled = lifecycleEnabled; this.mailingAddress = mailingAddress;
        this.monthlyQuota = monthlyQuota; this.dailyCap = dailyCap;
    }

    public List<String> blockers() {
        List<String> b = new ArrayList<>();
        if (!enabled) b.add("winback.enabled=false");
        if (!lifecycleEnabled) b.add("winback.lifecycle.enabled=false");
        if (mailingAddress == null || mailingAddress.trim().isEmpty()) b.add("winback.mailing-address not set");
        return b;
    }
    public boolean canSend() { return blockers().isEmpty(); }

    /** Auto-pause well under Mailgun AUP ceilings. */
    public static boolean shouldPause(long sent, long bounces, long complaints, long unsubs, long blocks) {
        if (sent >= 500 && bounces * 100.0 / sent > 2.0) return true;
        if (complaints >= 2 && sent <= 1000) return true;
        if (sent > 0 && complaints * 100.0 / sent > 0.05) return true;
        if (sent > 0 && unsubs * 100.0 / sent > 0.5) return true;
        if (sent > 0 && blocks * 100.0 / sent > 5.0) return true;
        return false;
    }

    public int quotaRemaining() {
        try {
            Integer used = jdbc.queryForObject(
                "SELECT COUNT(*) FROM email_sends WHERE sent_at >= DATE_FORMAT(NOW(),'%Y-%m-01')",
                Integer.class);
            return Math.max(0, monthlyQuota - (used == null ? 0 : used));
        } catch (RuntimeException e) {
            return monthlyQuota; // table not migrated yet; counts endpoint still useful
        }
    }

    private String baseWhere() {
        return "u.site_id=3 AND (u.is_deleted IS NULL OR u.is_deleted<>'Y') " +
               "AND u.marketing_consent_status='opted_in' AND u.email LIKE '%@%' ";
    }
    private String notSent(String step) {
        return "AND NOT EXISTS (SELECT 1 FROM email_sends s WHERE s.campaign_key='" + step +
               "' AND s.user_id=u.id) ";
    }

    /** Eligibility SQL per step (opted-in only, stop conditions included). */
    String stepWhere(String step) {
        switch (step) {
            case "lifecycle-day1": // incomplete or no photo, joined 1-3d ago
                return "u.created_date < NOW()-INTERVAL 1 DAY AND u.created_date >= NOW()-INTERVAL 3 DAY " +
                       "AND (u.completion_status<>2 OR u.has_profile_photo IS NULL OR u.has_profile_photo<>'Y')";
            case "lifecycle-day3": // complete, joined 3-5d (near-count checked per user)
                return "u.created_date < NOW()-INTERVAL 3 DAY AND u.created_date >= NOW()-INTERVAL 5 DAY " +
                       "AND u.completion_status=2";
            case "lifecycle-day7": // complete, never sent a message, joined 7-9d
                return "u.created_date < NOW()-INTERVAL 7 DAY AND u.created_date >= NOW()-INTERVAL 9 DAY " +
                       "AND u.completion_status=2 AND NOT EXISTS (SELECT 1 FROM messages m WHERE m.from_user_id=u.id)";
            case "lifecycle-day14": // not paid, joined 14-16d
                return "u.created_date < NOW()-INTERVAL 14 DAY AND u.created_date >= NOW()-INTERVAL 16 DAY " +
                       "AND u.completion_status=2 AND (u.is_paid IS NULL OR u.is_paid<>'Y')";
            case "lifecycle-day30": // inactive 30d+, not paid, joined 30-45d
                return "u.created_date < NOW()-INTERVAL 30 DAY AND u.created_date >= NOW()-INTERVAL 45 DAY " +
                       "AND u.completion_status=2 AND (u.is_paid IS NULL OR u.is_paid<>'Y') " +
                       "AND NOT EXISTS (SELECT 1 FROM messages m WHERE m.from_user_id=u.id AND m.send_date >= NOW()-INTERVAL 30 DAY) " +
                       "AND NOT EXISTS (SELECT 1 FROM profile_views v WHERE v.from_user_id=u.id AND v.view_date >= NOW()-INTERVAL 30 DAY)";
            default: throw new IllegalArgumentException("unknown step " + step);
        }
    }

    public Map<String, Object> counts() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("blockers", blockers());
        out.put("quotaRemaining", quotaRemaining());
        out.put("monthlyQuota", monthlyQuota);
        out.put("dailyCap", dailyCap);
        try {
            out.put("optedIn", jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE marketing_consent_status='opted_in'", Integer.class));
            out.put("optedOut", jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE marketing_consent_status='opted_out'", Integer.class));
            out.put("consentNone", jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE marketing_consent_status IS NULL OR marketing_consent_status='none'", Integer.class));
            Map<String, Integer> steps = new LinkedHashMap<>();
            for (String step : STEPS) {
                steps.put(step, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM users u WHERE " + baseWhere() + "AND " + stepWhere(step) + " " + notSent(step),
                    Integer.class));
            }
            out.put("lifecycleEligible", steps);
            // Win-back segments (opted-in only; historical pool excluded by consent)
            out.put("s1LapsedPayersOptedIn", jdbc.queryForObject(
                "SELECT COUNT(*) FROM users u JOIN subscriptions s ON s.user_id=u.id WHERE " + baseWhere() +
                "AND u.completion_status=2 AND (u.is_paid IS NULL OR u.is_paid<>'Y') " +
                "AND s.end_date < NOW()-INTERVAL 7 DAY AND s.end_date >= NOW()-INTERVAL 2 YEAR", Integer.class));
        } catch (RuntimeException e) {
            out.put("error", "counts unavailable (migration not run?): " + e.getClass().getSimpleName());
        }
        return out;
    }

    /** Real count of complete profiles matching what user seeks, same country, joined last 30d. */
    int nearCount(Map<String, Object> user) {
        Object country = user.get("country_id");
        if (country == null) return 0;
        Integer n = jdbc.queryForObject(
            "SELECT COUNT(*) FROM users WHERE site_id=3 AND completion_status=2 " +
            "AND (is_deleted IS NULL OR is_deleted<>'Y') AND country_id=? AND gender=? AND id<>? " +
            "AND created_date >= NOW()-INTERVAL 30 DAY",
            Integer.class, country, user.get("gender_seeking"), user.get("id"));
        return n == null ? 0 : n;
    }

    static String hashEmail(String email) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                .digest(email.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : d) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    boolean isSuppressed(String email) {
        try {
            Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM email_suppressions WHERE email_hash=?", Integer.class, hashEmail(email));
            return n != null && n > 0;
        } catch (RuntimeException e) { return true; } // fail closed
    }

    String subjectFor(String step, String username, int near) {
        switch (step) {
            case "lifecycle-day1": return "Finish your profile, " + username + " - it takes 2 minutes";
            case "lifecycle-day3": return near + " new members joined near you this month";
            case "lifecycle-day7": return "Your first intro message is free, " + username;
            case "lifecycle-day14": return "Only pay if a conversation gets going";
            default: return "Your Ugly Schmucks profile is still here, " + username;
        }
    }

    String bodyFor(String step, String username, int near) {
        String utm = "?utm_source=mailgun&utm_medium=email&utm_campaign=" + step;
        String main;
        switch (step) {
            case "lifecycle-day1":
                main = "Your profile isn't visible in search until it's complete, and a photo helps more than anything. Finish in about 2 minutes.";
                break;
            case "lifecycle-day3":
                main = near + " new members who match what you're looking for joined in your country in the last 30 days. Come see who's around - browsing is free.";
                break;
            case "lifecycle-day7":
                main = "You can send one free intro message, and replying to a first message is free too. No card needed to start a conversation.";
                break;
            case "lifecycle-day14":
                main = "Plans start at US$19.99/mo and you only need one if a conversation actually gets going. Cancel anytime and keep access until your period ends.";
                break;
            default:
                main = "It's been a while. Your profile is still here, browsing is free, and your first intro is on us. No fake 'someone liked you' nonsense - just come take a look.";
        }
        return "<p>Hey " + escape(username) + ",</p><p>" + main + "</p>" +
            "<p><a href=\"https://www.uglyschmucks.com/login" + utm + "\">Open Ugly Schmucks</a></p>" +
            "<p style=\"color:#666;font-size:12px\">You're getting this because you opted in to Ugly Schmucks news and offers. " +
            "Unsubscribe anytime with the link in this email. Account alerts are separate.<br>" +
            escape(mailingAddress == null ? "" : mailingAddress) + "</p>";
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Dry-run: eligible counts + blockers. Sends nothing. */
    public Map<String, Object> dryRun() {
        Map<String, Object> out = counts();
        out.put("dryRun", true);
        out.put("wouldSend", canSend());
        return out;
    }

    @Scheduled(cron = "0 15 15 * * *")
    public void scheduledRun() {
        if (!canSend()) { log.debug("Lifecycle drip disabled/blocked: {}", blockers()); return; }
        runOnce();
    }

    /** Sends at most dailyCap, respecting quota. Returns sent count. */
    public int runOnce() {
        if (!canSend()) {
            log.warn("Lifecycle run refused, blockers={}", blockers());
            return 0;
        }
        int budget = Math.min(dailyCap, quotaRemaining());
        int sent = 0;
        for (String step : STEPS) {
            if (sent >= budget) break;
            List<Map<String, Object>> users = jdbc.queryForList(
                "SELECT u.id, u.email, u.username, u.country_id, u.gender_seeking FROM users u WHERE " +
                baseWhere() + "AND " + stepWhere(step) + " " + notSent(step) +
                " ORDER BY u.created_date ASC LIMIT " + (budget - sent));
            for (Map<String, Object> u : users) {
                String email = (String) u.get("email");
                if (isSuppressed(email)) continue;
                int near = "lifecycle-day3".equals(step) ? nearCount(u) : 0;
                if ("lifecycle-day3".equals(step) && near == 0) continue;
                Long userId = ((Number) u.get("id")).longValue();
                int inserted = jdbc.update(
                    "INSERT IGNORE INTO email_sends (campaign_key,user_id,email_hash,status,sent_at) VALUES (?,?,?,'sent',NOW())",
                    step, userId, hashEmail(email));
                if (inserted == 0) continue; // idempotent: already sent
                sender.sendEmail(new LifecycleEmail(email,
                    subjectFor(step, (String) u.get("username"), near),
                    bodyFor(step, (String) u.get("username"), near), userId, step));
                sent++;
            }
        }
        log.info("Lifecycle run sent {}", sent);
        return sent;
    }
}
