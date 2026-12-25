package com.joe.dating.rest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.joe.dating.domain.report.ReportReason;

/**
 * POST /api/recipient-profile/{recipientUserId}/report-profile body.
 * The reporter is always the JWT user; reporter ids in the body are ignored.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ReportProfileRequest {
    private ReportReason reason;
    private String details;

    public ReportReason getReason() {
        return reason;
    }

    public void setReason(ReportReason reason) {
        this.reason = reason;
    }

    public String getDetails() {
        return details;
    }

    public void setDetails(String details) {
        this.details = details;
    }
}
