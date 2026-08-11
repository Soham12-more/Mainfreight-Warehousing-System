package com.mfclient.warehousing.error;

/**
 * The API returned a 4xx that means "I disagree with this data" — the request reached
 * Mainfreight and Mainfreight said no.
 *
 * <p>Distinct from {@link MalformedRecordException} in exactly one way that matters to whoever
 * reads the report: this record <em>was</em> sent. That is why {@code RejectStage} exists.
 *
 * <p>Note that not every 4xx lands here. A 401/403 is a credentials problem — our fault, not the
 * record's — and a 429 is a rate limit, which is transient. Only the statuses that genuinely
 * indict the data (400, 409, 422, 404) become business rejections.
 */
public class BusinessRuleRejectedException extends RecordException {

    private final int status;
    private final String apiMessage;

    public BusinessRuleRejectedException(int status, String apiMessage) {
        super("API returned %d: %s".formatted(status, apiMessage));
        this.status = status;
        this.apiMessage = apiMessage;
    }

    public int status() {
        return status;
    }

    public String apiMessage() {
        return apiMessage;
    }
}
