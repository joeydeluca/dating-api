package com.joe.dating.email_sending;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Signed one-click unsubscribe tokens (HMAC over user id, domain-separated). */
@Component
public class UnsubscribeTokenService {
    private final String secret;
    public UnsubscribeTokenService(@Value("${security.jwt.secret}") String secret) { this.secret = secret; }

    public String tokenFor(Long userId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] sig = mac.doFinal(("email-unsubscribe:" + userId).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : sig) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    public String lifecycleTokenFor(Long userId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] sig = mac.doFinal(("email-unsubscribe-lifecycle:" + userId).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : sig) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    public boolean isLifecycleValid(Long userId, String token) {
        if (userId == null || token == null) return false;
        return MessageDigest.isEqual(lifecycleTokenFor(userId).getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    public boolean isValid(Long userId, String token) {
        if (userId == null || token == null) return false;
        return MessageDigest.isEqual(tokenFor(userId).getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }
}
