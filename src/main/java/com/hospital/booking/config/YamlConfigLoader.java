package com.hospital.booking.config;

import com.hospital.booking.model.OperationResult;
import com.hospital.booking.model.PriorityTier;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Loads and validates externalized YAML configuration from disk without crashing on malformed files or bad types.
 */
public final class YamlConfigLoader {
    private YamlConfigLoader() {
    }

    public static OperationResult<BookingConfig> load(Path path) {
        if (path == null) {
            return OperationResult.fail("ERR_CONFIG_PATH", "path", "Configuration path must not be null");
        }
        if (!Files.exists(path) || !Files.isRegularFile(path)) {
            return OperationResult.fail("ERR_CONFIG_NOT_FOUND", "path", "Configuration file not found: " + path);
        }

        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(50);
        Yaml yaml = new Yaml(new SafeConstructor(options));

        Object parsed;
        try (InputStream in = Files.newInputStream(path)) {
            parsed = yaml.load(in);
        } catch (IOException ex) {
            return OperationResult.fail("ERR_CONFIG_IO", "path", "Unable to read config file: " + ex.getMessage());
        } catch (RuntimeException ex) {
            return OperationResult.fail("ERR_CONFIG_YAML", "yaml", "Malformed YAML syntax: " + ex.getMessage());
        }

        if (!(parsed instanceof Map<?, ?> rawMap)) {
            return OperationResult.fail("ERR_CONFIG_TYPE", "root", "Root YAML document must be a key-value mapping");
        }

        return parseMap(rawMap);
    }

