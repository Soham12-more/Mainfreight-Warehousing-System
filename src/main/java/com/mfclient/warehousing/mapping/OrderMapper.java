package com.mfclient.warehousing.mapping;

import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderRequest;

/**
 * Domain order to API request body. A pure function: no I/O, no state, no dependencies.
 *
 * <p>Which is exactly why mapping bugs get caught by tests that run in milliseconds instead of
 * by an end-to-end run against a stub.
 */
public interface OrderMapper {

    WarehousingOrderRequest toRequest(Order order);
}
