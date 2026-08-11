package com.mfclient.warehousing.outcome;

import com.mfclient.warehousing.config.ClientProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

@Component
public class CsvOutcomeSinkFactory implements OutcomeSinkFactory {

    private final Path outputDir;

    public CsvOutcomeSinkFactory(ClientProperties properties) {
        this.outputDir = properties.feed().outputDir();
    }

    @Override
    public OutcomeSink create(String runId) {
        return new CsvOutcomeSink(outputDir, runId);
    }
}
