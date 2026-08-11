package com.mfclient.warehousing.validation;

import com.mfclient.warehousing.config.ClientProperties;
import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.domain.OrderType;
import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.domain.UnitOfMeasure;
import com.mfclient.warehousing.support.Feeds;
import com.mfclient.warehousing.support.TestProperties;
import com.mfclient.warehousing.validation.rules.FutureDateRule;
import com.mfclient.warehousing.validation.rules.Iso3166CountryRule;
import com.mfclient.warehousing.validation.rules.LineItemRule;
import com.mfclient.warehousing.validation.rules.PostalCodeRule;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every rule fires on the right input, names the right field, and says something a feed author
 * can act on.
 *
 * <p>The last of those is not decoration. The rejects report is read by whoever produced the
 * file, and a rule that says "must match ^[0-9]{4}$" sends them to an engineer.
 */
class DefaultOrderValidatorTest {

    /** Fixed so "365 days in the future" means the same date on every run, forever. */
    private static final Clock FIXED =
            Clock.fixed(Instant.parse("2026-08-11T00:00:00Z"), ZoneOffset.UTC);

    private static ValidatorFactory factory;
    private static DefaultOrderValidator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        ClientProperties properties = TestProperties.defaults(Path.of("target/out"), Path.of("target/state.log"));
        validator = new DefaultOrderValidator(
                factory.getValidator(),
                List.of(new Iso3166CountryRule(), new PostalCodeRule(),
                        new FutureDateRule(FIXED, properties), new LineItemRule()),
                properties);
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    @Test
    @DisplayName("a fully valid record produces a domain Order and no errors")
    void acceptsAValidRecord() {
        ValidationResult result = validator.validate(Feeds.validRecord());

        assertThat(result).isInstanceOf(ValidationResult.Valid.class);
        Order order = ((ValidationResult.Valid) result).order();
        assertThat(order.orderReference()).isEqualTo("ORD-10001");
        assertThat(order.requiredDate()).isEqualTo(LocalDate.of(2026, 9, 30));
        assertThat(order.orderType()).isEqualTo(OrderType.OUTBOUND);
        assertThat(order.region()).isEqualTo(Region.NZ);
        assertThat(order.lineItems()).hasSize(2);
        assertThat(order.lineItems().get(0).unitOfMeasure()).isEqualTo(UnitOfMeasure.CARTON);
        assertThat(order.lineItems().get(0).weightKg()).isEqualByComparingTo(new BigDecimal("12.5"));
        assertThat(order.lineItems().get(1).weightKg()).isNull();
    }

    @Nested
    @DisplayName("required fields")
    class RequiredFields {

        @ParameterizedTest(name = "a blank {0} is rejected against that field")
        @ValueSource(strings = {"orderReference", "warehouseCode", "customerCode", "consigneeCode",
                "consigneeName", "addressLine1", "city", "postalCode", "country", "requiredDate",
                "orderType", "lineItems"})
        void blankRequiredFieldIsRejected(String field) {
            ValidationResult result = validator.validate(Feeds.recordWith(field, ""));

            assertThat(fieldsOf(result)).contains(field);
        }

        @Test
        @DisplayName("an optional field left blank is fine")
        void blankOptionalFieldIsAccepted() {
            ValidationResult result = validator.validate(Feeds.recordWith("customerOrderReference", ""));

            assertThat(result).isInstanceOf(ValidationResult.Valid.class);
        }
    }

    @Nested
    @DisplayName("type and enum parsing")
    class Parsing {

        @Test
        @DisplayName("an unparseable date is reported with the text the author actually wrote")
        void unparseableDateKeepsTheOriginalText() {
            ValidationResult result = validator.validate(Feeds.recordWith("requiredDate", "31/12/2026"));

            FieldError error = onlyErrorFor(result, "requiredDate");
            assertThat(error.rule()).contains("yyyy-MM-dd");
            assertThat(error.actual()).isEqualTo("31/12/2026");
        }

        @Test
        @DisplayName("a misspelled enum is reported once, not twice")
        void misspelledEnumIsReportedOnce() {
            ValidationResult result = validator.validate(Feeds.recordWith("orderType", "OUTBOND"));

            List<FieldError> errors = errorsFor(result, "orderType");
            assertThat(errors).hasSize(1);
            assertThat(errors.get(0).rule()).contains("INBOUND, OUTBOUND");
            assertThat(errors.get(0).actual()).isEqualTo("OUTBOND");
        }

