package com.mfclient.warehousing.domain;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * One product line of an order.
 *
 * <p>Constraint messages are written as plain English sentences because they are printed
 * verbatim into the {@code rule} column of the rejects report, which a feed author reads —
 * not an engineer reading a stack trace.
 *
 * @param weightKg optional; {@code null} when the feed omits it
 */
public record LineItem(

        @Positive(message = "lineNo must be greater than 0")
        int lineNo,

        @NotBlank(message = "sku must not be blank")
        @Size(max = 50, message = "sku must be 50 characters or fewer")
        String sku,

        @Positive(message = "quantity must be greater than 0")
        int quantity,

        @NotNull(message = "unitOfMeasure must be one of EACH, CARTON, PALLET")
        UnitOfMeasure unitOfMeasure,

        @DecimalMin(value = "0", inclusive = false,
                message = "weightKg must be greater than 0 when supplied")
        BigDecimal weightKg) {
}
