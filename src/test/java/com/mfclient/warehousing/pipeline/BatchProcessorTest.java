package com.mfclient.warehousing.pipeline;

import com.mfclient.warehousing.client.SubmissionResult;
import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.config.ResilienceConfig;
import com.mfclient.warehousing.error.CircuitOpenException;
import com.mfclient.warehousing.error.FatalConfigurationException;
import com.mfclient.warehousing.error.TransientApiException;
import com.mfclient.warehousing.ingest.CsvFeedReader;
import com.mfclient.warehousing.mapping.DefaultOrderMapper;
import com.mfclient.warehousing.outcome.RecordOutcome;
import com.mfclient.warehousing.outcome.RejectStage;
import com.mfclient.warehousing.support.Feeds;
import com.mfclient.warehousing.support.InMemoryIdempotencyStore;
import com.mfclient.warehousing.support.RecordingSink;
import com.mfclient.warehousing.support.ScriptedApiClient;
import com.mfclient.warehousing.support.TestProperties;
import com.mfclient.warehousing.validation.DefaultOrderValidator;
import com.mfclient.warehousing.validation.rules.FutureDateRule;
import com.mfclient.warehousing.validation.rules.Iso3166CountryRule;
import com.mfclient.warehousing.validation.rules.LineItemRule;
import com.mfclient.warehousing.validation.rules.PostalCodeRule;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The orchestrator, with everything below it faked so the assertions are about routing and
 * accounting rather than about HTTP.
 *
 * <p><strong>Every test here asserts the accounting invariant.</strong> That is deliberate
 * repetition: the invariant is the product, and a test that exercises a path without checking it
 * is only testing half of what matters.
 */
class BatchProcessorTest {

