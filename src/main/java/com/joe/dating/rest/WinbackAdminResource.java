package com.joe.dating.rest;

import com.joe.dating.domain.lifecycle.LifecycleService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * Admin counts/dry-run for win-back + lifecycle. Counts only, sends
 * nothing. Protected by WINBACK_ADMIN_TOKEN header (X-Admin-Token);
 * disabled (403) when the env token is unset.
 */
@RestController
@RequestMapping("/api/admin/winback")
public class WinbackAdminResource {
    private final LifecycleService lifecycle;
    private final String adminToken;

    public WinbackAdminResource(LifecycleService lifecycle,
            @Value("${winback.admin-token:${WINBACK_ADMIN_TOKEN:}}") String adminToken) {
        this.lifecycle = lifecycle;
        this.adminToken = adminToken;
    }

    private boolean authorized(String header) {
        if (adminToken == null || adminToken.isEmpty() || header == null) return false;
        return MessageDigest.isEqual(adminToken.getBytes(StandardCharsets.UTF_8),
                header.getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/counts")
    public ResponseEntity<Map<String, Object>> counts(
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        if (!authorized(token)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        return ResponseEntity.ok(lifecycle.counts());
    }

    @PostMapping("/dry-run")
    public ResponseEntity<Map<String, Object>> dryRun(
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        if (!authorized(token)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        return ResponseEntity.ok(lifecycle.dryRun());
    }
}
