package com.joe.dating.rest;

import com.joe.dating.common.NiceTryException;
import com.joe.dating.common.PaywallException;
import com.joe.dating.domain.entitlement.PaywallDecision;
import com.joe.dating.domain.entitlement.PaywallService;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.domain.block.BlockService;
import com.joe.dating.domain.report.ReportReason;
import com.joe.dating.domain.report.ReportService;
import com.joe.dating.domain.favorite.Favorite;
import com.joe.dating.domain.favorite.FavoriteRepository;
import com.joe.dating.domain.flirt.Flirt;
import com.joe.dating.domain.flirt.FlirtRepository;
import com.joe.dating.domain.message.Message;
import com.joe.dating.domain.message.MessageRepository;
import com.joe.dating.domain.profileview.ProfileView;
import com.joe.dating.domain.profileview.ProfileViewRepository;
import com.joe.dating.domain.recipientprofile.RecipientProfileService;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.email_sending.*;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.RateLimiter;
import freemarker.template.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Async;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Created by Joe Deluca on 11/21/2016.
 */
@RestController
@RequestMapping("/api/recipient-profile")
public class RecipientProfileResource {

    private static final Logger logger = LoggerFactory.getLogger(RecipientProfileResource.class);

    private final RecipientProfileService recipientProfileService;
    private final AuthService authService;
    private final FlirtRepository flirtRepository;
    private final FavoriteRepository favoriteRepository;
    private final UserService userService;
    private final MessageRepository messageRepository;
    private final ProfileViewRepository profileViewRepository;
    private final EmailSender emailSender;
    private final Configuration freemarkerConfiguration;
    private final BlockService blockService;
    private final ReportService reportService;
    private final RateLimiter rateLimiter;
    private final PaywallService paywallService;

    public RecipientProfileResource(RecipientProfileService recipientProfileService, AuthService authService, FlirtRepository flirtRepository, FavoriteRepository favoriteRepository, UserService userService, MessageRepository messageRepository, ProfileViewRepository profileViewRepository, EmailSender emailSender, Configuration freemarkerConfiguration, BlockService blockService, ReportService reportService, RateLimiter rateLimiter, PaywallService paywallService) {
        this.recipientProfileService = recipientProfileService;
        this.authService = authService;
        this.flirtRepository = flirtRepository;
        this.favoriteRepository = favoriteRepository;
        this.userService = userService;
        this.messageRepository = messageRepository;
        this.profileViewRepository = profileViewRepository;
        this.emailSender = emailSender;
        this.freemarkerConfiguration = freemarkerConfiguration;
        this.blockService = blockService;
        this.reportService = reportService;
        this.rateLimiter = rateLimiter;
        this.paywallService = paywallService;
    }

    /**
     * Mutual invisibility: if either party blocked the other, the
     * recipient behaves as if they do not exist (404, not 403, so the
     * response never confirms a block). Viewing your own profile is
     * unaffected.
     */
    private void assertNotBlocked(AuthContext authContext, Long recipientUserId) {
        blockService.assertNotBlocked(authContext.getUserId(), recipientUserId);
    }

    private List<ProfileEvent> filterBlocked(Long userId, List<ProfileEvent> events) {
        Set<Long> blockedIds = blockService.blockedEitherDirectionIds(userId);
        if (blockedIds.isEmpty()) {
            return events;
        }
        return events.stream()
                .filter(event -> !blockedIds.contains(event.getUserId()))
                .collect(Collectors.toList());
    }

    @GetMapping("/{recipientUserId}")
    public ResponseEntity<RecipientProfile> findOne(
            @PathVariable("recipientUserId") Long recipientUserId,
            @RequestHeader(value = "authorization") String authToken) {

        AuthContext authContext = this.authService.verifyToken(authToken);

        assertNotBlocked(authContext, recipientUserId);

        User user = userService.findOne(recipientUserId);

        doAsync(() -> {
            ProfileView profileView = new ProfileView();
            profileView.setFromUser(new User(authContext.getUserId()));
            profileView.setToUser(new User(recipientUserId));
            profileViewRepository.save(profileView);
            recipientProfileService.evictProfileViewCache(recipientUserId);
        });

        return ResponseEntity.ok(new RecipientProfile(user));
    }

