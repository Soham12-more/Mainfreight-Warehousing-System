package com.mfclient.warehousing.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.config.RestClientConfig;
import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.error.FatalConfigurationException;
import com.mfclient.warehousing.error.TransientApiException;
import com.mfclient.warehousing.mapping.DefaultOrderMapper;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderRequest;
import com.mfclient.warehousing.support.Feeds;
import com.mfclient.warehousing.support.TestProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.web.client.RestClient;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The HTTP contract, against a stub that behaves like the documented API.
 *
 * <p>What this proves without a sandbox key: the URL and its mandatory {@code region} parameter,
 * the {@code Authorization: Secret <key>} scheme, the request body shape, response parsing —
 * and, most importantly, that each documented status code becomes the right kind of failure.
 */
class RestWarehousingApiClientTest {

    private static final String ORDER_PATH = "/warehousing/1.1/Customers/Order";

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final WarehousingOrderRequest request = new DefaultOrderMapper().toRequest(Feeds.validOrder());

    @Test
    @DisplayName("a 200 is accepted and the returned id is read out of the body")
    void acceptsA200AndReadsTheId() {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"3f2a1b8c-0000-4a2b-9c3d-1e2f3a4b5c6d\",\"orderReference\":\"ORD-10001\"}")));

        SubmissionResult result = client().submit(request, Region.NZ, "ORD-10001");

        assertThat(result).isInstanceOf(SubmissionResult.Submitted.class);
        assertThat(((SubmissionResult.Submitted) result).apiOrderId())
                .isEqualTo("3f2a1b8c-0000-4a2b-9c3d-1e2f3a4b5c6d");
    }

    @Test
    @DisplayName("the region parameter and the Secret auth scheme are sent exactly as documented")
    void sendsTheDocumentedHeadersAndQueryParameter() {
        stubCreated();

        client().submit(request, Region.AU, "ORD-10001");

        wireMock.verify(postRequestedFor(urlPathEqualTo(ORDER_PATH))
                .withQueryParam("region", equalTo("AU"))
                .withHeader("Authorization", equalTo("Secret test-key"))
                .withHeader("Content-Type", equalTo("application/json")));
    }

    @Test
    @DisplayName("the body carries the API's field names, not the feed's")
    void sendsTheContractBody() {
        stubCreated();

        client().submit(request, Region.NZ, "ORD-10001");

        wireMock.verify(postRequestedFor(urlPathEqualTo(ORDER_PATH))
                .withRequestBody(matchingJsonPath("$.orderReference", equalTo("ORD-10001")))
                .withRequestBody(matchingJsonPath("$.warehouse.code", equalTo("1041")))
                .withRequestBody(matchingJsonPath("$.receiver.postCode", equalTo("1010")))
                .withRequestBody(matchingJsonPath("$.receiver.place", equalTo("Auckland")))
                .withRequestBody(matchingJsonPath("$.orderLines[0].product.code", equalTo("SKU-001")))
                .withRequestBody(matchingJsonPath("$.requiredDate", equalTo("2026-09-30"))));
    }

    @Test
    @DisplayName("no idempotency header is sent unless one has been configured")
    void sendsNoIdempotencyHeaderByDefault() {
        stubCreated();

        client().submit(request, Region.NZ, "ORD-10001");

        wireMock.verify(postRequestedFor(urlPathEqualTo(ORDER_PATH))
                .withoutHeader("Idempotency-Key"));
    }

    @Test
    @DisplayName("configuring a header name starts sending the order reference in it, with no code change")
    void sendsIdempotencyHeaderWhenConfigured() {
        stubCreated();

        client(withIdempotencyHeader("Idempotency-Key")).submit(request, Region.NZ, "ORD-10001");

        wireMock.verify(postRequestedFor(urlPathEqualTo(ORDER_PATH))
                .withHeader("Idempotency-Key", equalTo("ORD-10001")));
    }

    @Test
    @DisplayName("a 204 is a success, not a failure — the portal documents it as one")
    void treats204AsAccepted() {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH)).willReturn(aResponse().withStatus(204)));

        SubmissionResult result = client().submit(request, Region.NZ, "ORD-10001");

        assertThat(result).isInstanceOf(SubmissionResult.Submitted.class);
        assertThat(((SubmissionResult.Submitted) result).apiOrderId()).isNull();
    }

    @Test
    @DisplayName("a 400 becomes a business rejection carrying the API's own message")
    void treats400AsBusinessRejection() {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .willReturn(aResponse().withStatus(400)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"code\":\"LOG003.000\",\"message\":\"Party type 'receiver' is missing or invalid\"}")));

        SubmissionResult result = client().submit(request, Region.NZ, "ORD-10001");

        assertThat(result).isInstanceOf(SubmissionResult.Rejected4xx.class);
        SubmissionResult.Rejected4xx rejected = (SubmissionResult.Rejected4xx) result;
        assertThat(rejected.status()).isEqualTo(400);
        assertThat(rejected.message()).contains("LOG003.000").contains("Party type");
    }

    @Test
    @DisplayName("a 401 is a configuration failure, never a record rejection")
    void treats401AsFatalConfiguration() {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .willReturn(aResponse().withStatus(401)
                        .withBody("{\"code\":\"LOG001.002\",\"message\":\"Credentials you provide are not valid\"}")));

        assertThatThrownBy(() -> client().submit(request, Region.NZ, "ORD-10001"))
                .isInstanceOf(FatalConfigurationException.class)
                .hasMessageContaining("MF_API_KEY");
    }

    @Test
    @DisplayName("a 429 is transient — we were told to slow down, not that the record is wrong")
    void treats429AsTransient() {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH)).willReturn(aResponse().withStatus(429)));

        assertThatThrownBy(() -> client().submit(request, Region.NZ, "ORD-10001"))
                .isInstanceOf(TransientApiException.class)
                .satisfies(e -> assertThat(((TransientApiException) e).retryable()).isTrue());
    }

    @Test
    @DisplayName("a 500 is transient")
    void treats500AsTransient() {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH)).willReturn(aResponse().withStatus(500)));

        assertThatThrownBy(() -> client().submit(request, Region.NZ, "ORD-10001"))
                .isInstanceOf(TransientApiException.class);
    }

    @Test
    @DisplayName("a dropped connection is transient, not a verdict on the record")
    void treatsConnectionFailureAsTransient() {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThatThrownBy(() -> client().submit(request, Region.NZ, "ORD-10001"))
                .isInstanceOf(TransientApiException.class);
    }

    @Test
    @DisplayName("a server that never answers hits the read timeout instead of hanging the batch")
    void readTimeoutIsEnforced() {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .willReturn(aResponse().withStatus(200).withFixedDelay(3_000)));

        assertThatThrownBy(() -> clientWithReadTimeout(Duration.ofMillis(300))
                .submit(request, Region.NZ, "ORD-10001"))
                .isInstanceOf(TransientApiException.class)
                .hasMessageContaining("could not reach");
    }

    @Test
    @DisplayName("an accepted order with an unreadable body is still accepted, not resubmitted")
    void unparseableSuccessBodyIsStillAccepted() {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .willReturn(aResponse().withStatus(200).withBody("<html>proxy says hello</html>")));

        SubmissionResult result = client().submit(request, Region.NZ, "ORD-10001");

        assertThat(result).isInstanceOf(SubmissionResult.Submitted.class);
        assertThat(((SubmissionResult.Submitted) result).apiOrderId()).isNull();
    }

    @Test
    @DisplayName("the request is valid JSON matching the documented example shape")
    void bodyMatchesTheDocumentedExample() {
        stubCreated();

        client().submit(request, Region.NZ, "ORD-10001");

        wireMock.verify(postRequestedFor(urlPathEqualTo(ORDER_PATH))
                .withRequestBody(equalToJson("""
                        {
                          "orderReference": "ORD-10001",
                          "customerOrderReference": "PO-55501",
                          "warehouse": { "code": "1041" },
                          "customer": { "code": "ACME" },
                          "receiver": {
                            "code": "CONS-1",
                            "name": "Kiwi Retail Ltd",
                            "address1": "12 Victoria Street",
                            "place": "Auckland",
                            "postCode": "1010",
                            "country": "NZ"
                          },
                          "requiredDate": "2026-09-30",
                          "orderType": "OUTBOUND",
                          "orderLines": [
                            { "lineNo": 1, "units": 5, "product": { "code": "SKU-001" },
                              "packType": "CARTON", "weight": 12.5 },
                            { "lineNo": 2, "units": 3, "product": { "code": "SKU-002" },
                              "packType": "EACH" }
                          ]
                        }
                        """, true, false)));
    }

    private void stubCreated() {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"generated-id\"}")));
    }

    private RestWarehousingApiClient client() {
        return client(properties(""));
    }

    private RestWarehousingApiClient client(ClientProperties properties) {
        RestClient restClient = RestClient.builder()
                .baseUrl(wireMock.baseUrl())
                .requestFactory(RestClientConfig.requestFactory(properties.api()))
                .build();
        return new RestWarehousingApiClient(restClient, objectMapper, properties);
    }

    private RestWarehousingApiClient clientWithReadTimeout(Duration readTimeout) {
        ClientProperties base = properties("");
        ClientProperties impatient = new ClientProperties(
                new ClientProperties.Api(base.api().baseUrl(), base.api().apiKey(), Region.NZ,
                        ORDER_PATH, Duration.ofSeconds(2), readTimeout, "",
                        List.of("TLSv1.2", "TLSv1.3")),
                base.feed(), base.idempotency(), base.validation(), base.resilience());
        return client(impatient);
    }

    private ClientProperties withIdempotencyHeader(String header) {
        return properties(header);
    }

    private ClientProperties properties(String idempotencyHeader) {
        ClientProperties base = TestProperties.defaults(Path.of("target/out"), Path.of("target/state.log"));
        return new ClientProperties(
                new ClientProperties.Api(wireMock.baseUrl(), "test-key", Region.NZ, ORDER_PATH,
                        Duration.ofSeconds(2), Duration.ofSeconds(5), idempotencyHeader,
                        List.of("TLSv1.2", "TLSv1.3")),
                base.feed(), base.idempotency(), base.validation(), base.resilience());
    }
}
