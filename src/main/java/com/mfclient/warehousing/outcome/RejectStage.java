package com.mfclient.warehousing.outcome;

/**
 * Where a rejection happened — and therefore whether Mainfreight ever saw the record.
 *
 * <p>This is the column that answers "did we send this?" without anyone reading a log file.
 */
public enum RejectStage {

    /** Failed our own validation. Never left this machine. */
    VALIDATION,

    /** Was sent, and the API returned a 4xx saying it disagreed with the data. */
    API_BUSINESS_RULE
}
