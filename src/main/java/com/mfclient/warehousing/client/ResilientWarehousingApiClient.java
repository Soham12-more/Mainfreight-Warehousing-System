package com.mfclient.warehousing.client;

import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.error.CircuitOpenException;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderRequest;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * Wraps the HTTP client in retry and a circuit breaker.
 *
 * <p>Decoration is explicit rather than annotation-driven ({@code @Retry}, {@code @CircuitBreaker})
 * on purpose. Annotations only fire through a Spring proxy, which means they silently do nothing
 * on a self-invocation and cannot be exercised by a plain unit test — for the one behaviour this
 * project exists to demonstrate, "silently does nothing" is the wrong failure mode. Written this
 * way, a test constructs the decorator with a stub delegate and asserts the retry count directly.
 *
 * <p><strong>Nesting order: retry outside, breaker inside.</strong> Each individual attempt is
 * then subject to the breaker, so when the breaker opens partway through a record's retries the
 * remaining attempts are abandoned immediately instead of waiting out backoffs against a
 * downstream everyone already knows is down.
 */
@Component
@Primary
public class ResilientWarehousingApiClient implements WarehousingApiClient {

    private final WarehousingApiClient delegate;
    private final Retry retry;
    private final CircuitBreaker circuitBreaker;

    public ResilientWarehousingApiClient(
            @Qualifier("restWarehousingApiClient") WarehousingApiClient delegate,
            Retry warehousingRetry,
            CircuitBreaker warehousingCircuitBreaker) {
        this.delegate = delegate;
        this.retry = warehousingRetry;
        this.circuitBreaker = warehousingCircuitBreaker;
    }

    @Override
    public SubmissionResult submit(WarehousingOrderRequest request, Region region, String idempotencyKey) {
        Supplier<SubmissionResult> call = CircuitBreaker.decorateSupplier(
                circuitBreaker, () -> delegate.submit(request, region, idempotencyKey));
        Supplier<SubmissionResult> withRetry = Retry.decorateSupplier(retry, call);
        try {
            return withRetry.get();
        } catch (CallNotPermittedException e) {
            // Translate Resilience4j's vocabulary into ours at the boundary, so nothing
            // downstream needs to know which resilience library is in use.
            throw new CircuitOpenException(
                    "circuit breaker '%s' is open; the call was not attempted".formatted(circuitBreaker.getName()),
                    e);
        }
    }
}
