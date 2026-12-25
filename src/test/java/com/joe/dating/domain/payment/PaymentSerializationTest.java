package com.joe.dating.domain.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.joe.dating.domain.user.User;
import org.junit.Test;

import javax.persistence.Column;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Date;

import static org.junit.Assert.*;

public class PaymentSerializationTest {

    @Test
    public void subscriptionDoesNotRecurseThroughTransactions() throws Exception {
        User user = new User(); user.setId(1L); user.setUsername("u");
        Subscription sub = new Subscription();
        sub.setId(2L); sub.setUser(user);
        sub.setStartDate(new Date()); sub.setEndDate(new Date());
        sub.setProcessorSubscriptionId("I-123");
        Transaction txn = new Transaction();
        txn.setId(3L); txn.setUser(user); txn.setSubscription(sub);
        txn.setProcessorTransactionId("TXN1");
        sub.setTransactions(Collections.singletonList(txn));

        String json = new ObjectMapper().writeValueAsString(sub);
        assertTrue(json.contains("processorSubscriptionId"));
        assertTrue(json.contains("startDate"));
        assertFalse("transactions must not serialize (recursion bloat)", json.contains("transactions"));
        assertTrue("response should be small, was " + json.length(), json.length() < 500);

        String txnJson = new ObjectMapper().writeValueAsString(txn);
        assertFalse(txnJson.contains("\"subscription\""));
        assertFalse(txnJson.contains("\"user\""));
    }

    @Test
    public void productPriceHasNoUniqueColumns() {
        for (Field f : ProductPrice.class.getDeclaredFields()) {
            Column c = f.getAnnotation(Column.class);
            if (c != null) {
                assertFalse(f.getName() + " must not be unique", c.unique());
            }
        }
    }
}
