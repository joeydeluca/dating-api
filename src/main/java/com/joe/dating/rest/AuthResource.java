package com.joe.dating.rest;

import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.RateLimiter;

import javax.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Created by Joe Deluca on 11/21/2016.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthResource {

    private final AuthService authService;
    private final UserService userService;
    private final RateLimiter rateLimiter;

    public AuthResource(AuthService authService, UserService userService, RateLimiter rateLimiter) {
        this.authService = authService;
        this.userService = userService;
        this.rateLimiter = rateLimiter;
    }

    public AuthService getAuthService() {
        return authService;
    }

    @PostMapping
    public ResponseEntity<AuthContext> create(@RequestBody AuthDto authDto, HttpServletRequest request) {
        String ip = RateLimiter.clientIp(request);
        // 10 attempts / 15 min per IP+email, 30 / 15 min per IP
        rateLimiter.check("login:" + ip + ":" + String.valueOf(authDto.getEmail()).toLowerCase(), 10, 15 * 60 * 1000L);
        rateLimiter.check("login-ip:" + ip, 30, 15 * 60 * 1000L);
        return ResponseEntity.ok(
                authService.createAuthContext(authDto.getEmail(), authDto.getPassword())
        );
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthContext> update(@RequestHeader(value = "authorization") String authToken) {

        AuthContext authContext = this.authService.verifyToken(authToken);

        User user = userService.findOne(authContext.getUserId());

        return ResponseEntity.ok(
                authService.createAuthContext(
                        user.getId(),
                        userService.isPaidEntitled(user),
                        user.getUsername(),
                        user.getCompletionStatus(),
                        user.getSiteId(),
                        user.getGender(),
                        user.getGenderSeeking()
                )
        );
    }

}
