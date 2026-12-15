### [Unreleased]

- Added `docs/known-limitations.md`: every known gap with what it is, why it exists and what would close it —
  the missing HTTP-level test for the Micronaut adapter and its netty cause, the absence of erasure and
  multi-tenancy, per-instance rate limiting, the limits of pattern-based masking, the deliberately incomplete
  Micronaut adapter, explicit message capture, the single-role endpoint, checkpoint custody, the two sinks
  tested against fakes, and the two modules at the coverage floor. These reasons were previously only in pull
  request descriptions, which a reader of the library never sees

### [5.7.0] - 2026-12-14

**Message consumption is now auditable**, and the Micronaut adapter has a wiring test.

- Added `MessageAudit`, which records the consumption of a message: type, topic, masked and truncated payload,
  duration, and the failure when the listener throws. Deliberately two explicit calls rather than an aspect,
  because a listener has no single entry point across brokers and a partial aspect would silently miss the
  cases it did not anticipate
- Added a wiring test for the Micronaut adapter: a real `ApplicationContext` is started and asked for its
  beans, and the filters are invoked with real request objects. It does not start an HTTP server — the Spring
  Boot BOM and the Micronaut platform disagree about netty, which is a build problem to solve separately

### [5.6.0] - 2026-12-14

**The library is no longer Spring-only.** A Micronaut adapter ships on the framework-neutral model, writing the
same records the Spring adapter writes.

- Added `api-audit-logging-micronaut`: an adapter built on the framework-neutral model, capturing inbound and
  outbound HTTP as the same record shape the Spring adapter writes — same fields, same enrichment, same value
  masking — so one SIEM mapping reads both. Ships a bounded in-memory store as the default and leaves sampling,
  retention, the internal endpoint, the hash chain and the database sinks to the application
- Moved the W3C `traceparent` parsing into the model (`TraceIds`), so both adapters accept and reject exactly
  the same headers instead of each reimplementing the rules

### [5.5.0] - 2026-12-14

**A structural release.** The framework-neutral part of the library is now its own module, and the BOM finally
covers every published artifact.

- Fixed the BOM, which was missing four published modules: `security`, `storage-opensearch`, `storage-s3` and
  `verify`. A consumer importing the platform and omitting a version for any of them got a resolution failure.
  A CI check now fails when a published module is absent from the BOM
- Extracted `api-audit-logging-model`, a module with no Spring dependency: the audit record, hash chain,
  enrichment, value masking and PII scanning, CloudEvents envelope, checkpoints and the framework-neutral SPI
  and query types. Packages are unchanged, and core depends on it with `api`, so no import and no build file
  changes for a consumer. This is groundwork for adapters outside Spring Boot, and it makes the record contract
  testable without a container: 63 tests moved with the code and now run without an application context

### [5.4.0] - 2026-12-13

**The pipeline is now observable.** Buffered sinks flush on a timer, and the health endpoint reports
what is waiting to be written.

- Added an Actuator health indicator, registered when Actuator is present: it reports the store handling
  records and how many are waiting to be written. A buffered count that grows without bound is the earliest
  sign a sink is failing. A failing sink does not mark the application DOWN, because the pipeline is designed
  to survive one
- Added a scheduled flush for buffered sinks: `audit.logging.flush.interval` (30s by default) writes a partial
  batch instead of waiting for the next record or for shutdown, so the last records before an incident do not
  sit in memory on a quiet service. A failed flush is logged and retried on the next tick
- Added `AuditFlushable`, which the OpenSearch and S3 sinks implement, so the timer and any health check can
  see what is buffered

### [5.3.0] - 2026-12-13

**The trail can now be audited and attributed.** A report says what personal identifiers it is actually
storing, and named keys say who read it.

- Added named API keys for the internal endpoint: each key carries an `id` that is recorded as the
  `principalName` of every `AUDIT_ACCESS` record, so a read of the trail can be attributed to a person or
  system rather than to "the API key". Rotation is add-then-remove, without breaking every client at once.
  The single `api-key` still works and is recorded as `api-key`
- Added `GET /internal/audit-logs/pii-report`, which scans recent records and reports the personal identifiers
  actually being stored and in which fields, using the same patterns and checksums as the masker. It answers
  the question a data-protection review asks, and surfaces fields nobody thought to mask. The scan is capped
  and reports whether it was truncated

