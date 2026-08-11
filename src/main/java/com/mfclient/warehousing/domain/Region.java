package com.mfclient.warehousing.domain;

import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The {@code region} query parameter — mandatory on every Warehousing API call since
 * 01 February 2023.
 *
 * <p>It routes on the <em>warehouse's</em> physical location, not the customer's. A customer in
 * Auckland shipping out of a Sydney warehouse sends {@code AU}.
 *
 * <p>Values transcribed from the portal's region table.
 */
public enum Region {

    /** New Zealand. */
    NZ,
    /** Australia. */
    AU,
    /** United States and Canada. */
    US,
    /** Netherlands and Belgium. */
    EU,
    /** United Kingdom. */
    UK,
    /** Hong Kong, Japan, China. */
    AS;

    public static Optional<Region> from(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalised = raw.trim().toUpperCase(Locale.ROOT);
        return Stream.of(values()).filter(r -> r.name().equals(normalised)).findFirst();
    }

    public static String permitted() {
        return String.join(", ", Stream.of(values()).map(Enum::name).toList());
    }
}
