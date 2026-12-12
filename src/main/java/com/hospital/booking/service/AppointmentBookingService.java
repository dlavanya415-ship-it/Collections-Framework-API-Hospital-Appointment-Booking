package com.hospital.booking.service;

import com.hospital.booking.analytics.AppointmentAnalytics;
import com.hospital.booking.config.BookingConfig;
import com.hospital.booking.model.Appointment;
import com.hospital.booking.model.AppointmentComparators;
import com.hospital.booking.model.AppointmentStatus;
import com.hospital.booking.model.OperationResult;
import com.hospital.booking.model.PriorityTier;
import com.hospital.booking.observability.EngineMetricsRegistry;
import com.hospital.booking.observability.HealthReport;
import com.hospital.booking.repository.IndexedRepository;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Production hospital appointment booking coordinator backed by {@link IndexedRepository}.
 * Features O(1) doctor-slot conflict detection via a {@link Set} of booked doctor-slot keys,
 * a live priority-sorted {@link List} view for urgent appointments, Java Stream analytics,
 * and real-time health & operation latency observability.
 */
public final class AppointmentBookingService {

    public static final String IDX_DEPARTMENT = "department";
    public static final String IDX_DOCTOR = "doctorId";
    public static final String IDX_PATIENT = "patientId";
    public static final String IDX_STATUS = "status";
    public static final String IDX_DATE = "date";
    public static final String IDX_DOCTOR_DATE = "doctorDate";
    public static final String VIEW_URGENT_PRIORITY = "urgentPriorityQueue";

    private final BookingConfig config;
    private final IndexedRepository<String, Appointment> repository;
    private final Comparator<Appointment> urgentComparator;
    private final Set<String> bookedDoctorSlotKeys = new HashSet<>();
    private final ReentrantReadWriteLock slotLock = new ReentrantReadWriteLock();
    private final EngineMetricsRegistry metricsRegistry = new EngineMetricsRegistry();

    public AppointmentBookingService(BookingConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.urgentComparator = Comparator
                .comparingInt((Appointment a) ->
                        config.getPriorityWeights().getOrDefault(a.getPriority(), a.getPriority().getRank()))
                .thenComparing(Appointment::getScheduledAt)
                .thenComparing(Appointment::getId);
        this.repository = new IndexedRepository<>(
                String.class,
                Appointment.class,
                Appointment::getId,
                AppointmentComparators.BY_SCHEDULE_THEN_PRIORITY
        );
        registerDefaultIndexesAndViews();
    }

    private void registerDefaultIndexesAndViews() {
        repository.registerIndex(IDX_DEPARTMENT, Appointment::getDepartment);
        repository.registerIndex(IDX_DOCTOR, Appointment::getDoctorId);
        repository.registerIndex(IDX_PATIENT, Appointment::getPatientId);
        repository.registerIndex(IDX_STATUS, Appointment::getStatus);
        repository.registerIndex(IDX_DATE, Appointment::getScheduledDate);
        repository.registerIndex(IDX_DOCTOR_DATE, a -> a.getDoctorId() + "|" + a.getScheduledDate());

        repository.registerSortedView(
                VIEW_URGENT_PRIORITY,
                this::isUrgentActiveAppointment,
                urgentComparator
        );
    }

    private boolean isUrgentActiveAppointment(Appointment appointment) {
        if (appointment == null) {
            return false;
        }
        if (!config.getUrgentPriorityTiers().contains(appointment.getPriority())) {
            return false;
        }
        AppointmentStatus status = appointment.getStatus();
        if (status == AppointmentStatus.CANCELLED || status == AppointmentStatus.NO_SHOW) {
            return false;
        }
        return config.isUrgentIncludeCompleted() || status != AppointmentStatus.COMPLETED;
    }

    public OperationResult<Appointment> book(Appointment appointment) {
        long startNs = System.nanoTime();
        OperationResult<Appointment> result = bookInternal(appointment);
        metricsRegistry.record("book", System.nanoTime() - startNs, result.isSuccess(), result.getErrorCode());
        return result;
    }