    public static OperationResult<BookingConfig> parseYamlString(String yamlContent) {
        if (yamlContent == null || yamlContent.isBlank()) {
            return OperationResult.fail("ERR_CONFIG_EMPTY", "yaml", "YAML content must not be null or blank");
        }
        LoaderOptions options = new LoaderOptions();
        Yaml yaml = new Yaml(new SafeConstructor(options));
        Object parsed;
        try {
            parsed = yaml.load(yamlContent);
        } catch (RuntimeException ex) {
            return OperationResult.fail("ERR_CONFIG_YAML", "yaml", "Malformed YAML syntax: " + ex.getMessage());
        }
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            return OperationResult.fail("ERR_CONFIG_TYPE", "root", "Root YAML document must be a key-value mapping");
        }
        return parseMap(rawMap);
    }

    private static OperationResult<BookingConfig> parseMap(Map<?, ?> map) {
        OperationResult<String> hospitalName = readString(map, "hospitalName", true);
        if (hospitalName.isFailure()) {
            return propagateFailure(hospitalName);
        }

        OperationResult<Integer> defaultPageSize = readIntInRange(map, "defaultPageSize", 1, 1000);
        if (defaultPageSize.isFailure()) {
            return propagateFailure(defaultPageSize);
        }

        OperationResult<Integer> maxBatchSize = readIntInRange(map, "maxBatchSize", 1, 5_000_000);
        if (maxBatchSize.isFailure()) {
            return propagateFailure(maxBatchSize);
        }

        OperationResult<Integer> maxPerDoctor = readIntInRange(map, "maxAppointmentsPerDoctorPerDay", 1, 500);
        if (maxPerDoctor.isFailure()) {
            return propagateFailure(maxPerDoctor);
        }

        OperationResult<Integer> slotDuration = readIntInRange(map, "slotDurationMinutes", 5, 240);
        if (slotDuration.isFailure()) {
            return propagateFailure(slotDuration);
        }

        OperationResult<Integer> slotGranularity = readOptionalIntInRange(map, "slotGranularityMinutes", 5, 120, 15);
        if (slotGranularity.isFailure()) {
            return propagateFailure(slotGranularity);
        }

        OperationResult<Boolean> enforceSlotConflictSet = readOptionalBoolean(map, "enforceSlotConflictSet", true);
        if (enforceSlotConflictSet.isFailure()) {
            return propagateFailure(enforceSlotConflictSet);
        }

        OperationResult<Boolean> allowOverbooking = readBoolean(map, "allowOverbooking");
        if (allowOverbooking.isFailure()) {
            return propagateFailure(allowOverbooking);
        }

        OperationResult<Boolean> enforceWorkingHours = readBoolean(map, "enforceWorkingHours");
        if (enforceWorkingHours.isFailure()) {
            return propagateFailure(enforceWorkingHours);
        }

        OperationResult<LocalTime> start = readTime(map, "workingHoursStart");
        if (start.isFailure()) {
            return propagateFailure(start);
        }

        OperationResult<LocalTime> end = readTime(map, "workingHoursEnd");
        if (end.isFailure()) {
            return propagateFailure(end);
        }

        if (!start.getValueOrThrow().isBefore(end.getValueOrThrow())) {
            return OperationResult.fail(
                    "ERR_CONFIG_VALIDATION",
                    "workingHours",
                    "workingHoursStart (" + start.getValueOrThrow() + ") must be before workingHoursEnd (" + end.getValueOrThrow() + ")"
            );
        }

        OperationResult<Integer> benchmarkDatasetSize = readIntInRange(map, "benchmarkDatasetSize", 10, 2_000_000);
        if (benchmarkDatasetSize.isFailure()) {
            return propagateFailure(benchmarkDatasetSize);
        }

        OperationResult<Integer> benchmarkLookupIterations = readIntInRange(map, "benchmarkLookupIterations", 1, 1_000_000);
        if (benchmarkLookupIterations.isFailure()) {
            return propagateFailure(benchmarkLookupIterations);
        }

        OperationResult<Boolean> urgentIncludeCompleted = readOptionalBoolean(map, "urgentIncludeCompleted", false);
        if (urgentIncludeCompleted.isFailure()) {
            return propagateFailure(urgentIncludeCompleted);
        }

        OperationResult<Integer> analyticsTopDoctorsLimit = readOptionalIntInRange(map, "analyticsTopDoctorsLimit", 1, 100, 5);
        if (analyticsTopDoctorsLimit.isFailure()) {
            return propagateFailure(analyticsTopDoctorsLimit);
        }

        OperationResult<Integer> analyticsParallelThreshold = readOptionalIntInRange(map, "analyticsParallelThreshold", 100, 1_000_000, 10_000);
        if (analyticsParallelThreshold.isFailure()) {
            return propagateFailure(analyticsParallelThreshold);
        }

        OperationResult<Integer> concurrencyStressThreads = readOptionalIntInRange(map, "concurrencyStressThreads", 2, 64, 8);
        if (concurrencyStressThreads.isFailure()) {
            return propagateFailure(concurrencyStressThreads);
        }

        OperationResult<Integer> concurrencyStressOpsPerThread = readOptionalIntInRange(map, "concurrencyStressOpsPerThread", 10, 100_000, 2_500);
        if (concurrencyStressOpsPerThread.isFailure()) {
            return propagateFailure(concurrencyStressOpsPerThread);
        }

        OperationResult<Double> healthMaxErrorRatePercent = readOptionalDoubleInRange(map, "healthMaxErrorRatePercent", 0.1, 100.0, 25.0);
        if (healthMaxErrorRatePercent.isFailure()) {
            return propagateFailure(healthMaxErrorRatePercent);
        }

        OperationResult<Integer> healthMinFreeMemoryMb = readOptionalIntInRange(map, "healthMinFreeMemoryMb", 1, 65_536, 32);
        if (healthMinFreeMemoryMb.isFailure()) {
            return propagateFailure(healthMinFreeMemoryMb);
        }

        OperationResult<Set<PriorityTier>> urgentTiers = readUrgentPriorityTiers(map);
        if (urgentTiers.isFailure()) {
            return propagateFailure(urgentTiers);
        }

        OperationResult<Set<String>> departments = readDepartments(map);
        if (departments.isFailure()) {
            return propagateFailure(departments);
        }

        OperationResult<Map<PriorityTier, Integer>> priorityWeights = readPriorityWeights(map);
        if (priorityWeights.isFailure()) {
            return propagateFailure(priorityWeights);
        }

        return OperationResult.ok(new BookingConfig(
                hospitalName.getValueOrThrow(),
                defaultPageSize.getValueOrThrow(),
                maxBatchSize.getValueOrThrow(),
                maxPerDoctor.getValueOrThrow(),
                slotDuration.getValueOrThrow(),
                slotGranularity.getValueOrThrow(),
                enforceSlotConflictSet.getValueOrThrow(),
                allowOverbooking.getValueOrThrow(),
                enforceWorkingHours.getValueOrThrow(),
                start.getValueOrThrow(),
                end.getValueOrThrow(),
                benchmarkDatasetSize.getValueOrThrow(),
                benchmarkLookupIterations.getValueOrThrow(),
                urgentIncludeCompleted.getValueOrThrow(),
                analyticsTopDoctorsLimit.getValueOrThrow(),
                analyticsParallelThreshold.getValueOrThrow(),
                concurrencyStressThreads.getValueOrThrow(),
                concurrencyStressOpsPerThread.getValueOrThrow(),
                healthMaxErrorRatePercent.getValueOrThrow(),
                healthMinFreeMemoryMb.getValueOrThrow(),
                urgentTiers.getValueOrThrow(),
                departments.getValueOrThrow(),
                priorityWeights.getValueOrThrow()
        ));
    }

    private static <R> OperationResult<BookingConfig> propagateFailure(OperationResult<R> failure) {
        return OperationResult.fail(failure.getErrorCode(), failure.getField(), failure.getErrorMessage());
    }

    private static OperationResult<String> readString(Map<?, ?> map, String key, boolean required) {
        Object raw = map.get(key);
        if (raw == null) {
            return required
                    ? OperationResult.fail("ERR_CONFIG_MISSING", key, "Missing required string field: " + key)
                    : OperationResult.ok("");
        }
        if (!(raw instanceof String str)) {
            return OperationResult.fail("ERR_CONFIG_TYPE", key, "Field '" + key + "' must be a String");
        }
        if (required && str.isBlank()) {
            return OperationResult.fail("ERR_CONFIG_VALIDATION", key, "Field '" + key + "' must not be blank");
        }
        return OperationResult.ok(str.trim());
    }

    private static OperationResult<Integer> readIntInRange(Map<?, ?> map, String key, int min, int max) {
        Object raw = map.get(key);
        if (raw == null) {
            return OperationResult.fail("ERR_CONFIG_MISSING", key, "Missing required integer field: " + key);
        }
        if (!(raw instanceof Number num) || raw instanceof Double || raw instanceof Float) {
            return OperationResult.fail("ERR_CONFIG_TYPE", key, "Field '" + key + "' must be an integer");
        }
        long val = num.longValue();
        if (val < min || val > max) {
            return OperationResult.fail(
                    "ERR_CONFIG_RANGE",
                    key,
                    "Field '" + key + "' must be between " + min + " and " + max + ", got " + val
            );
        }
        return OperationResult.ok((int) val);
    }

    private static OperationResult<Integer> readOptionalIntInRange(
            Map<?, ?> map,
            String key,
            int min,
            int max,
            int defaultValue
    ) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return OperationResult.ok(defaultValue);
        }
        return readIntInRange(map, key, min, max);
    }

    private static OperationResult<Double> readOptionalDoubleInRange(
            Map<?, ?> map,
            String key,
            double min,
            double max,
            double defaultValue
    ) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return OperationResult.ok(defaultValue);
        }
        Object raw = map.get(key);
        if (!(raw instanceof Number num)) {
            return OperationResult.fail("ERR_CONFIG_TYPE", key, "Field '" + key + "' must be a number");
        }
        double val = num.doubleValue();
        if (Double.isNaN(val) || Double.isInfinite(val) || val < min || val > max) {
            return OperationResult.fail(
                    "ERR_CONFIG_RANGE",
                    key,
                    "Field '" + key + "' must be between " + min + " and " + max + ", got " + val
            );
        }
        return OperationResult.ok(val);
    }

    private static OperationResult<Boolean> readBoolean(Map<?, ?> map, String key) {
        Object raw = map.get(key);
        if (raw == null) {
            return OperationResult.fail("ERR_CONFIG_MISSING", key, "Missing required boolean field: " + key);
        }
        if (!(raw instanceof Boolean b)) {
            return OperationResult.fail("ERR_CONFIG_TYPE", key, "Field '" + key + "' must be a boolean");
        }
        return OperationResult.ok(b);
    }

    private static OperationResult<Boolean> readOptionalBoolean(Map<?, ?> map, String key, boolean defaultValue) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return OperationResult.ok(defaultValue);
        }
        return readBoolean(map, key);
    }

    private static OperationResult<LocalTime> readTime(Map<?, ?> map, String key) {
        OperationResult<String> strResult = readString(map, key, true);
        if (strResult.isFailure()) {
            return OperationResult.fail(strResult.getErrorCode(), key, strResult.getErrorMessage());
        }
        try {
            return OperationResult.ok(LocalTime.parse(strResult.getValueOrThrow()));
        } catch (DateTimeParseException ex) {
            return OperationResult.fail("ERR_CONFIG_FORMAT", key, "Field '" + key + "' must be valid HH:mm time: " + strResult.getValueOrThrow());
        }
    }

    private static OperationResult<Set<String>> readDepartments(Map<?, ?> map) {
        Object raw = map.get("supportedDepartments");
        if (raw == null) {
            return OperationResult.fail("ERR_CONFIG_MISSING", "supportedDepartments", "Missing required list: supportedDepartments");
        }
        if (!(raw instanceof List<?> list)) {
            return OperationResult.fail("ERR_CONFIG_TYPE", "supportedDepartments", "supportedDepartments must be a YAML list");
        }
        if (list.isEmpty()) {
            return OperationResult.fail("ERR_CONFIG_VALIDATION", "supportedDepartments", "supportedDepartments must contain at least one department");
        }
        Set<String> departments = new LinkedHashSet<>();
        for (Object item : list) {
            if (!(item instanceof String s) || s.isBlank()) {
                return OperationResult.fail("ERR_CONFIG_TYPE", "supportedDepartments", "Every department entry must be a non-blank string");
            }
            departments.add(s.trim());
        }
        return OperationResult.ok(departments);
    }

    private static OperationResult<Map<PriorityTier, Integer>> readPriorityWeights(Map<?, ?> map) {
        Object raw = map.get("priorityWeights");
        if (raw == null) {
            return OperationResult.fail("ERR_CONFIG_MISSING", "priorityWeights", "Missing required map: priorityWeights");
        }
        if (!(raw instanceof Map<?, ?> rawWeights)) {
            return OperationResult.fail("ERR_CONFIG_TYPE", "priorityWeights", "priorityWeights must be a YAML mapping");
        }

        EnumMap<PriorityTier, Integer> weights = new EnumMap<>(PriorityTier.class);
        for (Map.Entry<?, ?> entry : rawWeights.entrySet()) {
            if (!(entry.getKey() instanceof String keyStr)) {
                return OperationResult.fail("ERR_CONFIG_TYPE", "priorityWeights", "priorityWeights keys must be strings");
            }
            OperationResult<PriorityTier> tierRes = PriorityTier.parse(keyStr);
            if (tierRes.isFailure()) {
                return OperationResult.fail(tierRes.getErrorCode(), "priorityWeights", tierRes.getErrorMessage());
            }
            if (!(entry.getValue() instanceof Number num) || num.intValue() <= 0) {
                return OperationResult.fail("ERR_CONFIG_VALIDATION", "priorityWeights", "Weight for " + keyStr + " must be a positive integer");
            }
            weights.put(tierRes.getValueOrThrow(), num.intValue());
        }

        for (PriorityTier tier : PriorityTier.values()) {
            if (!weights.containsKey(tier)) {
                return OperationResult.fail("ERR_CONFIG_VALIDATION", "priorityWeights", "Missing weight for priority tier: " + tier.name());
            }
        }
        return OperationResult.ok(weights);
    }

    private static OperationResult<Set<PriorityTier>> readUrgentPriorityTiers(Map<?, ?> map) {
        if (!map.containsKey("urgentPriorityTiers") || map.get("urgentPriorityTiers") == null) {
            return OperationResult.ok(EnumSet.of(PriorityTier.EMERGENCY, PriorityTier.URGENT));
        }
        Object raw = map.get("urgentPriorityTiers");
        if (!(raw instanceof List<?> list)) {
            return OperationResult.fail("ERR_CONFIG_TYPE", "urgentPriorityTiers", "urgentPriorityTiers must be a YAML list");
        }
        if (list.isEmpty()) {
            return OperationResult.fail("ERR_CONFIG_VALIDATION", "urgentPriorityTiers", "urgentPriorityTiers must contain at least one priority tier");
        }
        EnumSet<PriorityTier> tiers = EnumSet.noneOf(PriorityTier.class);
        for (Object item : list) {
            if (!(item instanceof String s) || s.isBlank()) {
                return OperationResult.fail("ERR_CONFIG_TYPE", "urgentPriorityTiers", "Every urgentPriorityTiers entry must be a non-blank string");
            }
            OperationResult<PriorityTier> parsed = PriorityTier.parse(s);
            if (parsed.isFailure()) {
                return OperationResult.fail(parsed.getErrorCode(), "urgentPriorityTiers", parsed.getErrorMessage());
            }
            tiers.add(parsed.getValueOrThrow());
        }
        return OperationResult.ok(tiers);
    }
}
