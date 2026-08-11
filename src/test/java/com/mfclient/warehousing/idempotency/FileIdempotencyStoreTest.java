package com.mfclient.warehousing.idempotency;

import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.support.TestProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The store's one job: after a restart, still know what was already sent.
 */
class FileIdempotencyStoreTest {

    @TempDir
    Path temp;

    @Test
    @DisplayName("a reference that was never processed is unknown")
    void unknownReferenceIsUnknown() {
        assertThat(store().alreadyProcessed("ORD-1")).isFalse();
    }

    @Test
    @DisplayName("a processed reference is remembered, with the id the API returned")
    void remembersWhatWasProcessed() {
        IdempotencyStore store = store();

        store.markProcessed("ORD-1", "api-id-1");

        assertThat(store.alreadyProcessed("ORD-1")).isTrue();
        assertThat(store.lookup("ORD-1")).contains("api-id-1");
    }

    @Test
    @DisplayName("it survives a restart — a new instance reads the same log back")
    void survivesRestart() {
        store().markProcessed("ORD-1", "api-id-1");

        IdempotencyStore afterRestart = store();

        assertThat(afterRestart.alreadyProcessed("ORD-1")).isTrue();
        assertThat(afterRestart.lookup("ORD-1")).contains("api-id-1");
    }

    @Test
    @DisplayName("an accepted order with no returned id is still remembered as processed")
    void remembersOrdersAcceptedWithoutAnId() {
        store().markProcessed("ORD-204", null);

        assertThat(store().alreadyProcessed("ORD-204")).isTrue();
    }

    @Test
    @DisplayName("the log is append-only, so nothing already written can be lost by a later write")
    void isAppendOnly() throws IOException {
        IdempotencyStore store = store();
        store.markProcessed("ORD-1", "id-1");
        store.markProcessed("ORD-2", "id-2");
        store.markProcessed("ORD-3", "id-3");

        assertThat(Files.readAllLines(storePath()))
                .hasSize(3)
                .satisfies(lines -> {
                    assertThat(lines.get(0)).startsWith("ORD-1\tid-1\t");
                    assertThat(lines.get(2)).startsWith("ORD-3\tid-3\t");
                });
    }

    @Test
    @DisplayName("a torn final line from a crash is skipped, not fatal")
    void toleratesATornLastLine() throws IOException {
        store().markProcessed("ORD-1", "id-1");
        Files.writeString(storePath(), "ORD-2-hal", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        IdempotencyStore afterCrash = store();

        assertThat(afterCrash.alreadyProcessed("ORD-1")).isTrue();
        assertThat(afterCrash.alreadyProcessed("ORD-2-hal")).isFalse();
    }

    @Test
    @DisplayName("the parent directory is created if it does not exist yet")
    void createsItsOwnDirectory() {
        ClientProperties properties = TestProperties.defaults(
                temp.resolve("out"), temp.resolve("deep/nested/state/processed.log"));

        new FileIdempotencyStore(properties).markProcessed("ORD-1", "id-1");

        assertThat(temp.resolve("deep/nested/state/processed.log")).exists();
    }

    @Test
    @DisplayName("with idempotency disabled nothing is remembered and nothing is written")
    void canBeDisabled() {
        ClientProperties properties = TestProperties.defaults(temp.resolve("out"), storePath());
        ClientProperties disabled = new ClientProperties(properties.api(), properties.feed(),
                new ClientProperties.Idempotency(storePath(), false),
                properties.validation(), properties.resilience());

        IdempotencyStore store = new FileIdempotencyStore(disabled);
        store.markProcessed("ORD-1", "id-1");

        assertThat(store.alreadyProcessed("ORD-1")).isFalse();
        assertThat(storePath()).doesNotExist();
    }

    private Path storePath() {
        return temp.resolve("processed.log");
    }

    private IdempotencyStore store() {
        return new FileIdempotencyStore(TestProperties.defaults(temp.resolve("out"), storePath()));
    }
}
