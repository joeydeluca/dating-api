package com.joe.dating.domain.user;

import com.joe.dating.domain.entitlement.PaidEntitlementService;
import com.joe.dating.domain.payment.Subscription;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.user.models.CompletionStatus;
import com.joe.dating.domain.user.models.EmailSubscription;
import com.joe.dating.domain.user.models.Gender;
import com.joe.dating.domain.user.models.Profile;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.email_verification.EmailVerificationService;
import com.joe.dating.rest.RecipientProfile;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.PasswordService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.domain.Specifications;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;

import static com.joe.dating.config.CacheConfig.PROFILE_SEARCH_CACHE;
import static com.joe.dating.config.CacheConfig.USER_BY_ID_CACHE;

/**
 * Created by Joe Deluca on 11/21/2016.
 */
@Component
public class UserService {

    private final Logger logger = LoggerFactory.getLogger(UserService.class);

    private UserRepository userRepository;
    private EmailVerificationService emailVerificationService;
    private AuthService authService;
    private PasswordService passwordService;
    private final SubscriptionRepository subscriptionRepository;
    private final PaidEntitlementService paidEntitlementService;
    private final AccountReturnService accountReturnService;
    private boolean enableEmailVerification;

    public UserService(
            UserRepository userRepository,
            EmailVerificationService emailVerificationService,
            AuthService authService,
            PasswordService passwordService,
            SubscriptionRepository subscriptionRepository,
            PaidEntitlementService paidEntitlementService,
            AccountReturnService accountReturnService,
            @Value("${email.validation.enable}") boolean enableEmailVerification
    ) {
        this.userRepository = userRepository;
        this.emailVerificationService = emailVerificationService;
        this.authService = authService;
        this.passwordService = passwordService;
        this.enableEmailVerification = enableEmailVerification;
        this.subscriptionRepository = subscriptionRepository;
        this.paidEntitlementService = paidEntitlementService;
        this.accountReturnService = accountReturnService;
    }

    @Cacheable(cacheNames = USER_BY_ID_CACHE, key = "#id")
    public User findOne(Long id) {
        User user = userRepository.findOne(id);
        if(user == null || user.isDeleted() || user.isBanned()) {
            throw new IllegalArgumentException("User id does not exist");
        }
        return user;
    }

    public AuthContext create(String email, String username, String password, Gender gender, Gender genderSeeking) {
        return create(email, username, password, gender, genderSeeking, false);
    }

    public AuthContext create(String email, String username, String password, Gender gender, Gender genderSeeking, boolean marketingOptIn) {
        User existingByEmail = accountReturnService.findByEmail(email);
        if(existingByEmail != null) {
            accountReturnService.rejectExistingEmail(existingByEmail);
        }
        if(userRepository.findByUsername(username).size() > 0) {
            throw new ValidationException("username", "Username must be unique");
        }
        if (enableEmailVerification && !emailVerificationService.verify(email)) {
            throw new ValidationException("email", "Cannot send to the email provided");
        }

        User user = new User();
        // True when the deliverability check above ran and passed (prod:
        // email.validation.enable=true, and failing it blocks joining --
        // historically every member is verified; migration backfills
        // existing rows). If validation is disabled in some environment
        // this stays false so the badge is never shown on an unchecked
        // address there.
        user.setEmailVerified(enableEmailVerification);
        user.setEmail(email);
        user.setUsername(username);
        user.setPassword(passwordService.encode(password));
        user.setGender(gender);
        user.setGenderSeeking(genderSeeking);
        user.setCompletionStatus(CompletionStatus.INCOMPLETE);
        if (marketingOptIn) {
            user.setMarketingConsentStatus("opted_in");
            user.setMarketingConsentAt(new java.util.Date());
            user.setMarketingConsentSource("signup");
            user.setMarketingConsentWording("v1-2026-12");
        } else {
            user.setMarketingConsentStatus("none");
        }

        User createdUser = userRepository.save(user);

        return authService.createAuthContext(
                createdUser.getId(),
                createdUser.isPaid(),
                createdUser.getUsername(),
                createdUser.getCompletionStatus(),
                createdUser.getSiteId(),
                createdUser.getGender(),
                createdUser.getGenderSeeking()
                );
    }

