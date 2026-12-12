package com.hospital.booking.cli;

import com.hospital.booking.analytics.AppointmentAnalytics;
import com.hospital.booking.benchmark.BenchmarkRunner;
import com.hospital.booking.config.BookingConfig;
import com.hospital.booking.config.YamlConfigLoader;
import com.hospital.booking.model.Appointment;
import com.hospital.booking.model.AppointmentComparators;
import com.hospital.booking.model.AppointmentStatus;
import com.hospital.booking.model.OperationResult;
import com.hospital.booking.model.PriorityTier;
import com.hospital.booking.observability.EngineMetricsRegistry;
import com.hospital.booking.observability.HealthReport;
import com.hospital.booking.repository.IndexedRepository;
import com.hospital.booking.service.AppointmentBookingService;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Executable CLI entrypoint for the Hospital Appointment Booking System.
 */
public final class HospitalBookingApp {

    private HospitalBookingApp() {
    }

    public static void main(String[] args) {
        String command = "all";
        Path configPath = Path.of("config", "booking-config.yml");
        boolean jsonOutput = false;
        Integer overrideSize = null;
        Integer overrideIterations = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "demo", "benchmark", "validate-config", "analytics", "health", "all" -> command = arg;
                case "--json" -> jsonOutput = true;
                case "--config" -> {
                    if (i + 1 < args.length) {
                        configPath = Path.of(args[++i]);
                    } else {
                        printErrorAndExit(jsonOutput, "ERR_CLI_ARGS", "Missing path after --config");
                        return;
                    }
                }
                case "--size" -> {
                    if (i + 1 < args.length) {
                        overrideSize = parsePositiveInt(args[++i]);
                        if (overrideSize == null) {
                            printErrorAndExit(jsonOutput, "ERR_CLI_ARGS", "Invalid integer for --size");
                            return;
                        }
                    }
                }
                case "--iterations" -> {
                    if (i + 1 < args.length) {
                        overrideIterations = parsePositiveInt(args[++i]);
                        if (overrideIterations == null) {
                            printErrorAndExit(jsonOutput, "ERR_CLI_ARGS", "Invalid integer for --iterations");
                            return;
                        }
                    }
                }
                case "--help", "-h" -> {
                    printUsage();
                    return;
                }
                default -> {
                    printErrorAndExit(jsonOutput, "ERR_CLI_ARGS", "Unknown argument: " + arg);
                    return;
                }
            }
        }

        OperationResult<BookingConfig> configRes = YamlConfigLoader.load(configPath);
        if (configRes.isFailure()) {
            if ("validate-config".equals(command)) {
                if (jsonOutput) {
                    System.out.printf(
                            Locale.US,
                            "{\"valid\":false,\"errorCode\":\"%s\",\"field\":\"%s\",\"message\":\"%s\"}%n",
                            escapeJson(configRes.getErrorCode()),
                            escapeJson(configRes.getField()),
                            escapeJson(configRes.getErrorMessage())
                    );
                } else {
                    System.err.println("Config validation failed: " + configRes.getErrorMessage());
                }
                System.exit(1);
                return;
            }
            if (!jsonOutput) {
                System.out.println("[WARN] Falling back to built-in default config (" + configRes.getErrorMessage() + ")");
            }
            configRes = OperationResult.ok(BookingConfig.defaults());
        }

        BookingConfig config = configRes.getValueOrThrow();

        switch (command) {
            case "validate-config" -> {
                if (jsonOutput) {
                    System.out.printf(
                            Locale.US,
                            "{\"valid\":true,\"hospitalName\":\"%s\",\"departments\":%d,\"defaultPageSize\":%d,\"maxAppointmentsPerDoctorPerDay\":%d,\"benchmarkDatasetSize\":%d}%n",
                            escapeJson(config.getHospitalName()),
                            config.getSupportedDepartments().size(),
                            config.getDefaultPageSize(),
                            config.getMaxAppointmentsPerDoctorPerDay(),
                            config.getBenchmarkDatasetSize()
                    );
                } else {
                    System.out.println("Configuration valid: " + config.getHospitalName()
                            + " | Departments: " + config.getSupportedDepartments());
                }
            }
            case "demo" -> runDemo(config, jsonOutput);
            case "analytics" -> runAnalytics(config, jsonOutput);
            case "health" -> runHealth(config, jsonOutput);
            case "benchmark" -> {
                int size = overrideSize != null ? overrideSize : config.getBenchmarkDatasetSize();
                int iters = overrideIterations != null ? overrideIterations : config.getBenchmarkLookupIterations();
                BenchmarkRunner.BenchmarkReport report = BenchmarkRunner.run(config, size, iters);
                System.out.println(jsonOutput ? report.toJson() : report.toPrettyText());
            }
            case "all" -> {
                runDemo(config, false);
                System.out.println();
                int size = overrideSize != null ? overrideSize : config.getBenchmarkDatasetSize();
                int iters = overrideIterations != null ? overrideIterations : config.getBenchmarkLookupIterations();
                BenchmarkRunner.BenchmarkReport report = BenchmarkRunner.run(config, size, iters);
                System.out.println(report.toPrettyText());
            }
            default -> printUsage();
        }
    }

    private static AppointmentBookingService buildSeededService(BookingConfig config) {
        AppointmentBookingService service = new AppointmentBookingService(config);
        LocalDateTime day = LocalDateTime.of(2026, 6, 15, 9, 0);

        List<Appointment> seed = List.of(
                Appointment.create("APT-1001", "PAT-501", "Elena Rostova", "DOC-101", "Cardiology",
                        day, 30, AppointmentStatus.SCHEDULED, PriorityTier.URGENT, "ECG follow-up").getValueOrThrow(),
                Appointment.create("APT-1002", "PAT-502", "Marcus Vance", "DOC-101", "Cardiology",
                        day.plusMinutes(45), 30, AppointmentStatus.CHECKED_IN, PriorityTier.ROUTINE, "Annual stress test").getValueOrThrow(),
                Appointment.create("APT-1003", "PAT-503", "Priya Nair", "DOC-204", "Neurology",
                        day.minusMinutes(30), 45, AppointmentStatus.IN_PROGRESS, PriorityTier.EMERGENCY, "Acute migraine consult").getValueOrThrow(),
                Appointment.create("APT-1004", "PAT-504", "Liam O'Connor", "DOC-309", "Orthopedics",
                        day.plusHours(2), 30, AppointmentStatus.SCHEDULED, PriorityTier.FOLLOW_UP, "Post-op knee check").getValueOrThrow(),
                Appointment.create("APT-1005", "PAT-505", "Sofia Chen", "DOC-204", "Neurology",
                        day.plusHours(3), 30, AppointmentStatus.COMPLETED, PriorityTier.ROUTINE, "Follow-up imaging review").getValueOrThrow()
        );

        service.bookBatch(seed);
        return service;
    }

    private static void runAnalytics(BookingConfig config, boolean jsonOutput) {
        AppointmentBookingService service = buildSeededService(config);
        AppointmentAnalytics.AnalyticsReport report = service.computeAnalytics().getValueOrThrow();
        if (jsonOutput) {
            StringBuilder sb = new StringBuilder();
            appendAnalyticsJson(sb, report);
            System.out.println(sb);
        } else {
            System.out.println("=== Stream Analytics Report (" + config.getHospitalName() + ") ===");
            System.out.println("Total appointments   : " + report.totalAppointments());
            System.out.println("Active urgent cases  : " + report.activeUrgentCount());
            System.out.printf(Locale.US, "Duration stats (min) : min=%d, avg=%.1f, max=%d, total=%d%n",
                    report.durationSummary().minMinutes(),
                    report.durationSummary().averageMinutes(),
                    report.durationSummary().maxMinutes(),
                    report.durationSummary().totalMinutes());
            System.out.println("By department        : " + report.byDepartment().keySet());
            System.out.println("Top doctors          : " + report.topBusiestDoctors());
        }
    }

    private static void runHealth(BookingConfig config, boolean jsonOutput) {
        AppointmentBookingService service = buildSeededService(config);
        // Exercise reads and conflict check to populate live timing metrics
        service.findById("APT-1001");
        service.findByDepartment("Cardiology");
        service.getUrgentAppointmentsView();
        service.isDoctorSlotBooked("DOC-101", LocalDateTime.of(2026, 6, 15, 9, 0));
        service.computeAnalytics();

        HealthReport health = service.checkHealth();
        if (jsonOutput) {
            StringBuilder sb = new StringBuilder();
            appendHealthJson(sb, health);
            System.out.println(sb);
        } else {
            System.out.println("=== Engine Health & Timing Metrics ===");
            System.out.println("Health status      : " + health.status());
            System.out.println("Invariants valid   : " + health.invariantsValid());
            System.out.println("Total operations   : " + health.totalOperations() + " (errors: " + health.failedOperations() + ")");
            System.out.printf(Locale.US, "Heap (MB)          : used=%d, free=%d, max=%d%n",
                    health.heapUsedMb(), health.heapFreeMb(), health.heapMaxMb());
            System.out.println("Operation timings  : " + health.operationTimings().keySet());
        }
    }

    private static void runDemo(BookingConfig config, boolean jsonOutput) {
        AppointmentBookingService service = buildSeededService(config);
        LocalDateTime day = LocalDateTime.of(2026, 6, 15, 9, 0);

        // Exercise lookup & non-crashing upfront checks for invalid / overlapping / wrong-type input
        service.findById("APT-1001");
        service.findByDepartment("Cardiology");
        Appointment conflict = Appointment.create("APT-9001", "PAT-999", "Conflict Case", "DOC-101", "Cardiology",
                day.plusMinutes(15), 30, AppointmentStatus.SCHEDULED, PriorityTier.ROUTINE, "Overlaps APT-1001").getValueOrThrow();
        OperationResult<Appointment> conflictResult = service.book(conflict);
        OperationResult<Appointment> wrongTypeSave = service.getRepository().saveUntyped("NOT_AN_APPOINTMENT");
        OperationResult<Appointment> wrongTypeLookup = service.getRepository().findByIdUntyped(12345);

        List<Appointment> byPriority = service.getAllSorted(AppointmentComparators.BY_PRIORITY_THEN_SCHEDULE);
        List<Appointment> urgentQueue = service.getUrgentAppointmentsView();
        AppointmentAnalytics.AnalyticsReport analytics = service.computeAnalytics().getValueOrThrow();
        HealthReport health = service.checkHealth();
        IndexedRepository.RepositoryMetrics metrics = service.getRepository().getMetrics();

        if (jsonOutput) {
            StringBuilder sb = new StringBuilder();
            sb.append("{");
            sb.append("\"hospitalName\":\"").append(escapeJson(config.getHospitalName())).append("\",");
            sb.append("\"bookedCount\":").append(metrics.totalRecords()).append(",");
            sb.append("\"activeDepartments\":").append(service.getActiveDepartments().size()).append(",");
            sb.append("\"bookedSlotCount\":").append(service.getBookedSlotCount()).append(",");
            sb.append("\"urgentQueueCount\":").append(urgentQueue.size()).append(",");
            sb.append("\"totalRecords\":").append(metrics.totalRecords()).append(",");
            sb.append("\"conflictGuardCode\":\"").append(escapeJson(conflictResult.getErrorCode())).append("\",");
            sb.append("\"wrongTypeSaveCode\":\"").append(escapeJson(wrongTypeSave.getErrorCode())).append("\",");
            sb.append("\"wrongTypeLookupCode\":\"").append(escapeJson(wrongTypeLookup.getErrorCode())).append("\",");
            sb.append("\"appointments\":[");
            appendAppointmentsJson(sb, byPriority);
            sb.append("],\"urgentQueue\":[");
            appendAppointmentsJson(sb, urgentQueue);
            sb.append("],\"analytics\":");
            appendAnalyticsJson(sb, analytics);
            sb.append(",\"health\":");
            appendHealthJson(sb, health);
            sb.append("}");
            System.out.println(sb);
        } else {
            System.out.println("=== " + config.getHospitalName() + " — Appointment Booking Engine ===");
            System.out.println("Seeded appointments      : " + metrics.totalRecords() + " booked");
            System.out.println("Active departments (Set) : " + service.getActiveDepartments());
            System.out.println("Active statuses (Set)    : " + service.getActiveStatuses());
            System.out.println("Booked doctor slots (Set): " + service.getBookedSlotCount() + " quantized keys");
            System.out.println("Urgent priority view     : " + urgentQueue.size() + " active urgent/emergency cases");
            for (Appointment a : urgentQueue) {
                System.out.printf("  [URGENT] %-8s | %-10s | %-11s | %-14s | %-16s | %s%n",
                        a.getId(), a.getPriority(), a.getStatus(), a.getDepartment(), a.getPatientName(), a.getScheduledAt());
            }
            System.out.println("Priority-sorted queue    :");
            for (Appointment a : byPriority) {
                System.out.printf("  %-8s | %-10s | %-11s | %-14s | %-16s | %s%n",
                        a.getId(), a.getPriority(), a.getStatus(), a.getDepartment(), a.getPatientName(), a.getScheduledAt());
            }
            System.out.println("Stream Analytics summary : departments=" + analytics.byDepartment().size()
                    + ", urgentActive=" + analytics.activeUrgentCount()
                    + ", avgDuration=" + String.format(Locale.US, "%.1f min", analytics.durationSummary().averageMinutes()));
            System.out.println("Observability Health     : " + health.status()
                    + " | ops=" + health.totalOperations()
                    + " | invariantsValid=" + health.invariantsValid());
            System.out.println("Non-crashing safety checks:");
            System.out.println("  Slot overlap check     : " + conflictResult.getErrorCode() + " -> " + conflictResult.getErrorMessage());
            System.out.println("  Wrong-type save guard  : " + wrongTypeSave.getErrorCode() + " -> " + wrongTypeSave.getErrorMessage());
            System.out.println("  Wrong-type ID guard    : " + wrongTypeLookup.getErrorCode() + " -> " + wrongTypeLookup.getErrorMessage());
            Map<AppointmentStatus, Integer> dist = service.getStatusDistribution();
            System.out.println("Status distribution Map  : " + dist);
        }
    }

    private static void appendAppointmentsJson(StringBuilder sb, List<Appointment> items) {
        for (int i = 0; i < items.size(); i++) {
            Appointment a = items.get(i);
            if (i > 0) sb.append(",");
            sb.append("{")
                    .append("\"id\":\"").append(escapeJson(a.getId())).append("\",")
                    .append("\"patientId\":\"").append(escapeJson(a.getPatientId())).append("\",")
                    .append("\"patientName\":\"").append(escapeJson(a.getPatientName())).append("\",")
                    .append("\"doctorId\":\"").append(escapeJson(a.getDoctorId())).append("\",")
                    .append("\"department\":\"").append(escapeJson(a.getDepartment())).append("\",")
                    .append("\"scheduledAt\":\"").append(a.getScheduledAt()).append("\",")
                    .append("\"durationMinutes\":").append(a.getDurationMinutes()).append(",")
                    .append("\"status\":\"").append(a.getStatus()).append("\",")
                    .append("\"priority\":\"").append(a.getPriority()).append("\",")
                    .append("\"notes\":\"").append(escapeJson(a.getNotes())).append("\"")
                    .append("}");
        }
    }

    private static void appendAnalyticsJson(StringBuilder sb, AppointmentAnalytics.AnalyticsReport report) {
        sb.append("{")
                .append("\"totalAppointments\":").append(report.totalAppointments()).append(",")
                .append("\"parallelStreamUsed\":").append(report.parallelStreamUsed()).append(",")
                .append("\"activeUrgentCount\":").append(report.activeUrgentCount()).append(",")
                .append("\"nonUrgentOrInactiveCount\":").append(report.nonUrgentOrInactiveCount()).append(",")
                .append(String.format(
                        Locale.US,
                        "\"durationSummary\":{\"minMinutes\":%d,\"maxMinutes\":%d,\"totalMinutes\":%d,\"averageMinutes\":%.2f},",
                        report.durationSummary().minMinutes(),
                        report.durationSummary().maxMinutes(),
                        report.durationSummary().totalMinutes(),
                        report.durationSummary().averageMinutes()
                ));

        sb.append("\"byDepartment\":[");
        int dIdx = 0;
        for (AppointmentAnalytics.DepartmentSummary ds : report.byDepartment().values()) {
            if (dIdx++ > 0) sb.append(",");
            sb.append(String.format(
                    Locale.US,
                    "{\"department\":\"%s\",\"totalCount\":%d,\"urgentCount\":%d,\"activeCount\":%d,\"completedCount\":%d,\"cancelledCount\":%d,\"totalDurationMinutes\":%d,\"averageDurationMinutes\":%.2f}",
                    escapeJson(ds.department()),
                    ds.totalCount(),
                    ds.urgentCount(),
                    ds.activeCount(),
                    ds.completedCount(),
                    ds.cancelledCount(),
                    ds.totalDurationMinutes(),
                    ds.averageDurationMinutes()
            ));
        }
        sb.append("],\"topBusiestDoctors\":[");
        for (int i = 0; i < report.topBusiestDoctors().size(); i++) {
            AppointmentAnalytics.DoctorUtilizationSummary doc = report.topBusiestDoctors().get(i);
            if (i > 0) sb.append(",");
            sb.append(String.format(
                    Locale.US,
                    "{\"doctorId\":\"%s\",\"bookedCount\":%d,\"totalMinutes\":%d,\"dailyCapacityRatio\":%.4f,\"urgentCases\":%d}",
                    escapeJson(doc.doctorId()),
                    doc.bookedCount(),
                    doc.totalMinutes(),
                    doc.dailyCapacityRatio(),
                    doc.urgentCases()
            ));
        }
        sb.append("]}");
    }

    private static void appendHealthJson(StringBuilder sb, HealthReport health) {
        sb.append("{")
                .append("\"status\":\"").append(health.status()).append("\",")
                .append("\"uptimeMs\":").append(health.uptimeMs()).append(",")
                .append("\"totalRecords\":").append(health.totalRecords()).append(",")
                .append("\"navigableSetSize\":").append(health.navigableSetSize()).append(",")
                .append("\"bookedSlotKeys\":").append(health.bookedSlotKeys()).append(",")
                .append("\"urgentQueueSize\":").append(health.urgentQueueSize()).append(",")
                .append("\"registeredIndexes\":").append(health.registeredIndexes()).append(",")
                .append("\"invariantsValid\":").append(health.invariantsValid()).append(",")
                .append("\"totalOperations\":").append(health.totalOperations()).append(",")
                .append("\"failedOperations\":").append(health.failedOperations()).append(",")
                .append(String.format(Locale.US, "\"errorRatePercent\":%.2f,", health.errorRatePercent()))
                .append("\"heapUsedMb\":").append(health.heapUsedMb()).append(",")
                .append("\"heapMaxMb\":").append(health.heapMaxMb()).append(",")
                .append("\"heapFreeMb\":").append(health.heapFreeMb()).append(",");

        sb.append("\"operationTimings\":[");
        int tIdx = 0;
        for (EngineMetricsRegistry.OperationTimingSnapshot t : health.operationTimings().values()) {
            if (tIdx++ > 0) sb.append(",");
            sb.append(String.format(
                    Locale.US,
                    "{\"operation\":\"%s\",\"count\":%d,\"errors\":%d,\"minNs\":%.1f,\"avgNs\":%.1f,\"p95Ns\":%.1f,\"p99Ns\":%.1f,\"maxNs\":%.1f,\"totalMs\":%.3f}",
                    escapeJson(t.operation()),
                    t.count(),
                    t.errors(),
                    t.minNs(),
                    t.avgNs(),
                    t.p95Ns(),
                    t.p99Ns(),
                    t.maxNs(),
                    t.totalMs()
            ));
        }
        sb.append("],\"errorCodeCounts\":{");
        int eIdx = 0;
        for (Map.Entry<String, Long> entry : health.errorCodeCounts().entrySet()) {
            if (eIdx++ > 0) sb.append(",");
            sb.append("\"").append(escapeJson(entry.getKey())).append("\":").append(entry.getValue());
        }
        sb.append("}}");
    }

    private static Integer parsePositiveInt(String raw) {
        try {
            int val = Integer.parseInt(raw);
            return val > 0 ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static void printErrorAndExit(boolean jsonOutput, String code, String message) {
        if (jsonOutput) {
            System.out.printf("{\"errorCode\":\"%s\",\"message\":\"%s\"}%n", escapeJson(code), escapeJson(message));
        } else {
            System.err.println(code + ": " + message);
        }
        System.exit(1);
    }

    private static String escapeJson(String input) {
        if (input == null) {
            return "";
        }
        return input.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void printUsage() {
        System.out.println("""
                Hospital Appointment Booking Engine
                Usage:
                  java -jar target/hospital-booking-engine.jar [command] [options]
                Commands:
                  all               Run interactive demo + benchmark suite (default)
                  demo              Run booking engine demo with analytics, health & safety checks
                  analytics         Run Java Streams analytics summary
                  health            Print engine health & timing observability metrics
                  benchmark         Run IndexedRepository & concurrency stress benchmark
                  validate-config   Validate external YAML configuration
                Options:
                  --config <path>   Path to YAML config (default: config/booking-config.yml)
                  --size <N>        Override benchmark dataset size
                  --iterations <K>  Override lookup iterations
                  --json            Emit machine-readable JSON output
                """);
    }
}
