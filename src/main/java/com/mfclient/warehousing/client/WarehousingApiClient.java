package com.mfclient.warehousing.client;

import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.error.CircuitOpenException;
import com.mfclient.warehousing.error.FatalConfigurationException;
import com.mfclient.warehousing.error.TransientApiException;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderRequest;

/**
 * The only thing in this codebase that touches the network.
 *
 * @see RestWarehousingApiClient the HTTP implementation
 * @see ResilientWarehousingApiClient the retry/breaker decorator around it
 */
public interface WarehousingApiClient {

    /**
     * Submits one order.
     *
     * @param region routes the request; mandatory on every Warehousing API call since Feb 2023
     * @param idempotencyKey the order reference. Sent as a header only if one has been
     *        configured — the portal documents none, so by default this is used for logging and
     *        for the client's own processed-log
     * @return {@link SubmissionResult.Submitted} or {@link SubmissionResult.Rejected4xx} — the
     *         two cases where the API gave a verdict on the record
     * @throws TransientApiException 5xx, 429, timeout, or connect failure — try again
     * @throws CircuitOpenException the breaker is open; the call was not attempted
     * @throws FatalConfigurationException 401/403 — our credentials, not their data
     */
    SubmissionResult submit(WarehousingOrderRequest request, Region region, String idempotencyKey);
}
