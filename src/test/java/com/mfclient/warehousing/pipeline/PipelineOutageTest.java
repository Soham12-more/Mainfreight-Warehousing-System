package com.mfclient.warehousing.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.mfclient.warehousing.client.ResilientWarehousingApiClient;
import com.mfclient.warehousing.client.RestWarehousingApiClient;
import com.mfclient.warehousing.client.WarehousingApiClient;
import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.config.ResilienceConfig;
import com.mfclient.warehousing.config.RestClientConfig;
import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.idempotency.FileIdempotencyStore;
import com.mfclient.warehousing.idempotency.IdempotencyStore;
import com.mfclient.warehousing.ingest.CsvFeedReader;
import com.mfclient.warehousing.mapping.DefaultOrderMapper;
import com.mfclient.warehousing.outcome.CsvOutcomeSinkFactory;
import com.mfclient.warehousing.support.Feeds;
import com.mfclient.warehousing.validation.DefaultOrderValidator;
import com.mfclient.warehousing.validation.rules.FutureDateRule;
import com.mfclient.warehousing.validation.rules.Iso3166CountryRule;
import com.mfclient.warehousing.validation.rules.LineItemRule;
import com.mfclient.warehousing.validation.rules.PostalCodeRule;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The test that carries the project: a real outage, injected, survived.
 *
 * <p>WireMock's scenario state machine drives it, so there is no {@code Thread.sleep} guessing
 * how long an outage lasts — the stub recovers after a known number of failed calls, and the
 * assertions are about what the pipeline did, not about wall-clock timing.
 *
 * <p>Every stage below the orchestrator is real here: real HTTP, real Resilience4j, real
 * validator, real CSV reports on disk, real idempotency file.
 */
class PipelineOutageTest {

    private static final String ORDER_PATH = "/warehousing/1.1/Customers/Order";
    private static final Clock FIXED =
            Clock.fixed(Instant.parse("2026-08-11T09:00:00Z"), ZoneOffset.UTC);

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @TempDir
    Path temp;

    private ValidatorFactory validatorFactory;
    private ClientProperties properties;
    private CircuitBreaker breaker;

