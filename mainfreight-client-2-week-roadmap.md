# Mainfreight Warehousing API Client — 2-Week Roadmap

**Constraint:** 10 working days, solo, zero company support (no sandbox key, no sample feeds, no coding-standards contact, no day-one steer).

**Planning rule:** eight days of planned work, two days of slack. Something always breaks.

---

## Scope decisions

### In scope
- [ ] Order **Create** — CSV feed, full pipeline
- [ ] Five-stage pipeline: Ingest → Validate → Map → Submit → Report
- [ ] Four-way failure taxonomy (malformed / business 4xx / transient 5xx / sustained outage)
- [ ] Idempotency keyed on `orderReference`
- [ ] Dead-letter bucket
- [ ] WireMock end-to-end test
- [ ] README / runbook

### Back in scope with 10 days (priority order, Day 8)
- [ ] Order Update and Delete
- [ ] JSON feed reader (proves the reader is pluggable)
- [ ] Inward Create
- [ ] Proper postal-code rules per country

### Cut
- EDI feed format
- Micrometer / metrics
- Run-summary view (UI time sink, nobody reads it)

---

## Week 1 — the spine

### Day 1 — Contract

The highest-leverage half-day of the fortnight. Everything downstream depends on this being real.

- [ ] Pull the real request body from the public docs:
  - [ ] Order Create
  - [ ] Order Reference Types
  - [ ] External References
  - [ ] Response Codes
- [ ] Write it down as a checked-in OpenAPI spec — field names, required flags, the `region` query param, documented response codes
- [ ] Put the source doc URL in the spec header
- [ ] Maven project: Java 21, Spring Boot 3, package structure
- [ ] `Order` and `LineItem` DTOs matching the §6 schema
- [ ] WireMock stubs generated from the spec
- [ ] Docker Compose skeleton

**Done when:** `mvn test` runs green on an empty suite, and WireMock answers a hand-rolled curl with a stubbed 201.

> **Risk gate:** if the public docs turn out thinner than expected, stop and re-plan the same day rather than building on a guess.

### Day 2 — Ingest + validate

- [ ] Apache Commons CSV reader
- [ ] Jakarta Bean Validation annotations on the DTOs
- [ ] Custom validators for what annotations can't express:
  - [ ] enum membership (`orderType`, `unitOfMeasure`, `region`)
  - [ ] `quantity` > 0, whole number
  - [ ] at least one line item
  - [ ] ISO 3166 country code
  - [ ] postal format per country
- [ ] Unit test for every rule, written as you go

### Day 3 — Reject path

- [ ] Rejects report: row number, field name, exact rule violated
- [ ] No silent drops — every record lands in a bucket
- [ ] Tests for the report content, not just the rejection

**Done when:** a deliberately corrupt CSV produces a rejects file naming every bad field, and **zero** API calls are made.

### Day 4 — Map + submit

- [ ] Mapper: validated DTO → Warehousing API request body
- [ ] RestClient submit with the `region` parameter
- [ ] Response handling split at the 4xx/5xx line — the core design decision, give it real care
- [ ] Accepted report

### Day 5 — Idempotency

- [ ] `orderReference` as idempotency key
- [ ] Processed-set that survives restart (file or embedded H2 — don't overthink it)
- [ ] Test: same file twice → one submission

**Done when:** running the same valid file twice submits once.

- [ ] Then: write the README skeleton while the design is fresh

---

### ⛳ End-of-Week-1 checkpoint

- **On track** — Day 5 closed with idempotency working → proceed as planned.
- **Behind** — Day 5 closed mid-Day-4 → drop Day 8 entirely, treat Week 2 as resilience plus hardening only.

---

## Week 2 — depth, then breadth

### Day 6 — Resilience I

- [ ] Resilience4j timeout
- [ ] Retry with exponential backoff — **on 5xx only**, never on 4xx
- [ ] Circuit breaker configured and tuned

### Day 7 — Resilience II

- [ ] Dead-letter bucket for records that exhaust retries
- [ ] Clean pause on breaker-open
- [ ] Clean resume on breaker half-open

**Done when:** WireMock returning 503 for 30 seconds proves all of: retries fire → breaker opens → batch pauses → breaker half-opens → batch resumes → **zero records lost**.

### Day 8 — Breadth (the flex valve)

Strict priority order. Stop wherever the day ends. Each item only counts if it ships with tests.

- [ ] 1. Order Update and Delete
- [ ] 2. JSON feed reader
- [ ] 3. Inward Create

> When you fall behind, cut **here** — never Days 6–7.

### Days 9–10 — Slack, then finish

If Week 1 or 2 slipped, the overflow lands here. Otherwise:

- [ ] Full WireMock end-to-end test of the whole pipeline
- [ ] README / runbook:
  - [ ] How to run (one Compose command)
  - [ ] How to read the three reports (accepted / rejected / deferred)
  - [ ] The mock → real endpoint config swap
  - [ ] Honest "known gaps" section — what a sandbox key would have added
- [ ] Rehearse the 15-minute demo: feed in → valid orders submit → bad record rejected with reason → injected outage handled with no data loss

---

## Success criteria

- [ ] Submits valid orders in the shape the published API docs require
- [ ] Rejects every bad record with a clear, specific reason — no silent drops
- [ ] A retry never creates a duplicate order
- [ ] An injected outage is survived with zero data loss and a clean resume
- [ ] A newcomer can clone, run, and extend it from the README alone

---

## Standing rules

1. **Tests get written during Days 2–8, never deferred.** Defer them and you'll end with neither tests nor a README.
2. **Days 6–7 are untouchable.** Order Create with genuinely excellent failure handling beats four operations done shallowly — both for the team and for anyone reading your CV later.
3. **The contract is an artifact, not a guess.** The OpenAPI spec and WireMock stubs are checked in and cite their source docs. That's what turns "built against a fake API" into "built against a documented contract."
