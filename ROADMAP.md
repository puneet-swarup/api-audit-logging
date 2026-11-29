# Roadmap

This file captures the next useful pieces of work for contributors. The library already supports
inbound Spring MVC capture, Feign, RestTemplate, RestClient, WebClient metadata, JPA, JDBC, memory,
and Kafka sinks. The items below are the next steps to make the project even stronger in production.

## Delivered

- Configuration-driven, zero-code-change path-based auditing (Phase 1). See the
  [Path-Based Auditing Guide](docs/path-based-auditing-guide.md).
- Pluggable `AuditPolicy` engine with `AuditDecision`, capture modes, and a custom-policy SPI.
- JSON-tree payload masking behind a `PayloadMasker` SPI (correct nested/array/typed masking).
- Hardened internal endpoint security (constant-time key compare, exact path match) and correlation-ID sanitization.
- Sampling, drop metrics, and backpressure visibility.
- Copy-safe record masking (`toBuilder`) and core dependency-direction guardrail.
- A comprehensive `api-audit-logging-examples` cookbook module covering every option and feature.
- Storage-agnostic retention SPI, Kafka dead-letter/retry, and GraalVM native-image hints.
- Reactive inbound capture for WebFlux applications through a `WebFilter` that reuses the same
  decision engine, policies, sampling, and metrics as the servlet path (4.0.0).
- Testcontainers integration tests for the PostgreSQL and MySQL migration paths and a Kafka producer
  round-trip, plus a test-support module (`@EnableAuditLoggingTest`) for host applications.

## Near Term

- Extend the Testcontainers coverage from PostgreSQL and MySQL to SQL Server and Oracle-compatible
  schema behavior.
- Expand WebClient capture once request-body replay can be handled safely without surprising
  reactive applications.
- Normalise the remaining indented code blocks in the README to fenced blocks so every snippet
  renders consistently on GitHub and in IDE previews.

## Production Hardening

- Add CI matrix jobs across supported Spring Boot versions and the main storage profiles.
- Publish the 4.0.0 artifacts to Maven Central so the documented dependency coordinates resolve,
  and add a `-bom` module so consumers stop pinning versions per artifact.

## Contribution Notes

Small, focused pull requests are welcome. Tests should cover any new production behavior, and public
classes should keep the existing documentation style with clear Javadocs and the author tag.