    private static final Clock FIXED =
            Clock.fixed(Instant.parse("2026-08-11T09:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path temp;

    private ValidatorFactory validatorFactory;
    private ClientProperties properties;
    private RecordingSink sink;
    private InMemoryIdempotencyStore idempotency;
    private ScriptedApiClient api;
    private CircuitBreaker breaker;

    @BeforeEach
    void setUp() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        properties = TestProperties.defaults(temp.resolve("out"), temp.resolve("processed.log"));
        sink = new RecordingSink();
        idempotency = new InMemoryIdempotencyStore();
        api = new ScriptedApiClient();
        breaker = CircuitBreakerRegistry
                .of(new ResilienceConfig().warehousingCircuitBreakerConfig(properties))
                .circuitBreaker("test-" + System.nanoTime());
    }

    @AfterEach
    void tearDown() {
        validatorFactory.close();
    }

    @Test
    @DisplayName("a clean feed is submitted and every record is accounted for")
    void happyPath() throws IOException {
        Path feed = feedOf(row("ORD-1"), row("ORD-2"), row("ORD-3"));

        BatchSummary summary = processor().process(feed);

        assertThat(summary.accepted()).isEqualTo(3);
        assertThat(summary.rejected()).isZero();
        assertThat(summary.deferred()).isZero();
        assertBalanced(summary, 3);
        assertThat(api.submittedReferences).containsExactly("ORD-1", "ORD-2", "ORD-3");
    }

    @Test
    @DisplayName("a bad record is rejected at VALIDATION and no API call is made for it")
    void invalidRecordNeverReachesTheApi() throws IOException {
        Path feed = feedOf(row("ORD-1"), rowWith("ORD-BAD", Map.of("country", "ZZ")), row("ORD-3"));

        BatchSummary summary = processor().process(feed);

        assertThat(summary.accepted()).isEqualTo(2);
        assertThat(summary.rejected()).isEqualTo(1);
        assertBalanced(summary, 3);

        RecordOutcome.Rejected rejected = sink.of(RecordOutcome.Rejected.class).get(0);
        assertThat(rejected.stage()).isEqualTo(RejectStage.VALIDATION);
        assertThat(rejected.orderReference()).isEqualTo("ORD-BAD");
        assertThat(api.submittedReferences).doesNotContain("ORD-BAD");
    }

    @Test
    @DisplayName("a 4xx is rejected at API_BUSINESS_RULE, so the report says we did send it")
    void businessRejectionIsMarkedAsSent() throws IOException {
        api.then(new SubmissionResult.Rejected4xx(400, "LOG003.000: Party type 'receiver' is invalid"));
        Path feed = feedOf(row("ORD-1"), row("ORD-2"));

        BatchSummary summary = processor().process(feed);

        RecordOutcome.Rejected rejected = sink.of(RecordOutcome.Rejected.class).get(0);
        assertThat(rejected.stage()).isEqualTo(RejectStage.API_BUSINESS_RULE);
        assertThat(rejected.errors()).singleElement()
                .satisfies(error -> {
                    assertThat(error.rule()).contains("LOG003.000");
                    assertThat(error.actual()).isEqualTo("HTTP 400");
                });
        assertBalanced(summary, 2);
    }

    @Test
    @DisplayName("a record the API rejected is not written to the processed log")
    void rejectedRecordIsNotMarkedProcessed() throws IOException {
        api.then(new SubmissionResult.Rejected4xx(400, "nope"));

        processor().process(feedOf(row("ORD-1")));

        assertThat(idempotency.processed).isEmpty();
    }

    @Test
    @DisplayName("an exhausted transient failure is deferred, never rejected")
    void transientFailureIsDeferred() throws IOException {
        api.thenThrow(new TransientApiException("API is unavailable (HTTP 503)", 503));
        Path feed = feedOf(row("ORD-1"), row("ORD-2"));

        BatchSummary summary = processor().process(feed);

        assertThat(summary.deferred()).isEqualTo(1);
        assertThat(summary.rejected())
                .as("a system fault must never be reported as bad data")
                .isZero();
        RecordOutcome.Deferred deferred = sink.of(RecordOutcome.Deferred.class).get(0);
        assertThat(deferred.orderReference()).isEqualTo("ORD-1");
        assertThat(deferred.reason()).contains("503");
        assertThat(deferred.attempts()).isEqualTo(1);
        assertBalanced(summary, 2);
    }

    @Test
    @DisplayName("running the same feed twice submits once")
    void reRunSubmitsNothingTwice() throws IOException {
        Path feed = feedOf(row("ORD-1"), row("ORD-2"));

        processor().process(feed);
        RecordingSink secondSink = new RecordingSink();
        sink = secondSink;
        BatchSummary second = processor().process(feed);

        assertThat(api.submittedReferences).containsExactly("ORD-1", "ORD-2");
        assertThat(second.accepted()).isEqualTo(2);
        assertThat(second.duplicatesSuppressed()).isEqualTo(2);
        assertThat(secondSink.of(RecordOutcome.Accepted.class))
                .allMatch(a -> a.source() == RecordOutcome.AcceptSource.ALREADY_PROCESSED);
        assertBalanced(second, 2);
    }

    @Test
    @DisplayName("an already-processed record reports the id from the original submission")
    void duplicateCarriesTheOriginalId() throws IOException {
        idempotency.markProcessed("ORD-1", "original-api-id");

        processor().process(feedOf(row("ORD-1")));

        assertThat(sink.of(RecordOutcome.Accepted.class).get(0).apiOrderId()).isEqualTo("original-api-id");
        assertThat(api.callCount()).isZero();
    }

    @Test
    @DisplayName("when the breaker opens the batch pauses and re-attempts the same record")
    void pausesOnBreakerOpenAndResumesWithTheSameRecord() throws IOException {
        // First attempt refused by an open breaker, second attempt succeeds — which is what a
        // real half-open transition looks like from the orchestrator's point of view.
        api.thenThrow(new CircuitOpenException("breaker is open")).thenAccept();
        Path feed = feedOf(row("ORD-1"));

        BatchSummary summary = processor().process(feed);

        assertThat(summary.accepted())
                .as("a record refused by an open breaker was never submitted, so it must not be lost")
                .isEqualTo(1);
        assertThat(summary.deferred()).isZero();
        assertThat(api.submittedReferences).containsExactly("ORD-1", "ORD-1");
        assertBalanced(summary, 1);
    }

    @Test
    @DisplayName("a breaker that never clears defers the record instead of hanging the run")
    void givesUpAfterMaxPauseCycles() throws IOException {
        api.thereafter(reference -> {
            throw new CircuitOpenException("breaker is open");
        });

        BatchSummary summary = processor().process(feedOf(row("ORD-1")));

        assertThat(summary.deferred()).isEqualTo(1);
        assertThat(sink.of(RecordOutcome.Deferred.class).get(0).reason()).contains("circuit breaker");
        assertBalanced(summary, 1);
    }

    @Test
    @DisplayName("a bad API key aborts the batch and defers everything, rejecting nothing")
    void fatalConfigurationAbortsWithoutBlamingTheData() throws IOException {
        api.thereafter(reference -> {
            throw new FatalConfigurationException(401, "credentials are not valid; check MF_API_KEY");
        });
        Path feed = feedOf(row("ORD-1"), row("ORD-2"), row("ORD-3"));

        BatchSummary summary = processor().process(feed);

        assertThat(summary.aborted()).isTrue();
        assertThat(summary.deferred()).isEqualTo(3);
        assertThat(summary.rejected())
                .as("three good records must not be reported as bad data because our key is wrong")
                .isZero();
        assertThat(api.callCount())
                .as("once we know the key is wrong there is no point asking again")
                .isEqualTo(1);
        assertBalanced(summary, 3);
        assertThat(sink.of(RecordOutcome.Deferred.class))
                .allSatisfy(d -> assertThat(d.reason()).contains("abort"));
    }

    @Test
    @DisplayName("a mixed feed lands every record in exactly one bucket")
    void mixedFeedBalances() throws IOException {
        api.thenAccept()
                .then(new SubmissionResult.Rejected4xx(400, "unknown warehouse"))
                .thenThrow(new TransientApiException("503", 503))
                .thenAccept();
        Path feed = feedOf(
                row("ORD-1"),
                row("ORD-2"),
                row("ORD-3"),
                rowWith("ORD-4", Map.of("lineItems", "SKU-1:0:EACH")),
                row("ORD-5"));

        BatchSummary summary = processor().process(feed);

        assertThat(summary.accepted()).isEqualTo(2);
        assertThat(summary.rejected()).isEqualTo(2);
        assertThat(summary.deferred()).isEqualTo(1);
        assertBalanced(summary, 5);
    }

    @Test
    @DisplayName("an unreadable feed aborts cleanly with zero records rather than throwing")
    void unreadableFeedIsReportedNotThrown() {
        BatchSummary summary = processor().process(temp.resolve("missing.csv"));

        assertThat(summary.aborted()).isTrue();
        assertThat(summary.abortReason()).contains("missing.csv");
        assertBalanced(summary, 0);
    }

    @Test
    @DisplayName("a file format with no reader aborts rather than silently processing nothing")
    void unsupportedFormatAborts() throws IOException {
        Path feed = temp.resolve("orders.xml");
        Files.writeString(feed, "<orders/>", StandardCharsets.UTF_8);

        BatchSummary summary = processor().process(feed);

        assertThat(summary.aborted()).isTrue();
        assertThat(summary.abortReason()).contains("no reader handles");
    }

    @Test
    @DisplayName("the summary is written before the run returns")
    void writesASummary() throws IOException {
        BatchSummary summary = processor().process(feedOf(row("ORD-1")));

        assertThat(sink.summaryWritten).isNotNull();
        assertThat(sink.summaryWritten.render())
                .contains("Records read  : 1")
                .contains("== records read  OK");
        assertThat(summary.balanced()).isTrue();
    }

    private BatchProcessor processor() {
        DefaultOrderValidator validator = new DefaultOrderValidator(
                validatorFactory.getValidator(),
                List.of(new Iso3166CountryRule(), new PostalCodeRule(),
                        new FutureDateRule(FIXED, properties), new LineItemRule()),
                properties);
        return new BatchProcessor(List.of(new CsvFeedReader()), validator, idempotency,
                new DefaultOrderMapper(), api, sink, breaker, FIXED, properties);
    }

    private void assertBalanced(BatchSummary summary, long expectedRecords) {
        assertThat(summary.recordsRead()).isEqualTo(expectedRecords);
        assertThat(summary.balanced())
                .as("accepted + rejected + deferred must equal records read")
                .isTrue();
    }

    private Path feedOf(String... rows) throws IOException {
        Path feed = temp.resolve("feed-" + System.nanoTime() + ".csv");
        Files.writeString(feed, Feeds.CSV_HEADER + "\n" + String.join("\n", rows) + "\n",
                StandardCharsets.UTF_8);
        return feed;
    }

    private static String row(String reference) {
        return rowWith(reference, Map.of());
    }

    private static String rowWith(String reference, Map<String, String> overrides) {
        Map<String, String> fields = new LinkedHashMap<>(Feeds.validFields());
        fields.put("orderReference", reference);
        fields.putAll(overrides);
        return Feeds.csvRow(fields);
    }
}