    private OperationResult<Appointment> bookInternal(Appointment appointment) {
        if (appointment == null) {
            return OperationResult.fail("ERR_NULL_APPOINTMENT", "appointment", "Appointment must not be null");
        }

        slotLock.writeLock().lock();
        try {
            if (repository.findOptionalById(appointment.getId()).isPresent()) {
                return OperationResult.fail("ERR_DUPLICATE_ID", "id", "Appointment ID already exists: " + appointment.getId());
            }

            OperationResult<Void> policyCheck = validateBookingPoliciesLocked(appointment, null, Collections.emptySet());
            if (policyCheck.isFailure()) {
                return OperationResult.fail(policyCheck.getErrorCode(), policyCheck.getField(), policyCheck.getErrorMessage());
            }

            List<String> keys = generateSlotKeys(
                    appointment.getDoctorId(),
                    appointment.getScheduledAt(),
                    appointment.getDurationMinutes()
            );
            OperationResult<Appointment> saved = repository.save(appointment);
            if (saved.isSuccess() && occupiesSlot(appointment.getStatus())) {
                bookedDoctorSlotKeys.addAll(keys);
            }
            return saved;
        } finally {
            slotLock.writeLock().unlock();
        }
    }

    /**
     * Batch ingestion enforcing config.getMaxBatchSize() and skipping invalid entries without crashing.
     */
    public BatchBookingReport bookBatch(Collection<Appointment> candidates) {
        long startNs = System.nanoTime();
        if (candidates == null) {
            metricsRegistry.record("bookBatch", System.nanoTime() - startNs, false, "ERR_NULL_BATCH");
            return new BatchBookingReport(
                    0,
                    1,
                    List.of(OperationResult.fail("ERR_NULL_BATCH", "candidates", "Appointment batch must not be null"))
            );
        }
        if (candidates.size() > config.getMaxBatchSize()) {
            metricsRegistry.record("bookBatch", System.nanoTime() - startNs, false, "ERR_BATCH_LIMIT");
            return new BatchBookingReport(
                    0,
                    candidates.size(),
                    List.of(OperationResult.fail(
                            "ERR_BATCH_LIMIT",
                            "candidates",
                            "Batch size " + candidates.size() + " exceeds configured maxBatchSize " + config.getMaxBatchSize()
                    ))
            );
        }
        if (candidates.isEmpty()) {
            metricsRegistry.record("bookBatch", System.nanoTime() - startNs, true, null);
            return new BatchBookingReport(0, 0, List.of());
        }

        int booked = 0;
        List<OperationResult<Appointment>> rejections = new ArrayList<>();
        for (Appointment candidate : candidates) {
            OperationResult<Appointment> res = book(candidate);
            if (res.isSuccess()) {
                booked++;
            } else {
                rejections.add(res);
            }
        }
        metricsRegistry.record("bookBatch", System.nanoTime() - startNs, rejections.isEmpty(), rejections.isEmpty() ? null : "ERR_PARTIAL_BATCH");
        return new BatchBookingReport(booked, rejections.size(), Collections.unmodifiableList(rejections));
    }

