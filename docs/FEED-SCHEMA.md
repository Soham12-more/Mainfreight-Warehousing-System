# Feed schema

The contract between whoever produces the order file and this client. If a file satisfies
everything below, every row will either be submitted or rejected for a reason this document
predicts — nothing will be silently dropped.

Two formats are supported. They carry the same fields and are indistinguishable to everything
downstream of the reader.

---

## CSV

One row is one order. A header row is required; column order does not matter.

### Columns

| Column | Required | Max | Rule | Rejected with |
|---|---|---|---|---|
| `orderReference` | yes | 50 | unique per customer. **This is the idempotency key** — reusing one means the second order is skipped, not submitted. No tabs or line breaks. | `orderReference must not be blank` |
| `customerOrderReference` | no | 50 | your own PO number, passed through unchanged | |
| `requiredDate` | yes | — | `yyyy-MM-dd`. No more than 365 days in the future. Past dates are fine. | `requiredDate must be a date in yyyy-MM-dd form, for example 2026-08-31` |
| `orderType` | yes | — | `INBOUND` or `OUTBOUND`, case-insensitive | `orderType must be one of INBOUND, OUTBOUND` |
| `warehouseCode` | yes | 20 | numeric; the Mainfreight warehouse the order belongs to | `warehouseCode must be a number` |
| `customerCode` | yes | 50 | supplied by Mainfreight | `customerCode must not be blank` |
| `region` | no | — | `NZ` `AU` `US` `EU` `UK` `AS`. Omitted means the configured default (`MF_REGION`). | `region must be one of NZ, AU, US, EU, UK, AS` |
| `consigneeCode` | yes | 50 | the receiver's account code | `consigneeCode must not be blank` |
| `consigneeName` | yes | 50 | | `consigneeName must not be blank` |
| `addressLine1` | yes | 50 | | `addressLine1 must not be blank` |
| `city` | yes | 50 | suburb or city | `city must not be blank` |
| `state` | no | 50 | expected for US, CA and AU addresses | |
| `postalCode` | yes | 50 | format checked per country, see below | `postalCode for NZ must be 4 digits, for example 1010` |
| `country` | yes | 2 | ISO 3166-1 **alpha-2**. Alpha-3 is rejected, not converted. | `country must be a valid 2-letter ISO 3166 country code, for example NZ, AU or US` |
| `lineItems` | yes | — | at least one item, see below | `an order must have at least one line item` |

> **`region` routes on the warehouse's location, not the customer's.** A customer in Auckland
> shipping out of a Sydney warehouse sends `AU`. Getting this wrong fails at the API, not here.

### Line items

Items are separated by `|`. Each item is `sku:quantity:unitOfMeasure`, optionally followed by
`:weightKg`.

```
SKU-001:5:CARTON:12.5|SKU-002:3:EACH
```

| Part | Required | Rule |
|---|---|---|
| `sku` | yes | ≤ 50 chars. Must not contain `:` or `\|`. Must not repeat within one order. |
| `quantity` | yes | whole number greater than 0 |
| `unitOfMeasure` | yes | `EACH`, `CARTON` or `PALLET` |
| `weightKg` | no | decimal greater than 0 if present |

Errors are reported per item and per field, so a problem on the second item reads
`lineItems[1].quantity` — indexes are 0-based.

A repeated SKU is rejected rather than merged. Merging would silently change what was ordered,
and if two lines of the same SKU were intended (two batches, two expiry dates) the merge would
be wrong as well as silent.

### Postal code formats

Checked for the countries Mainfreight's own region table covers:

| Country | Format |
|---|---|
| NZ, AU, BE | 4 digits |
| US | 5 digits, or ZIP+4 |
| CA | `A1A 1A1` |
| NL | 4 digits then 2 letters |
| GB | e.g. `SW1A 1AA` |
| DE | 5 digits |
| JP | 7 digits, `100-0001` |
| HK | may be empty |