### [5.2.0] - 2026-12-07

**The integrity claim becomes provable by someone else.** A verifier command checks an export, and signed
checkpoints make truncation detectable — closing the caveat every release note has carried since 5.0.0.

- Added `api-audit-logging-verify`, a runnable command that verifies an exported NDJSON trail and reports
  where the chain broke, with exit codes meant for a script (0 verified, 1 broken, 2 unreadable). It exists
  because proving the chain needs code today, and the person who has to rely on the audit trail does not
  write Java
- Added signed checkpoints: an Ed25519 signature over the record count and chain head, verified with only the
  public key. The hash chain cannot detect truncation of the newest records; a checkpoint makes it detectable
- The verifier accepts `--checkpoint` and `--public-key`, reports `TRUNCATED` when the export contradicts the
  checkpoint, and verifies the signature when a key is supplied (content-only otherwise, and says so)
- Fixed `AuditLogRecord` having no default constructor, so it could not be deserialized from the JSON the
  library writes. Anyone reading records back — a verifier, a consumer, an import job — hit this

### [5.1.0] - 2026-12-07

**The library can now archive, and the security module tells the truth about OIDC.**

- Added `api-audit-logging-storage-s3`: audit records are archived to a bucket as newline-delimited JSON, one
  object per batch under a date/hour prefix, so long-term retention does not need a search cluster sized for
  it. The AWS SDK is `compileOnly` so a host that does not enable the sink does not carry it; a custom
  endpoint enables path-style access for MinIO and LocalStack

- Fixed the security module tagging an OAuth2/OIDC login as `authMechanism=token`, which contradicted the
  README: OIDC logins are interactive and are now tagged `oauth2`
- Added tests for the cases that were only claimed: a JWT authentication skipped by default and recorded
  when enabled, a JWT failure skipped, and two `FilteredClassLoader` tests that fail if the servlet or
  spring-security-web guard is removed from the security auto-configuration

### [5.0.0] - 2026-12-06

**The record becomes evidence.** Records are linked into a SHA-256 hash chain, so altering or deleting one
is detectable by anyone holding them; identifiers found in values are masked, so the log stops becoming a
store of PAN and Aadhaar numbers; and a sink exists where operators actually search.

A major version because the record contract changed shape (`schemaVersion` 4, two new chain fields) and the
`AuditLogStore` bean is now the chaining decorator.

- Added tamper evidence: records are linked into a SHA-256 hash chain (`recordHash` mixed with
  `previousHash`) by a store decorator, so altering or removing a stored record breaks every record after
  it. `AuditChain.verify(records)` reports the first broken link. Chaining follows write order and is
  resumed from the newest stored record after a restart. The decorator is the `AuditLogStore` bean the
  application injects (`@Primary`), while the concrete store stays available under its own type; set
  `audit.logging.hash-chain=false` to inject the store directly. `schemaVersion` moves to 4, with
  `V1006__audit_log_chain_columns.sql` for all five vendors and a v4 JSON Schema published alongside v3

- Added `api-audit-logging-storage-opensearch`: records are bulk-indexed into a daily index through the
  OpenSearch REST API, which also works against Elasticsearch, with a shipped index template that maps
  the normalized fields as keywords and keeps payload bodies out of the index. Buffered with a bounded
  failure path: a failed flush is reported rather than retried without limit

- Added value-based masking: PAN, Aadhaar, card, IFSC and UPI identifiers are now redacted wherever they
  appear in a string value, not only under a sensitive key, so an identifier in a free-text field or a
  form body no longer lands in the audit store for the whole retention period. Aadhaar and card numbers
  are confirmed by their Verhoeff and Luhn checksums, so unrelated numbers are left readable. On by
  default; configure with `audit.logging.masking.value-kinds`

### [4.3.0] - 2026-12-06

**Records now describe the action, not just the request.** Every record carries who did it, to what and
whether it worked, in one shape across all three sources — and a CloudEvents envelope plus a JSON Schema
so a consumer can route and validate it without a bespoke mapping.

- Added `actor`, `action`, `resource` and `outcome` to every record, derived once in the pipeline from
  the principal, method, URL and status so a query is the same regardless of which module produced the
  record; a source that sets them explicitly is left alone, and a fact the record does not carry stays
  null rather than being filled with a sentinel. `schemaVersion` moves to 3
