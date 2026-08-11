package com.mfclient.warehousing.support;

import com.mfclient.warehousing.idempotency.IdempotencyStore;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public class InMemoryIdempotencyStore implements IdempotencyStore {

    public final Map<String, String> processed = new LinkedHashMap<>();

    @Override
    public Optional<String> lookup(String orderReference) {
        return Optional.ofNullable(processed.get(orderReference));
    }

    @Override
    public void markProcessed(String orderReference, String apiOrderId) {
        processed.put(orderReference, apiOrderId == null ? "-" : apiOrderId);
    }
}
