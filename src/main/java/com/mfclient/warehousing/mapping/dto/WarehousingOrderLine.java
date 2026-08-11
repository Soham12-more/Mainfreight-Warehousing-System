package com.mfclient.warehousing.mapping.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;

/**
 * One {@code orderLines[]} entry.
 *
 * <p>{@code units} is a decimal, not an integer — the portal's own sample sends {@code "1.67"},
 * because some warehouses stock by weight or length. This client's feed schema accepts whole
 * numbers only and widens them here, which is a deliberate narrowing on our side, not a
 * misreading of theirs.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WarehousingOrderLine(
        int lineNo,
        BigDecimal units,
        Product product,
        String packType,
        BigDecimal weight) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Product(String code, String description) {

        public static Product of(String code) {
            return new Product(code, null);
        }
    }
}
