# Warehousing API Reference Client — Architecture

A Spring Boot 3 / Java 21 client that reads an order feed, validates it, maps it to the Mainfreight Warehousing API contract, submits it resiliently, and accounts for every single record.

**Design goal, stated once:** *no record is ever silently lost.* Every record that enters the pipeline exits into exactly one of three buckets — accepted, rejected, or deferred. Most of the decisions below follow from that one commitment.

---

## 1. The one decision that shapes everything

A record can fail for two fundamentally different reasons, and they demand opposite responses:

| | The **record** is wrong | The **system** is unavailable |
|---|---|---|
| Example | missing `warehouseCode`, `quantity` = 0, API returns 400 | connect timeout, API returns 503, breaker open |
| Retrying | pointless — it will fail identically forever | correct — the next attempt may succeed |
| Correct action | reject, report the exact field, move on | retry with backoff, then defer; pause the batch if sustained |
| Who fixes it | the feed's author | time, or an ops team |

Conflating these is the classic integration bug: retrying a 400 twelve times, or dead-lettering a record that would have worked two seconds later. The entire exception hierarchy, the retry predicate, and the outcome model exist to keep this line sharp.

---

## 2. Package structure

Root package: `com.mfclient.warehousing`

> Deliberately **not** `com.mainfreight.*` — don't squat on their namespace in a repo they don't own. Rename later if the team adopts it.

```
com.mfclient.warehousing
├── MfClientApplication.java           Spring Boot entrypoint
│
├── config/
│   ├── ClientProperties.java          @ConfigurationProperties — endpoint, region, key, paths
│   ├── RestClientConfig.java          RestClient bean, TLS, timeouts, auth header
│   └── ResilienceConfig.java          Resilience4j beans + retry predicate
│
├── ingest/
│   ├── FeedReader.java                interface — the pluggability seam
│   ├── CsvFeedReader.java             Apache Commons CSV
│   ├── JsonFeedReader.java            Jackson (Day 8)
│   └── RawRecord.java                 record(long lineNumber, Map<String,String> fields)
│
├── domain/
│   ├── Order.java                     validated domain object
│   ├── LineItem.java
│   ├── OrderType.java                 enum INBOUND, OUTBOUND
│   ├── UnitOfMeasure.java             enum EACH, CARTON, PALLET
│   └── Region.java                    enum — API routing parameter
│
├── validation/
│   ├── OrderValidator.java            orchestrates bean validation + custom rules
│   ├── ValidationResult.java          sealed — Valid | Invalid(List<FieldError>)
│   ├── FieldError.java                record(String field, String rule, String actual)
│   └── rules/
│       ├── Iso3166CountryRule.java
│       ├── PostalCodeRule.java
│       ├── FutureDateRule.java
│       └── LineItemRule.java
│
├── mapping/
│   ├── OrderMapper.java               domain Order → API request DTO
│   └── dto/
│       ├── WarehousingOrderRequest.java
│       ├── WarehousingOrderLine.java
│       └── WarehousingOrderResponse.java
│
├── client/
│   ├── WarehousingApiClient.java      interface
│   ├── RestWarehousingApiClient.java  RestClient impl, wrapped in Resilience4j
│   └── SubmissionResult.java          sealed — Submitted | Rejected4xx | Transient5xx
│
├── idempotency/
│   ├── IdempotencyStore.java          interface
│   └── FileIdempotencyStore.java      append-only log, survives restart
│
├── outcome/
│   ├── RecordOutcome.java             sealed — Accepted | Rejected | Deferred
│   ├── OutcomeSink.java               interface
│   └── CsvOutcomeSink.java            writes the three reports
│
├── pipeline/
│   ├── BatchProcessor.java            the orchestrator — the only stateful class
│   └── BatchSummary.java              counts, duration, breaker events
│
└── error/
    ├── ClientException.java
    ├── RecordException.java           + Malformed, BusinessRuleRejected
    └── SystemException.java           + TransientApi, CircuitOpen
```

**Why this shape:** each package is one pipeline stage, each stage is an interface with one production implementation, and nothing depends on a stage downstream of it. `ingest` doesn't know the API exists. `client` doesn't know CSV exists. That's what makes the WireMock test possible and the JSON reader a two-hour job instead of a refactor.

---

## 3. Exception hierarchy

```
ClientException (RuntimeException)
│
├── RecordException                 the RECORD is at fault — never retry
│   ├── MalformedRecordException    failed pre-flight validation; never sent to the API
│   └── BusinessRuleRejectedException   API returned 4xx; the API disagreed with the data
│
└── SystemException                 the SYSTEM is at fault — retry is meaningful
    ├── TransientApiException       5xx, read timeout, connect failure
    └── CircuitOpenException        breaker is open; do not even attempt
```

Two hard rules, enforced in the retry predicate and testable in isolation:

