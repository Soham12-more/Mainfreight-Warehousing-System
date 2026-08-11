package com.mfclient.warehousing.outcome;

import com.mfclient.warehousing.pipeline.BatchSummary;
import com.mfclient.warehousing.validation.FieldError;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Writes the three reports, one row at a time, flushing as it goes.
 *
 * <pre>
 * accepted-&lt;runid&gt;.csv   lineNumber, orderReference, apiOrderId, submittedAt, source
 * rejected-&lt;runid&gt;.csv   lineNumber, orderReference, stage, field, rule, actualValue
 * deferred-&lt;runid&gt;.csv   lineNumber, orderReference, reason, attempts, lastTriedAt
 * summary-&lt;runid&gt;.txt    counts, duration, breaker events, the accounting check
 * </pre>
 *
 * <p>All three files are created even when empty. An empty {@code rejected} file is evidence
 * that nothing was rejected; a missing one only raises the question of whether the step ran.
 *
 * <p><strong>A rejected record produces one row per field error</strong>, so the file has more
 * rows than records. The counters here count records, because that is what the accounting
 * invariant is about — miscounting this is an easy way to "prove" the invariant against the
 * wrong number.
 *
 * <p>Flushing after every row costs a syscall per record and buys a readable report from a run
 * that was killed halfway. For a batch client that trade is not close.
 */
public class CsvOutcomeSink implements OutcomeSink {

    private static final Logger log = LoggerFactory.getLogger(CsvOutcomeSink.class);

    /** Printed in the {@code field} column when the API, not a field rule, did the rejecting. */
    public static final String API_FIELD = "(api response)";

    private final String runId;
    private final Path outputDir;
    private final CSVPrinter accepted;
    private final CSVPrinter rejected;
    private final CSVPrinter deferred;

    private int acceptedCount;
    private int duplicateCount;
    private int rejectedCount;
    private int deferredCount;
    private boolean closed;

    public CsvOutcomeSink(Path outputDir, String preferredRunId) {
        this.outputDir = outputDir;
        try {
            Files.createDirectories(outputDir);
            String runId = availableRunId(outputDir, preferredRunId);
            this.runId = runId;
            this.accepted = printer(outputDir.resolve("accepted-" + runId + ".csv"),
                    "lineNumber", "orderReference", "apiOrderId", "submittedAt", "source");
            this.rejected = printer(outputDir.resolve("rejected-" + runId + ".csv"),
                    "lineNumber", "orderReference", "stage", "field", "rule", "actualValue");
            this.deferred = printer(outputDir.resolve("deferred-" + runId + ".csv"),
                    "lineNumber", "orderReference", "reason", "attempts", "lastTriedAt");
        } catch (IOException e) {
            throw new UncheckedIOException("could not open report files in " + outputDir, e);
        }
    }

    @Override
    public void record(RecordOutcome outcome) {
        try {
            switch (outcome) {
                case RecordOutcome.Accepted a -> {
                    acceptedCount++;
                    if (a.source() == RecordOutcome.AcceptSource.ALREADY_PROCESSED) {
                        duplicateCount++;
                    }
                    accepted.printRecord(a.lineNumber(), a.orderReference(),
                            a.apiOrderId() == null ? "" : a.apiOrderId(), a.at(), a.source());
                    accepted.flush();
                }
                case RecordOutcome.Rejected r -> {
                    rejectedCount++;
                    List<FieldError> errors = r.errors().isEmpty()
                            ? List.of(FieldError.of(API_FIELD, "rejected by the API", ""))
                            : r.errors();
                    for (FieldError error : errors) {
                        rejected.printRecord(r.lineNumber(), r.orderReference(), r.stage(),
                                error.field(), error.rule(), error.actual());
                    }
                    rejected.flush();
                }
                case RecordOutcome.Deferred d -> {
                    deferredCount++;
                    deferred.printRecord(d.lineNumber(), d.orderReference(), d.reason(),
                            d.attempts(), d.lastTried());
                    deferred.flush();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("could not write outcome for line " + outcome.lineNumber(), e);
        }
    }

    @Override
    public BatchSummary finish() {
        close();
        return new BatchSummary(runId, null, outputDir,
                (long) acceptedCount + rejectedCount + deferredCount,
                acceptedCount, duplicateCount, rejectedCount, deferredCount,
                Duration.ZERO, List.of(), false, null);
    }

    @Override
    public void writeSummary(BatchSummary summary) {
        Path path = outputDir.resolve("summary-" + runId + ".txt");
        try {
            Files.writeString(path, summary.render(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("could not write " + path, e);
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        closeQuietly(accepted, "accepted");
        closeQuietly(rejected, "rejected");
        closeQuietly(deferred, "deferred");
    }

    /**
     * A run id that has no reports on disk yet, suffixing {@code -2}, {@code -3}, … if needed.
     *
     * <p>Overwriting a previous run's reports would destroy the only record that it happened —
     * which is the same failure this client exists to prevent, one level up. Timestamps make a
     * collision unlikely; this makes it impossible.
     */
    private static String availableRunId(Path outputDir, String preferred) {
        String candidate = preferred;
        for (int suffix = 2; taken(outputDir, candidate); suffix++) {
            candidate = preferred + "-" + suffix;
        }
        return candidate;
    }

    private static boolean taken(Path outputDir, String runId) {
        return Files.exists(outputDir.resolve("accepted-" + runId + ".csv"))
                || Files.exists(outputDir.resolve("summary-" + runId + ".txt"));
    }

    private static CSVPrinter printer(Path file, String... headers) throws IOException {
        CSVFormat format = CSVFormat.DEFAULT.builder().setHeader(headers).get();
        return format.print(Files.newBufferedWriter(file, StandardCharsets.UTF_8));
    }

    private static void closeQuietly(CSVPrinter printer, String which) {
        try {
            printer.close(true);
        } catch (IOException e) {
            // The run's real result is already on disk; losing the close is worth a warning,
            // not an exception that would mask whatever the batch was actually reporting.
            log.warn("could not close the {} report cleanly: {}", which, e.getMessage());
        }
    }
}
