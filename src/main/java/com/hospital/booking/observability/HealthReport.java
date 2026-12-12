package com.hospital.booking.observability;

import java.util.Map;

/**
 * Immutable health & observability snapshot for the Hospital Appointment Booking Engine.
 */
public record HealthReport(
        HealthStatus status,
        long uptimeMs,
        int totalRecords,
        int navigableSetSize,
        int bookedSlotKeys,
        int urgentQueueSize,
        int registeredIndexes,
        boolean invariantsValid,
        long totalOperations,
        long failedOperations,
        double errorRatePercent,
        long heapUsedMb,
        long heapMaxMb,
        long heapFreeMb,
        Map<String, EngineMetricsRegistry.OperationTimingSnapshot> operationTimings,
        Map<String, Long> errorCodeCounts
) {
    public enum HealthStatus {
        HEALTHY,
        DEGRADED,
        UNHEALTHY
    }
}
