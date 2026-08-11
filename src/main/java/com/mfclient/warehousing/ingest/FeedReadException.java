package com.mfclient.warehousing.ingest;

import com.mfclient.warehousing.error.ClientException;

/**
 * The feed file itself could not be read — missing, unreadable, no header row, unsupported
 * extension.
 *
 * <p>Sits directly under {@link ClientException} rather than under {@code RecordException} or
 * {@code SystemException} because it is neither: no individual record is at fault, and no
 * retry will help. A run that cannot open its input has produced no records, so the accounting
 * invariant is trivially satisfied at zero. The run aborts and says why.
 */
public class FeedReadException extends ClientException {

    public FeedReadException(String message) {
        super(message);
    }

    public FeedReadException(String message, Throwable cause) {
        super(message, cause);
    }
}
