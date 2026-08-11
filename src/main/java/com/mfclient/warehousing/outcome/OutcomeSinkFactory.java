package com.mfclient.warehousing.outcome;

/**
 * Makes a sink for one run.
 *
 * <p>A sink owns open file handles and a run id, so it cannot sensibly be a singleton shared
 * across feeds. Injecting a factory keeps that lifetime explicit instead of hiding it behind a
 * prototype scope that reads like a singleton at the call site.
 */
public interface OutcomeSinkFactory {

    OutcomeSink create(String runId);
}
