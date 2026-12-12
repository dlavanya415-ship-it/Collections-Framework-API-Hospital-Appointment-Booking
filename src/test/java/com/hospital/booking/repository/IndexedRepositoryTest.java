package com.hospital.booking.repository;

import com.hospital.booking.model.Appointment;
import com.hospital.booking.model.AppointmentComparators;
import com.hospital.booking.model.AppointmentStatus;
import com.hospital.booking.model.OperationResult;
import com.hospital.booking.model.PriorityTier;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class IndexedRepositoryTest {

    private static Appointment sample(
            String id,
            String dept,
            String doctorId,
            LocalDateTime scheduledAt,
            PriorityTier priority,
            AppointmentStatus status
    ) {
        return Appointment.create(
                id,
                "PAT-" + id,
                "Patient " + id,
                doctorId,
                dept,
                scheduledAt,
                30,
                status,
                priority,
                "Test note"
        ).getValueOrThrow();
    }

    private static IndexedRepository<String, Appointment> newRepo() {
        IndexedRepository<String, Appointment> repo = new IndexedRepository<>(
                String.class,
                Appointment.class,
                Appointment::getId,
                AppointmentComparators.BY_SCHEDULE_THEN_PRIORITY
        );
        repo.registerIndex("department", Appointment::getDepartment);
        repo.registerIndex("doctorId", Appointment::getDoctorId);
        repo.registerIndex("status", Appointment::getStatus);
        return repo;
    }

    @Test
    void handlesEmptyInputsAndEmptyRepositoryGracefully() {
        IndexedRepository<String, Appointment> repo = newRepo();

        assertTrue(repo.isEmpty());
        assertEquals(0, repo.size());
        assertTrue(repo.getSortedSnapshot().isEmpty());
        assertTrue(repo.getNavigableSetCopy().isEmpty());

        IndexedRepository.BatchSaveResult<Appointment> emptyBatch = repo.saveAll(Collections.emptyList());
        assertEquals(0, emptyBatch.savedCount());
        assertEquals(0, emptyBatch.failedCount());
        assertTrue(emptyBatch.failures().isEmpty());

        IndexedRepository.BatchSaveResult<Appointment> nullBatch = repo.saveAll(null);
        assertEquals(0, nullBatch.savedCount());
        assertFalse(nullBatch.failures().isEmpty());
        assertEquals("ERR_NULL_COLLECTION", nullBatch.failures().get(0).getErrorCode());

        assertTrue(repo.findByIndex("department", "Cardiology").getValueOrThrow().isEmpty());
        assertTrue(repo.getDistinctIndexValues("department", String.class).getValueOrThrow().isEmpty());
        assertTrue(repo.getPage(0, 10).getValueOrThrow().isEmpty());
        assertTrue(repo.findById("APT-MISSING").isFailure());
        assertEquals("ERR_NOT_FOUND", repo.deleteById("APT-MISSING").getErrorCode());

        LocalDateTime now = LocalDateTime.of(2026, 6, 1, 9, 0);
        Appointment low = sample("A1", "Cardiology", "DOC-1", now, PriorityTier.ROUTINE, AppointmentStatus.SCHEDULED);
        Appointment high = sample("A2", "Cardiology", "DOC-1", now.plusHours(2), PriorityTier.ROUTINE, AppointmentStatus.SCHEDULED);
        assertTrue(repo.findRange(low, high).getValueOrThrow().isEmpty());
    }

    @Test
    void rejectsWrongTypeAndInvalidInputsWithoutCrashing() {
        IndexedRepository<String, Appointment> repo = newRepo();

        OperationResult<Appointment> wrongEntity1 = repo.saveUntyped("definitely-not-an-appointment");
        assertTrue(wrongEntity1.isFailure());
        assertEquals("ERR_TYPE_MISMATCH", wrongEntity1.getErrorCode());

        OperationResult<Appointment> wrongEntity2 = repo.saveUntyped(123456);
        assertTrue(wrongEntity2.isFailure());
        assertEquals("ERR_TYPE_MISMATCH", wrongEntity2.getErrorCode());

        OperationResult<Appointment> nullEntity = repo.saveUntyped(null);
        assertTrue(nullEntity.isFailure());
        assertEquals("ERR_NULL_ENTITY", nullEntity.getErrorCode());

        OperationResult<Appointment> wrongIdType = repo.findByIdUntyped(99999);
        assertTrue(wrongIdType.isFailure());
        assertEquals("ERR_TYPE_MISMATCH", wrongIdType.getErrorCode());

        OperationResult<Appointment> blankId = repo.findById("   ");
        assertTrue(blankId.isFailure());
        assertEquals("ERR_BLANK_ID", blankId.getErrorCode());

        assertEquals("ERR_UNKNOWN_INDEX", repo.findByIndex("nonexistentIndex", "foo").getErrorCode());
        assertEquals("ERR_INVALID_KEY", repo.findByIndex("department", "   ").getErrorCode());
        assertEquals("ERR_INVALID_PAGE", repo.getPage(-1, 10).getErrorCode());
        assertEquals("ERR_INVALID_PAGE_SIZE", repo.getPage(0, 0).getErrorCode());
        assertEquals("ERR_NULL_COMPARATOR", repo.getSortedSnapshot(null).getErrorCode());

        LocalDateTime t1 = LocalDateTime.of(2026, 6, 1, 12, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 6, 1, 9, 0);
        Appointment later = sample("L1", "Cardiology", "DOC-1", t1, PriorityTier.ROUTINE, AppointmentStatus.SCHEDULED);
        Appointment earlier = sample("E1", "Cardiology", "DOC-1", t2, PriorityTier.ROUTINE, AppointmentStatus.SCHEDULED);
        assertEquals("ERR_INVALID_RANGE", repo.findRange(later, earlier).getErrorCode());
    }

    @Test
    void maintainsSecondaryIndexesSetsAndNavigableSetOnUpdateAndDelete() {
        IndexedRepository<String, Appointment> repo = newRepo();
        LocalDateTime base = LocalDateTime.of(2026, 6, 10, 8, 0);

        Appointment a1 = sample("APT-1", "Cardiology", "DOC-1", base.plusHours(2), PriorityTier.ROUTINE, AppointmentStatus.SCHEDULED);
        Appointment a2 = sample("APT-2", "Neurology", "DOC-2", base, PriorityTier.EMERGENCY, AppointmentStatus.CHECKED_IN);
        Appointment a3 = sample("APT-3", "Cardiology", "DOC-1", base.plusHours(1), PriorityTier.URGENT, AppointmentStatus.SCHEDULED);

        assertTrue(repo.save(a1).isSuccess());
        assertTrue(repo.save(a2).isSuccess());
        assertTrue(repo.save(a3).isSuccess());

        // Sorted order by scheduledAt: APT-2 (08:00), APT-3 (09:00), APT-1 (10:00)
        List<Appointment> sorted = repo.getSortedSnapshot();
        assertEquals(List.of("APT-2", "APT-3", "APT-1"), sorted.stream().map(Appointment::getId).toList());

        // Distinct sets
        Set<String> depts = repo.getDistinctIndexValues("department", String.class).getValueOrThrow();
        assertEquals(Set.of("Cardiology", "Neurology"), depts);

        // Update APT-2's schedule and status; verify old TreeSet position and old index key are replaced cleanly
        Appointment a2Moved = a2.withSchedule(base.plusHours(4), 45).withStatus(AppointmentStatus.COMPLETED);
        assertTrue(repo.save(a2Moved).isSuccess());

        assertEquals(3, repo.size());
        assertEquals(3, repo.getNavigableSetCopy().size());
        assertEquals(List.of("APT-3", "APT-1", "APT-2"),
                repo.getSortedSnapshot().stream().map(Appointment::getId).toList());
        assertTrue(repo.findByIndex("status", AppointmentStatus.CHECKED_IN).getValueOrThrow().isEmpty());
        assertEquals(1, repo.findByIndex("status", AppointmentStatus.COMPLETED).getValueOrThrow().size());

        // Delete APT-2 (only Neurology record) and verify Neurology is evicted from distinct department Set
        assertTrue(repo.deleteById("APT-2").isSuccess());
        assertEquals(2, repo.size());
        assertEquals(Set.of("Cardiology"), repo.getDistinctIndexValues("department", String.class).getValueOrThrow());
        assertTrue(repo.findByIndex("department", "Neurology").getValueOrThrow().isEmpty());
    }

    @Test
    void handlesVeryLargeDatasetWithConsistentIndexesAndFastLookups() {
        final int totalRecords = 100_000;
        IndexedRepository<String, Appointment> repo = newRepo();
        LocalDateTime base = LocalDateTime.of(2026, 7, 1, 7, 0);
        String[] departments = {"Cardiology", "Neurology", "Orthopedics", "Pediatrics", "Oncology"};
        PriorityTier[] tiers = PriorityTier.values();
        AppointmentStatus[] statuses = AppointmentStatus.values();

        List<Appointment> batch = new ArrayList<>(totalRecords + 2);
        for (int i = 0; i < totalRecords; i++) {
            batch.add(sample(
                    String.format("APT-%06d", i),
                    departments[i % departments.length],
                    String.format("DOC-%03d", i % 50),
                    base.plusMinutes((i % 720)),
                    tiers[i % tiers.length],
                    statuses[i % statuses.length]
            ));
        }
        // Inject null and invalid entries to ensure batch save skips bad entries without failing valid ones
        batch.add(null);

        IndexedRepository.BatchSaveResult<Appointment> res = repo.saveAll(batch);
        assertEquals(totalRecords, res.savedCount());
        assertEquals(1, res.failedCount());
        assertEquals(totalRecords, repo.size());

        IndexedRepository.RepositoryMetrics metrics = repo.getMetrics();
        assertEquals(totalRecords, metrics.totalRecords());
        assertEquals(totalRecords, metrics.navigableSetSize());

        // Verify primary lookup, secondary index bucket counts, distinct sets, and sorted snapshot
        assertEquals("Cardiology", repo.findById("APT-000000").getValueOrThrow().getDepartment());
        assertEquals(totalRecords / 5, repo.findByIndex("department", "Cardiology").getValueOrThrow().size());
        assertEquals(totalRecords / 50, repo.findByIndex("doctorId", "DOC-007").getValueOrThrow().size());
        assertEquals(5, repo.getDistinctIndexValues("department", String.class).getValueOrThrow().size());

        List<Appointment> snapshot = repo.getSortedSnapshot();
        assertEquals(totalRecords, snapshot.size());
        for (int i = 1; i < 1000; i++) {
            assertTrue(snapshot.get(i - 1).compareTo(snapshot.get(i)) <= 0);
        }

        // Range query over first 60 minutes
        Appointment low = sample("\u0000", "Cardiology", "DOC-000", base, PriorityTier.EMERGENCY, AppointmentStatus.SCHEDULED);
        Appointment high = sample("\u0000", "Cardiology", "DOC-000", base.plusHours(1), PriorityTier.EMERGENCY, AppointmentStatus.SCHEDULED);
        List<Appointment> window = repo.findRange(low, high).getValueOrThrow();
        assertFalse(window.isEmpty());
        assertTrue(window.stream().allMatch(a -> !a.getScheduledAt().isBefore(base) && a.getScheduledAt().isBefore(base.plusHours(1))));
    }

    @Test
    void supportsConcurrentReadsAndWritesSafely() throws Exception {
        IndexedRepository<String, Appointment> repo = newRepo();
        LocalDateTime base = LocalDateTime.of(2026, 8, 1, 9, 0);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int w = 0; w < 2; w++) {
                final int worker = w;
                tasks.add(() -> {
                    for (int i = 0; i < 500; i++) {
                        String id = "APT-W" + worker + "-" + i;
                        repo.save(sample(id, "Cardiology", "DOC-" + (i % 5), base.plusMinutes(i), PriorityTier.ROUTINE, AppointmentStatus.SCHEDULED));
                    }
                    return true;
                });
            }
            for (int r = 0; r < 2; r++) {
                tasks.add(() -> {
                    for (int i = 0; i < 500; i++) {
                        repo.getSortedSnapshot();
                        repo.findByIndex("department", "Cardiology");
                        repo.getDistinctIndexValues("department");
                    }
                    return true;
                });
            }
            List<Future<Boolean>> futures = pool.invokeAll(tasks);
            for (Future<Boolean> f : futures) {
                assertTrue(f.get());
            }
            assertEquals(1000, repo.size());
            assertEquals(1000, repo.getSortedSnapshot().size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void maintainsFilteredSortedViewAcrossMutationsAndEmptyOrInvalidRequests() {
        IndexedRepository<String, Appointment> repo = newRepo();
        assertEquals("ERR_INVALID_VIEW", repo.registerSortedView("   ", a -> true, AppointmentComparators.BY_PRIORITY_THEN_SCHEDULE).getErrorCode());
        assertEquals("ERR_INVALID_VIEW", repo.registerSortedView("v", null, AppointmentComparators.BY_PRIORITY_THEN_SCHEDULE).getErrorCode());
        assertEquals("ERR_INVALID_VIEW", repo.registerSortedView("v", a -> true, null).getErrorCode());
        assertEquals("ERR_UNKNOWN_VIEW", repo.getSortedView("missing").getErrorCode());
        assertEquals("ERR_INVALID_VIEW", repo.getSortedView("   ").getErrorCode());

        assertTrue(repo.registerSortedView(
                "urgentActive",
                a -> (a.getPriority() == PriorityTier.EMERGENCY || a.getPriority() == PriorityTier.URGENT)
                        && a.getStatus() != AppointmentStatus.CANCELLED,
                AppointmentComparators.BY_PRIORITY_THEN_SCHEDULE
        ).isSuccess());

        // Empty repository yields empty sorted view without error
        assertTrue(repo.getSortedView("urgentActive").getValueOrThrow().isEmpty());

        LocalDateTime base = LocalDateTime.of(2026, 10, 1, 9, 0);
        Appointment routine = sample("APT-R", "Cardiology", "DOC-1", base, PriorityTier.ROUTINE, AppointmentStatus.SCHEDULED);
        Appointment urgent = sample("APT-U", "Cardiology", "DOC-1", base.plusHours(1), PriorityTier.URGENT, AppointmentStatus.SCHEDULED);
        Appointment emergency = sample("APT-E", "Neurology", "DOC-2", base.plusHours(2), PriorityTier.EMERGENCY, AppointmentStatus.CHECKED_IN);

        repo.save(routine);
        repo.save(urgent);
        repo.save(emergency);

        // Emergency ranks before Urgent despite later timestamp
        List<Appointment> view = repo.getSortedView("urgentActive").getValueOrThrow();
        assertEquals(List.of("APT-E", "APT-U"), view.stream().map(Appointment::getId).toList());

        // Transition emergency to CANCELLED -> automatically evicted from urgentActive view
        repo.save(emergency.withStatus(AppointmentStatus.CANCELLED));
        assertEquals(List.of("APT-U"), repo.getSortedView("urgentActive").getValueOrThrow().stream().map(Appointment::getId).toList());

        // Delete urgent -> empty again
        repo.deleteById("APT-U");
        assertTrue(repo.getSortedView("urgentActive").getValueOrThrow().isEmpty());
    }
}
