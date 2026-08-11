package com.mfclient.warehousing.validation.rules;

import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.validation.FieldError;

import java.util.List;

/**
 * One business rule that Jakarta Bean Validation annotations cannot express.
 *
 * <p>Implementations must be <strong>null-tolerant</strong>: they run on an order that may have
 * already failed other checks, and a rule that cannot evaluate its input returns no errors
 * rather than reporting the same missing field a second time. One problem, one line in the
 * report.
 */
public interface OrderRule {

    /** @return every violation this rule finds; empty when it passes or cannot apply */
    List<FieldError> check(Order order);
}
