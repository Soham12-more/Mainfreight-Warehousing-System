package com.mfclient.warehousing.error;

/**
 * The breaker is open: do not even attempt the call.
 *
 * <p>Not retryable <em>at this level</em> — hammering an open breaker just burns the backoff
 * budget for nothing. The orchestrator handles it instead, by pausing the batch until the
 * breaker half-opens and then re-attempting the same record. That is the difference between
 * "survived an outage with zero loss" and "dead-lettered 400 perfectly good records".
 */
public class CircuitOpenException extends SystemException {

    public CircuitOpenException(String message) {
        super(message);
    }

    public CircuitOpenException(String message, Throwable cause) {
        super(message, cause);
    }

    @Override
    public boolean retryable() {
        return false;
    }
}
