# Extracting `api-audit-logging-model` from `api-audit-logging-core`

## Summary

`api-audit-logging` is a Spring Boot 3.5.15 / Java 21 Gradle multi-module library. This change adds a new module, `api-audit-logging-model`, and moves the framework-neutral part of the library into it: the audit record model, the mask and scan contracts, the event types, checkpoints, the store and metrics SPIs, and the query paging types.

All classes keep their existing Java packages (`com.api.audit.model`, `com.api.audit.mask`, `com.api.audit.event`, `com.api.audit.checkpoint`, `com.api.audit.spi`, `com.api.audit.query`), so no consumer import changes and no downstream source change is required.

`api-audit-logging-core` gains an `api` dependency on the new module:

```groovy
api project(':api-audit-logging-model')
```

It is `api` rather than `implementation` because the model types appear in core's public signatures: consumers must keep seeing them without declaring the module themselves.

Scope, stated plainly: this does not make the library framework-agnostic. Core remains a Spring library and every storage module remains Spring-based. The split separates the part that does not need Spring; it does not remove Spring from the product.

## What moved

| Package | Classes moved to `api-audit-logging-model` |
| --- | --- |
| `com.api.audit.model` | `AuditLogRecord`, `AuditOutcome`, `AuditEnrichment`, `AuditChain` |
| `com.api.audit.mask` | `SensitiveValueMasker`, `PiiScanner` |
| `com.api.audit.event` | `ApiLogEvent`, `CloudEventEnvelope` |
| `com.api.audit.checkpoint` | `AuditCheckpoint`, `AuditCheckpointSigner` |
| `com.api.audit.spi` | `AuditLogStore`, `AuditLogSearchStore`, `AuditRetentionPolicy`, `AuditFlushable`, `AuditMetrics`, `NoOpAuditMetrics` |
| `com.api.audit.query` | `AuditLogQuery`, `AuditLogPage` |

The rule: a class moves only if it compiles without Spring, the Jackson tree APIs or the servlet API. Two classes a reader might expect to move stay behind on that basis — `JsonTreePayloadMasker` and `PayloadMasker` both build on Jackson tree models and Spring utilities.

## What stayed and why

| Class | Reason it stays in core |
| --- | --- |
| `IncomingLoggingFilter`, `AuditLogSecurityFilter`, `InternalEndpointRateLimiter` | Spring Web filters, handler wiring |
| `ApiLogController` | Spring MVC endpoint |
| `AuditLoggingProperties` | Spring Boot configuration binding |
| `JsonTreePayloadMasker`, `PayloadMasker`, `JsonMasker` | Jackson tree APIs plus Spring utilities |
| `CorrelationContext`, `TraceContext` | `TraceContext` reads `jakarta.servlet` types; correlation is request-scoped |
| `AuditMetadataFormatter`, `AuditRequest`, `ServletAuditRequest` | Servlet request abstraction |
| `ApiLogListener` | Spring application events |
| Retention scheduler, metrics wiring | Spring scheduling and bean wiring |

These are not oversights. Each implements a Spring contract or takes a `jakarta.servlet` type in its signature. Moving them would force the model module onto Spring Web and defeat the purpose of the split.

## Benefits

**Testability.** The record contract, hash chain, masking rules and checkpoint signer are pure functions over plain types. In a module with no Spring or servlet dependency they test as ordinary unit tests: no `ApplicationContext`, no container, no `@SpringBootTest` startup cost. A failure in `AuditChain` verification points at the chain code, not at the wiring around it.

**A second framework adapter becomes cheap.** A Micronaut adapter today would mean reimplementing the whole library. With the model module in place it depends on that module and reimplements only the framework-specific shell: filters, configuration binding, HTTP client integration. Record shape, masking, chaining and checkpoint semantics are shared, so the two adapters cannot drift on the parts that matter for audit integrity.

**Clearer review surface.** A pull request that changes masking behaviour touches `api-audit-logging-model` only. The reviewer reads the mask classes and their tests, not the Spring configuration and filter chain that share the module today.

**Smaller compile unit.** A module that only builds or reads `AuditLogRecord` — a report generator, a batch re-verification job — depends on `api-audit-logging-model` and stops pulling `spring-web` onto its compile classpath: fewer transitive jars, faster incremental compiles, no accidental Spring types.

## Risks and mitigations

| Risk | Assessment | Mitigation |
| --- | --- | --- |
| Binary compatibility for consumers | Low. Packages are unchanged, so imports, FQCNs and reflective lookups are unaffected; the BOM needs no version change. | No consumer action. Release notes say the classes moved modules, not packages. |
| Transitive Spring availability | Low, and the one case worth stating plainly. A consumer relying on `api-audit-logging-core` to transitively supply Spring alongside the model classes is unaffected: core still depends on Spring. The change is only in the reverse direction — depending on the model module alone now brings no Spring, which is the intent. | Document it. A consumer that needs Spring depends on core, as before. |
| Class present in two modules mid-migration | Medium if done as copy-then-delete. | Move, not copy; verify each moved FQCN appears in exactly one compiled jar. |
| Missing module in the publication set | Medium. A new Gradle module is easy to leave out of the publish and BOM lists. | Add `api-audit-logging-model` to the publishing configuration and the BOM module list in the same change; assert the published artefacts in the release check. |
| Cyclic dependency creeping back | Medium over time. | Core depends on model, never the reverse. A dependency rule on the model module forbids Spring, Jackson tree and `jakarta.servlet` imports, so the build enforces the boundary rather than review discipline. |

## How it was verified

- Full multi-module build from a clean state: `./gradlew clean build` succeeds for every module.
- All existing tests are unchanged — none moved, deleted or rewritten — and all pass.
- Per-module coverage floors are unchanged; the check passes without lowering a threshold.
- `api-audit-logging-model` carries its own coverage floor.
- Each moved class resolves from the model module only, and core's jar no longer contains the moved FQCNs.
- A smoke consumer depending on `api-audit-logging-core` alone still compiles against the model types, confirming the `api` dependency exposes them transitively.

## Follow-on work

The next step is a Micronaut adapter module. It depends on `api-audit-logging-model` and implements the framework-specific pieces only:

- the inbound request filter and outbound logging equivalent to the Spring filters;
- configuration binding for the properties `AuditLoggingProperties` reads today;
- the HTTP client integration that emits the log event.

Masking, chaining, checkpoint and store SPI contracts are reused as-is — the concrete test of whether the split was drawn in the right place. Anything the adapter cannot implement without reaching into core means a class sits on the wrong side of the boundary and should be moved, not duplicated.
