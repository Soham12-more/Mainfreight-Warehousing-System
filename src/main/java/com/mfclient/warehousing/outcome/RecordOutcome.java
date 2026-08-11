package com.mfclient.warehousing.outcome;

import com.mfclient.warehousing.validation.FieldError;

import java.time.Instant;
import java.util.List;

/**
 * What became of one record. Exactly three possibilities, and every record gets one.
 *
 * <p>Sealed so that {@code switch} over it is exhaustive at compile time: add a fourth outcome
 * and every switch stops compiling until someone handles it. That is the "no record is ever
 * silently lost" guarantee expressed as a property the compiler checks, rather than a rule
 * everyone is asked to remember.
 */
public sealed interface RecordOutcome
        permits RecordOutcome.Accepted, RecordOutcome.Rejected, RecordOutcome.Deferred {

    long lineNumber();

    String orderReference();

    /**
     * Mainfreight has the order.
     *
     * @param apiOrderId the returned GUID; null if the API accepted with no body
     * @param source whether we submitted it now, or found it already in the processed log
     */
    record Accepted(long lineNumber, String orderReference, String apiOrderId,
                    Instant at, AcceptSource source) implements RecordOutcome {

        public static Accepted submitted(long lineNumber, String orderReference, String apiOrderId, Instant at) {
            return new Accepted(lineNumber, orderReference, apiOrderId, at, AcceptSource.SUBMITTED);
        }

        /**
         * The reference is already in the processed log, so nothing was sent. Counted as
         * accepted, not skipped — the record's desired end state holds, and calling it anything
         * else would break the arithmetic that proves nothing was lost.
         */
        public static Accepted alreadyProcessed(long lineNumber, String orderReference,
                                                String apiOrderId, Instant at) {
            return new Accepted(lineNumber, orderReference, apiOrderId, at, AcceptSource.ALREADY_PROCESSED);
        }
    }

    /** The record is wrong. Never retried, and every reason is listed. */
    record Rejected(long lineNumber, String orderReference,
                    RejectStage stage, List<FieldError> errors) implements RecordOutcome {

        public Rejected {
            errors = List.copyOf(errors);
        }
    }

    /**
     * The system was unavailable. The record is presumed good and is re-runnable input.
     *
     * @param attempts how many times it was actually tried, so the deferred report distinguishes
     *        "tried three times over 30 seconds" from "never attempted, the breaker was open"
     */
    record Deferred(long lineNumber, String orderReference, String reason,
                    int attempts, Instant lastTried) implements RecordOutcome {
    }

    enum AcceptSource {
        SUBMITTED,
        ALREADY_PROCESSED
    }
}
