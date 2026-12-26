package com.joe.dating.domain.user.models;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Email notification toggles: the settings page PUTs booleans named
 * isSubscribed*Alert and reads the same names back. Round-trip must
 * preserve false (Off), not fall back to the default-on getter.
 */
public class EmailSubscriptionJsonTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void deserializeOffValues() throws Exception {
        EmailSubscription sub = mapper.readValue(
                "{\"isSubscribedNewMailAlert\":false,"
                        + "\"isSubscribedNewFlirtAlert\":false,"
                        + "\"isSubscribedFavoritedMeAlert\":false}",
                EmailSubscription.class);
        assertFalse(sub.isSubscribedNewMailAlert());
        assertFalse(sub.isSubscribedNewFlirtAlert());
        assertFalse(sub.isSubscribedFavoritedMeAlert());
    }

    @Test
    public void deserializeMixedValues() throws Exception {
        EmailSubscription sub = mapper.readValue(
                "{\"isSubscribedNewMailAlert\":true,"
                        + "\"isSubscribedNewFlirtAlert\":false,"
                        + "\"isSubscribedFavoritedMeAlert\":true}",
                EmailSubscription.class);
        assertTrue(sub.isSubscribedNewMailAlert());
        assertFalse(sub.isSubscribedNewFlirtAlert());
        assertTrue(sub.isSubscribedFavoritedMeAlert());
    }

    @Test
    public void serializeUsesClientFieldNames() throws Exception {
        EmailSubscription sub = new EmailSubscription();
        sub.setIsSubscribedNewMailAlert(false);
        sub.setIsSubscribedNewFlirtAlert(true);
        sub.setIsSubscribedFavoritedMeAlert(false);
        String json = mapper.writeValueAsString(sub);
        EmailSubscription back = mapper.readValue(json, EmailSubscription.class);
        assertFalse(back.isSubscribedNewMailAlert());
        assertTrue(back.isSubscribedNewFlirtAlert());
        assertFalse(back.isSubscribedFavoritedMeAlert());
        assertEquals(json, mapper.writeValueAsString(back));
    }
}
