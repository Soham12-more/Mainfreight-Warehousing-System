package com.mfclient.warehousing.validation;

/**
 * One thing wrong with one field, in the form the rejects report prints it.
 *
 * <p>{@code field} and {@code rule} are separate columns on purpose, and {@code rule} is plain
 * English — {@code "quantity must be greater than 0"}, never
 * {@code "ConstraintViolation@4a2f"}. The person who fixes the feed is often not an engineer;
 * they should be able to repair their file from this report alone without asking anyone.
 *
 * @param field dotted path into the feed record, e.g. {@code lineItems[1].quantity}
 * @param rule what was expected, as a sentence
 * @param actual what the feed actually contained; {@code "(empty)"} when blank or absent
 */
public record FieldError(String field, String rule, String actual) {

    public static final String EMPTY = "(empty)";

    public static FieldError of(String field, String rule, String actual) {
        return new FieldError(field, rule, actual == null || actual.isBlank() ? EMPTY : actual);
    }
}
