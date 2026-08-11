package com.mfclient.warehousing.idempotency;

import java.util.Optional;

/**
 * Remembers which order references have already been submitted, across restarts.
 *
 * <p>This is what makes the deferred report re-runnable: feed it back in and the orders that did
 * get through are skipped rather than duplicated. Without it, "retry the failures" would mean
 * "hope nobody re-runs the whole file".
 */
public interface IdempotencyStore {

    /** The Mainfreight order id recorded for this reference, or empty if it is new to us. */
    Optional<String> lookup(String orderReference);

    /**
     * Records a successful submission. Must be durable before it returns — a crash between the
     * API accepting an order and this being written is exactly the case the store exists for.
     */
    void markProcessed(String orderReference, String apiOrderId);

    default boolean alreadyProcessed(String orderReference) {
        return lookup(orderReference).isPresent();
    }
}
