package com.mfclient.warehousing.validation.rules;

import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.validation.FieldError;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/**
 * {@code requiredDate} must be a plausible date: parseable (already guaranteed by then) and not
 * absurdly far in the future.
 *
 * <p>The far-future bound catches the real failure mode — a year typo such as {@code 2206} for
 * {@code 2026} — which would otherwise submit happily and sit in Mainfreight's system for two
 * centuries. Past dates are <em>not</em> rejected: back-dating a feed after an outage is normal
 * and legitimate, and rejecting it would break the deferred-file replay workflow.
 *
 * <p>Takes a {@link Clock} rather than calling {@code LocalDate.now()} so the boundary is
 * testable to the day without the test being a time bomb.
 */
@Component
public class FutureDateRule implements OrderRule {

    private final Clock clock;
    private final int maxFutureDays;

    public FutureDateRule(Clock clock, ClientProperties properties) {
        this.clock = clock;
        this.maxFutureDays = properties.validation().maxFutureDays();
    }

    @Override
    public List<FieldError> check(Order order) {
        LocalDate required = order.requiredDate();
        if (required == null) {
            return List.of();   // @NotNull already said so
        }
        LocalDate latest = LocalDate.now(clock).plusDays(maxFutureDays);
        if (!required.isAfter(latest)) {
            return List.of();
        }
        return List.of(FieldError.of("requiredDate",
                "requiredDate must be no more than %d days in the future (on or before %s)"
                        .formatted(maxFutureDays, latest),
                required.toString()));
    }
}
