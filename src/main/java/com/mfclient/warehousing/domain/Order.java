package com.mfclient.warehousing.domain;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/**
 * One order as the feed describes it — <em>our</em> vocabulary, not Mainfreight's.
 *
 * <p>The names here follow the feed schema a customer would recognise ({@code consigneeName},
 * {@code postalCode}, {@code sku}, {@code quantity}). Mainfreight's contract calls those
 * {@code receiver.name}, {@code receiver.postCode}, {@code product.code} and {@code units}.
 * Keeping the two vocabularies apart is the entire reason
 * {@link com.mfclient.warehousing.mapping.OrderMapper} exists: when their contract moves, one
 * pure function changes and nothing else does.
 *
 * <p><strong>This record is not self-validating.</strong> It is deliberately constructible in an
 * invalid state so that the validator can report <em>every</em> problem with a row at once
 * rather than throwing on the first one. Only
 * {@link com.mfclient.warehousing.validation.ValidationResult.Valid} carries the guarantee that
 * an instance passed the rules.
 *
 * @param customerOrderReference the customer's own PO number; optional
 * @param requiredDate the date the goods are needed — the API's {@code requiredDate}
 * @param state optional; expected for US/CA/AU addresses
 */
public record Order(

        @NotBlank(message = "orderReference must not be blank")
        @Size(max = 50, message = "orderReference must be 50 characters or fewer")
        @Pattern(regexp = "[^\\t\\r\\n]*",
                message = "orderReference must not contain tabs or line breaks")
        String orderReference,

        @Size(max = 50, message = "customerOrderReference must be 50 characters or fewer")
        String customerOrderReference,

        @NotNull(message = "requiredDate must be a date in yyyy-MM-dd form")
        LocalDate requiredDate,

        @NotNull(message = "orderType must be one of INBOUND, OUTBOUND")
        OrderType orderType,

        @NotBlank(message = "warehouseCode must not be blank")
        @Pattern(regexp = "\\d{1,20}", message = "warehouseCode must be a number")
        String warehouseCode,

        @NotBlank(message = "customerCode must not be blank")
        @Size(max = 50, message = "customerCode must be 50 characters or fewer")
        String customerCode,

        @NotNull(message = "region must be one of NZ, AU, US, EU, UK, AS")
        Region region,

        @NotBlank(message = "consigneeCode must not be blank")
        @Size(max = 50, message = "consigneeCode must be 50 characters or fewer")
        String consigneeCode,

        @NotBlank(message = "consigneeName must not be blank")
        @Size(max = 50, message = "consigneeName must be 50 characters or fewer")
        String consigneeName,

        @NotBlank(message = "addressLine1 must not be blank")
        @Size(max = 50, message = "addressLine1 must be 50 characters or fewer")
        String addressLine1,

        @NotBlank(message = "city must not be blank")
        @Size(max = 50, message = "city must be 50 characters or fewer")
        String city,

        @Size(max = 50, message = "state must be 50 characters or fewer")
        String state,

        @NotBlank(message = "postalCode must not be blank")
        @Size(max = 50, message = "postalCode must be 50 characters or fewer")
        String postalCode,

        @NotBlank(message = "country must not be blank")
        @Size(min = 2, max = 2, message = "country must be a 2-letter ISO 3166 code")
        String country,

        @NotEmpty(message = "an order must have at least one line item")
        @Valid
        List<LineItem> lineItems) {

    public Order {
        lineItems = lineItems == null ? List.of() : List.copyOf(lineItems);
    }
}
