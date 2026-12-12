package com.hospital.booking.model;

import java.util.Locale;

/**
 * Clinical urgency tier ordered from highest (1) to lowest (4) priority.
 */
public enum PriorityTier {
    EMERGENCY(1),
    URGENT(2),
    ROUTINE(3),
    FOLLOW_UP(4);

    private final int rank;

    PriorityTier(int rank) {
        this.rank = rank;
    }

    public int getRank() {
        return rank;
    }

    public static OperationResult<PriorityTier> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return OperationResult.fail("ERR_INVALID_PRIORITY", "priority", "Priority tier must not be null or blank");
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (PriorityTier tier : values()) {
            if (tier.name().equals(normalized)) {
                return OperationResult.ok(tier);
            }
        }
        return OperationResult.fail("ERR_INVALID_PRIORITY", "priority", "Unknown priority tier: '" + raw + "'");
    }
}
