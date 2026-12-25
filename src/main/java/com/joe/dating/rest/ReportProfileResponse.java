package com.joe.dating.rest;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.joe.dating.domain.report.ProfileReport;
import com.joe.dating.domain.report.ReportReason;

import java.util.Date;

public class ReportProfileResponse {
    private Long id;
    private Long reportedUserId;
    private ReportReason reason;
    /** True when an identical report from the last 24h already existed. */
    private boolean duplicate;
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss.SSSZ")
    private Date createdAt;

    public ReportProfileResponse() {
    }

    public ReportProfileResponse(ProfileReport report, boolean duplicate) {
        this.id = report.getId();
        this.reportedUserId = report.getReported() == null ? null : report.getReported().getId();
        this.reason = report.getReason();
        this.duplicate = duplicate;
        this.createdAt = report.getCreatedAt();
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getReportedUserId() {
        return reportedUserId;
    }

    public void setReportedUserId(Long reportedUserId) {
        this.reportedUserId = reportedUserId;
    }

    public ReportReason getReason() {
        return reason;
    }

    public void setReason(ReportReason reason) {
        this.reason = reason;
    }

    public boolean isDuplicate() {
        return duplicate;
    }

    public void setDuplicate(boolean duplicate) {
        this.duplicate = duplicate;
    }

    public Date getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Date createdAt) {
        this.createdAt = createdAt;
    }
}
