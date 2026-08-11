package com.mfclient.warehousing.error;

/**
 * The API rejected <em>us</em>, not the record: a 401 or 403, i.e. a missing, wrong, or
 * unauthorised API key.
 *
 * <p>This is a {@link SystemException} on purpose. A 401 is technically a 4xx, but treating it
 * as a record fault would mark every row in the feed as "rejected — bad data" when the data was
 * fine and the key was wrong. That report would be actively misleading to the person who has to
 * fix it.
 *
 * <p>Not retryable: the key will not become valid on attempt two. The orchestrator aborts the
 * batch and defers every remaining record, which keeps the accounting invariant intact and
 * leaves a re-runnable deferred file behind.
 */
public class FatalConfigurationException extends SystemException {

    private final int status;

    public FatalConfigurationException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }

    @Override
    public boolean retryable() {
        return false;
    }
}
