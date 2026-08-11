# Runbook

How to run it, how to read what it produced, and what to do when something went wrong.

---

## Run it

### With Docker (one command)

```bash
docker compose up --build
```

Processes every `.csv` and `.json` in `data/in` against the WireMock stub and writes reports to
`data/out`. Both directories are host-mounted, so the results are readable without `docker cp`.

### Without Docker

```bash
./mvnw package
java -jar target/warehousing-client.jar                             # everything in data/in
java -jar target/warehousing-client.jar --feed=data/in/orders-sample.csv   # one feed
```

`--feed` is repeatable. Feeds are processed in filename order, each producing its own run id.

### Against the real API

```bash
MF_BASE_URL=https://api.mainfreight.com MF_API_KEY=<issued key> \
  java -jar target/warehousing-client.jar
```

Two variables. No rebuild, no second config file, no code change.

### Exit codes

| Code | Meaning |
|---|---|
| `0` | The run completed and every record is accounted for. **Rejected and deferred records still exit 0** — a feed with bad rows was processed exactly as designed, and failing the run would make every scheduler treat a correct outcome as an incident. |
| `1` | The batch aborted, or the accounting invariant broke. These are the only cases where the client cannot vouch for what happened. |

---

## Read the reports

Four files per run in `data/out`, all stamped with the same run id.

### Start with `summary-<runid>.txt`

```
Run id        : 20260811-113321
Feed          : data/in/orders-mixed.csv
Duration      : 972ms

Records read  : 11
  accepted    : 2 (0 submitted, 2 already processed)
  rejected    : 9
  deferred    : 0

Accounting    : 2 + 9 + 0 = 11  == records read  OK
```

**Check the `Accounting` line first.** `OK` means every record that entered the pipeline came
out of exactly one end. `MISMATCH` means this client has a bug — the reports cannot be trusted
and the run should be escalated rather than re-run.

`Breaker events` lists every circuit-breaker transition during the run. Any entries at all mean
the API was in trouble at some point, even if the run finished clean.

### `rejected-<runid>.csv` — hand this to whoever produced the feed

| Column | Meaning |
|---|---|
| `lineNumber` | the physical line in the source file |
| `stage` | `VALIDATION` = never sent to Mainfreight. `API_BUSINESS_RULE` = sent, and Mainfreight refused it. |
| `field` | which column is wrong, e.g. `lineItems[1].quantity` |
| `rule` | what was expected, in plain English |
| `actualValue` | what the file actually contained |

One record produces one row per problem, so the file has more rows than records. All problems
with a row are listed together — fix them in one pass.

**Nothing in this file is a system failure.** If a record is here, the record is wrong.

### `deferred-<runid>.csv` — this is your next input

| Column | Meaning |
|---|---|
| `reason` | what went wrong: a 5xx, a timeout, an open breaker, an aborted batch |
| `attempts` | how many submission rounds were tried. Each round is up to `max-attempts` (3) HTTP calls with backoff. `0` means the record was never attempted — the breaker was already open. |
| `lastTriedAt` | when |

**Records here are presumed good.** The system was unavailable, not the data.

### `accepted-<runid>.csv`

`apiOrderId` is the GUID Mainfreight assigned — the handle for a future Order Update or Delete.
`source` is `SUBMITTED` (sent on this run) or `ALREADY_PROCESSED` (found in the processed log,
so nothing was sent). Empty `apiOrderId` means the API answered 204, a documented success with
no body.

---

## When something went wrong

### Records are deferred

The API was unavailable. Once it recovers, re-feed the deferred file's orders:

```bash
java -jar target/warehousing-client.jar --feed=data/in/orders-sample.csv
```

Re-running the **original feed** is safe and is usually simpler than reconstructing one from
the deferred report — the orders that already went through are skipped, not resubmitted. That
is the whole reason the processed log exists.

Confirm afterwards that the new run shows `deferred : 0`.

### The whole run aborted

Check `ABORTED` in the summary. Two causes:

