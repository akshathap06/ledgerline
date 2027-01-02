# Ledgerline: a double-entry payments ledger (Java 21 · Spring Boot 4)

[![ci](https://github.com/akshathap06/ledgerline/actions/workflows/ci.yml/badge.svg)](https://github.com/akshathap06/ledgerline/actions/workflows/ci.yml)
[![e2e](https://github.com/akshathap06/ledgerline/actions/workflows/e2e.yml/badge.svg)](https://github.com/akshathap06/ledgerline/actions/workflows/e2e.yml)
[![k8s](https://github.com/akshathap06/ledgerline/actions/workflows/k8s.yml/badge.svg)](https://github.com/akshathap06/ledgerline/actions/workflows/k8s.yml)
[![terraform](https://github.com/akshathap06/ledgerline/actions/workflows/terraform.yml/badge.svg)](https://github.com/akshathap06/ledgerline/actions/workflows/terraform.yml)
[![Live demo](https://img.shields.io/badge/live%20demo-chaos%20lab-3ddc97)](https://akshathap06.github.io/ledgerline/)
![Java 21](https://img.shields.io/badge/Java-21-orange)
![Spring Boot 4.1](https://img.shields.io/badge/Spring%20Boot-4.1-6db33f)

A payments backend that moves money **exactly once**, even when the network drops replies, processes crash mid-step and services restart under load. It is four services:

- a **double-entry ledger** on Postgres,
- an **FX quote service** over gRPC,
- a **payments saga** that orchestrates holds, quotes, captures and settlement, with compensation when something fails,
- a **Kafka Streams reconciler** that rebuilds the books from a Debezium change stream and checks them against the ledger.

CI proves the guarantee rather than asserting it. Every push boots the whole stack, kills containers and Kubernetes pods while payments are in flight, then checks every wallet to the cent.

### ▶ [Try the chaos lab](https://akshathap06.github.io/ledgerline/): break the network, crash workers, then break the idempotency keys and watch the invariants fail

<p align="center"><img src="docs/demo.gif" alt="Chaos lab: payments keep balancing through lost replies, a worker crash and an FX outage; after idempotency keys are broken, money moves twice and invariants turn red" width="860"></p>

## Results

Measured by the [e2e](.github/workflows/e2e.yml) and [k8s](.github/workflows/k8s.yml) workflows on one GitHub-hosted runner (4 vCPU). That single machine runs Postgres, Kafka, Debezium, the four services and the load generator. Raw data: [`docs/results/ci-results.json`](docs/results/ci-results.json).

| | Result |
| --- | --- |
| **Chaos, Docker Compose** | **571 payments + 114 client retries** over 60 s, through **9 injected failures**: ledger and payments containers **SIGKILLed** 5 times mid-flight, the reconciler restarted 4 times. **24/24 wallets exact to the cent**, 0 stranded holds, ledger audit balanced |
| **Chaos, Kubernetes (k3d + Helm)** | **381 payments + 76 retries** through **14** pod force-deletes and rolling restarts (ledger, payments, FX, Debezium). **24/24 wallets exact**, 0 problems |
| **Independent reconciliation** | Kafka Streams rebuilt the books from the outbox stream (**806 entries** in the Compose chaos run) and matched the ledger's own totals in every currency, with **0 anomalies** |
| **Ledger transfers under load** | **419 transfers/s**, p50 **64 ms**, p95 **161 ms**, p99 **244 ms**, **0 errors** (k6, 32 virtual users, 45 s) |
| **Full payment sagas under load** | **90 payments/s** end to end (hold → FX quote over gRPC → capture → settle), p50 **207 ms**, **0 HTTP errors**, 99.7% completed within the request |
| **Property tests** | 400 random ledger operation sequences and 150 saga chaos runs per build, with jqwik shrinking any failure to a minimal case |

<p align="center">
  <img src="docs/img/chaos.svg" width="100%" alt="Payments completed versus refused under chaos in Docker Compose and Kubernetes, and the failures injected">
</p>
<p align="center">
  <img src="docs/img/latency.svg" width="70%" alt="p50, p95 and p99 latency for ledger transfers and full payment sagas">
</p>

**Reading the numbers honestly.** Throughput is bounded by this one shared 4-vCPU machine, not by the design. The payment p99 (1.5 s) includes three network hops, a gRPC call and four Postgres transactions per payment, all competing for the same cores as the load generator. The point of these runs is the left chart: under failures, **zero** money was lost, duplicated or stranded. "Refused cleanly" payments are the roughly 5% the test makes deliberately unaffordable, plus wallets that ran dry. Each was refused or compensated, never half-applied.

## Architecture

```mermaid
flowchart LR
    C[Client] -- "REST + Idempotency-Key" --> P
    subgraph payments-service
      P["Payment saga<br/>leases · optimistic versions<br/>retry w/ backoff + jitter"]
    end
    P -- "REST, key = payment:id:step" --> L
    P -- "gRPC + deadline" --> F["fx-service<br/>quotes with TTL"]
    subgraph ledger-service
      L["Double-entry ledger<br/>ordered row locks"]
    end
    L -- "one transaction:<br/>postings + outbox row" --> DB[("PostgreSQL<br/>invariants enforced by triggers")]
    DB -- "WAL (logical replication)" --> DZ["Debezium<br/>outbox event router"]
    DZ --> K[["Kafka<br/>ledger.journal_entry"]]
    K --> R["reconciler<br/>Kafka Streams, exactly-once<br/>dedupe · balance check"]
    R -. "compare totals" .-> L
```

**A cross-currency payment, step by step.** Each step is a separate, idempotent call. The saga records its state after every step, so a crash anywhere resumes at the last recorded state.

```mermaid
stateDiagram-v2
    direction LR
    [*] --> PENDING
    PENDING --> HELD: hold payer funds
    HELD --> QUOTED: lock FX rate (gRPC)
    QUOTED --> HELD: quote expired → requote
    QUOTED --> CAPTURED: capture into clearing
    QUOTED --> COMPLETED: same currency → capture to payee
    CAPTURED --> COMPLETED: settle to payee
    PENDING --> FAILED: refused (e.g. insufficient funds)
    HELD --> VOIDING: FX failed for good
    QUOTED --> VOIDING: capture refused
    VOIDING --> FAILED: hold released
    VOIDING --> REVERSING: hold was already captured
    CAPTURED --> REVERSING: payee refused
    REVERSING --> FAILED: refunded to payer
```

What the ledger books for a 100.00 USD → EUR payment at 0.92:

| Entry | Debit | Credit |
| --- | --- | --- |
| capture | payer wallet 100.00 USD | USD clearing 100.00 USD |
| settle | EUR clearing 92.00 EUR | payee wallet 92.00 EUR |

Each entry balances in its own currency; the clearing accounts hold the service's FX position.

## The guarantees, and how each one is enforced

| Guarantee | How | Proven by |
| --- | --- | --- |
| **Money is never created or destroyed** | Double-entry `JournalEntry` refuses unbalanced postings; Postgres refuses them again with a deferred constraint trigger; money is `long` minor units with overflow-checked math ([ADR 1](docs/adr/0001-double-entry-in-minor-units.md), [ADR 2](docs/adr/0002-database-enforced-invariants.md)) | `SchemaGuardsIT` writes raw SQL around the app; property tests audit the trial balance |
| **A retry never charges twice** | Every write takes an `Idempotency-Key`; a SHA-256 fingerprint of the body detects reuse with a different payload (422); replays return `200` + `Idempotent-Replayed: true` | Contract tests on both stores; e2e re-submits 20% of payments |
| **No overdrafts under concurrency** | Advisory lock on the key, then `select ... for update` on each account **in a global order**, so there are no deadlocks ([ADR 3](docs/adr/0003-ordered-pessimistic-locking.md)) | 8 threads transferring both ways between 8 wallets, on real Postgres |
| **Crashes mid-payment resume correctly** | Saga steps use keys derived from `payment id + step`, so re-running a step replays the ledger's original result ([ADR 5](docs/adr/0005-saga-with-deterministic-idempotency-keys.md)) | `SagaChaosProperties`: lost replies and crashes between a write and its save; a planted bug fails it |
| **Every committed entry is published exactly once in effect** | Transactional outbox in the same transaction, streamed by Debezium; consumers dedupe ([ADR 4](docs/adr/0004-transactional-outbox-and-cdc.md)) | `everyCommittedEntryHasExactlyOneOutboxEvent`; reconciler totals match the ledger |
| **Drift is detected independently** | Kafka Streams rebuilds totals from the stream and compares them with the ledger's audit ([ADR 6](docs/adr/0006-independent-stream-reconciliation.md)) | Topology tests (redelivery, unbalanced, malformed); e2e comparison |

## Design decisions (and why)

| Decision | Why it matters |
| --- | --- |
| **Hexagonal core, enforced** ([`ArchitectureTest`](ledger-domain/src/test/java/io/ledgerline/ledger/ArchitectureTest.java)) | The ledger domain and the saga are pure Java. ArchUnit fails the build if Spring, JDBC, HTTP or gRPC leaks in. The same `LedgerService` runs on Postgres in production and in memory in tests. |
| **One contract suite, two adapters** ([`LedgerStoreContract`](ledger-domain/src/testFixtures/java/io/ledgerline/ledger/testing/LedgerStoreContract.java)) | The in-memory store and the Postgres store must pass identical tests, published as Gradle test fixtures. |
| **Pessimistic, ordered locks instead of SERIALIZABLE** | Hot accounts (clearing, merchants) would abort constantly under serializable or optimistic retries; ordered `for update` makes conflicting writers wait instead. |
| **Holds (authorize / capture / void)** | Funds are reserved before the slow FX step, so a payment can't fail at settle time for lack of money. Expired holds stop reserving automatically. |
| **UUIDv7 ids** ([`UuidV7`](ledger-domain/src/main/java/io/ledgerline/ledger/application/UuidV7.java)) | Time-ordered ids keep inserts at the right edge of B-tree indexes on append-only tables. |
| **Failure classification** | 4xx = business refusal → compensate; 5xx/timeout/IO = transient → retry with exponential backoff and full jitter. A timeout never tells you whether the call committed, so retries must be safe. |
| **Leases + optimistic versions in the saga** | Any number of payment workers can run. One drives a payment at a time, and a worker whose lease lapsed cannot overwrite newer state. |
| **Single half-even rounding in FX** ([`QuoteBook`](fx-service/src/main/java/io/ledgerline/fx/QuoteBook.java)) | Rounding happens once, at the end, in `BigDecimal`, across currencies with different minor units (JPY has none). |
| **RFC 9457 problem responses with an exhaustive switch** ([`ProblemDetails`](ledger-service/src/main/java/io/ledgerline/ledger/service/web/ProblemDetails.java)) | The refusal hierarchy is sealed, so adding a new refusal without choosing its HTTP status is a compile error. Codes: [`docs/errors.md`](docs/errors.md). |
| **Free to run** | Everything runs on a laptop or a CI runner. The AWS Terraform is validated in CI and never applied. |

## Correctness and testing

- **Unit + property tests (jqwik).** Random sequences of transfers, holds, partial captures, voids, clock jumps and *crashes injected just before commit*; after each sequence: trial balance zero, cached balances equal journal sums, one outbox event per entry, no negative available balance.
- **Saga chaos property.** Each ledger call can fail *before* reaching the ledger, or *after* committing with the reply lost; the saga process can crash between a ledger write and recording it; fresh workers recover. Every wallet must equal opening − sent + received. Proven sensitive: a planted bug (random key suffix) fails it at once.
- **Testcontainers.** The shared contract, raw-SQL schema guards and HTTP tests run against real Postgres 17. The FX service runs through an in-process gRPC transport. The reconciler topology runs in `TopologyTestDriver`.
- **e2e workflow.** Docker Compose stack plus [`scripts/e2e.py`](scripts/e2e.py) with chaos, then a [k6](loadtest/ledgerline.js) load test, then a post-load audit.
- **k8s workflow.** Helm chart linted and installed on a 3-node k3d cluster, then the same checker with pod force-deletes and rolling restarts.
- **What CI caught along the way** (documented in the ADRs): Spring mapping a Postgres error class to "bad SQL grammar"; RocksDB needing `libstdc++` on Alpine; the reconciler reading one store shard instead of summing all of them.

## Build and run

Needs Java 21 and Docker. Everything else is downloaded by Gradle or Docker.

```bash
./gradlew build                     # all unit, property, Testcontainers and architecture tests

./gradlew bootJar
docker compose up -d --build --wait postgres kafka connect ledger fx payments reconciler
docker compose run --rm connect-init                  # register the Debezium outbox connector
docker compose --profile observability up -d          # optional: Prometheus + Grafana on :3000

python3 scripts/e2e.py --payments 300 --duration 30 --chaos   # chaos run with a to-the-cent audit
docker run --rm --network host -v "$PWD/loadtest:/scripts" grafana/k6 run /scripts/ledgerline.js
```

**Try the API:**

```bash
# open an inflow account and the wallets used below; each call returns the new account's "id"
curl -s localhost:8081/v1/accounts -H 'Content-Type: application/json' \
  -d '{"ownerRef":"bank","currency":"USD","kind":"ASSET","policy":"UNBOUNDED"}'
curl -s localhost:8081/v1/accounts -H 'Content-Type: application/json' -d '{"ownerRef":"alice","currency":"USD"}'
curl -s localhost:8081/v1/accounts -H 'Content-Type: application/json' -d '{"ownerRef":"merchant","currency":"USD"}'
curl -s localhost:8081/v1/accounts -H 'Content-Type: application/json' -d '{"ownerRef":"bob","currency":"EUR"}'  # <eur-wallet-id>

# move money: run it twice with the same key and the second call replays (200, same entryId)
curl -s localhost:8081/v1/transfers -H 'Content-Type: application/json' -H 'Idempotency-Key: fund-alice-1' \
  -d '{"from":"<bank-id>","to":"<alice-id>","amount":{"value":"100.00","currency":"USD"}}'

# reserve funds, then capture part of them: the uncaptured remainder is released
# (ttlSeconds defaults to 600; capturing after expiry gives 409 hold_expired)
curl -s localhost:8081/v1/holds -H 'Content-Type: application/json' -H 'Idempotency-Key: hold-1' \
  -d '{"account":"<alice-id>","amount":{"value":"30.00","currency":"USD"},"ttlSeconds":120}'
curl -s localhost:8081/v1/accounts/<alice-id>/balance  # posted, held and available (posted − held)
curl -s localhost:8081/v1/holds/<hold-id>/capture -H 'Content-Type: application/json' -H 'Idempotency-Key: cap-1' \
  -d '{"destination":"<merchant-id>","amount":{"value":"20.00","currency":"USD"}}'
# or drop the reservation entirely instead of capturing (204)
curl -s -X POST localhost:8081/v1/holds/<hold-id>/void

# a cross-currency payment through the saga, then its full history
curl -s localhost:8083/v1/payments -H 'Content-Type: application/json' -H 'Idempotency-Key: pay-1' \
  -d '{"payer":"<alice-id>","payee":"<eur-wallet-id>","amount":{"value":"25.00","currency":"USD"},"targetCurrency":"EUR"}'
# 201 if it reached a final state inline, 202 if a background worker is still finishing it, 200 on a replayed key
curl -s localhost:8083/v1/payments/<payment-id>         # state, converted amount and every saga transition

curl -s localhost:8081/v1/audit                         # trial balance + drift, recomputed from postings
curl -s localhost:8084/v1/reconciliation/compare        # stream-side totals vs the ledger
```

**If `compare` never matches:** CDC is asynchronous, so a mismatch for a second or two after a write is normal. If `stream.entries` stays at 0 and `differences` reads like `USD: ledger 10000/10000 vs stream 0/0`, the outbox connector is not running. Check it with `docker compose exec connect curl -s localhost:8083/connectors/ledger-outbox/status` (the connector and its task should both be `RUNNING`); if it is missing, rerun `docker compose run --rm connect-init`, which PUTs the config and is safe to repeat. A 503 from either reconciliation endpoint means the Kafka Streams app is not `RUNNING` yet.

**What listens where (Compose):**

| Port | Service | Notes |
| --- | --- | --- |
| 8081 | ledger | accounts, transfers, holds, `/v1/audit` |
| 8082 | fx | HTTP is management only; quotes are gRPC on `fx:9090`, reachable only inside the Compose network |
| 8083 | payments | `/v1/payments` |
| 8084 | reconciler | `/v1/reconciliation/compare` |
| 5432 | postgres | user and password `ledger`; databases `ledger` and `payments` |
| 9091 | prometheus | `--profile observability`; scrapes each service's `/actuator/prometheus` |
| 3000 | grafana | `--profile observability`; anonymous read-only, opens on the Ledgerline dashboard |

Every Spring service also serves `/actuator/health/readiness` (what the Compose healthchecks poll), `/actuator/health/liveness`, `/actuator/metrics` and `/actuator/prometheus` on its own port. Kafka (`kafka:9092`) and Kafka Connect (`connect:8083`) are not published to the host, so reach them with `docker compose exec`, as in the connector check above.

**Kubernetes:** `helm install ledgerline deploy/helm/ledgerline --set dev.enabled=true` installs the services with in-cluster dev dependencies. In production, point `postgres.*` and `kafka.bootstrap` at RDS and MSK from [`infra/terraform`](infra/terraform) (VPC, EKS, Multi-AZ RDS with logical replication, MSK with TLS, ECR, Secrets Manager).

**Demo locally:** open `web/index.html`. `scripts/record_demo.py` regenerates `docs/demo.gif`, and `scripts/plot_results.py` regenerates the charts from `docs/results/ci-results.json`.

## Project layout

```
ledger-domain/      pure-Java core: Money, JournalEntry, holds, LedgerService, ports,
                    in-memory adapter, LedgerAudit; contract suite as test fixtures
ledger-service/     Spring Boot: Postgres adapter, Flyway schema + triggers, REST, outbox
contracts/          protobuf / gRPC definitions (fx.proto)
fx-service/         gRPC quote server: rate book, quotes with TTL, half-even conversion
payments-service/   saga (pure Java) + adapters: ledger over HTTP, FX over gRPC, Postgres store
reconciler/         Kafka Streams topology, reconciliation API, stream health checks
deploy/             Dockerfile, Debezium config, Helm chart, Prometheus + Grafana dashboard
infra/terraform/    AWS: VPC, EKS, RDS, MSK, ECR (validated in CI, never applied)
scripts/ loadtest/  e2e chaos checker, k6 load test, chart and demo recorders
web/                the chaos lab demo page
docs/adr/           six design decision records
```

## Notes and next steps

- Authentication is out of scope: services trust `X-Client-Id`, which an API gateway would set from a verified JWT. Next: an OAuth2 resource server or a gateway in front.
- Single-region. Next: per-account sharding for hot merchant accounts, and a read replica for balance queries.
- The FX rate book is a simulated market with a random walk; a real deployment would plug a liquidity provider feed into `RateBook`.
- The chaos lab page is a JavaScript port of the saga and ledger rules for illustration; the Java services are what CI verifies.