    /**
     * Completes onboarding. A basics-only payload is enough to become
     * COMPLETE (and therefore searchable): birthDate (18+), country /
     * region / city, and terms acceptance when the client sends it.
     * Optional profile fields (ethnicity, bodyType, smoke,
     * childrenStatus, aboutMe, ...) may be null or absent. The existing
     * full payload keeps working unchanged. Captcha is checked by the
     * resource layer, as before.
     */
    @Caching(evict = {
            @CacheEvict(cacheNames = USER_BY_ID_CACHE, key = "#userId"),
            // A newly COMPLETE profile must show up in search immediately,
            // not after the 2-day search-cache expiry.
            @CacheEvict(cacheNames = PROFILE_SEARCH_CACHE, allEntries = true)
    })
    public User completeUserJoin(Long userId, User joinUser) {
        if (joinUser == null) {
            throw new ValidationException("user", "Join details are required");
        }
        validateBirthDate(joinUser.getBirthDate());
        // Old clients do not send agreeToTerms (terms were form-only);
        // when it is sent it must be true.
        if (joinUser.getAgreeToTerms() != null && !joinUser.getAgreeToTerms()) {
            throw new ValidationException("agreeToTerms", "You must agree to the terms");
        }
        Profile profile = joinUser.getProfile();
        validateBasicsLocation(profile);
        validateProfileTextLengths(profile);

        User existingUser = findOne(userId);
        preservePhotoState(existingUser.getProfile(), profile);
        existingUser.setProfile(profile);
        existingUser.setBirthDate(joinUser.getBirthDate());
        existingUser.setCompletionStatus(CompletionStatus.COMPLETE);
        return userRepository.save(existingUser);
    }

    @CacheEvict(cacheNames = USER_BY_ID_CACHE, key = "#userId")
    public User updateProfile(Long userId, Profile profile) {
        validateProfileTextLengths(profile);
        User existingUser = findOne(userId);
        preservePhotoState(existingUser.getProfile(), profile);
        existingUser.setProfile(profile);
        return userRepository.save(existingUser);
    }

    /** 18+ enforced server-side; future and implausible dates rejected. */
    static void validateBirthDate(LocalDate birthDate) {
        if (birthDate == null) {
            throw new ValidationException("birthDate", "Date of birth is required");
        }
        LocalDate today = LocalDate.now();
        if (birthDate.isAfter(today)) {
            throw new ValidationException("birthDate", "Date of birth cannot be in the future");
        }
        int age = Period.between(birthDate, today).getYears();
        if (age < 18) {
            throw new ValidationException("birthDate", "You must be 18 or older to join");
        }
        if (age > 120) {
            throw new ValidationException("birthDate", "Date of birth is not valid");
        }
    }

    private static void validateBasicsLocation(Profile profile) {
        if (profile == null
                || profile.getCountry() == null || isBlank(profile.getCountry().getCountryId())
                || profile.getRegion() == null || isBlank(profile.getRegion().getRegionId())
                || profile.getCity() == null || isBlank(profile.getCity().getCityId())) {
            throw new ValidationException("profile", "Country, region and city are required");
        }
    }

    /**
     * aboutMe / partnerDescription / perfectDate are varchar(4000).
     * Personality-prompt answers are stored as structured text inside
     * aboutMe, so they share this limit; reject over-length text with a
     * clear 400 instead of a database truncation error.
     */
    static void validateProfileTextLengths(Profile profile) {
        if (profile == null) {
            return;
        }
        checkLength("aboutMe", profile.getAboutMe());
        checkLength("partnerDescription", profile.getPartnerDescription());
        checkLength("perfectDate", profile.getPerfectDate());
    }

