package com.joe.dating.domain.entitlement;

import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.payment.Subscription;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class PaidEntitlementServiceTest {

    private SubscriptionRepository subscriptionRepository;
    private UserRepository userRepository;
    private PaidEntitlementService service;
    private User user;

    @Before
    public void setup() {
        subscriptionRepository = mock(SubscriptionRepository.class);
        userRepository = mock(UserRepository.class);
        service = new PaidEntitlementService(subscriptionRepository, userRepository,
                mock(CacheConfig.class), 5);
        user = new User();
        user.setId(7L);
        user.setIsPaid(true);
    }

    private void endingInDays(int days) {
        Subscription sub = new Subscription();
        sub.setUser(user);
        sub.setEndDate(new Date(System.currentTimeMillis() + days * 24L * 3600 * 1000));
        when(subscriptionRepository.findByUserId(7L))
                .thenReturn(Collections.singletonList(sub));
    }

    @Test
    public void unpaidFlag_neverEntitled_evenWithFuturePeriod() {
        // Refund/reversal flips the flag mid-period: access ends now.
        user.setIsPaid(false);
        endingInDays(90);
        assertFalse(service.isPaidEntitled(user));
    }

    @Test
    public void paidFlag_futurePeriod_entitled() {
        endingInDays(20);
        assertTrue(service.isPaidEntitled(user));
        assertTrue(user.isPaid());
    }

    @Test
    public void paidFlag_periodEndedWithinGrace_stillEntitled() {
        // Grandfathered 180d row vs 6 calendar months: renewal can
        // land up to 4 days after end_date. Grace covers it.
        endingInDays(-3);
        assertTrue(service.isPaidEntitled(user));
        assertTrue(user.isPaid());
    }

    @Test
    public void paidFlag_periodEndedBeyondGrace_unpaidAndFlagLazilyFlipped() {
        endingInDays(-30);
        assertFalse(service.isPaidEntitled(user));
        assertFalse("stale flag flipped so other paths converge", user.isPaid());
        verify(userRepository).save(user);
    }

    @Test
    public void paidFlag_noSubscriptionRow_trustsFlag() {
        // Legacy/comped account: missing row must not cut access.
        when(subscriptionRepository.findByUserId(7L)).thenReturn(Collections.<Subscription>emptyList());
        assertTrue(service.isPaidEntitled(user));
    }

    @Test
    public void paidFlag_nullEndDate_trustsFlag() {
        Subscription sub = new Subscription();
        sub.setUser(user);
        sub.setEndDate(null);
        when(subscriptionRepository.findByUserId(7L))
                .thenReturn(Collections.singletonList(sub));
        assertTrue(service.isPaidEntitled(user));
        // But termination signals treat unknown period as ended.
        assertFalse(service.isWithinPaidPeriod(7L));
    }

    @Test
    public void zeroGrace_expiresAtPeriodEnd() {
        PaidEntitlementService strict = new PaidEntitlementService(
                subscriptionRepository, userRepository, mock(CacheConfig.class), 0);
        endingInDays(-1);
        assertFalse(strict.isPaidEntitled(user));
    }
}
