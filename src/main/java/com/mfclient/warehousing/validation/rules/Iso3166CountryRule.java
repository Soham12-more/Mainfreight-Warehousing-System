package com.mfclient.warehousing.validation.rules;

import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.validation.FieldError;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * {@code country} must be a real ISO 3166-1 alpha-2 code.
 *
 * <p>The list comes from the JDK's own {@link Locale#getISOCountries()} rather than a hard-coded
 * array, so it stays current with the JDK and there is no table to maintain. Every published
 * Mainfreight sample uses alpha-2 ({@code "US"}), which is why alpha-3 is rejected rather than
 * silently converted — converting would hide a feed that is wrong about its own schema.
 */
@Component
public class Iso3166CountryRule implements OrderRule {

    private static final Set<String> ALPHA_2 = Set.of(Locale.getISOCountries());

    @Override
    public List<FieldError> check(Order order) {
        String country = order.country();
        if (country == null || country.isBlank()) {
            return List.of();   // @NotBlank already said so
        }
        String candidate = country.trim().toUpperCase(Locale.ROOT);
        if (ALPHA_2.contains(candidate)) {
            return List.of();
        }
        return List.of(FieldError.of("country",
                "country must be a valid 2-letter ISO 3166 country code, for example NZ, AU or US",
                country));
    }
}
