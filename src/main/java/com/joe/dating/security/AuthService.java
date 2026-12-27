package com.joe.dating.security;

import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.joe.dating.domain.entitlement.PaidEntitlementService;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.domain.user.models.Gender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class AuthService {

    private final Logger logger = LoggerFactory.getLogger(AuthService.class);
    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final PasswordService passwordService;
    private final PaidEntitlementService paidEntitlementService;
    private final com.joe.dating.domain.user.AccountReturnService accountReturnService;

    public AuthService(JwtService jwtService, UserRepository userRepository, PasswordService passwordService,
                       PaidEntitlementService paidEntitlementService,
                       com.joe.dating.domain.user.AccountReturnService accountReturnService) {
        this.jwtService = jwtService;
        this.userRepository = userRepository;
        this.passwordService = passwordService;
        this.paidEntitlementService = paidEntitlementService;
        this.accountReturnService = accountReturnService;
    }

    public AuthContext createAuthContext(String email, String rawPassword) {
        User user = userRepository.findByEmail(email).stream().findFirst().orElse(null);
        if(user == null || !passwordService.matches(rawPassword, user.getPassword())) {
            logger.info("Login failure. email={}", email);
            throw new InvalidLoginException("Invalid login");
        }
        if(passwordService.needsUpgrade(user.getPassword())) {
            // Legacy MD5 hash: transparently upgrade to bcrypt on login.
            user.setPassword(passwordService.encode(rawPassword));
            userRepository.save(user);
            logger.info("Upgraded legacy password hash to bcrypt. userId={}", user.getId());
        }
        if(user.isBanned()) {
            logger.info("Attempted login to banned account. email={}", email);
            throw new InvalidLoginException("Invalid login");
        }
        if(user.isDeleted()) {
            logger.info("Restoring closed account after password proof. userId={}", user.getId());
            accountReturnService.restoreIfEligible(user);
        }

        return createAuthContext(
                user.getId(),
                // Entitlement, not the raw flag: an expired period
                // must not mint a fresh 30-day paid JWT claim.
                paidEntitlementService.isPaidEntitled(user),
                user.getUsername(),
                user.getCompletionStatus(),
                user.getSiteId(),
                user.getGender(),
                user.getGenderSeeking()
        );

    }

    public AuthContext createAuthContext(Long userId,
                                         boolean isPaid,
                                         String username,
                                         int completionStatus,
                                         int siteId,
                                         Gender gender,
                                         Gender genderSeeking) {

        String token = jwtService.createJwt(
                userId,
                username,
                isPaid,
                completionStatus,
                siteId,
                gender,
                genderSeeking);

        AuthContext authContext = new AuthContext();

        authContext.setToken(token);
        authContext.setUsername(username);
        authContext.setUserId(userId);
        authContext.setPaid(isPaid);
        authContext.setCompletionStatus(completionStatus);
        authContext.setGender(gender);
        authContext.setGenderSeeking(genderSeeking);
        authContext.setSiteId(siteId);

        return authContext;
    }

    public AuthContext verifyToken(String token) {
        DecodedJWT jwt = jwtService.verifyJwt(token);

        AuthContext authContext = new AuthContext();
        authContext.setUserId(Long.parseLong(jwt.getSubject()));
        if (
                jwt.getSubject() == null || jwt.getSubject().length() == 0 ||
                        jwt.getClaim("isPaid").isNull() ||
                        jwt.getClaim("completionStatus").isNull() ||
                        jwt.getClaim("gender").isNull() ||
                        jwt.getClaim("genderSeeking").isNull() ||
                        jwt.getClaim("siteId").isNull()
                ) {
            throw new JWTVerificationException("JWT is missing claims");
        }

        authContext.setUserId(Long.parseLong(jwt.getSubject()));
        authContext.setCompletionStatus(jwt.getClaim("completionStatus").asInt());
        authContext.setSiteId(jwt.getClaim("siteId").asInt());
        authContext.setGender(Gender.valueOf(jwt.getClaim("gender").asString()));
        authContext.setGenderSeeking(Gender.valueOf(jwt.getClaim("genderSeeking").asString()));
        authContext.setPaid(jwt.getClaim("isPaid").asBoolean());
        authContext.setUsername(jwt.getClaim("username").asString());

        return authContext;
    }
}
