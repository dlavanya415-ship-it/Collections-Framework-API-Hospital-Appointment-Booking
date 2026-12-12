# Meridian Clinical Booking Engine — Java Collections Framework

A production-grade **Hospital Appointment Booking System** built around a custom generic `IndexedRepository<ID, T>` backed by the Java Collections Framework (`Map`, `Set`, `NavigableSet`, `List`, `Comparable`, and `Comparator`), externalized YAML configuration, $O(1)$ doctor-slot conflict detection via a `Set` of booked slot keys, a live priority-sorted `List` view for urgent appointments, **Java Stream aggregations** (`AppointmentAnalytics`), **observability health & latency metrics** (`EngineMetricsRegistry`, `HealthReport`), multi-threaded concurrent read/write stress tests, upfront validation with non-crashing error handling, automated JUnit 5 tests, GitHub Actions CI, and one-command packaging/execution.

---

## Architecture & Java Collections Design

### 1. `IndexedRepository<ID extends Comparable<? super ID>, T extends Comparable<? super T>>`

`IndexedRepository` (`src/main/java/com/hospital/booking/repository/IndexedRepository.java`) coordinates six synchronized data structures under a `ReentrantReadWriteLock` so concurrent reads execute in parallel while writes maintain atomic cross-index consistency:

| Structure | Concrete Type | Purpose | Complexity |
| :--- | :--- | :--- | :--- |
| Primary Store | `HashMap<ID, T>` | Primary key lookup (`findById`, upsert, delete) | $O(1)$ avg |
| Secondary Indexes | `HashMap<String, Map<Object, Set<ID>>>` (`LinkedHashSet<ID>` buckets) | Multi-attribute lookup (`department`, `doctorId`, `patientId`, `status`, `date`, `doctorDate`) | $O(1 + k)$ |
| Distinct Value Sets | `HashMap<String, Set<Object>>` (`LinkedHashSet<Object>`) | Active department & status sets without scanning records | $O(1)$ |
| Ordered Index | `NavigableSet<T>` (`TreeSet<T>`) | Time-window range queries (`subSet`) with ID tie-breaking | $O(\log N + k)$ |
| Filtered Sorted Views | `Map<String, SortedView<ID, T>>` (`TreeSet<T>` + cached `List.copyOf`) | Live incremental sub-views (`VIEW_URGENT_PRIORITY`) and bounded $O(k)$ head reads (`getSortedViewHead`) | $O(1)$ warm / $O(k)$ head |
| Sorted Snapshot | Cached unmodifiable `List<T>` (`List.copyOf`) | Copy-on-dirty sorted reads and pagination (`getPage`) | $O(1)$ warm / $O(N)$ cold |

Key engineering invariants:
- **Update-Safe `TreeSet` Maintenance**: On upsert (`save`), `IndexedRepository` removes the prior entity instance from all secondary index buckets, distinct value sets, `sortedSet`, and registered `SortedView` trees *before* inserting the updated entity, preventing stale `TreeSet` ordering or orphan index buckets when mutable attributes (`scheduledAt`, `status`, `department`) change.
- **Bounded Sorted View Reads (`getSortedViewHead`)**: Concurrent readers requesting top-$k$ urgent appointments iterate only the first $k$ elements of the `TreeSet` under the read lock rather than materializing an entire multi-thousand-element snapshot under write contention.
- **Tie-Broken `NavigableSet` Comparator**: User-supplied `Comparator<T>` instances are chained with primary `ID` comparison (`idExtractor.apply(left).compareTo(...)`) so `TreeSet` never collapses distinct records whose timestamps or priorities match.
- **Wrong-Type & Null/Blank Defense**: Explicit runtime type tokens (`Class<ID>`, `Class<T>`) guard `saveUntyped(Object)` and `findByIdUntyped(Object)`, returning typed `OperationResult.fail("ERR_TYPE_MISMATCH", ...)` instead of throwing `ClassCastException`.

### 2. Doctor-Slot `Set` Conflict Detection & Urgent Priority Sorted `List` View