Anywhere else passes. An unknown format is not evidence of a bad record, and rejecting one
would be this client inventing a rule the API never stated.

### Tolerances

The reader is forgiving about presentation and strict about content:

- header case, spacing and punctuation are ignored — `Order_Reference` works
- a UTF-8 byte order mark (what Excel writes) is stripped
- surrounding whitespace is trimmed
- a short row leaves fields empty and reports them per field, rather than failing the file
- quoted values containing commas are handled
- aliases accepted: `orderDate`/`deliveryDate` → `requiredDate`, `postCode`/`zip`/`zipCode` →
  `postalCode`, `address1` → `addressLine1`, `place`/`suburb` → `city`,
  `receiverCode`/`receiverName` → `consigneeCode`/`consigneeName`, `reference` →
  `orderReference`, `lines`/`items` → `lineItems`

### Example

```csv
orderReference,customerOrderReference,requiredDate,orderType,warehouseCode,customerCode,region,consigneeCode,consigneeName,addressLine1,city,state,postalCode,country,lineItems
ORD-10001,PO-55501,2026-09-30,OUTBOUND,1041,ACME,NZ,CONS-100,Kiwi Retail Ltd,12 Victoria Street,Auckland,,1010,NZ,SKU-001:5:CARTON:12.5|SKU-002:3:EACH
```

See [`data/in/orders-sample.csv`](../data/in/orders-sample.csv) for a clean feed and
[`data/in/orders-mixed.csv`](../data/in/orders-mixed.csv) for one with a deliberate mistake of
every kind.

---

## JSON

Either a top-level array of orders, or an object with an `orders` array. Same field names;
`lineItems` is a real array of objects with `sku`, `quantity`, `unitOfMeasure` and optional
`weightKg`.

```json
[
  {
    "orderReference": "ORD-30001",
    "requiredDate": "2026-10-12",
    "orderType": "OUTBOUND",
    "warehouseCode": "1041",
    "customerCode": "ACME",
    "region": "NZ",
    "consigneeCode": "CONS-500",
    "consigneeName": "JSON Feed Ltd",
    "addressLine1": "1 Format Street",
    "city": "Wellington",
    "postalCode": "6011",
    "country": "NZ",
    "lineItems": [
      { "sku": "SKU-101", "quantity": 4, "unitOfMeasure": "CARTON", "weightKg": 8.4 }
    ]
  }
]
```

Numbers may be written as JSON numbers or as strings; both are accepted.

---

## How the feed maps to the API

This is the whole translation, and the only place it happens is
[`DefaultOrderMapper`](../src/main/java/com/mfclient/warehousing/mapping/DefaultOrderMapper.java).

| feed | Warehousing API 1.1 |
|---|---|
| `orderReference` | `orderReference` |
| `customerOrderReference` | `customerOrderReference` |
| `warehouseCode` | `warehouse.code` |
| `customerCode` | `customer.code` |
| `consigneeCode` | `receiver.code` |
| `consigneeName` | `receiver.name` |
| `addressLine1` | `receiver.address1` |
| `city` | `receiver.place` |
| `state` | `receiver.state` |
| `postalCode` | `receiver.postCode` |
| `country` | `receiver.country` |
| `requiredDate` | `requiredDate` |
| `orderType` | `orderType` |
| `lineItems[i].sku` | `orderLines[i].product.code` |
| `lineItems[i].quantity` | `orderLines[i].units` |
| `lineItems[i].unitOfMeasure` | `orderLines[i].packType` |
| `lineItems[i].weightKg` | `orderLines[i].weight` |

The feed uses names a customer recognises; the API uses Mainfreight's. Keeping the two apart is
why the mapper exists: when their contract moves, one pure function changes and nothing else
does.

`consigneeCode` has no equivalent in the original proposal's field list. It is here because the
published contract makes `receiver.code` required — a Day 1 finding from reading the real docs
rather than a guess.
