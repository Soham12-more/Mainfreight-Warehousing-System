package com.mfclient.warehousing.config;

import com.mfclient.warehousing.error.SystemException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.util.function.Predicate;

/**
 * Retry and circuit-breaker policy.
 *
 * <p>The instance name is {@code warehousing} throughout.
 */
@Configuration
public class ResilienceConfig {

    /** The name both the retry and the breaker are registered under. */
    public static final String INSTANCE = "warehousing";

    private static final Logger log = LoggerFactory.getLogger(ResilienceConfig.class);

    /**
     * The one line where the §1 taxonomy becomes executable, and the single predicate both the
     * retry and the breaker consult.
     *
     * <p>Retry it only if the system was at fault <em>and</em> a second attempt could plausibly
     * differ. That excludes, deliberately:
     *
     * <ul>
     *   <li>every {@code RecordException} — a 400 repeated is still a 400;
     *   <li>{@code CircuitOpenException} — hammering an open breaker burns the backoff budget;
     *   <li>{@code FatalConfigurationException} — a wrong API key will not become right.
     * </ul>
     *
     * <p>The breaker uses the same predicate for {@code recordException}, which is what stops a
     * feed full of bad data from tripping it. A thousand 400s mean the feed is wrong, not that
     * Mainfreight is down, and opening the breaker there would stall a batch that is working
     * exactly as designed.
     */
    public static final Predicate<Throwable> RETRYABLE =
            throwable -> throwable instanceof SystemException system && system.retryable();

    @Bean
    public RetryConfig warehousingRetryConfig(ClientProperties properties) {
        ClientProperties.Resilience.Retry retry = properties.resilience().retry();
        return RetryConfig.custom()
                .maxAttempts(retry.maxAttempts())
                .intervalFunction(IntervalFunction.ofExponentialBackoff(
                        retry.waitDuration(), retry.backoffMultiplier()))
                .retryOnException(RETRYABLE)
                .failAfterMaxAttempts(false)
                .build();
    }

    @Bean
    public CircuitBreakerConfig warehousingCircuitBreakerConfig(ClientProperties properties) {
        ClientProperties.Resilience.CircuitBreaker breaker = properties.resilience().circuitBreaker();
        return CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(breaker.slidingWindowSize())
                .minimumNumberOfCalls(breaker.minimumNumberOfCalls())
                .failureRateThreshold(breaker.failureRateThreshold())
                .waitDurationInOpenState(breaker.waitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(breaker.permittedCallsInHalfOpenState())
                // Without this the breaker only leaves OPEN when a call is attempted. The batch
                // pauses instead of calling, so it would wait forever for a transition that
                // nothing was left to trigger. This is the line that makes "resume on half-open"
                // actually happen.
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(RETRYABLE)
                .build();
    }

    @Bean
    public RetryRegistry retryRegistry(RetryConfig warehousingRetryConfig) {
        return RetryRegistry.of(warehousingRetryConfig);
    }

    @Bean
    public CircuitBreakerRegistry circuitBreakerRegistry(CircuitBreakerConfig warehousingCircuitBreakerConfig) {
        return CircuitBreakerRegistry.of(warehousingCircuitBreakerConfig);
    }

    @Bean
    public Retry warehousingRetry(RetryRegistry registry) {
        Retry retry = registry.retry(INSTANCE);
        retry.getEventPublisher().onRetry(event ->
                log.warn("retry {} for {} after {}: {}",
                        event.getNumberOfRetryAttempts(), INSTANCE, event.getWaitInterval(),
                        event.getLastThrowable() == null ? "unknown" : event.getLastThrowable().getMessage()));
        return retry;
    }

    @Bean
    public CircuitBreaker warehousingCircuitBreaker(CircuitBreakerRegistry registry) {
        CircuitBreaker breaker = registry.circuitBreaker(INSTANCE);
        breaker.getEventPublisher().onStateTransition(event ->
                log.warn("circuit breaker {} {}", INSTANCE, event.getStateTransition()));
        return breaker;
    }

    /** Injected rather than called statically so date rules are testable without waiting a day. */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