- Added `CloudEventEnvelope`, which wraps a record in a CloudEvents 1.0 JSON envelope with the record
  carried unchanged under `data` and the trace identifiers as an extension attribute
- Published `schema/audit-log-record-v3.schema.json` on the classpath. Tests fail if the schema and the
  record drift apart in either direction, and a validator test proves a minimal record and a fully
  populated one both validate — including the nulls the writer emits
- The JPA entity, the JDBC insert and the JDBC row mapper carry the four new columns, and
  `V1005__audit_log_normalized_columns.sql` (with an index on `outcome`) ships for all five vendors

### [4.2.0] - 2026-12-06

**A security release with a new capability.** The internal audit endpoint had an unauthenticated
bypass and no limits; audit records now also carry distributed-tracing identifiers.

- Hardened the internal audit endpoint: page size is capped at `audit.logging.internal.max-page-size`
  (200 by default), authenticated callers are rate limited per client address with a `429` and
  `Retry-After` (behind a proxy, set `trusted-proxies` so the real client is used), and reading the
  trail writes an `AUDIT_ACCESS` record carrying the client address and correlation id
- Fixed an unauthenticated bypass of the internal endpoint: the protected-path check compared the raw
  request URI, so `/internal/audit-logs;jsessionid=x`, `//internal/audit-logs` and a trailing slash were
  served without a key. The path is now normalized before the check
- The internal endpoint is excluded from inbound capture by default, so a read of the audit trail
  produces one `AUDIT_ACCESS` record rather than an `INCOMING` record as well
- Added `traceId`, `spanId` and `parentSpanId` to every audit record. They are resolved as a set from
  the MDC (Micrometer Tracing) and the W3C `traceparent` header, so a trace id from one source can
  never be paired with a span id from another: `spanId` comes only from the MDC and `parentSpanId` only
  from the header. Values are validated and the identifiers are pinned when the request enters the
  filter, so a later MDC clear cannot empty them
- `schemaVersion` moves to 2. The JPA entity and the JDBC insert and row mapper carry the three new
  columns, and `V1004__audit_log_trace_columns.sql` (with an index on `trace_id`) ships for H2, MySQL,
  Oracle, PostgreSQL and SQL Server. Existing databases, including JPA ones on `ddl-auto=validate` or
  `none`, must run that migration before upgrading

### [4.1.0] - 2026-12-05

**A new capability: authentication and authorization are now auditable.** HTTP capture alone recorded
anonymous requests — who logged in, who was refused, and who was denied were invisible.
- Added the `api-audit-logging-security` module: Spring Security authentication success, authentication
  failure, authorization denial (web and method security), logout and session-fixation events are now
  audited as `auth.login.success`, `auth.login.failure`, `auth.authz.denied`, `auth.logout` and
  `auth.session.fixation` records. Only the interactive login event is recorded, to avoid duplicating
  every login; token authentication is opt-in because a resource server authenticates every request.
  Denials record an inferred 403/401 tagged `statusInferred=true` because the event is published before
  the response is written; OAuth2/OIDC logins are recorded like any interactive login, while
  bearer/JWT authentications and their failures are skipped unless `capture-token-authentication` is
  enabled
- Added `AuditLogStore.saveAll(...)` (a looping default, so existing custom stores are unaffected) and
  `BatchAuditLogStore`, a decorator that buffers records and writes them in one call. The JDBC store now
  issues a single `batchUpdate` per batch and the JPA store calls `saveAll`. Batching is opt-in: wrap
  the store in a `@Primary` bean as shown in the README, which keeps the store's search and retention
  interfaces intact
- Request bodies larger than `capture.max-body-size`, and bodies with no declared length (chunked,
  HTTP/2), are now captured as a bounded prefix through `TeeRequestWrapper` instead of being skipped
  entirely. The application still receives the complete body, and the record ends with
  `[TRUNCATED: request body was at least N bytes, only the first M bytes were captured]`; a tee'd body
  the application does not read before the filter returns is recorded as
  `[REQUEST BODY NOT CAPTURED: no body bytes passed through the audit wrapper]`
