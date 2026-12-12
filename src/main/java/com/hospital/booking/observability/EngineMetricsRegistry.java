package com.hospital.booking.observability;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe observability registry capturing per-operation latency (min, avg, p95, p99, max),
 * throughput counts, and categorized error counters using lock-free/bounded structures.
 */
public final class EngineMetricsRegistry {

    private static final int SAMPLE_WINDOW = 1024;

    private final long startedAtNanos = System.nanoTime();
    private final LongAdder totalOperations = new LongAdder();
    private final LongAdder successfulOperations = new LongAdder();
    private final LongAdder failedOperations = new LongAdder();
    private final ConcurrentHashMap<String, OperationRecorder> operationRecorders = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> errorCodeCounts = new ConcurrentHashMap<>();

    public void record(String operationName, long durationNanos, boolean success, String errorCode) {
        if (operationName == null || operationName.isBlank()) {
            return;
        }
        long safeDuration = Math.max(0L, durationNanos);
        totalOperations.increment();
        if (success) {
            successfulOperations.increment();
        } else {
            failedOperations.increment();
            String normalizedCode = (errorCode == null || errorCode.isBlank()) ? "ERR_UNKNOWN" : errorCode.trim();
            errorCodeCounts.computeIfAbsent(normalizedCode, ignored -> new LongAdder()).increment();
        }
        operationRecorders
                .computeIfAbsent(operationName.trim(), ignored -> new OperationRecorder())
                .record(safeDuration, success);
    }

    public long getTotalOperations() {
        return totalOperations.sum();
    }

    public long getSuccessfulOperations() {
        return successfulOperations.sum();
    }

    public long getFailedOperations() {
        return failedOperations.sum();
    }

    public double getErrorRatePercent() {
        long total = totalOperations.sum();
        if (total == 0L) {
            return 0.0;
        }
        return (failedOperations.sum() * 100.0) / total;
    }

    public long getUptimeMs() {
        return Math.max(0L, (System.nanoTime() - startedAtNanos) / 1_000_000L);
    }

    public Map<String, OperationTimingSnapshot> getOperationTimings() {
        Map<String, OperationTimingSnapshot> snapshot = new LinkedHashMap<>();
        operationRecorders.keySet().stream().sorted().forEach(name -> {
            OperationRecorder recorder = operationRecorders.get(name);
            if (recorder != null) {
                snapshot.put(name, recorder.snapshot(name));
            }
        });
        return Collections.unmodifiableMap(snapshot);
    }

    public Map<String, Long> getErrorCodeCounts() {
        Map<String, Long> snapshot = new LinkedHashMap<>();
        errorCodeCounts.keySet().stream().sorted().forEach(code -> {
            LongAdder adder = errorCodeCounts.get(code);
            if (adder != null) {
                snapshot.put(code, adder.sum());
            }
        });
        return Collections.unmodifiableMap(snapshot);
    }

    public record OperationTimingSnapshot(
            String operation,
            long count,
            long errors,
            double minNs,
            double avgNs,
            double p95Ns,
            double p99Ns,
            double maxNs,
            double totalMs
    ) {
    }

    private static final class OperationRecorder {
        private final LongAdder count = new LongAdder();
        private final LongAdder errors = new LongAdder();
        private final LongAdder totalNanos = new LongAdder();
        private final AtomicLong minNanos = new AtomicLong(Long.MAX_VALUE);
        private final AtomicLong maxNanos = new AtomicLong(0L);
        private final long[] ring = new long[SAMPLE_WINDOW];
        private long writeSeq = 0L;

        private void record(long durationNs, boolean success) {
            count.increment();
            if (!success) {
                errors.increment();
            }
            totalNanos.add(durationNs);
            minNanos.accumulateAndGet(durationNs, Math::min);
            maxNanos.accumulateAndGet(durationNs, Math::max);
            synchronized (ring) {
                ring[(int) (writeSeq % SAMPLE_WINDOW)] = durationNs;
                writeSeq++;
            }
        }

        private OperationTimingSnapshot snapshot(String name) {
            long totalCount = count.sum();
            long totalErr = errors.sum();
            long sumNs = totalNanos.sum();
            long min = totalCount == 0 ? 0L : minNanos.get();
            long max = maxNanos.get();
            double avg = totalCount == 0 ? 0.0 : (double) sumNs / totalCount;

            long[] copy;
            int sampleLen;
            synchronized (ring) {
                sampleLen = (int) Math.min(writeSeq, SAMPLE_WINDOW);
                copy = Arrays.copyOf(ring, sampleLen);
            }
            double p95 = 0.0;
            double p99 = 0.0;
            if (sampleLen > 0) {
                Arrays.sort(copy);
                p95 = copy[Math.min(sampleLen - 1, (int) Math.ceil(sampleLen * 0.95) - 1)];
                p99 = copy[Math.min(sampleLen - 1, (int) Math.ceil(sampleLen * 0.99) - 1)];
            }

            return new OperationTimingSnapshot(
                    name,
                    totalCount,
                    totalErr,
                    min,
                    avg,
                    p95,
                    p99,
                    max,
                    sumNs / 1_000_000.0
            );
        }
    }
}
