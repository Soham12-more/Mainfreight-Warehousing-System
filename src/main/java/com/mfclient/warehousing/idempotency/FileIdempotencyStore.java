package com.mfclient.warehousing.idempotency;

import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.error.ClientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * An append-only tab-separated log, read into memory once at startup.
 *
 * <p><strong>Why a file and not a database.</strong> The store needs exactly two operations and
 * one durability guarantee. A file gives all three, is readable with {@code less} when someone
 * asks "did we send ORD-10042?", and adds no container to the compose file. An embedded H2 would
 * be more machinery for the same answer. When this client goes multi-instance the file is the
 * wrong answer — and that is the moment to change it, not before.
 *
 * <p><strong>Why append-only.</strong> A rewrite has a window where the file is neither the old
 * state nor the new one. An append does not: the record is absent or complete, and a torn final
 * line is discarded on the next read with a warning. Crash-safety here is not hypothetical — the
 * gap between "API accepted the order" and "we wrote that down" is precisely where duplicates
 * are born.
 */
@Component
public class FileIdempotencyStore implements IdempotencyStore {

    private static final Logger log = LoggerFactory.getLogger(FileIdempotencyStore.class);
    private static final String SEPARATOR = "\t";
    /** Written for a submission the API accepted without returning an id (a documented 204). */
    static final String NO_ID = "-";

    private final Path storePath;
    private final boolean enabled;
    private final Map<String, String> processed = new HashMap<>();

    public FileIdempotencyStore(ClientProperties properties) {
        this.storePath = properties.idempotency().storePath();
        this.enabled = properties.idempotency().enabled();
        if (enabled) {
            load();
        } else {
            log.warn("idempotency is DISABLED — a re-run will submit every order again");
        }
    }

    @Override
    public Optional<String> lookup(String orderReference) {
        if (!enabled || orderReference == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(processed.get(orderReference));
    }

    @Override
    public synchronized void markProcessed(String orderReference, String apiOrderId) {
        if (!enabled) {
            return;
        }
        String id = apiOrderId == null || apiOrderId.isBlank() ? NO_ID : apiOrderId;
        processed.put(orderReference, id);
        String line = String.join(SEPARATOR, orderReference, id, Instant.now().toString());
        try {
            Files.createDirectories(storePath.toAbsolutePath().getParent());
            try (BufferedWriter writer = Files.newBufferedWriter(storePath, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE,
                    StandardOpenOption.SYNC)) {
                writer.write(line);
                writer.newLine();
            }
        } catch (IOException e) {
            // Losing this write means a future run could duplicate a real order. Fail the batch
            // rather than continue and quietly hand that problem to whoever re-runs the file.
            throw new IdempotencyWriteException(
                    "could not record %s as processed in %s: %s".formatted(orderReference, storePath, e.getMessage()), e);
        }
    }

    /** Visible for tests: how many references the store is holding. */
    public int size() {
        return processed.size();
    }

    private void load() {
        if (!Files.exists(storePath)) {
            log.info("no idempotency log at {} yet; starting with an empty processed set", storePath);
            return;
        }
        try {
            List<String> lines = Files.readAllLines(storePath, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.isBlank()) {
                    continue;
                }
                String[] parts = line.split(SEPARATOR, -1);
                if (parts.length < 2) {
                    // Almost certainly a torn last line from a crash mid-append.
                    log.warn("ignoring malformed line {} of {}", i + 1, storePath);
                    continue;
                }
                processed.put(parts[0], parts[1]);
            }
            log.info("loaded {} previously processed order reference(s) from {}", processed.size(), storePath);
        } catch (IOException e) {
            throw new UncheckedIOException("could not read idempotency log " + storePath, e);
        }
    }

    /** Not a {@code SystemException}: retrying the API call would not fix a failing disk. */
    public static class IdempotencyWriteException extends ClientException {
        public IdempotencyWriteException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
