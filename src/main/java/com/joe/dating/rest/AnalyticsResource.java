package com.joe.dating.rest;

import com.joe.dating.domain.analytics.GaPurchaseTracker;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Stores signup attribution + latest paywall trigger server-side so the
 * IPN-driven GA purchase event can carry source/trigger even when the
 * buyer never returns to the site after PayPal.
 */
@RestController
@RequestMapping("/api/analytics")
public class AnalyticsResource {
    private final AuthService authService;
    private final GaPurchaseTracker gaTracker;

    public AnalyticsResource(AuthService authService, GaPurchaseTracker gaTracker) {
        this.authService = authService;
        this.gaTracker = gaTracker;
    }

    @PostMapping("/attribution")
    public ResponseEntity<Void> attribution(@RequestHeader(value = "authorization") String authToken,
                                            @RequestBody(required = false) Map<String, String> body) {
        AuthContext ctx = authService.verifyToken(authToken);
        if (body != null) {
            gaTracker.recordAttribution(ctx.getUserId(), body);
        }
        return ResponseEntity.ok().build();
    }
}
