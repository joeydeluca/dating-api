package com.joe.dating.rest;

import com.joe.dating.domain.testimonial.Testimonial;
import com.joe.dating.domain.testimonial.TestimonialService;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.RateLimiter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/testimonials")
public class TestimonialResource {

    private final TestimonialService testimonialService;
    private final AuthService authService;
    private final RateLimiter rateLimiter;

    public TestimonialResource(TestimonialService testimonialService, AuthService authService, RateLimiter rateLimiter) {
        this.testimonialService = testimonialService;
        this.authService = authService;
        this.rateLimiter = rateLimiter;
    }

    public static class SubmitRequest {
        public String displayName;
        public String body;
        public boolean consent;
    }

    @PostMapping
    public ResponseEntity<Testimonial> submit(
            @RequestHeader("authorization") String authToken,
            @RequestBody SubmitRequest request) {
        AuthContext auth = authService.verifyToken(authToken);
        rateLimiter.check("testimonial:" + auth.getUserId(), 3, 24 * 60 * 60 * 1000L);
        Testimonial saved = testimonialService.submit(
                auth.getUserId(),
                request == null ? null : request.displayName,
                request == null ? null : request.body,
                request != null && request.consent);
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }
}
