package com.joe.dating.domain.paypal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.util.Map;

public class IPNPayment {
    private final Logger logger = LoggerFactory.getLogger(IPNPayment.class);

    public final static String PAYPAL_CUSTOM = "custom";
    public final static String PAYPAL_TXN_TYPE = "txn_type";
    public final static String PAYPAL_PAYMENT_STATUS = "payment_status";
    public final static String PAYPAL_ITEM_NUMBER = "item_number";
    public final static String PAYPAL_SUBSCR_ID = "subscr_id";
    public final static String PAYPAL_PAYMENT_GROSS = "payment_gross";
    public final static String PAYPAL_CURRENCY = "currency";
    public final static String PAYPAL_MC_CURRENCY = "mc_currency";
    public final static String PAYPAL_TXN_ID = "txn_id";
    public final static String PAYPAL_RECEIVER_EMAIL = "receiver_email";
    public final static String PAYPAL_BUSINESS = "business";
    public final static String PAYPAL_MC_GROSS = "mc_gross";
    // Subscription terms on subscr_signup (timed-offer trial period):
    // mc_amount1/period1 = trial (first period), mc_amount3/period3 =
    // regular recurring terms. period values look like "1 M" / "3 M".
    public final static String PAYPAL_MC_AMOUNT1 = "mc_amount1";
    public final static String PAYPAL_MC_AMOUNT3 = "mc_amount3";
    public final static String PAYPAL_PERIOD1 = "period1";
    public final static String PAYPAL_PERIOD3 = "period3";
    public final static String PAYPAL_RECURRING = "recurring";

    private TransactionType transactionType;
    private PaymentStatus paymentStatus;
    private Long userId;
    private Long itemNumber;
    private String subscrId;
    private Double paymentGross;
    private String currency;
    private String txnId;
    private String receiverEmail;
    private String rawItemNumber;
    private String rawCustom;
    private Double mcAmount1;
    private Double mcAmount3;
    private Integer period1Months;
    private Integer period3Months;
    private String recurring;

    public IPNPayment(Map<String, String> params) {
        try {
            transactionType = TransactionType.valueOf(params.get(PAYPAL_TXN_TYPE));
        } catch (Exception e) {
            logger.error("Invalid transaction type: ", params.get(PAYPAL_TXN_TYPE));
        }

        // Parse defensively: cancel/eot IPNs may omit item_number, custom,
        // payment_status or amounts. Throwing here would silently drop them.
        try {
            paymentStatus = params.containsKey(PAYPAL_PAYMENT_STATUS) ? PaymentStatus.valueOf(params.get(PAYPAL_PAYMENT_STATUS)) : null;
        } catch (Exception e) {
            logger.error("Invalid payment status: {}", params.get(PAYPAL_PAYMENT_STATUS));
            paymentStatus = null;
        }
        currency = getCurrencyFromIPN(params);
        itemNumber = parseLong(params.get(PAYPAL_ITEM_NUMBER));
        subscrId = params.get(PAYPAL_SUBSCR_ID);
        userId = parseLong(params.get(PAYPAL_CUSTOM));
        paymentGross = parseDouble(params.containsKey(PAYPAL_PAYMENT_GROSS) ? params.get(PAYPAL_PAYMENT_GROSS) : params.get(PAYPAL_MC_GROSS));
        txnId = params.get(PAYPAL_TXN_ID);
        rawItemNumber = params.get(PAYPAL_ITEM_NUMBER);
        rawCustom = params.get(PAYPAL_CUSTOM);
        receiverEmail = !StringUtils.isEmpty(params.get(PAYPAL_RECEIVER_EMAIL))
                ? params.get(PAYPAL_RECEIVER_EMAIL) : params.get(PAYPAL_BUSINESS);
        mcAmount1 = parseDouble(params.get(PAYPAL_MC_AMOUNT1));
        mcAmount3 = parseDouble(params.get(PAYPAL_MC_AMOUNT3));
        period1Months = parsePeriodMonths(params.get(PAYPAL_PERIOD1));
        period3Months = parsePeriodMonths(params.get(PAYPAL_PERIOD3));
        recurring = params.get(PAYPAL_RECURRING);
    }

    public TransactionType getTransactionType() {
        return transactionType;
    }

    public PaymentStatus getPaymentStatus() {
        return paymentStatus;
    }

    public Long getUserId() {
        return userId;
    }

    public Long getItemNumber() {
        return itemNumber;
    }

    public String getSubscrId() {
        return subscrId;
    }

    public Double getPaymentGross() {
        return paymentGross;
    }

    public String getCurrency() {
        return currency;
    }

    public String getTxnId() {
        return txnId;
    }

    public Double getMcAmount1() { return mcAmount1; }
    public Double getMcAmount3() { return mcAmount3; }
    /** Trial period in months, or null if absent / not a month period. */
    public Integer getPeriod1Months() { return period1Months; }
    /** Regular period in months, or null if absent / not a month period. */
    public Integer getPeriod3Months() { return period3Months; }
    public String getRecurring() { return recurring; }
    public String getRawItemNumber(){return rawItemNumber;}
    public String getRawCustom(){return rawCustom;}
    public String getReceiverEmail() {
        return receiverEmail;
    }

    private Long parseLong(String value) {
        try {
            return StringUtils.isEmpty(value) ? null : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            logger.error("Invalid numeric IPN value: {}", value);
            return null;
        }
    }

    private Double parseDouble(String value) {
        try {
            return StringUtils.isEmpty(value) ? null : Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            logger.error("Invalid amount IPN value: {}", value);
            return null;
        }
    }

    /**
     * PayPal period format: "<n> <unit>", unit D/W/M/Y (e.g. "1 M",
     * "3 M"). Only month periods are meaningful for our plans; any
     * other unit (or garbage) returns null so trial validation fails
     * closed instead of guessing. A bare number is treated as months
     * (the month count still has to match the plan exactly).
     */
    static Integer parsePeriodMonths(String value) {
        if (StringUtils.isEmpty(value)) {
            return null;
        }
        String[] parts = value.trim().split("\\s+");
        try {
            int n = Integer.parseInt(parts[0]);
            if (parts.length == 1) {
                return n;
            }
            String unit = parts[1].trim().toUpperCase();
            if ("M".equals(unit) || "MONTH".equals(unit) || "MONTHS".equals(unit)) {
                return n;
            }
            return null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String getCurrencyFromIPN(Map<String, String> params) {
        if(!StringUtils.isEmpty(params.get(PAYPAL_CURRENCY))) {
            return params.get(PAYPAL_CURRENCY);
        }

        if(!StringUtils.isEmpty(params.get(PAYPAL_MC_CURRENCY))) {
            return params.get(PAYPAL_MC_CURRENCY);
        }

        return "USD";
    }
}
