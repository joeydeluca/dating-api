package com.joe.dating.security;

import com.joe.dating.common.Util;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Password hashing: bcrypt for all new/changed passwords, with transparent
 * verification of legacy unsalted-MD5 hashes so existing users can still log
 * in. On a successful legacy login the caller rehashes via {@link #encode}
 * (see AuthService), so MD5 hashes disappear as users sign in.
 * bcrypt output is 60 chars; users.password is varchar(100), so no schema
 * change is needed.
 */
@Component
public class PasswordService {

    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(12);

    public String encode(String rawPassword) {
        return bcrypt.encode(rawPassword);
    }

    public boolean matches(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null) {
            return false;
        }
        if (isBcrypt(storedHash)) {
            return bcrypt.matches(rawPassword, storedHash);
        }
        // Legacy unsalted MD5 (32 hex chars).
        String legacy = Util.md5(rawPassword);
        return MessageDigest.isEqual(
                legacy.getBytes(StandardCharsets.UTF_8),
                storedHash.toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    public boolean needsUpgrade(String storedHash) {
        return storedHash != null && !isBcrypt(storedHash);
    }

    private boolean isBcrypt(String storedHash) {
        return storedHash.startsWith("$2a$") || storedHash.startsWith("$2b$") || storedHash.startsWith("$2y$");
    }
}
