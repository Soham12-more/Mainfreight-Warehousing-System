package com.mfclient.warehousing.pipeline;

import com.mfclient.warehousing.client.SubmissionResult;
import com.mfclient.warehousing.client.WarehousingApiClient;
import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.error.CircuitOpenException;
import com.mfclient.warehousing.error.FatalConfigurationException;
import com.mfclient.warehousing.error.TransientApiException;
import com.mfclient.warehousing.ingest.FeedReadException;
import com.mfclient.warehousing.ingest.FeedReader;
import com.mfclient.warehousing.ingest.RawRecord;
import com.mfclient.warehousing.mapping.OrderMapper;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderRequest;
import com.mfclient.warehousing.idempotency.IdempotencyStore;
import com.mfclient.warehousing.outcome.CsvOutcomeSink;
import com.mfclient.warehousing.outcome.OutcomeSink;
import com.mfclient.warehousing.outcome.OutcomeSinkFactory;
import com.mfclient.warehousing.outcome.RecordOutcome;
import com.mfclient.warehousing.outcome.RejectStage;
import com.mfclient.warehousing.validation.FieldError;
import com.mfclient.warehousing.validation.OrderValidator;
import com.mfclient.warehousing.validation.ValidationResult;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The orchestrator, and the only place mutable per-run state lives.
 *
 * <p><strong>Single-threaded, deliberately.</strong> Ordering is observable in the reports, the
 * idempotency store stays trivially correct without locking, and outage behaviour is
 * deterministic and therefore testable. The path to parallelism is partitioning by
 * {@code orderReference} hash so each partition keeps its own ordering and its own slice of the
 * processed set — which is a change to this class and nothing else. Not doing it yet is a
 * decision, not an oversight.
 *
 * <p>{@link #processOne} never throws. Every path through it ends in exactly one
 * {@link RecordOutcome}, which is what makes the accounting invariant hold by construction
 * rather than by vigilance.
 */
@Component
public class BatchProcessor {

    private static final Logger log = LoggerFactory.getLogger(BatchProcessor.class);
    /**
     * Millisecond resolution, not seconds. A small feed takes well under a second, so two feeds
     * processed back to back would otherwise share a run id and the second would overwrite the
     * first's reports — losing the record of a completed run in a client whose entire promise is
     * that nothing is lost. {@link com.mfclient.warehousing.outcome.CsvOutcomeSink} closes the
     * remaining gap by refusing to reuse an id that already has files on disk.
     */
    private static final DateTimeFormatter RUN_ID =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(java.time.ZoneOffset.UTC);
    private static final String UNKNOWN_REFERENCE = "(unknown)";

    private final List<FeedReader> readers;
    private final OrderValidator validator;
    private final IdempotencyStore idempotency;
    private final OrderMapper mapper;
    private final WarehousingApiClient apiClient;
    private final OutcomeSinkFactory sinkFactory;
    private final CircuitBreaker circuitBreaker;
    private final Clock clock;
    private final ClientProperties.Resilience.Pause pause;

    /** Breaker transitions seen during the current run; replaced at the start of each run. */
    private volatile List<String> breakerEvents = new ArrayList<>();

    public BatchProcessor(List<FeedReader> readers, OrderValidator validator,
                          IdempotencyStore idempotency, OrderMapper mapper,
                          WarehousingApiClient apiClient, OutcomeSinkFactory sinkFactory,
                          CircuitBreaker warehousingCircuitBreaker, Clock clock,
                          ClientProperties properties) {
        this.readers = List.copyOf(readers);
        this.validator = validator;
        this.idempotency = idempotency;
        this.mapper = mapper;
        this.apiClient = apiClient;
        this.sinkFactory = sinkFactory;
        this.circuitBreaker = warehousingCircuitBreaker;
        this.clock = clock;
        this.pause = properties.resilience().pause();

        // Registered once, not per run: Resilience4j event consumers accumulate, and a listener
        // added per feed would report each transition once per feed processed so far.
        circuitBreaker.getEventPublisher().onStateTransition(event ->
                breakerEvents.add("%s %s".formatted(Instant.now(), event.getStateTransition())));
    }

    public BatchSummary process(Path feed) {
        String runId = RUN_ID.format(clock.instant());
        long startedNanos = System.nanoTime();
        breakerEvents = new ArrayList<>();

        try (OutcomeSink sink = sinkFactory.create(runId)) {
            Run run = new Run(sink);
            long recordsRead = 0;

            try (Stream<RawRecord> records = readerFor(feed).read(feed)) {
                Iterator<RawRecord> iterator = records.iterator();
                while (iterator.hasNext()) {
                    RawRecord raw = iterator.next();
                    recordsRead++;
                    if (run.aborted) {
                        // Read but never attempted. Deferred, not lost, and re-runnable.
                        run.defer(raw.lineNumber(), referenceOf(raw),
                                "batch aborted before this record was attempted: " + run.abortReason, 0);
                    } else {
                        processOne(raw, run);
                    }
                }
            } catch (FeedReadException e) {
                // Nothing was read, so nothing can have been lost. Say why, in the same place
                // every other answer about this run lives.
                log.error("feed {} could not be read: {}", feed, e.getMessage());
                run.abort(e.getMessage());
            }

            BatchSummary summary = sink.finish().completedBy(
                    feed, recordsRead, Duration.ofNanos(System.nanoTime() - startedNanos),
                    List.copyOf(breakerEvents), run.aborted, run.abortReason);
            sink.writeSummary(summary);

            if (!summary.balanced()) {
                // Should be impossible: processOne always records exactly one outcome. If it
                // ever fires, the guarantee this client sells is broken and the run must not
                // look successful.
                log.error("ACCOUNTING MISMATCH on {}: read {} but filed {} outcomes",
                        feed, summary.recordsRead(),
                        summary.accepted() + summary.rejected() + summary.deferred());
            }
            return summary;
        }
    }

    private void processOne(RawRecord raw, Run run) {
        long line = raw.lineNumber();

        ValidationResult result = validator.validate(raw);
        if (result instanceof ValidationResult.Invalid invalid) {
            run.sink.record(new RecordOutcome.Rejected(line, invalid.reference(),
                    RejectStage.VALIDATION, invalid.errors()));
            return;
        }
        Order order = ((ValidationResult.Valid) result).order();
        String reference = order.orderReference();

        Optional<String> seen = idempotency.lookup(reference);
        if (seen.isPresent()) {
            log.debug("line {}: {} is already in the processed log; not submitting again", line, reference);
            run.sink.record(RecordOutcome.Accepted.alreadyProcessed(
                    line, reference, seen.get(), clock.instant()));
            return;
        }

        // Mapping happens after the idempotency check: mapping a record we are about to skip is
        // wasted work, and more importantly the check must come before anything that could
        // partially mutate state.
        WarehousingOrderRequest request = mapper.toRequest(order);

        int attempts = 0;
        int pauses = 0;
        while (true) {
            attempts++;
            try {
                switch (apiClient.submit(request, order.region(), reference)) {
                    case SubmissionResult.Submitted submitted -> {
                        // Written before the outcome is reported: if we crash between these two
                        // lines the order is recorded as processed and a re-run skips it. The
                        // opposite order would resubmit a real order.
                        idempotency.markProcessed(reference, submitted.apiOrderId());
                        run.sink.record(RecordOutcome.Accepted.submitted(
                                line, reference, submitted.apiOrderId(), clock.instant()));
                    }
                    case SubmissionResult.Rejected4xx rejected -> run.sink.record(
                            new RecordOutcome.Rejected(line, reference, RejectStage.API_BUSINESS_RULE,
                                    List.of(FieldError.of(CsvOutcomeSink.API_FIELD,
                                            rejected.message(), "HTTP " + rejected.status()))));
                }
                return;

            } catch (CircuitOpenException e) {
                pauses++;
                if (pauses > pause.maxCycles()) {
                    run.defer(line, reference,
                            "circuit breaker still open after %d pause(s); deferred without being submitted"
                                    .formatted(pauses - 1), attempts - 1);
                    return;
                }
                log.warn("line {}: breaker open, pausing the batch (pause {} of {})",
                        line, pauses, pause.maxCycles());
                if (!waitForBreakerToClear()) {
                    run.defer(line, reference,
                            "circuit breaker did not half-open within " + pause.maxWait(), attempts - 1);
                    return;
                }
                log.info("line {}: breaker has half-opened, resuming with the same record", line);
                // Loop round and re-attempt this record. It was never submitted, so it is not
                // deferred — that is the difference between surviving an outage and
                // dead-lettering several hundred perfectly good orders.

            } catch (FatalConfigurationException e) {
                run.abort(e.getMessage());
                run.defer(line, reference, "batch aborted: " + e.getMessage(), attempts);
                return;

            } catch (TransientApiException e) {
                run.defer(line, reference, e.getMessage(), attempts);
                return;
            }
        }
    }

    /**
     * Blocks until the breaker leaves OPEN, or the configured maximum wait elapses.
     *
     * <p>Uses {@link System#nanoTime()} rather than the injected {@link Clock} on purpose: tests
     * inject a fixed clock so timestamps are predictable, and a fixed clock here would mean a
     * deadline that never arrives.
     *
     * @return true if the breaker cleared and the record should be re-attempted
     */
    private boolean waitForBreakerToClear() {
        long deadline = System.nanoTime() + pause.maxWait().toNanos();
        while (System.nanoTime() < deadline) {
            CircuitBreaker.State state = circuitBreaker.getState();
            if (state != CircuitBreaker.State.OPEN && state != CircuitBreaker.State.FORCED_OPEN) {
                return true;
            }
            try {
                Thread.sleep(Math.max(1, pause.pollInterval().toMillis()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("interrupted while waiting for the breaker; the current record will be deferred");
                return false;
            }
        }
        return circuitBreaker.getState() != CircuitBreaker.State.OPEN;
    }

    private FeedReader readerFor(Path feed) {
        return readers.stream()
                .filter(reader -> reader.supports(feed))
                .findFirst()
                .orElseThrow(() -> new FeedReadException(
                        "no reader handles " + feed.getFileName() + "; supported formats are .csv and .json"));
    }

    private static String referenceOf(RawRecord raw) {
        String reference = raw.get("orderReference");
        return reference.isBlank() ? UNKNOWN_REFERENCE : reference;
    }

    /** Per-run mutable state, kept off the bean so two runs can never share it. */
    private final class Run {

        private final OutcomeSink sink;
        private boolean aborted;
        private String abortReason;

        private Run(OutcomeSink sink) {
            this.sink = sink;
        }

        private void abort(String reason) {
            if (!aborted) {
                aborted = true;
                abortReason = reason;
                log.error("aborting the batch: {}", reason);
            }
        }

        private void defer(long line, String reference, String reason, int attempts) {
            sink.record(new RecordOutcome.Deferred(line, reference, reason, Math.max(attempts, 0),
                    clock.instant().truncatedTo(ChronoUnit.MILLIS)));
        }
    }
}
