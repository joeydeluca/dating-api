package com.joe.dating.domain.user;

import com.joe.dating.domain.entitlement.PaidEntitlementService;
import com.joe.dating.domain.passwordreset.PasswordResetRequest;
import com.joe.dating.domain.passwordreset.PasswordResetRequestRepository;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.email_sending.AccountRestoreEmail;
import com.joe.dating.email_sending.Email;
import com.joe.dating.email_sending.EmailSender;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class AccountReturnServiceTest {

    private UserRepository userRepository;
    private PasswordResetRequestRepository resetRepository;
    private EmailSender emailSender;
    private PaidEntitlementService paidEntitlementService;
    private AccountReturnService service;

    @Before
    public void setup() {
        userRepository = mock(UserRepository.class);
        resetRepository = mock(PasswordResetRequestRepository.class);
        emailSender = mock(EmailSender.class);
        paidEntitlementService = mock(PaidEntitlementService.class);
        service = new AccountReturnService(userRepository, resetRepository, emailSender, paidEntitlementService);
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArguments()[0]);
    }

    @Test
    public void deletedAccountSendsRestoreEmailAndRejectsSignup() {
        User deleted = new User(9L);
        deleted.setEmail("back@example.com");
        deleted.setIsDeleted(true);
        deleted.setIsBanned(false);

        try {
            service.rejectExistingEmail(deleted);
            fail("expected ValidationException");
        } catch (ValidationException e) {
            assertEquals(AccountReturnService.EMAIL_IN_USE_MESSAGE, e.getMessage());
        }

        verify(resetRepository).save(any(PasswordResetRequest.class));
        ArgumentCaptor<Email> captor = ArgumentCaptor.forClass(Email.class);
        verify(emailSender).sendEmail(captor.capture());
        assertTrue(captor.getValue() instanceof AccountRestoreEmail);
    }

    @Test
    public void activeAccountDoesNotSendRestoreEmail() {
        User active = new User(3L);
        active.setEmail("here@example.com");
        active.setIsDeleted(false);

        try {
            service.rejectExistingEmail(active);
            fail("expected ValidationException");
        } catch (ValidationException expected) {
        }

        verify(emailSender, never()).sendEmail(any(Email.class));
        verify(resetRepository, never()).save(any(PasswordResetRequest.class));
    }

    @Test
    public void bannedDeletedAccountDoesNotSendRestoreEmail() {
        User banned = new User(4L);
        banned.setEmail("banned@example.com");
        banned.setIsDeleted(true);
        banned.setIsBanned(true);

        try {
            service.rejectExistingEmail(banned);
            fail("expected ValidationException");
        } catch (ValidationException expected) {
        }

        verify(emailSender, never()).sendEmail(any(Email.class));
    }

    @Test
    public void restoreUndeletesWithoutChangingPaidFlag() {
        User deleted = new User(11L);
        deleted.setIsDeleted(true);
        deleted.setIsBanned(false);
        deleted.setIsPaid(true);
        when(paidEntitlementService.isPaidEntitled(deleted)).thenReturn(false);

        User restored = service.restoreIfEligible(deleted);

        assertFalse(restored.isDeleted());
        assertTrue(restored.isPaid());
        verify(paidEntitlementService).isPaidEntitled(deleted);
    }

    @Test(expected = ValidationException.class)
    public void bannedAccountCannotBeRestored() {
        User banned = new User(12L);
        banned.setIsDeleted(true);
        banned.setIsBanned(true);
        service.restoreIfEligible(banned);
    }
}
