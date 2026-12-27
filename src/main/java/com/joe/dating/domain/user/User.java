package com.joe.dating.domain.user;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.joe.dating.common.Util;
import com.joe.dating.domain.DatingEntity;
import com.joe.dating.domain.user.models.CompletionStatus;
import com.joe.dating.domain.user.models.EmailSubscription;
import com.joe.dating.domain.user.models.Gender;
import com.joe.dating.domain.user.models.Profile;

import javax.persistence.*;
import java.time.LocalDate;
import java.util.Date;

/**
 * Created by Joe Deluca on 11/21/2016.
 */
@Entity(name = "users")
public class User extends DatingEntity {
    @Column(name = "email", updatable = false, unique = true)
    private String email;

    @Column(name = "site_id", updatable = false)
    private int siteId;

    @Column(name = "username", updatable = false)
    private String username;

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Column(name = "password")
    private String password;

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Column(name = "is_paid")
    private String isPaid;

    @Column(name = "gender", updatable = false)
    private String gender;

    @Column(name = "gender_seeking", updatable = false)
    private String genderSeeking;

    @Column(name = "birth_date", columnDefinition="DATE")
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd")
    private LocalDate birthDate;

    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd")
    @Column(name = "created_date", updatable = false, columnDefinition="DATETIME")
    @Temporal(TemporalType.TIMESTAMP)
    private Date createdDate;

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Column(name = "is_deleted")
    private String isDeleted;

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Column(name = "is_banned")
    private String isBanned;

    @Column(name = "ref_id")
    private String refId;

    @Column(name = "completion_status")
    private int completionStatus;

    /**
     * 'Y' when the address passed the deliverability check at
     * registration (email.validation.enable, on in prod -- failing it
     * blocks joining, so historically every member is verified and the
     * migration backfills existing rows to 'Y'). It is NOT proof of
     * inbox ownership and must never be set from a request body:
     * registration and join-completion ignore any client-supplied
     * value. Column added by docs/phase-1-migration.sql.
     */
    @Column(name = "email_verified")
    private String emailVerified;

    /** Terms acceptance from the join-completion payload; not persisted. */
    @Transient
    private Boolean agreeToTerms;

    /** Signup marketing opt-in (unchecked checkbox); not persisted directly. */
    @Transient
    private Boolean marketingOptIn;

    // Express marketing consent (win-back/lifecycle). Default 'none';
    // historical users are NEVER backfilled -- no express-consent evidence
    // exists for them. Only an explicit opt-in sets 'opted_in'.
    @Column(name = "marketing_consent_status")
    private String marketingConsentStatus;
    @JsonIgnore
    @Column(name = "marketing_consent_at")
    @Temporal(TemporalType.TIMESTAMP)
    private Date marketingConsentAt;
    @JsonIgnore
    @Column(name = "marketing_consent_source")
    private String marketingConsentSource;
    @JsonIgnore
    @Column(name = "marketing_consent_wording")
    private String marketingConsentWording;

    @Embedded
    private Profile profile;

    @Embedded
    private EmailSubscription emailSubscription;

    public User() {
    }

    public User(Long id) {
        super.setId(id);
    }

    @PrePersist
    public void before() {
        setCreatedDate(new Date());
        setCompletionStatus(CompletionStatus.INCOMPLETE);
        setIsDeleted(false);
        setIsBanned(false);
        setIsPaid(false);
        setSiteId(3);
        if (marketingConsentStatus == null) marketingConsentStatus = "none";
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public int getSiteId() {
        return siteId;
    }

    public void setSiteId(int siteId) {
        this.siteId = siteId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public boolean isPaid() {
        return Util.getBooleanFromDb(isPaid);
    }

    public void setIsPaid(boolean isPaid) {
        this.isPaid = Util.getBooleanForDb(isPaid);
    }

    public Gender getGender() {
        return "M".equals(gender) ? Gender.M : Gender.W;
    }


    public void setGender(String gender) {
        this.gender = gender;
    }

    public void setGender(Gender gender) {
        this.gender = gender.name();
    }

    public Gender getGenderSeeking() {
        return "M".equals(genderSeeking) ? Gender.M : Gender.W;
    }

    public void setGenderSeeking(String genderSeeking) {
        this.genderSeeking = genderSeeking;
    }

    public void setGenderSeeking(Gender genderSeeking) {
        this.genderSeeking = genderSeeking.name();
    }

    public LocalDate getBirthDate() {
        return birthDate;
    }

    public void setBirthDate(LocalDate birthDate) {
        this.birthDate = birthDate;
    }

    public Date getCreatedDate() {
        return createdDate;
    }

    public void setCreatedDate(Date createdDate) {
        this.createdDate = createdDate;
    }

    public boolean isDeleted() {
        return Util.getBooleanFromDb(isDeleted);
    }

    public void setIsDeleted(boolean isDeleted) {
        this.isDeleted = Util.getBooleanForDb(isDeleted);
    }

    public boolean isBanned() {
        return Util.getBooleanFromDb(isBanned);
    }

    public void setIsBanned(boolean isBanned) {
        this.isBanned = Util.getBooleanForDb(isBanned);
    }

    public String getRefId() {
        return refId;
    }

    public void setRefId(String refId) {
        this.refId = refId;
    }

    public int getCompletionStatus() {
        return completionStatus;
    }

    public void setCompletionStatus(CompletionStatus completionStatus) {
        this.completionStatus = completionStatus.getId();
    }

    public boolean isEmailVerified() {
        return Util.getBooleanFromDb(emailVerified);
    }

    public void setEmailVerified(boolean emailVerified) {
        this.emailVerified = Util.getBooleanForDb(emailVerified);
    }

    @JsonIgnore
    public Boolean getAgreeToTerms() {
        return agreeToTerms;
    }

    @JsonProperty("agreeToTerms")
    public void setAgreeToTerms(Boolean agreeToTerms) {
        this.agreeToTerms = agreeToTerms;
    }

    @JsonIgnore
    public Boolean getMarketingOptIn() { return marketingOptIn; }
    @JsonProperty("marketingOptIn")
    public void setMarketingOptIn(Boolean marketingOptIn) { this.marketingOptIn = marketingOptIn; }

    public String getMarketingConsentStatus() {
        return marketingConsentStatus == null ? "none" : marketingConsentStatus;
    }
    @JsonIgnore
    public void setMarketingConsentStatus(String s) { this.marketingConsentStatus = s; }
    public Date getMarketingConsentAt() { return marketingConsentAt; }
    public void setMarketingConsentAt(Date d) { this.marketingConsentAt = d; }
    public String getMarketingConsentSource() { return marketingConsentSource; }
    public void setMarketingConsentSource(String s) { this.marketingConsentSource = s; }
    public String getMarketingConsentWording() { return marketingConsentWording; }
    public void setMarketingConsentWording(String s) { this.marketingConsentWording = s; }

    public Profile getProfile() {
        return profile;
    }

    public void setProfile(Profile profile) {
        this.profile = profile;
    }

    public EmailSubscription getEmailSubscription() {
        return emailSubscription == null ? new EmailSubscription(): emailSubscription;
    }

    public void setEmailSubscription(EmailSubscription emailSubscription) {
        this.emailSubscription = emailSubscription;
    }
}