    private static void checkLength(String field, String value) {
        if (value != null && value.length() > 4000) {
            throw new ValidationException(field, field + " must be at most 4000 characters");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /**
     * Replacing the embedded profile must not wipe photo state the
     * client did not send (e.g. re-running join-completion after a
     * photo upload, or a basics-only payload with no photo fields).
     */
    private static void preservePhotoState(Profile existing, Profile incoming) {
        if (existing == null || incoming == null) {
            return;
        }
        if (existing.getHasProfilePhoto()) {
            incoming.setHasProfilePhoto(true);
        }
        if (incoming.getPhotos() == null) {
            incoming.setPhotos(existing.getPhotos());
        }
    }

    @CacheEvict(cacheNames = USER_BY_ID_CACHE, key = "#userId")
    public User updateEmailSubscription(Long userId, EmailSubscription emailSubscription) {
        User existingUser = findOne(userId);
        existingUser.setEmailSubscription(emailSubscription);
        return userRepository.save(existingUser);
    }

    @CacheEvict(cacheNames = USER_BY_ID_CACHE, key = "#userId")
    public User updateMarketingConsent(Long userId, boolean optedIn, String source) {
        User existingUser = findOne(userId);
        existingUser.setMarketingConsentStatus(optedIn ? "opted_in" : "opted_out");
        existingUser.setMarketingConsentAt(new java.util.Date());
        existingUser.setMarketingConsentSource(source == null ? "settings" : source);
        existingUser.setMarketingConsentWording("v1-2026-12");
        return userRepository.save(existingUser);
    }

    @CacheEvict(cacheNames = USER_BY_ID_CACHE, key = "#userId")
    public void delete(Long userId) {
        logger.info("Deleting user {}", userId);
        User user = findOne(userId);
        user.setIsDeleted(true);
        userRepository.save(user);
    }

    @Cacheable(PROFILE_SEARCH_CACHE)
    public Page<RecipientProfile> searchProfiles(Long searcherId, Gender gender, Gender genderSeeking, int pageNumber, int pageSize, int ageFrom, int ageTo, String countryId, String regionId, String cityId) {
        List<Specification<User>> specifications = new ArrayList<>();
        specifications.add(UserSpecification.hasCommonFields());
        if (searcherId != null) {
            // Mutual invisibility for blocks, in both directions.
            specifications.add(UserSpecification.notBlockedEitherDirection(searcherId));
        }
        specifications.add(UserSpecification.ageFrom(ageFrom));
        specifications.add(UserSpecification.ageTo(ageTo));
        specifications.add(UserSpecification.gender(genderSeeking.name()));
        specifications.add(UserSpecification.genderSeeking(gender.name()));

        if(countryId != null && countryId.length() > 0) {
            specifications.add(UserSpecification.hasCountry(countryId));
        }

        if(regionId != null && regionId.length() > 0) {
            specifications.add(UserSpecification.hasRegion(regionId));
        }

        if(cityId != null && cityId.length() > 0) {
            specifications.add(UserSpecification.hasCity(cityId));
        }

        Specification<User> result = specifications.get(0);
        for (int i = 1; i < specifications.size(); i++) {
            result = Specifications.where(result).and(specifications.get(i));
        }

        final PageRequest page = new PageRequest(
                pageNumber,
                pageSize,
                new Sort(
                    new Sort.Order(Sort.Direction.DESC, "isPaid"),
                    new Sort.Order(Sort.Direction.DESC, "profile.hasProfilePhoto"),
                    new Sort.Order(Sort.Direction.DESC, "createdDate")
                )
        );

        return ((Page<User>)userRepository.findAll(result, page)).map(user -> new RecipientProfile(user));
    }

    @CacheEvict(cacheNames = USER_BY_ID_CACHE, key = "#user.id")
    public User save(User user) {
        return userRepository.save(user);
    }

    /**
     * Paid right now: is_paid flag AND subscription period (plus
     * grace) not expired. See PaidEntitlementService. Every
     * entitlement decision must use this, never user.isPaid() alone
     * (a cancelled member keeps is_paid='Y' until period end, and
     * the flag alone would then keep them paid forever).
     */
    public boolean isPaidEntitled(User user) {
        return paidEntitlementService.isPaidEntitled(user);
    }

    public Subscription getSubscription(Long userId) {
        List<Subscription> subscription = subscriptionRepository.findByUserId(userId);
        if(subscription == null || subscription.size() == 0) {
            return null;
        }

        return subscription.get(subscription.size()-1);
    }

}
