package com.joe.dating.rest;

import com.joe.dating.captcha_verification.CaptchaService;
import com.joe.dating.common.NiceTryException;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.domain.user.models.EmailSubscription;
import com.joe.dating.domain.user.models.Profile;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.RateLimiter;
import org.junit.Before;
import org.junit.Test;

import static org.mockito.Mockito.*;

public class UserResourceIdorTest {

    private UserService userService;
    private AuthService authService;
    private UserResource resource;

    @Before
    public void setup() {
        userService = mock(UserService.class);
        authService = mock(AuthService.class);
        resource = new UserResource(userService, mock(CaptchaService.class), authService,
                mock(SubscriptionRepository.class), new RateLimiter(), false);
        AuthContext ctx = new AuthContext();
        ctx.setUserId(1L);
        when(authService.verifyToken("token")).thenReturn(ctx);
        when(userService.completeUserJoin(anyLong(), any(User.class))).thenReturn(new User());
        when(userService.updateProfile(anyLong(), any(Profile.class))).thenReturn(new User());
        when(userService.updateEmailSubscription(anyLong(), any(EmailSubscription.class))).thenReturn(new User());
    }

    @Test(expected = NiceTryException.class)
    public void joinCompletion_otherUser_rejected() {
        resource.joinCompletion(2L, new User(), "token", null);
    }

    @Test(expected = NiceTryException.class)
    public void updateProfile_otherUser_rejected() {
        resource.updateProfile(2L, new Profile(), "token");
    }

    @Test(expected = NiceTryException.class)
    public void updateEmailSubscription_otherUser_rejected() {
        resource.updateEmailSubscriptions(2L, new EmailSubscription(), "token");
    }

    @Test
    public void ownProfile_allowed() {
        resource.updateProfile(1L, new Profile(), "token");
        resource.joinCompletion(1L, new User(), "token", null);
        resource.updateEmailSubscriptions(1L, new EmailSubscription(), "token");
        verify(userService).updateProfile(eq(1L), any(Profile.class));
    }
}