    @BeforeEach
    void setUp() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        properties = properties(Duration.ofMillis(200));
        breaker = CircuitBreakerRegistry
                .of(new ResilienceConfig().warehousingCircuitBreakerConfig(properties))
                .circuitBreaker("outage-" + System.nanoTime());
    }

    @AfterEach
    void tearDown() {
        validatorFactory.close();
    }

    @Test
    @DisplayName("an outage that recovers: retries fire, breaker opens, batch pauses, batch resumes, nothing lost")
    void survivesAnOutageWithZeroLoss() throws IOException {
        // Two 503s — enough to fill the breaker's minimum window and open it — then recovery.
        stubFailure(STARTED, "SECOND-FAILURE");
        stubFailure("SECOND-FAILURE", "RECOVERED");
        stubSuccess("RECOVERED");

        BatchSummary summary = processor().process(feedOf("ORD-1", "ORD-2", "ORD-3", "ORD-4", "ORD-5"));

        assertThat(summary.accepted())
                .as("every record was either submitted or is still waiting; none may vanish")
                .isEqualTo(5);
        assertThat(summary.deferred()).isZero();
        assertThat(summary.rejected()).isZero();
        assertThat(summary.balanced()).isTrue();

        // The whole outage, in order, from the breaker's own event stream. Without these three
        // the test would pass on a run where nothing ever failed, and prove nothing at all.
        assertThat(summary.breakerEvents())
                .as("the outage must actually have happened: open, then half-open, then closed")
                .anyMatch(event -> event.contains("from CLOSED to OPEN"))
                .anyMatch(event -> event.contains("from OPEN to HALF_OPEN"))
                .anyMatch(event -> event.contains("from HALF_OPEN to CLOSED"));
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("an outage that never recovers: every record is deferred, none is rejected, none is lost")
    void sustainedOutageDefersEverything() throws IOException {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .willReturn(aResponse().withStatus(503)));

        BatchSummary summary = processor().process(feedOf("ORD-1", "ORD-2", "ORD-3"));

        assertThat(summary.deferred()).isEqualTo(3);
        assertThat(summary.rejected())
                .as("the records were fine; the world was not. Rejecting them would be a lie")
                .isZero();
        assertThat(summary.accepted()).isZero();
        assertThat(summary.balanced()).isTrue();
    }

    @Test
    @DisplayName("the deferred report is re-runnable: replaying it after recovery submits each order once")
    void deferredRecordsCanBeReplayedWithoutDuplicates() throws IOException {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH)).willReturn(aResponse().withStatus(503)));
        Path feed = feedOf("ORD-1", "ORD-2");
        IdempotencyStore store = new FileIdempotencyStore(properties);

        BatchSummary duringOutage = processor(store).process(feed);
        assertThat(duringOutage.deferred()).isEqualTo(2);

        wireMock.resetAll();
        stubSuccess(null);
        breaker.reset();

        BatchSummary afterRecovery = processor(store).process(feed);
        assertThat(afterRecovery.accepted()).isEqualTo(2);
        assertThat(afterRecovery.duplicatesSuppressed()).isZero();

        // And a third run, the accident every re-run workflow eventually suffers.
        BatchSummary runAgain = processor(store).process(feed);
        assertThat(runAgain.accepted()).isEqualTo(2);
        assertThat(runAgain.duplicatesSuppressed())
                .as("re-running a completed feed must not create duplicate orders")
                .isEqualTo(2);

        wireMock.verify(2, postRequestedFor(urlPathEqualTo(ORDER_PATH)));
    }

    @Test
    @DisplayName("the three reports are written and readable, with the rejects report naming the field")
    void writesReportsAFeedAuthorCanActOn() throws IOException {
        stubSuccess(null);
        Path feed = feedOf(Map.of("ORD-1", Map.of(),
                "ORD-BAD", Map.of("postalCode", "999", "country", "NZ")));

        BatchSummary summary = processor().process(feed);

        Path rejects = temp.resolve("out").resolve("rejected-" + summary.runId() + ".csv");
        Path accepted = temp.resolve("out").resolve("accepted-" + summary.runId() + ".csv");
        Path deferred = temp.resolve("out").resolve("deferred-" + summary.runId() + ".csv");
        Path summaryFile = temp.resolve("out").resolve("summary-" + summary.runId() + ".txt");

        assertThat(accepted).exists();
        assertThat(deferred).as("an empty deferred file is evidence, a missing one is a question").exists();
        assertThat(summaryFile).exists();

        String rejectsCsv = Files.readString(rejects, StandardCharsets.UTF_8);
        assertThat(rejectsCsv)
                .contains("lineNumber,orderReference,stage,field,rule,actualValue")
                .contains("ORD-BAD")
                .contains("VALIDATION")
                .contains("postalCode")
                .contains("4 digits")
                .doesNotContain("ConstraintViolation");

        assertThat(Files.readString(summaryFile, StandardCharsets.UTF_8))
                .contains("== records read  OK");
    }

    @Test
    @DisplayName("a 400 from the API is reported as sent-and-rejected, not as deferred")
    void businessRejectionIsReportedAsSent() throws IOException {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .willReturn(aResponse().withStatus(400)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"code\":\"LOG003.000\",\"message\":\"Party code for 'receiver' is invalid\"}")));

        BatchSummary summary = processor().process(feedOf("ORD-1"));

        assertThat(summary.rejected()).isEqualTo(1);
        assertThat(summary.deferred()).isZero();
        assertThat(summary.balanced()).isTrue();

        String rejectsCsv = Files.readString(
                temp.resolve("out").resolve("rejected-" + summary.runId() + ".csv"), StandardCharsets.UTF_8);
        assertThat(rejectsCsv)
                .contains("API_BUSINESS_RULE")
                .contains("LOG003.000")
                .contains("HTTP 400");
        // A business rejection is answered once, not retried.
        wireMock.verify(1, postRequestedFor(urlPathEqualTo(ORDER_PATH)));
    }

    @Test
    @DisplayName("a wrong API key aborts the batch and defers everything instead of blaming the feed")
    void badApiKeyAbortsWithoutRejectingRecords() throws IOException {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .willReturn(aResponse().withStatus(401)
                        .withBody("{\"code\":\"LOG001.002\",\"message\":\"Credentials you provide are not valid\"}")));

        BatchSummary summary = processor().process(feedOf("ORD-1", "ORD-2", "ORD-3"));

        assertThat(summary.aborted()).isTrue();
        assertThat(summary.deferred()).isEqualTo(3);
        assertThat(summary.rejected()).isZero();
        assertThat(summary.balanced()).isTrue();
        // Once the key is known to be wrong there is nothing to gain by asking again.
        wireMock.verify(1, postRequestedFor(urlPathEqualTo(ORDER_PATH)));
    }

    // ---------------------------------------------------------------- wiring

    private BatchProcessor processor() {
        return processor(new FileIdempotencyStore(properties));
    }

    private BatchProcessor processor(IdempotencyStore idempotency) {
        RestClient restClient = RestClient.builder()
                .baseUrl(wireMock.baseUrl())
                .requestFactory(RestClientConfig.requestFactory(properties.api()))
                .build();
        WarehousingApiClient api = new ResilientWarehousingApiClient(
                new RestWarehousingApiClient(restClient, new ObjectMapper(), properties),
                RetryRegistry.of(new ResilienceConfig().warehousingRetryConfig(properties))
                        .retry("outage-" + System.nanoTime()),
                breaker);

        DefaultOrderValidator validator = new DefaultOrderValidator(
                validatorFactory.getValidator(),
                List.of(new Iso3166CountryRule(), new PostalCodeRule(),
                        new FutureDateRule(FIXED, properties), new LineItemRule()),
                properties);

        return new BatchProcessor(List.of(new CsvFeedReader()), validator, idempotency,
                new DefaultOrderMapper(), api, new CsvOutcomeSinkFactory(properties),
                breaker, Clock.systemUTC(), properties);
    }

    private ClientProperties properties(Duration openStateDuration) {
        return new ClientProperties(
                new ClientProperties.Api(wireMock.baseUrl(), "test-key", Region.NZ, ORDER_PATH,
                        Duration.ofSeconds(2), Duration.ofSeconds(5), "",
                        List.of("TLSv1.2", "TLSv1.3")),
                new ClientProperties.Feed(temp.resolve("in"), temp.resolve("out")),
                new ClientProperties.Idempotency(temp.resolve("state/processed.log"), true),
                new ClientProperties.Validation(365),
                new ClientProperties.Resilience(
                        new ClientProperties.Resilience.Retry(3, Duration.ofMillis(5), 2.0),
                        new ClientProperties.Resilience.CircuitBreaker(4, 2, 50f, openStateDuration, 2),
                        new ClientProperties.Resilience.Pause(
                                Duration.ofMillis(20), Duration.ofSeconds(5), 3)));
    }

    private void stubFailure(String fromState, String toState) {
        wireMock.stubFor(post(urlPathEqualTo(ORDER_PATH))
                .inScenario("outage")
                .whenScenarioStateIs(fromState)
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo(toState));
    }

    private void stubSuccess(String state) {
        var stub = post(urlPathEqualTo(ORDER_PATH));
        if (state != null) {
            stub = stub.inScenario("outage").whenScenarioStateIs(state);
        }
        wireMock.stubFor(stub.willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"id\":\"api-id\"}")));
    }

    private Path feedOf(String... references) throws IOException {
        Map<String, Map<String, String>> rows = new LinkedHashMap<>();
        for (String reference : references) {
            rows.put(reference, Map.of());
        }
        return feedOf(rows);
    }

    private Path feedOf(Map<String, Map<String, String>> rows) throws IOException {
        StringBuilder csv = new StringBuilder(Feeds.CSV_HEADER).append('\n');
        rows.forEach((reference, overrides) -> {
            Map<String, String> fields = new LinkedHashMap<>(Feeds.validFields());
            fields.put("orderReference", reference);
            fields.putAll(overrides);
            csv.append(Feeds.csvRow(fields)).append('\n');
        });
        Path feed = temp.resolve("feed.csv");
        Files.writeString(feed, csv.toString(), StandardCharsets.UTF_8);
        return feed;
    }
}
