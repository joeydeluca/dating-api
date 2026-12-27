package com.joe.dating.domain.user;

import com.joe.dating.domain.location.City;
import com.joe.dating.domain.location.Country;
import com.joe.dating.domain.location.Region;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.user.models.CompletionStatus;
import com.joe.dating.domain.user.models.Gender;
import com.joe.dating.domain.user.models.Profile;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.email_verification.EmailVerificationService;
import com.joe.dating.rest.RecipientProfile;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.PasswordService;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.util.Collections;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class UserServiceJoinCompletionTest {

    private UserRepository userRepository;
    private EmailVerificationService emailVerificationService;
    private UserService userService;
    private User existingUser;

    @Before
    public void setup() {
        userRepository = mock(UserRepository.class);
        emailVerificationService = mock(EmailVerificationService.class);
        userService = new UserService(userRepository, emailVerificationService,
                mock(AuthService.class), mock(PasswordService.class),
                mock(SubscriptionRepository.class), mock(com.joe.dating.domain.entitlement.PaidEntitlementService.class),
                mock(AccountReturnService.class), false);
        existingUser = new User(1L);
        existingUser.setIsDeleted(false);
        existingUser.setCompletionStatus(CompletionStatus.INCOMPLETE);
        when(userRepository.findOne(1L)).thenReturn(existingUser);
        when(userRepository.save(any(User.class)))
                .thenAnswer(invocation -> (User) invocation.getArguments()[0]);
    }

    private Profile basicsProfile() {
        Profile profile = new Profile();
        Country country = new Country();
        country.setCountryId("43");
        Region region = new Region();
        region.setRegionId("1001");
        City city = new City();
        city.setCityId("10001");
        profile.setCountry(country);
        profile.setRegion(region);
        profile.setCity(city);
        return profile;
    }

    private User joinUser(LocalDate birthDate, Profile profile) {
        User user = new User();
        user.setBirthDate(birthDate);
        user.setProfile(profile);
        user.setAgreeToTerms(true);
        return user;
    }

    @Test
    public void basicsOnlyPayload_completesProfile() {
        // No ethnicity/bodyType/smoke/childrenStatus/aboutMe at all.
        User result = userService.completeUserJoin(1L,
                joinUser(LocalDate.now().minusYears(30), basicsProfile()));

        assertEquals(CompletionStatus.COMPLETE.getId(), result.getCompletionStatus());
        assertNull(result.getProfile().getAboutMe());
        assertNull(result.getProfile().getBodyType());
        assertNull(result.getProfile().getEthnicity());
    }

    @Test
    public void fullPayload_stillCompletes() {
        Profile profile = basicsProfile();
        profile.setEthnicity(Collections.singletonList("1"));
        profile.setBodyType("2");
        profile.setSmoke("1");
        profile.setChildrenStatus("1");
        profile.setAboutMe("My perfect Sunday... long walks. Two truths and a lie: ...");

        User result = userService.completeUserJoin(1L,
                joinUser(LocalDate.now().minusYears(25), profile));

        assertEquals(CompletionStatus.COMPLETE.getId(), result.getCompletionStatus());
        assertEquals("2", result.getProfile().getBodyType());
    }

    @Test
    public void exactly18_allowed() {
        User result = userService.completeUserJoin(1L,
                joinUser(LocalDate.now().minusYears(18), basicsProfile()));
        assertEquals(CompletionStatus.COMPLETE.getId(), result.getCompletionStatus());
    }

    @Test(expected = ValidationException.class)
    public void underage_rejected() {
        userService.completeUserJoin(1L,
                joinUser(LocalDate.now().minusYears(18).plusDays(1), basicsProfile()));
    }

    @Test(expected = ValidationException.class)
    public void futureBirthDate_rejected() {
        userService.completeUserJoin(1L,
                joinUser(LocalDate.now().plusDays(1), basicsProfile()));
    }

    @Test(expected = ValidationException.class)
    public void missingBirthDate_rejected() {
        userService.completeUserJoin(1L, joinUser(null, basicsProfile()));
    }

    @Test(expected = ValidationException.class)
    public void missingLocation_rejected() {
        userService.completeUserJoin(1L,
                joinUser(LocalDate.now().minusYears(30), new Profile()));
    }

    @Test(expected = ValidationException.class)
    public void termsDeclined_rejected() {
        User join = joinUser(LocalDate.now().minusYears(30), basicsProfile());
        join.setAgreeToTerms(false);
        userService.completeUserJoin(1L, join);
    }

    @Test
    public void termsAbsent_oldClientStillWorks() {
        User join = joinUser(LocalDate.now().minusYears(30), basicsProfile());
        join.setAgreeToTerms(null);
        User result = userService.completeUserJoin(1L, join);
        assertEquals(CompletionStatus.COMPLETE.getId(), result.getCompletionStatus());
    }

    @Test(expected = ValidationException.class)
    public void aboutMeOver4000_rejected() {
        Profile profile = basicsProfile();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4001; i++) {
            sb.append('x');
        }
        profile.setAboutMe(sb.toString());
        userService.completeUserJoin(1L, joinUser(LocalDate.now().minusYears(30), profile));
    }

    @Test
    public void joinCompletion_preservesHasProfilePhoto() {
        Profile existingProfile = new Profile();
        existingProfile.setHasProfilePhoto(true);
        existingUser.setProfile(existingProfile);

        User result = userService.completeUserJoin(1L,
                joinUser(LocalDate.now().minusYears(30), basicsProfile()));

        assertTrue(result.getProfile().getHasProfilePhoto());
    }

    @Test
    public void register_emailVerificationDisabled_emailVerifiedFalse() {
        when(userRepository.findByEmail(anyString())).thenReturn(Collections.<User>emptyList());
        when(userRepository.findByUsername(anyString())).thenReturn(Collections.<User>emptyList());

        userService.create("a@test.local", "alice", "password123", Gender.W, Gender.M);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        assertFalse(captor.getValue().isEmailVerified());
    }

    @Test
    public void register_emailVerificationEnabledAndPassed_emailVerifiedTrue() {
        UserService verifyingService = new UserService(userRepository, emailVerificationService,
                mock(AuthService.class), mock(PasswordService.class),
                mock(SubscriptionRepository.class), mock(com.joe.dating.domain.entitlement.PaidEntitlementService.class),
                mock(AccountReturnService.class), true);
        when(userRepository.findByEmail(anyString())).thenReturn(Collections.<User>emptyList());
        when(userRepository.findByUsername(anyString())).thenReturn(Collections.<User>emptyList());
        when(emailVerificationService.verify("a@test.local")).thenReturn(true);

        verifyingService.create("a@test.local", "alice", "password123", Gender.W, Gender.M);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        assertTrue(captor.getValue().isEmailVerified());
    }

    @Test
    public void register_emailVerificationEnabledAndFailed_cannotJoin() {
        // Historically (prod): failing the deliverability check blocks
        // joining entirely -- no user row is created.
        UserService verifyingService = new UserService(userRepository, emailVerificationService,
                mock(AuthService.class), mock(PasswordService.class),
                mock(SubscriptionRepository.class), mock(com.joe.dating.domain.entitlement.PaidEntitlementService.class),
                mock(AccountReturnService.class), true);
        when(userRepository.findByEmail(anyString())).thenReturn(Collections.<User>emptyList());
        when(userRepository.findByUsername(anyString())).thenReturn(Collections.<User>emptyList());
        when(emailVerificationService.verify("bad@test.local")).thenReturn(false);

        try {
            verifyingService.create("bad@test.local", "alice", "password123", Gender.W, Gender.M);
            fail("expected ValidationException");
        } catch (ValidationException expected) {
            // expected
        }
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    public void joinCompletion_preservesBackfilledEmailVerified() {
        // Existing users are backfilled email_verified='Y' by the
        // migration; a client payload claiming otherwise must not
        // clear it (and cannot set it either).
        existingUser.setEmailVerified(true);
        User join = joinUser(LocalDate.now().minusYears(30), basicsProfile());
        join.setEmailVerified(false);

        User result = userService.completeUserJoin(1L, join);

        assertTrue(result.isEmailVerified());
    }

    @Test
    public void badgeData_backfilledUserWithPhoto_bothTrue() {
        existingUser.setEmailVerified(true);
        Profile profile = basicsProfile();
        profile.setHasProfilePhoto(true);
        existingUser.setProfile(profile);

        RecipientProfile dto = new RecipientProfile(existingUser);

        assertTrue(dto.isEmailVerified());
        assertTrue(dto.isHasProfilePhoto());
    }

    @Test
    public void badgeData_verifiedWithoutPhoto_photoFalse() {
        existingUser.setEmailVerified(true);
        existingUser.setProfile(basicsProfile());

        RecipientProfile dto = new RecipientProfile(existingUser);

        assertTrue(dto.isEmailVerified());
        assertFalse(dto.isHasProfilePhoto());
    }
}