    /**
     * Fast-path bulk loader for synthetic benchmarking or pre-validated datasets,
     * populating IndexedRepository structures and the bookedDoctorSlotKeys Set.
     */
    public IndexedRepository.BatchSaveResult<Appointment> loadPrevalidatedBulk(Collection<Appointment> appointments) {
        long startNs = System.nanoTime();
        if (appointments == null) {
            IndexedRepository.BatchSaveResult<Appointment> res = repository.saveAll(null);
            metricsRegistry.record("bulkLoad", System.nanoTime() - startNs, false, "ERR_NULL_COLLECTION");
            return res;
        }
        if (appointments.size() > config.getMaxBatchSize()) {
            metricsRegistry.record("bulkLoad", System.nanoTime() - startNs, false, "ERR_BATCH_LIMIT");
            return new IndexedRepository.BatchSaveResult<>(
                    0,
                    appointments.size(),
                    List.of(OperationResult.fail(
                            "ERR_BATCH_LIMIT",
                            "appointments",
                            "Dataset size " + appointments.size() + " exceeds maxBatchSize " + config.getMaxBatchSize()
                    ))
            );
        }
        slotLock.writeLock().lock();
        try {
            IndexedRepository.BatchSaveResult<Appointment> result = repository.saveAll(appointments);
            for (Appointment apt : appointments) {
                if (apt != null && occupiesSlot(apt.getStatus())) {
                    bookedDoctorSlotKeys.addAll(
                            generateSlotKeys(apt.getDoctorId(), apt.getScheduledAt(), apt.getDurationMinutes())
                    );
                }
            }
            metricsRegistry.record("bulkLoad", System.nanoTime() - startNs, true, null);
            return result;
        } finally {
            slotLock.writeLock().unlock();
        }
    }

    public OperationResult<Appointment> updateStatus(String appointmentId, AppointmentStatus nextStatus) {
        long startNs = System.nanoTime();
        OperationResult<Appointment> result = updateStatusInternal(appointmentId, nextStatus);
        metricsRegistry.record("updateStatus", System.nanoTime() - startNs, result.isSuccess(), result.getErrorCode());
        return result;
    }

    private OperationResult<Appointment> updateStatusInternal(String appointmentId, AppointmentStatus nextStatus) {
        if (nextStatus == null) {
            return OperationResult.fail("ERR_INVALID_STATUS", "status", "Target status must not be null");
        }
        slotLock.writeLock().lock();
        try {
            OperationResult<Appointment> existingRes = repository.findById(appointmentId);
            if (existingRes.isFailure()) {
                return existingRes;
            }
            Appointment existing = existingRes.getValueOrThrow();
            if (!existing.getStatus().canTransitionTo(nextStatus)) {
                return OperationResult.fail(
                        "ERR_INVALID_TRANSITION",
                        "status",
                        "Cannot transition appointment " + appointmentId + " from " + existing.getStatus() + " to " + nextStatus
                );
            }
            OperationResult<Appointment> saved = repository.save(existing.withStatus(nextStatus));
            if (saved.isSuccess()) {
                if (!occupiesSlot(nextStatus)) {
                    releaseSlotsForLocked(existing);
                } else if (!occupiesSlot(existing.getStatus())) {
                    bookedDoctorSlotKeys.addAll(
                            generateSlotKeys(existing.getDoctorId(), existing.getScheduledAt(), existing.getDurationMinutes())
                    );
                }
            }
            return saved;
        } finally {
            slotLock.writeLock().unlock();
        }
    }

    public OperationResult<Appointment> reschedule(String appointmentId, LocalDateTime nextScheduledAt, int nextDurationMinutes) {
        long startNs = System.nanoTime();
        OperationResult<Appointment> result = rescheduleInternal(appointmentId, nextScheduledAt, nextDurationMinutes);
        metricsRegistry.record("reschedule", System.nanoTime() - startNs, result.isSuccess(), result.getErrorCode());
        return result;
    }

