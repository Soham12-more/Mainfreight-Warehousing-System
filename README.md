# Mainfreight Warehousing API — Reference Client

A Spring Boot 3 / Java 21 client that reads an order feed, validates it, maps it to the
Mainfreight Warehousing API 1.1 contract, submits it resiliently, and **accounts for every
single record**.

Built against Mainfreight's *published* contract — the request body, the mandatory `region`
parameter, the `Authorization: Secret <key>` scheme and the documented response codes are all
transcribed from the developer portal into [`api/warehousing-order-1.1.openapi.yaml`](api/warehousing-order-1.1.openapi.yaml),
with the source URL beside every claim. Until a sandbox key exists it runs against a WireMock
stub of that same contract, so the build was never blocked waiting on access.

---

## Quick start

```bash
docker compose up --build
```

That starts WireMock with the stubs in `wiremock/mappings`, processes every feed in `data/in`,
and writes four reports per run to `data/out`. Nothing else is needed.

Without Docker:

```bash
./mvnw package
java -jar target/warehousing-client.jar --feed=data/in/orders-sample.csv
```

---

## The one decision that shapes everything

A record can fail for two fundamentally different reasons, and they demand opposite responses.

|                  | The **record** is wrong                          | The **system** is unavailable            |
|------------------|--------------------------------------------------|------------------------------------------|
| Example          | missing `warehouseCode`, `quantity` = 0, API 400  | connect timeout, API 503, breaker open   |
| Retrying         | pointless — it will fail identically forever      | correct — the next attempt may succeed   |
| Correct action   | reject, report the exact field, move on           | retry with backoff, then defer           |
| Who fixes it     | the feed's author                                 | time, or an ops team                     |

Conflating these is the classic integration bug: retrying a 400 twelve times, or dead-lettering
a record that would have worked two seconds later. The exception hierarchy, the retry predicate
and the outcome model all exist to keep that line sharp.

It becomes executable in exactly one place — [`ResilienceConfig.RETRYABLE`](src/main/java/com/mfclient/warehousing/config/ResilienceConfig.java):

```java
throwable -> throwable instanceof SystemException system && system.retryable()
```

Both the retry policy and the circuit breaker consult that single predicate, and
[`RetryPredicateTest`](src/test/java/com/mfclient/warehousing/config/RetryPredicateTest.java)
tests it directly rather than inferring it from an end-to-end run.

**Two rules follow, and nothing violates them:**

- Nothing under `RecordException` is ever retried. A 400 repeated is still a 400.
- Nothing under `SystemException` is ever written to the rejects report. The record wasn't
  wrong; the world was. It goes to deferred, which is re-runnable input.

### Where a 4xx is *not* a bad record

The naive rule "4xx means the record is wrong" is wrong twice, and both cases are handled:

| Status | Treated as | Why |
|---|---|---|
| `401` / `403` | **System** — abort the batch, defer everything | Our key is wrong. Marking 400 good records "rejected — bad data" would send a feed author hunting for a problem that does not exist. |
| `429` | **System** — back off and retry | A rate limit is a statement about traffic, not about the record. |
| `400` `404` `409` `422` | Record — reject, never retry | The API genuinely disagreed with the data. |

---

## Pipeline

```
                    ┌─────────────┐
   feed.csv ───────▶│ FeedReader  │  RawRecord(lineNumber, fields)
                    └──────┬──────┘
                           ▼
                    ┌─────────────┐   Invalid
                    │  Validator  ├──────────────▶ Rejected(VALIDATION)
                    └──────┬──────┘                 never touches network
                           │ Valid → Order
                           ▼
                    ┌─────────────┐   seen before
                    │ Idempotency ├──────────────▶ Accepted(ALREADY_PROCESSED)
                    └──────┬──────┘                 no duplicate submitted
                           │ new
                           ▼
                    ┌─────────────┐
                    │   Mapper    │  WarehousingOrderRequest
                    └──────┬──────┘
                           ▼
                    ┌─────────────┐
                    │  ApiClient  │  POST /warehousing/1.1/Customers/Order?region=...
                    │ (R4j wrap)  │
                    └──────┬──────┘
        ┌──────────────────┼──────────────────┬─────────────────┐
        ▼                  ▼                  ▼                 ▼
      2xx           400/404/409/422     5xx / 429 / timeout  breaker OPEN
        │                  │                  │                 │
        ▼                  ▼            retry ×3 backoff        ▼
    Accepted     Rejected(API_BUSINESS)       │           pause batch,
    + mark                              still failing     resume on
    idempotent                                ▼           half-open
                                          Deferred
```

