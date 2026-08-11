package com.mfclient.warehousing.error;

/**
 * A 5xx, a 429, a read timeout, or a connect failure — the next attempt may well succeed.
 * The only retryable exception in the hierarchy.
 */
public class TransientApiException extends SystemException {

    private final Integer status;

    public TransientApiException(String message) {
        this(message, null, null);
    }

    public TransientApiException(String message, Integer status) {
        this(message, status, null);
    }

    public TransientApiException(String message, Integer status, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    /** HTTP status if the failure carried one; {@code null} for timeouts and connect failures. */
    public Integer status() {
        return status;
    }

    @Override
    public boolean retryable() {
        return true;
    }
}
