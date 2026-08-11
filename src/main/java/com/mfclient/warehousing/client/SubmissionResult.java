package com.mfclient.warehousing.client;

/**
 * What the API said about one record — when it said anything at all.
 *
 * <p>Two variants, not three. The architecture sketch had a {@code Transient5xx} case here; it
 * became {@link com.mfclient.warehousing.error.TransientApiException} instead, for one concrete
 * reason: Resilience4j's retry and circuit breaker both key off <em>exceptions</em>. Modelling a
 * 5xx as a return value would mean configuring {@code recordResult} and {@code retryOnResult}
 * predicates in parallel with the exception ones, so the same taxonomy would live in two places
 * and could drift.
 *
 * <p>The pleasant side effect is that the breaker now counts exactly the right things. A 400 is
 * a normal return, so a feed full of bad data cannot trip the breaker and stall a batch that is
 * working perfectly. Only genuine system failures do.
 */
public sealed interface SubmissionResult
        permits SubmissionResult.Submitted, SubmissionResult.Rejected4xx {

    /**
     * Accepted by Mainfreight.
     *
     * @param apiOrderId the GUID from the response body; the handle for Update and Delete. Null
     *        when the API answered 204, which the portal documents as a valid success with no
     *        body
     */
    record Submitted(String apiOrderId) implements SubmissionResult {
    }

    /**
     * The request reached Mainfreight and Mainfreight disagreed with the data. Retrying is
     * pointless — this is a property of the record, not of the moment.
     */
    record Rejected4xx(int status, String message) implements SubmissionResult {
    }
}
