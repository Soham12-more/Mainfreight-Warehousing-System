package com.mfclient.warehousing.domain;

import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Unit the quantity is counted in. Serialised into the order line's {@code packType}.
 *
 * <p>The portal lists {@code packType} as an optional string but does not publish its allowed
 * values — see the {@code x-unverified} marker in the checked-in OpenAPI spec. These three are
 * the values the feed schema accepts; confirming Mainfreight's own vocabulary is a one-line
 * change here plus a mapper test.
 */
public enum UnitOfMeasure {

    EACH,
    CARTON,
    PALLET;

    public static Optional<UnitOfMeasure> from(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalised = raw.trim().toUpperCase(Locale.ROOT);
        return Stream.of(values()).filter(u -> u.name().equals(normalised)).findFirst();
    }

    public static String permitted() {
        return String.join(", ", Stream.of(values()).map(Enum::name).toList());
    }
}