    private OperationResult<Appointment> rescheduleInternal(String appointmentId, LocalDateTime nextScheduledAt, int nextDurationMinutes) {
        if (nextScheduledAt == null) {
            return OperationResult.fail("ERR_INVALID_INPUT", "scheduledAt", "New timestamp must not be null");
        }
        if (nextDurationMinutes <= 0 || nextDurationMinutes > 480) {
            return OperationResult.fail("ERR_INVALID_DURATION", "durationMinutes", "Duration must be between 1 and 480 minutes");
        }
        slotLock.writeLock().lock();
        try {
            OperationResult<Appointment> existingRes = repository.findById(appointmentId);
            if (existingRes.isFailure()) {
                return existingRes;
            }
            Appointment existing = existingRes.getValueOrThrow();
            if (existing.getStatus() == AppointmentStatus.COMPLETED || existing.getStatus() == AppointmentStatus.CANCELLED) {
                return OperationResult.fail(
                        "ERR_INVALID_STATE",
                        "status",
                        "Cannot reschedule an appointment in status " + existing.getStatus()
                );
            }

            Set<String> ownOldKeys = new HashSet<>(
                    generateSlotKeys(existing.getDoctorId(), existing.getScheduledAt(), existing.getDurationMinutes())
            );
            Appointment updated = existing.withSchedule(nextScheduledAt, nextDurationMinutes);
            OperationResult<Void> policyCheck = validateBookingPoliciesLocked(updated, existing.getId(), ownOldKeys);
            if (policyCheck.isFailure()) {
                return OperationResult.fail(policyCheck.getErrorCode(), policyCheck.getField(), policyCheck.getErrorMessage());
            }

            OperationResult<Appointment> saved = repository.save(updated);
            if (saved.isSuccess()) {
                bookedDoctorSlotKeys.removeAll(ownOldKeys);
                if (occupiesSlot(updated.getStatus())) {
                    bookedDoctorSlotKeys.addAll(
                            generateSlotKeys(updated.getDoctorId(), updated.getScheduledAt(), updated.getDurationMinutes())
                    );
                }
            }
            return saved;
        } finally {
            slotLock.writeLock().unlock();
        }
    }

    public OperationResult<Appointment> deleteAppointment(String appointmentId) {
        long startNs = System.nanoTime();
        slotLock.writeLock().lock();
        try {
            OperationResult<Appointment> deleted = repository.deleteById(appointmentId);
            if (deleted.isSuccess()) {
                releaseSlotsForLocked(deleted.getValueOrThrow());
            }
            metricsRegistry.record("delete", System.nanoTime() - startNs, deleted.isSuccess(), deleted.getErrorCode());
            return deleted;
        } finally {
            slotLock.writeLock().unlock();
        }
    }

    /**
     * Checks in O(1) whether a doctor's quantized slot key is currently occupied in the conflict Set.
     */
    public boolean isDoctorSlotBooked(String doctorId, LocalDateTime slotTime) {
        long startNs = System.nanoTime();
        if (doctorId == null || doctorId.isBlank() || slotTime == null) {
            metricsRegistry.record("slotCheck", System.nanoTime() - startNs, false, "ERR_INVALID_INPUT");
            return false;
        }
        String key = formatSlotKey(doctorId.trim(), quantize(slotTime, config.getSlotGranularityMinutes()));
        slotLock.readLock().lock();
        try {
            boolean booked = bookedDoctorSlotKeys.contains(key);
            metricsRegistry.record("slotCheck", System.nanoTime() - startNs, true, null);
            return booked;
        } finally {
            slotLock.readLock().unlock();
        }
    }

    /**
     * Upfront-validated O(1) per-slot conflict check across all slot buckets covered by [start, start + duration).
     */
    public OperationResult<Boolean> checkDoctorSlotConflict(String doctorId, LocalDateTime start, int durationMinutes) {
        long startNs = System.nanoTime();
        if (doctorId == null || doctorId.isBlank()) {
            metricsRegistry.record("slotCheck", System.nanoTime() - startNs, false, "ERR_INVALID_INPUT");
            return OperationResult.fail("ERR_INVALID_INPUT", "doctorId", "Doctor ID must not be null or blank");
        }
        if (start == null) {
            metricsRegistry.record("slotCheck", System.nanoTime() - startNs, false, "ERR_INVALID_INPUT");
            return OperationResult.fail("ERR_INVALID_INPUT", "scheduledAt", "Start time must not be null");
        }
        if (durationMinutes <= 0 || durationMinutes > 480) {
            metricsRegistry.record("slotCheck", System.nanoTime() - startNs, false, "ERR_INVALID_DURATION");
            return OperationResult.fail("ERR_INVALID_DURATION", "durationMinutes", "Duration must be between 1 and 480 minutes");
        }
        List<String> keys = generateSlotKeys(doctorId.trim(), start, durationMinutes);
        slotLock.readLock().lock();
        try {
            for (String key : keys) {
                if (bookedDoctorSlotKeys.contains(key)) {
                    metricsRegistry.record("slotCheck", System.nanoTime() - startNs, true, null);
                    return OperationResult.ok(true);
                }
            }
            metricsRegistry.record("slotCheck", System.nanoTime() - startNs, true, null);
            return OperationResult.ok(false);
        } finally {
            slotLock.readLock().unlock();
        }
    }

