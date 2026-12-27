package com.joe.dating.domain.report;

import com.joe.dating.domain.DatingEntity;
import com.joe.dating.domain.user.User;

import javax.persistence.*;
import java.util.Date;

/**
 * A stored profile report. Previously reports were email-only.
 * Prod runs hibernate ddl-auto=none, so the table must be created by
 * docs/phase-1-migration.sql before deploy.
 */
@Entity(name = "profile_reports")
@Table(name = "profile_reports")
public class ProfileReport extends DatingEntity {
    @ManyToOne()
    @JoinColumn(name = "reporter_id", updatable = false, nullable = false)
    private User reporter;

    @ManyToOne()
    @JoinColumn(name = "reported_id", updatable = false, nullable = false)
    private User reported;

    @Column(name = "reason", length = 32, updatable = false, nullable = false)
    private String reason;

    @Column(name = "details", length = 1000)
    private String details;

    @Column(name = "created_at", columnDefinition = "DATETIME", updatable = false)
    @Temporal(TemporalType.TIMESTAMP)
    private Date createdAt;

    @Column(name = "status", length = 16)
    private String status;

    @Column(name = "resolved_at", columnDefinition = "DATETIME")
    @Temporal(TemporalType.TIMESTAMP)
    private Date resolvedAt;

    @Column(name = "resolution", length = 32)
    private String resolution;

    @Column(name = "resolution_note", length = 500)
    private String resolutionNote;

    @PrePersist
    public void before() {
        if (this.createdAt == null) {
            this.createdAt = new Date();
        }
        if (this.status == null) {
            this.status = "open";
        }
    }

    public User getReporter() {
        return reporter;
    }

    public void setReporter(User reporter) {
        this.reporter = reporter;
    }

    public User getReported() {
        return reported;
    }

    public void setReported(User reported) {
        this.reported = reported;
    }

    public ReportReason getReason() {
        return ReportReason.fromValue(reason);
    }

    public void setReason(ReportReason reason) {
        this.reason = reason == null ? null : reason.getValue();
    }

    public String getDetails() {
        return details;
    }

    public void setDetails(String details) {
        this.details = details;
    }

    public Date getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Date createdAt) {
        this.createdAt = createdAt;
    }

    public String getStatus() {
        return status == null ? "open" : status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Date getResolvedAt() {
        return resolvedAt;
    }

    public void setResolvedAt(Date resolvedAt) {
        this.resolvedAt = resolvedAt;
    }

    public String getResolution() {
        return resolution;
    }

    public void setResolution(String resolution) {
        this.resolution = resolution;
    }

    public String getResolutionNote() {
        return resolutionNote;
    }

    public void setResolutionNote(String resolutionNote) {
        this.resolutionNote = resolutionNote;
    }
}
