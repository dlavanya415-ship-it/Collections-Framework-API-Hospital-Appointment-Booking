package com.hospital.booking.benchmark;

import com.hospital.booking.analytics.AppointmentAnalytics;
import com.hospital.booking.config.BookingConfig;
import com.hospital.booking.model.Appointment;
import com.hospital.booking.model.AppointmentStatus;
import com.hospital.booking.model.OperationResult;
import com.hospital.booking.model.PriorityTier;
import com.hospital.booking.observability.HealthReport;
import com.hospital.booking.repository.IndexedRepository;
import com.hospital.booking.service.AppointmentBookingService;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Deterministic JVM warm-up + measured benchmark suite for IndexedRepository,
 * Java Stream aggregations, concurrent read/write throughput, and health observability.
 */
public final class BenchmarkRunner {

    private BenchmarkRunner() {
    }

    public static BenchmarkReport run(BookingConfig config, int datasetSize, int lookupIterations) {
        if (datasetSize < 10) {
            datasetSize = 10;
        }
        if (lookupIterations < 1) {
            lookupIterations = 1;
        }

        // Warm-up pass to trigger JIT compilation of hot paths
        runSinglePass(config, Math.min(2_500, datasetSize), Math.min(500, lookupIterations), true);

        // Measured run
        return runSinglePass(config, datasetSize, lookupIterations, false);
    }

