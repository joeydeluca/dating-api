package com.joe.dating.security;

import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import org.junit.Test;

import java.util.Collections;

import static org.mockito.Mockito.*;

public class AuthServiceLoginTest {

    @Test(expected = InvalidLoginException.class)
    public void wrongPasswordThrowsInvalidLogin() {
        UserRepository repo = mock(UserRepository.class);
        PasswordService passwords = mock(PasswordService.class);
        User user = new User(); user.setId(1L); user.setPassword("hash");
        when(repo.findByEmail("a@b.c")).thenReturn(Collections.singletonList(user));
        when(passwords.matches("wrong", "hash")).thenReturn(false);
        new AuthService(mock(JwtService.class), repo, passwords, mock(com.joe.dating.domain.entitlement.PaidEntitlementService.class),
                mock(com.joe.dating.domain.user.AccountReturnService.class))
                .createAuthContext("a@b.c", "wrong");
    }

    @Test(expected = InvalidLoginException.class)
    public void unknownEmailThrowsInvalidLogin() {
        UserRepository repo = mock(UserRepository.class);
        when(repo.findByEmail("no@b.c")).thenReturn(Collections.<User>emptyList());
        new AuthService(mock(JwtService.class), repo, mock(PasswordService.class), mock(com.joe.dating.domain.entitlement.PaidEntitlementService.class),
                mock(com.joe.dating.domain.user.AccountReturnService.class))
                .createAuthContext("no@b.c", "whatever");
    }
}
