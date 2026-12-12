package com.hospital.booking.observability;

import com.hospital.booking.analytics.AppointmentAnalytics;
import com.hospital.booking.config.BookingConfig;
import com.hospital.booking.config.YamlConfigLoader;
import com.hospital.booking.model.Appointment;
import com.hospital.booking.model.AppointmentStatus;
import com.hospital.booking.model.OperationResult;
import com.hospital.booking.model.PriorityTier;
import com.hospital.booking.service.AppointmentBookingService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ConcurrencyAndObservabilityStressTest {

    @Test
    void streamAggregationsHandleEmptyLargeAndInvalidInputsWithoutCrashing() {
        BookingConfig cfg = BookingConfig.defaults();
        AppointmentBookingService emptyService = new AppointmentBookingService(cfg);

        // Empty repository analytics
        AppointmentAnalytics.AnalyticsReport emptyReport = emptyService.computeAnalytics().getValueOrThrow();
        assertEquals(0, emptyReport.totalAppointments());
        assertEquals(0L, emptyReport.activeUrgentCount());
        assertEquals(0.0, emptyReport.durationSummary().averageMinutes());
        assertTrue(emptyReport.byDepartment().isEmpty());
        assertTrue(emptyReport.topBusiestDoctors().isEmpty());

        // Null / invalid bounds
        assertEquals("ERR_NULL_COLLECTION", AppointmentAnalytics.summarize(null, cfg, 5).getErrorCode());
        assertEquals("ERR_NULL_CONFIG", AppointmentAnalytics.summarize(Collections.emptyList(), null, 5).getErrorCode());
        assertEquals("ERR_INVALID_LIMIT", emptyService.computeAnalytics(0).getErrorCode());
        assertEquals("ERR_INVALID_LIMIT", emptyService.computeAnalytics(-3).getErrorCode());

        // Large dataset (100k records) crossing analyticsParallelThreshold (10,000)
        final int total = 100_000;
        List<Appointment> bulk = new ArrayList<>(total);
        String[] depts = {"Cardiology", "Neurology", "Orthopedics", "Pediatrics", "Oncology"};
        PriorityTier[] tiers = PriorityTier.values();
        AppointmentStatus[] statuses = AppointmentStatus.values();
        LocalDateTime base = LocalDateTime.of(2026, 10, 1, 7, 0);

        for (int i = 0; i < total; i++) {
            bulk.add(Appointment.create(
                    String.format("ANA-%06d", i),
                    "PAT-" + (i % 5000),
                    "Patient " + i,
                    String.format("DOC-%03d", i % 40),
                    depts[i % depts.length],
                    base.plusMinutes(i % 700),
                    15 + ((i % 4) * 15),
                    statuses[i % statuses.length],
                    tiers[i % tiers.length],
                    ""
            ).getValueOrThrow());
        }
        emptyService.loadPrevalidatedBulk(bulk);

        AppointmentAnalytics.AnalyticsReport largeReport = emptyService.computeAnalytics(5).getValueOrThrow();
        assertTrue(largeReport.parallelStreamUsed());
        assertEquals(total, largeReport.totalAppointments());
        assertEquals(5, largeReport.byDepartment().size());
        assertEquals(5, largeReport.topBusiestDoctors().size());

        long deptSum = largeReport.byDepartment().values().stream()
                .mapToLong(AppointmentAnalytics.DepartmentSummary::totalCount)
                .sum();
        assertEquals(total, deptSum);
        assertEquals(total, largeReport.activeUrgentCount() + largeReport.nonUrgentOrInactiveCount());
        assertTrue(largeReport.durationSummary().minMinutes() == 15);
        assertTrue(largeReport.durationSummary().maxMinutes() == 60);
    }

    @Test
    void survivesHighContentionConcurrentReadWriteStressWithValidInvariants() throws Exception {
        BookingConfig cfg = new BookingConfig(
                "Stress Hospital",
                25,
                250_000,
                500,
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
                1_500,
                99.0,
                1,
                Set.of(PriorityTier.EMERGENCY, PriorityTier.URGENT),
                Set.of("Cardiology", "Neurology", "Orthopedics", "Emergency"),
                Map.of(
                        PriorityTier.EMERGENCY, 1,
                        PriorityTier.URGENT, 2,
                        PriorityTier.ROUTINE, 3,
                        PriorityTier.FOLLOW_UP, 4
                )
        );

        AppointmentBookingService service = new AppointmentBookingService(cfg);
        LocalDateTime day = LocalDateTime.of(2026, 12, 1, 8, 0);
        int threads = cfg.getConcurrencyStressThreads();
        int opsPerThread = cfg.getConcurrencyStressOpsPerThread();

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger uncaughtErrors = new AtomicInteger(0);

        try {
            List<Callable<Boolean>> workers = new ArrayList<>(threads);
            String[] depts = {"Cardiology", "Neurology", "Orthopedics", "Emergency"};
            PriorityTier[] tiers = PriorityTier.values();

            for (int t = 0; t < threads; t++) {
                final int workerId = t;
                workers.add(() -> {
                    startGate.await();
                    for (int op = 0; op < opsPerThread; op++) {
                        try {
                            String aptId = "ST-" + workerId + "-" + (op / 4);
                            String docId = "DOC-" + (workerId % 4);
                            LocalDateTime slot = day.plusDays(op / 40).plusHours((op % 10)).plusMinutes((op % 2) * 30L);

                            switch (op % 7) {
                                case 0 -> {
                                    Appointment apt = Appointment.create(
                                            aptId,
                                            "PAT-" + op,
                                            "Stress Patient " + op,
                                            docId,
                                            depts[op % depts.length],
                                            slot,
                                            15,
                                            AppointmentStatus.SCHEDULED,
                                            tiers[op % tiers.length],
                                            "Concurrent test"
                                    ).getValueOrThrow();
                                    service.book(apt);
                                }
                                case 1 -> service.findById(aptId);
                                case 2 -> service.updateStatus(aptId, AppointmentStatus.CHECKED_IN);
                                case 3 -> service.isDoctorSlotBooked(docId, slot);
                                case 4 -> service.getUrgentAppointmentsView();
                                case 5 -> service.findByDepartment(depts[op % depts.length]);
                                case 6 -> {
                                    if (op % 28 == 6) {
                                        service.deleteAppointment(aptId);
                                    } else if (op % 28 == 13) {
                                        service.computeAnalytics();
                                    } else {
                                        service.checkHealth();
                                    }
                                }
                                default -> {
                                }
                            }
                        } catch (Throwable ex) {
                            uncaughtErrors.incrementAndGet();
                            return false;
                        }
                    }
                    return true;
                });
            }

            startGate.countDown();
            List<Future<Boolean>> results = pool.invokeAll(workers, 30, TimeUnit.SECONDS);
            for (Future<Boolean> future : results) {
                assertFalse(future.isCancelled(), "Stress worker timed out");
                assertTrue(future.get());
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(0, uncaughtErrors.get());
        HealthReport health = service.checkHealth();
        assertTrue(health.invariantsValid());
        assertEquals(health.totalRecords(), health.navigableSetSize());
        assertTrue(health.totalOperations() >= (long) threads * opsPerThread - 1000L);
        assertFalse(health.operationTimings().isEmpty());
    }

    @Test
    void recordsObservabilityMetricsDetectsDegradedThresholdAndValidatesConfig() {
        BookingConfig strictThresholdCfg = new BookingConfig(
                "Strict Health Clinic",
                10,
                1000,
                10,
                30,
                15,
                true,
                false,
                true,
                LocalTime.of(8, 0),
                LocalTime.of(18, 0),
                100,
                50,
                false,
                5,
                1000,
                4,
                100,
                10.0, // max 10% error rate before DEGRADED
                1,
                Set.of(PriorityTier.EMERGENCY, PriorityTier.URGENT),
                Set.of("Cardiology"),
                Map.of(
                        PriorityTier.EMERGENCY, 1,
                        PriorityTier.URGENT, 2,
                        PriorityTier.ROUTINE, 3,
                        PriorityTier.FOLLOW_UP, 4
                )
        );

        AppointmentBookingService service = new AppointmentBookingService(strictThresholdCfg);
        // Blank/null metrics registry guard
        service.getMetricsRegistry().record(null, -100L, false, null);
        service.getMetricsRegistry().record("   ", 50L, true, null);
        assertEquals(0L, service.getMetricsRegistry().getTotalOperations());

        // Trigger repeated lookup failures so errorRatePercent > 10%
        service.findById("MISSING-1");
        service.findById("MISSING-2");
        HealthReport degraded = service.checkHealth();
        assertEquals(HealthReport.HealthStatus.DEGRADED, degraded.status());
        assertTrue(degraded.errorRatePercent() > 10.0);
        assertEquals(2L, degraded.errorCodeCounts().get("ERR_NOT_FOUND"));
        assertTrue(degraded.operationTimings().containsKey("findById"));
        assertTrue(degraded.operationTimings().get("findById").p99Ns() >= degraded.operationTimings().get("findById").minNs());

        // Validate wrong-type & out-of-range new YAML fields
        String baseYaml = """
                hospitalName: "Observability Clinic"
                defaultPageSize: 10
                maxBatchSize: 1000
                maxAppointmentsPerDoctorPerDay: 10
                slotDurationMinutes: 30
                slotGranularityMinutes: 15
                enforceSlotConflictSet: true
                allowOverbooking: false
                enforceWorkingHours: true
                workingHoursStart: "08:00"
                workingHoursEnd: "18:00"
                benchmarkDatasetSize: 100
                benchmarkLookupIterations: 50
                analyticsTopDoctorsLimit: 5
                analyticsParallelThreshold: 10000
                concurrencyStressThreads: 8
                concurrencyStressOpsPerThread: 2500
                healthMaxErrorRatePercent: 25.0
                healthMinFreeMemoryMb: 32
                supportedDepartments: ["Cardiology"]
                priorityWeights:
                  EMERGENCY: 1
                  URGENT: 2
                  ROUTINE: 3
                  FOLLOW_UP: 4
                """;
        assertTrue(YamlConfigLoader.parseYamlString(baseYaml).isSuccess());
        assertEquals("ERR_CONFIG_TYPE",
                YamlConfigLoader.parseYamlString(baseYaml.replace("healthMaxErrorRatePercent: 25.0", "healthMaxErrorRatePercent: \"high\"")).getErrorCode());
        assertEquals("ERR_CONFIG_RANGE",
                YamlConfigLoader.parseYamlString(baseYaml.replace("concurrencyStressThreads: 8", "concurrencyStressThreads: 1")).getErrorCode());
    }
}