| Reason contains | Cause | Action |
|---|---|---|
| `credentials` / `MF_API_KEY` | 401/403 — the key is missing, wrong or unauthorised | Fix `MF_API_KEY`, re-run the same feed. Everything was deferred, nothing was rejected, nothing was lost. |
| `could not be read` / `no reader handles` | the feed file is missing, unreadable, or not `.csv`/`.json` | Fix the file. No records were read, so nothing is outstanding. |

An aborted run never marks records as rejected. If you see three hundred deferred records and
zero rejected, look at the abort reason before looking at the data.

### Everything was rejected at `VALIDATION`

The feed's shape is wrong, not its contents — usually a missing or misspelled header. Open
`rejected-*.csv`: if every row names the same field, that column is not being found. Check the
header row against [`FEED-SCHEMA.md`](FEED-SCHEMA.md); the reader accepts several aliases but
not arbitrary names.

### "This order was already submitted but Mainfreight has no record of it"

Check `data/state/processed.log` — it is plain tab-separated text:

```
ORD-10001	c6779795-4b9c-4a14-a31c-17413996777a	2026-08-11T11:08:59.236793800Z
```

The client writes a line only after the API has accepted the order. A reference present here
was accepted at that timestamp with that id.

To deliberately resubmit an order, remove its line from the log. There is no command for this
on purpose: it is the one action that can create a duplicate order in a real warehouse.

---

## Reproduce the outage demo

The four runs quoted in the README, using WireMock's admin API to inject and clear an outage.

```bash
# 1. Start the stub (or use `docker compose up wiremock`)
java -jar wiremock-standalone-3.13.1.jar --port 8089 --root-dir wiremock --global-response-templating &

export MF_BASE_URL=http://localhost:8089 MF_API_KEY=local-development-key

# 2. A feed with nine deliberate mistakes -> 2 accepted, 9 rejected
java -jar target/warehousing-client.jar --feed=data/in/orders-mixed.csv

# 3. The same feed again -> 0 submitted, 2 already processed. No duplicates.
java -jar target/warehousing-client.jar --feed=data/in/orders-mixed.csv

# 4. Inject a total outage
curl -X POST http://localhost:8089/__admin/mappings -d '{
  "priority": 1,
  "request": { "method": "POST", "urlPath": "/warehousing/1.1/Customers/Order" },
  "response": { "status": 503 }
}'

# 5. Run during the outage -> 6 deferred, 0 rejected, breaker opens and half-opens
#    (open-state shortened so the demo takes seconds rather than minutes)
java -jar target/warehousing-client.jar --feed=data/in/orders-sample.csv \
  --mfclient.resilience.circuit-breaker.wait-duration-in-open-state=1s

# 6. Clear the outage and replay the same feed -> 6 accepted, 0 deferred
curl -X DELETE http://localhost:8089/__admin/mappings/<id-from-step-4>
java -jar target/warehousing-client.jar --feed=data/in/orders-sample.csv
```

Step 5 is the one worth watching: **zero records are rejected.** Every one of them is deferred
and every one comes back in step 6.

---

## Tuning

All under `mfclient.*` in [`application.yml`](../src/main/resources/application.yml), overridable
per run with `--mfclient.<path>=<value>`.

| Setting | Default | Raise it when | Lower it when |
|---|---|---|---|
| `api.read-timeout` | `10s` | the API is legitimately slow under load | you would rather fail fast and defer |
| `resilience.retry.max-attempts` | `3` | failures are brief and isolated | the API is rate-limiting you |
| `resilience.circuit-breaker.failure-rate-threshold` | `50` | occasional 5xx is normal | you want to stop hammering sooner |
| `resilience.circuit-breaker.wait-duration-in-open-state` | `20s` | outages are typically long | outages are typically brief |
| `resilience.pause.max-cycles` | `3` | you would rather wait than defer | you want deferred records sooner |
| `resilience.pause.max-wait` | `5m` | — | a dead endpoint should not hold the run |
| `validation.max-future-days` | `365` | orders are legitimately placed further ahead | you want tighter typo detection |

A run that ends with everything deferred and a long `Breaker events` list did the right thing.
The tuning question is only ever whether you would rather have waited longer.
