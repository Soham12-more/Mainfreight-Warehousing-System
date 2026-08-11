package com.mfclient.warehousing.domain;

import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Direction of the order. Maps to the API's optional free-text {@code orderType} field.
 *
 * <p>Note that INBOUND here still submits through Order Create. Mainfreight's separate
 * <em>Inward</em> endpoints are a different contract and out of scope for this client.
 */
public enum OrderType {

    INBOUND,
    OUTBOUND;

    public static Optional<OrderType> from(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalised = raw.trim().toUpperCase(Locale.ROOT);
        return Stream.of(values()).filter(t -> t.name().equals(normalised)).findFirst();
    }

    public static String permitted() {
        return String.join(", ", Stream.of(values()).map(Enum::name).toList());
    }
}