    public Set<String> getBookedDoctorSlotKeys() {
        slotLock.readLock().lock();
        try {
            return Collections.unmodifiableSet(new LinkedHashSet<>(bookedDoctorSlotKeys));
        } finally {
            slotLock.readLock().unlock();
        }
    }

    public int getBookedSlotCount() {
        slotLock.readLock().lock();
        try {
            return bookedDoctorSlotKeys.size();
        } finally {
            slotLock.readLock().unlock();
        }
    }

    /**
     * Returns the live priority-sorted List of urgent active appointments (O(1) cached view).
     */
    public List<Appointment> getUrgentAppointmentsView() {
        long startNs = System.nanoTime();
        List<Appointment> view = repository.getSortedView(VIEW_URGENT_PRIORITY).orElse(Collections.emptyList());
        metricsRegistry.record("urgentView", System.nanoTime() - startNs, true, null);
        return view;
    }

    public OperationResult<List<Appointment>> getUrgentAppointments(int limit) {
        long startNs = System.nanoTime();
        OperationResult<List<Appointment>> res = repository.getSortedViewHead(VIEW_URGENT_PRIORITY, limit);
        metricsRegistry.record("urgentView", System.nanoTime() - startNs, res.isSuccess(), res.getErrorCode());
        return res;
    }

    public OperationResult<List<Appointment>> getUrgentAppointmentsByDepartment(String department) {
        if (department == null || department.isBlank()) {
            return OperationResult.fail("ERR_INVALID_INPUT", "department", "Department must not be null or blank");
        }
        String normalized = department.trim();
        if (!config.getSupportedDepartments().contains(normalized)) {
            return OperationResult.fail(
                    "ERR_UNSUPPORTED_DEPARTMENT",
                    "department",
                    "Department '" + normalized + "' is not configured in supportedDepartments"
            );
        }
        List<Appointment> urgent = getUrgentAppointmentsView();
        List<Appointment> filtered = urgent.stream()
                .filter(apt -> apt.getDepartment().equals(normalized))
                .toList();
        return OperationResult.ok(filtered);
    }

    public OperationResult<Appointment> findById(String id) {
        long startNs = System.nanoTime();
        OperationResult<Appointment> result = repository.findById(id);
        metricsRegistry.record("findById", System.nanoTime() - startNs, result.isSuccess(), result.getErrorCode());
        return result;
    }

    public OperationResult<List<Appointment>> findByDepartment(String department) {
        long startNs = System.nanoTime();
        OperationResult<List<Appointment>> result =
                repository.findByIndexSorted(IDX_DEPARTMENT, department, AppointmentComparators.BY_SCHEDULE_THEN_PRIORITY);
        metricsRegistry.record("findByDepartment", System.nanoTime() - startNs, result.isSuccess(), result.getErrorCode());
        return result;
    }

    public OperationResult<List<Appointment>> findByDoctor(String doctorId) {
        long startNs = System.nanoTime();
        OperationResult<List<Appointment>> result =
                repository.findByIndexSorted(IDX_DOCTOR, doctorId, AppointmentComparators.BY_SCHEDULE_THEN_PRIORITY);
        metricsRegistry.record("findByDoctor", System.nanoTime() - startNs, result.isSuccess(), result.getErrorCode());
        return result;
    }

