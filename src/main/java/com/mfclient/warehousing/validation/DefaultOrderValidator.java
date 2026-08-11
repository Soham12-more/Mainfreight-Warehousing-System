package com.mfclient.warehousing.validation;

import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.domain.OrderType;
import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.ingest.RawRecord;
import com.mfclient.warehousing.validation.rules.OrderRule;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The three-pass validator: parse, then annotations, then business rules.
 *
 * <ol>
 *   <li><strong>Parse.</strong> Strings become dates, enums and numbers. A value that cannot be
 *       converted is reported here <em>with the text the author actually wrote</em>, which is
 *       the one place that text still exists.
 *   <li><strong>Annotations.</strong> Jakarta Bean Validation over the constructed
 *       {@link Order} — presence, length, positivity. Violations on a field that already failed
 *       to parse are dropped, so {@code orderType} that reads {@code "OUTBOND"} produces one
 *       error naming the typo, not that plus a redundant "must not be null".
 *   <li><strong>Rules.</strong> The {@link OrderRule}s, for what annotations cannot express.
 * </ol>
 *
 * <p>All three passes run to completion and their errors are combined. One pass over a feed
 * should tell its author everything wrong with it — making them fix one field, re-run, and
 * discover a second is how a ten-minute job becomes an afternoon.
 */
@Component
public class DefaultOrderValidator implements OrderValidator {

    private final Validator validator;
    private final List<OrderRule> rules;
    private final Region defaultRegion;

    public DefaultOrderValidator(Validator validator, List<OrderRule> rules,
                                 ClientProperties properties) {
        this.validator = validator;
        this.rules = List.copyOf(rules);
        this.defaultRegion = properties.api().region();
    }

    @Override
    public ValidationResult validate(RawRecord record) {
        List<FieldError> errors = new ArrayList<>();
        Set<String> alreadyReported = new HashSet<>();

        String orderReference = record.get("orderReference");

        LocalDate requiredDate = parseDate(record, errors, alreadyReported);
        OrderType orderType = parseOrderType(record, errors, alreadyReported);
        Region region = parseRegion(record, errors, alreadyReported);

        LineItemsParser.ParsedLines lines = LineItemsParser.parse(record.get("lineItems"), errors);
        if (lines.structurallyBroken()) {
            alreadyReported.add("lineItems");
        }

        Order order = new Order(
                orderReference,
                record.get("customerOrderReference"),
                requiredDate,
                orderType,
                record.get("warehouseCode"),
                record.get("customerCode"),
                region,
                record.get("consigneeCode"),
                record.get("consigneeName"),
                record.get("addressLine1"),
                record.get("city"),
                record.get("state"),
                record.get("postalCode"),
                record.get("country"),
                lines.items());

        for (ConstraintViolation<Order> violation : validator.validate(order)) {
            String path = violation.getPropertyPath().toString();
            if (alreadyReported.contains(rootOf(path))) {
                continue;
            }
            errors.add(FieldError.of(path, violation.getMessage(), actualFor(record, path, violation)));
        }

        for (OrderRule rule : rules) {
            errors.addAll(rule.check(order));
        }

        return errors.isEmpty()
                ? ValidationResult.valid(order)
                : ValidationResult.invalid(orderReference, errors);
    }

    private LocalDate parseDate(RawRecord record, List<FieldError> errors, Set<String> reported) {
        String raw = record.get("requiredDate");
        if (raw.isBlank()) {
            return null;   // @NotNull will report it
        }
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            errors.add(FieldError.of("requiredDate",
                    "requiredDate must be a date in yyyy-MM-dd form, for example 2026-08-31", raw));
            reported.add("requiredDate");
            return null;
        }
    }

    private OrderType parseOrderType(RawRecord record, List<FieldError> errors, Set<String> reported) {
        String raw = record.get("orderType");
        if (raw.isBlank()) {
            return null;
        }
        return OrderType.from(raw).orElseGet(() -> {
            errors.add(FieldError.of("orderType",
                    "orderType must be one of " + OrderType.permitted(), raw));
            reported.add("orderType");
            return null;
        });
    }

    private Region parseRegion(RawRecord record, List<FieldError> errors, Set<String> reported) {
        String raw = record.get("region");
        if (raw.isBlank()) {
            // Feeds from a single-country customer routinely omit the column; the configured
            // default is the answer. A wrong region fails loudly at the API, not silently here.
            return defaultRegion;
        }
        return Region.from(raw).orElseGet(() -> {
            errors.add(FieldError.of("region",
                    "region must be one of " + Region.permitted(), raw));
            reported.add("region");
            return null;
        });
    }

    /** {@code lineItems[2].quantity} -> {@code lineItems}; {@code country} -> {@code country}. */
    private static String rootOf(String path) {
        int cut = path.length();
        int bracket = path.indexOf('[');
        int dot = path.indexOf('.');
        if (bracket >= 0) {
            cut = Math.min(cut, bracket);
        }
        if (dot >= 0) {
            cut = Math.min(cut, dot);
        }
        return path.substring(0, cut);
    }

    /**
     * The value to print in the report's {@code actualValue} column. For a top-level field the
     * feed's own text is more useful than the converted value; for a nested one the converted
     * value is all there is.
     */
    private static String actualFor(RawRecord record, String path, ConstraintViolation<Order> violation) {
        if (path.indexOf('[') < 0 && path.indexOf('.') < 0) {
            String raw = record.get(path);
            if (!raw.isBlank()) {
                return raw;
            }
        }
        Object invalid = violation.getInvalidValue();
        if (invalid == null || (invalid instanceof Collection<?> values && values.isEmpty())) {
            // "(empty)" reads as an absent value; "[]" reads as a Java collection and sends the
            // report's reader looking for square brackets in their spreadsheet.
            return FieldError.EMPTY;
        }
        String text = String.valueOf(invalid);
        return text.isBlank() ? FieldError.EMPTY : text;
    }
}