    private static BenchmarkReport runSinglePass(
            BookingConfig config,
            int datasetSize,
            int lookupIterations,
            boolean warmup
    ) {
        List<String> departments = new ArrayList<>(config.getSupportedDepartments());
        AppointmentStatus[] statuses = AppointmentStatus.values();
        PriorityTier[] priorities = PriorityTier.values();
        LocalDateTime baseTime = LocalDateTime.of(2026, 5, 1, 7, 0);

        List<Appointment> generated = new ArrayList<>(datasetSize);
        Random rng = new Random(42L);
        for (int i = 0; i < datasetSize; i++) {
            String id = String.format("APT-%07d", i);
            String patientId = String.format("PAT-%06d", i % 25_000);
            String doctorId = String.format("DOC-%03d", i % 120);
            String dept = departments.get(i % departments.size());
            LocalDateTime slot = baseTime
                    .plusDays(i % 30)
                    .plusHours(rng.nextInt(12))
                    .plusMinutes((rng.nextInt(4)) * 15L);
            AppointmentStatus status = statuses[i % statuses.length];
            PriorityTier priority = priorities[i % priorities.length];

            Appointment apt = Appointment.create(
                    id,
                    patientId,
                    "Patient " + (i % 25_000),
                    doctorId,
                    dept,
                    slot,
                    30,
                    status,
                    priority,
                    "Routine benchmark record"
            ).getValueOrThrow();
            generated.add(apt);
        }

        AppointmentBookingService service = new AppointmentBookingService(config);
        IndexedRepository<String, Appointment> repo = service.getRepository();

        // 1. Bulk insert into Primary Map + 6 Secondary Index Maps + Distinct Sets + TreeSet + Urgent View + Slot Set
        long t0 = System.nanoTime();
        IndexedRepository.BatchSaveResult<Appointment> saveResult = service.loadPrevalidatedBulk(generated);
        long t1 = System.nanoTime();
        double bulkInsertMs = (t1 - t0) / 1_000_000.0;
        double insertThroughput = (saveResult.savedCount() * 1000.0) / Math.max(0.001, bulkInsertMs);

        // 2. Primary O(1) ID Lookups
        int primaryHits = 0;
        long t2 = System.nanoTime();
        for (int i = 0; i < lookupIterations; i++) {
            String targetId = generated.get((i * 7919) % datasetSize).getId();
            if (repo.findById(targetId).isSuccess()) {
                primaryHits++;
            }
        }
        long t3 = System.nanoTime();
        double primaryLookupTotalMs = (t3 - t2) / 1_000_000.0;
        double primaryLookupAvgNs = (double) (t3 - t2) / lookupIterations;

        // 3. Doctor-Slot Set Conflict Checks (O(1) HashSet probe)
        int slotConflictHits = 0;
        long s0 = System.nanoTime();
        for (int i = 0; i < lookupIterations; i++) {
            Appointment sample = generated.get((i * 6151) % datasetSize);
            if (service.isDoctorSlotBooked(sample.getDoctorId(), sample.getScheduledAt())) {
                slotConflictHits++;
            }
        }
        long s1 = System.nanoTime();
        double slotConflictCheckAvgNs = (double) (s1 - s0) / lookupIterations;

        // 4. Secondary Index Lookups (Doctor)
        int secondaryCount = 0;
        long t4 = System.nanoTime();
        for (int i = 0; i < lookupIterations; i++) {
            String docId = String.format("DOC-%03d", i % 120);
            secondaryCount += repo.findByIndex(AppointmentBookingService.IDX_DOCTOR, docId)
                    .orElse(List.of()).size();
        }
        long t5 = System.nanoTime();
        double secondaryLookupTotalMs = (t5 - t4) / 1_000_000.0;
        double secondaryLookupAvgUs = ((t5 - t4) / 1_000.0) / lookupIterations;

        // 5. NavigableSet Range Query (O(log N + k))
        LocalDateTime winStart = baseTime.plusDays(3).plusHours(2);
        LocalDateTime winEnd = winStart.plusHours(4);
        int rangeSamples = 200;
        int rangeMatched = 0;
        long t6 = System.nanoTime();
        for (int i = 0; i < rangeSamples; i++) {
            rangeMatched = service.findInWindow(winStart, winEnd).orElse(List.of()).size();
        }
        long t7 = System.nanoTime();
        double rangeQueryAvgUs = ((t7 - t6) / 1_000.0) / rangeSamples;

        // 6. Cold vs Warm Sorted List Snapshot & Urgent Priority Sorted View
        long t8 = System.nanoTime();
        List<Appointment> coldSnapshot = repo.getSortedSnapshot();
        long t9 = System.nanoTime();
        double coldSnapshotMs = (t9 - t8) / 1_000_000.0;

        long t10 = System.nanoTime();
        List<Appointment> warmSnapshot = List.of();
        for (int i = 0; i < 10_000; i++) {
            warmSnapshot = repo.getSortedSnapshot();
        }
        long t11 = System.nanoTime();
        double warmSnapshotAvgNs = (double) (t11 - t10) / 10_000.0;

        List<Appointment> urgentQueue = service.getUrgentAppointmentsView();
        long u0 = System.nanoTime();
        for (int i = 0; i < 10_000; i++) {
            urgentQueue = service.getUrgentAppointmentsView();
        }
        long u1 = System.nanoTime();
        double urgentViewReadAvgNs = (double) (u1 - u0) / 10_000.0;
        int urgentQueueSize = urgentQueue.size();

        // 7. Java Streams Aggregation (grouping, partitioning, summarizing, top doctors)
        long a0 = System.nanoTime();
        OperationResult<AppointmentAnalytics.AnalyticsReport> analyticsRes = service.computeAnalytics();
        long a1 = System.nanoTime();
        double streamAnalyticsMs = (a1 - a0) / 1_000_000.0;
        boolean analyticsParallelUsed = analyticsRes.isSuccess() && analyticsRes.getValueOrThrow().parallelStreamUsed();

        // 8. Distinct Set Lookup (Departments)
        long t12 = System.nanoTime();
        Set<String> activeDepts = Set.of();
        for (int i = 0; i < 10_000; i++) {
            activeDepts = service.getActiveDepartments();
        }
        long t13 = System.nanoTime();
        double distinctSetAvgNs = (double) (t13 - t12) / 10_000.0;

        int bookedSlotKeyCount = service.getBookedSlotCount();

        // 9. Delete & Re-index + Slot release consistency check
        int deleteBatch = Math.min(1_000, datasetSize / 10);
        long t14 = System.nanoTime();
        for (int i = 0; i < deleteBatch; i++) {
            service.deleteAppointment(generated.get(i).getId());
        }
        long t15 = System.nanoTime();
        double deleteBatchMs = (t15 - t14) / 1_000_000.0;

        // 10. Health Check timing probe
        int healthProbes = 200;
        long h0 = System.nanoTime();
        HealthReport health = null;
        for (int i = 0; i < healthProbes; i++) {
            health = service.checkHealth();
        }
        long h1 = System.nanoTime();
        double healthCheckAvgUs = ((h1 - h0) / 1_000.0) / healthProbes;

        // 11. Multi-threaded Read/Write Stress Burst
        int threads = warmup ? 2 : config.getConcurrencyStressThreads();
        int opsPerThread = warmup ? 100 : config.getConcurrencyStressOpsPerThread();
        int totalStressOps = threads * opsPerThread;
        double concurrentStressMs = 0.0;
        double concurrentThroughput = 0.0;
        boolean stressConsistent = true;

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>(threads);
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                tasks.add(() -> {
                    for (int op = 0; op < opsPerThread; op++) {
                        int mod = op % 5;
                        if (mod == 0) {
                            String id = String.format("STRESS-%02d-%06d", tid, op);
                            String doc = String.format("SDOC-%02d", tid);
                            LocalDateTime slotTime = baseTime.plusDays(35 + (op / 20)).plusHours(7 + (op % 10));
                            Appointment apt = Appointment.create(
                                    id, "PAT-S" + op, "Stress Patient", doc,
                                    departments.get(op % departments.size()),
                                    slotTime, 15, AppointmentStatus.SCHEDULED,
                                    priorities[op % priorities.length], "Stress"
                            ).getValueOrThrow();
                            service.book(apt);
                        } else if (mod == 1) {
                            service.findById(generated.get((op * 131 + tid) % datasetSize).getId());
                        } else if (mod == 2) {
                            service.isDoctorSlotBooked(String.format("DOC-%03d", op % 120), baseTime.plusDays(op % 10));
                        } else if (mod == 3) {
                            service.getUrgentAppointments(10);
                        } else {
                            service.findByDoctor(String.format("DOC-%03d", op % 120));
                        }
                    }
                    return true;
                });
            }
            long c0 = System.nanoTime();
            List<Future<Boolean>> futures = pool.invokeAll(tasks);
            for (Future<Boolean> f : futures) {
                if (!Boolean.TRUE.equals(f.get())) {
                    stressConsistent = false;
                }
            }
            long c1 = System.nanoTime();
            concurrentStressMs = (c1 - c0) / 1_000_000.0;
            concurrentThroughput = (totalStressOps * 1000.0) / Math.max(0.001, concurrentStressMs);
        } catch (Exception ex) {
            stressConsistent = false;
        } finally {
            pool.shutdownNow();
        }

        HealthReport postStressHealth = service.checkHealth();
        boolean consistent = stressConsistent
                && postStressHealth.invariantsValid()
                && analyticsRes.isSuccess()
                && analyticsRes.getValueOrThrow().totalAppointments() == datasetSize
                && coldSnapshot.size() == datasetSize
                && warmSnapshot.size() == datasetSize
                && primaryHits == lookupIterations
                && slotConflictHits > 0
                && urgentQueueSize > 0
                && secondaryCount > 0
                && health != null;

        return new BenchmarkReport(
                datasetSize,
                lookupIterations,
                saveResult.savedCount(),
                bulkInsertMs,
                insertThroughput,
                primaryLookupTotalMs,
                primaryLookupAvgNs,
                slotConflictCheckAvgNs,
                bookedSlotKeyCount,
                secondaryLookupTotalMs,
                secondaryLookupAvgUs,
                rangeMatched,
                rangeQueryAvgUs,
                coldSnapshotMs,
                warmSnapshotAvgNs,
                urgentQueueSize,
                urgentViewReadAvgNs,
                streamAnalyticsMs,
                analyticsParallelUsed,
                healthCheckAvgUs,
                threads,
                totalStressOps,
                concurrentStressMs,
                concurrentThroughput,
                distinctSetAvgNs,
                activeDepts.size(),
                deleteBatch,
                deleteBatchMs,
                consistent
        );
    }

    public record BenchmarkReport(
            int datasetSize,
            int lookupIterations,
            int savedRecords,
            double bulkInsertMs,
            double insertThroughputPerSec,
            double primaryLookupTotalMs,
            double primaryLookupAvgNs,
            double slotConflictCheckAvgNs,
            int bookedSlotKeyCount,
            double secondaryLookupTotalMs,
            double secondaryLookupAvgUs,
            int rangeWindowMatches,
            double rangeQueryAvgUs,
            double coldSnapshotMs,
            double warmSnapshotAvgNs,
            int urgentQueueSize,
            double urgentViewReadAvgNs,
            double streamAnalyticsMs,
            boolean analyticsParallelUsed,
            double healthCheckAvgUs,
            int concurrentThreads,
            int concurrentOps,
            double concurrentStressMs,
            double concurrentThroughputOpsPerSec,
            double distinctSetAvgNs,
            int activeDepartmentCount,
            int deletedCount,
            double deleteBatchMs,
            boolean invariantsConsistent
    ) {
        public String toPrettyText() {
            return String.format(
                    Locale.US,
                    """
                    === IndexedRepository Benchmark Report ===
                    Dataset size                : %,d records
                    Lookup iterations           : %,d ops
                    Bulk insert (All structures): %.2f ms (%,.0f records/sec)
                    Primary ID lookup (HashMap) : %.3f ms total | %.1f ns/op
                    Doctor-slot Set check       : %.1f ns/op (%,d distinct slot keys)
                    Doctor secondary index      : %.3f ms total | %.2f us/op
                    NavigableSet range query    : %.2f us/op (%d matches in 4h window)
                    Sorted List snapshot cold   : %.2f ms
                    Sorted List snapshot warm   : %.1f ns/op (cached unmodifiable view)
                    Urgent priority view read   : %.1f ns/op (%,d active urgent appointments)
                    Stream analytics summary    : %.2f ms (parallelStream=%s)
                    Health check snapshot       : %.2f us/op
                    Concurrent stress (%dt/%d)  : %.2f ms (%,.0f ops/sec)
                    Distinct Set read (dept)    : %.1f ns/op (%d active departments)
                    Delete + re-index (%d)      : %.2f ms
                    All invariants consistent   : %s
                    """,
                    datasetSize,
                    lookupIterations,
                    bulkInsertMs, insertThroughputPerSec,
                    primaryLookupTotalMs, primaryLookupAvgNs,
                    slotConflictCheckAvgNs, bookedSlotKeyCount,
                    secondaryLookupTotalMs, secondaryLookupAvgUs,
                    rangeQueryAvgUs, rangeWindowMatches,
                    coldSnapshotMs,
                    warmSnapshotAvgNs,
                    urgentViewReadAvgNs, urgentQueueSize,
                    streamAnalyticsMs, analyticsParallelUsed,
                    healthCheckAvgUs,
                    concurrentThreads, concurrentOps, concurrentStressMs, concurrentThroughputOpsPerSec,
                    distinctSetAvgNs, activeDepartmentCount,
                    deletedCount, deleteBatchMs,
                    invariantsConsistent
            );
        }

        public String toJson() {
            return String.format(
                    Locale.US,
                    "{\"datasetSize\":%d,\"lookupIterations\":%d,\"savedRecords\":%d,"
                            + "\"bulkInsertMs\":%.3f,\"insertThroughputPerSec\":%.1f,"
                            + "\"primaryLookupTotalMs\":%.3f,\"primaryLookupAvgNs\":%.1f,"
                            + "\"slotConflictCheckAvgNs\":%.1f,\"bookedSlotKeyCount\":%d,"
                            + "\"secondaryLookupTotalMs\":%.3f,\"secondaryLookupAvgUs\":%.3f,"
                            + "\"rangeWindowMatches\":%d,\"rangeQueryAvgUs\":%.3f,"
                            + "\"coldSnapshotMs\":%.3f,\"warmSnapshotAvgNs\":%.1f,"
                            + "\"urgentQueueSize\":%d,\"urgentViewReadAvgNs\":%.1f,"
                            + "\"streamAnalyticsMs\":%.3f,\"analyticsParallelUsed\":%s,"
                            + "\"healthCheckAvgUs\":%.3f,"
                            + "\"concurrentThreads\":%d,\"concurrentOps\":%d,"
                            + "\"concurrentStressMs\":%.3f,\"concurrentThroughputOpsPerSec\":%.1f,"
                            + "\"distinctSetAvgNs\":%.1f,\"activeDepartmentCount\":%d,"
                            + "\"deletedCount\":%d,\"deleteBatchMs\":%.3f,\"invariantsConsistent\":%s}",
                    datasetSize, lookupIterations, savedRecords,
                    bulkInsertMs, insertThroughputPerSec,
                    primaryLookupTotalMs, primaryLookupAvgNs,
                    slotConflictCheckAvgNs, bookedSlotKeyCount,
                    secondaryLookupTotalMs, secondaryLookupAvgUs,
                    rangeWindowMatches, rangeQueryAvgUs,
                    coldSnapshotMs, warmSnapshotAvgNs,
                    urgentQueueSize, urgentViewReadAvgNs,
                    streamAnalyticsMs, analyticsParallelUsed,
                    healthCheckAvgUs,
                    concurrentThreads, concurrentOps,
                    concurrentStressMs, concurrentThroughputOpsPerSec,
                    distinctSetAvgNs, activeDepartmentCount,
                    deletedCount, deleteBatchMs, invariantsConsistent
            );
        }
    }
}
