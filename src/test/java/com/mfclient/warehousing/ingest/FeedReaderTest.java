package com.mfclient.warehousing.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Both readers, held to the same contract — which is the point of the {@code FeedReader} seam.
 */
class FeedReaderTest {

    @TempDir
    Path temp;

    private final CsvFeedReader csv = new CsvFeedReader();
    private final JsonFeedReader json = new JsonFeedReader(new ObjectMapper());

    @Nested
    @DisplayName("CSV")
    class Csv {

        @Test
        @DisplayName("reads a row into a record and reports the physical line number")
        void readsRowsWithLineNumbers() throws IOException {
            Path file = write("feed.csv", """
                    orderReference,city,lineItems
                    ORD-1,Auckland,SKU-1:2:EACH
                    ORD-2,Wellington,SKU-2:1:PALLET
                    """);

            List<RawRecord> records = read(csv, file);

            assertThat(records).hasSize(2);
            assertThat(records.get(0).lineNumber()).isEqualTo(2);
            assertThat(records.get(0).get("orderReference")).isEqualTo("ORD-1");
            assertThat(records.get(1).lineNumber()).isEqualTo(3);
            assertThat(records.get(1).get("city")).isEqualTo("Wellington");
        }

        @Test
        @DisplayName("header case, spacing and punctuation do not matter")
        void normalisesHeaders() throws IOException {
            Path file = write("feed.csv", """
                    Order_Reference, POSTCODE ,Address1
                    ORD-1,1010,12 Victoria Street
                    """);

            RawRecord record = read(csv, file).get(0);

            assertThat(record.get("orderReference")).isEqualTo("ORD-1");
            assertThat(record.get("postalCode")).isEqualTo("1010");
            assertThat(record.get("addressLine1")).isEqualTo("12 Victoria Street");
        }

        @Test
        @DisplayName("a UTF-8 byte order mark does not break the first column")
        void toleratesAByteOrderMark() throws IOException {
            // The first character of the literal below is a real U+FEFF, which is what a feed
            // exported from Excel actually starts with.
            Path file = write("feed.csv", "﻿orderReference,city\nORD-1,Auckland\n");

            assertThat(read(csv, file).get(0).get("orderReference")).isEqualTo("ORD-1");
        }

        @Test
        @DisplayName("a short row yields empty fields rather than failing the whole file")
        void shortRowDoesNotFailTheFile() throws IOException {
            Path file = write("feed.csv", """
                    orderReference,city,postalCode
                    ORD-1,Auckland
                    ORD-2,Wellington,6011
                    """);

            List<RawRecord> records = read(csv, file);

            assertThat(records).hasSize(2);
            assertThat(records.get(0).get("postalCode")).isEmpty();
            assertThat(records.get(1).get("postalCode")).isEqualTo("6011");
        }

        @Test
        @DisplayName("quoted commas are one value, not two")
        void handlesQuotedValues() throws IOException {
            Path file = write("feed.csv", """
                    orderReference,consigneeName
                    ORD-1,"Kiwi Retail, Ltd"
                    """);

            assertThat(read(csv, file).get(0).get("consigneeName")).isEqualTo("Kiwi Retail, Ltd");
        }

        @Test
        @DisplayName("a missing file is a read failure that names the file")
        void missingFileFails() {
            assertThatThrownBy(() -> csv.read(temp.resolve("nope.csv")))
                    .isInstanceOf(FeedReadException.class)
                    .hasMessageContaining("nope.csv");
        }

        @Test
        @DisplayName("claims .csv and nothing else")
        void supportsOnlyCsv() {
            assertThat(csv.supports(Path.of("a/b/feed.CSV"))).isTrue();
            assertThat(csv.supports(Path.of("a/b/feed.json"))).isFalse();
        }
    }

    @Nested
    @DisplayName("JSON")
    class Json {

        @Test
        @DisplayName("reads an array of orders, flattening line items into the same packed form")
        void readsAnArrayOfOrders() throws IOException {
            Path file = write("feed.json", """
                    [
                      {
                        "orderReference": "ORD-1",
                        "city": "Auckland",
                        "lineItems": [
                          {"sku": "SKU-1", "quantity": 2, "unitOfMeasure": "CARTON", "weightKg": 12.5},
                          {"sku": "SKU-2", "quantity": 1, "unitOfMeasure": "EACH"}
                        ]
                      }
                    ]
                    """);

            RawRecord record = read(json, file).get(0);

            assertThat(record.lineNumber()).isEqualTo(1);
            assertThat(record.get("orderReference")).isEqualTo("ORD-1");
            assertThat(record.get("lineItems")).isEqualTo("SKU-1:2:CARTON:12.5|SKU-2:1:EACH");
        }

        @Test
        @DisplayName("also accepts an object with an orders array")
        void readsAnOrdersEnvelope() throws IOException {
            Path file = write("feed.json", """
                    {"orders": [{"orderReference": "ORD-9", "lineItems": []}]}
                    """);

            assertThat(read(json, file)).hasSize(1);
        }

        @Test
        @DisplayName("numbers and booleans become their text, so the validator sees what was written")
        void keepsScalarsAsText() throws IOException {
            Path file = write("feed.json", """
                    [{"orderReference": "ORD-1", "warehouseCode": 1041}]
                    """);

            assertThat(read(json, file).get(0).get("warehouseCode")).isEqualTo("1041");
        }

        @Test
        @DisplayName("a document that is not a list of orders is a read failure, not silence")
        void rejectsAnUnusableDocument() throws IOException {
            Path file = write("feed.json", "{\"unexpected\": true}");

            assertThatThrownBy(() -> json.read(file))
                    .isInstanceOf(FeedReadException.class)
                    .hasMessageContaining("array of orders");
        }

        @Test
        @DisplayName("malformed JSON names the file rather than throwing a parser exception at the caller")
        void malformedJsonFails() throws IOException {
            Path file = write("feed.json", "[{\"orderReference\": ");

            assertThatThrownBy(() -> json.read(file)).isInstanceOf(FeedReadException.class);
        }
    }

    @Test
    @DisplayName("both formats produce records the rest of the pipeline cannot tell apart")
    void bothFormatsProduceTheSameRecordShape() throws IOException {
        Path csvFile = write("same.csv", """
                orderReference,city,lineItems
                ORD-1,Auckland,SKU-1:2:CARTON
                """);
        Path jsonFile = write("same.json", """
                [{"orderReference": "ORD-1", "city": "Auckland",
                  "lineItems": [{"sku": "SKU-1", "quantity": 2, "unitOfMeasure": "CARTON"}]}]
                """);

        RawRecord fromCsv = read(csv, csvFile).get(0);
        RawRecord fromJson = read(json, jsonFile).get(0);

        assertThat(fromJson.fields()).isEqualTo(fromCsv.fields());
    }

    private Path write(String name, String content) throws IOException {
        Path file = temp.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private static List<RawRecord> read(FeedReader reader, Path file) {
        try (Stream<RawRecord> records = reader.read(file)) {
            return records.toList();
        }
    }
}
