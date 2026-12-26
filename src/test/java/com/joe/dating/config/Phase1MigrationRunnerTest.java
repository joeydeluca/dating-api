package com.joe.dating.config;

import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

public class Phase1MigrationRunnerTest {

    private JdbcTemplate jdbc = mock(JdbcTemplate.class);

    @Test
    public void disabledByDefaultDoesNothing() {
        new Phase1MigrationRunner(jdbc, false).init();
        verifyZeroInteractions(jdbc);
    }

    @Test
    public void freshDatabaseCreatesEverythingAndBackfills() {
        // blocks missing, profile_reports missing, column missing,
        // then verify(): all present.
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("blocks")))
                .thenReturn(0, 1);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("profile_reports")))
                .thenReturn(0, 1);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("users"), eq("email_verified")))
                .thenReturn(0, 1);
        when(jdbc.update(Phase1MigrationRunner.BACKFILL_EMAIL_VERIFIED)).thenReturn(123);

        new Phase1MigrationRunner(jdbc, true).init();

        verify(jdbc).execute(Phase1MigrationRunner.CREATE_BLOCKS);
        verify(jdbc).execute(Phase1MigrationRunner.CREATE_PROFILE_REPORTS);
        verify(jdbc).execute(Phase1MigrationRunner.ADD_EMAIL_VERIFIED);
        verify(jdbc).update(Phase1MigrationRunner.BACKFILL_EMAIL_VERIFIED);
    }

    @Test
    public void rerunIsIdempotentAndNeverBackfillsAgain() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("blocks"))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("profile_reports"))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("users"), eq("email_verified")))
                .thenReturn(1);

        new Phase1MigrationRunner(jdbc, true).init();

        verify(jdbc, never()).execute(anyString());
        verify(jdbc, never()).update(anyString());
    }

    @Test(expected = IllegalStateException.class)
    public void failureFailsStartup() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("blocks")))
                .thenThrow(new RuntimeException("db down"));
        new Phase1MigrationRunner(jdbc, true).init();
    }
}