- Deprecated `AuditRequestAttributes.AUDIT_LOG_BODY_SKIPPED` (no longer set; removal in the next minor)
  rather than deleting it in a patch release
- Added a JaCoCo coverage gate to `check` with per-module line-coverage floors (default 0.60), and CI
  now uploads the coverage report as an artifact. The gate immediately found that
  `api-audit-logging-storage-jpa`, the default backend, sits at 0.39
- Added an end-to-end test that logs in over HTTP and asserts the resulting `auth.login.success` and
  `auth.login.failure` records in the configured store, so the pipeline wiring is proven rather than
  asserted

### [4.0.1] - 2026-12-03

- Fixed the unclosed YAML fence in the README payload-masking section; the `PayloadMasker` bean
  example is now its own fenced Java block, so the surrounding prose renders correctly on GitHub
- Aligned every documented dependency version with the current release (4.0.0) across the README,
  the Deployment Guide, the Kafka/SIEM Consumer Guide, the Path-Based Auditing Guide, and the demo
  app README
- Added the `api-audit-logging-bom` platform module, so consumers import one BOM and declare the
  modules without a version; the README now documents the BOM for both Gradle and Maven
- Added a *Check publishing secrets* preflight step to the Maven Central workflow so missing or
  malformed signing secrets fail in seconds with a named secret, plus a troubleshooting table in the
  publishing guide
- Added `scripts/set-publish-secrets.sh`, which prompts for the Maven Central token and signing key
  and sets all five Actions secrets in one run; the publishing guide now states that secret values
  are write-only and cannot be copied between repositories
- Added an *Inspect signing key* step to the Maven Central workflow: it reports armor completeness,
  line endings, the key id match and whether the key is passphrase-protected, and probes signing with
  the configured passphrase, all without printing key material
- Fixed the signing key diagnostics to reject a 16-character long key id or a 40-character
  fingerprint in `SIGNING_KEY_ID` up front: Gradle's signing plugin only resolves the 8-character
  short id and otherwise fails with the misleading `Could not read PGP secret key`
- Declared `pluginManagement` repositories in `settings.gradle` with Maven Central as a fallback, so a
  Plugin Portal hiccup no longer fails the build at configuration time
- Fixed a fail-open on the internal audit endpoint for applications deployed under a servlet context
  path: `AuditLogSecurityFilter` compared `getRequestURI()` (which includes the context path) against
  `/internal/audit-logs`, so a WAR at `/orders` served `/orders/internal/audit-logs` without any key
  check. Paths are now compared relative to the application
- Fixed the same context-path mismatch in `IncomingLoggingFilter`, where `included-paths`,
  `excluded-paths` and path-based rules such as `/api/**` silently stopped matching under a context path
- Fixed `IncomingLoggingFilter` calling `MDC.clear()` on completion, which discarded MDC entries the
  host application had set (trace ids, tenant, user); only the correlation ID key is now restored to
  its previous value
- Expanded `CONTRIBUTING.md` into build, test, style, pull-request and release guidance, including
  the release checklist and the two publishing traps that have cost release attempts (short key id,
  passphrase protection)
- Added a *Check Central Portal access* preflight step: it verifies that the token's account owns the
  groupId before the build and that the version is not already published, catching the failures that
  otherwise appear only as a `FAILED` deployment after a full build
- Updated the workflows to `actions/checkout@v5`, `actions/setup-java@v5` and
  `gradle/actions/setup-gradle@v6`, clearing the Node 20 deprecation, the `setup-java` deprecation and
  the `punycode` warnings, and moving to the newer Gradle cache layout
- Replaced the deprecated `ClientResponse.from(...)` with the instance-based `mutate()` in
  `WebClientAuditFilter`, and the deprecated `org.testcontainers.containers.KafkaContainer` with
  `org.testcontainers.kafka.KafkaContainer` in the Kafka integration test
- The *Check Central Portal access* step now prints the Portal's response body on a `403` or `404`, so
  a token/namespace mismatch is unambiguous from the log alone
- The namespace lookup in *Check Central Portal access* is now advisory: that endpoint is not part of
  the documented publisher API, so a `403` or `404` from it warns instead of blocking a release. Only
  a `401`, or a version already published on Maven Central, fails the run
