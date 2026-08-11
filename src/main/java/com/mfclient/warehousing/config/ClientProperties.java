package com.mfclient.warehousing.config;

import com.mfclient.warehousing.domain.Region;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Every knob this client has, in one typed place.
 *
 * <p>Bound by constructor, so an invalid or misspelled property fails at startup rather than at
 * the moment it is first read — which for a batch client would be somewhere in the middle of a
 * feed, after some records had already been submitted.
 *
 * <p><strong>The mock-to-real swap is two environment variables:</strong> {@code MF_BASE_URL}
 * and {@code MF_API_KEY}. Nothing else changes, and that is the point.
 *
 * @param api how to reach the Warehousing API
 * @param feed where feeds come from and reports go
 * @param idempotency the processed-order log that makes re-runs safe
 * @param validation rules that need a number rather than a hard-coded constant
 * @param resilience retry, breaker, and batch-pause behaviour
 */
@ConfigurationProperties(prefix = "mfclient")
public record ClientProperties(
        @DefaultValue Api api,
        @DefaultValue Feed feed,
        @DefaultValue Idempotency idempotency,
        @DefaultValue Validation validation,
        @DefaultValue Resilience resilience) {

    /**
     * @param baseUrl host only; the path comes from {@code orderPath}
     * @param apiKey sent as {@code Authorization: Secret <key>}, per the developer portal
     * @param region default region for feeds that omit the column
     * @param idempotencyHeader the portal documents no idempotency header. Left empty, none is
     *        sent; set it if Mainfreight confirms one, and the client will start sending
     *        {@code orderReference} in it with no other change
     * @param tlsProtocols the portal states TLS 1.2 only; 1.3 is included because a server that
     *        offers it is strictly newer, and the JDK negotiates down
     */
    public record Api(
            @DefaultValue("http://localhost:8089") String baseUrl,
            @DefaultValue("") String apiKey,
            @DefaultValue("NZ") Region region,
            @DefaultValue("/warehousing/1.1/Customers/Order") String orderPath,
            @DefaultValue("3s") Duration connectTimeout,
            @DefaultValue("10s") Duration readTimeout,
            @DefaultValue("") String idempotencyHeader,
            @DefaultValue({"TLSv1.2", "TLSv1.3"}) List<String> tlsProtocols) {

        public boolean sendsIdempotencyHeader() {
            return idempotencyHeader != null && !idempotencyHeader.isBlank();
        }
    }

    public record Feed(
            @DefaultValue("./data/in") Path inputDir,
            @DefaultValue("./data/out") Path outputDir) {
    }

    /**
     * @param enabled turning this off is for local experiments only; with it off a re-run
     *        submits everything again
     */
    public record Idempotency(
            @DefaultValue("./data/state/processed.log") Path storePath,
            @DefaultValue("true") boolean enabled) {
    }

    /**
     * @param maxFutureDays how far ahead a requiredDate may legitimately sit. A typo of 2206 for
     *        2026 is the failure this catches, and it is far more common than a genuine order
     *        180 years out
     */
    public record Validation(
            @DefaultValue("365") int maxFutureDays) {
    }

    public record Resilience(
            @DefaultValue Retry retry,
            @DefaultValue CircuitBreaker circuitBreaker,
            @DefaultValue Pause pause) {

        /**
         * @param maxAttempts total attempts including the first, so 3 means one call and two
         *        retries
         */
        public record Retry(
                @DefaultValue("3") int maxAttempts,
                @DefaultValue("500ms") Duration waitDuration,
                @DefaultValue("2.0") double backoffMultiplier) {
        }

        public record CircuitBreaker(
                @DefaultValue("10") int slidingWindowSize,
                @DefaultValue("5") int minimumNumberOfCalls,
                @DefaultValue("50") float failureRateThreshold,
                @DefaultValue("20s") Duration waitDurationInOpenState,
                @DefaultValue("3") int permittedCallsInHalfOpenState) {
        }

        /**
         * How the batch waits out an open breaker.
         *
         * @param pollInterval how often to ask the breaker whether it has half-opened
         * @param maxWait give up waiting after this and defer the record, so a permanently dead
         *        endpoint cannot hang the run forever
         * @param maxCycles how many open-then-half-open rounds one record may survive before it
         *        is deferred
         */
        public record Pause(
                @DefaultValue("250ms") Duration pollInterval,
                @DefaultValue("5m") Duration maxWait,
                @DefaultValue("3") int maxCycles) {
        }
    }
}
