package com.joe.dating.domain.user;

import com.joe.dating.domain.entitlement.PaidEntitlementService;
import com.joe.dating.domain.passwordreset.PasswordResetRequest;
import com.joe.dating.domain.passwordreset.PasswordResetRequestRepository;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.email_sending.AccountRestoreEmail;
import com.joe.dating.email_sending.EmailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.List;
import java.util.UUID;

import static com.joe.dating.config.CacheConfig.PROFILE_SEARCH_CACHE;
import static com.joe.dating.config.CacheConfig.USER_BY_ID_CACHE;

/**
 * Returning-member access for closed accounts.
 *
 * Signup still treats an in-use email as taken. Closed (soft-deleted)
 * accounts are not silently reused: the verified owner restores by
 * proving the old password, or by completing an emailed reset/restore
 * link. Banned accounts never come back. Paid flags are not rewritten
 * here; PaidEntitlementService still decides current entitlement from
 * the existing flag and subscription period.
 */
@Component
public class AccountReturnService {

    public static final String EMAIL_IN_USE_MESSAGE =
            "This email is already associated with an account. Log in or reset your password. "
                    + "If you closed an account, check your email for a restore link.";

    private static final Logger logger = LoggerFactory.getLogger(AccountReturnService.class);

    private final UserRepository userRepository;
    private final PasswordResetRequestRepository passwordResetRequestRepository;
    private final EmailSender emailSender;
    private final PaidEntitlementService paidEntitlementService;

    public AccountReturnService(UserRepository userRepository,
                                PasswordResetRequestRepository passwordResetRequestRepository,
                                EmailSender emailSender,
                                PaidEntitlementService paidEntitlementService) {
        this.userRepository = userRepository;
        this.passwordResetRequestRepository = passwordResetRequestRepository;
        this.emailSender = emailSender;
        this.paidEntitlementService = paidEntitlementService;
    }

    public User findByEmail(String email) {
        if (email == null) {
            return null;
        }
        List<User> matches = userRepository.findByEmail(email);
        if (matches == null || matches.isEmpty()) {
            return null;
        }
        return matches.get(0);
    }

    /**
     * Called when signup finds an existing row for the email.
     * Always throws. Deleted, non-banned owners also get a restore email.
     */
    public void rejectExistingEmail(User existing) {
        if (existing != null && existing.isDeleted() && !existing.isBanned()) {
            sendRestoreEmail(existing);
        }
        throw new ValidationException("email", EMAIL_IN_USE_MESSAGE);
    }

    public void sendRestoreEmail(User user) {
        if (user == null || user.isBanned() || !user.isDeleted()) {
            return;
        }
        String requestId = UUID.randomUUID().toString();
        PasswordResetRequest request = new PasswordResetRequest();
        request.setEmail(user.getEmail());
        request.setUserId(user.getId());
        request.setRequestId(requestId);
        request.setRequestedDate(new Date());
        passwordResetRequestRepository.save(request);
        emailSender.sendEmail(new AccountRestoreEmail(requestId, user.getEmail()));
        logger.info("Sent account restore email. userId={}", user.getId());
    }

    /**
     * Restore a closed account after the owner proved control (password
     * match or completed email token). Does not change is_paid.
     */
    @CacheEvict(cacheNames = {USER_BY_ID_CACHE, PROFILE_SEARCH_CACHE}, allEntries = true)
    public User restoreIfEligible(User user) {
        if (user == null) {
            throw new ValidationException("email", "Unable to restore this account");
        }
        if (user.isBanned()) {
            logger.info("Restore blocked for banned account. userId={}", user.getId());
            throw new ValidationException("email", "Unable to restore this account");
        }
        if (user.isDeleted()) {
            user.setIsDeleted(false);
            userRepository.save(user);
            logger.info("Restored closed account. userId={}, paidEntitled={}",
                    user.getId(), paidEntitlementService.isPaidEntitled(user));
        }
        return user;
    }

    public boolean isPaidEntitled(User user) {
        return paidEntitlementService.isPaidEntitled(user);
    }
}
