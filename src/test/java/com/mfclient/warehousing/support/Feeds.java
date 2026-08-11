package com.mfclient.warehousing.support;

import com.mfclient.warehousing.domain.LineItem;
import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.domain.OrderType;
import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.domain.UnitOfMeasure;
import com.mfclient.warehousing.ingest.RawRecord;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Valid feed data, so each test only has to state the one thing it is making wrong.
 *
 * <p>A test that spells out fifteen fields to check one of them buries its own point.
 */
public final class Feeds {

    public static final String CSV_HEADER = String.join(",",
            "orderReference", "customerOrderReference", "requiredDate", "orderType",
            "warehouseCode", "customerCode", "region", "consigneeCode", "consigneeName",
            "addressLine1", "city", "state", "postalCode", "country", "lineItems");

    private Feeds() {
    }

    /** Every field valid. Callers override single entries to make a targeted mistake. */
    public static Map<String, String> validFields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("orderReference", "ORD-10001");
        fields.put("customerOrderReference", "PO-55501");
        fields.put("requiredDate", "2026-09-30");
        fields.put("orderType", "OUTBOUND");
        fields.put("warehouseCode", "1041");
        fields.put("customerCode", "ACME");
        fields.put("region", "NZ");
        fields.put("consigneeCode", "CONS-1");
        fields.put("consigneeName", "Kiwi Retail Ltd");
        fields.put("addressLine1", "12 Victoria Street");
        fields.put("city", "Auckland");
        fields.put("state", "");
        fields.put("postalCode", "1010");
        fields.put("country", "NZ");
        fields.put("lineItems", "SKU-001:5:CARTON:12.5|SKU-002:3:EACH");
        return fields;
    }

    public static RawRecord validRecord() {
        return RawRecord.of(2, validFields());
    }

    public static RawRecord recordWith(String field, String value) {
        Map<String, String> fields = validFields();
        fields.put(field, value);
        return RawRecord.of(2, fields);
    }

    public static RawRecord recordWith(long lineNumber, Map<String, String> overrides) {
        Map<String, String> fields = validFields();
        fields.putAll(overrides);
        return RawRecord.of(lineNumber, fields);
    }

    /** A valid domain order, for tests below the validator. */
    public static Order validOrder() {
        return validOrder("ORD-10001");
    }

    public static Order validOrder(String reference) {
        return new Order(reference, "PO-55501", LocalDate.of(2026, 9, 30), OrderType.OUTBOUND,
                "1041", "ACME", Region.NZ, "CONS-1", "Kiwi Retail Ltd", "12 Victoria Street",
                "Auckland", "", "1010", "NZ",
                List.of(new LineItem(1, "SKU-001", 5, UnitOfMeasure.CARTON, new BigDecimal("12.5")),
                        new LineItem(2, "SKU-002", 3, UnitOfMeasure.EACH, null)));
    }

    /** One CSV data row built from the field map, in {@link #CSV_HEADER} order. */
    public static String csvRow(Map<String, String> fields) {
        return String.join(",", columnsOf(fields));
    }

    private static String[] columnsOf(Map<String, String> fields) {
        String[] headers = CSV_HEADER.split(",");
        String[] values = new String[headers.length];
        for (int i = 0; i < headers.length; i++) {
            String value = fields.getOrDefault(headers[i], "");
            values[i] = value.contains(",") ? "\"" + value + "\"" : value;
        }
        return values;
    }
}
