package com.mfclient.warehousing;

import com.mfclient.warehousing.client.ResilientWarehousingApiClient;
import com.mfclient.warehousing.client.WarehousingApiClient;
import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.ingest.FeedReader;
import com.mfclient.warehousing.pipeline.BatchProcessor;
import com.mfclient.warehousing.pipeline.FeedRunner;
import com.mfclient.warehousing.validation.rules.OrderRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Wiring, which the hand-wired tests deliberately do not cover.
 *
 * <p>A pipeline where every stage works and the container assembles them wrongly is still a
 * broken client, and that class of mistake — a missing bean, an ambiguous injection, a property
 * that does not bind — only shows up when the real context starts.
 */
@SpringBootTest
@ActiveProfiles("test")
class MfClientApplicationTests {

    @Autowired
    ApplicationContext context;

    @Autowired
    BatchProcessor processor;

    @Autowired
    ClientProperties properties;

    @Test
    @DisplayName("the context starts and the pipeline is assembled")
    void contextLoads() {
        assertThat(processor).isNotNull();
    }

    @Test
    @DisplayName("the resilient client is what gets injected, so nothing bypasses retry by accident")
    void resilientClientIsPrimary() {
        assertThat(context.getBean(WarehousingApiClient.class))
                .isInstanceOf(ResilientWarehousingApiClient.class);
    }

    @Test
    @DisplayName("both feed readers are registered, CSV first")
    void bothReadersAreRegistered() {
        List<FeedReader> readers = context.getBeanProvider(FeedReader.class).orderedStream().toList();

        assertThat(readers).hasSize(2);
        assertThat(readers.get(0).supports(java.nio.file.Path.of("f.csv"))).isTrue();
        assertThat(readers.get(1).supports(java.nio.file.Path.of("f.json"))).isTrue();
    }

    @Test
    @DisplayName("every custom rule is picked up — a rule nobody registered is a rule nobody runs")
    void allRulesAreRegistered() {
        assertThat(context.getBeansOfType(OrderRule.class)).hasSize(4);
    }

    @Test
    @DisplayName("properties bind, including the nested resilience block")
    void propertiesBind() {
        assertThat(properties.api().apiKey()).isEqualTo("test-key");
        assertThat(properties.api().orderPath()).isEqualTo("/warehousing/1.1/Customers/Order");
        assertThat(properties.api().tlsProtocols()).contains("TLSv1.2");
        assertThat(properties.resilience().retry().maxAttempts()).isEqualTo(3);
        assertThat(properties.resilience().circuitBreaker().waitDurationInOpenState())
                .isEqualTo(Duration.ofMillis(200));
        assertThat(properties.resilience().pause().maxWait()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    @DisplayName("the runner does not fire during tests")
    void runnerIsInactiveUnderTheTestProfile() {
        assertThat(context.getBeansOfType(FeedRunner.class)).isEmpty();
    }
}