    public OperationResult<List<Appointment>> findByPatient(String patientId) {
        return repository.findByIndexSorted(IDX_PATIENT, patientId, AppointmentComparators.BY_SCHEDULE_THEN_PRIORITY);
    }

    public OperationResult<List<Appointment>> findByStatus(AppointmentStatus status) {
        if (status == null) {
            return OperationResult.fail("ERR_INVALID_STATUS", "status", "Status filter must not be null");
        }
        return repository.findByIndexSorted(IDX_STATUS, status, urgentComparator);
    }

    public OperationResult<List<Appointment>> findInWindow(LocalDateTime fromInclusive, LocalDateTime toExclusive) {
        long startNs = System.nanoTime();
        if (fromInclusive == null || toExclusive == null) {
            metricsRegistry.record("findInWindow", System.nanoTime() - startNs, false, "ERR_INVALID_RANGE");
            return OperationResult.fail("ERR_INVALID_RANGE", "window", "Window start and end must not be null");
        }
        if (!fromInclusive.isBefore(toExclusive)) {
            metricsRegistry.record("findInWindow", System.nanoTime() - startNs, false, "ERR_INVALID_RANGE");
            return OperationResult.fail("ERR_INVALID_RANGE", "window", "Window start must be strictly before end");
        }
        Appointment low = Appointment.create(
                "\u0000", "P", "P", "D", "Cardiology",
                fromInclusive, 1, AppointmentStatus.SCHEDULED, PriorityTier.EMERGENCY, ""
        ).getValueOrThrow();
        Appointment high = Appointment.create(
                "\u0000", "P", "P", "D", "Cardiology",
                toExclusive, 1, AppointmentStatus.SCHEDULED, PriorityTier.EMERGENCY, ""
        ).getValueOrThrow();
        OperationResult<List<Appointment>> result = repository.findRange(low, high);
        metricsRegistry.record("findInWindow", System.nanoTime() - startNs, result.isSuccess(), result.getErrorCode());
        return result;
    }

    /**
     * Computes Java Stream aggregations across the current repository snapshot.
     */
    public OperationResult<AppointmentAnalytics.AnalyticsReport> computeAnalytics() {
        return computeAnalytics(config.getAnalyticsTopDoctorsLimit());
    }

    public OperationResult<AppointmentAnalytics.AnalyticsReport> computeAnalytics(int topDoctorsLimit) {
        long startNs = System.nanoTime();
        List<Appointment> snapshot = repository.getSortedSnapshot();
        OperationResult<AppointmentAnalytics.AnalyticsReport> report =
                AppointmentAnalytics.summarize(snapshot, config, topDoctorsLimit);
        metricsRegistry.record("analytics", System.nanoTime() - startNs, report.isSuccess(), report.getErrorCode());
        return report;
    }

