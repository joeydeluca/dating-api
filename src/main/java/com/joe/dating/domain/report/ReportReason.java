package com.joe.dating.domain.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/** Reason categories for profile reports. Wire/DB values are lowercase. */
public enum ReportReason {
    FAKE_SCAM("fake_scam"),
    HARASSMENT("harassment"),
    INAPPROPRIATE_PHOTO("inappropriate_photo"),
    UNDERAGE("underage"),
    OTHER("other");

    private final String value;

    ReportReason(String value) {
        this.value = value;
    }

    @JsonValue
    public String getValue() {
        return value;
    }

    @JsonCreator
    public static ReportReason fromValue(String value) {
        if (value == null) {
            return null;
        }
        for (ReportReason reason : values()) {
            if (reason.value.equalsIgnoreCase(value.trim()) || reason.name().equalsIgnoreCase(value.trim())) {
                return reason;
            }
        }
        throw new IllegalArgumentException("Unknown report reason: " + value);
    }

    /** Reports that should be triaged first in the support inbox. */
    public boolean isUrgent() {
        return this == UNDERAGE || this == FAKE_SCAM;
    }
}
