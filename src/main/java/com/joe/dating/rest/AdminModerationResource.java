package com.joe.dating.rest;

import com.joe.dating.domain.report.ProfileReport;
import com.joe.dating.domain.report.ReportService;
import com.joe.dating.domain.testimonial.Testimonial;
import com.joe.dating.domain.testimonial.TestimonialService;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Owner moderation queue. Protected by MODERATION_ADMIN_TOKEN, falling
 * back to WINBACK_ADMIN_TOKEN. Disabled (403) when both are unset.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminModerationResource {

    private final ReportService reportService;
    private final TestimonialService testimonialService;
    private final UserRepository userRepository;
    private final String adminToken;

    public AdminModerationResource(ReportService reportService,
                                   TestimonialService testimonialService,
                                   UserRepository userRepository,
                                   @Value("${moderation.admin-token:${MODERATION_ADMIN_TOKEN:}}") String moderationToken,
                                   @Value("${winback.admin-token:${WINBACK_ADMIN_TOKEN:}}") String winbackToken) {
        this.reportService = reportService;
        this.testimonialService = testimonialService;
        this.userRepository = userRepository;
        this.adminToken = (moderationToken != null && !moderationToken.isEmpty()) ? moderationToken : winbackToken;
    }

    private boolean authorized(String header) {
        if (adminToken == null || adminToken.isEmpty() || header == null) {
            return false;
        }
        return MessageDigest.isEqual(adminToken.getBytes(StandardCharsets.UTF_8),
                header.getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/reports")
    public ResponseEntity<List<Map<String, Object>>> reports(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestParam(value = "status", defaultValue = "open") String status) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        List<ProfileReport> reports = reportService.list(status);
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (ProfileReport report : reports) {
            out.add(toReportDto(report));
        }
        return ResponseEntity.ok(out);
    }

    public static class ResolveRequest {
        public String action;
        public String note;
    }

    @PostMapping("/reports/{id}/resolve")
    public ResponseEntity<Map<String, Object>> resolve(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable("id") Long id,
            @RequestBody ResolveRequest request) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        ProfileReport report = reportService.resolve(id,
                request == null ? null : request.action,
                request == null ? null : request.note);
        return ResponseEntity.ok(toReportDto(report));
    }

    @GetMapping("/testimonials")
    public ResponseEntity<List<Testimonial>> testimonials(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestParam(value = "status", defaultValue = "pending") String status) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.ok(testimonialService.listByStatus(status));
    }

    public static class ReviewRequest {
        public boolean approve;
    }

    @PostMapping("/testimonials/{id}/review")
    public ResponseEntity<Testimonial> reviewTestimonial(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @PathVariable("id") Long id,
            @RequestBody ReviewRequest request) {
        if (!authorized(token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.ok(testimonialService.review(id, request != null && request.approve));
    }

    private Map<String, Object> toReportDto(ProfileReport report) {
        Map<String, Object> dto = new LinkedHashMap<String, Object>();
        dto.put("id", report.getId());
        dto.put("reason", report.getReason() == null ? null : report.getReason().getValue());
        dto.put("details", report.getDetails());
        dto.put("status", report.getStatus());
        dto.put("resolution", report.getResolution());
        dto.put("resolutionNote", report.getResolutionNote());
        dto.put("createdAt", report.getCreatedAt());
        dto.put("resolvedAt", report.getResolvedAt());
        dto.put("reporterId", report.getReporter() == null ? null : report.getReporter().getId());
        Long reportedId = report.getReported() == null ? null : report.getReported().getId();
        dto.put("reportedId", reportedId);
        if (reportedId != null) {
            User reported = userRepository.findOne(reportedId);
            if (reported != null) {
                dto.put("reportedUsername", reported.getUsername());
                dto.put("reportedDeleted", reported.isDeleted());
                dto.put("reportedBanned", reported.isBanned());
            }
        }
        return dto;
    }
}