    @PostMapping("/{recipientUserId}/flirt")
    public ResponseEntity<Void> create(
            @RequestHeader(value = "authorization") String authToken,
            @PathVariable("recipientUserId") Long recipientUserId
    ) {
        AuthContext authContext = this.authService.verifyToken(authToken);

        ZonedDateTime today = ZonedDateTime.of(LocalDate.now(), LocalTime.MIDNIGHT, ZoneId.systemDefault());
        ZonedDateTime yesterday = today.minusDays(1);

        logger.info("Attempting to send Flirt; fromProfileId={}, toProfileId={}", authContext.getUserId(), recipientUserId);

        assertNotBlocked(authContext, recipientUserId);

        if(flirtRepository.getFlirtsForToday(authContext.getUserId(), recipientUserId, Date.from(yesterday.toInstant())) > 0) {
            logger.info("Flirt already sent for today; fromProfileId={}, toProfileId={}", authContext.getUserId(), recipientUserId);
            return ResponseEntity.accepted().build();
        }

        User user = userService.findOne(authContext.getUserId());
        User recipientUser = userService.findOne(recipientUserId);
        Flirt flirt = new Flirt();
        flirt.setFromUser(user);
        flirt.setToUser(recipientUser);
        flirtRepository.save(flirt);

        recipientProfileService.evictFlirtsCache(recipientUser.getId());

        emailSender.sendEmail(new FlirtAlertEmail(user, recipientUser, freemarkerConfiguration));

        return ResponseEntity.accepted().build();
    }

    @PostMapping("/{recipientUserId}/favorite")
    public ResponseEntity<Void> createFavorite(
            @RequestHeader(value = "authorization") String authToken,
            @PathVariable("recipientUserId") Long recipientUserId
    ) {
        AuthContext authContext = this.authService.verifyToken(authToken);

        logger.info("Attempting to add Favorite; fromProfileId={}, toProfileId={}", authContext.getUserId(), recipientUserId);

        assertNotBlocked(authContext, recipientUserId);

        if(favoriteRepository.findByFromUserIdAndToUserId(authContext.getUserId(), recipientUserId) != null) {
            logger.info("Favorite already sent; fromProfileId={}, toProfileId={}", authContext.getUserId(), recipientUserId);
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).build();
        }

        User user = userService.findOne(authContext.getUserId());
        User recipientUser = userService.findOne(recipientUserId);
        Favorite favorite = new Favorite();
        favorite.setFromUser(user);
        favorite.setToUser(recipientUser);
        favoriteRepository.save(favorite);

        recipientProfileService.evictFavoritesCache(authContext.getUserId());
        recipientProfileService.evictFavoritesCache(recipientUserId);

        emailSender.sendEmail(new FavoriteAlertEmail(user, recipientUser, freemarkerConfiguration));

