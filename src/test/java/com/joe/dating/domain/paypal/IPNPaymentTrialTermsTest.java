package com.joe.dating.domain.paypal;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class IPNPaymentTrialTermsTest {

    @Test
    public void parsesTrialTerms() {
        Map<String, String> p = new HashMap<>();
        p.put("txn_type", "subscr_signup");
        p.put("mc_amount1", "17.99");
        p.put("period1", "1 M");
        p.put("mc_amount3", "19.99");
        p.put("period3", "1 M");
        p.put("recurring", "1");
        IPNPayment ipn = new IPNPayment(p);
        assertEquals(17.99, ipn.getMcAmount1(), 0.0001);
        assertEquals(19.99, ipn.getMcAmount3(), 0.0001);
        assertEquals(Integer.valueOf(1), ipn.getPeriod1Months());
        assertEquals(Integer.valueOf(1), ipn.getPeriod3Months());
        assertEquals("1", ipn.getRecurring());
    }

    @Test
    public void periodFormats() {
        assertEquals(Integer.valueOf(3), IPNPayment.parsePeriodMonths("3 M"));
        assertEquals(Integer.valueOf(12), IPNPayment.parsePeriodMonths("12 M"));
        assertEquals(Integer.valueOf(6), IPNPayment.parsePeriodMonths("6"));
        // Non-month units fail closed (null), never guessed.
        assertNull(IPNPayment.parsePeriodMonths("30 D"));
        assertNull(IPNPayment.parsePeriodMonths("1 Y"));
        assertNull(IPNPayment.parsePeriodMonths("garbage"));
        assertNull(IPNPayment.parsePeriodMonths(null));
        assertNull(IPNPayment.parsePeriodMonths(""));
    }

    @Test
    public void absentTrialTerms_areNull() {
        Map<String, String> p = new HashMap<>();
        p.put("txn_type", "subscr_signup");
        IPNPayment ipn = new IPNPayment(p);
        assertNull(ipn.getMcAmount1());
        assertNull(ipn.getMcAmount3());
        assertNull(ipn.getPeriod1Months());
        assertNull(ipn.getPeriod3Months());
    }
}
