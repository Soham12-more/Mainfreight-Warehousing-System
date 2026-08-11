package com.mfclient.warehousing.validation;

import com.mfclient.warehousing.domain.Order;

import java.util.Comparator;
import java.util.List;

/**
 * Either a domain {@link Order} that passed every rule, or the complete list of reasons it
 * didn't. There is no third state and no null.
 *
 * <p>Sealed so that {@code switch} over it is exhaustive at compile time.
 */
public sealed interface ValidationResult
        permits ValidationResult.Valid, ValidationResult.Invalid {

    /**
     * The order reference as best we know it. Present even on failure — a rejects row with no
     * reference is nearly useless to whoever has to find the offending line.
     */
    String reference();

    record Valid(Order order) implements ValidationResult {
        @Override
        public String reference() {
            return order.orderReference();
        }
    }

    record Invalid(String reference, List<FieldError> errors) implements ValidationResult {

        public Invalid {
            reference = reference == null || reference.isBlank() ? "(unknown)" : reference;
            // Stable ordering: the report should not shuffle between runs of the same file.
            errors = errors.stream()
                    .sorted(Comparator.comparing(FieldError::field).thenComparing(FieldError::rule))
                    .distinct()
                    .toList();
        }
    }

    static ValidationResult valid(Order order) {
        return new Valid(order);
    }

    static ValidationResult invalid(String reference, List<FieldError> errors) {
        return new Invalid(reference, errors);
    }
}
