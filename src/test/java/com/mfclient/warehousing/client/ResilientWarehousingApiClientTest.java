package com.mfclient.warehousing.client;

import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.config.ResilienceConfig;
import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.error.CircuitOpenException;
import com.mfclient.warehousing.error.FatalConfigurationException;
import com.mfclient.warehousing.error.TransientApiException;
import com.mfclient.warehousing.mapping.DefaultOrderMapper;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderRequest;
import com.mfclient.warehousing.support.Feeds;
import com.mfclient.warehousing.support.ScriptedApiClient;
import com.mfclient.warehousing.support.TestProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Retry and breaker behaviour, asserted directly on the decorator with a scripted delegate.
 *
 * <p>No HTTP and no Spring context: the point of decorating explicitly rather than with
 * annotations is that this is possible at all.
 */
class ResilientWarehousingApiClientTest {

    private final ClientProperties properties =
            TestProperties.defaults(Path.of("target/out"), Path.of("target/state.log"));
    private final WarehousingOrderRequest request = new DefaultOrderMapper().toRequest(Feeds.validOrder());

    @Test
    @DisplayName("a transient failure is retried, and a later attempt that succeeds is the result")
    void retriesUntilSomethingWorks() {
        ScriptedApiClient delegate = new ScriptedApiClient()
                .thenThrow(new TransientApiException("503", 503))
                .thenThrow(new TransientApiException("503", 503))
                .thenAccept();

        SubmissionResult result = client(delegate, breakerThatNeverOpens()).submit(request, Region.NZ, "ORD-1");

        assertThat(result).isInstanceOf(SubmissionResult.Submitted.class);
        assertThat(delegate.callCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("retries stop at max-attempts and the last failure is what the caller sees")
    void stopsAtMaxAttempts() {
        ScriptedApiClient delegate = new ScriptedApiClient()
                .thereafter(reference -> {
                    throw new TransientApiException("503", 503);
                });

        assertThatThrownBy(() -> client(delegate, breakerThatNeverOpens()).submit(request, Region.NZ, "ORD-1"))
                .isInstanceOf(TransientApiException.class);

        assertThat(delegate.callCount()).isEqualTo(properties.resilience().retry().maxAttempts());
    }

    @Test
    @DisplayName("a business rejection is returned on the first call — retrying a 400 is pointless")
    void neverRetriesA4xx() {
        ScriptedApiClient delegate = new ScriptedApiClient()
                .thereafter(reference -> new SubmissionResult.Rejected4xx(400, "unknown warehouse"));

        SubmissionResult result = client(delegate, breakerThatNeverOpens()).submit(request, Region.NZ, "ORD-1");

        assertThat(result).isInstanceOf(SubmissionResult.Rejected4xx.class);
        assertThat(delegate.callCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("a bad API key is not retried either")
    void neverRetriesACredentialFailure() {
        ScriptedApiClient delegate = new ScriptedApiClient()
                .thereafter(reference -> {
                    throw new FatalConfigurationException(401, "unauthorised");
                });

        assertThatThrownBy(() -> client(delegate, breakerThatNeverOpens()).submit(request, Region.NZ, "ORD-1"))
                .isInstanceOf(FatalConfigurationException.class);

        assertThat(delegate.callCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("sustained failure opens the breaker, and the next call is refused without being attempted")
    void opensTheBreakerAndRefusesFurtherCalls() {
        CircuitBreaker breaker = smallBreaker();
        ScriptedApiClient delegate = new ScriptedApiClient()
                .thereafter(reference -> {
                    throw new TransientApiException("503", 503);
                });
        WarehousingApiClient client = client(delegate, breaker);

        // Enough failures to fill the breaker's small window.
        for (int i = 0; i < 3; i++) {
            try {
                client.submit(request, Region.NZ, "ORD-" + i);
            } catch (RuntimeException expected) {
                // the point of the loop is the failures, not this call's result
            }
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        int callsBefore = delegate.callCount();
        assertThatThrownBy(() -> client.submit(request, Region.NZ, "ORD-later"))
                .isInstanceOf(CircuitOpenException.class);
        assertThat(delegate.callCount())
                .as("an open breaker must not reach the delegate at all")
                .isEqualTo(callsBefore);
    }

    @Test
    @DisplayName("after the wait the breaker half-opens on its own, so a paused batch can resume")
    void breakerHalfOpensWithoutAnyoneCallingIt() {
        CircuitBreaker breaker = smallBreaker();
        ScriptedApiClient delegate = new ScriptedApiClient()
                .thereafter(reference -> {
                    throw new TransientApiException("503", 503);
                });
        WarehousingApiClient client = client(delegate, breaker);

        for (int i = 0; i < 3; i++) {
            try {
                client.submit(request, Region.NZ, "ORD-" + i);
            } catch (RuntimeException expected) {
                // as above
            }
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // automaticTransitionFromOpenToHalfOpenEnabled is what makes this happen with no traffic.
        // Without it a paused batch would wait for a transition nothing was left to trigger.
        await().atMost(Duration.ofSeconds(5))
                .until(() -> breaker.getState() == CircuitBreaker.State.HALF_OPEN);
    }

    @Test
    @DisplayName("a business rejection does not count against the breaker")
    void badDataCannotTripTheBreaker() {
        CircuitBreaker breaker = smallBreaker();
        ScriptedApiClient delegate = new ScriptedApiClient()
                .thereafter(reference -> new SubmissionResult.Rejected4xx(400, "bad data"));
        WarehousingApiClient client = client(delegate, breaker);

        for (int i = 0; i < 20; i++) {
            client.submit(request, Region.NZ, "ORD-" + i);
        }

        assertThat(breaker.getState())
                .as("a feed full of bad rows means the feed is wrong, not that Mainfreight is down")
                .isEqualTo(CircuitBreaker.State.CLOSED);
    }

    private WarehousingApiClient client(ScriptedApiClient delegate, CircuitBreaker breaker) {
        Retry retry = RetryRegistry.of(new ResilienceConfig().warehousingRetryConfig(properties))
                .retry("warehousing-" + System.nanoTime());
        return new ResilientWarehousingApiClient(delegate, retry, breaker);
    }

    /** The configured test breaker: 4-call window, 2 minimum, 50% threshold, 200ms open. */
    private CircuitBreaker smallBreaker() {
        return CircuitBreakerRegistry
                .of(new ResilienceConfig().warehousingCircuitBreakerConfig(properties))
                .circuitBreaker("warehousing-" + System.nanoTime());
    }

    /** For tests about retry alone, where an opening breaker would cut the retries short. */
    private CircuitBreaker breakerThatNeverOpens() {
        ClientProperties wideOpen = new ClientProperties(
                properties.api(), properties.feed(), properties.idempotency(), properties.validation(),
                new ClientProperties.Resilience(
                        properties.resilience().retry(),
                        new ClientProperties.Resilience.CircuitBreaker(
                                1000, 1000, 100f, Duration.ofMillis(200), 3),
                        properties.resilience().pause()));
        return CircuitBreakerRegistry
                .of(new ResilienceConfig().warehousingCircuitBreakerConfig(wideOpen))
                .circuitBreaker("wide-open-" + System.nanoTime());
    }
}
