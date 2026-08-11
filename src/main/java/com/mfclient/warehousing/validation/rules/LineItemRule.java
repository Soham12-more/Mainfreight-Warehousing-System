package com.mfclient.warehousing.validation.rules;

import com.mfclient.warehousing.domain.LineItem;
import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.validation.FieldError;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Rules about the line items as a <em>set</em>, which no per-field annotation can express:
 * duplicate SKUs, and duplicate line numbers.
 *
 * <p>Duplicate SKUs are rejected rather than merged. Merging would be this client silently
 * changing what the customer asked for, and if two lines of the same SKU were intended (two
 * batches, two expiry dates) the merge would be wrong as well as silent. Rejecting says what
 * happened and lets the feed's author decide.
 */
@Component
public class LineItemRule implements OrderRule {

    @Override
    public List<FieldError> check(Order order) {
        List<LineItem> items = order.lineItems();
        if (items == null || items.isEmpty()) {
            return List.of();   // @NotEmpty already said so
        }

        List<FieldError> errors = new ArrayList<>();
        Set<String> seenSkus = new HashSet<>();
        Set<Integer> seenLineNos = new HashSet<>();

        for (int i = 0; i < items.size(); i++) {
            LineItem item = items.get(i);
            String sku = item.sku();
            if (sku != null && !sku.isBlank() && !seenSkus.add(sku.trim().toUpperCase(Locale.ROOT))) {
                errors.add(FieldError.of("lineItems[%d].sku".formatted(i),
                        "sku must not appear on more than one line of the same order; "
                                + "combine the quantities into one line",
                        sku));
            }
            if (!seenLineNos.add(item.lineNo())) {
                errors.add(FieldError.of("lineItems[%d].lineNo".formatted(i),
                        "lineNo must be unique within an order",
                        String.valueOf(item.lineNo())));
            }
        }
        return errors;
    }
}
