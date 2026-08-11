package com.mfclient.warehousing.error;

import com.mfclient.warehousing.validation.FieldError;

import java.util.List;

/**
 * The record failed pre-flight validation and was <strong>never sent to the API</strong>.
 *
 * <p>Carries the full list of field errors rather than only the first, so one pass over the
 * feed tells its author everything wrong with a row.
 */
public class MalformedRecordException extends RecordException {

    private final long lineNumber;
    private final String orderReference;
    private final transient List<FieldError> errors;

    public MalformedRecordException(long lineNumber, String orderReference, List<FieldError> errors) {
        super("line %d (%s): %d validation error(s)".formatted(lineNumber, orderReference, errors.size()));
        this.lineNumber = lineNumber;
        this.orderReference = orderReference;
        this.errors = List.copyOf(errors);
    }

    public long lineNumber() {
        return lineNumber;
    }

    public String orderReference() {
        return orderReference;
    }

    public List<FieldError> errors() {
        return errors;
    }
}
