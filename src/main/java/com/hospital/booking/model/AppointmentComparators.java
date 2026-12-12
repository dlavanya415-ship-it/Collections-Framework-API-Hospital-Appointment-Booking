package com.hospital.booking.model;

import java.util.Comparator;

/**
 * Standard Comparator strategies for sorting Appointment collections.
 */
public final class AppointmentComparators {
    private AppointmentComparators() {
    }

    public static final Comparator<Appointment> BY_SCHEDULE_THEN_PRIORITY = Comparator.naturalOrder();

    public static final Comparator<Appointment> BY_PRIORITY_THEN_SCHEDULE =
            Comparator.comparingInt((Appointment a) -> a.getPriority().getRank())
                    .thenComparing(Appointment::getScheduledAt)
                    .thenComparing(Appointment::getId);

    public static final Comparator<Appointment> BY_DEPARTMENT_THEN_SCHEDULE =
            Comparator.comparing(Appointment::getDepartment, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(Appointment::getScheduledAt)
                    .thenComparing(Appointment::getId);

    public static final Comparator<Appointment> BY_PATIENT_NAME_THEN_ID =
            Comparator.comparing(Appointment::getPatientName, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(Appointment::getId);
}
