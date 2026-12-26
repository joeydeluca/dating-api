package com.joe.dating.email_sending;
import org.junit.Test;
import static org.junit.Assert.*;
public class DeliverabilityTest {
    @Test public void unsubscribeToken_validatesAndRejectsTamper() {
        UnsubscribeTokenService t = new UnsubscribeTokenService("test-secret");
        String tok = t.tokenFor(42L);
        assertTrue(t.isValid(42L, tok));
        assertFalse(t.isValid(43L, tok));
        assertFalse(t.isValid(42L, tok + "x"));
        assertFalse(t.isValid(null, tok));
    }
    @Test public void passwordReset_isHttpsAndHasTextPart() {
        PasswordResetEmail e = new PasswordResetEmail("abc-123", "a@b.com");
        assertTrue(e.getHtml().contains("https://www.uglyschmucks.com/password-reset?requestId=abc-123"));
        assertTrue(e.getText().contains("https://www.uglyschmucks.com/password-reset?requestId=abc-123"));
        assertFalse(e.isAlert());
    }
}
