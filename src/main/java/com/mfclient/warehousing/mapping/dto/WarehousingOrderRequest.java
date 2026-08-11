package com.mfclient.warehousing.mapping.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * The Order Create request body, exactly as Warehousing API 1.1 defines it.
 *
 * <p>Field names here are Mainfreight's, not ours — {@code receiver.postCode} rather than
 * {@code postalCode}, {@code product.code} rather than {@code sku}. Nothing in this package
 * renames anything; that is the mapper's job, and keeping the DTO a faithful transcription is
 * what lets it be diffed against the checked-in OpenAPI spec.
 *
 * <p>{@code NON_NULL} inclusion matters: the API's optional fields are genuinely optional, and
 * sending {@code "state": null} on an NZ address is noise at best and a validation failure at
 * worst.
 *
 * @see <a href="https://developer.mainfreight.com/global/en/global-home/warehousing-api/order-create.aspx">Order Create</a>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WarehousingOrderRequest(
        String orderReference,
        String customerOrderReference,
        CodeRef warehouse,
        CodeRef customer,
        Party receiver,
        String requiredDate,
        String orderType,
        List<WarehousingOrderLine> orderLines) {

    /** A {@code {"code": "..."}} reference — how the API names warehouses and customers. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CodeRef(String code) {
    }

    /**
     * The consignee. Note {@code place} for what a feed calls the city, and {@code postCode}
     * for the postal code — both are the API's spellings.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Party(
            String code,
            String name,
            String address1,
            String place,
            String state,
            String postCode,
            String country) {
    }
}
