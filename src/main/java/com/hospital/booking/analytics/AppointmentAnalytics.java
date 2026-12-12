package com.hospital.booking.analytics;

import com.hospital.booking.config.BookingConfig;
import com.hospital.booking.model.Appointment;
import com.hospital.booking.model.AppointmentStatus;
import com.hospital.booking.model.OperationResult;
import com.hospital.booking.model.PriorityTier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.IntSummaryStatistics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Pure Java Streams aggregation engine producing department breakdowns,
 * priority/status distributions, urgent partitioning, duration statistics,
 * and top-utilized doctors without mutating repository state.
 */
public final class AppointmentAnalytics {

    private AppointmentAnalytics() {
    }

    public static OperationResult<AnalyticsReport> summarize(
            Collection<Appointment> appointments,
            BookingConfig config,
            int topDoctorsLimit
    ) {
        if (appointments == null) {
            return OperationResult.fail("ERR_NULL_COLLECTION", "appointments", "Appointments collection must not be null");
        }
        if (config == null) {
            return OperationResult.fail("ERR_NULL_CONFIG", "config", "BookingConfig must not be null");
        }
        if (topDoctorsLimit <= 0) {
            return OperationResult.fail("ERR_INVALID_LIMIT", "topDoctorsLimit", "Top doctors limit must be > 0");
        }

        List<Appointment> clean = appointments.stream()
                .filter(Objects::nonNull)
                .toList();

        if (clean.isEmpty()) {
            EnumMap<PriorityTier, Long> emptyPriorities = new EnumMap<>(PriorityTier.class);
            for (PriorityTier tier : PriorityTier.values()) {
                emptyPriorities.put(tier, 0L);
            }
            EnumMap<AppointmentStatus, Long> emptyStatuses = new EnumMap<>(AppointmentStatus.class);
            for (AppointmentStatus status : AppointmentStatus.values()) {
                emptyStatuses.put(status, 0L);
            }
            return OperationResult.ok(new AnalyticsReport(
                    0,
                    false,
                    0L,
                    0L,
                    new DurationSummary(0, 0, 0, 0.0),
                    Collections.emptyMap(),
                    Collections.unmodifiableMap(emptyPriorities),
                    Collections.unmodifiableMap(emptyStatuses),
                    Collections.emptyList()
            ));
        }

        boolean parallelUsed = clean.size() >= config.getAnalyticsParallelThreshold();

        // 1. Partition by configured urgent priority tiers
        Map<Boolean, Long> urgentPartition = streamFor(clean, parallelUsed)
                .collect(Collectors.partitioningBy(
                        a -> config.getUrgentPriorityTiers().contains(a.getPriority())
                                && a.getStatus() != AppointmentStatus.CANCELLED
                                && a.getStatus() != AppointmentStatus.NO_SHOW,
                        Collectors.counting()
                ));

        // 2. Duration summary statistics via IntSummaryStatistics
        IntSummaryStatistics durationStats = streamFor(clean, parallelUsed)
                .collect(Collectors.summarizingInt(Appointment::getDurationMinutes));
        DurationSummary durationSummary = new DurationSummary(
                durationStats.getMin(),
                durationStats.getMax(),
                durationStats.getSum(),
                durationStats.getAverage()
        );

        // 3. Grouping by Department -> aggregated DepartmentSummary
        Map<String, List<Appointment>> groupedByDept = streamFor(clean, parallelUsed)
                .collect(Collectors.groupingBy(
                        Appointment::getDepartment,
                        TreeMap::new,
                        Collectors.toList()
                ));

        Map<String, DepartmentSummary> departmentSummaries = new LinkedHashMap<>();
        for (Map.Entry<String, List<Appointment>> entry : groupedByDept.entrySet()) {
            List<Appointment> deptItems = entry.getValue();
            long urgentCount = deptItems.stream()
                    .filter(a -> config.getUrgentPriorityTiers().contains(a.getPriority()))
                    .count();
            long activeCount = deptItems.stream()
                    .filter(a -> a.getStatus() == AppointmentStatus.SCHEDULED
                            || a.getStatus() == AppointmentStatus.CHECKED_IN
                            || a.getStatus() == AppointmentStatus.IN_PROGRESS)
                    .count();
            long completedCount = deptItems.stream()
                    .filter(a -> a.getStatus() == AppointmentStatus.COMPLETED)
                    .count();
            long cancelledCount = deptItems.stream()
                    .filter(a -> a.getStatus() == AppointmentStatus.CANCELLED
                            || a.getStatus() == AppointmentStatus.NO_SHOW)
                    .count();
            IntSummaryStatistics deptDur = deptItems.stream()
                    .collect(Collectors.summarizingInt(Appointment::getDurationMinutes));
            departmentSummaries.put(entry.getKey(), new DepartmentSummary(
                    entry.getKey(),
                    deptItems.size(),
                    urgentCount,
                    activeCount,
                    completedCount,
                    cancelledCount,
                    deptDur.getSum(),
                    deptDur.getAverage()
            ));
        }

        // 4. Priority & Status grouping counts
        EnumMap<PriorityTier, Long> priorityCounts = new EnumMap<>(PriorityTier.class);
        for (PriorityTier tier : PriorityTier.values()) {
            priorityCounts.put(tier, 0L);
        }
        Map<PriorityTier, Long> groupedPriorities = streamFor(clean, parallelUsed)
                .collect(Collectors.groupingBy(Appointment::getPriority, Collectors.counting()));
        priorityCounts.putAll(groupedPriorities);

        EnumMap<AppointmentStatus, Long> statusCounts = new EnumMap<>(AppointmentStatus.class);
        for (AppointmentStatus status : AppointmentStatus.values()) {
            statusCounts.put(status, 0L);
        }
        Map<AppointmentStatus, Long> groupedStatuses = streamFor(clean, parallelUsed)
                .collect(Collectors.groupingBy(Appointment::getStatus, Collectors.counting()));
        statusCounts.putAll(groupedStatuses);

        // 5. Top busiest doctors sorted descending by active booking load
        Map<String, List<Appointment>> groupedByDoctor = streamFor(clean, parallelUsed)
                .filter(a -> a.getStatus() != AppointmentStatus.CANCELLED && a.getStatus() != AppointmentStatus.NO_SHOW)
                .collect(Collectors.groupingBy(Appointment::getDoctorId));

        List<DoctorUtilizationSummary> topDoctors = groupedByDoctor.entrySet().stream()
                .map(entry -> {
                    List<Appointment> docs = entry.getValue();
                    long totalMins = docs.stream().mapToLong(Appointment::getDurationMinutes).sum();
                    long urgent = docs.stream()
                            .filter(a -> config.getUrgentPriorityTiers().contains(a.getPriority()))
                            .count();
                    double utilization = config.getMaxAppointmentsPerDoctorPerDay() > 0
                            ? (double) docs.size() / config.getMaxAppointmentsPerDoctorPerDay()
                            : 0.0;
                    return new DoctorUtilizationSummary(
                            entry.getKey(),
                            docs.size(),
                            totalMins,
                            utilization,
                            urgent
                    );
                })
                .sorted(Comparator.comparingLong(DoctorUtilizationSummary::bookedCount).reversed()
                        .thenComparing(DoctorUtilizationSummary::doctorId))
                .limit(topDoctorsLimit)
                .collect(Collectors.toCollection(ArrayList::new));

        return OperationResult.ok(new AnalyticsReport(
                clean.size(),
                parallelUsed,
                urgentPartition.getOrDefault(true, 0L),
                urgentPartition.getOrDefault(false, 0L),
                durationSummary,
                Collections.unmodifiableMap(departmentSummaries),
                Collections.unmodifiableMap(priorityCounts),
                Collections.unmodifiableMap(statusCounts),
                Collections.unmodifiableList(topDoctors)
        ));
    }

    private static Stream<Appointment> streamFor(List<Appointment> items, boolean parallel) {
        return parallel ? items.parallelStream() : items.stream();
    }

    public record DurationSummary(
            int minMinutes,
            int maxMinutes,
            long totalMinutes,
            double averageMinutes
    ) {
    }

    public record DepartmentSummary(
            String department,
            long totalCount,
            long urgentCount,
            long activeCount,
            long completedCount,
            long cancelledCount,
            long totalDurationMinutes,
            double averageDurationMinutes
    ) {
    }

    public record DoctorUtilizationSummary(
            String doctorId,
            long bookedCount,
            long totalMinutes,
            double dailyCapacityRatio,
            long urgentCases
    ) {
    }

    public record AnalyticsReport(
            int totalAppointments,
            boolean parallelStreamUsed,
            long activeUrgentCount,
            long nonUrgentOrInactiveCount,
            DurationSummary durationSummary,
            Map<String, DepartmentSummary> byDepartment,
            Map<PriorityTier, Long> byPriority,
            Map<AppointmentStatus, Long> byStatus,
            List<DoctorUtilizationSummary> topBusiestDoctors
    ) {
    }
}
