# Known limitations

Everything below is a real gap, not a roadmap item dressed up as one. Each entry says what the gap is, why it
exists, and what would close it. If a gap is not here, it is a bug and should be reported.

This file exists because the reasons were previously spread across pull request descriptions, which is the
wrong place: a reader of the library never sees them.

---

## 1. The Micronaut adapter has no HTTP-level test

**What it means.** The adapter's filters are tested directly with real request objects, and a wiring test starts
a real `ApplicationContext` and asserts the beans. No test starts an HTTP server and makes a request through it.

**Why.** An embedded netty server cannot start in this build. The root build applies the Spring Boot BOM to
every module, which pins netty; Micronaut's platform expects a different netty version. Three attempts at
reconciling them inside the module failed on netty class loading, and changing the root build to accommodate one
adapter risks the 17 modules that do work.

**What would close it.** Move the Micronaut module out of the Spring Boot BOM's dependency-management scope —
most likely by applying the Spring Boot BOM only to the Spring modules rather than to all subprojects. That is a
root-build change with its own blast radius, which is why it is not bundled with a test.

**Risk if you rely on it.** The filter contract is tested; the *servlet-container integration* is not. A
regression in how Micronaut invokes `@RequestFilter`/`@ResponseFilter` would be caught by your application, not
by this library's CI.

---

## 2. There is no erasure support

**What it means.** Records cannot be deleted or made unreadable in response to a data-subject erasure request
without breaking the hash chain.

**Why.** Erasure and tamper evidence are in direct conflict. Deleting a row breaks the chain at that point and is
indistinguishable from tampering; overwriting a field changes its hash. The honest solutions are crypto-shredding
(encrypt per subject, delete the key) or a signed redaction record. Both change the storage contract, and neither
was agreed.

**What would close it.** A decision on four questions: which fields are subject data; whether keys live in a KMS
or a local table; whether losing search on those fields is acceptable; and how long a key must outlive the
longest-retained record for its subject.

**Workaround today.** Write your own `AUDIT_REDACTION` record naming the affected record hashes, and keep the
data. You cannot erase, but you can prove what you did and when.

---

## 3. There is no multi-tenancy

**What it means.** A record has no tenant field. Two tenants sharing a deployment share a store, and a query
does not filter by tenant.

**Why.** It is a schema and query change across every sink, not a field addition: the search SPI, the JDBC and
JPA queries, the internal endpoint and the OpenSearch index mapping would all need a tenant dimension, and the
isolation has to be enforced rather than advisory.

**What would close it.** A `tenantId` on the record, in every store's schema and every query, plus a rule that
the internal endpoint cannot read across tenants. Until then, use one deployment (or one store) per tenant.

---

## 4. Rate limiting is per instance, not cluster-wide

**What it means.** The internal endpoint's limiter counts in memory. Three replicas allow three times the
configured rate.

**Why.** A shared limiter needs a shared store — Redis or the database — which is a dependency and a failure mode
the library does not otherwise have.

**What would close it.** A pluggable `RateLimitStore` SPI with a Redis implementation. The current limiter would
become the in-memory implementation of it.

---

## 5. Masking is pattern-based and can be defeated

**What it means.** Value masking recognises PAN, Aadhaar, card, IFSC and UPI identifiers by pattern, with
Verhoeff and Luhn checksums to avoid false positives. A PAN written `ABCDE 1234 F`, split across fields, or
base64-encoded is not recognised.

**Why.** Recognising arbitrary obfuscation is not solvable with patterns. Checksums cut false positives at the
cost of also skipping anything that fails a checksum, including deliberately invalid test data.

**What would close it.** Nothing complete. Field-name masking plus value masking plus not logging bodies by
default is the practical answer; `capture-bodies: false` is the only setting that is safe for unknown payloads.

---

## 6. The Micronaut adapter is deliberately incomplete

**What it means.** No sampling, no retention, no internal query endpoint, no hash chain, and no database sink. The
default store is an in-memory ring buffer.

**Why.** Those need a storage backend and a web surface that belong to the application. Shipping a JPA store for
Micronaut means Micronaut Data, which is a second persistence stack to test and keep aligned with the Spring one.

**What would close it.** A Micronaut Data or plain-JDBC store module. The SPI is there; nothing prevents an
application implementing it today.

---

## 7. Message capture is two explicit calls, not automatic

**What it means.** `MessageAudit.begin(...)` and `success()`/`failure(...)` must be called by your listener. There
is no aspect and no container interceptor.

**Why.** A listener has no single entry point across brokers. An `@KafkaListener` aspect would capture the common
case and silently miss manually configured containers, batch listeners, `@JmsListener` and plain
`MessageListener` beans — a partial solution that looks complete is worse than an explicit one.

**What would close it.** An opt-in Kafka `RecordInterceptor` that audits the record *and* its outcome reliably.
It would be additive to the explicit API, not a replacement.

---

## 8. The internal endpoint has no roles

**What it means.** Every named key can do everything the endpoint allows. There is no read-only versus
administrative distinction.

**Why.** There is exactly one class of operation today — read. A role model with one role is speculative, and
roles only become meaningful when a write operation (delete, change retention) exists.

**What would close it.** The first write operation. Roles belong in that change, together with the audit record
for it.

---

## 9. Truncation is only detectable if a checkpoint exists and is held elsewhere

**What it means.** The hash chain proves no record was altered or removed from the middle. Deleting the newest
records leaves a shorter chain that verifies. Signed checkpoints make that detectable — but only if a checkpoint
was taken, and only if it is stored somewhere an attacker who controls the audit store cannot also rewrite.

**Why.** This is inherent to hash chains; a checkpoint is the standard answer, and its value depends on custody
of the key and of the checkpoint file.

**What would close it.** Automating checkpoint creation on a schedule and shipping it to separate storage. Today
it is a call you make from a job.

---

## 10. Two sinks are tested against fakes, not real services

**What it means.** The OpenSearch sink is tested against a JDK `HttpServer` that records requests; the S3 sink
against a stubbed client. Neither is tested against a real cluster or bucket.

**Why.** Testcontainers covers Kafka, MySQL and PostgreSQL in this build. There is no OpenSearch container
configured, and S3 needs credentials or LocalStack, which the CI does not have.

**What would close it.** An OpenSearch Testcontainer for the sink's bulk-request shape, and LocalStack for S3.

---

## 11. Two modules sit at the coverage floor

**What it means.** `api-audit-logging-test` is at 0.67 against a 0.65 floor, and the JPA store was raised to 0.88
from 0.39 in one pass but has no retention-under-load test.

**Why.** The floor is a regression guard, not a target; the weakest modules are the ones with the most
configuration-shaped code, which is awkward to test.

**What would close it.** Tests for the test-support module's helpers, and a JPA test that runs retention while
writes are in flight.
