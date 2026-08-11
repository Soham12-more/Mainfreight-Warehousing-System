package com.mfclient.warehousing.support;

import com.mfclient.warehousing.client.SubmissionResult;
import com.mfclient.warehousing.client.WarehousingApiClient;
import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderRequest;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Function;

/**
 * An API client that answers from a script: one entry per call, each either a result or a
 * throw.
 *
 * <p>Lets a pipeline test say "fail twice, then succeed" in one readable line, and records every
 * request so a test can assert that a record was <em>not</em> re-sent.
 */
public class ScriptedApiClient implements WarehousingApiClient {

    private final Deque<Function<String, SubmissionResult>> script = new ArrayDeque<>();
    private Function<String, SubmissionResult> fallback =
            reference -> new SubmissionResult.Submitted("id-" + reference);

    public final List<String> submittedReferences = new ArrayList<>();

    public ScriptedApiClient then(SubmissionResult result) {
        script.add(reference -> result);
        return this;
    }

    public ScriptedApiClient thenAccept() {
        script.add(reference -> new SubmissionResult.Submitted("id-" + reference));
        return this;
    }

    public ScriptedApiClient thenThrow(RuntimeException exception) {
        script.add(reference -> {
            throw exception;
        });
        return this;
    }

    /** What to answer once the script runs out. Defaults to accepting. */
    public ScriptedApiClient thereafter(Function<String, SubmissionResult> answer) {
        this.fallback = answer;
        return this;
    }

    public int callCount() {
        return submittedReferences.size();
    }

    @Override
    public SubmissionResult submit(WarehousingOrderRequest request, Region region, String idempotencyKey) {
        submittedReferences.add(idempotencyKey);
        Function<String, SubmissionResult> next = script.poll();
        return (next == null ? fallback : next).apply(idempotencyKey);
    }
}