- Bounded body capture. Responses are written through to the client while at most
  `capture.max-body-size` bytes are retained for the record, replacing `ContentCachingResponseWrapper`,
  which buffered the entire response in heap; oversized responses end with a `[TRUNCATED: ...]` marker
  naming the full size, and the old `[RESPONSE TOO LARGE: ...]` marker is gone. Request bodies are no
  longer buffered when they declare a `Content-Length` above the limit, or when they declare no length
  at all (chunked / HTTP/2), so a client cannot force an unbounded allocation; those records carry a
  `[REQUEST BODY NOT CAPTURED: ...]` marker instead of the previous `[REQUEST TOO LARGE: ...]`.
  PATCH request bodies are now captured as well
- Path-based decisions are memoised per (method, path), and the filter reuses its first decision when
  the annotation policy is disabled, so rules are no longer matched twice per request
- The in-memory store is bounded: `audit.logging.storage.memory.max-records` (default 10000) caps
  retention and evicts the oldest records. It also replaces `CopyOnWriteArrayList`, which copied the
  whole array on every save, with a lock-guarded deque
- **Observable output change:** the request-body markers are now
  `[TRUNCATED: request body was at least N bytes, only the first M bytes were captured]` and
  `[REQUEST BODY NOT CAPTURED: no body bytes passed through the audit wrapper]`, replacing the previous
  `[REQUEST BODY NOT CAPTURED: ...]` wording. Update any saved searches or dashboards that match on it.
  Bodies read through `getReader()` with no declared charset now decode as ISO-8859-1, matching the
  container, instead of UTF-8. Form-encoded bodies are recorded as a decoded `k=v&k=v` reconstruction
- Refreshed the roadmap: WebFlux inbound capture and the shipped Testcontainers coverage moved to
  Delivered, and the remaining items were re-scoped

### [4.0.0] - 2026-10-07

- **BREAKING:** Introduced the framework-neutral `AuditRequest` abstraction. `AuditPolicy.decide(...)` and `AuditDecisionEngine.decide(...)` now take an `AuditRequest` instead of `jakarta.servlet.http.HttpServletRequest`. Custom policies must update their `decide` signature (servlet requests are wrapped via `ServletAuditRequest`). This decouples the policy SPI from the servlet API
- Added the `api-audit-logging-webflux` module: reactive inbound capture via a `WebFilter` using the same decision engine, policies, sampling, and metrics as the servlet path

### [3.2.0] - 2026-10-07

- Added GraalVM native-image runtime hints for the audit model types (`AuditLogRecord`, `AuditLogQuery`, `AuditLogPage`)
- Added Kafka dead-letter and bounded retry: the sink observes the producer result, retries failed sends, and routes to a configurable dead-letter topic (`audit.logging.kafka.dead-letter-topic`, `retries`, `retry-backoff-ms`)
- Added the storage-agnostic retention SPI (`AuditRetentionPolicy`) and a scheduler that purges every retention-capable store (JPA, JDBC, memory, custom) on the configured cron; replaced the JPA-only cleanup

### [3.1.0] - 2026-10-07

- Added `schemaVersion` to `AuditLogRecord` (default 1) for downstream event contract evolution, persisted by JPA (V1003 migration for 5 vendors) and JDBC
- Added the `api-audit-logging-test` module: `@EnableAuditLoggingTest`, `CapturedAuditLogs`, and fluent `AuditLogAssertions` for asserting audit behavior in host tests
- Added the `api-audit-logging-storage-file` module: a JSON-lines file / stdout sink (`storage.type=file` or `stdout`)
- Added opt-in WebClient response-body capture (`audit.logging.webclient.capture-bodies`) that buffers and re-publishes the body so callers are unaffected; added `AuditBodyInserters` for request-body capture at the call site
- Added Testcontainers integration tests: PostgreSQL and MySQL migration tests, and a Kafka producer round-trip test (skipped automatically when Docker is unavailable)
- Fixed MySQL migrations: `V1000`/`V1001` no longer use the unsupported `ADD COLUMN IF NOT EXISTS` syntax and `V1002` uses a plain `ALTER TABLE`; added the Flyway 10+ database modules (`flyway-database-postgresql`, `flyway-mysql`) to the migration tests

### [3.0.0] - 2026-10-06

