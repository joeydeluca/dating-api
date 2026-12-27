package com.joe.dating.rest;

import com.joe.dating.common.NotFoundException;
import com.joe.dating.domain.passwordreset.PasswordResetRequest;
import com.joe.dating.domain.passwordreset.PasswordResetRequestRepository;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.email_sending.EmailSender;
import com.joe.dating.email_sending.PasswordResetEmail;
import com.joe.dating.email_sending.SupportEmail;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.PasswordService;
import com.joe.dating.security.RateLimiter;

import javax.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.util.Date;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/support")
public class SupportResource {
    private static final Logger logger = LoggerFactory.getLogger(SupportResource.class);

    private final EmailSender emailSender;
    private final AuthService authService;
    private final UserRepository userRepository;
    private final PasswordResetRequestRepository passwordResetRequestRepository;
    private final PasswordService passwordService;
    private final RateLimiter rateLimiter;

    /** Reset links expire 1 hour after request (requested_date already stored; no schema change). */
    static final long RESET_TOKEN_TTL_MILLIS = 60 * 60 * 1000L;

    public SupportResource(EmailSender emailSender, AuthService authService, UserRepository userRepository, PasswordResetRequestRepository passwordResetRequestRepository, PasswordService passwordService, RateLimiter rateLimiter) {
        this.emailSender = emailSender;
        this.authService = authService;
        this.userRepository = userRepository;
        this.passwordResetRequestRepository = passwordResetRequestRepository;
        this.passwordService = passwordService;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("contact")
    public void contact(@RequestBody ContactDto contactDto,
                        @RequestHeader(value = "authorization", required = false) String authToken) {
        if(authToken != null) {
            AuthContext authContext = this.authService.verifyToken(authToken);
            contactDto.setUserId(authContext.getUserId());
        }

        emailSender.sendEmail(new SupportEmail(contactDto));
    }

    @PostMapping("password-reset")
    public void sendPasswordResetLink(@RequestBody String email, HttpServletRequest request) {
        String ip = RateLimiter.clientIp(request);
        // 3 reset emails / hour per IP+email, 10 / hour per IP
        rateLimiter.check("pwreset:" + ip + ":" + String.valueOf(email).trim().toLowerCase(), 3, 60 * 60 * 1000L);
        rateLimiter.check("pwreset-ip:" + ip, 10, 60 * 60 * 1000L);
        logger.info("Initiating password reset workflow. email=" + email);
        String requestId = UUID.randomUUID().toString();

        Optional<User> user = userRepository.findByEmail(email).stream().findFirst();
        if(!user.isPresent()) {
            logger.info("Email does not exist.");
            return;
        }
        if(user.get().isBanned()) {
            logger.info("Password reset skipped for banned account.");
            return;
        }

        PasswordResetRequest passwordResetRequest = new PasswordResetRequest();
        passwordResetRequest.setEmail(email);
        passwordResetRequest.setUserId(user.get().getId());
        passwordResetRequest.setRequestId(requestId);
        passwordResetRequest.setRequestedDate(new Date());
        passwordResetRequestRepository.save(passwordResetRequest);

        emailSender.sendEmail(new PasswordResetEmail(requestId, email));
    }

    @PutMapping("password-reset")
    public void sendPasswordResetLink(@RequestBody PasswordReset passwordReset, HttpServletRequest request) {
        rateLimiter.check("pwreset-submit:" + RateLimiter.clientIp(request), 10, 60 * 60 * 1000L);
        logger.info("Processing password reset link. requestId=" + passwordReset.requestId);
        PasswordResetRequest passwordResetRequest = passwordResetRequestRepository.findOne(passwordReset.requestId);
        if(passwordResetRequest == null || passwordResetRequest.getResetCompletedDate() != null) {
            throw new RuntimeException("Invalid request id");
        }
        Date requestedDate = passwordResetRequest.getRequestedDate();
        if(requestedDate == null || System.currentTimeMillis() - requestedDate.getTime() > RESET_TOKEN_TTL_MILLIS) {
            throw new RuntimeException("Password reset link expired");
        }

        User user = userRepository.findOne(passwordResetRequest.getUserId());
        if(user == null) {
            throw new NotFoundException();
        }
        if(user.isBanned()) {
            throw new RuntimeException("Invalid request id");
        }

        user.setPassword(passwordService.encode(passwordReset.password));
        if(user.isDeleted()) {
            user.setIsDeleted(false);
            logger.info("Restored closed account after verified password reset. userId={}", user.getId());
        }
        userRepository.save(user);

        passwordResetRequest.setResetCompletedDate(new Date());
        passwordResetRequestRepository.save(passwordResetRequest);

        logger.info("Password successfully reset. email=" + user.getEmail());
    }

    @PostMapping("log")
    public void log(@RequestBody String message, @RequestHeader(value = "authorization", required = false) String authToken) {
        AuthContext authContext = this.authService.verifyToken(authToken);

        logger.info("APP_LOG: user_id=" + authContext.getUserId() + "; " + message);
    }

    static class PasswordReset {
        public String requestId;
        public String password;
    }
}
