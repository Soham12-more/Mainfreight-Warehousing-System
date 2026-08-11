package com.mfclient.warehousing.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.error.FatalConfigurationException;
import com.mfclient.warehousing.error.TransientApiException;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderRequest;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * The HTTP call itself. No retry logic lives here — that is
 * {@link ResilientWarehousingApiClient}'s job, and separating them is what makes the status
 * mapping below testable against WireMock without waiting for backoffs.
 *
 * <p>The status mapping <em>is</em> the §1 taxonomy made executable:
 *
 * <pre>
 * 2xx         -> Submitted                    accepted; record the returned id
 * 400 409 422 -> Rejected4xx                   the record is wrong; never retry
 * 404         -> Rejected4xx                   an unknown warehouse/customer/SKU reads as 404
 * 401 403     -> FatalConfigurationException   our key is wrong; abort, do not blame records
 * 408 429     -> TransientApiException         back off and try again
 * 5xx         -> TransientApiException         back off and try again
 * timeout/IO  -> TransientApiException         back off and try again
 * </pre>
 *
 * <p>The two lines worth pausing on are 401 and 429. Both are 4xx, and a naive "4xx means the
 * record is bad" rule would file every record of a run under "rejected — bad data" when the
 * truth is a stale API key or a rate limit. That report would send a feed author hunting for a
 * data problem that does not exist.
 */
@Component
public class RestWarehousingApiClient implements WarehousingApiClient {

    private static final Logger log = LoggerFactory.getLogger(RestWarehousingApiClient.class);
    private static final int MAX_MESSAGE_LENGTH = 400;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final ClientProperties.Api api;

    public RestWarehousingApiClient(RestClient warehousingRestClient, ObjectMapper objectMapper,
                                    ClientProperties properties) {
        this.restClient = warehousingRestClient;
        this.objectMapper = objectMapper;
        this.api = properties.api();
    }

    @Override
    public SubmissionResult submit(WarehousingOrderRequest request, Region region, String idempotencyKey) {
        ResponseEntity<String> response;
        try {
            response = restClient.post()
                    .uri(builder -> builder.path(api.orderPath())
                            .queryParam("region", region.name())
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> {
                        headers.set(HttpHeaders.AUTHORIZATION, "Secret " + api.apiKey());
                        if (api.sendsIdempotencyHeader()) {
                            headers.set(api.idempotencyHeader(), idempotencyKey);
                        }
                    })
                    .body(request)
                    // Take every status as a normal return: this method, not RestClient's
                    // defaults, decides what each one means.
                    .retrieve()
                    .onStatus(status -> true, (req, res) -> { })
                    .toEntity(String.class);
        } catch (ResourceAccessException e) {
            // Connect refused, connect timeout, read timeout — no status, no verdict, retry.
            throw new TransientApiException(
                    "could not reach the Warehousing API: " + rootMessage(e), null, e);
        }

        int status = response.getStatusCode().value();
        String body = response.getBody();

        if (response.getStatusCode().is2xxSuccessful()) {
            return new SubmissionResult.Submitted(readOrderId(body, idempotencyKey));
        }
        if (status == 401 || status == 403) {
            throw new FatalConfigurationException(status,
                    "the Warehousing API rejected our credentials (HTTP %d: %s). Check MF_API_KEY — "
                            .formatted(status, describe(body))
                            + "no records will be marked rejected for this.");
        }
        if (status == 408 || status == 429) {
            throw new TransientApiException(
                    "API asked us to slow down or timed out (HTTP %d: %s)".formatted(status, describe(body)),
                    status);
        }
        if (response.getStatusCode().is5xxServerError()) {
            throw new TransientApiException(
                    "API is unavailable (HTTP %d: %s)".formatted(status, describe(body)), status);
        }
        return new SubmissionResult.Rejected4xx(status, describe(body));
    }

    /**
     * Pulls {@code id} out of the response. A 204, or a 200 with an empty body, is a documented
     * success — the order was created, we just were not told its GUID. Treating that as a
     * failure would resubmit an order that already exists.
     */
    private String readOrderId(String body, String orderReference) {
        if (body == null || body.isBlank()) {
            log.debug("order {} accepted with an empty body; no API id returned", orderReference);
            return null;
        }
        try {
            WarehousingOrderResponse parsed = objectMapper.readValue(body, WarehousingOrderResponse.class);
            return parsed.id();
        } catch (Exception e) {
            log.warn("order {} was accepted but its response body could not be parsed: {}",
                    orderReference, e.getMessage());
            return null;
        }
    }

    /**
     * A human-usable one-liner from an error body. The portal publishes error codes such as
     * {@code LOG003.000 Party type '{0}' ... is missing or invalid} but no single body schema,
     * so this looks for the usual field names and falls back to the raw text.
     */
    private String describe(String body) {
        if (body == null || body.isBlank()) {
            return "(no response body)";
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            for (String field : new String[]{"message", "detail", "title", "error", "description"}) {
                JsonNode node = root.path(field);
                if (node.isTextual() && !node.asText().isBlank()) {
                    JsonNode code = root.path("code");
                    return code.isTextual()
                            ? code.asText() + ": " + node.asText()
                            : node.asText();
                }
            }
        } catch (Exception ignored) {
            // Not JSON, or not a shape we know: the raw body is still the best evidence.
        }
        String flattened = body.replaceAll("\\s+", " ").trim();
        return flattened.length() <= MAX_MESSAGE_LENGTH
                ? flattened
                : flattened.substring(0, MAX_MESSAGE_LENGTH) + "…";
    }

    private static String rootMessage(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }
}