    /**
     * Evaluates repository invariants, JVM heap headroom, and configured error-rate thresholds.
     */
    public HealthReport checkHealth() {
        slotLock.readLock().lock();
        IndexedRepository.RepositoryMetrics repoMetrics;
        int slotCount;
        int urgentSize;
        try {
            repoMetrics = repository.getMetrics();
            slotCount = bookedDoctorSlotKeys.size();
            urgentSize = repository.getSortedViewSize(VIEW_URGENT_PRIORITY);
        } finally {
            slotLock.readLock().unlock();
        }

        boolean invariantsValid = repoMetrics.totalRecords() == repoMetrics.navigableSetSize()
                && repoMetrics.registeredIndexes() == 6
                && slotCount >= 0
                && urgentSize <= repoMetrics.totalRecords();

        Runtime runtime = Runtime.getRuntime();
        long maxBytes = runtime.maxMemory();
        long totalBytes = runtime.totalMemory();
        long freeBytes = runtime.freeMemory();
        long usedBytes = totalBytes - freeBytes;
        long availableBytes = Math.max(0L, maxBytes - usedBytes);

        long heapUsedMb = usedBytes / (1024L * 1024L);
        long heapMaxMb = maxBytes / (1024L * 1024L);
        long heapFreeMb = availableBytes / (1024L * 1024L);

        double errorRate = metricsRegistry.getErrorRatePercent();

        HealthReport.HealthStatus status = HealthReport.HealthStatus.HEALTHY;
        if (!invariantsValid) {
            status = HealthReport.HealthStatus.UNHEALTHY;
        } else if (errorRate > config.getHealthMaxErrorRatePercent()
                || heapFreeMb < config.getHealthMinFreeMemoryMb()) {
            status = HealthReport.HealthStatus.DEGRADED;
        }

        return new HealthReport(
                status,
                metricsRegistry.getUptimeMs(),
                repoMetrics.totalRecords(),
                repoMetrics.navigableSetSize(),
                slotCount,
                urgentSize,
                repoMetrics.registeredIndexes(),
                invariantsValid,
                metricsRegistry.getTotalOperations(),
                metricsRegistry.getFailedOperations(),
                errorRate,
                heapUsedMb,
                heapMaxMb,
                heapFreeMb,
                metricsRegistry.getOperationTimings(),
                metricsRegistry.getErrorCodeCounts()
        );
    }

    public EngineMetricsRegistry getMetricsRegistry() {
        return metricsRegistry;
    }

    public List<Appointment> getAllSorted(Comparator<? super Appointment> comparator) {
        if (comparator == null) {
            return repository.getSortedSnapshot();
        }
        return repository.getSortedSnapshot(comparator).orElse(repository.getSortedSnapshot());
    }

    public OperationResult<List<Appointment>> getPage(int pageIndex) {
        return repository.getPage(pageIndex, config.getDefaultPageSize());
    }

    public Set<String> getActiveDepartments() {
        return repository.getDistinctIndexValues(IDX_DEPARTMENT, String.class).orElse(Collections.emptySet());
    }

    public Set<AppointmentStatus> getActiveStatuses() {
        return repository.getDistinctIndexValues(IDX_STATUS, AppointmentStatus.class).orElse(Collections.emptySet());
    }

    public Map<AppointmentStatus, Integer> getStatusDistribution() {
        EnumMap<AppointmentStatus, Integer> counts = new EnumMap<>(AppointmentStatus.class);
        for (AppointmentStatus status : AppointmentStatus.values()) {
            int count = repository.findByIndex(IDX_STATUS, status).orElse(Collections.emptyList()).size();
            counts.put(status, count);
        }
        return Collections.unmodifiableMap(counts);
    }

    public IndexedRepository<String, Appointment> getRepository() {
        return repository;
    }

    public BookingConfig getConfig() {
        return config;
    }