- **BREAKING:** Decoupled the storage search SPI from Spring Data. `AuditLogSearchStore` now takes a framework-neutral `AuditLogQuery` and returns `AuditLogPage`; HTTP pagination is handled at the web layer. Custom store implementations must migrate — see `docs/spi-migration-guide.md`
- Fixed a duplicate `.tags(...)` builder call in the JDBC store's row mapper

### [2.3.0] - 2026-10-06

- Replaced regex-based masking with a JSON-tree `PayloadMasker` SPI and default `JsonTreePayloadMasker` that correctly masks nested objects, arrays, and non-string values without corrupting payloads; `JsonMasker` is retained as a delegating facade
- Hardened the internal endpoint security filter with constant-time API-key comparison and exact/child path matching
- Sanitized inbound `X-Correlation-ID` values (control-character stripping, length clamp) to prevent log/MDC injection
- Added `tagKey`/`tagValue` filters to the internal audit search endpoint and all searchable stores (JPA, JDBC, memory)
- Added optional sampling (`audit.logging.sampling.*`) that stores a fraction of successful records while always capturing errors
- Added `AuditMetrics.recordDropped` and `api.audit.records.dropped` counter; rejection-policy drops and sampled-out records are now observable
- Made `AuditLogRecord` copy-safe (`toBuilder`) and refactored masking to never drop fields
- Added dependency-direction guardrail test and fail-fast `@Pattern` validation for `storage.type`
- Added the `api-audit-logging-examples` module: a runnable cookbook covering every option, feature, and integration with integration tests
- Added the Deployment Guide: packaging styles (fat JAR, WAR, plain JAR, Docker/Kubernetes), storage choice, configuration mechanisms, schema handling, security, and a verification checklist
- Added a pluggable audit policy engine (`AuditDecisionEngine`) that resolves one decision per request from one or more `AuditPolicy` sources
- Added configuration-driven, zero-code-change path-based auditing via `audit.logging.policies.path-based.rules`
- Added the `PathAuditPolicy` (Ant and regex matchers, method filters, specificity ranking, explicit skips) and the `AnnotationAuditPolicy` (preserves the existing `@AuditLog` flow)
- Added the `AuditPolicy` SPI and `AuditDecision`/`CaptureMode` model, plus `AuditPolicyOrder` constants for custom policies
- Added capture modes: `FULL`, `METADATA_ONLY`, and `BODY_ONLY`
- Added a `tags` map to `AuditLogRecord`, persisted as JSON by the JPA and JDBC stores, with new `V1002` migrations for H2, PostgreSQL, MySQL, SQL Server, and Oracle
- Added fail-fast JSR-380 validation to `AuditLoggingProperties`
- Added `AuditRequestAttributes` to centralize request attribute keys
- Added unit, auto-configuration, and end-to-end tests for path-based auditing, plus a `path-based` demo profile and an unannotated `PathAuditDemoController`
- Added the Path-Based Auditing Guide and expanded the README with rule examples and the new configuration reference
- Inbound capture now skips request/response wrapping entirely when no policy audits the request

### [2.2.0] - 2026-06-12

- Upgraded the supported baseline to Spring Boot 3.5.15 and Spring Cloud 2025.0.3
- Centralized build, BOM, Lombok, Spotless, SonarQube, and test dependency versions in `gradle.properties`
- Removed hardcoded Spring Cloud OpenFeign versions so the Spring Cloud BOM owns the compatible client stack
- Upgraded Lombok to 1.18.46, Spotless to 8.6.0, SonarQube Gradle plugin to 7.3.1.8318, and Awaitility to 4.3.0
- Added the BOM-aligned JUnit Platform launcher to every module's test runtime
- Added Maven Central-ready publishing wiring with signed manual Central deployments
- Changed published coordinates to the Maven Central-verifiable `io.github.puneet-swarup` groupId
- Refreshed README and Kafka consumer examples for the 2.2.0 dependency snippets

### [2.1.0] - 2026-06-02

- Added inbound path include/exclude controls with Ant-style patterns
- Added optional Micrometer audit metrics for saved records, failed records, and store duration
- Added no-op audit metrics fallback for applications without Micrometer
- Added tests for path capture controls, metrics auto-configuration, and listener failure metrics
- Added demo endpoints and integration tests for Feign, WebClient, RestClient, HTTP interfaces, and path-control behavior
- Expanded Spring Boot configuration metadata for path controls
- Added source and Javadoc jars to published library artifacts
- Refreshed README dependency snippets and production observability guidance for `2.1.0`

