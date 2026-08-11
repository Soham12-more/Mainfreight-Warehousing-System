package com.mfclient.warehousing.mapping;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfclient.warehousing.domain.LineItem;
import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.domain.OrderType;
import com.mfclient.warehousing.domain.Region;
import com.mfclient.warehousing.domain.UnitOfMeasure;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderLine;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderRequest;
import com.mfclient.warehousing.support.Feeds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Field-by-field against the checked-in OpenAPI spec.
 *
 * <p>No mocks and no I/O — the mapper has no dependencies, which is the whole reason a mapping
 * mistake should be caught here in milliseconds rather than by an end-to-end run.
 */
class DefaultOrderMapperTest {

    private final OrderMapper mapper = new DefaultOrderMapper();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    @DisplayName("every feed field lands on the API field the spec names")
    void mapsEveryFieldToTheContract() {
        WarehousingOrderRequest request = mapper.toRequest(Feeds.validOrder());

        assertThat(request.orderReference()).isEqualTo("ORD-10001");
        assertThat(request.customerOrderReference()).isEqualTo("PO-55501");
        assertThat(request.warehouse().code()).isEqualTo("1041");
        assertThat(request.customer().code()).isEqualTo("ACME");
        assertThat(request.requiredDate()).isEqualTo("2026-09-30");
        assertThat(request.orderType()).isEqualTo("OUTBOUND");

        // The renames that matter: city -> place, postalCode -> postCode, consignee* -> receiver.*
        assertThat(request.receiver().code()).isEqualTo("CONS-1");
        assertThat(request.receiver().name()).isEqualTo("Kiwi Retail Ltd");
        assertThat(request.receiver().address1()).isEqualTo("12 Victoria Street");
        assertThat(request.receiver().place()).isEqualTo("Auckland");
        assertThat(request.receiver().postCode()).isEqualTo("1010");
        assertThat(request.receiver().country()).isEqualTo("NZ");
    }

    @Test
    @DisplayName("line items become orderLines: sku -> product.code, quantity -> units, uom -> packType")
    void mapsLineItems() {
        WarehousingOrderRequest request = mapper.toRequest(Feeds.validOrder());

        assertThat(request.orderLines()).hasSize(2);
        WarehousingOrderLine first = request.orderLines().get(0);
        assertThat(first.lineNo()).isEqualTo(1);
        assertThat(first.product().code()).isEqualTo("SKU-001");
        assertThat(first.units()).isEqualByComparingTo(BigDecimal.valueOf(5));
        assertThat(first.packType()).isEqualTo("CARTON");
        assertThat(first.weight()).isEqualByComparingTo(new BigDecimal("12.5"));

        assertThat(request.orderLines().get(1).weight()).isNull();
    }

    @Test
    @DisplayName("requiredDate is serialised as yyyy-MM-dd, which is what the portal asks for")
    void datesAreIsoLocalDate() throws Exception {
        Order order = order(LocalDate.of(2027, 1, 5));

        String body = json.writeValueAsString(mapper.toRequest(order));

        assertThat(json.readTree(body).path("requiredDate").asText()).isEqualTo("2027-01-05");
    }

    @Test
    @DisplayName("absent optional fields are omitted from the JSON, not sent as null")
    void omitsAbsentOptionalFields() throws Exception {
        Order order = new Order("ORD-2", "", LocalDate.of(2026, 9, 1), OrderType.INBOUND,
                "1041", "ACME", Region.AU, "C1", "Consignee", "1 Main St", "Sydney", "", "2000", "AU",
                List.of(new LineItem(1, "SKU-9", 1, UnitOfMeasure.EACH, null)));

        String body = json.writeValueAsString(mapper.toRequest(order));

        assertThat(body).doesNotContain("customerOrderReference")
                .doesNotContain("\"state\"")
                .doesNotContain("\"weight\"")
                .doesNotContain("null");
    }

    @Test
    @DisplayName("the serialised body matches the shape the portal publishes")
    void producesTheDocumentedBodyShape() throws Exception {
        String body = json.writeValueAsString(mapper.toRequest(Feeds.validOrder()));
        var root = json.readTree(body);

        assertThat(root.path("warehouse").path("code").asText()).isEqualTo("1041");
        assertThat(root.path("customer").path("code").asText()).isEqualTo("ACME");
        assertThat(root.path("receiver").path("postCode").asText()).isEqualTo("1010");
        assertThat(root.path("orderLines").isArray()).isTrue();
        assertThat(root.path("orderLines").get(0).path("product").path("code").asText())
                .isEqualTo("SKU-001");
        assertThat(root.path("orderLines").get(0).path("units").asInt()).isEqualTo(5);
        // Fields the feed schema does not carry must not appear invented in the request.
        assertThat(root.has("sender")).isFalse();
        assertThat(root.has("externalReferences")).isFalse();
    }

    @Test
    @DisplayName("mapping is a pure function — same input, same output, no state carried between calls")
    void isPure() {
        Order order = Feeds.validOrder();

        assertThat(mapper.toRequest(order)).isEqualTo(mapper.toRequest(order));
    }

    private static Order order(LocalDate requiredDate) {
        Order valid = Feeds.validOrder();
        return new Order(valid.orderReference(), valid.customerOrderReference(), requiredDate,
                valid.orderType(), valid.warehouseCode(), valid.customerCode(), valid.region(),
                valid.consigneeCode(), valid.consigneeName(), valid.addressLine1(), valid.city(),
                valid.state(), valid.postalCode(), valid.country(), valid.lineItems());
    }
}