The idempotency check sits **before** the mapper: mapping a record you are about to skip is
wasted work, and the check must happen before anything that could partially mutate state.

Each package is one stage, each stage is an interface with one production implementation, and
nothing depends on a stage downstream of it. `ingest` does not know the API exists; `client`
does not know CSV exists. That is what makes the WireMock test possible and what made the JSON
reader ~90 lines rather than a refactor.

---

## Feed schema

One CSV row is one order. Full detail in [`docs/FEED-SCHEMA.md`](docs/FEED-SCHEMA.md).

| Column | Required | Rule |
|---|---|---|
| `orderReference` | yes | unique per customer; the idempotency key; ≤ 50 chars |
| `customerOrderReference` | no | your own PO number; ≤ 50 chars |
| `requiredDate` | yes | `yyyy-MM-dd`, no more than 365 days ahead |
| `orderType` | yes | `INBOUND` or `OUTBOUND` |
| `warehouseCode` | yes | numeric |
| `customerCode` | yes | supplied by Mainfreight |
| `region` | no | `NZ` `AU` `US` `EU` `UK` `AS`; defaults to `MF_REGION` |
| `consigneeCode` | yes | the API requires `receiver.code` |
| `consigneeName`, `addressLine1`, `city`, `postalCode`, `country` | yes | `country` is ISO 3166 alpha-2; `postalCode` is checked per country |
| `state` | no | expected for US/CA/AU addresses |
| `lineItems` | yes | `sku:quantity:unitOfMeasure[:weightKg]`, items separated by `\|` |

```
lineItems
SKU-001:5:CARTON:12.5|SKU-002:3:EACH
```

Header names are matched case- and punctuation-insensitively, a UTF-8 BOM is tolerated, and a
few aliases are accepted (`orderDate` → `requiredDate`, `postCode`/`zip` → `postalCode`,
`address1` → `addressLine1`, `place`/`suburb` → `city`).

JSON feeds use the same field names with `lineItems` as a real array — see
[`data/in/orders-sample.json`](data/in/orders-sample.json).

**Why line items are packed into one column.** The alternative — one row per order line, grouped
by `orderReference` — is how some real feeds arrive, but it makes "one record in, one outcome
out" stop being true, and that invariant is the entire point of this client. Supporting the
grouped shape is a second `FeedReader`, not a change to this one.

---

## Reports

Four files per run in `data/out`, stamped with the run id:

```
accepted-<runid>.csv    lineNumber, orderReference, apiOrderId, submittedAt, source
rejected-<runid>.csv    lineNumber, orderReference, stage, field, rule, actualValue
deferred-<runid>.csv    lineNumber, orderReference, reason, attempts, lastTriedAt
summary-<runid>.txt     counts, duration, breaker events, the accounting check
```

All four are written even when empty: an empty `rejected` file is evidence that nothing was
rejected, while a missing one only raises the question of whether the step ran.

The rejects report is the one a non-engineer reads, so `field` and `rule` are separate columns
and `rule` is plain English. This is real output from `data/in/orders-mixed.csv`:

```csv
lineNumber,orderReference,stage,field,rule,actualValue
3,ORD-20002,VALIDATION,requiredDate,"requiredDate must be a date in yyyy-MM-dd form, for example 2026-08-31",30/09/2026
4,ORD-20003,VALIDATION,orderType,"orderType must be one of INBOUND, OUTBOUND",OUTBOND
5,ORD-20004,VALIDATION,lineItems[0].quantity,quantity must be greater than 0,0
6,ORD-20005,VALIDATION,lineItems,an order must have at least one line item,(empty)
7,ORD-20006,VALIDATION,country,"country must be a valid 2-letter ISO 3166 country code, for example NZ, AU or US",ZZ
8,ORD-20007,VALIDATION,postalCode,"postalCode for NZ must be 4 digits, for example 1010",99
9,ORD-20008,VALIDATION,requiredDate,requiredDate must be no more than 365 days in the future (on or before 2027-08-11),2206-09-30
10,ORD-20009,VALIDATION,lineItems[1].sku,sku must not appear on more than one line of the same order; combine the quantities into one line,SKU-007
11,ORD-20010,API_BUSINESS_RULE,(api response),LOG003.000: Party type 'warehouse' or party code for 'warehouse' is missing or invalid,HTTP 400
```

