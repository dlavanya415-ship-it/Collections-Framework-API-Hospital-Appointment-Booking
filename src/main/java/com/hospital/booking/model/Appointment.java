package com.hospital.booking.model;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Immutable hospital appointment domain entity.
 * Natural ordering compares scheduledAt ascending, then priority rank ascending, then id ascending.
 */
public final class Appointment implements Comparable<Appointment> {
    private final String id;
    private final String patientId;
    private final String patientName;
    private final String doctorId;
    private final String department;
    private final LocalDateTime scheduledAt;
    private final int durationMinutes;
    private final AppointmentStatus status;
    private final PriorityTier priority;
    private final String notes;

    private Appointment(
            String id,
            String patientId,
            String patientName,
            String doctorId,
            String department,
            LocalDateTime scheduledAt,
            int durationMinutes,
            AppointmentStatus status,
            PriorityTier priority,
            String notes
    ) {
        this.id = id;
        this.patientId = patientId;
        this.patientName = patientName;
        this.doctorId = doctorId;
        this.department = department;
        this.scheduledAt = scheduledAt;
        this.durationMinutes = durationMinutes;
        this.status = status;
        this.priority = priority;
        this.notes = notes;
    }

    /**
     * Upfront validated factory method returning an OperationResult instead of throwing on invalid inputs.
     */
    public static OperationResult<Appointment> create(
            String id,
            String patientId,
            String patientName,
            String doctorId,
            String department,
            LocalDateTime scheduledAt,
            int durationMinutes,
            AppointmentStatus status,
            PriorityTier priority,
            String notes
    ) {
        if (id == null || id.isBlank()) {
            return OperationResult.fail("ERR_INVALID_INPUT", "id", "Appointment ID must not be null or blank");
        }
        if (patientId == null || patientId.isBlank()) {
            return OperationResult.fail("ERR_INVALID_INPUT", "patientId", "Patient ID must not be null or blank");
        }
        if (patientName == null || patientName.isBlank()) {
            return OperationResult.fail("ERR_INVALID_INPUT", "patientName", "Patient name must not be null or blank");
        }
        if (doctorId == null || doctorId.isBlank()) {
            return OperationResult.fail("ERR_INVALID_INPUT", "doctorId", "Doctor ID must not be null or blank");
        }
        if (department == null || department.isBlank()) {
            return OperationResult.fail("ERR_INVALID_INPUT", "department", "Department must not be null or blank");
        }
        if (scheduledAt == null) {
            return OperationResult.fail("ERR_INVALID_INPUT", "scheduledAt", "Scheduled timestamp must not be null");
        }
        if (durationMinutes <= 0 || durationMinutes > 480) {
            return OperationResult.fail(
                    "ERR_INVALID_DURATION",
                    "durationMinutes",
                    "Duration must be between 1 and 480 minutes, got: " + durationMinutes
            );
        }
        if (status == null) {
            return OperationResult.fail("ERR_INVALID_INPUT", "status", "Appointment status must not be null");
        }
        if (priority == null) {
            return OperationResult.fail("ERR_INVALID_INPUT", "priority", "Priority tier must not be null");
        }

        return OperationResult.ok(new Appointment(
                id.trim(),
                patientId.trim(),
                patientName.trim(),
                doctorId.trim(),
                department.trim(),
                scheduledAt,
                durationMinutes,
                status,
                priority,
                notes == null ? "" : notes.trim()
        ));
    }

    public Appointment withStatus(AppointmentStatus nextStatus) {
        Objects.requireNonNull(nextStatus, "nextStatus must not be null");
        return new Appointment(id, patientId, patientName, doctorId, department, scheduledAt, durationMinutes, nextStatus, priority, notes);
    }

    public Appointment withSchedule(LocalDateTime nextScheduledAt, int nextDurationMinutes) {
        Objects.requireNonNull(nextScheduledAt, "nextScheduledAt must not be null");
        if (nextDurationMinutes <= 0 || nextDurationMinutes > 480) {
            throw new IllegalArgumentException("Duration must be between 1 and 480 minutes");
        }
        return new Appointment(id, patientId, patientName, doctorId, department, nextScheduledAt, nextDurationMinutes, status, priority, notes);
    }

    public String getId() {
        return id;
    }

    public String getPatientId() {
        return patientId;
    }

    public String getPatientName() {
        return patientName;
    }

    public String getDoctorId() {
        return doctorId;
    }

    public String getDepartment() {
        return department;
    }

    public LocalDateTime getScheduledAt() {
        return scheduledAt;
    }

    public LocalDate getScheduledDate() {
        return scheduledAt.toLocalDate();
    }

    public LocalDateTime getEndAt() {
        return scheduledAt.plusMinutes(durationMinutes);
    }

    public int getDurationMinutes() {
        return durationMinutes;
    }

    public AppointmentStatus getStatus() {
        return status;
    }

    public PriorityTier getPriority() {
        return priority;
    }

    public String getNotes() {
        return notes;
    }

    public boolean overlaps(Appointment other) {
        if (other == null) {
            return false;
        }
        return this.scheduledAt.isBefore(other.getEndAt()) && other.scheduledAt.isBefore(this.getEndAt());
    }

    @Override
    public int compareTo(Appointment other) {
        Objects.requireNonNull(other, "Cannot compare Appointment to null");
        int timeCmp = this.scheduledAt.compareTo(other.scheduledAt);
        if (timeCmp != 0) {
            return timeCmp;
        }
        int priorityCmp = Integer.compare(this.priority.getRank(), other.priority.getRank());
        if (priorityCmp != 0) {
            return priorityCmp;
        }
        return this.id.compareTo(other.id);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Appointment that)) {
            return false;
        }
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return "Appointment{" +
                "id='" + id + '\'' +
                ", patientId='" + patientId + '\'' +
                ", doctorId='" + doctorId + '\'' +
                ", department='" + department + '\'' +
                ", scheduledAt=" + scheduledAt +
                ", status=" + status +
                ", priority=" + priority +
                '}';
    }
}
