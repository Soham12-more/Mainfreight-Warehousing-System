package com.mfclient.warehousing.outcome;

import com.mfclient.warehousing.pipeline.BatchSummary;
import com.mfclient.warehousing.validation.FieldError;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The report writer.
 *
 * <p>The run-id collision test below exists because the bug was real: three feeds processed in
 * one Docker run produced only two run ids, so one feed's reports silently overwrote another's.
 * A client that promises no record is ever lost cannot lose the record of an entire run.
 */
class CsvOutcomeSinkTest {

    @TempDir
    Path temp;

    @Test
    @DisplayName("two runs in the same millisecond do not overwrite each other's reports")
    void doesNotReuseARunIdThatAlreadyHasReports() {
        try (CsvOutcomeSink first = new CsvOutcomeSink(temp, "20260811-120558-123")) {
            first.record(RecordOutcome.Accepted.submitted(2, "ORD-1", "api-1", Instant.now()));
            first.writeSummary(first.finish());
        }

        String secondRunId;
        try (CsvOutcomeSink second = new CsvOutcomeSink(temp, "20260811-120558-123")) {
            second.record(RecordOutcome.Accepted.submitted(2, "ORD-2", "api-2", Instant.now()));
            secondRunId = second.finish().runId();
        }

        assertThat(secondRunId).isEqualTo("20260811-120558-123-2");
        assertThat(temp.resolve("accepted-20260811-120558-123.csv")).exists();
        assertThat(temp.resolve("accepted-20260811-120558-123-2.csv")).exists();
    }

    @Test
    @DisplayName("all three reports are created even when nothing landed in them")
    void createsEmptyReportsAsEvidence() {
        try (CsvOutcomeSink sink = new CsvOutcomeSink(temp, "run-1")) {
            sink.writeSummary(sink.finish());
        }

        assertThat(temp.resolve("accepted-run-1.csv")).exists();
        assertThat(temp.resolve("rejected-run-1.csv")).exists();
        assertThat(temp.resolve("deferred-run-1.csv")).exists();
        assertThat(temp.resolve("summary-run-1.txt")).exists();
    }

    @Test
    @DisplayName("a rejected record writes one row per field error, but counts as one record")
    void writesOneRowPerFieldErrorAndCountsOneRecord() throws IOException {
        BatchSummary summary;
        try (CsvOutcomeSink sink = new CsvOutcomeSink(temp, "run-2")) {
            sink.record(new RecordOutcome.Rejected(4, "ORD-9", RejectStage.VALIDATION, List.of(
                    FieldError.of("country", "country must be a valid 2-letter ISO 3166 country code", "ZZ"),
                    FieldError.of("postalCode", "postalCode for NZ must be 4 digits", "99"))));
            summary = sink.finish();
        }

        List<String> rows = Files.readAllLines(temp.resolve("rejected-run-2.csv"), StandardCharsets.UTF_8);

        assertThat(rows).hasSize(3);   // header plus one row per error
        assertThat(summary.rejected())
                .as("the accounting invariant counts records, not report rows")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("an accepted record records whether it was actually sent")
    void distinguishesSubmittedFromAlreadyProcessed() throws IOException {
        try (CsvOutcomeSink sink = new CsvOutcomeSink(temp, "run-3")) {
            sink.record(RecordOutcome.Accepted.submitted(2, "ORD-1", "api-1", Instant.now()));
            sink.record(RecordOutcome.Accepted.alreadyProcessed(3, "ORD-2", "api-2", Instant.now()));
            BatchSummary summary = sink.finish();

            assertThat(summary.accepted()).isEqualTo(2);
            assertThat(summary.duplicatesSuppressed()).isEqualTo(1);
            assertThat(summary.submitted()).isEqualTo(1);
        }

        String csv = Files.readString(temp.resolve("accepted-run-3.csv"), StandardCharsets.UTF_8);
        assertThat(csv).contains("SUBMITTED").contains("ALREADY_PROCESSED");
    }

    @Test
    @DisplayName("the summary states the accounting check in words a person can check by eye")
    void summaryStatesTheAccountingCheck() throws IOException {
        try (CsvOutcomeSink sink = new CsvOutcomeSink(temp, "run-4")) {
            sink.record(RecordOutcome.Accepted.submitted(2, "ORD-1", "api-1", Instant.now()));
            sink.writeSummary(sink.finish()
                    .completedBy(Path.of("feed.csv"), 1, Duration.ofMillis(120), List.of(), false, null));
        }

        assertThat(Files.readString(temp.resolve("summary-run-4.txt"), StandardCharsets.UTF_8))
                .contains("Records read  : 1")
                .contains("1 + 0 + 0 = 1")
                .contains("== records read  OK");
    }

    @Test
    @DisplayName("a mismatch is reported as one, rather than quietly reading as a clean run")
    void summaryFlagsAMismatch() {
        BatchSummary wrong = new BatchSummary("run-5", Path.of("f.csv"), temp,
                10, 2, 0, 3, 1, Duration.ZERO, List.of(), false, null);

        assertThat(wrong.balanced()).isFalse();
        assertThat(wrong.render()).contains("MISMATCH");
    }
}