        @ParameterizedTest(name = "region {0} is rejected")
        @ValueSource(strings = {"NZL", "Kiwi", "nz-north"})
        void unknownRegionIsRejected(String region) {
            assertThat(fieldsOf(validator.validate(Feeds.recordWith("region", region))))
                    .contains("region");
        }

        @Test
        @DisplayName("a missing region falls back to the configured default rather than failing")
        void missingRegionUsesTheConfiguredDefault() {
            ValidationResult result = validator.validate(Feeds.recordWith("region", ""));

            assertThat(result).isInstanceOf(ValidationResult.Valid.class);
            assertThat(((ValidationResult.Valid) result).order().region()).isEqualTo(Region.NZ);
        }

        @Test
        @DisplayName("region is matched case-insensitively")
        void regionIsCaseInsensitive() {
            assertThat(validator.validate(Feeds.recordWith("region", "nz")))
                    .isInstanceOf(ValidationResult.Valid.class);
        }
    }

    @Nested
    @DisplayName("line items")
    class LineItems {

        @ParameterizedTest(name = "{0} is rejected against {1}")
        @CsvSource({
                "'SKU-001:0:EACH',            lineItems[0].quantity",
                "'SKU-001:-2:EACH',           lineItems[0].quantity",
                "'SKU-001:two:EACH',          lineItems[0].quantity",
                "'SKU-001:5:BOXES',           lineItems[0].unitOfMeasure",
                "'SKU-001:5:EACH:heavy',      lineItems[0].weightKg",
                "'SKU-001:5:EACH:0',          lineItems[0].weightKg",
                "':5:EACH',                   lineItems[0].sku",
                "'SKU-001:5',                 lineItems[0]",
                "'SKU-001:5:EACH:1:extra',    lineItems[0]"
        })
        void badLineItemIsRejectedAgainstItsOwnField(String packed, String expectedField) {
            ValidationResult result = validator.validate(Feeds.recordWith("lineItems", packed));

            assertThat(fieldsOf(result)).contains(expectedField);
        }

        @Test
        @DisplayName("the second item's errors are reported against index 1, not index 0")
        void errorsAreIndexedPerItem() {
            ValidationResult result = validator.validate(
                    Feeds.recordWith("lineItems", "SKU-001:5:EACH|SKU-002:0:EACH"));

            assertThat(fieldsOf(result)).contains("lineItems[1].quantity")
                    .doesNotContain("lineItems[0].quantity");
        }

        @Test
        @DisplayName("a syntax error does not also produce a misleading 'at least one line item'")
        void syntaxErrorDoesNotAlsoReportEmptiness() {
            ValidationResult result = validator.validate(Feeds.recordWith("lineItems", "SKU-001:5"));

            assertThat(rulesOf(result)).noneMatch(rule -> rule.contains("at least one line item"));
        }

        @Test
        @DisplayName("an empty lineItems column does report 'at least one line item'")
        void emptyLineItemsReportsEmptiness() {
            ValidationResult result = validator.validate(Feeds.recordWith("lineItems", ""));

            assertThat(rulesOf(result)).anyMatch(rule -> rule.contains("at least one line item"));
        }

        @Test
        @DisplayName("the same SKU twice is rejected rather than silently merged")
        void duplicateSkuIsRejected() {
            ValidationResult result = validator.validate(
                    Feeds.recordWith("lineItems", "SKU-001:5:EACH|SKU-001:2:EACH"));

            assertThat(fieldsOf(result)).contains("lineItems[1].sku");
        }

        @Test
        @DisplayName("weightKg is optional")
        void weightIsOptional() {
            assertThat(validator.validate(Feeds.recordWith("lineItems", "SKU-001:5:EACH")))
                    .isInstanceOf(ValidationResult.Valid.class);
        }
    }

    @Nested
    @DisplayName("business rules")
    class BusinessRules {

        @Test
        @DisplayName("a non-existent country code is rejected")
        void unknownCountryIsRejected() {
            assertThat(fieldsOf(validator.validate(Feeds.recordWith("country", "ZZ"))))
                    .contains("country");
        }

        @Test
        @DisplayName("alpha-3 is rejected rather than quietly converted")
        void alpha3CountryIsRejected() {
            assertThat(fieldsOf(validator.validate(Feeds.recordWith("country", "NZL"))))
                    .contains("country");
        }

