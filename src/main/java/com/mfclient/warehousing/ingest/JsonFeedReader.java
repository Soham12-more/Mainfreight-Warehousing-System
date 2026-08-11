package com.mfclient.warehousing.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Reads a JSON feed: either a top-level array of orders, or an object with an {@code orders}
 * array.
 *
 * <p>This class exists to prove the {@link FeedReader} seam is real. It is ~90 lines and shares
 * every downstream stage with {@link CsvFeedReader} — no validator, mapper, client, or report
 * knows a second format arrived.
 *
 * <p>JSON's nested {@code lineItems} array is flattened into the same packed
 * {@code sku:qty:uom[:weight]} string the CSV column uses, so both formats meet a single
 * validator. That costs one encode/decode round-trip and buys one code path for line-item
 * rules — the right trade when the rules are the part most likely to grow.
 */
@Component
@Order(20)
public class JsonFeedReader implements FeedReader {

    private final ObjectMapper mapper;

    public JsonFeedReader(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public boolean supports(Path file) {
        return file != null && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json");
    }

    @Override
    public Stream<RawRecord> read(Path file) throws FeedReadException {
        if (!Files.isReadable(file)) {
            throw new FeedReadException("feed file is missing or unreadable: " + file);
        }
        JsonNode root;
        try {
            root = mapper.readTree(file.toFile());
        } catch (IOException e) {
            throw new FeedReadException("could not parse JSON feed " + file + ": " + e.getMessage(), e);
        }
        JsonNode orders = root.isArray() ? root : root.path("orders");
        if (!orders.isArray()) {
            throw new FeedReadException(
                    "JSON feed must be an array of orders, or an object with an \"orders\" array: " + file);
        }

        List<RawRecord> records = new ArrayList<>();
        long index = 0;
        for (JsonNode order : orders) {
            records.add(RawRecord.of(++index, flatten(order)));
        }
        // A JSON document has to be fully parsed to be valid at all, so there is nothing to be
        // gained by streaming it lazily the way the CSV reader does.
        return records.stream();
    }

    private static Map<String, String> flatten(JsonNode order) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : order.properties()) {
            JsonNode value = entry.getValue();
            if (value.isArray()) {
                fields.put(entry.getKey(), packLines(value));
            } else if (value.isObject()) {
                // Nested objects are not part of the feed schema; keep the raw text so the
                // validator can complain about the value the author actually wrote.
                fields.put(entry.getKey(), value.toString());
            } else if (!value.isNull()) {
                fields.put(entry.getKey(), value.asText());
            }
        }
        return fields;
    }

    private static String packLines(JsonNode lines) {
        List<String> packed = new ArrayList<>();
        for (JsonNode line : lines) {
            if (line.isTextual()) {
                packed.add(line.asText());
                continue;
            }
            String base = "%s:%s:%s".formatted(
                    line.path("sku").asText(""),
                    line.path("quantity").asText(""),
                    line.path("unitOfMeasure").asText(""));
            JsonNode weight = line.path("weightKg");
            packed.add(weight.isMissingNode() || weight.isNull() ? base : base + ":" + weight.asText());
        }
        return String.join("|", packed);
    }
}
