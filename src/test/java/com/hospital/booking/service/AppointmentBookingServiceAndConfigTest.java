package com.hospital.booking.service;

import com.hospital.booking.config.BookingConfig;
import com.hospital.booking.config.YamlConfigLoader;
import com.hospital.booking.model.Appointment;
import com.hospital.booking.model.AppointmentStatus;
import com.hospital.booking.model.OperationResult;
import com.hospital.booking.model.PriorityTier;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AppointmentBookingServiceAndConfigTest {

    @Test
    void loadsExternalYamlConfigurationAndValidatesAllFields() {
        OperationResult<BookingConfig> loaded = YamlConfigLoader.load(Path.of("config", "booking-config.yml"));
        assertTrue(loaded.isSuccess(), () -> "Expected valid config load, got: " + loaded.getErrorMessage());

        BookingConfig cfg = loaded.getValueOrThrow();
        assertEquals("Meridian Medical Center", cfg.getHospitalName());
        assertTrue(cfg.getSupportedDepartments().contains("Cardiology"));
        assertTrue(cfg.getMaxAppointmentsPerDoctorPerDay() > 0);
        assertTrue(cfg.getWorkingHoursStart().isBefore(cfg.getWorkingHoursEnd()));
    }

    @Test
    void rejectsMalformedMissingAndWrongTypeYamlWithoutCrashing() {
        assertEquals("ERR_CONFIG_NOT_FOUND", YamlConfigLoader.load(Path.of("config", "does-not-exist.yml")).getErrorCode());
        assertEquals("ERR_CONFIG_EMPTY", YamlConfigLoader.parseYamlString("   ").getErrorCode());
        assertEquals("ERR_CONFIG_YAML", YamlConfigLoader.parseYamlString("hospitalName: [broken: yaml: :::").getErrorCode());
        assertEquals("ERR_CONFIG_TYPE", YamlConfigLoader.parseYamlString("- just\n- a\n- list\n").getErrorCode());

        String wrongTypesYaml = """
                hospitalName: "Test Hospital"
                defaultPageSize: "twenty-five"
                maxBatchSize: 1000
                maxAppointmentsPerDoctorPerDay: 10
                slotDurationMinutes: 30
                allowOverbooking: false
                enforceWorkingHours: true
                workingHoursStart: "08:00"
                workingHoursEnd: "18:00"
                benchmarkDatasetSize: 100
                benchmarkLookupIterations: 50
                supportedDepartments: ["Cardiology"]
                priorityWeights:
                  EMERGENCY: 1
                  URGENT: 2
                  ROUTINE: 3
                  FOLLOW_UP: 4
                """;
        OperationResult<BookingConfig> badTypeRes = YamlConfigLoader.parseYamlString(wrongTypesYaml);
        assertTrue(badTypeRes.isFailure());
        assertEquals("ERR_CONFIG_TYPE", badTypeRes.getErrorCode());
        assertEquals("defaultPageSize", badTypeRes.getField());

        String invertedHoursYaml = wrongTypesYaml
                .replace("defaultPageSize: \"twenty-five\"", "defaultPageSize: 25")
                .replace("workingHoursStart: \"08:00\"", "workingHoursStart: \"19:00\"");
        OperationResult<BookingConfig> hoursRes = YamlConfigLoader.parseYamlString(invertedHoursYaml);
        assertTrue(hoursRes.isFailure());
        assertEquals("ERR_CONFIG_VALIDATION", hoursRes.getErrorCode());
    }

    @Test
    void enforcesDepartmentWorkingHoursOverlapQuotaAndStateTransitions() {
        BookingConfig cfg = new BookingConfig(
                "Test Clinic",
                10,
                1000,
                2,
                30,
                false,
                true,
                LocalTime.of(8, 0),
                LocalTime.of(17, 0),
                100,
                50,
                Set.of("Cardiology", "Neurology"),
                Map.of(
                        PriorityTier.EMERGENCY, 1,
                        PriorityTier.URGENT, 2,
                        PriorityTier.ROUTINE, 3,
                        PriorityTier.FOLLOW_UP, 4
                )
        );
        AppointmentBookingService service = new AppointmentBookingService(cfg);
        LocalDateTime day = LocalDateTime.of(2026, 9, 10, 9, 0);

        // Unsupported department
        Appointment badDept = Appointment.create("APT-1", "PAT-1", "Alice", "DOC-1", "Astrology",
                day, 30, AppointmentStatus.SCHEDULED, PriorityTier.ROUTINE, "").getValueOrThrow();
        assertEquals("ERR_UNSUPPORTED_DEPARTMENT", service.book(badDept).getErrorCode());

        // Outside working hours
        Appointment tooEarly = Appointment.create("APT-2", "PAT-1", "Alice", "DOC-1", "Cardiology",
                day.withHour(6), 30, AppointmentStatus.SCHEDULED, PriorityTier.ROUTINE, "").getValueOrThrow();
        assertEquals("ERR_OUTSIDE_WORKING_HOURS", service.book(tooEarly).getErrorCode());

        // Valid booking 1
        Appointment valid1 = Appointment.create("APT-3", "PAT-1", "Alice", "DOC-1", "Cardiology",
                day, 30, AppointmentStatus.SCHEDULED, PriorityTier.URGENT, "").getValueOrThrow();
        assertTrue(service.book(valid1).isSuccess());

        // Overlap rejection
        Appointment overlap = Appointment.create("APT-4", "PAT-2", "Bob", "DOC-1", "Cardiology",
                day.plusMinutes(15), 30, AppointmentStatus.SCHEDULED, PriorityTier.ROUTINE, "").getValueOrThrow();
        assertEquals("ERR_SLOT_CONFLICT", service.book(overlap).getErrorCode());

        // Valid booking 2 (non-overlapping)
        Appointment valid2 = Appointment.create("APT-5", "PAT-2", "Bob", "DOC-1", "Cardiology",
                day.plusHours(1), 30, AppointmentStatus.SCHEDULED, PriorityTier.ROUTINE, "").getValueOrThrow();
        assertTrue(service.book(valid2).isSuccess());

        // Daily limit (maxAppointmentsPerDoctorPerDay = 2)
        Appointment thirdSameDay = Appointment.create("APT-6", "PAT-3", "Cara", "DOC-1", "Cardiology",
                day.plusHours(2), 30, AppointmentStatus.SCHEDULED, PriorityTier.ROUTINE, "").getValueOrThrow();
        assertEquals("ERR_DOCTOR_DAILY_LIMIT", service.book(thirdSameDay).getErrorCode());

        // Valid state transitions vs invalid transitions
        assertTrue(service.updateStatus("APT-3", AppointmentStatus.CHECKED_IN).isSuccess());
        assertTrue(service.updateStatus("APT-3", AppointmentStatus.IN_PROGRESS).isSuccess());
        assertTrue(service.updateStatus("APT-3", AppointmentStatus.COMPLETED).isSuccess());
        assertEquals("ERR_INVALID_TRANSITION", service.updateStatus("APT-3", AppointmentStatus.SCHEDULED).getErrorCode());

        // Mixed batch reporting
        Appointment valid3 = Appointment.create("APT-7", "PAT-4", "Dan", "DOC-2", "Neurology",
                day, 30, AppointmentStatus.SCHEDULED, PriorityTier.EMERGENCY, "").getValueOrThrow();
        AppointmentBookingService.BatchBookingReport batchReport = service.bookBatch(List.of(valid3, overlap));
        assertEquals(1, batchReport.bookedCount());
        assertEquals(1, batchReport.rejectedCount());
    }

    @Test
    void detectsAndReleasesDoctorSlotConflictsViaBookedSlotSet() {
        BookingConfig cfg = BookingConfig.defaults();
        AppointmentBookingService service = new AppointmentBookingService(cfg);
        LocalDateTime nineAm = LocalDateTime.of(2026, 11, 4, 9, 0);

        // Book 60-minute slot at 09:00 with 15-min granularity -> occupies 09:00, 09:15, 09:30, 09:45
        Appointment hourLong = Appointment.create("APT-201", "PAT-1", "Mia", "DOC-50", "Cardiology",
                nineAm, 60, AppointmentStatus.SCHEDULED, PriorityTier.ROUTINE, "Full workup").getValueOrThrow();
        assertTrue(service.book(hourLong).isSuccess());
        assertEquals(4, service.getBookedSlotCount());
        assertTrue(service.isDoctorSlotBooked("DOC-50", nineAm));
        assertTrue(service.isDoctorSlotBooked("DOC-50", nineAm.plusMinutes(30)));
        assertFalse(service.isDoctorSlotBooked("DOC-50", nineAm.plusMinutes(60)));

        // Non-crashing invalid inputs on slot check helpers
        assertFalse(service.isDoctorSlotBooked(null, nineAm));
        assertFalse(service.isDoctorSlotBooked("  ", nineAm));
        assertFalse(service.isDoctorSlotBooked("DOC-50", null));
        assertEquals("ERR_INVALID_INPUT", service.checkDoctorSlotConflict(" ", nineAm, 30).getErrorCode());
        assertEquals("ERR_INVALID_DURATION", service.checkDoctorSlotConflict("DOC-50", nineAm, -10).getErrorCode());
        assertTrue(service.checkDoctorSlotConflict("DOC-50", nineAm.plusMinutes(45), 30).getValueOrThrow());

        // Booking overlapping 09:45 slot is rejected by bookedDoctorSlotKeys Set
        Appointment overlapping = Appointment.create("APT-202", "PAT-2", "Noah", "DOC-50", "Cardiology",
                nineAm.plusMinutes(45), 30, AppointmentStatus.SCHEDULED, PriorityTier.URGENT, "").getValueOrThrow();
        OperationResult<Appointment> conflict = service.book(overlapping);
        assertTrue(conflict.isFailure());
        assertEquals("ERR_SLOT_CONFLICT", conflict.getErrorCode());

        // Cancel APT-201 -> releases its 4 slot keys from the Set so APT-202 succeeds
        assertTrue(service.updateStatus("APT-201", AppointmentStatus.CANCELLED).isSuccess());
        assertEquals(0, service.getBookedSlotCount());
        assertFalse(service.isDoctorSlotBooked("DOC-50", nineAm.plusMinutes(45)));
        assertTrue(service.book(overlapping).isSuccess());

        // Reschedule APT-202 from 09:45 to 11:00 -> old slot keys released, new ones reserved
        assertTrue(service.reschedule("APT-202", nineAm.plusHours(2), 30).isSuccess());
        assertFalse(service.isDoctorSlotBooked("DOC-50", nineAm.plusMinutes(45)));
        assertTrue(service.isDoctorSlotBooked("DOC-50", nineAm.plusHours(2)));
    }

    @Test
    void maintainsUrgentPrioritySortedListViewAndValidatesNewConfigFields() {
        String customYaml = """
                hospitalName: "Urgent Test Hospital"
                defaultPageSize: 10
                maxBatchSize: 1000
                maxAppointmentsPerDoctorPerDay: 20
                slotDurationMinutes: 30
                slotGranularityMinutes: 15
                enforceSlotConflictSet: true
                allowOverbooking: false
                enforceWorkingHours: true
                workingHoursStart: "07:00"
                workingHoursEnd: "20:00"
                benchmarkDatasetSize: 100
                benchmarkLookupIterations: 50
                urgentIncludeCompleted: false
                urgentPriorityTiers:
                  - "EMERGENCY"
                  - "URGENT"
                supportedDepartments:
                  - "Emergency"
                  - "Cardiology"
                priorityWeights:
                  EMERGENCY: 1
                  URGENT: 2
                  ROUTINE: 3
                  FOLLOW_UP: 4
                """;
        BookingConfig cfg = YamlConfigLoader.parseYamlString(customYaml).getValueOrThrow();
        AppointmentBookingService service = new AppointmentBookingService(cfg);

        // Empty urgent view & non-crashing invalid limits/departments
        assertTrue(service.getUrgentAppointmentsView().isEmpty());
        assertEquals("ERR_INVALID_LIMIT", service.getUrgentAppointments(0).getErrorCode());
        assertEquals("ERR_UNSUPPORTED_DEPARTMENT", service.getUrgentAppointmentsByDepartment("Astrology").getErrorCode());

        LocalDateTime day = LocalDateTime.of(2026, 11, 5, 10, 0);
        Appointment routine = Appointment.create("APT-1", "P1", "Routine Patient", "D1", "Cardiology",
                day, 30, AppointmentStatus.SCHEDULED, PriorityTier.ROUTINE, "").getValueOrThrow();
        Appointment urgentLater = Appointment.create("APT-2", "P2", "Urgent Later", "D2", "Cardiology",
                day.plusHours(2), 30, AppointmentStatus.SCHEDULED, PriorityTier.URGENT, "").getValueOrThrow();
        Appointment emergency = Appointment.create("APT-3", "P3", "Emergency Case", "D3", "Emergency",
                day.plusHours(3), 30, AppointmentStatus.CHECKED_IN, PriorityTier.EMERGENCY, "").getValueOrThrow();
        Appointment urgentEarlier = Appointment.create("APT-4", "P4", "Urgent Earlier", "D4", "Emergency",
                day.plusHours(1), 30, AppointmentStatus.SCHEDULED, PriorityTier.URGENT, "").getValueOrThrow();

        service.bookBatch(List.of(routine, urgentLater, emergency, urgentEarlier));

        // Expected order: APT-3 (EMERGENCY), APT-4 (URGENT 11:00), APT-2 (URGENT 12:00); APT-1 (ROUTINE) excluded
        List<Appointment> urgentQueue = service.getUrgentAppointmentsView();
        assertEquals(List.of("APT-3", "APT-4", "APT-2"), urgentQueue.stream().map(Appointment::getId).toList());
        assertEquals(2, service.getUrgentAppointments(2).getValueOrThrow().size());
        assertEquals(List.of("APT-3", "APT-4"),
                service.getUrgentAppointmentsByDepartment("Emergency").getValueOrThrow().stream().map(Appointment::getId).toList());

        // Complete APT-3 -> excluded from active urgent view
        service.updateStatus("APT-3", AppointmentStatus.IN_PROGRESS);
        service.updateStatus("APT-3", AppointmentStatus.COMPLETED);
        assertEquals(List.of("APT-4", "APT-2"),
                service.getUrgentAppointmentsView().stream().map(Appointment::getId).toList());

        // Invalid new config fields fail gracefully
        assertEquals("ERR_CONFIG_TYPE",
                YamlConfigLoader.parseYamlString(customYaml.replace("slotGranularityMinutes: 15", "slotGranularityMinutes: \"fast\"")).getErrorCode());
        assertEquals("ERR_INVALID_PRIORITY",
                YamlConfigLoader.parseYamlString(customYaml.replace("- \"URGENT\"", "- \"CRITICAL_X\"")).getErrorCode());
    }
}
