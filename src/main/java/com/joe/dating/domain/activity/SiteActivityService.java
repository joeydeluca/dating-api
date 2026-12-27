package com.joe.dating.domain.activity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Privacy-safe aggregate activity for the public homepage.
 * Counts distinct non-deleted, non-banned members with a recent
 * profile view, flirt, or message. Never returns identities.
 * Counts below the visibility threshold, or query failures, are omitted.
 */
@Component
public class SiteActivityService {

    private static final Logger logger = LoggerFactory.getLogger(SiteActivityService.class);

    private final JdbcTemplate jdbc;
    private final int minVisibleCount;
    private final int windowDays;

    public SiteActivityService(DataSource dataSource,
                               @Value("${activity.min-visible-count:${ACTIVITY_MIN_VISIBLE_COUNT:5}}") int minVisibleCount,
                               @Value("${activity.window-days:${ACTIVITY_WINDOW_DAYS:7}}") int windowDays) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.minVisibleCount = Math.max(1, minVisibleCount);
        this.windowDays = Math.max(1, windowDays);
    }

    public Map<String, Object> publicSnapshot() {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("windowDays", windowDays);
        try {
            Integer active = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM (" +
                            "  SELECT pv.from_user_id AS uid FROM profile_views pv" +
                            "    INNER JOIN users u ON u.id = pv.from_user_id" +
                            "    WHERE pv.view_date >= DATE_SUB(NOW(), INTERVAL " + windowDays + " DAY)" +
                            "      AND (u.is_deleted IS NULL OR u.is_deleted <> 'Y')" +
                            "      AND (u.is_banned IS NULL OR u.is_banned <> 'Y')" +
                            "  UNION" +
                            "  SELECT f.from_user_id FROM flirts f" +
                            "    INNER JOIN users u ON u.id = f.from_user_id" +
                            "    WHERE f.date >= DATE_SUB(NOW(), INTERVAL " + windowDays + " DAY)" +
                            "      AND (u.is_deleted IS NULL OR u.is_deleted <> 'Y')" +
                            "      AND (u.is_banned IS NULL OR u.is_banned <> 'Y')" +
                            "  UNION" +
                            "  SELECT m.from_user_id FROM messages m" +
                            "    INNER JOIN users u ON u.id = m.from_user_id" +
                            "    WHERE m.send_date >= DATE_SUB(NOW(), INTERVAL " + windowDays + " DAY)" +
                            "      AND (u.is_deleted IS NULL OR u.is_deleted <> 'Y')" +
                            "      AND (u.is_banned IS NULL OR u.is_banned <> 'Y')" +
                            ") active_members",
                    Integer.class);
            if (active != null && active >= minVisibleCount) {
                body.put("recentlyActiveMembers", active);
            }
        } catch (RuntimeException e) {
            logger.warn("Public activity counts unavailable: {}", e.getMessage());
        }
        return body;
    }
}
