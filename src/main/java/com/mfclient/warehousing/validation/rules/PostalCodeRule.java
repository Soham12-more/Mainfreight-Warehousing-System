package com.mfclient.warehousing.validation.rules;

import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.validation.FieldError;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * {@code postalCode} must match the format of the country it claims to be in.
 *
 * <p>Only the countries Mainfreight's own region table covers are checked. For anywhere else the
 * rule passes: an unknown-format code is not evidence of a bad record, and rejecting one would
 * be this client inventing a rule the API never stated. Silence where we lack knowledge is the
 * honest behaviour, and it is why the table below is deliberately short rather than a scraped
 * list of 200 half-right patterns.
 */
@Component
public class PostalCodeRule implements OrderRule {

    private record Format(Pattern pattern, String description) {}

    private static final Map<String, Format> BY_COUNTRY = Map.of(
            "NZ", new Format(Pattern.compile("\\d{4}"), "4 digits, for example 1010"),
            "AU", new Format(Pattern.compile("\\d{4}"), "4 digits, for example 3000"),
            "US", new Format(Pattern.compile("\\d{5}(-\\d{4})?"), "5 digits, or ZIP+4, for example 10010 or 10010-1234"),
            "CA", new Format(Pattern.compile("[A-Z]\\d[A-Z] ?\\d[A-Z]\\d"), "A1A 1A1, for example M5H 2N2"),
            "NL", new Format(Pattern.compile("\\d{4} ?[A-Z]{2}"), "4 digits then 2 letters, for example 1012 AB"),
            "BE", new Format(Pattern.compile("\\d{4}"), "4 digits, for example 1000"),
            "GB", new Format(Pattern.compile("[A-Z]{1,2}\\d[A-Z\\d]? ?\\d[A-Z]{2}"), "for example SW1A 1AA"),
            "DE", new Format(Pattern.compile("\\d{5}"), "5 digits, for example 10115"),
            "HK", new Format(Pattern.compile("(\\d{6})?"), "may be left empty for Hong Kong"),
            "JP", new Format(Pattern.compile("\\d{3}-?\\d{4}"), "7 digits, for example 100-0001"));

    @Override
    public List<FieldError> check(Order order) {
        String country = order.country();
        String postalCode = order.postalCode();
        if (country == null || country.isBlank() || postalCode == null || postalCode.isBlank()) {
            return List.of();   // @NotBlank already said so
        }
        Format format = BY_COUNTRY.get(country.trim().toUpperCase(Locale.ROOT));
        if (format == null) {
            return List.of();   // no published format for this country; do not invent one
        }
        String candidate = postalCode.trim().toUpperCase(Locale.ROOT);
        if (format.pattern().matcher(candidate).matches()) {
            return List.of();
        }
        return List.of(FieldError.of("postalCode",
                "postalCode for %s must be %s".formatted(country.trim().toUpperCase(Locale.ROOT),
                        format.description()),
                postalCode));
    }

    /** Countries this rule knows a format for — used by the docs test to keep the README honest. */
    public static java.util.Set<String> checkedCountries() {
        return BY_COUNTRY.keySet();
    }
}
