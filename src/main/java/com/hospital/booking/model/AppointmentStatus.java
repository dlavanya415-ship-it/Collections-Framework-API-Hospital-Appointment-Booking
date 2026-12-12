package com.hospital.booking.model;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Lifecycle state of a hospital appointment with validated transition rules.
 */
public enum AppointmentStatus {
    SCHEDULED,
    CHECKED_IN,
    IN_PROGRESS,
    COMPLETED,
    CANCELLED,
    NO_SHOW;

    private Set<AppointmentStatus> allowedTransitions() {
        return switch (this) {
            case SCHEDULED -> EnumSet.of(CHECKED_IN, CANCELLED, NO_SHOW, SCHEDULED);
            case CHECKED_IN -> EnumSet.of(IN_PROGRESS, CANCELLED, NO_SHOW);
            case IN_PROGRESS -> EnumSet.of(COMPLETED, CANCELLED);
            case COMPLETED, CANCELLED, NO_SHOW -> EnumSet.noneOf(AppointmentStatus.class);
        };
    }

    public boolean canTransitionTo(AppointmentStatus next) {
        return next != null && allowedTransitions().contains(next);
    }

    public static OperationResult<AppointmentStatus> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return OperationResult.fail("ERR_INVALID_STATUS", "status", "Appointment status must not be null or blank");
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (AppointmentStatus status : values()) {
            if (status.name().equals(normalized)) {
                return OperationResult.ok(status);
            }
        }
        return OperationResult.fail("ERR_INVALID_STATUS", "status", "Unknown appointment status: '" + raw + "'");
    }
}
