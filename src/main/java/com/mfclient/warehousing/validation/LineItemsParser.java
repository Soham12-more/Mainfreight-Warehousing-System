package com.mfclient.warehousing.validation;

import com.mfclient.warehousing.domain.LineItem;
import com.mfclient.warehousing.domain.UnitOfMeasure;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns the packed {@code lineItems} cell into typed {@link LineItem}s, reporting anything it
 * cannot read as a field error rather than throwing.
 *
 * <p>Syntax: items separated by {@code |}, fields within an item separated by {@code :} —
 * {@code sku:quantity:unitOfMeasure[:weightKg]}.
 *
 * <pre>{@code SKU-001:5:CARTON:12.5|SKU-002:3:EACH}</pre>
 *
 * <p>A SKU containing {@code :} or {@code |} cannot be expressed. That is a real limit of the
 * packed form and it is documented in the feed schema; no Mainfreight sample uses either
 * character in a product code.
 */
public final class LineItemsParser {

    /**
     * @param items every item that parsed cleanly
     * @param structurallyBroken true when at least one item could not be read at all, so the
     *        caller can suppress a misleading "an order must have at least one line item" on top
     *        of the real syntax error
     */
    public record ParsedLines(List<LineItem> items, boolean structurallyBroken) {}

    private static final String SYNTAX =
            "each line item must be written sku:quantity:unitOfMeasure, "
                    + "optionally followed by :weightKg, with items separated by |";

    private LineItemsParser() {
    }

    public static ParsedLines parse(String packed, List<FieldError> errors) {
        if (packed == null || packed.isBlank()) {
            return new ParsedLines(List.of(), false);   // @NotEmpty reports the empty case
        }

        List<LineItem> items = new ArrayList<>();
        boolean broken = false;
        String[] tokens = packed.split("\\|", -1);

        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i].trim();
            String at = "lineItems[%d]".formatted(i);
            if (token.isEmpty()) {
                errors.add(FieldError.of(at, SYNTAX, "(empty item)"));
                broken = true;
                continue;
            }

            String[] parts = token.split(":", -1);
            if (parts.length < 3 || parts.length > 4) {
                errors.add(FieldError.of(at, SYNTAX, token));
                broken = true;
                continue;
            }

            String sku = parts[0].trim();
            Integer quantity = parseQuantity(parts[1].trim(), at, errors);
            UnitOfMeasure uom = UnitOfMeasure.from(parts[2]).orElse(null);
            if (uom == null) {
                errors.add(FieldError.of(at + ".unitOfMeasure",
                        "unitOfMeasure must be one of " + UnitOfMeasure.permitted(), parts[2].trim()));
            }
            BigDecimal weight = parts.length == 4 ? parseWeight(parts[3].trim(), at, errors) : null;
            boolean weightBroken = parts.length == 4 && weight == null && !parts[3].isBlank();

            if (quantity == null || uom == null || weightBroken) {
                broken = true;
                continue;
            }
            items.add(new LineItem(i + 1, sku, quantity, uom, weight));
        }
        return new ParsedLines(items, broken);
    }

    private static Integer parseQuantity(String raw, String at, List<FieldError> errors) {
        try {
            return Integer.valueOf(raw);
        } catch (NumberFormatException e) {
            errors.add(FieldError.of(at + ".quantity",
                    "quantity must be a whole number greater than 0", raw));
            return null;
        }
    }

    private static BigDecimal parseWeight(String raw, String at, List<FieldError> errors) {
        if (raw.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(raw);
        } catch (NumberFormatException e) {
            errors.add(FieldError.of(at + ".weightKg",
                    "weightKg must be a number, for example 12.5", raw));
            return null;
        }
    }
}
