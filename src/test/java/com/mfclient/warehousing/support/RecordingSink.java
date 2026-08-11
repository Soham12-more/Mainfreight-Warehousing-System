package com.mfclient.warehousing.support;

import com.mfclient.warehousing.outcome.OutcomeSink;
import com.mfclient.warehousing.outcome.OutcomeSinkFactory;
import com.mfclient.warehousing.outcome.RecordOutcome;
import com.mfclient.warehousing.pipeline.BatchSummary;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * An in-memory sink, so pipeline tests assert on outcomes rather than on parsed CSV.
 *
 * <p>Hand-written rather than mocked: the assertions here are about a <em>sequence</em> of
 * outcomes, and a real list reads better than a stack of verify() calls.
 */
public class RecordingSink implements OutcomeSink, OutcomeSinkFactory {

    public final List<RecordOutcome> outcomes = new ArrayList<>();
    public BatchSummary summaryWritten;
    public boolean closed;

    @Override
    public OutcomeSink create(String runId) {
        return this;
    }

    @Override
    public void record(RecordOutcome outcome) {
        outcomes.add(outcome);
    }

    @Override
    public BatchSummary finish() {
        return new BatchSummary("test-run", null, Path.of("target/test-out"),
                outcomes.size(), count(RecordOutcome.Accepted.class), duplicates(),
                count(RecordOutcome.Rejected.class), count(RecordOutcome.Deferred.class),
                Duration.ZERO, List.of(), false, null);
    }

    @Override
    public void writeSummary(BatchSummary summary) {
        this.summaryWritten = summary;
    }

    @Override
    public void close() {
        closed = true;
    }

    public <T extends RecordOutcome> List<T> of(Class<T> type) {
        return outcomes.stream().filter(type::isInstance).map(type::cast).toList();
    }

    private int count(Class<? extends RecordOutcome> type) {
        return (int) outcomes.stream().filter(type::isInstance).count();
    }

    private int duplicates() {
        return (int) of(RecordOutcome.Accepted.class).stream()
                .filter(a -> a.source() == RecordOutcome.AcceptSource.ALREADY_PROCESSED)
                .count();
    }
}