- **Nothing under `RecordException` is ever retried.** A 400 repeated is still a 400.
- **Nothing under `SystemException` is ever written to the rejects report.** The record wasn't wrong; the world was. It goes to deferred.

```java
// config/ResilienceConfig.java
RetryConfig.custom()
    .maxAttempts(3)
    .intervalFunction(IntervalFunction.ofExponentialBackoff(
        Duration.ofMillis(500), 2.0))
    .retryOnException(t -> t instanceof SystemException
                        && !(t instanceof CircuitOpenException))
    .build();
```

That predicate is the single line where the whole §1 taxonomy becomes executable. Test it directly.

---

## 4. Outcome model

Java 21 sealed interfaces make exhaustiveness a compile-time property — if you add a fourth outcome, every `switch` stops compiling until you handle it. That is exactly the guarantee "no silent drops" needs.

```java
public sealed interface RecordOutcome
    permits Accepted, Rejected, Deferred {

    long lineNumber();
    String orderReference();

    record Accepted(long lineNumber, String orderReference,
                    String apiOrderId, Instant at)
        implements RecordOutcome {}

    record Rejected(long lineNumber, String orderReference,
                    RejectStage stage, List<FieldError> errors)
        implements RecordOutcome {}

    record Deferred(long lineNumber, String orderReference,
                    String reason, int attempts, Instant lastTried)
        implements RecordOutcome {}
}

public enum RejectStage { VALIDATION, API_BUSINESS_RULE }
```

`RejectStage` matters: a record rejected at `VALIDATION` never touched the network, a record rejected at `API_BUSINESS_RULE` did. When someone asks "did we send this to Mainfreight?", the report answers without you reading logs.

**Invariant to assert in tests:** `accepted.size() + rejected.size() + deferred.size() == recordsRead`. Assert it after every single pipeline test. It is the machine-checkable form of the whole design goal.

---

## 5. Interfaces — the contracts between stages

```java
// ingest — knows nothing about validation or the API
public interface FeedReader {
    boolean supports(Path file);
    Stream<RawRecord> read(Path file) throws FeedReadException;
}

// validation — raw strings in, domain object or field errors out
public interface OrderValidator {
    ValidationResult validate(RawRecord record);
}

// mapping — pure function, no I/O, trivially testable
public interface OrderMapper {
    WarehousingOrderRequest toRequest(Order order);
}

// client — the only class that touches the network
public interface WarehousingApiClient {
    SubmissionResult submit(WarehousingOrderRequest request,
                            Region region,
                            String idempotencyKey);
}

// idempotency — survives restart
public interface IdempotencyStore {
    boolean alreadyProcessed(String orderReference);
    void markProcessed(String orderReference, String apiOrderId);
}

// outcome — the only class that writes reports
public interface OutcomeSink {
    void record(RecordOutcome outcome);
    BatchSummary finish();
}
```

Every one of these is mockable, and `OrderMapper` has no dependencies at all — so mapping bugs get caught by fast unit tests rather than end-to-end runs.

---

## 6. Data flow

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
                    │ Idempotency ├──────────────▶ Accepted(cached)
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
                           │
        ┌──────────────────┼──────────────────┬─────────────────┐
        ▼                  ▼                  ▼                 ▼
      2xx                4xx           5xx / timeout      breaker OPEN
        │                  │                  │                 │
        ▼                  ▼            retry ×3 backoff        ▼
    Accepted     Rejected(API_BUSINESS)       │           pause batch,
    + mark                              still failing     resume on
    idempotent                                ▼           half-open
                                          Deferred
```

Note the idempotency check sits **before** the mapper, not after. Mapping a record you're about to skip is wasted work, and more importantly the check must happen before anything that could partially mutate state.

---

## 7. The orchestrator

`BatchProcessor` is the only class holding mutable state, which keeps concurrency reasoning in one file.

```java
public BatchSummary process(Path feed) {
    var reader = readerFor(feed);
    try (var records = reader.read(feed)) {
        for (var raw : records.toList()) {
            processOne(raw);          // never throws — always produces an outcome
        }
    }
    return sink.finish();
}

