package com.hospital.booking.config;

import com.hospital.booking.model.PriorityTier;

import java.time.LocalTime;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Immutable externalized configuration loaded from config/booking-config.yml.
 */
public final class BookingConfig {
    private final String hospitalName;
    private final int defaultPageSize;
    private final int maxBatchSize;
    private final int maxAppointmentsPerDoctorPerDay;
    private final int slotDurationMinutes;
    private final int slotGranularityMinutes;
    private final boolean enforceSlotConflictSet;
    private final boolean allowOverbooking;
    private final boolean enforceWorkingHours;
    private final LocalTime workingHoursStart;
    private final LocalTime workingHoursEnd;
    private final int benchmarkDatasetSize;
    private final int benchmarkLookupIterations;
    private final boolean urgentIncludeCompleted;
    private final int analyticsTopDoctorsLimit;
    private final int analyticsParallelThreshold;
    private final int concurrencyStressThreads;
    private final int concurrencyStressOpsPerThread;
    private final double healthMaxErrorRatePercent;
    private final int healthMinFreeMemoryMb;
    private final Set<PriorityTier> urgentPriorityTiers;
    private final Set<String> supportedDepartments;
    private final Map<PriorityTier, Integer> priorityWeights;

    public BookingConfig(
            String hospitalName,
            int defaultPageSize,
            int maxBatchSize,
            int maxAppointmentsPerDoctorPerDay,
            int slotDurationMinutes,
            boolean allowOverbooking,
            boolean enforceWorkingHours,
            LocalTime workingHoursStart,
            LocalTime workingHoursEnd,
            int benchmarkDatasetSize,
            int benchmarkLookupIterations,
            Set<String> supportedDepartments,
            Map<PriorityTier, Integer> priorityWeights
    ) {
        this(
                hospitalName,
                defaultPageSize,
                maxBatchSize,
                maxAppointmentsPerDoctorPerDay,
                slotDurationMinutes,
                15,
                true,
                allowOverbooking,
                enforceWorkingHours,
                workingHoursStart,
                workingHoursEnd,
                benchmarkDatasetSize,
                benchmarkLookupIterations,
                false,
                5,
                10_000,
                8,
                2_500,
                25.0,
                32,
                EnumSet.of(PriorityTier.EMERGENCY, PriorityTier.URGENT),
                supportedDepartments,
                priorityWeights
        );
    }

    public BookingConfig(
            String hospitalName,
            int defaultPageSize,
            int maxBatchSize,
            int maxAppointmentsPerDoctorPerDay,
            int slotDurationMinutes,
            int slotGranularityMinutes,
            boolean enforceSlotConflictSet,
            boolean allowOverbooking,
            boolean enforceWorkingHours,
            LocalTime workingHoursStart,
            LocalTime workingHoursEnd,
            int benchmarkDatasetSize,
            int benchmarkLookupIterations,
            boolean urgentIncludeCompleted,
            Set<PriorityTier> urgentPriorityTiers,
            Set<String> supportedDepartments,
            Map<PriorityTier, Integer> priorityWeights
    ) {
        this(
                hospitalName,
                defaultPageSize,
                maxBatchSize,
                maxAppointmentsPerDoctorPerDay,
                slotDurationMinutes,
                slotGranularityMinutes,
                enforceSlotConflictSet,
                allowOverbooking,
                enforceWorkingHours,
                workingHoursStart,
                workingHoursEnd,
                benchmarkDatasetSize,
                benchmarkLookupIterations,
                urgentIncludeCompleted,
                5,
                10_000,
                8,
                2_500,
                25.0,
                32,
                urgentPriorityTiers,
                supportedDepartments,
                priorityWeights
        );
    }

