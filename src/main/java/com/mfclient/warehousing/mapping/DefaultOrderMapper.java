package com.mfclient.warehousing.mapping;

import com.mfclient.warehousing.domain.LineItem;
import com.mfclient.warehousing.domain.Order;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderLine;
import com.mfclient.warehousing.mapping.dto.WarehousingOrderRequest;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * The single place where our vocabulary becomes Mainfreight's.
 *
 * <p>The whole translation, so it can be read in one sitting and diffed against the spec:
 *
 * <pre>
 * feed / domain            Warehousing API 1.1
 * ---------------------    -------------------------
 * orderReference       ->  orderReference
 * customerOrderRef.    ->  customerOrderReference
 * warehouseCode        ->  warehouse.code
 * customerCode         ->  customer.code
 * consigneeCode        ->  receiver.code
 * consigneeName        ->  receiver.name
 * addressLine1         ->  receiver.address1
 * city                 ->  receiver.place
 * state                ->  receiver.state
 * postalCode           ->  receiver.postCode
 * country              ->  receiver.country
 * requiredDate         ->  requiredDate            (yyyy-MM-dd)
 * orderType            ->  orderType               (free text on their side)
 * lineItems[i].sku     ->  orderLines[i].product.code
 * lineItems[i].quantity->  orderLines[i].units     (int widened to decimal)
 * lineItems[i].uom     ->  orderLines[i].packType
 * lineItems[i].weightKg->  orderLines[i].weight
 * </pre>
 *
 * <p>Optional fields that are absent are left null so Jackson omits them entirely.
 */
@Component
public class DefaultOrderMapper implements OrderMapper {

    @Override
    public WarehousingOrderRequest toRequest(Order order) {
        return new WarehousingOrderRequest(
                order.orderReference(),
                blankToNull(order.customerOrderReference()),
                new WarehousingOrderRequest.CodeRef(order.warehouseCode()),
                new WarehousingOrderRequest.CodeRef(order.customerCode()),
                new WarehousingOrderRequest.Party(
                        order.consigneeCode(),
                        order.consigneeName(),
                        order.addressLine1(),
                        order.city(),
                        blankToNull(order.state()),
                        order.postalCode(),
                        order.country()),
                // LocalDate.toString() is ISO-8601 yyyy-MM-dd, which is what the API asks for.
                order.requiredDate() == null ? null : order.requiredDate().toString(),
                order.orderType() == null ? null : order.orderType().name(),
                toLines(order.lineItems()));
    }

    private static List<WarehousingOrderLine> toLines(List<LineItem> items) {
        return items.stream().map(DefaultOrderMapper::toLine).toList();
    }

    private static WarehousingOrderLine toLine(LineItem item) {
        return new WarehousingOrderLine(
                item.lineNo(),
                BigDecimal.valueOf(item.quantity()),
                WarehousingOrderLine.Product.of(item.sku()),
                item.unitOfMeasure() == null ? null : item.unitOfMeasure().name(),
                item.weightKg());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