`AppointmentBookingService` (`src/main/java/com/hospital/booking/service/AppointmentBookingService.java`) extends the repository with clinical scheduling mechanisms linearized under `slotLock.writeLock()`:
- **Booked Doctor-Slot Key `Set<String>` (`bookedDoctorSlotKeys`)**: Quantizes active appointment intervals (`[scheduledAt, scheduledAt + duration)`) into deterministic `doctorId|YYYY-MM-DDTHH:mm` keys at `slotGranularityMinutes` resolution (15 minutes by default). Booking checks `bookedDoctorSlotKeys.contains(key)` in $O(1)$ before verifying exact overlaps, and atomically releases slot keys on `CANCELLED`, `NO_SHOW`, `deleteAppointment`, and `reschedule`.
- **Urgent Appointments Priority View (`VIEW_URGENT_PRIORITY`)**: Registers an incremental filtered `SortedView` inside `IndexedRepository` containing only active appointments whose `PriorityTier` is in `urgentPriorityTiers` (`EMERGENCY`, `URGENT`), ordered by configured `priorityWeights` then `scheduledAt` then `id`, exposed via `getUrgentAppointmentsView()` and bounded `getUrgentAppointments(int limit)`.

### 3. Java Streams Analytics (`AppointmentAnalytics`)

`AppointmentAnalytics` (`src/main/java/com/hospital/booking/analytics/AppointmentAnalytics.java`) provides stateless pure Java Stream aggregations over repository snapshots:
- Automatically activates `parallelStream()` when snapshot size meets `analyticsParallelThreshold` (default `10,000`).
- **Department Grouping & Custom Collector**: Groups by department into `DepartmentSummary` (total, urgent, active, completed, cancelled counts, total and average duration minutes).
- **Duration `IntSummaryStatistics`**, **Urgent vs. Non-Urgent Partitioning** (`Collectors.partitioningBy`), **Priority & Status Histograms**, and **Top-K Busiest Doctors** (`Comparator.comparingInt(...).reversed().limit(limit)`).
- Safely returns zeroed metrics on empty datasets and `ERR_INVALID_INPUT` / `ERR_INVALID_LIMIT` `OperationResult` failures without throwing on invalid arguments.

### 4. Observability & Health Metrics (`EngineMetricsRegistry` & `HealthReport`)

`EngineMetricsRegistry` (`src/main/java/com/hospital/booking/observability/EngineMetricsRegistry.java`) uses lock-free `LongAdder` / `AtomicLong` counters and a synchronized 1,024-sample ring buffer per operation to track:
- **Per-operation latency distributions**: call count, error count, min, avg, **p95**, **p99**, max (ns), and total elapsed ms across `book`, `bookBatch`, `bulkLoad`, `updateStatus`, `reschedule`, `delete`, `slotCheck`, `urgentView`, `findById`, `findByDepartment`, `findByDoctor`, `findInWindow`, and `analytics`.
- **Categorized Error Counters**: aggregates structured `OperationResult` error codes without crashing.
- **Health Evaluation (`HealthReport`)**: computes `HEALTHY`, `DEGRADED`, or `UNHEALTHY` from cross-structure invariant verification (`verifyInvariants()`), JVM free heap (`healthMinFreeMemoryMb`), and error-rate threshold (`healthMaxErrorRatePercent`).

### 5. Externalized Configuration (`config/booking-config.yml`)

All operational limits, scheduling policies, and observability thresholds live outside Java source code in `config/booking-config.yml`:
- `hospitalName`, `defaultPageSize`, `maxBatchSize`
- `maxAppointmentsPerDoctorPerDay`, `slotDurationMinutes`, `slotGranularityMinutes`, `enforceSlotConflictSet`, `allowOverbooking`
- `enforceWorkingHours`, `workingHoursStart`, `workingHoursEnd`
- `urgentPriorityTiers` (`EnumSet<PriorityTier>`), `urgentIncludeCompleted`
- `supportedDepartments` (`Set<String>`), `priorityWeights` (`EnumMap<PriorityTier, Integer>`)
- `analyticsTopDoctorsLimit`, `analyticsParallelThreshold`
- `concurrencyStressThreads`, `concurrencyStressOpsPerThread`
- `healthMaxErrorRatePercent`, `healthMinFreeMemoryMb`
- `benchmarkDatasetSize`, `benchmarkLookupIterations`

`YamlConfigLoader` uses SnakeYAML's `SafeConstructor` and validates every field type, time range, priority tier, and numeric bound upfront, returning `OperationResult<BookingConfig>` with structured error codes (`ERR_CONFIG_NOT_FOUND`, `ERR_CONFIG_YAML`, `ERR_CONFIG_TYPE`, `ERR_CONFIG_RANGE`, `ERR_CONFIG_VALIDATION`, `ERR_INVALID_PRIORITY`) without crashing.

---

## Measured Execution Timings

Measured on **OpenJDK 17.0.21.1** (`x86_64` Linux) after a 2,500-record JVM JIT warm-up pass using `./run.sh benchmark`:

