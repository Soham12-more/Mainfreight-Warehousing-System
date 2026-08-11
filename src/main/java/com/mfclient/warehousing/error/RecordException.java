package com.mfclient.warehousing.error;

/**
 * The record is at fault. <strong>Never retried</strong> — a 400 repeated is still a 400.
 *
 * <p>Everything under this type ends up in the rejects report with a field and a rule a
 * non-engineer can act on.
 */
public abstract class RecordException extends ClientException {

    protected RecordException(String message) {
        super(message);
    }

    protected RecordException(String message, Throwable cause) {
        super(message, cause);
    }
}
