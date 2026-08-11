package com.mfclient.warehousing.mapping.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * What Order Create returns: the order echoed back, plus the {@code id} Mainfreight assigned.
 *
 * <p>Only the two fields this client acts on are declared. {@code ignoreUnknown} is not
 * laziness — it means Mainfreight can add a field to their response without breaking a running
 * batch, which is the whole reason to be tolerant on the way in and strict on the way out.
 *
 * @param id the GUID that Order Update and Order Delete take as their handle
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record WarehousingOrderResponse(String id, String orderReference) {
}
