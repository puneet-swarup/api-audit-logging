# API Audit Logging

![Java Version](https://img.shields.io/badge/Java-21-blue?style=for-the-badge&logo=java)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5-brightgreen?style=for-the-badge&logo=springboot)
![License](https://img.shields.io/badge/License-Apache_2.0-orange?style=for-the-badge&logo=apache)

A Spring Boot 3.5+ audit logging starter for capturing inbound and outbound API traffic with very
little application code. The library keeps the capture flow non-invasive: annotate the API surface
you care about, let the starter publish audit events, mask sensitive payload fields, and send the
records to the storage sink you choose.

![Architectural Visual Flow](./assets/architectural-workflow.svg)

## What It Captures

- Inbound Spring MVC requests and responses marked with `@AuditLog`
- Outbound Feign calls, including optional error response capture
- Outbound RestTemplate calls through a Spring Boot `RestTemplateCustomizer`
- Outbound RestClient calls through a Spring Boot `RestClientCustomizer`
- Spring HTTP interface clients when they use an audited `RestClient.Builder`
- Outbound WebClient metadata through a Spring Boot `WebClientCustomizer`
- Correlation ID propagation through `X-Correlation-ID`
- Query strings, redacted request headers, and redacted response headers
- Inbound client IP, user agent, and authenticated principal name when available
- Error type and error message for captured failures where available
- Request and response payloads where they can be captured safely
- Masked payloads before any storage backend receives the record

## Modules

### Bill of Materials

Import the BOM once and every module below can then be declared without a version:

```gradle
dependencies {
    implementation platform("io.github.puneet-swarup:api-audit-logging-bom:5.7.0")
    implementation "io.github.puneet-swarup:api-audit-logging-starter"
}
```

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.github.puneet-swarup</groupId>
      <artifactId>api-audit-logging-bom</artifactId>
      <version>4.0.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
```

The snippets in this README therefore omit versions. The guides under `docs/` show explicit
versions instead, for projects that prefer not to import a platform.

### Starter

Use the starter when you want the opinionated default setup:

```gradle
dependencies {
    implementation "io.github.puneet-swarup:api-audit-logging-starter"
}
```

The starter currently brings in common auto-configuration, JPA storage, and the Feign,
RestTemplate, and WebClient client integrations. It also applies the starter-owned default
`audit.logging.storage.type=jpa` when the host application has not selected a storage type.

For finer control, depend on only the modules you need:

| Module | Purpose |
|---|---|

| `api-audit-logging-model` | Record model, hash chain, masking, CloudEvents, checkpoints, framework-neutral SPI — no Spring |
| `api-audit-logging-core` | Annotation, servlet filter, listener, internal endpoint, Spring wiring — depends on the model |
| `api-audit-logging-autoconfigure` | Common Spring Boot auto-configuration |
| `api-audit-logging-client-feign` | Feign logger, correlation interceptor, optional error decoder |
| `api-audit-logging-client-resttemplate` | RestTemplate and RestClient interceptors with correlation propagation |
| `api-audit-logging-client-webclient` | WebClient metadata capture and correlation propagation |
| `api-audit-logging-storage-jpa` | JPA entity, repository, store, search store, Flyway path |
| `api-audit-logging-storage-jdbc` | JdbcTemplate store and search store without JPA |
| `api-audit-logging-storage-memory` | In-memory store for demos and tests |
| `api-audit-logging-storage-kafka` | Kafka publishing sink for audit streams |
| `api-audit-logging-storage-file` | JSON-lines file / stdout sink for local and container use |
| `api-audit-logging-test` | Test slice and assertions for host applications |
| `api-audit-logging-webflux` | Reactive inbound capture (`WebFilter`) for WebFlux apps |
| `api-audit-logging-security` | Spring Security authentication, authorization-denial and logout events as audit records |

> **Known limitations are documented.** What the library does not do — erasure, multi-tenancy, cluster-wide rate
> limiting, an HTTP-level test for the Micronaut adapter — is listed with the reason and what would close it in
> [docs/known-limitations.md](docs/known-limitations.md). If a gap is not there, it is a bug.


When storage modules are used directly, select the storage explicitly with
`audit.logging.storage.type`. Direct storage modules do not silently become active just because they
are on the classpath.

## Basic Usage

Annotate a controller class or method:

```java
@RestController
@AuditLog("User Management")
class UserController {

    @PostMapping("/users/sync")
    @AuditLog("Sync User")
    ResponseEntity<Void> syncUser(@RequestBody SyncRequest request) {
        return ResponseEntity.accepted().build();
    }
}
```

Method-level annotations win over class-level annotations. Inbound records are captured after the
response is available, published as an event, masked, and persisted asynchronously.

## Path-Based Auditing (No Code Changes)

You can audit API traffic without annotating controllers at all. Declare the paths you care about in configuration, add the library, and restart the JVM - no application code changes are required. This is the recommended mode when you want auditing to be a deployment concern rather than something threaded through the codebase.

Step 1 - enable path-based auditing and declare rules in application.yml. This example audits payment APIs with tags, captures only metadata for orders, restricts a rule to mutation methods, and explicitly excludes the health surface:

    audit:
      logging:
        enabled: true
        policies:
          path-based:
            enabled: true
            rules:
              - pattern: /api/v1/payments/**
                description: Payment APIs
                tags:
                  module: payments
                  tier: critical
              - pattern: /api/v1/orders/**
                capture: METADATA_ONLY
              - pattern: /api/v1/accounts/**
                methods: [POST, PUT, PATCH]
                description: Account mutations
              - pattern: /actuator/**
                audit: false

Step 2 - restart the JVM. That is the entire change.

Key points:

- Annotation-based auditing keeps working and stays enabled by default. The two modes coexist.
- When both an annotation and a path rule match, the annotation supplies the description and tags.
- An explicit audit: false rule always wins over any positive rule.
- Rules are ranked by specificity, so a broad /** rule will not shadow a precise one.
- pattern uses Ant syntax by default; set matcher: REGEX to use a regular expression instead.
- capture can be FULL (default), METADATA_ONLY, or BODY_ONLY.

To run purely from configuration, disable the annotation policy:

    audit:
      logging:
        policies:
          annotation:
            enabled: false
          path-based:
            enabled: true
            rules:
              - pattern: /api/**
                description: All APIs

See the [Path-Based Auditing Guide](docs/path-based-auditing-guide.md) for the full rule reference, precedence details, capture modes, tags, custom policies, and troubleshooting. The demo app ships a path-based profile that proves the zero-code-change flow against an unannotated controller:

    .\gradlew.bat :api-audit-demo-app:bootRun --args="--spring.profiles.active=path-based"

## Sampling and Metrics

Sampling reduces audit volume on high-traffic services. When enabled, a configurable fraction of
successful records is stored and the rest are dropped; error records are always stored so failures
are never lost.

    audit:
      logging:
        sampling:
          enabled: true
          sample-rate: 0.1
          always-capture-errors: true

The library records audit activity through an `AuditMetrics` SPI. When Micrometer is on the
classpath, counters and timers are registered automatically:

| Meter | Type | Meaning |
|---|---|---|
| `api.audit.records.saved` | counter | Records successfully stored, tagged by `type` |
| `api.audit.records.failed` | counter | Masking or storage failures, tagged by `type` and `exception` |
| `api.audit.records.dropped` | counter | Deliberate drops, tagged by `reason` (`QUEUE_FULL`, `SAMPLED`) and `type` |
| `api.audit.store.duration` | timer | Time spent handing a record to the active store, tagged by `type` |

A non-Micrometer no-op implementation is used when Micrometer is absent, and a custom `AuditMetrics`
bean always takes precedence.

## Storage Choices

### JPA

JPA is the default storage in `api-audit-logging-starter`.

```gradle
implementation "io.github.puneet-swarup:api-audit-logging-autoconfigure"
implementation "io.github.puneet-swarup:api-audit-logging-storage-jpa"
```

Enable the library migration path if you want Flyway to create the audit table:

```yaml
audit:
  logging:
    storage:
      type: jpa
    flyway:
      enabled: true
```

When Flyway integration is enabled, the library chooses a vendor-specific migration folder from the
active JDBC URL:

| Database | Migration location |
|---|---|
| H2 | `classpath:db/audit-migrations/h2` |
| PostgreSQL | `classpath:db/audit-migrations/postgresql` |
| MySQL / MariaDB | `classpath:db/audit-migrations/mysql` |
| SQL Server | `classpath:db/audit-migrations/sqlserver` |
| Oracle | `classpath:db/audit-migrations/oracle` |

If your organization owns schema migration centrally, keep `audit.logging.flyway.enabled=false` and
copy the matching DDL into your own migration chain.

> **Flyway 10+ note:** Flyway moved database support into separate modules. If the host uses Flyway
> 10 or newer, add the matching module for your database (for example `flyway-database-postgresql`
> or `flyway-mysql`) alongside `flyway-core`, or Flyway reports an unsupported database. This applies
> to any Flyway-based migration, including this library's.

### JDBC

Use JDBC when you want database-backed audit logs without JPA:

```gradle
implementation "io.github.puneet-swarup:api-audit-logging-autoconfigure"
implementation "io.github.puneet-swarup:api-audit-logging-storage-jdbc"
```

JDBC uses the same table shape as JPA and also supports the internal search endpoint.

If both JPA and JDBC modules are present, select JDBC explicitly:

```yaml
audit:
  logging:
    storage:
      type: jdbc
```

### Memory

Use memory storage for demos, local experiments, and tests:

```gradle
implementation "io.github.puneet-swarup:api-audit-logging-autoconfigure"
implementation "io.github.puneet-swarup:api-audit-logging-storage-memory"
```

Records are lost when the application stops.

If another storage module is also present, select memory explicitly:

```yaml
audit:
  logging:
    storage:
      type: memory
```

### Kafka

Use Kafka when audit records should flow into a stream processor, SIEM, or central data platform:

```gradle
implementation "io.github.puneet-swarup:api-audit-logging-autoconfigure"
implementation "io.github.puneet-swarup:api-audit-logging-storage-kafka"
```

Kafka is opt-in:

```yaml
audit:
  logging:
    storage:
      type: kafka
    kafka:
      enabled: true
      topic: api-audit-logs
```

Kafka is a write sink only. If you need `/internal/audit-logs`, pair Kafka with a searchable store
or provide your own `AuditLogSearchStore`.

### File / stdout

Use the JSON-lines sink for local development, containers, and lightweight SRE setups. Records are
written as one JSON object per line, which is easy to tail and ship.

    implementation "io.github.puneet-swarup:api-audit-logging-storage-file"

    audit:
      logging:
        storage:
          type: file        # or: stdout
        file:
          path: logs/audit.log

This is a write sink only. Pair it with a searchable store if you also need `/internal/audit-logs`.

For downstream consumers, SIEM indexing, alert examples, and topic design, see the
[Kafka and SIEM Consumer Guide](docs/kafka-siem-consumer-guide.md).

For Maven Central release setup, see the
[Maven Central Publishing Guide](docs/maven-central-publishing-guide.md).

For a complete, copy-paste reference covering every packaging style (fat JAR, WAR, plain JAR,
Docker/Kubernetes), storage choice, configuration mechanism, schema handling, and a verification
checklist, see the [Deployment Guide](docs/deployment-guide.md).

### Write Batching

A store that can write a group of records in one statement is much cheaper per record than one round
trip each. Batching is a decorator, so it is opt-in and does not change the store bean itself:

```java
@Configuration
class AuditBatchingConfig {

  // Declare the store yourself: the storage modules back off when any AuditLogStore bean exists, so
  // the auto-configured store would not be created for the wrapper to depend on.
  @Bean
  JdbcAuditLogStore jdbcAuditLogStore(JdbcTemplate jdbcTemplate) {
    return new JdbcAuditLogStore(jdbcTemplate);
  }

  @Bean
  @Primary
  BatchAuditLogStore batchAuditLogStore(JdbcAuditLogStore store) {
    return new BatchAuditLogStore(store, 100, 200);
  }
}
```

`@Primary` sends the async listener's `AuditLogStore` injection to the wrapper, while the concrete
store keeps its `AuditLogSearchStore` and `AuditRetentionPolicy` interfaces — the internal search
endpoint and the retention purge keep working. Spring infers `close()` as the destroy method because the wrapper exposes a public no-arg `close()`
(it also implements `AutoCloseable`), so a shutdown flushes whatever is still buffered.

Declaring the store bean is not optional. Every storage module creates its store under
`@ConditionalOnMissingBean(AuditLogStore.class)`, so a bean of any `AuditLogStore` type in your own
configuration suppresses it — leaving the wrapper's constructor parameter unresolvable.

The JDBC store turns a batch into one `batchUpdate`. The JPA store calls `saveAll`, which Hibernate
only turns into a real JDBC batch when the host sets:

```yaml
spring:
  jpa:
    properties:
      hibernate:
        jdbc:
          batch_size: 100
```

Hibernate also falls back to one insert per record when the entity uses `IDENTITY` id generation, so
for the largest write volumes the JDBC store is the better choice.

Three things to know before enabling it:

- **Durability.** Buffered records are written within the flush interval, so a crash can lose up to
  that window. That is a deliberate trade: the records are already published asynchronously. Use a
  batch size of 1 if you need per-record durability.
- **Failure granularity.** A failing batch is logged and dropped; it never reaches the request thread.
  On JDBC the rows already executed may be committed, on JPA the whole batch rolls back.
- **Do not wrap a store that is also your search store** unless you keep the `@Primary` arrangement
  above — replacing the bean outright would hide its `AuditLogSearchStore` and `AuditRetentionPolicy`
  interfaces.

## Client Integrations

### Feign

Add `api-audit-logging-client-feign` to capture annotated Feign calls. The module configures:

- `feign.Logger` for outbound success responses
- `RequestInterceptor` for correlation propagation
- optional `ErrorDecoder` wrapping when `audit.logging.feign-error.enabled=true`

### RestTemplate and RestClient

Add `api-audit-logging-client-resttemplate` to customize Spring-managed `RestTemplate` and
`RestClient.Builder` instances. The interceptor captures request and response bodies and re-buffers
the response for normal application processing.

Spring HTTP interface clients are covered through the same path when the proxy is backed by a
Boot-managed `RestClient.Builder`:

```java
@HttpExchange("/inventory")
interface InventoryClient {

    @GetExchange("/{sku}")
    String findItem(@PathVariable String sku);
}
```

The proxy itself does not need audit-specific code. Build it from the audited `RestClient` and the
library captures the underlying HTTP exchange.

### WebClient

Add `api-audit-logging-client-webclient` to customize Spring-managed `WebClient.Builder`
instances. The first version captures method, URL, status, duration, and correlation ID. It does
not consume reactive request or response bodies by default, because doing so safely requires
body re-publishing. Metadata (method, URL, status, duration, headers, correlation ID) is always
captured.

Response-body capture is opt-in and safe: the body is buffered, recorded, and re-published so the
caller still receives it.

    audit:
      logging:
        webclient:
          capture-bodies: true

Request bodies cannot be read from an opaque `ClientRequest` body; to capture a request body, build
the request with `AuditBodyInserters.fromValue(value, holder)`.

## WebFlux (Reactive) Inbound Capture

For reactive applications, add `api-audit-logging-webflux`. It registers a `WebFilter` that captures
inbound requests using the same decision engine, policies, sampling, and metrics as the servlet path,
so path-based rules work identically.

    implementation "io.github.puneet-swarup:api-audit-logging-webflux"

The correlation ID is carried in the reactor `Context` and echoed on the response `X-Correlation-ID`
header. As with the servlet filter, metadata is captured; reactive bodies are not consumed.

## S3 Archival Sink

`api-audit-logging-storage-s3` writes newline-delimited JSON objects to a bucket, one object per batch, under
a date and hour prefix.

```yaml
audit:
  logging:
    storage:
      type: s3
    s3:
      bucket: my-audit-archive
      prefix: audit                 # audit/2026/12/06/14/<uuid>.ndjson
      region: ap-south-1
      batch-size: 500
      endpoint: http://localhost:9000   # MinIO or LocalStack; enables path-style access
```

```gradle
implementation "io.github.puneet-swarup:api-audit-logging-storage-s3"
implementation "software.amazon.awssdk:s3"   // provided by you, not pulled in transitively
```

Why both this and the OpenSearch sink: OpenSearch answers "what happened in this trace"; S3 answers "show me
everything from March" without keeping a cluster sized for the retention period, and the archive survives the
application's database being replaced.

The AWS SDK is `compileOnly`: a host that never enables this sink does not carry it. Hourly prefixes keep the
object count sane while still letting a partition-aware query engine prune. A failed write is reported to the
pipeline rather than retried forever — an S3 outage must not become an unbounded buffer in the host.

## Signed Checkpoints

The hash chain proves no record was altered or removed from the **middle** of the trail. It cannot prove the
newest records were never deleted — a truncation leaves a shorter chain that verifies perfectly.

A checkpoint fixes that: it records "at this moment the head was H and the trail held N records", signed with
an Ed25519 key the audit table does not contain. Deleting records afterwards contradicts the checkpoint, and
anyone holding the checkpoint can see it.

```java
// Once, per deployment:
var pair = AuditCheckpointSigner.generateKeyPair();   // keep the private key in a secret store

// Whenever you take a checkpoint (nightly, or after every N records):
var signer = AuditCheckpointSigner.fromPrivateKey(privateKey, publicKey, "k1", Clock.systemUTC());
AuditCheckpoint checkpoint = signer.sign(recordCount, headHash);
```

The checkpoint is small — a count, a head hash, a time, a key id, an algorithm and a signature — because
everything else can be recomputed from the records.

**Verifying** needs only the public key, so it can run where signing is impossible:

```bash
api-audit-logging-verify export.ndjson \
  --checkpoint checkpoint.json --public-key "$AUDIT_PUBLIC_KEY"
```

```text
OK: 1204 records verified
head: 9f2c…e41a
checkpoint: signature verified, trail matches checkpoint 1204
```

Deleting the newest records then reads:

```text
TRUNCATED: the checkpoint records 1204 records, the export holds 900
```

The signed payload is built in one place (`AuditCheckpoint.canonicalPayload`), so signing and verification
cannot disagree about what the signature covers.

## Verifying an Export

`api-audit-logging-verify` is a runnable command that checks an exported NDJSON trail — for an auditor, or
for anyone who has been handed the export and does not write Java.

```bash
./gradlew :api-audit-logging-verify:installDist
build/install/api-audit-logging-verify/bin/api-audit-logging-verify export.ndjson
```

```text
OK: 3 records verified
head: 9f2c...e41a
source: /tmp/export.ndjson
```

Exit codes are meant for a script: **0** verified, **1** the chain is broken, **2** the input could not be
read or parsed. Silence is never success.

A broken trail names the record, so an investigation starts at the right place:

```text
BROKEN: record 1 has been altered since it was written
checked 4 records from /tmp/export.ndjson
```

Records written before the hash chain existed carry no hash; they are counted and reported separately rather
than reported as tampering.

## Tamper Evidence

An audit log that can be edited after the fact is not evidence. With `audit.logging.hash-chain` on (the
default), every record carries:

| Field | Meaning |
|---|---|
| `recordHash` | SHA-256 of this record's content mixed with `previousHash` |
| `previousHash` | the hash of the record written immediately before it |

Alter one record and every record after it fails verification; delete one and the link breaks. Anyone
holding the records can check them without trusting the database, the application or this library:

```java
List<AuditLogRecord> records = searchStore.search(query).getContent();
Optional<String> problem = AuditChain.verify(records);   // empty when intact
```

Three things worth knowing:

- **The chain follows write order**, not timestamp order. Chaining happens in a store decorator, in the same
  synchronized step as the write, so a reader must verify records in the order they were written (for
  example by the store's insertion order), not sorted by a field.
- **The chain proves the sequence is intact, not that the newest records exist.** A reader who keeps a copy
  of the latest hash can prove nothing was truncated; that is the recommended practice.
- **It does not hide content.** Masking does that, and it runs before hashing, so the digest covers what is
  actually stored.

`AuditChain.verify` returns the first problem it finds — `record N has been altered since it was written`,
or `record N does not link to its predecessor` — rather than a bare boolean, because *where* the chain broke
is what an investigation needs.

## Health

With Actuator on the classpath the pipeline appears at `/actuator/health`:

```json
{ "status": "UP", "components": { "auditLog": { "status": "UP", "details": { "store": "JpaAuditLogStore", "buffered": 0 } } } }
```

Two things worth knowing:

- **`buffered` is the number that matters.** A value that grows without bound is the earliest sign a sink is failing, and it is invisible in logs until the buffer is already large.
- **A failing sink does not mark the application DOWN.** The pipeline is designed to survive a store failure — records are dropped with a metric and a log line. Taking the host out of service because OpenSearch is down would be a worse outcome than the audit gap itself.

## Scheduled Flushing

Buffered sinks (OpenSearch, S3) trade latency for throughput: one request per batch instead of one per record.
The cost is that a partially filled batch waits — for the next record, or for shutdown. On a quiet service
that can mean the last records before an incident sit in memory for hours.

The library flushes them on a timer:

```yaml
audit:
  logging:
    flush:
      enabled: true
      interval: 30s
```

The timer is single-threaded and daemon, so it never holds the JVM open and never runs two flushes of the same
sink concurrently. A failed flush is logged and retried on the next tick — a flusher that gave up after one bad
tick would quietly stop protecting the records behind it.

## OpenSearch Sink

`api-audit-logging-storage-opensearch` indexes records into OpenSearch through its bulk API, so the trail
is searchable and dashboardable where operators already look.

```yaml
audit:
  logging:
    storage:
      type: opensearch
    opensearch:
      url: http://localhost:9200
      index-prefix: audit          # daily indices: audit-2026.12.06
      batch-size: 200
      username: ${OPENSEARCH_USER}
      password: ${OPENSEARCH_PASSWORD}
```

```gradle
implementation "io.github.puneet-swarup:api-audit-logging-storage-opensearch"
```

Three decisions worth knowing:

- **REST, not a vendor client.** The bulk endpoint is stable across OpenSearch and Elasticsearch, so a
  host already running either does not pull in a second version-sensitive client library.
- **Buffered.** One round trip per record would make the sink the slowest part of every request. Records
  are flushed when the batch fills, on an explicit `flush()`, and on close.
- **A failed flush is reported, not retried forever.** An OpenSearch outage would otherwise become an
  unbounded memory leak, which is a worse failure for a library that must never take its host down. The
  pipeline records the store failure and carries on.

An index template ships with the module and is applied on startup unless `apply-index-template: false`.
It maps `actor`, `action`, `resource`, `outcome`, `traceId` and friends as keywords, so a dashboard can
aggregate without guessing at dynamic mappings, and keeps request and response bodies out of the index
(`"index": false`) since they are for reading, not searching.

## PII Discovery

Masking protects a record, but it cannot tell you that a field nobody considered is carrying PAN numbers.
`GET /internal/audit-logs/pii-report` scans recent records and reports what identifiers are actually stored,
and in which fields.

```bash
curl -H "X-Audit-Api-Key: $AUDIT_API_KEY" \
  "localhost:8080/internal/audit-logs/pii-report?limit=500"
```

```json
{
  "recordsScanned": 500,
  "counts": { "PAN": 12, "UPI": 340 },
  "fields": {
    "requestBody": { "PAN": 12 },
    "tags.customer": { "UPI": 340 }
  },
  "truncated": true
}
```

It uses the same patterns and the same Verhoeff/Luhn validation as the masker, so a report never claims an
identifier the masker would have left alone. `truncated` says the scan stopped at the limit with more records
available; the scan is capped at 5,000 records so the endpoint cannot be used to read the whole table.

Run it after a deployment, and after changing masking configuration. A non-zero count is either a field to add
to `masking.additional-fields`, or a payload the application should stop logging.

## Value-Based Masking

Field-name masking redacts a value when its *key* looks sensitive. That leaves the case that matters most
for an audit log: a PAN, an Aadhaar number or a card number sitting in a free-text field — a note, an
error message, a callback URL, a form body — where the key is innocent and the value would be stored for
the whole retention period, in the one log built to be read widely and shipped to a SIEM.

Value masking scans string **values** and replaces the identifiers it finds, keeping a marker that says
what was found:

| Kind | Shape | Confirmed by |
|---|---|---|
| `PAN` | five letters, four digits, one letter | pattern |
| `AADHAAR` | twelve digits | **Verhoeff checksum** |
| `CARD` | thirteen to nineteen digits | **Luhn checksum** |
| `IFSC` | four letters, `0`, six alphanumerics | pattern |
| `UPI` | `local@handle`, including email addresses | pattern |

The checksums are the point: an order id or timestamp that happens to be twelve digits is left alone, so
masking can be on by default without making records unreadable.

```yaml
audit:
  logging:
    masking:
      value-kinds: [PAN, AADHAAR, CARD, IFSC, UPI]   # default: all five
```

```text
before:  {"note": "customer ABCDE1234F paid by card 4111111111111111"}
after:   {"note": "customer [MASKED:PAN] paid by card [MASKED:CARD]"}
```

Non-JSON bodies (form posts, plain text) are value-masked too, since they are never parsed as JSON and
would otherwise pass through untouched.

## Normalized Fields and CloudEvents

Every record carries four fields that a SIEM or an auditor asks first, so a query does not have to know
which module produced the record:

| Field | Derived from | Example |
|---|---|---|
| `actor` | `principalName`; left null when the source does not capture identity | `alice` |
| `action` | `method` | `POST` |
| `resource` | `url` | `/orders/42` |
| `outcome` | `DENIED` for an authorization denial, `FAILURE` for an error status or error type, `SUCCESS` for a 2xx/3xx, else `UNKNOWN` | `SUCCESS` |

Derivation happens once, in the pipeline, **before masking** and before the store — so the fields are
computed from the real values and are then masked like any other field. A source that knows better sets
the field explicitly and the derivation leaves it alone. A fact the record does not carry stays `null`:
the library never writes `anonymous` on behalf of a source that does not capture identity, because an
auditor could not then tell "really unauthenticated" from "not recorded".

### CloudEvents

`CloudEventEnvelope` wraps any record in a [CloudEvents 1.0](https://cloudevents.io/) JSON envelope, so an
event router, a Kafka bridge or a serverless platform can consume the trail without a bespoke mapping:

```json
{
  "specversion": "1.0",
  "id": "6f1c…",
  "source": "urn:audit:orders",
  "type": "io.github.puneet-swarup.audit.auth.login.success",
  "time": "2026-12-06T10:30:15.000Z",
  "datacontenttype": "application/json",
  "subject": "corr-1",
  "traceparent": "00-4bf9…-00f0…-01",
  "data": { "...the record, unchanged..." }
}
```

The record is carried verbatim under `data`, so a consumer reading the flat JSON keeps working. The
event `id` is derived from the record's own identity, so a retried or replayed record keeps one id and a
router can deduplicate on it.

### JSON Schema

`schema/audit-log-record-v3.schema.json` ships on the classpath, so a consumer can validate what it
receives instead of trusting it. The record is written with every field present, so an unknown value is
`null` rather than absent — the schema allows that:

```java
JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
    .getSchema(AuditLogRecord.class.getResourceAsStream("/schema/audit-log-record-v3.schema.json"));
```

The schema is pinned to the code by a test that fails if a record field is missing from the schema or a
schema property is never written.

## Named API Keys

One shared key means no per-operator identity — a read of the trail could only be attributed to a client
address. Named keys fix that, and let one client be rotated without breaking the others.

```yaml
audit:
  logging:
    internal:
      keys:
        - id: puneet-laptop
          key: ${AUDIT_KEY_PUNEET}
        - id: soc-dashboard
          key: ${AUDIT_KEY_SOC}
```

The `id` is recorded as the `principalName` on every `AUDIT_ACCESS` record, so the trail says *who* read it:

```json
{ "type": "AUDIT_ACCESS", "principalName": "soc-dashboard", "clientIp": "203.0.113.7" }
```

Every configured key is compared in constant time and the loop does not stop at the first match, so timing
reveals neither which key was presented nor how many exist. When `keys` is empty the single `api-key` still
works and the caller is recorded as `api-key`, so existing deployments are unaffected.

Rotating a key is adding the new one, waiting for clients to move, then removing the old one — no coordinated
cutover.

## Hardening the Internal Endpoint

`/internal/audit-logs` reads the same store the application writes to, so it is treated as an
operator surface rather than an API: it is key-protected (fail-secure when no key is set), and three
further limits apply.

| Setting | Default | What it prevents |
|---|---|---|
| `audit.logging.internal.max-page-size` | `200` | One request pulling the whole table into memory |
| `audit.logging.internal.rate-limit.enabled` | `true` | A key in a loop draining the audit trail |
| `audit.logging.internal.rate-limit.requests` / `.window` | `60` / `1m` | — |
| `audit.logging.internal.audit-access` | `true` | Someone reading the audit log leaving no trace |

A caller asking for more than the page cap is served at the cap rather than rejected, so a legitimate
script still gets usable data. A caller over the rate limit gets `429` with a `Retry-After` header.
The limit is tracked per **client address** — the API key is one deployment-wide secret, so keying on
it would add no isolation, and any digest of it would be a fingerprint of the credential in the logs.
Unauthenticated requests are rejected with `401` before the limiter sees them, so they cannot consume
another caller's budget.

Behind a proxy every caller shares the proxy's address. Set `audit.logging.internal.trusted-proxies` to
the proxy ranges (CIDR or exact addresses) and the right-most untrusted `X-Forwarded-For` hop is used
instead; a forwarded header from an untrusted peer is ignored, so a caller cannot choose its own
identity. The tracking map is bounded: when it is full of live windows a new caller is refused rather
than evicting someone else's counter, so address churn cannot reset a legitimate budget.

The protected-path match strips path parameters (`;jsessionid=...`), duplicate slashes and a trailing
slash before comparing, because the container serves `/internal/audit-logs;jsessionid=x` from the same
endpoint and comparing the raw URI let those forms through unauthenticated.

Reading the trail writes an `AUDIT_ACCESS` record — the one action someone holding the API key would
most want to hide — carrying the client address, the correlation id, the result count and the total in
its tags. The internal endpoint is excluded from inbound capture by default, so one read is one record
rather than two.

```yaml
audit:
  logging:
    internal:
      api-key: ${AUDIT_API_KEY}
      max-page-size: 200
      trusted-proxies: ["10.0.0.0/8"]
      audit-access: true
      rate-limit:
        enabled: true
        requests: 60
        window: 1m
```

## Messaging

HTTP capture works because every request passes one filter. A message has no single entry point — listeners are
ordinary methods called by a container that varies by broker — so message capture is two explicit calls:

```java
@KafkaListener(topics = "orders")
public void onOrder(String payload) {
  MessageAudit audit = messageAudit.begin("orders", payload);
  try {
    handle(payload);
    audit.success();
  } catch (RuntimeException ex) {
    audit.failure(ex);
    throw ex;
  }
}
```

The record carries `type=MESSAGE_CONSUMED`, `action=CONSUME`, `resource=<topic>`, the payload masked and
truncated, and the topic and message id as tags.

**Why explicit rather than an aspect.** An `@KafkaListener` aspect would capture the common case and silently
miss the rest — manually configured containers, batch listeners, `@JmsListener`, plain `MessageListener` beans.
Two calls are honest about what is covered and work everywhere. A listener that calls neither leaves a gap
rather than a wrong record, which is visible instead of misleading.

## Micronaut

`api-audit-logging-micronaut` brings the same record contract to a Micronaut application, built on the
framework-neutral model rather than a reimplementation of it.

```gradle
implementation "io.github.puneet-swarup:api-audit-logging-micronaut"
```

```yaml
audit:
  logging:
    enabled: true
    service-name: orders
    capture-bodies: false          # bodies are the expensive part; off by default
    capture-headers: true
    max-body-size: 8192
    capture-outbound: true
    excluded-paths: ["/health", "/health/**"]
```

| Bean | What it does |
|---|---|
| `AuditLogServerFilter` | captures inbound requests: method, path, status, duration, correlation id, trace id |
| `AuditLogClientFilter` | captures outbound client calls and propagates `X-Correlation-Id` |
| `AuditRecordFactory` | builds the same `AuditLogRecord` the Spring adapter writes, enriched and value-masked |
| `InMemoryAuditLogStore` | the default store: bounded, searchable, and explicitly not a production store |

Records are identical in shape to the Spring adapter's — same fields, same `actor`/`action`/`resource`/
`outcome` enrichment, same value masking — so one SIEM mapping reads both.

**What this adapter does not do, deliberately:** sampling, retention, the internal query endpoint, the hash
chain and the database sinks. Those need a storage backend and a web surface that belong to the application;
the adapter captures and hands records to whatever `AuditLogStore` bean the application provides. Replace the
in-memory store by declaring your own.

## Trace Correlation

Every record carries the distributed-tracing identifiers, so an audit search can pull every audited
action from one request and an APM trace can be joined to the audit trail.

| Record field | Source | Meaning |
|---|---|---|
| `traceId` | the `traceId` MDC entry, else the `traceparent` header | the trace the request belongs to |
| `spanId` | the `spanId` MDC entry only | the span that actually served the request |
| `parentSpanId` | the `traceparent` header | the **caller's** span, when it was propagated |

The three are resolved **as a set**, never individually: mixing a trace id from one source with a span
id from another would produce a pair belonging to two different traces. So `spanId` is filled only when
the host is instrumented (Micrometer Tracing and most bridges put it in the MDC), and `parentSpanId`
only when the header's trace id agrees with the recorded one. A service that merely propagates context
therefore records `traceId` and `parentSpanId` and leaves `spanId` empty — which is honest, rather than
attributing the caller's span to itself.

Values are validated before use: exactly 32 or 16 lowercase hex characters, all-zero rejected, the
`traceparent` version and flags checked. A malformed identifier is dropped rather than written, because
a wrong trace id is worse than none.

The identifiers are captured when the request enters the audit filter and pinned to it, so an inner
tracing filter that clears the MDC later cannot empty them.

The fields are persisted by every store: the JSON sinks (Kafka, file) carry them automatically, the JPA
entity maps them, and the JDBC store inserts and reads them. `schemaVersion` is now `2`.

**Upgrading an existing database:** run the migration before rolling out, because the insert writes the
new columns.

```text
db/audit-migrations/<vendor>/V1004__audit_log_trace_columns.sql
```

This applies to JPA deployments too, unless you let Hibernate manage the schema (`ddl-auto=update` or
`create`); with `validate` or `none` the columns must come from the migration. Flyway users of this
library pick it up automatically when `audit.logging.flyway.enabled=true`. The migration also adds an
index on `trace_id`, because "everything that happened in this trace" is the query it exists for.

## Security Events

The library cannot see who logged in, who was refused, or who was denied access — HTTP capture alone
records an anonymous request. Add `api-audit-logging-security` and those events become audit records
alongside your API traffic, with no code in your controllers.

```gradle
implementation "io.github.puneet-swarup:api-audit-logging-security"
```

| Event | Record `type` | What it answers |
|---|---|---|
| Interactive login (form, basic) | `auth.login.success` | Who signed in, with which mechanism |
| Failed authentication | `auth.login.failure` | Who failed and why (`errorType` is the exception) |
| Authorization denied (web or `@PreAuthorize`) | `auth.authz.denied` | Who was refused, on which URL or method |
| Logout | `auth.logout` | Who signed out |
| Session fixation | `auth.session.fixation` | Session id changed during login — a hijack signal |

Configuration:

```yaml
audit:
  logging:
    security:
      enabled: true                 # default
      capture-session-events: true  # default
      capture-token-authentication: false  # default: a resource server authenticates every request
```

Three behaviours worth knowing, each a deliberate choice:

- **Only the interactive login is recorded.** Spring Security publishes `AuthenticationSuccessEvent`
  from the provider and `InteractiveAuthenticationSuccessEvent` from the filter for the same login;
  auditing both would double every login.
- **Bearer/JWT authentication is off by default.** A resource server authenticates on *every* request,
  so recording those as logins would bury the real ones. Enable it only if your tokens are long-lived
  and each one is a meaningful event.
- **Denial records carry an inferred status**, `403` (or `401` when the principal is anonymous), tagged
  `statusInferred=true`, with `errorType=AuthorizationDenied` and the underlying result in an
  `authorizationResult` tag. The event is published before the response is written, so the real status
  is not yet available and is not invented silently.
- **OAuth2/OIDC logins are recorded**, like form and basic logins: they happen once per session, and are
  tagged `authMechanism=oauth2`. Only bearer-token and JWT authentications are skipped by default,
  because a resource server authenticates on every request.
- **Token failures follow the same switch.** With `capture-token-authentication: false`, an invalid
  bearer token does not write a record per request; enable it if you want those failures audited.

Records go through the same pipeline as everything else: masked, sampled and written to whichever store
you configured. A failed login therefore lands in the same table as the API call it preceded, sharing
the correlation ID when the audit filter ran first in the chain.

A runnable example lives in `api-audit-logging-examples` (`security/SecurityEventsExample`): two users,
form login, a `@PreAuthorize` endpoint, and the `curl` sequence to see all four record types.

## Demo App Profiles

The sample app includes profiles that show the same API capture flow with different sinks:

```powershell
.\gradlew.bat :api-audit-demo-app:bootRun --args="--spring.profiles.active=jpa"
.\gradlew.bat :api-audit-demo-app:bootRun --args="--spring.profiles.active=jdbc"
.\gradlew.bat :api-audit-demo-app:bootRun --args="--spring.profiles.active=memory"
.\gradlew.bat :api-audit-demo-app:bootRun --args="--spring.profiles.active=kafka"
.\gradlew.bat :api-audit-demo-app:bootRun --args="--spring.profiles.active=path-controls"
.\gradlew.bat :api-audit-demo-app:bootRun --args="--spring.profiles.active=path-based"
.\gradlew.bat :api-audit-demo-app:bootRun --args="--spring.profiles.active=sampling"
```

The `jpa`, `jdbc`, `memory`, and `path-based` profiles expose `/internal/audit-logs` because they
have searchable stores. The `kafka` profile publishes records to Kafka only; use
`KAFKA_BOOTSTRAP_SERVERS` to point it at a broker. The `path-based` profile demonstrates
zero-code-change auditing against an unannotated controller; see the
[demo app README](api-audit-demo-app/README.md) for the full endpoint map.

Useful demo endpoints:

| Endpoint | What it demonstrates |
|---|---|
| `/api/v1/hello` | Method-level inbound capture |
| `/api/v2/hello` | Class-level inbound capture |
| `/api/v1/echo` | POST body capture and masking path |
| `/api/v1/multi-hop` | Inbound plus outbound RestTemplate correlation |
| `/api/v1/demo/feign` | Feign outbound capture |
| `/api/v1/demo/webclient` | WebClient outbound metadata capture |
| `/api/v1/demo/restclient` | RestClient outbound capture |
| `/api/v1/demo/http-interface` | HTTP interface client backed by audited RestClient |
| `/api/v1/demo/no-audit/ping` | Path exclusion when `path-controls` profile is active |
| `/api/v1/path-audited/hello` | Path-based capture with no annotation (`path-based` profile) |
| `/api/v1/path-audited/metadata/ping` | `METADATA_ONLY` capture mode (`path-based` profile) |
| `/api/v1/path-audited/body-only/echo` | `BODY_ONLY` capture mode (`path-based` profile) |
| `/api/v1/path-audited/mutations` | Method-scoped rule, POST/PUT only (`path-based` profile) |
| `/api/v1/path-audited/orders/42` | Regex matcher rule (`path-based` profile) |

Set `DEMO_DOWNSTREAM_BASE_URL` or `DEMO_DOWNSTREAM_STATUS_URL` when you want the outbound examples to
call a real local service instead of the placeholder URL.

For cross-service trace examples using `X-Correlation-ID`, see the
[Multi-Service Correlation Guide](docs/multi-service-correlation-guide.md).

## Comprehensive Examples

The [`api-audit-logging-examples`](api-audit-logging-examples/README.md) module is a runnable
cookbook covering every option and feature: annotation and path-based capture, all rule options,
capture modes, masking, custom policies, custom maskers, sampling, every storage sink, and every
outbound client. Start there when integrating the library into a production service.

## Configuration Reference

All properties use the `audit.logging` prefix.

| Property | Default | Description |
|---|---:|---|
| `audit.logging.enabled` | `true` | Globally enable or disable audit logging |
| `audit.logging.async.core-pool-size` | `5` | Core threads in the audit executor |
| `audit.logging.async.max-pool-size` | `20` | Maximum threads in the audit executor |
| `audit.logging.async.queue-capacity` | `1000` | Queue size before rejection policy applies |
| `audit.logging.async.rejection-policy` | `CALLER_RUNS` | `CALLER_RUNS`, `DISCARD_OLDEST`, `DISCARD`, or `ABORT` |
| `audit.logging.capture.max-body-size` | `1048576` | Maximum body bytes copied into an audit record; larger bodies are still delivered in full, only the captured copy is capped |
| `audit.logging.capture.max-header-size` | `20000` | Maximum serialized request/response header bytes copied into an audit record |
| `audit.logging.capture.included-paths` | `["/**"]` | Ant-style inbound paths allowed for capture |
| `audit.logging.capture.excluded-paths` | `[]` | Ant-style inbound paths skipped before request/response wrapping |
| `audit.logging.feign-error.enabled` | `false` | Capture Feign error responses through an error decoder wrapper |
| `audit.logging.flyway.enabled` | `false` | Add the library's vendor-specific migration path to Flyway |
| `audit.logging.cleanup.enabled` | `false` | Enable scheduled retention purge across all retention-capable stores |
| `audit.logging.cleanup.days` | `30` | Retention period for cleanup |
| `audit.logging.cleanup.cron` | `0 0 2 * * *` | Spring cron expression for cleanup |
| `audit.logging.storage.memory.max-records` | `10000` | Maximum records retained by the in-memory store; the oldest are evicted |
| `audit.logging.storage.type` | module default | Prefer one built-in storage module: `jpa`, `jdbc`, or `memory`; use `kafka` together with Kafka settings |
| `audit.logging.kafka.enabled` | `false` | Enable Kafka as the audit sink when the Kafka module is present |
| `audit.logging.kafka.topic` | `api-audit-logs` | Kafka topic for audit records |
| `audit.logging.kafka.dead-letter-topic` | none | Topic for records that fail after retries |
| `audit.logging.kafka.retries` | `2` | Retries for a failed Kafka publish before DLQ |
| `audit.logging.kafka.retry-backoff-ms` | `500` | Delay between Kafka publish retries |
| `audit.logging.internal.api-key` | none | API key for `/internal/audit-logs`; blank means fail-secure |
| `audit.logging.masking.additional-fields` | `[]` | Extra JSON field names to redact |
| `audit.logging.policies.annotation.enabled` | `true` | Evaluate the `@AuditLog` annotation policy |
| `audit.logging.policies.path-based.enabled` | `false` | Enable configuration-driven path auditing |
| `audit.logging.policies.path-based.rules[*].pattern` | none | Path pattern to match (required per rule) |
| `audit.logging.policies.path-based.rules[*].matcher` | `ANT` | `ANT` or `REGEX` |
| `audit.logging.policies.path-based.rules[*].audit` | `true` | `false` creates an explicit skip rule |
| `audit.logging.policies.path-based.rules[*].methods` | `[]` | HTTP methods the rule applies to; empty means all |
| `audit.logging.policies.path-based.rules[*].description` | derived | Description stored on matched records |
| `audit.logging.policies.path-based.rules[*].capture` | `FULL` | `FULL`, `METADATA_ONLY`, or `BODY_ONLY` |
| `audit.logging.policies.path-based.rules[*].tags` | `{}` | Custom key/value dimensions attached to records |
| `audit.logging.sampling.enabled` | `false` | Enable sampling of successful records |
| `audit.logging.sampling.sample-rate` | `1.0` | Fraction of non-error records to store (0.0–1.0) |
| `audit.logging.sampling.always-capture-errors` | `true` | Always store error records regardless of sample rate |
| `audit.logging.webclient.capture-bodies` | `false` | Capture (and re-publish) WebClient response bodies |
| `audit.logging.file.path` | `audit.log` | Destination file for the JSON-lines sink (`storage.type=file`) |

### Body Capture Limits

`audit.logging.capture.max-body-size` bounds what an audit record can hold, in both directions:

- **Responses** are written through to the client as the application produces them, while a copy of at
  most `max-body-size` bytes is retained for the record. A 200 MB download on an audited path costs
  `max-body-size` of heap, not 200 MB. When the body is larger, the record ends with a marker:
  `[TRUNCATED: response body was 209715200 bytes, only the first 1048576 bytes were captured]`.
- **Requests** with a declared `Content-Length` up to `max-body-size` are kept in full. Anything larger,
  and any body whose length is not declared at all (chunked transfer encoding, or HTTP/2 without
  `Content-Length`), is read through a tee that copies at most `max-body-size` bytes as the application
  reads. The application always receives the complete body; the record keeps a prefix and ends with:
  `[TRUNCATED: request body was at least 52428800 bytes, only the first 1048576 bytes were captured]`.

The tee exists because a client controls the declared length, so "trust `Content-Length` or skip the
body" was the wrong choice: it lost the body for every chunked and HTTP/2 request. A prefix that is
bounded is more useful than nothing, and the heap cost is still capped by `max-body-size`.

One consequence: the capture is a prefix of what the *application read*, not of what the client sent.
If no body bytes pass through the wrapper — a body larger than the limit, or of undeclared length, that
the application never reads — the record says
`[REQUEST BODY NOT CAPTURED: no body bytes passed through the audit wrapper]` rather than inventing
content. For an async request, where the body is read after the filter returns, the marker says so
instead.

Form-encoded bodies within the limit are recorded as a decoded `k=v&k=v` reconstruction from the
parameter map, because the container parses those parameters off the request stream. A form body that
is oversized or of undeclared length still goes through the tee, so the cap applies to it too.

The intent is that enabling auditing on an endpoint can never turn a large upload or download into an
out-of-memory risk. If you need the full body of a specific endpoint, raise `max-body-size` for that
service and keep the endpoint out of the audit rules otherwise.

**Behaviour change when upgrading:** the response is now committed as it is written rather than at the
end of the request. A controller that fails halfway through writing a body has already sent those bytes,
so the container cannot replace the response with an error page — the client sees the truncated body
with the original status. That matches an unwrapped response; it differs from the previous buffered
behaviour on audited paths. A truncated response body in a record is not valid JSON: it ends with the
`[TRUNCATED: ...]` marker by design.

### Path Controls

Path controls apply to inbound Spring MVC capture before the servlet request and response are
wrapped. Exclusions win over inclusions.

```yaml
audit:
  logging:
    capture:
      included-paths:
        - /api/**
      excluded-paths:
        - /actuator/**
        - /internal/**
```

This is useful when a service wants the audit library enabled broadly but still wants to avoid
health checks, internal operational endpoints, static assets, or any route whose payload should
never be copied into an audit record.

The demo app includes a `path-controls` profile that captures `/api/**` but skips
`/api/v1/demo/no-audit/**`.

### Metrics

When Micrometer and a `MeterRegistry` are present, the auto-configuration publishes low-cardinality
audit metrics:

| Meter | Type | Tags | Meaning |
|---|---|---|---|
| `api.audit.records.saved` | counter | `type` | Records successfully saved or published |
| `api.audit.records.failed` | counter | `type`, `exception` | Records that failed during masking or storage |
| `api.audit.store.duration` | timer | `type` | Time spent handing a record to the active store |

The library does not tag metrics by URL, correlation ID, headers, or payload fields. That keeps
metrics useful without creating high-cardinality pressure in production monitoring systems.

## Internal Search Endpoint

When the active storage module implements `AuditLogSearchStore`, the starter exposes:

```http
GET /internal/audit-logs?correlationId=abc&type=INCOMING&method=GET&httpStatus=200
GET /internal/audit-logs?tagKey=module&tagValue=payments
X-Audit-Api-Key: your-secret
```

The endpoint is fail-secure. If `audit.logging.internal.api-key` is missing or blank, requests are
blocked.

Supported filters are `correlationId`, `start`, `end`, `type`, `url`, `serviceName`, `method`,
`httpStatus`, `clientIp`, `principalName`, `errorType`, `tagKey`, and `tagValue`. Date filters use
ISO date-time values. Use `tagKey` alone to match any record carrying that tag, or `tagKey` with
`tagValue` to match an exact key/value pair. The JPA, JDBC, and memory stores all honor the same
filter contract.

The underlying `AuditLogSearchStore` SPI is framework-neutral: it accepts an `AuditLogQuery` and
returns an `AuditLogPage`, so a custom store never needs to depend on Spring Data. HTTP pagination
is handled at the web layer. If you maintain a custom store and are upgrading from an earlier
version, see the [SPI Migration Guide](docs/spi-migration-guide.md).

Common log types are `INCOMING`, `INCOMING_ERROR`, `OUTGOING`, `OUTGOING_ERROR`, and
`OUTGOING_TRANSPORT_ERROR`. Transport errors represent outbound calls that failed before an HTTP
response was available, such as connection, DNS, timeout, or TLS failures.

The library also ships Spring Boot configuration metadata, so IDEs can suggest the
`audit.logging.*` properties and known values such as `audit.logging.storage.type`.

Because this endpoint can expose audit data, read the
[Internal Endpoint Security Guide](docs/internal-endpoint-security-guide.md) before enabling it in
production. The built-in API key is a fail-secure guard, but production systems should still protect
the endpoint with network controls, Spring Security, gateway rules, TLS, and secret rotation.

## Payload Masking

Masking runs before any storage backend receives a record, so every sink benefits automatically.
The default implementation, `JsonTreePayloadMasker`, parses the payload and masks sensitive fields
by walking the JSON tree. It correctly handles nested objects and arrays, masks values of any type
(string, number, boolean), and never corrupts payloads that contain commas, braces, or quotes.
Payloads that are not JSON (for example XML or form data) are left unchanged rather than rejected.

Built-in fields include `password`, `token`, `cvv`, `cardNumber`, `secret`, and `authorization`.
Matching is case-insensitive and by containment, so `card` matches both `cardNumber` and `debitCard`.

Add domain-specific fields as needed:

```yaml
audit:
  logging:
    masking:
      additional-fields:
        - otp
        - nationalId
        - pin
```

To use a custom redaction strategy, register a `PayloadMasker` bean. It replaces the default
JSON-tree masker automatically:

```java
@Bean
PayloadMasker payloadMasker() {
  return payload -> myRulesEngine.redact(payload);
}
```

## Testing

Disable audit logging in host integration tests when audit persistence is not part of the scenario:

```java
@SpringBootTest
@TestPropertySource(properties = "audit.logging.enabled=false")
class ApplicationIntegrationTest {
}
```

For tests that need audit behavior without a database, use `api-audit-logging-storage-memory`.

To assert that your endpoints produce the audit records you expect, add `api-audit-logging-test` and
use `@EnableAuditLoggingTest`:

    @SpringBootTest
    @AutoConfigureMockMvc
    @EnableAuditLoggingTest
    class PaymentAuditTest {

      @Autowired MockMvc mockMvc;
      @Autowired CapturedAuditLogs auditLogs;

      @Test
      void capturesIncoming() throws Exception {
        mockMvc.perform(get("/api/v1/payments/42"));
        auditLogs.single().hasType("INCOMING").hasMethod("GET").hasStatus(200);
      }
    }

`CapturedAuditLogs` records every published audit event (no database needed); `AuditLogAssertions`
offers fluent checks (`hasType`, `hasMethod`, `hasStatus`, `hasTag`, `requestBodyContains`, and more).
