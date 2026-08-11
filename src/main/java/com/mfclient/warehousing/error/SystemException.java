package com.mfclient.warehousing.error;

/**
 * The system is at fault. The record may be perfectly good.
 *
 * <p><strong>Nothing under this type is ever written to the rejects report.</strong> The record
 * wasn't wrong; the world was. It goes to deferred, which is re-runnable input.
 *
 * <p>{@link #retryable()} is the single predicate the retry policy consults. It is a method
 * rather than an {@code instanceof} chain so that adding a subtype forces its author to answer
 * the question "should this be retried?" instead of inheriting an answer by accident.
 */
public abstract class SystemException extends ClientException {

    protected SystemException(String message) {
        super(message);
    }

    protected SystemException(String message, Throwable cause) {
        super(message, cause);
    }

    /** Whether attempting the same call again could plausibly succeed. */
    public abstract boolean retryable();
}
