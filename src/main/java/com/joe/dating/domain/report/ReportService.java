package com.joe.dating.domain.report;

import com.joe.dating.common.NotFoundException;
import com.joe.dating.config.CacheConfig;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.email_sending.EmailSender;
import com.joe.dating.email_sending.SupportEmail;
import com.joe.dating.rest.ContactDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.List;

/**
 * Stores profile reports and keeps the existing support-email alert.
 * A repeat report from the same reporter about the same user with the
 * same reason within 24 hours is treated as a duplicate: the original
 * row is returned and no second row or email is created.
 */
@Component
public class ReportService {

    private static final Logger logger = LoggerFactory.getLogger(ReportService.class);
    static final long DUPLICATE_WINDOW_MILLIS = 24L * 60 * 60 * 1000;
    public static final int MAX_DETAILS_LENGTH = 1000;

    private final ProfileReportRepository reportRepository;
    private final UserRepository userRepository;
    private final EmailSender emailSender;

    public ReportService(ProfileReportRepository reportRepository, UserRepository userRepository,
                         EmailSender emailSender) {
        this.reportRepository = reportRepository;
        this.userRepository = userRepository;
        this.emailSender = emailSender;
    }

    public static class ReportResult {
        private final ProfileReport report;
        private final boolean duplicate;

        public ReportResult(ProfileReport report, boolean duplicate) {
            this.report = report;
            this.duplicate = duplicate;
        }

        public ProfileReport getReport() {
            return report;
        }

        public boolean isDuplicate() {
            return duplicate;
        }
    }

    @Transactional
    public ReportResult report(Long reporterId, Long reportedId, ReportReason reason, String details) {
        if (reportedId == null) {
            throw new ValidationException("reportedUserId", "reportedUserId is required");
        }
        if (reportedId.equals(reporterId)) {
            throw new ValidationException("reportedUserId", "You cannot report yourself");
        }
        if (reason == null) {
            throw new ValidationException("reason",
                    "reason is required (fake_scam, harassment, inappropriate_photo, underage, other)");
        }
        String trimmedDetails = details == null ? null : details.trim();
        if (trimmedDetails != null && trimmedDetails.length() > MAX_DETAILS_LENGTH) {
            throw new ValidationException("details",
                    "details must be at most " + MAX_DETAILS_LENGTH + " characters");
        }
        if (trimmedDetails != null && trimmedDetails.isEmpty()) {
            trimmedDetails = null;
        }

        User reported = userRepository.findOne(reportedId);
        if (reported == null || reported.isDeleted()) {
            throw new NotFoundException();
        }

        Date since = new Date(System.currentTimeMillis() - DUPLICATE_WINDOW_MILLIS);
        List<ProfileReport> recent = reportRepository.findRecentDuplicate(
                reporterId, reportedId, reason.getValue(), since);
        if (recent != null && !recent.isEmpty()) {
            logger.info("Duplicate profile report ignored; reporterId={}, reportedId={}, reason={}",
                    reporterId, reportedId, reason.getValue());
            return new ReportResult(recent.get(0), true);
        }

        ProfileReport report = new ProfileReport();
        report.setReporter(new User(reporterId));
        report.setReported(reported);
        report.setReason(reason);
        report.setDetails(trimmedDetails);
        ProfileReport saved = reportRepository.save(report);

        logger.info("Profile reported; reporterId={}, reportedId={}, reason={}, urgent={}",
                reporterId, reportedId, reason.getValue(), reason.isUrgent());

        ContactDto contactDto = new ContactDto();
        contactDto.setUserId(reportedId);
        contactDto.setMessage((reason.isUrgent() ? "URGENT profile report: " : "Profile report: ")
                + "User " + reporterId + " reported a bad profile: " + reportedId
                + " (reason: " + reason.getValue() + ")"
                + (trimmedDetails == null ? "" : " Details: " + trimmedDetails));
        emailSender.sendEmail(new SupportEmail(contactDto));

        return new ReportResult(saved, false);
    }

    public List<ProfileReport> list(String status) {
        if (status == null || status.trim().isEmpty() || "all".equalsIgnoreCase(status)) {
            return reportRepository.findAllByOrderByCreatedAtDesc();
        }
        return reportRepository.findByStatusOrderByCreatedAtDesc(status.trim().toLowerCase());
    }

    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.USER_BY_ID_CACHE, CacheConfig.PROFILE_SEARCH_CACHE}, allEntries = true)
    public ProfileReport resolve(Long reportId, String action, String note) {
        if (reportId == null) {
            throw new ValidationException("id", "report id is required");
        }
        ProfileReport report = reportRepository.findOne(reportId);
        if (report == null) {
            throw new NotFoundException();
        }
        String normalized = action == null ? "" : action.trim().toLowerCase();
        if (!"dismiss".equals(normalized) && !"delete".equals(normalized) && !"ban".equals(normalized)) {
            throw new ValidationException("action", "action must be dismiss, delete, or ban");
        }
        String trimmedNote = note == null ? null : note.trim();
        if (trimmedNote != null && trimmedNote.length() > 500) {
            throw new ValidationException("note", "note must be at most 500 characters");
        }

        User reported = report.getReported() == null ? null : userRepository.findOne(report.getReported().getId());
        if (reported != null && ("delete".equals(normalized) || "ban".equals(normalized))) {
            reported.setIsDeleted(true);
            if ("ban".equals(normalized)) {
                reported.setIsBanned(true);
            }
            userRepository.save(reported);
        }

        report.setStatus("resolved");
        report.setResolution(normalized);
        report.setResolutionNote(trimmedNote);
        report.setResolvedAt(new Date());
        logger.info("Resolved profile report; reportId={}, action={}, reportedId={}",
                reportId, normalized, reported == null ? null : reported.getId());
        return reportRepository.save(report);
    }
}
