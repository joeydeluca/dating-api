package com.joe.dating.rest;

import com.joe.dating.captcha_verification.CaptchaService;
import com.joe.dating.common.NiceTryException;
import com.joe.dating.common.NotFoundException;
import com.joe.dating.domain.payment.Subscription;
import com.joe.dating.domain.payment.SubscriptionRepository;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.domain.user.models.EmailSubscription;
import com.joe.dating.domain.user.models.Profile;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.RateLimiter;

import javax.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Created by Joe Deluca on 11/21/2016.
 */
@RestController
@RequestMapping("/api/users")
public class UserResource {

    private UserService userService;
    private CaptchaService captchaService;
    private AuthService authService;
    private SubscriptionRepository subscriptionRepository;
    private RateLimiter rateLimiter;
    private boolean isCaptchaEnabled;

    private final int DEFAULT_PAGE_SIZE = 10;

    public UserResource(
            UserService userService,
            CaptchaService captchaService,
            AuthService authService,
            SubscriptionRepository subscriptionRepository,
            RateLimiter rateLimiter,
            @Value("${captcha.enable}") boolean isCaptchaEnabled) {
        this.userService = userService;
        this.captchaService = captchaService;
        this.authService = authService;
        this.isCaptchaEnabled = isCaptchaEnabled;
        this.subscriptionRepository = subscriptionRepository;
        this.rateLimiter = rateLimiter;
    }

    /** IDOR guard: the token must belong to the user being modified. */
    private void verifyOwnership(Long userId, String authToken) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        if (!userId.equals(authContext.getUserId())) {
            throw new NiceTryException();
        }
    }

    @GetMapping("/{id}")
    public ResponseEntity<User> findOne(
            @PathVariable("id") Long id,
            @RequestHeader(value = "authorization") String authToken) {

        AuthContext authContext = this.authService.verifyToken(authToken);
        if(!id.equals(authContext.getUserId())) {
            throw new IllegalArgumentException("Unauthorized");
        }

        User user = userService.findOne(id);
        return ResponseEntity.ok(user);
    }

    @PostMapping
    public ResponseEntity<AuthContext> create(@RequestBody User user, HttpServletRequest request) {
        rateLimiter.check("register:" + RateLimiter.clientIp(request), 5, 60 * 60 * 1000L);
        AuthContext authContext = userService.create(user.getEmail(), user.getUsername(), user.getPassword(), user.getGender(), user.getGenderSeeking(), Boolean.TRUE.equals(user.getMarketingOptIn()));
        return ResponseEntity.ok(authContext);
    }

    @PutMapping("/{id}/join-completion")
    public ResponseEntity<User> joinCompletion(
            @PathVariable("id") Long userId,
            @RequestBody User user,
            @RequestHeader(value = "authorization") String authToken,
            @RequestHeader(value = "captcha", required = false) String captcha) {

        verifyOwnership(userId, authToken);

        if (captcha != null && isCaptchaEnabled && !captchaService.verifyCaptcha(captcha)) {
            throw new RuntimeException("Captcha verification failed");
        }

        return ResponseEntity.ok(userService.completeUserJoin(userId, user));
    }

    @PutMapping("/{id}/profile")
    public ResponseEntity<User> updateProfile(
            @PathVariable("id") Long userId,
            @RequestBody Profile profile,
            @RequestHeader(value = "authorization") String authToken) {

        verifyOwnership(userId, authToken);

        return ResponseEntity.ok(userService.updateProfile(userId, profile));
    }

    @PutMapping("/{id}/email-subscription")
    public ResponseEntity<User> updateEmailSubscriptions(
            @PathVariable("id") Long userId,
            @RequestBody EmailSubscription emailSubscription,
            @RequestHeader(value = "authorization") String authToken) {

        verifyOwnership(userId, authToken);

        return ResponseEntity.ok(userService.updateEmailSubscription(userId, emailSubscription));
    }

    public static class MarketingConsentRequest {
        public boolean optedIn;
        public String source;
    }

    @PutMapping("/{id}/marketing-consent")
    public ResponseEntity<User> updateMarketingConsent(
            @PathVariable("id") Long userId,
            @RequestBody MarketingConsentRequest req,
            @RequestHeader(value = "authorization") String authToken) {
        verifyOwnership(userId, authToken);
        return ResponseEntity.ok(userService.updateMarketingConsent(userId, req.optedIn, req.source));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(
            @PathVariable("id") Long userId,
            @RequestHeader(value = "authorization") String authToken) {

        verifyOwnership(userId, authToken);

        userService.delete(userId);

        return ResponseEntity.ok().build();
    }

    @GetMapping("/{id}/profile")
    public ResponseEntity<Profile> findProfile(@PathVariable("id") Long id) {
        return ResponseEntity.ok(userService.findOne(id).getProfile());
    }

    @GetMapping("/profiles")
    public ResponseEntity<Page<RecipientProfile>> searchProfiles(
            @RequestHeader(value = "authorization") String authToken,
            @PageableDefault(size = DEFAULT_PAGE_SIZE)
            Pageable pageable,
            @RequestParam(value = "age-from", defaultValue = "18") int ageFrom,
            @RequestParam(value = "age-to", defaultValue = "65") int ageTo,
            @RequestParam(value = "country") String countryId,
            @RequestParam(value = "region", required = false) String regionId,
            @RequestParam(value = "city", required = false) String cityId


    ) {
        AuthContext context = this.authService.verifyToken(authToken);

        return ResponseEntity.ok(userService.searchProfiles(context.getUserId(), context.getGender(), context.getGenderSeeking(), pageable.getPageNumber(), pageable.getPageSize(), ageFrom, ageTo, countryId, regionId, cityId));
    }

    @GetMapping("/payment-status")
    public ResponseEntity<String> paymentStatus(
            @RequestHeader(value = "authorization") String authToken) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        User user = userService.findOne(authContext.getUserId());
        return ResponseEntity.ok(userService.isPaidEntitled(user) ? "PAID" : "FREE");
    }

    @GetMapping("/subscription")
    public ResponseEntity<Subscription> subscriptions(
            @RequestHeader(value = "authorization") String authToken) {
        AuthContext authContext = this.authService.verifyToken(authToken);

        Subscription subscription = userService.getSubscription(authContext.getUserId());
        if(subscription == null) {
            throw new NotFoundException();
        }

        return ResponseEntity.ok(subscription);
    }

}
