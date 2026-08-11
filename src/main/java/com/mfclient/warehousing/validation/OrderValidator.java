package com.mfclient.warehousing.validation;

import com.mfclient.warehousing.ingest.RawRecord;

/**
 * Raw strings in, a domain object or a complete list of field errors out. Never throws for bad
 * data — bad data is an expected outcome here, not an exception.
 */
public interface OrderValidator {

    ValidationResult validate(RawRecord record);
}
