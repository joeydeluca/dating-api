package com.joe.dating.security;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RateLimiterTest {

    @Test
    public void blocksAfterLimit() {
        RateLimiter limiter = new RateLimiter();
        assertTrue(limiter.tryAcquire("k", 2, 60000));
        assertTrue(limiter.tryAcquire("k", 2, 60000));
        assertFalse(limiter.tryAcquire("k", 2, 60000));
        assertTrue(limiter.tryAcquire("other", 2, 60000));
    }

    @Test(expected = RateLimitExceededException.class)
    public void checkThrows() {
        RateLimiter limiter = new RateLimiter();
        limiter.check("k", 1, 60000);
        limiter.check("k", 1, 60000);
    }
}