    private OperationResult<Void> validateBookingPoliciesLocked(
            Appointment candidate,
            String excludeAppointmentId,
            Set<String> ignoredOwnSlotKeys
    ) {
        if (!config.getSupportedDepartments().contains(candidate.getDepartment())) {
            return OperationResult.fail(
                    "ERR_UNSUPPORTED_DEPARTMENT",
                    "department",
                    "Department '" + candidate.getDepartment() + "' is not configured in supportedDepartments"
            );
        }

        if (config.isEnforceWorkingHours()) {
            LocalTime startTime = candidate.getScheduledAt().toLocalTime();
            LocalTime endTime = candidate.getEndAt().toLocalTime();
            if (startTime.isBefore(config.getWorkingHoursStart())
                    || endTime.isAfter(config.getWorkingHoursEnd())
                    || !candidate.getScheduledAt().toLocalDate().equals(candidate.getEndAt().toLocalDate())) {
                return OperationResult.fail(
                        "ERR_OUTSIDE_WORKING_HOURS",
                        "scheduledAt",
                        "Appointment must fall within working hours "
                                + config.getWorkingHoursStart() + "–" + config.getWorkingHoursEnd()
                );
            }
        }

        if (config.isEnforceSlotConflictSet() && !config.isAllowOverbooking() && occupiesSlot(candidate.getStatus())) {
            List<String> candidateKeys = generateSlotKeys(
                    candidate.getDoctorId(),
                    candidate.getScheduledAt(),
                    candidate.getDurationMinutes()
            );
            for (String key : candidateKeys) {
                if (!ignoredOwnSlotKeys.contains(key) && bookedDoctorSlotKeys.contains(key)) {
                    return OperationResult.fail(
                            "ERR_SLOT_CONFLICT",
                            "scheduledAt",
                            "Doctor slot key already booked in conflict Set: " + key
                    );
                }
            }
        }

        String doctorDateKey = candidate.getDoctorId() + "|" + candidate.getScheduledDate();
        List<Appointment> sameDayDoctorBookings = repository.findByIndex(IDX_DOCTOR_DATE, doctorDateKey)
                .orElse(Collections.emptyList());

        int activeCount = 0;
        for (Appointment existing : sameDayDoctorBookings) {
            if (existing.getId().equals(excludeAppointmentId)) {
                continue;
            }
            if (!occupiesSlot(existing.getStatus())) {
                continue;
            }
            activeCount++;
            if (!config.isAllowOverbooking() && existing.overlaps(candidate)) {
                return OperationResult.fail(
                        "ERR_SLOT_CONFLICT",
                        "scheduledAt",
                        "Doctor " + candidate.getDoctorId() + " already has overlapping appointment " + existing.getId()
                );
            }
        }

        if (activeCount >= config.getMaxAppointmentsPerDoctorPerDay()) {
            return OperationResult.fail(
                    "ERR_DOCTOR_DAILY_LIMIT",
                    "doctorId",
                    "Doctor " + candidate.getDoctorId() + " reached daily limit of " + config.getMaxAppointmentsPerDoctorPerDay()
            );
        }

        return OperationResult.ok(null);
    }

    private void releaseSlotsForLocked(Appointment appointment) {
        List<String> keys = generateSlotKeys(
                appointment.getDoctorId(),
                appointment.getScheduledAt(),
                appointment.getDurationMinutes()
        );
        for (String key : keys) {
            bookedDoctorSlotKeys.remove(key);
        }
    }

    private static boolean occupiesSlot(AppointmentStatus status) {
        return status != AppointmentStatus.CANCELLED && status != AppointmentStatus.NO_SHOW;
    }

    private List<String> generateSlotKeys(String doctorId, LocalDateTime start, int durationMinutes) {
        int granularity = config.getSlotGranularityMinutes();
        LocalDateTime end = start.plusMinutes(durationMinutes);
        LocalDateTime cursor = quantize(start, granularity);
        List<String> keys = new ArrayList<>();
        while (cursor.isBefore(end)) {
            keys.add(formatSlotKey(doctorId, cursor));
            cursor = cursor.plusMinutes(granularity);
        }
        if (keys.isEmpty()) {
            keys.add(formatSlotKey(doctorId, quantize(start, granularity)));
        }
        return keys;
    }

    private static LocalDateTime quantize(LocalDateTime timestamp, int granularityMinutes) {
        int minuteOfDay = timestamp.getHour() * 60 + timestamp.getMinute();
        int bucketMinute = (minuteOfDay / granularityMinutes) * granularityMinutes;
        return timestamp.toLocalDate().atTime(bucketMinute / 60, bucketMinute % 60);
    }

    private static String formatSlotKey(String doctorId, LocalDateTime quantizedTime) {
        return doctorId + "|" + quantizedTime;
    }

    public record BatchBookingReport(
            int bookedCount,
            int rejectedCount,
            List<OperationResult<Appointment>> rejections
    ) {
    }
}