### [2.0.0] - 2026-05-25

- Reworked the project into a modular Spring Boot starter layout
- Added common auto-configuration module separate from client and storage integrations
- Moved Feign configuration into `api-audit-logging-client-feign`
- Added Feign logger coverage for annotated outbound capture and response re-buffering
- Added Feign error decoder coverage for masked non-2xx response capture and delegation
- Added RestTemplate outbound audit logging with response re-buffering
- Added RestClient outbound audit logging using the same blocking-client interceptor
- Added blocking-client coverage for outbound event capture, correlation propagation, and response buffering
- Added blocking-client coverage for non-2xx outbound responses
- Added WebClient outbound metadata capture and correlation propagation
- Added WebClient coverage for disabled auto-configuration and non-2xx responses
- Added outbound transport failure auditing as `OUTGOING_TRANSPORT_ERROR`
- Added focused WebClient auto-configuration coverage for event publishing and correlation
- Added capture support for query strings, redacted headers, client IP, user agent, and principal name
- Added tests for metadata masking, client capture paths, JDBC persistence, JPA mapping, and demo API retrieval
- Added configurable body and header capture limits with truncation markers
- Added structured error metadata for inbound failures and Feign error responses
- Added JPA storage as a selectable module with Boot auto-configuration imports
- Added JDBC storage for database-backed auditing without JPA
- Added JDBC storage coverage for save/search behavior against an in-memory database
- Added auto-configuration coverage for no-store safety and storage selection behavior
- Changed direct storage modules to require explicit `audit.logging.storage.type`; starter keeps the JPA default
- Expanded internal search filters across JPA, JDBC, and memory stores
- Added in-memory storage for demos and integration tests
- Added demo end-to-end coverage for JDBC and memory storage profiles
- Added demo multi-hop correlation test for inbound plus outbound audit records
- Added Kafka audit sink as an opt-in streaming backend
- Added Kafka auto-configuration coverage for opt-in behavior and custom topic publishing
- Added Kafka/SIEM consumer guidance for downstream audit platforms
- Added storage selection property and demo profiles for JPA, JDBC, memory, and Kafka sinks
- Added multi-service correlation guide with cross-service trace lookup examples
- Added internal endpoint security guide and blank API-key coverage
- Added Spring Boot configuration metadata for `audit.logging.*` properties
- Added HTTP interface client coverage for proxies backed by audited RestClient builders
- Moved audit schema migration into storage modules under `db/audit-migrations`
- Split audit schema migrations by database vendor for H2, PostgreSQL, MySQL/MariaDB, SQL Server, and Oracle
- Added additive metadata-column upgrade migrations for existing audit tables
- Fixed audit logging defaults so `audit.logging.enabled` is truly enabled unless set to false
- Fixed POST/PUT inbound request body auditing when the servlet request is wrapped
- Expanded demo integration coverage for POST body capture
- Refreshed README for module selection, storage choices, and client integrations

### [1.1.0] - 2026-04-21

- Introduced `AuditLoggingProperties` POJO replacing `@Value` annotations
- Configurable async rejection policy (`CALLER_RUNS` / `DISCARD_OLDEST` / `DISCARD` / `ABORT`)
- Secured `/internal/audit-logs` with configurable API key filter
- Configurable sensitive field masking list (`audit.logging.masking.additional-fields`)
- Flyway migration made opt-in (`audit.logging.flyway.enabled`, default: false)
- Configurable cleanup cron expression (`audit.logging.cleanup.cron`)
- Fixed streaming response body capture (SSE no longer buffered)
- Switched to `java-library` plugin for correct transitive dependency exposure
- Removed Shadow plugin (inappropriate for library artifacts)
- GitHub Packages publishing with full POM metadata
- Upgraded Spotless to 7.0.2 for Gradle 9 compatibility
- Fixed test compilation: constructor alignment, missing beans, missing dependencies

### [1.0.0] - 2026-04-15

Initial release of API Audit and Logging Library.
Support for Inbound HTTP and Outbound Feign interception.