A feed author can fix their file from that alone. Note the last row: `stage` distinguishes a
record that never left this machine (`VALIDATION`) from one Mainfreight saw and refused
(`API_BUSINESS_RULE`). When someone asks "did we send this?", the report answers without
anyone reading a log.

**`deferred-*.csv` is re-runnable input.** Feed it back in once the outage clears; idempotency
guarantees no duplicates. That turns the dead-letter bucket from a graveyard into a recovery
workflow — see [`docs/RUNBOOK.md`](docs/RUNBOOK.md).

### The accounting invariant

```
accepted + rejected + deferred == records read
```

Printed by every run, asserted by every pipeline test. It is the machine-checkable form of
"no record is ever silently lost", and a run where it is false is a bug no matter how good the
other numbers look.

---

## Proof it works

All of the below is real output, reproduced by the commands in the runbook.

**A feed with nine deliberate mistakes:**

```
Records read  : 11
  accepted    : 2 (2 submitted, 0 already processed)
  rejected    : 9
  deferred    : 0
Accounting    : 2 + 9 + 0 = 11  == records read  OK
```

**The same feed again — a retry never creates a duplicate order:**

```
Records read  : 11
  accepted    : 2 (0 submitted, 2 already processed)
  rejected    : 9
  deferred    : 0
Accounting    : 2 + 9 + 0 = 11  == records read  OK
```

**An injected outage (WireMock returning 503 to everything):**

```
Records read  : 6
  accepted    : 0
  rejected    : 0        <- not one good record was blamed for the outage
  deferred    : 6
Accounting    : 0 + 0 + 6 = 6  == records read  OK

Breaker events:
  - State transition from CLOSED to OPEN
  - State transition from OPEN to HALF_OPEN
  - State transition from HALF_OPEN to OPEN
  ...
```

**The outage clears, the same feed is replayed:**

```
Records read  : 6
  accepted    : 6 (6 submitted, 0 already processed)
  rejected    : 0
  deferred    : 0
Accounting    : 6 + 0 + 0 = 6  == records read  OK
```

Zero data loss, clean pause, clean resume, no duplicates.

---

## The mock → real swap is two environment variables

```bash
MF_BASE_URL=https://api.mainfreight.com \
MF_API_KEY=<the issued key> \
java -jar target/warehousing-client.jar
```

Nothing else changes — not a line of code, not a rebuild, not a second config file. The same
test suite then runs against the real endpoint by pointing `MF_BASE_URL` at it.

| Variable | Default | Purpose |
|---|---|---|
| `MF_BASE_URL` | `http://localhost:8089` | API host; WireMock by default |
| `MF_API_KEY` | *(empty)* | sent as `Authorization: Secret <key>` |
| `MF_REGION` | `NZ` | default `region` for feeds that omit the column |
| `MF_INPUT_DIR` | `./data/in` | where feeds are found |
| `MF_OUTPUT_DIR` | `./data/out` | where reports are written |
| `MF_STATE_FILE` | `./data/state/processed.log` | the processed-order log |
| `MF_IDEMPOTENCY_HEADER` | *(empty)* | header to send `orderReference` in, if one is ever documented |

Every other knob (timeouts, retry, breaker, pause) is in
[`application.yml`](src/main/resources/application.yml) under `mfclient.*` and overridable on
the command line, e.g. `--mfclient.resilience.retry.max-attempts=5`.

---

## Tests

```bash
./mvnw test
```

**133 tests, all green**, on JDK 25 compiling to release 21.

| Layer | Tool | What it proves |
|---|---|---|
| Validation rules | JUnit 5, parameterised | every rule fires on the right input, names the right field, in plain English |
| Mapper | JUnit 5, no mocks | pure function; field-by-field against the OpenAPI spec |
| Retry predicate | JUnit 5 | 4xx never retried, 5xx always retried — the taxonomy made executable |
| API client | WireMock | header, `region` param, body shape, response parsing, every documented status |
| Resilience decorator | JUnit 5 | retry counts, breaker opens, breaker half-opens unaided, bad data cannot trip it |
| Idempotency store | JUnit 5 + temp dir | survives restart, append-only, tolerates a torn line |
| Feed readers | JUnit 5 + temp dir | CSV and JSON produce records the pipeline cannot tell apart |
| Orchestrator | fakes | every branch, and the accounting invariant on all of them |
| Whole pipeline | WireMock scenarios | outage → pause → recovery → resume, with zero loss |
| Wiring | `@SpringBootTest` | the container assembles what the hand-wired tests assume |

Coverage is not chased as a percentage. Every branch of the failure taxonomy has a named test,
and every outcome type has a test that produces it.