        @ParameterizedTest(name = "{0} postal code {1} -> valid={2}")
        @CsvSource({
                "NZ, 1010,       true",
                "NZ, 101,        false",
                "US, 10010,      true",
                "US, 10010-1234, true",
                "US, 1001,       false",
                "GB, SW1A 1AA,   true",
                "GB, 90210,      false",
                "NL, 1012 AB,    true",
                "JP, 100-0001,   true"
        })
        void postalCodeIsCheckedAgainstItsCountry(String country, String postalCode, boolean valid) {
            ValidationResult result = validator.validate(Feeds.recordWith(2,
                    Map.of("country", country, "postalCode", postalCode)));

            if (valid) {
                assertThat(fieldsOf(result)).doesNotContain("postalCode");
            } else {
                assertThat(fieldsOf(result)).contains("postalCode");
            }
        }

        @Test
        @DisplayName("no postal format is invented for a country we have no published rule for")
        void unknownCountryFormatIsNotInvented() {
            ValidationResult result = validator.validate(Feeds.recordWith(2,
                    Map.of("country", "BR", "postalCode", "anything-goes")));

            assertThat(fieldsOf(result)).doesNotContain("postalCode");
        }

        @Test
        @DisplayName("a year typo far in the future is caught")
        void farFutureDateIsRejected() {
            ValidationResult result = validator.validate(Feeds.recordWith("requiredDate", "2206-09-30"));

            FieldError error = onlyErrorFor(result, "requiredDate");
            assertThat(error.rule()).contains("365 days in the future");
        }

        @Test
        @DisplayName("the boundary day itself is accepted")
        void exactlyMaxFutureDaysIsAccepted() {
            String boundary = LocalDate.now(FIXED).plusDays(365).toString();

            assertThat(validator.validate(Feeds.recordWith("requiredDate", boundary)))
                    .isInstanceOf(ValidationResult.Valid.class);
        }

        @Test
        @DisplayName("a past date is accepted — back-dating a replayed feed is legitimate")
        void pastDateIsAccepted() {
            assertThat(validator.validate(Feeds.recordWith("requiredDate", "2020-01-01")))
                    .isInstanceOf(ValidationResult.Valid.class);
        }
    }

    @Test
    @DisplayName("all of a row's problems are reported in one pass, not one at a time")
    void reportsEveryProblemAtOnce() {
        ValidationResult result = validator.validate(Feeds.recordWith(7, Map.of(
                "orderReference", "",
                "country", "ZZ",
                "orderType", "SIDEWAYS",
                "lineItems", "SKU-001:0:EACH")));

        assertThat(fieldsOf(result))
                .contains("orderReference", "country", "orderType", "lineItems[0].quantity");
    }

    @Test
    @DisplayName("the reference is carried on the failure so the row can be found again")
    void invalidResultKeepsTheReference() {
        ValidationResult result = validator.validate(Feeds.recordWith("country", "ZZ"));

        assertThat(result.reference()).isEqualTo("ORD-10001");
    }

    @Test
    @DisplayName("a row with no reference at all still reports something findable")
    void missingReferenceIsLabelled() {
        ValidationResult result = validator.validate(Feeds.recordWith("orderReference", ""));

        assertThat(result.reference()).isEqualTo("(unknown)");
    }

    @Test
    @DisplayName("every rule message is plain English, not a regex or a class name")
    void everyMessageIsReadable() {
        ValidationResult result = validator.validate(Feeds.recordWith(3, Map.of(
                "country", "ZZ", "postalCode", "999", "requiredDate", "2206-01-01",
                "lineItems", "SKU-001:0:BOXES")));

        assertThat(rulesOf(result)).isNotEmpty().allSatisfy(rule -> assertThat(rule)
                .doesNotContain("ConstraintViolation")
                .doesNotContain("javax.")
                .doesNotContain("jakarta.")
                .doesNotContain("^")
                .containsPattern("[a-z]{3,} [a-z]{2,}"));
    }

    /**
     * Fields with errors — empty when the record was valid, so a test can assert the absence of
     * an error without first having to know whether anything else failed.
     */
    private static List<String> fieldsOf(ValidationResult result) {
        return errorsOf(result).stream().map(FieldError::field).toList();
    }

    private static List<String> rulesOf(ValidationResult result) {
        return errorsOf(result).stream().map(FieldError::rule).toList();
    }

    private static List<FieldError> errorsOf(ValidationResult result) {
        return result instanceof ValidationResult.Invalid invalid ? invalid.errors() : List.of();
    }

    private static List<FieldError> errorsFor(ValidationResult result, String field) {
        return errorsOf(result).stream().filter(e -> e.field().equals(field)).toList();
    }

    private static FieldError onlyErrorFor(ValidationResult result, String field) {
        List<FieldError> errors = errorsFor(result, field);
        assertThat(errors).hasSize(1);
        return errors.get(0);
    }
}
