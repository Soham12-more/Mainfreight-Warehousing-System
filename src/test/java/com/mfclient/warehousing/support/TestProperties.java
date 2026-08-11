package com.mfclient.warehousing.support;

import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.domain.Region;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * Properties for tests: same shape as production, but with the waits turned down so a resilience
 * test finishes in milliseconds instead of a minute.
 *
 * <p>The breaker is small on purpose — 4 calls in the window, 2 minimum, 50% threshold — so a
 * test can open it with two failures and mean it, rather than looping fifty times to satisfy a
 * production-sized window.
 */
public final class TestProperties {

    private TestProperties() {
    }

    public static ClientProperties defaults(Path outputDir, Path statePath) {
        return defaults("http://localhost:1", outputDir, statePath);
    }

    public static ClientProperties defaults(String baseUrl, Path outputDir, Path statePath) {
        return new ClientProperties(
                new ClientProperties.Api(
                        baseUrl,
                        "test-key",
                        Region.NZ,
                        "/warehousing/1.1/Customers/Order",
                        Duration.ofSeconds(2),
                        Duration.ofSeconds(5),
                        "",
                        List.of("TLSv1.2", "TLSv1.3")),
                new ClientProperties.Feed(Path.of("./data/in"), outputDir),
                new ClientProperties.Idempotency(statePath, true),
                new ClientProperties.Validation(365),
                new ClientProperties.Resilience(
                        new ClientProperties.Resilience.Retry(3, Duration.ofMillis(5), 2.0),
                        new ClientProperties.Resilience.CircuitBreaker(
                                4, 2, 50f, Duration.ofMillis(200), 2),
                        new ClientProperties.Resilience.Pause(
                                Duration.ofMillis(10), Duration.ofSeconds(5), 3)));
    }
}