The resilience test is the one that carries the project, and WireMock's **scenario state
machine** is what makes it possible without `Thread.sleep` guesswork: the stub recovers after a
known number of failed calls, so the assertions are about what the pipeline did, not about
wall-clock timing.

---

## Deliberate decisions

Places where this differs from an obvious alternative, and why.

**Single-threaded.** Ordering is observable in the reports, the idempotency store stays trivially
correct without locking, and outage behaviour is deterministic and therefore testable. The path
to parallelism is partitioning by `orderReference` hash — a change to `BatchProcessor` and
nothing else. Not doing it yet is a decision, not an oversight.

**Retry decorates programmatically, not with `@Retry` annotations.** Annotations only fire
through a Spring proxy: they silently do nothing on a self-invocation and cannot be exercised by
a plain unit test. For the one behaviour this project exists to demonstrate, "silently does
nothing" is the wrong failure mode.

**A 5xx throws rather than returning a `Transient5xx` result.** Resilience4j's retry and breaker
both key off exceptions; modelling a 5xx as a return value would mean maintaining the same
taxonomy twice, in `retryOnResult` and `retryOnException`, where it could drift. The pleasant
side effect is that the breaker then counts exactly the right things — a feed full of bad data
cannot trip it and stall a batch that is working perfectly.

**No Resilience4j `TimeLimiter`.** A TimeLimiter interrupts a `CompletableFuture`; this client is
deliberately synchronous, so it would add a thread pool to enforce a deadline the socket already
enforces. The read timeout *is* the time limit.

**`automaticTransitionFromOpenToHalfOpenEnabled(true)`.** Without it the breaker only leaves OPEN
when a call is attempted — and a paused batch is not calling. It would wait forever for a
transition nothing was left to trigger. This is the single line that makes "resume on half-open"
actually happen.

**HTTP/1.1 pinned.** The JDK client otherwise probes for h2 on every new connection. The
Warehousing API is documented as a plain REST/1.1 service, so the probe buys nothing and adds a
negotiation that can fail on its own.

**The idempotency log is a file, not a database.** Two operations and one durability guarantee.
A file gives all three, is readable with `less` when someone asks "did we send ORD-10042?", and
adds no container to the compose file. It is the wrong answer the moment this goes
multi-instance — and that is the moment to change it.

**No `spring-boot-starter-web`.** This is a client; it never listens on a port.

---

## Known gaps

Stated here rather than left for a reader to discover. Each is a boundary of evidence, not a
bug.

| Gap | Cause | Fix when access exists |
|---|---|---|
| `warehouseCode` / `customerCode` validated for format, not membership | no published list of valid codes | inject a code registry; one new `OrderRule` |
| SKU existence not confirmed | no sandbox to query | a Stock On Hand lookup before submit |
| `packType` values (`EACH`/`CARTON`/`PALLET`) are ours | the portal lists the field but not its allowed values | confirm the vocabulary; one enum plus a mapper test |
| Contract transcribed from public docs, not exercised against a live endpoint | no sandbox key | re-point `MF_BASE_URL`, run the same suite |
| No idempotency header sent | the portal documents none | set `MF_IDEMPOTENCY_HEADER`; the client already sends `orderReference` in it |
| Postal formats known for 10 countries | no published rule for the rest | anywhere else passes rather than inventing a rule the API never stated |
| Order Update and Delete not implemented | scope | same body, same client; the `id` from the accepted report is their handle |
| Single-threaded | deliberate | partition by `orderReference` hash |

---

## Layout

```
api/                     the checked-in OpenAPI spec, with its source URLs
data/in/                 sample feeds (clean CSV, deliberately broken CSV, JSON)
data/out/                reports land here
data/state/              the processed-order log
docs/                    feed schema and runbook
wiremock/mappings/       stubs transcribed from the portal
src/main/java/com/mfclient/warehousing/
  ├── config/            properties, RestClient, resilience policy
  ├── ingest/            FeedReader seam, CSV and JSON readers
  ├── domain/            the validated order, in our vocabulary
  ├── validation/        three-pass validator and the business rules
  ├── mapping/           our vocabulary → Mainfreight's, and the API DTOs
  ├── client/            the only code that touches the network
  ├── idempotency/       the processed-order log
  ├── outcome/           the sealed outcome model and the report writer
  ├── pipeline/          the orchestrator and the CLI runner
  └── error/             the exception hierarchy
```

The root package is `com.mfclient.warehousing`, deliberately **not** `com.mainfreight.*` — this
repo does not own that namespace.
