package com.joe.dating.config;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.*;

public class Phase2PricingRunnerTest {

    private JdbcTemplate jdbc = mock(JdbcTemplate.class);

    private Map<String, Object> row(long id, String price, int days, String enabled) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("price", new BigDecimal(price));
        row.put("currency", "USD");
        row.put("durration_days", days);
        row.put("is_enabled", enabled);
        return row;
    }

    private List<Map<String, Object>> oldRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row(1, "19.00", 30, "Y"));
        rows.add(row(2, "29.00", 90, "Y"));
        rows.add(row(3, "39.00", 180, "Y"));
        return rows;
    }

    private List<Map<String, Object>> phase2Rows(String enabled) {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row(11, "19.99", 31, enabled));
        rows.add(row(12, "49.99", 92, enabled));
        rows.add(row(13, "79.99", 184, enabled));
        rows.add(row(14, "99.99", 366, enabled));
        return rows;
    }

    @Test
    public void disabledByDefaultDoesNothing() {
        new Phase2PricingRunner(jdbc, false, false).init();
        verifyZeroInteractions(jdbc);
    }

    @Test
    public void seed_insertsFourDisabledRows_andVerifies() {
        when(jdbc.update(eq(Phase2PricingRunner.INSERT_ROW),
                anyString(), anyObject(), anyString(), anyObject(), anyObject(), anyString(),
                anyObject(), anyObject(), anyString())).thenReturn(1);
        List<Map<String, Object>> after = oldRows();
        after.addAll(phase2Rows("N"));
        when(jdbc.queryForList(Phase2PricingRunner.SELECT_ALL_ROWS)).thenReturn(after);

        new Phase2PricingRunner(jdbc, true, false).init();

        // 4 inserts, none of them enabling anything (INSERT_ROW
        // hard-codes is_enabled='N'); no UPDATE of existing rows.
        verify(jdbc, times(4)).update(eq(Phase2PricingRunner.INSERT_ROW),
                anyString(), anyObject(), anyString(), anyObject(), anyObject(), anyString(),
                anyObject(), anyObject(), anyString());
        assertTrue(Phase2PricingRunner.INSERT_ROW.contains("'N' WHERE NOT EXISTS"));
    }

    @Test(expected = IllegalStateException.class)
    public void seed_duplicateCatalogRow_failsStartup() {
        List<Map<String, Object>> rows = oldRows();
        rows.addAll(phase2Rows("N"));
        rows.add(row(15, "19.99", 31, "N")); // duplicate
        when(jdbc.queryForList(Phase2PricingRunner.SELECT_ALL_ROWS)).thenReturn(rows);
        new Phase2PricingRunner(jdbc, true, false).init();
    }

    @Test
    public void flip_disablesOldEnablesNew_inOneStatement_andVerifies() {
        List<Map<String, Object>> before = oldRows();
        before.addAll(phase2Rows("N"));
        List<Map<String, Object>> after = oldRows();
        for (Map<String, Object> r : after) {
            r.put("is_enabled", "N");
        }
        after.addAll(phase2Rows("Y"));
        when(jdbc.queryForList(Phase2PricingRunner.SELECT_ALL_ROWS))
                .thenReturn(before, after);
        when(jdbc.update(anyString(), eq(19.99), eq(31), eq("USD"), eq(49.99), eq(92), eq("USD"), eq(79.99), eq(184), eq("USD"), eq(99.99), eq(366), eq("USD"))).thenReturn(7);

        new Phase2PricingRunner(jdbc, false, true).init();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(sql.capture(), eq(19.99), eq(31), eq("USD"), eq(49.99), eq(92), eq("USD"), eq(79.99), eq(184), eq("USD"), eq(99.99), eq(366), eq("USD"));
        assertTrue(sql.getValue().startsWith("UPDATE product_prices SET is_enabled = CASE WHEN"));
        assertTrue(sql.getValue().contains("THEN 'Y' ELSE 'N' END"));
    }

    @Test
    public void flip_alreadyFlipped_isNoOp() {
        List<Map<String, Object>> rows = oldRows();
        for (Map<String, Object> r : rows) {
            r.put("is_enabled", "N");
        }
        rows.addAll(phase2Rows("Y"));
        when(jdbc.queryForList(Phase2PricingRunner.SELECT_ALL_ROWS)).thenReturn(rows);

        new Phase2PricingRunner(jdbc, false, true).init();

        verify(jdbc, never()).update(anyString(), eq(19.99), eq(31), eq("USD"), eq(49.99), eq(92), eq("USD"), eq(79.99), eq(184), eq("USD"), eq(99.99), eq(366), eq("USD"));
    }

    @Test(expected = IllegalStateException.class)
    public void flip_mixedState_failsStartupWithoutUpdating() {
        List<Map<String, Object>> rows = oldRows(); // old enabled
        rows.addAll(phase2Rows("N"));
        rows.get(3).put("is_enabled", "Y"); // one new row also enabled
        when(jdbc.queryForList(Phase2PricingRunner.SELECT_ALL_ROWS)).thenReturn(rows);

        try {
            new Phase2PricingRunner(jdbc, false, true).init();
        } finally {
            verify(jdbc, never()).update(anyString(), eq(19.99), eq(31), eq("USD"), eq(49.99), eq(92), eq("USD"), eq(79.99), eq(184), eq("USD"), eq(99.99), eq(366), eq("USD"));
        }
    }

    @Test(expected = IllegalStateException.class)
    public void flip_withoutSeed_failsStartup() {
        when(jdbc.queryForList(Phase2PricingRunner.SELECT_ALL_ROWS)).thenReturn(oldRows());
        new Phase2PricingRunner(jdbc, false, true).init();
    }
}
