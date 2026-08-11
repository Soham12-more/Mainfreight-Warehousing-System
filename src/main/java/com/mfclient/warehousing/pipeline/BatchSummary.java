package com.mfclient.warehousing.pipeline;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * The arithmetic of one run.
 *
 * <p>{@link #balanced()} is the design goal reduced to a boolean. Every pipeline test asserts it,
 * every run prints it, and a run where it is false is a bug regardless of how good the numbers
 * look.
 *
 * @param duplicatesSuppressed subset of {@code accepted} that was already in the processed log;
 *        counted inside accepted, never in addition to it
 * @param aborted true when the run stopped early — a bad API key, an unreadable feed — in which
 *        case every record that had been read is deferred rather than lost
 */
public record BatchSummary(
        String runId,
        Path feed,
        Path outputDir,
        long recordsRead,
        int accepted,
        int duplicatesSuppressed,
        int rejected,
        int deferred,
        Duration duration,
        List<String> breakerEvents,
        boolean aborted,
        String abortReason) {

    public BatchSummary {
        breakerEvents = List.copyOf(breakerEvents);
    }

    /**
     * Completes the sink's half of the summary with the orchestrator's half.
     *
     * <p>The sink counts outcomes; only the orchestrator counts records <em>read</em>. Keeping
     * those two numbers on opposite sides of an interface is what makes {@link #balanced()} a
     * real check rather than a tautology — a sink that counted both would always agree with
     * itself.
     */
    public BatchSummary completedBy(Path feed, long recordsRead, Duration duration,
                                    List<String> breakerEvents, boolean aborted, String abortReason) {
        return new BatchSummary(runId, feed, outputDir, recordsRead,
                accepted, duplicatesSuppressed, rejected, deferred,
                duration, breakerEvents, aborted, abortReason);
    }

    /** The whole design goal, machine-checked: nothing entered the pipeline and vanished. */
    public boolean balanced() {
        return recordsRead == (long) accepted + rejected + deferred;
    }

    public int submitted() {
        return accepted - duplicatesSuppressed;
    }

    /** Human-readable, and the exact text written to {@code summary-<runid>.txt}. */
    public String render() {
        StringBuilder out = new StringBuilder();
        out.append("Run id        : ").append(runId).append('\n');
        out.append("Feed          : ").append(feed).append('\n');
        out.append("Duration      : ").append(humanDuration()).append('\n');
        out.append('\n');
        out.append("Records read  : ").append(recordsRead).append('\n');
        out.append("  accepted    : ").append(accepted)
                .append(" (").append(submitted()).append(" submitted, ")
                .append(duplicatesSuppressed).append(" already processed)").append('\n');
        out.append("  rejected    : ").append(rejected).append('\n');
        out.append("  deferred    : ").append(deferred).append('\n');
        out.append('\n');
        out.append("Accounting    : ")
                .append(accepted).append(" + ").append(rejected).append(" + ").append(deferred)
                .append(" = ").append((long) accepted + rejected + deferred)
                .append(balanced() ? "  == records read  OK" : "  != records read  MISMATCH")
                .append('\n');
        if (aborted) {
            out.append('\n').append("ABORTED       : ").append(abortReason).append('\n');
        }
        out.append('\n').append("Breaker events: ")
                .append(breakerEvents.isEmpty() ? "none" : "").append('\n');
        breakerEvents.forEach(event -> out.append("  - ").append(event).append('\n'));
        if (deferred > 0) {
            out.append('\n')
                    .append("Deferred records are re-runnable: feed deferred-").append(runId)
                    .append(".csv back in once the outage clears. Idempotency guarantees no duplicates.\n");
        }
        return out.toString();
    }

    private String humanDuration() {
        long seconds = duration.toSeconds();
        return seconds >= 1
                ? "%d.%03ds".formatted(seconds, duration.toMillisPart())
                : duration.toMillis() + "ms";
    }
}
