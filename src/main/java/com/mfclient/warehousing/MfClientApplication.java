package com.mfclient.warehousing;

import com.mfclient.warehousing.config.ClientProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Entry point. This is a batch client, not a server — no port is opened.
 *
 * @see com.mfclient.warehousing.pipeline.BatchProcessor for the pipeline itself
 */
@SpringBootApplication
@EnableConfigurationProperties(ClientProperties.class)
public class MfClientApplication {

    public static void main(String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(MfClientApplication.class, args)));
    }
}
