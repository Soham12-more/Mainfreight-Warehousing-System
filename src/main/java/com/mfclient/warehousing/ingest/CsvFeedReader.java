package com.mfclient.warehousing.ingest;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Reads a header-bearing CSV, one row per order.
 *
 * <p>Line items live in a single {@code lineItems} column, pipe-separated, each item written
 * {@code sku:quantity:unitOfMeasure[:weightKg]}:
 *
 * <pre>{@code
 * lineItems
 * SKU-001:5:CARTON:12.5|SKU-002:3:EACH
 * }</pre>
 *
 * <p>The alternative — one CSV row per order line, grouped by {@code orderReference} — is how
 * some real feeds arrive, but it makes "one record in, one outcome out" stop being true, and
 * that invariant is the whole point of this client. Packing the lines keeps a row and an order
 * the same thing, which is what lets the reports account for every line of the file. Supporting
 * the grouped shape is a second {@code FeedReader}, not a change to this one.
 */
@Component
@Order(10)
public class CsvFeedReader implements FeedReader {

    private static final CSVFormat FORMAT = CSVFormat.DEFAULT.builder()
            .setHeader()                    // first record is the header
            .setSkipHeaderRecord(true)
            .setIgnoreHeaderCase(true)
            .setIgnoreEmptyLines(true)
            .setIgnoreSurroundingSpaces(true)
            .setTrim(true)
            .setAllowMissingColumnNames(true)
            .get();

    @Override
    public boolean supports(Path file) {
        return file != null && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv");
    }

    @Override
    public Stream<RawRecord> read(Path file) throws FeedReadException {
        if (!Files.isReadable(file)) {
            throw new FeedReadException("feed file is missing or unreadable: " + file);
        }
        Reader reader = null;
        CSVParser parser = null;
        try {
            reader = Files.newBufferedReader(file, StandardCharsets.UTF_8);
            parser = FORMAT.parse(reader);
            List<String> headers = parser.getHeaderNames();
            if (headers.isEmpty()) {
                throw new FeedReadException("feed file has no header row: " + file);
            }
            CSVParser open = parser;
            Reader openReader = reader;
            return parser.stream()
                    .map(row -> toRawRecord(headers, row))
                    .onClose(() -> closeQuietly(open, openReader));
        } catch (IOException e) {
            closeQuietly(parser, reader);
            throw new FeedReadException("could not read feed file " + file + ": " + e.getMessage(), e);
        } catch (RuntimeException e) {
            closeQuietly(parser, reader);
            throw e;
        }
    }

    private static RawRecord toRawRecord(List<String> headers, CSVRecord row) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (String header : headers) {
            // A short row is not a read failure: leave the field empty and let the validator
            // report "x must not be blank" against the exact column. Failing the whole file
            // here would tell the feed's author nothing about which row was wrong.
            fields.put(header, row.isSet(header) ? row.get(header) : "");
        }
        // getRecordNumber() counts data rows; +1 puts it back on the physical line a person
        // sees in a text editor, assuming no embedded newlines in quoted fields.
        return RawRecord.of(row.getRecordNumber() + 1, fields);
    }

    private static void closeQuietly(CSVParser parser, Reader reader) {
        try {
            if (parser != null) {
                parser.close();
            } else if (reader != null) {
                reader.close();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
