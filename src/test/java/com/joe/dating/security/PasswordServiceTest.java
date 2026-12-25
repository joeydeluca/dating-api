package com.joe.dating.security;

import com.joe.dating.common.Util;
import org.junit.Test;

import static org.junit.Assert.*;

public class PasswordServiceTest {

    private final PasswordService passwords = new PasswordService();

    @Test
    public void bcryptRoundTrip() {
        String hash = passwords.encode("hunter2");
        assertTrue(hash.startsWith("$2"));
        assertTrue(hash.length() <= 100);
        assertTrue(passwords.matches("hunter2", hash));
        assertFalse(passwords.matches("wrong", hash));
        assertFalse(passwords.needsUpgrade(hash));
    }

    @Test
    public void legacyMd5StillVerifiesAndNeedsUpgrade() {
        String legacy = Util.md5("hunter2");
        assertTrue(passwords.matches("hunter2", legacy));
        assertFalse(passwords.matches("wrong", legacy));
        assertTrue(passwords.needsUpgrade(legacy));
    }
}
