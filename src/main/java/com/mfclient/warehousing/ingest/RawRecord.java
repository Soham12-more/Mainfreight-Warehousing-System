package com.mfclient.warehousing.ingest;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One record as it came off the feed: still all strings, nothing interpreted.
 *
 * <p>Deliberately untyped. Turning {@code "2026-13-45"} into a date is the validator's job, and
 * it can only report {@code "requiredDate must be a date in yyyy-MM-dd form"} if the reader
 * hands it the offending text rather than having thrown on it already.
 *
 * <p>Header keys are canonicalised on the way in — case and punctuation are ignored, and a
 * small alias table absorbs the handful of names real feeds vary on. That is the difference
 * between a feed failing because someone wrote {@code Order_Reference} and it just working.
 *
 * @param lineNumber physical line in the source file, 1-based, as a human would count it
 * @param fields canonicalised column name to raw value
 */
public record RawRecord(long lineNumber, Map<String, String> fields) {

    /**
     * Alternative spellings accepted for a canonical field. Keys and values are already
     * canonicalised (lower case, punctuation stripped).
     */
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("orderdate", "requireddate"),
            Map.entry("deliverydate", "requireddate"),
            Map.entry("reference", "orderreference"),
            Map.entry("customerreference", "customerorderreference"),
            Map.entry("purchaseordernumber", "customerorderreference"),
            Map.entry("receivercode", "consigneecode"),
            Map.entry("receivername", "consigneename"),
            Map.entry("address1", "addressline1"),
            Map.entry("place", "city"),
            Map.entry("suburb", "city"),
            Map.entry("postcode", "postalcode"),
            Map.entry("zip", "postalcode"),
            Map.entry("zipcode", "postalcode"),
            Map.entry("countrycode", "country"),
            Map.entry("lines", "lineitems"),
            Map.entry("items", "lineitems"));

    public RawRecord {
        fields = canonicalise(fields);
    }

    public static RawRecord of(long lineNumber, Map<String, String> fields) {
        return new RawRecord(lineNumber, fields);
    }

    /** The value for a field, trimmed, or {@code ""} when absent. Never null. */
    public String get(String field) {
        return fields.getOrDefault(canonicalKey(field), "");
    }

    public boolean has(String field) {
        return !get(field).isBlank();
    }

    private static Map<String, String> canonicalise(Map<String, String> raw) {
        if (raw == null) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (key == null) {
                return;
            }
            out.put(canonicalKey(key), value == null ? "" : value.trim());
        });
        return Map.copyOf(out);
    }

    private static String canonicalKey(String key) {
        String stripped = key.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\[\\]]", "");
        return ALIASES.getOrDefault(stripped, stripped);
    }
}
