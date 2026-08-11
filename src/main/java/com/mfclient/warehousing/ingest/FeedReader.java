package com.mfclient.warehousing.ingest;

import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * The pluggability seam. Everything downstream of here works in {@link RawRecord}s and has no
 * idea whether they came from CSV, JSON, or something not written yet.
 *
 * <p>This package knows nothing about validation, mapping, or the API — which is what makes
 * adding a format a couple of hours' work rather than a refactor.
 */
public interface FeedReader {

    /** Whether this reader claims the file, normally on extension. */
    boolean supports(Path file);

    /**
     * Streams the file lazily so a large feed is never fully held in memory.
     *
     * <p><strong>The caller must close the stream</strong> — it holds the file handle.
     *
     * @throws FeedReadException if the file cannot be opened or has no usable header
     */
    Stream<RawRecord> read(Path file) throws FeedReadException;
}
