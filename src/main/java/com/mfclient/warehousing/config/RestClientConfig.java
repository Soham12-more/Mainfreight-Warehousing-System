package com.mfclient.warehousing.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import javax.net.ssl.SSLParameters;
import java.net.http.HttpClient;

/**
 * The HTTP client: timeouts, TLS, and the auth scheme.
 *
 * <p>Built on the JDK's own {@link HttpClient} rather than Apache or OkHttp — one less
 * dependency, and everything this client needs (connect timeout, read timeout, TLS protocol
 * pinning) is available without one.
 *
 * <p><strong>Both timeouts are mandatory, not decoration.</strong> A client with no read timeout
 * does not fail during an outage; it hangs, and a batch that hangs is worse than a batch that
 * fails, because nothing reports it and nothing retries. The connect timeout is short (3s — a
 * TCP handshake either happens quickly or is not going to) and the read timeout longer (10s —
 * the server may legitimately be thinking).
 *
 * <p>No Resilience4j {@code TimeLimiter} is configured, despite the architecture sketch listing
 * one. A TimeLimiter interrupts a {@code CompletableFuture}; this client is deliberately
 * synchronous, so it would add a thread pool and an interruption path to enforce a deadline the
 * socket already enforces. The read timeout <em>is</em> the time limit.
 */
@Configuration
public class RestClientConfig {

    private static final Logger log = LoggerFactory.getLogger(RestClientConfig.class);

    @Bean
    public RestClient warehousingRestClient(ClientProperties properties, RestClient.Builder builder) {
        ClientProperties.Api api = properties.api();
        warnIfMisconfigured(api);

        return builder.clone()
                .baseUrl(api.baseUrl())
                .requestFactory(requestFactory(api))
                .build();
    }

    /**
     * The transport, as a static method so tests can build a client over the exact same stack
     * they ship. A test that quietly uses different HTTP settings from production is testing
     * something nobody runs.
     */
    public static JdkClientHttpRequestFactory requestFactory(ClientProperties.Api api) {
        SSLParameters sslParameters = new SSLParameters();
        // "Mainfreight APIs are secured by services via cryptographic protocol TLS 1.2 only."
        // Pinned rather than left to the JDK default so a downgrade cannot happen quietly.
        sslParameters.setProtocols(api.tlsProtocols().toArray(String[]::new));

        HttpClient httpClient = HttpClient.newBuilder()
                // HTTP/1.1 explicitly. The JDK client otherwise probes for h2 on every new
                // connection; the Warehousing API is documented as a plain REST/1.1 service, so
                // that probe buys nothing and adds a negotiation that can fail on its own.
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(api.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .sslParameters(sslParameters)
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(api.readTimeout());
        return requestFactory;
    }

    private void warnIfMisconfigured(ClientProperties.Api api) {
        if (api.apiKey().isBlank()) {
            log.warn("MF_API_KEY is not set — calls will be sent with an empty Authorization header. "
                    + "That is expected against the local WireMock and will fail with 401 against the real API.");
        }
        if (api.baseUrl().startsWith("http://") && !api.baseUrl().contains("localhost")) {
            log.warn("base-url {} is plain HTTP against a non-local host; the Warehousing API is TLS only.",
                    api.baseUrl());
        }
    }
}
