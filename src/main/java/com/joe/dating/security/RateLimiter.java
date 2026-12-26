package com.joe.dating.security;

import org.springframework.stereotype.Component;

import javax.servlet.http.HttpServletRequest;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simple in-memory sliding-window rate limiter.
 *
 * Limits applied (see call sites):
 *   login:           10 attempts / 15 min per IP+email, 30 / 15 min per IP
 *   register:         5 attempts / hour per IP
 *   password-reset:   3 requests / hour per IP+email, 10 / hour per IP
 *   password-reset submit: 10 / hour per IP
 *   report profile:  10 / hour per user
 *   block user:     100 / hour per user
 *
 * Caveats: state is per-instance and resets on restart/deploy. That is fine
 * for the current single-instance Beanstalk setup; move to a shared store
 * (Redis/DB) if the API ever scales out. Client IP comes from the first
 * X-Forwarded-For entry (set by CloudFront) falling back to remote addr.
 */
@Component
public class RateLimiter {

    private final ConcurrentHashMap<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    /** Returns true and records the hit if under the limit, false if exceeded. */
    public boolean tryAcquire(String key, int limit, long windowMillis) {
        long now = System.currentTimeMillis();
        Deque<Long> deque = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (deque) {
            while (!deque.isEmpty() && deque.peekFirst() <= now - windowMillis) {
                deque.pollFirst();
            }
            if (deque.size() >= limit) {
                return false;
            }
            deque.addLast(now);
            return true;
        }
    }

    public void check(String key, int limit, long windowMillis) {
        if (!tryAcquire(key, limit, windowMillis)) {
            throw new RateLimitExceededException(key);
        }
    }

    public static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.trim().isEmpty()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
