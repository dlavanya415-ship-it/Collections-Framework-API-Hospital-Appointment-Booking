package com.hospital.booking.model;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * Non-crashing typed result container for validation, repository, and service operations.
 * Avoids throwing runtime exceptions for expected validation, wrong-type, or missing-record paths.
 */
public final class OperationResult<T> {
    private final boolean success;
    private final T value;
    private final String errorCode;
    private final String field;
    private final String errorMessage;

    private OperationResult(boolean success, T value, String errorCode, String field, String errorMessage) {
        this.success = success;
        this.value = value;
        this.errorCode = errorCode;
        this.field = field;
        this.errorMessage = errorMessage;
    }

    public static <T> OperationResult<T> ok(T value) {
        return new OperationResult<>(true, value, null, null, null);
    }

    public static <T> OperationResult<T> fail(String errorCode, String field, String errorMessage) {
        return new OperationResult<>(
                false,
                null,
                errorCode == null || errorCode.isBlank() ? "ERR_UNKNOWN" : errorCode,
                field == null ? "" : field,
                errorMessage == null || errorMessage.isBlank() ? "Operation failed" : errorMessage
        );
    }

    public boolean isSuccess() {
        return success;
    }

    public boolean isFailure() {
        return !success;
    }

    public Optional<T> getValue() {
        return Optional.ofNullable(value);
    }

    public T getValueOrThrow() {
        if (!success) {
            throw new IllegalStateException(errorCode + " [" + field + "]: " + errorMessage);
        }
        return value;
    }

    public T orElse(T fallback) {
        return success && value != null ? value : fallback;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getField() {
        return field;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public <R> OperationResult<R> map(Function<? super T, ? extends R> mapper) {
        Objects.requireNonNull(mapper, "mapper must not be null");
        if (!success) {
            return OperationResult.fail(errorCode, field, errorMessage);
        }
        return OperationResult.ok(mapper.apply(value));
    }

    @Override
    public String toString() {
        if (success) {
            return "OperationResult.ok(" + value + ")";
        }
        return "OperationResult.fail(" + errorCode + ", field=" + field + ", message=" + errorMessage + ")";
    }
}