private void processOne(RawRecord raw) {
    try {
        var result = validator.validate(raw);
        if (result instanceof ValidationResult.Invalid inv) {
            sink.record(new Rejected(raw.lineNumber(), inv.reference(),
                                     VALIDATION, inv.errors()));
            return;
        }
        var order = ((ValidationResult.Valid) result).order();

        if (idempotency.alreadyProcessed(order.orderReference())) {
            sink.record(Accepted.cached(order));
            return;
        }

        var submission = apiClient.submit(mapper.toRequest(order),
                                          order.region(),
                                          order.orderReference());
        // ... switch on sealed SubmissionResult, record outcome, mark idempotent
    } catch (CircuitOpenException e) {
        pauseUntilHalfOpen();          // then the record is re-queued, not lost
    } catch (SystemException e) {
        sink.record(new Deferred(...));
    }
}
```

**Pause semantics on breaker-open.** When the breaker opens mid-batch, the current record has *not* been submitted and must not be counted as deferred yet. The processor blocks until the breaker transitions to half-open, then re-attempts the same record. Only if it exhausts retries after resuming does it become `Deferred`. Getting this wrong is the difference between "survived an outage with zero loss" and "dead-lettered 400 perfectly good records."

**Single-threaded, deliberately.** Ordering is observable in the reports, the idempotency store stays trivially correct, and outage behaviour is deterministic and therefore testable. Note it in the README as a conscious trade-off with a clear path to parallelism (partition by `orderReference` hash) rather than an oversight.

---

## 8. Configuration

```yaml
mfclient:
  api:
    base-url: ${MF_BASE_URL:http://localhost:8089}   # WireMock by default
    api-key: ${MF_API_KEY:}
    region: ${MF_REGION:NZ}
    connect-timeout: 3s
    read-timeout: 10s
  feed:
    input-dir: ./data/in
    output-dir: ./data/out
  idempotency:
    store-path: ./data/state/processed.log

resilience4j:
  retry.instances.warehousing:
    max-attempts: 3
    wait-duration: 500ms
    exponential-backoff-multiplier: 2
  circuitbreaker.instances.warehousing:
    sliding-window-size: 10
    failure-rate-threshold: 50
    wait-duration-in-open-state: 20s
    permitted-number-of-calls-in-half-open-state: 3
  timelimiter.instances.warehousing:
    timeout-duration: 10s
```

**The mock→real swap is one environment variable.** `MF_BASE_URL` plus `MF_API_KEY` and nothing else. Prove it in the README — that's the evidence that this would work against the real API despite never having touched it.

---

## 9. Test strategy

| Layer | Tool | What it proves |
|---|---|---|
| Validation rules | JUnit 5, parameterised | every rule fires on the right input, with the right field name in the error |
| Mapper | JUnit 5, no mocks | pure function; field-by-field against the OpenAPI spec |
| Retry predicate | JUnit 5 | 4xx never retried, 5xx always retried — §1 made executable |
| Api client | WireMock | header, `region` param, body shape, response parsing |
| Idempotency store | JUnit 5 + temp dir | survives restart; repeated reference detected |
| Pipeline | WireMock, stateful scenarios | outage, recovery, the accounting invariant |

The resilience test is the one that carries the project, and WireMock's **scenario state machine** is what makes it possible without `Thread.sleep` guesswork:

```java
stubFor(post(ORDER).inScenario("outage")
    .whenScenarioStateIs(STARTED)
    .willReturn(serverError())
    .willSetStateTo("FAILING"));

stubFor(post(ORDER).inScenario("outage")
    .whenScenarioStateIs("RECOVERED")
    .willReturn(created().withBody(okBody())));
```

Drive the transition explicitly, assert the breaker's state via the Resilience4j registry, and assert the accounting invariant at the end. Deterministic, fast, no sleeps.

**Coverage target:** don't chase a percentage. Target *behaviours* — every branch of the §1 taxonomy has a named test, and every outcome type has a test that produces it.

---

## 10. Reports

Three CSVs per run, in `output-dir`, timestamped by run id.

```
accepted-<runid>.csv    lineNumber, orderReference, apiOrderId, submittedAt
rejected-<runid>.csv    lineNumber, orderReference, stage, field, rule, actualValue
deferred-<runid>.csv    lineNumber, orderReference, reason, attempts, lastTriedAt
summary-<runid>.txt     counts, duration, breaker events, the accounting check
```

The rejects report is the one a non-engineer reads, so `field` and `rule` are separate columns and `rule` is written in plain language (`"quantity must be greater than 0"`, not `"ConstraintViolation@4a2f"`). A feed author should be able to fix their file from this report alone, without asking you anything.

`deferred-*.csv` is re-runnable input: feed it back in and idempotency guarantees no duplicates. Say so explicitly in the runbook — it turns the dead-letter bucket from a graveyard into a recovery workflow.

---

## 11. Known gaps

State these in the README rather than letting a reader discover them:

| Gap | Cause | Fix when access exists |
|---|---|---|
| `warehouseCode` / `customerCode` validated for format, not membership | no list of valid codes | inject a code registry; one validator class |
| SKU existence not confirmed | no sandbox to query | add a lookup call before submit |
| Contract derived from public docs, not a live endpoint | no sandbox key | re-point `MF_BASE_URL`, run the same suite |
| Single-threaded | deliberate | partition by `orderReference` hash |

Naming these precisely is a strength, not an admission. It tells a reviewer you know exactly where the boundary of your evidence sits.