        return ResponseEntity.accepted().build();
    }

    @DeleteMapping("/{recipientUserId}/favorite")
    public ResponseEntity<Void> deleteFavorite(
            @RequestHeader(value = "authorization") String authToken,
            @PathVariable("recipientUserId") Long recipientUserId
    ) {
        AuthContext authContext = this.authService.verifyToken(authToken);

        logger.info("Attempting to delete Favorite; fromProfileId={}, toProfileId={}", authContext.getUserId(), recipientUserId);

        Favorite favorite = favoriteRepository.findByFromUserIdAndToUserId(authContext.getUserId(), recipientUserId);
        if(favorite == null) {
            logger.info("Favorite cannot be deleted because it does not exist; fromProfileId={}, toProfileId={}", authContext.getUserId(), recipientUserId);
            return ResponseEntity.accepted().build();
        }

        recipientProfileService.evictFavoritesCache(authContext.getUserId());
        recipientProfileService.evictFavoritesCache(recipientUserId);

        favoriteRepository.delete(favorite);

        return ResponseEntity.accepted().build();
    }

    @GetMapping("/messages")
    public ResponseEntity<List<Message>> getMessages(
            @RequestHeader(value = "authorization") String authToken
    ) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        List<Message> messages = recipientProfileService.getMessages(authContext.getUserId());
        Set<Long> blockedIds = blockService.blockedEitherDirectionIds(authContext.getUserId());
        if (!blockedIds.isEmpty()) {
            messages = messages.stream()
                    .filter(message -> !blockedIds.contains(message.getFromUser().getId())
                            && !blockedIds.contains(message.getToUser().getId()))
                    .collect(Collectors.toList());
        }
        return ResponseEntity.ok(messages);
    }

    @PostMapping("/{recipientUserId}/message")
    public ResponseEntity<Message> sendMessage(
            @RequestHeader(value = "authorization") String authToken,
            @PathVariable("recipientUserId") Long recipientUserId,
            @RequestBody String messageText
    ) {
        AuthContext authContext = this.authService.verifyToken(authToken);

        logger.info("Attempting to send message; fromProfileId={}, toProfileId={}", authContext.getUserId(), recipientUserId);

        assertNotBlocked(authContext, recipientUserId);

        if (recipientUserId != null && recipientUserId.equals(authContext.getUserId())) {
            throw new NiceTryException();
        }
        if (messageText == null || messageText.trim().isEmpty()) {
            // An empty intro would burn the free intro for nothing.
            throw new ValidationException("message", "Message cannot be empty");
        }

        User user = userService.findOne(authContext.getUserId());
        User recipientUser = userService.findOne(recipientUserId);

        // Phase 2 paywall. Paid status from the DB row, not the JWT
        // claim (30-day tokens are stale after purchase/lapse).
        // Free: 1 intro total + first reply per inbound conversation;
        // continuing a conversation is paid. See docs/PHASE-2.md.
        PaywallDecision decision = paywallService.checkSend(
                authContext.getUserId(), recipientUserId, userService.isPaidEntitled(user));
        if (!decision.isAllowed()) {
            logger.info("Paywall blocked send; fromProfileId={}, toProfileId={}, reason={}",
                    authContext.getUserId(), recipientUserId, decision.getReason());
            if (decision.getReason() == PaywallDecision.Reason.LEGACY_UNPAID_BLOCKED) {
                throw new NiceTryException();
            }
            throw new PaywallException(decision, recipientUserId);
        }
        logger.info("Send allowed; fromProfileId={}, toProfileId={}, reason={}",
                authContext.getUserId(), recipientUserId, decision.getReason());

        Message message = new Message();

        message.setFromUser(user);
        message.setToUser(recipientUser);
        message.setMessage(messageText);
        message.setSubject("");

        messageRepository.save(message);

        recipientProfileService.evictMessagesCache(authContext.getUserId());
        recipientProfileService.evictMessagesCache(recipientUserId);

        emailSender.sendEmail(new MessageAlertEmail(user, recipientUser, freemarkerConfiguration));

        return ResponseEntity.ok(message);
    }

    @PutMapping("/{recipientUserId}/message/read")
    public ResponseEntity<Void> markMessagesAsRead(
            @RequestHeader(value = "authorization") String authToken,
            @PathVariable("recipientUserId") Long recipientUserId) {
        AuthContext authContext = this.authService.verifyToken(authToken);

        logger.info("Attempting to mark messages as read; fromProfileId={}, toProfileId={}", authContext.getUserId(), recipientUserId);

        // Phase 2: receiving and reading messages is free. The
        // paywall is on continuing to send, not on reading what
        // someone sent you.

        List<Message> messages = messageRepository.findByFromUserIdAndToUserId(recipientUserId, authContext.getUserId());
        if(messages == null) {
            return ResponseEntity.ok().build();
        }

        List<Message> readMessages = new ArrayList<>();
        messages.stream().filter((message -> message.getReadDate() == null)).forEach(message -> {
            message.setReadDate(new Date());
            readMessages.add(message);
            messageRepository.save(readMessages);
            recipientProfileService.evictMessagesCache(authContext.getUserId());
            recipientProfileService.evictMessagesCache(recipientUserId);
            recipientProfileService.getMessages(authContext.getUserId()); // fill cache
            logger.info("Marking message as read; fromProfileId={}, toProfileId={}, messageId={}", authContext.getUserId(), recipientUserId, message.getId());
        });

        return ResponseEntity.ok().build();
    }

    /**
     * Account-level entitlement so the client can show free-intro
     * state before the member composes anything.
     */
    @GetMapping("/entitlement")
    public ResponseEntity<EntitlementDto> entitlement(
            @RequestHeader(value = "authorization") String authToken) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        User user = userService.findOne(authContext.getUserId());
        return ResponseEntity.ok(EntitlementDto.account(userService.isPaidEntitled(user), paywallService.isEnabled(),
                paywallService.getFreeIntroLimit(), paywallService.freeIntrosUsed(authContext.getUserId())));
    }

    /**
     * Per-recipient entitlement: can this member send to this person
     * right now, and if not, which paywall reason applies? Lets the
     * client render "Continue conversation with X" up front.
     */
    @GetMapping("/{recipientUserId}/entitlement")
    public ResponseEntity<EntitlementDto> entitlementForRecipient(
            @RequestHeader(value = "authorization") String authToken,
            @PathVariable("recipientUserId") Long recipientUserId) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        assertNotBlocked(authContext, recipientUserId);
        User user = userService.findOne(authContext.getUserId());
        boolean paid = userService.isPaidEntitled(user);
        PaywallDecision decision = paywallService.checkSend(
                authContext.getUserId(), recipientUserId, paid);
        return ResponseEntity.ok(EntitlementDto.forRecipient(
                paid, paywallService.isEnabled(), recipientUserId, decision));
    }

    @GetMapping("/favorites")
    public ResponseEntity<FavoritesDto> getFavorites(
            @RequestHeader(value = "authorization") String authToken
    ) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        FavoritesDto favorites = recipientProfileService.getFavorites(authContext.getUserId());
        favorites.setMyFavorites(filterBlocked(authContext.getUserId(), favorites.getMyFavorites()));
        favorites.setFavoritedMe(filterBlocked(authContext.getUserId(), favorites.getFavoritedMe()));
        return ResponseEntity.ok(favorites);
    }

    @GetMapping("/flirts")
    public ResponseEntity<List<ProfileEvent>> getFlirts(
            @RequestHeader(value = "authorization") String authToken
    ) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        return ResponseEntity.ok(filterBlocked(authContext.getUserId(),
                recipientProfileService.getFlirts(authContext.getUserId())));
    }

    @GetMapping("/profile-views")
    public ResponseEntity<List<ProfileEvent>> getProfileViews(
            @RequestHeader(value = "authorization") String authToken
    ) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        return ResponseEntity.ok(filterBlocked(authContext.getUserId(),
                recipientProfileService.getProfileViews(authContext.getUserId())));
    }

    /**
     * Report with a reason. Stores the report and sends the support
     * email. 201 for a new report; 200 with duplicate=true when the
     * same reporter already reported this user for the same reason in
     * the last 24 hours (no second row/email). Reporting is allowed
     * even if either party has blocked the other.
     */
    @PostMapping("/{recipientUserId}/report-profile")
    public ResponseEntity<ReportProfileResponse> reportProfile(
            @RequestHeader(value = "authorization") String authToken,
            @PathVariable("recipientUserId") Long recipientUserId,
            @RequestBody(required = false) ReportProfileRequest request
    ) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        rateLimiter.check("report:" + authContext.getUserId(), 10, 60 * 60 * 1000L);

        logger.info("Report profile; fromProfileId={}, toProfileId={}, reason={}",
                authContext.getUserId(), recipientUserId,
                request == null ? null : request.getReason());

        ReportService.ReportResult result = reportService.report(
                authContext.getUserId(), recipientUserId,
                request == null ? null : request.getReason(),
                request == null ? null : request.getDetails());

        return ResponseEntity
                .status(result.isDuplicate() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(new ReportProfileResponse(result.getReport(), result.isDuplicate()));
    }

    /**
     * Legacy report endpoint used by the client currently in prod.
     * Kept working: stores a reason=other report (deduped like POST)
     * and sends the same support email as before.
     */
    @GetMapping("/{recipientUserId}/report-profile")
    public ResponseEntity<Void> reportProfileLegacy(
            @RequestHeader(value = "authorization") String authToken,
            @PathVariable("recipientUserId") Long recipientUserId
    ) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        rateLimiter.check("report:" + authContext.getUserId(), 10, 60 * 60 * 1000L);

        logger.info("Report profile (legacy GET); fromProfileId={}, toProfileId={}", authContext.getUserId(), recipientUserId);

        reportService.report(authContext.getUserId(), recipientUserId,
                ReportReason.OTHER, "Reported via legacy report-profile endpoint");

        return ResponseEntity.accepted().build();
    }

    @Async
    private void doAsync(Runnable f) {
        f.run();
    }



}
