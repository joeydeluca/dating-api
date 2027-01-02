package com.joe.dating.config;

import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class TimedOfferMigrationRunnerTest {

    private JdbcTemplate jdbc = mock(JdbcTemplate.class);

    @Test
    public void disabledByDefaultDoesNothing() {
        new TimedOfferMigrationRunner(jdbc, false).init();
        verifyZeroInteractions(jdbc);
    }

    @Test
    public void freshDatabaseCreatesTimedOffersAndVerifies() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("timed_offers")))
                .thenReturn(0, 1);
        new TimedOfferMigrationRunner(jdbc, true).init();
        verify(jdbc).execute(TimedOfferMigrationRunner.CREATE_TIMED_OFFERS);
    }

    @Test
    public void rerunIsIdempotent() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("timed_offers")))
                .thenReturn(1);
        new TimedOfferMigrationRunner(jdbc, true).init();
        verify(jdbc, never()).execute(anyString());
    }

    @Test(expected = IllegalStateException.class)
    public void failureFailsStartup() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("timed_offers")))
                .thenThrow(new RuntimeException("db down"));
        new TimedOfferMigrationRunner(jdbc, true).init();
    }
}
