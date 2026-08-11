package com.mfclient.warehousing.outcome;

import com.mfclient.warehousing.pipeline.BatchSummary;

/**
 * The only thing that writes reports. One sink instance serves one run.
 */
public interface OutcomeSink extends AutoCloseable {

    /** Files one record's outcome. Called exactly once per record read. */
    void record(RecordOutcome outcome);

    /**
     * Closes the report files and returns the counts.
     *
     * <p>The returned summary knows what the sink knows — the three counts, the run id, the
     * output directory. The orchestrator fills in what only it knows (records read, duration,
     * breaker events) via {@link BatchSummary#completedBy}.
     */
    BatchSummary finish();

    /**
     * Writes {@code summary-<runid>.txt}. Separate from {@link #finish()} because the complete
     * summary only exists after the orchestrator has added its half — and keeping the write
     * here means reports still come from exactly one place.
     */
    void writeSummary(BatchSummary summary);

    @Override
    void close();
}