| Metric | 100,000 Records (10,000 ops) | 250,000 Records (25,000 ops) |
| :--- | ---: | ---: |
| Bulk insert (Primary Map + 6 Indexes + Sets + TreeSet + Urgent View + Slot Set) | **1,159.07 ms** (86,276 rec/s) | **2,179.98 ms** (114,680 rec/s) |
| Primary ID lookup (`HashMap.get`) | **4.903 ms** total (**490.3 ns/op**) | **49.221 ms** total (**1,968.8 ns/op**) |
| Doctor-slot `Set` conflict check (`bookedDoctorSlotKeys.contains`) | **1,083.5 ns/op** (3,920 slot keys) | **1,190.8 ns/op** (3,920 slot keys) |
| Doctor secondary index lookup (`Map<Object, Set<ID>>`) | **535.251 ms** total (**53.53 µs/op**) | **6,684.426 ms** total (**267.38 µs/op**) |
| `NavigableSet.subSet` 4-hour range query | **82.87 µs/op** (1,115 matches) | **119.95 µs/op** (2,782 matches) |
| Sorted `List` snapshot (cold materialization) | **16.11 ms** | **22.22 ms** |
| Sorted `List` snapshot (warm cached unmodifiable read) | **42.2 ns/op** | **39.9 ns/op** |
| Urgent priority sorted `List` view read (`getUrgentAppointmentsView`) | **306.4 ns/op** (25,001 urgent) | **182.9 ns/op** (62,501 urgent) |
| Java Streams analytics summary (`parallelStream=true`) | **207.50 ms** | **358.34 ms** |
| Health check snapshot (`checkHealth()`) | **436.85 µs/op** | **341.50 µs/op** |
| Concurrent read/write stress burst (8 threads, 20,000 mixed ops) | **2,465.43 ms** (**8,112 ops/sec**) | **4,218.79 ms** (**4,741 ops/sec**) |
| Distinct department `Set` read | **1,763.9 ns/op** (8 depts) | **544.3 ns/op** (8 depts) |
| Delete + atomic re-index + slot release (1,000 records) | **13.19 ms** | **12.51 ms** |
| Post-run collection invariants consistent | **true** | **true** |

---

## One-Command Run & Packaging

### Prerequisites
- Java 17+ (`java`, `javac`)
- Maven 3.8+ (`mvn`)

### Run Everything in One Command

```bash
./run.sh
```

Useful variants:

```bash
# Run all 14 JUnit 5 tests, rebuild shaded JAR, and run demo + benchmark
./run.sh --test --rebuild

# Run interactive demo with slot conflict Set, urgent view, Stream analytics, and health summary
./run.sh demo

# Inspect Java Streams analytics or health/timing observability JSON directly
./run.sh analytics --json
./run.sh health --json

# Run the benchmark with a custom dataset size
./run.sh benchmark --size 100000 --iterations 10000

# Validate external YAML configuration
./run.sh validate-config
```

Or invoke the self-contained executable JAR directly after `mvn package`:

```bash
mvn -B package
java -jar target/hospital-booking-engine.jar --config config/booking-config.yml
```

---

## Automated Tests & Continuous Integration

- **Test Suites** (`src/test/java`, **14 JUnit 5 test suites/methods**):
  - `IndexedRepositoryTest`: empty inputs, null/blank IDs, wrong-type `saveUntyped` / `findByIdUntyped`, secondary index & `TreeSet` mutation consistency, filtered live `SortedView` updates, `NavigableSet` range queries, multi-threaded concurrent reads/writes, and a 100,000-record dataset verification.
  - `AppointmentBookingServiceAndConfigTest`: real `config/booking-config.yml` loading, malformed/missing/wrong-type YAML rejection, `bookedDoctorSlotKeys` `Set` multi-slot conflict detection & release on cancellation/reschedule, `VIEW_URGENT_PRIORITY` ordering & status filtering, department/working-hours/daily-quota policies, and status state-machine transitions.
  - `ConcurrencyAndObservabilityStressTest`: empty/invalid/100,000-record `AppointmentAnalytics` Java Stream aggregations (`parallelStream` trigger check), 8-thread × 1,500-op mixed concurrent read/write contention stress test verifying zero cross-index or slot-key drift, and `EngineMetricsRegistry` / `HealthReport` threshold & YAML error-handling checks.
- **GitHub Actions (`.github/workflows/ci.yml`)**: triggers on every `push` (`on: push`) and `pull_request`, running `mvn -B test`, packaging the executable shaded JAR, and running `validate-config`, `demo`, `analytics`, `health`, and `benchmark` CLI smoke checks.
