package com.mfclient.warehousing.pipeline;

import com.mfclient.warehousing.config.ClientProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Turns a command line into runs.
 *
 * <pre>{@code
 * java -jar warehousing-client.jar                       # every feed in the input directory
 * java -jar warehousing-client.jar --feed=./data/in/x.csv  # one named feed, repeatable
 * }</pre>
 *
 * <p><strong>Exit code semantics.</strong> Rejected records do <em>not</em> fail the run: a feed
 * with bad rows was processed exactly as designed, and exiting non-zero would make every
 * scheduler treat a correct outcome as an incident. The run fails only when the accounting
 * invariant breaks or the batch aborted — the two cases where the client cannot vouch for what
 * happened. Deferred records exit 0 as well, and the runbook explains that the deferred file is
 * the next input rather than an error.
 *
 * <p>Not active under the {@code test} profile, so a {@code @SpringBootTest} does not
 * spontaneously process whatever happens to be sitting in {@code data/in}.
 */
@Component
@Profile("!test")
public class FeedRunner implements ApplicationRunner, ExitCodeGenerator {

    private static final Logger log = LoggerFactory.getLogger(FeedRunner.class);

    private final BatchProcessor processor;
    private final Path inputDir;
    private int exitCode;

    public FeedRunner(BatchProcessor processor, ClientProperties properties) {
        this.processor = processor;
        this.inputDir = properties.feed().inputDir();
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Path> feeds = args.containsOption("feed")
                ? args.getOptionValues("feed").stream().map(Path::of).toList()
                : discoverFeeds();

        if (feeds.isEmpty()) {
            log.warn("no feed files found in {} — nothing to do", inputDir.toAbsolutePath());
            return;
        }

        List<BatchSummary> summaries = new ArrayList<>();
        for (Path feed : feeds) {
            log.info("processing {}", feed.toAbsolutePath());
            BatchSummary summary = processor.process(feed);
            summaries.add(summary);
            System.out.println();
            System.out.println(summary.render());
        }

        boolean allSound = summaries.stream().allMatch(s -> s.balanced() && !s.aborted());
        exitCode = allSound ? 0 : 1;
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    private List<Path> discoverFeeds() {
        if (!Files.isDirectory(inputDir)) {
            log.warn("input directory {} does not exist", inputDir.toAbsolutePath());
            return List.of();
        }
        try (Stream<Path> files = Files.list(inputDir)) {
            return files.filter(Files::isRegularFile)
                    .filter(FeedRunner::looksLikeAFeed)
                    .sorted(Comparator.comparing(Path::getFileName))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("could not list " + inputDir, e);
        }
    }

    private static boolean looksLikeAFeed(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".csv") || name.endsWith(".json");
    }
}
