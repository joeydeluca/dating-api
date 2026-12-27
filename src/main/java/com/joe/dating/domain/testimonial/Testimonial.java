package com.joe.dating.domain.testimonial;

import com.joe.dating.common.Util;
import com.joe.dating.domain.DatingEntity;

import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.PrePersist;
import javax.persistence.Table;
import javax.persistence.Temporal;
import javax.persistence.TemporalType;
import java.util.Date;

@Entity(name = "testimonials")
@Table(name = "testimonials")
public class Testimonial extends DatingEntity {
    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "display_name", length = 40, nullable = false)
    private String displayName;

    @Column(name = "body", length = 500, nullable = false)
    private String body;

    @Column(name = "consent", length = 1, nullable = false)
    private String consent;

    @Column(name = "status", length = 16, nullable = false)
    private String status;

    @Column(name = "created_at", columnDefinition = "DATETIME", updatable = false)
    @Temporal(TemporalType.TIMESTAMP)
    private Date createdAt;

    @Column(name = "reviewed_at", columnDefinition = "DATETIME")
    @Temporal(TemporalType.TIMESTAMP)
    private Date reviewedAt;

    @PrePersist
    public void before() {
        if (createdAt == null) {
            createdAt = new Date();
        }
        if (status == null) {
            status = "pending";
        }
        if (consent == null) {
            consent = "N";
        }
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getBody() { return body; }
    public void setBody(String body) { this.body = body; }
    public boolean isConsent() { return Util.getBooleanFromDb(consent); }
    public void setConsent(boolean consent) { this.consent = Util.getBooleanForDb(consent); }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Date getCreatedAt() { return createdAt; }
    public void setCreatedAt(Date createdAt) { this.createdAt = createdAt; }
    public Date getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(Date reviewedAt) { this.reviewedAt = reviewedAt; }
}
