package com.mfclient.warehousing.config;

import com.mfclient.warehousing.error.BusinessRuleRejectedException;
import com.mfclient.warehousing.error.CircuitOpenException;
import com.mfclient.warehousing.error.FatalConfigurationException;
import com.mfclient.warehousing.error.MalformedRecordException;
import com.mfclient.warehousing.error.TransientApiException;
import com.mfclient.warehousing.ingest.FeedReadException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The §1 taxonomy, made executable and tested directly.
 *
 * <p>This is the single line where "the record is wrong" and "the system is down" stop being
 * prose and start being behaviour, so it gets its own test rather than being inferred from an
 * end-to-end run.
 */
class RetryPredicateTest {

    @Test
    @DisplayName("a 5xx or a timeout is retried")
    void retriesTransientSystemFailures() {
        assertThat(ResilienceConfig.RETRYABLE.test(new TransientApiException("503", 503))).isTrue();
        assertThat(ResilienceConfig.RETRYABLE.test(
                new TransientApiException("read timeout", null, new IOException()))).isTrue();
        assertThat(ResilienceConfig.RETRYABLE.test(new TransientApiException("429", 429))).isTrue();
    }

    @Test
    @DisplayName("nothing that blames the record is ever retried — a 400 repeated is still a 400")
    void neverRetriesRecordFaults() {
        assertThat(ResilienceConfig.RETRYABLE.test(
                new BusinessRuleRejectedException(400, "warehouse code is unknown"))).isFalse();
        assertThat(ResilienceConfig.RETRYABLE.test(
                new MalformedRecordException(4, "ORD-1", List.of()))).isFalse();
    }

    @Test
    @DisplayName("an open breaker is not retried — that is the orchestrator's job, not the retry's")
    void neverRetriesAnOpenBreaker() {
        assertThat(ResilienceConfig.RETRYABLE.test(new CircuitOpenException("open"))).isFalse();
    }

    @Test
    @DisplayName("a bad API key is not retried — it will not become valid on attempt two")
    void neverRetriesCredentialFailures() {
        assertThat(ResilienceConfig.RETRYABLE.test(
                new FatalConfigurationException(401, "unauthorised"))).isFalse();
    }

    @Test
    @DisplayName("anything outside the hierarchy is not retried by accident")
    void doesNotRetryUnknownThrowables() {
        assertThat(ResilienceConfig.RETRYABLE.test(new RuntimeException("who knows"))).isFalse();
        assertThat(ResilienceConfig.RETRYABLE.test(new FeedReadException("no such file"))).isFalse();
        assertThat(ResilienceConfig.RETRYABLE.test(new OutOfMemoryError())).isFalse();
    }
}
