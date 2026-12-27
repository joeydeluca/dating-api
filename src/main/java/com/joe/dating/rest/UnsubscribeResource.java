package com.joe.dating.rest;

import com.joe.dating.domain.user.UserService;
import com.joe.dating.domain.user.models.EmailSubscription;
import com.joe.dating.email_sending.UnsubscribeTokenService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * One-click unsubscribe (RFC 8058): mail clients POST here from the
 * List-Unsubscribe header without login. Turns all three alert flags off.
 * GET shows a plain confirmation page link target (no state change on GET,
 * so link scanners/prefetch cannot unsubscribe anyone).
 */
@RestController
@RequestMapping("/api/email")
public class UnsubscribeResource {
    private final UserService userService;
    private final UnsubscribeTokenService tokens;

    public UnsubscribeResource(UserService userService, UnsubscribeTokenService tokens) {
        this.userService = userService;
        this.tokens = tokens;
    }

    @PostMapping("/unsubscribe")
    public ResponseEntity<String> unsubscribe(@RequestParam Long userId, @RequestParam String token) {
        if (!tokens.isValid(userId, token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Invalid unsubscribe link.");
        }
        EmailSubscription off = new EmailSubscription();
        off.setIsSubscribedNewMailAlert(false);
        off.setIsSubscribedNewFlirtAlert(false);
        off.setIsSubscribedFavoritedMeAlert(false);
        userService.updateEmailSubscription(userId, off);
        return ResponseEntity.ok("You have been unsubscribed from Ugly Schmucks email alerts.");
    }

    @PostMapping("/unsubscribe-lifecycle")
    public ResponseEntity<String> unsubscribeLifecycle(@RequestParam Long userId, @RequestParam String token) {
        if (!tokens.isLifecycleValid(userId, token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Invalid unsubscribe link.");
        }
        userService.updateMarketingConsent(userId, false, "unsubscribe");
        return ResponseEntity.ok("You have been unsubscribed from Ugly Schmucks news and offers.");
    }

    @GetMapping(value = "/unsubscribe-lifecycle", produces = "text/html")
    public ResponseEntity<String> confirmLifecyclePage(@RequestParam Long userId, @RequestParam String token) {
        if (!tokens.isLifecycleValid(userId, token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Invalid unsubscribe link.");
        }
        String action = "/api/email/unsubscribe-lifecycle?userId=" + userId + "&token=" + token;
        return ResponseEntity.ok("<html><body style=\"font-family:sans-serif;text-align:center;padding:40px\">"
                + "<h2>Unsubscribe from Ugly Schmucks news and offers?</h2>"
                + "<form method=\"post\" action=\"" + action + "\">"
                + "<button type=\"submit\" style=\"font-size:16px;padding:10px 24px\">Unsubscribe</button></form>"
                + "<p>Account alerts are separate and unchanged.</p></body></html>");
    }

    @GetMapping(value = "/unsubscribe", produces = "text/html")
    public ResponseEntity<String> confirmPage(@RequestParam Long userId, @RequestParam String token) {
        if (!tokens.isValid(userId, token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Invalid unsubscribe link.");
        }
        String action = "/api/email/unsubscribe?userId=" + userId + "&token=" + token;
        return ResponseEntity.ok("<html><body style=\"font-family:sans-serif;text-align:center;padding:40px\">"
                + "<h2>Unsubscribe from Ugly Schmucks email alerts?</h2>"
                + "<form method=\"post\" action=\"" + action + "\">"
                + "<button type=\"submit\" style=\"font-size:16px;padding:10px 24px\">Unsubscribe</button></form>"
                + "<p>You can re-enable alerts anytime in Settings.</p></body></html>");
    }
}
