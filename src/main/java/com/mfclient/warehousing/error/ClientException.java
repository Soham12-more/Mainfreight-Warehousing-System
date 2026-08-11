package com.mfclient.warehousing.error;

/**
 * Root of the client's exception hierarchy.
 *
 * <p>Every failure this client can suffer is one of exactly two kinds, and the two demand
 * opposite responses:
 *
 * <ul>
 *   <li>{@link RecordException} — the <em>record</em> is wrong. Retrying is pointless; it will
 *       fail identically forever. Reject it, name the field, move on.
 *   <li>{@link SystemException} — the <em>system</em> is unavailable. The record may be perfect.
 *       Retry it, and if the outage is sustained, defer it. Never write it to the rejects report.
 * </ul>
 *
 * Conflating the two is the classic integration bug: retrying a 400 twelve times, or
 * dead-lettering a record that would have worked two seconds later.
 */
public abstract class ClientException extends RuntimeException {

    protected ClientException(String message) {
        super(message);
    }

    protected ClientException(String message, Throwable cause) {
        super(message, cause);
    }
}