    public BookingConfig(
            String hospitalName,
            int defaultPageSize,
            int maxBatchSize,
            int maxAppointmentsPerDoctorPerDay,
            int slotDurationMinutes,
            int slotGranularityMinutes,
            boolean enforceSlotConflictSet,
            boolean allowOverbooking,
            boolean enforceWorkingHours,
            LocalTime workingHoursStart,
            LocalTime workingHoursEnd,
            int benchmarkDatasetSize,
            int benchmarkLookupIterations,
            boolean urgentIncludeCompleted,
            int analyticsTopDoctorsLimit,
            int analyticsParallelThreshold,
            int concurrencyStressThreads,
            int concurrencyStressOpsPerThread,
            double healthMaxErrorRatePercent,
            int healthMinFreeMemoryMb,
            Set<PriorityTier> urgentPriorityTiers,
            Set<String> supportedDepartments,
            Map<PriorityTier, Integer> priorityWeights
    ) {
        this.hospitalName = hospitalName;
        this.defaultPageSize = defaultPageSize;
        this.maxBatchSize = maxBatchSize;
        this.maxAppointmentsPerDoctorPerDay = maxAppointmentsPerDoctorPerDay;
        this.slotDurationMinutes = slotDurationMinutes;
        this.slotGranularityMinutes = slotGranularityMinutes;
        this.enforceSlotConflictSet = enforceSlotConflictSet;
        this.allowOverbooking = allowOverbooking;
        this.enforceWorkingHours = enforceWorkingHours;
        this.workingHoursStart = workingHoursStart;
        this.workingHoursEnd = workingHoursEnd;
        this.benchmarkDatasetSize = benchmarkDatasetSize;
        this.benchmarkLookupIterations = benchmarkLookupIterations;
        this.urgentIncludeCompleted = urgentIncludeCompleted;
        this.analyticsTopDoctorsLimit = analyticsTopDoctorsLimit;
        this.analyticsParallelThreshold = analyticsParallelThreshold;
        this.concurrencyStressThreads = concurrencyStressThreads;
        this.concurrencyStressOpsPerThread = concurrencyStressOpsPerThread;
        this.healthMaxErrorRatePercent = healthMaxErrorRatePercent;
        this.healthMinFreeMemoryMb = healthMinFreeMemoryMb;
        EnumSet<PriorityTier> urgentCopy = EnumSet.noneOf(PriorityTier.class);
        urgentCopy.addAll(urgentPriorityTiers);
        this.urgentPriorityTiers = Collections.unmodifiableSet(urgentCopy);
        this.supportedDepartments = Collections.unmodifiableSet(new LinkedHashSet<>(supportedDepartments));
        EnumMap<PriorityTier, Integer> copyWeights = new EnumMap<>(PriorityTier.class);
        copyWeights.putAll(priorityWeights);
        this.priorityWeights = Collections.unmodifiableMap(copyWeights);
    }

    public static BookingConfig defaults() {
        EnumMap<PriorityTier, Integer> defaultWeights = new EnumMap<>(PriorityTier.class);
        defaultWeights.put(PriorityTier.EMERGENCY, 1);
        defaultWeights.put(PriorityTier.URGENT, 2);
        defaultWeights.put(PriorityTier.ROUTINE, 3);
        defaultWeights.put(PriorityTier.FOLLOW_UP, 4);

        return new BookingConfig(
                "Meridian Medical Center",
                25,
                250_000,
                24,
                30,
                15,
                true,
                false,
                true,
                LocalTime.of(7, 0),
                LocalTime.of(20, 0),
                100_000,
                10_000,
                false,
                5,
                10_000,
                8,
                2_500,
                25.0,
                32,
                EnumSet.of(PriorityTier.EMERGENCY, PriorityTier.URGENT),
                Set.of("Cardiology", "Neurology", "Orthopedics", "Pediatrics", "Oncology", "Radiology", "Emergency", "Dermatology"),
                defaultWeights
        );
    }

    public String getHospitalName() {
        return hospitalName;
    }

    public int getDefaultPageSize() {
        return defaultPageSize;
    }

    public int getMaxBatchSize() {
        return maxBatchSize;
    }

    public int getMaxAppointmentsPerDoctorPerDay() {
        return maxAppointmentsPerDoctorPerDay;
    }

    public int getSlotDurationMinutes() {
        return slotDurationMinutes;
    }

    public int getSlotGranularityMinutes() {
        return slotGranularityMinutes;
    }

    public boolean isEnforceSlotConflictSet() {
        return enforceSlotConflictSet;
    }

    public boolean isAllowOverbooking() {
        return allowOverbooking;
    }

    public boolean isEnforceWorkingHours() {
        return enforceWorkingHours;
    }

    public LocalTime getWorkingHoursStart() {
        return workingHoursStart;
    }

    public LocalTime getWorkingHoursEnd() {
        return workingHoursEnd;
    }

    public int getBenchmarkDatasetSize() {
        return benchmarkDatasetSize;
    }

    public int getBenchmarkLookupIterations() {
        return benchmarkLookupIterations;
    }

    public boolean isUrgentIncludeCompleted() {
        return urgentIncludeCompleted;
    }

    public int getAnalyticsTopDoctorsLimit() {
        return analyticsTopDoctorsLimit;
    }

    public int getAnalyticsParallelThreshold() {
        return analyticsParallelThreshold;
    }

    public int getConcurrencyStressThreads() {
        return concurrencyStressThreads;
    }

    public int getConcurrencyStressOpsPerThread() {
        return concurrencyStressOpsPerThread;
    }

    public double getHealthMaxErrorRatePercent() {
        return healthMaxErrorRatePercent;
    }

    public int getHealthMinFreeMemoryMb() {
        return healthMinFreeMemoryMb;
    }

    public Set<PriorityTier> getUrgentPriorityTiers() {
        return urgentPriorityTiers;
    }

    public Set<String> getSupportedDepartments() {
        return supportedDepartments;
    }

    public Map<PriorityTier, Integer> getPriorityWeights() {
        return priorityWeights;
    }
}
