# Contributing

Thank you for considering contributing. Small, focused pull requests are welcome.

## Before you start

- Open an issue first for anything larger than a bug fix or a documentation correction.
- Read the [Roadmap](ROADMAP.md) and the guides under [`docs/`](docs) — the architecture notes explain
  why the SPI boundaries are where they are.
- The project targets Java 21 and Spring Boot 3.5. Older runtimes are out of scope.

## Build and test

```bash
./gradlew build              # compile, format check, test every module
./gradlew test               # tests only
./gradlew :api-audit-logging-core:test          # one module
./gradlew :api-audit-demo-app:bootRun --args="--spring.profiles.active=memory"
```

Storage and Kafka integration tests use Testcontainers and skip automatically when Docker is not
available. CI runs the full suite on every pull request; a pull request is merged only when it is green.

## Code style

- Formatting is enforced by [Spotless](https://github.com/diffplug/spotless) with
  `google-java-format`. Run `./gradlew spotlessApply` before pushing; CI runs `spotlessCheck`.
- Javadoc on public types and methods, in the existing style, with the `@author` tag kept on classes.
- Public API changes need a CHANGELOG entry and, when breaking, a migration note in `docs/`.

## Tests

- Every behaviour change needs a test that fails without it. Bug fixes need the regression test that
  reproduces the bug.
- Prefer unit tests for logic and a Spring Boot test slice for wiring. Use
  `api-audit-logging-test` (`@EnableAuditLoggingTest`, `CapturedAuditLogs`) to assert audit behaviour
  in host-application tests.
- Keep tests independent of the wall clock, the network, and a local database.

## Pull requests

1. Branch from `main`, keep the diff focused on one change.
2. Conventional commit subject (`fix:`, `feat:`, `docs:`, `build:`, `ci:`, `chore:`), imperative mood.
3. Fill in what changed, why, and how it was verified — including any test you added or the command
   you ran.
4. Do not force-push a branch under review; add commits instead.

## Migration versioning

Both `api-audit-logging-storage-jdbc` and `api-audit-logging-storage-jpa` ship Flyway migrations under
`db/audit-migrations/<vendor>/`, and Flyway resolves that location as a **union** of every jar on the
classpath. Two consequences:

- A new version number must be unique across **both** modules. A collision fails at startup with
  `Found more than one migration with version N`, and only an application that has both modules — the
  demo app — will catch it.
- Ship a new migration with the **same file name** in every module that needs it. Flyway dedupes
  identical resource paths, so an identical file in both jars resolves to one migration.

Current allocation: JDBC owns V999–V1001, JPA owns V1002–V1003, V1004 is shared by both modules
because the column it adds is written by both stores.

## Release checklist

Versions live in `gradle.properties` (`version=`), and every module inherits it.

1. **Update the CHANGELOG.** Move `### [Unreleased]` items under a new `### [x.y.z] - YYYY-MM-DD`
   heading. Follow the existing style; mark breaking changes with `**BREAKING:**`.
2. **Bump the version** in `gradle.properties`.
3. **Build and publish locally** to catch metadata problems early:
   ```bash
   ./gradlew build
   ./gradlew publishToMavenLocal
   ```
   Check that `api-audit-logging-bom-x.y.z.pom` exists in `~/.m2/repository/io/github/puneet-swarup/`.
4. **Commit and tag**:
   ```bash
   git commit -am "release: x.y.z"
   git tag vX.Y.Z
   git push origin main --tags
   ```
5. **Create the GitHub Release** from the tag. This is what publishes to GitHub Packages — the
   workflow runs on `release: [published]`, not on the tag. Release notes should carry the CHANGELOG
   entry and the coordinates for that version.
6. **Publish to Maven Central** manually: *Actions → Publish to Maven Central → Run workflow*. It is
   deliberately not automatic. The workflow verifies the secrets, inspects the signing key, runs the
   tests, signs and uploads.
7. **Release the deployment** in the [Central Portal](https://central.sonatype.com/publishing/deployments):
   the Gradle task uploads a *pending* deployment, so click **Publish** on it. Nothing appears on
   Maven Central until you do.
8. **Verify** within 10–30 minutes:
   ```bash
   curl -s https://repo1.maven.org/maven2/io/github/puneet-swarup/ | grep api-audit
   ```
   All 13 modules plus `api-audit-logging-bom` should be listed, each with `.asc`, `.pom`, `.module`,
   `-sources.jar` and `-javadoc.jar`.

### Publishing secrets

Required repository secrets: `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`,
`SIGNING_IN_MEMORY_KEY` (ASCII-armored private key), and optionally `SIGNING_KEY_ID`,
`SIGNING_PASSWORD`.

Two traps, both of which have cost this project a release attempt:

- **`SIGNING_KEY_ID` must be the 8-character short id**, not the 16-character long id and not the
  40-character fingerprint. Gradle's signing plugin resolves only the short id and otherwise fails
  with the misleading `Could not read PGP secret key`. Leaving the secret unset is also valid and is
  what the workflow now does.
- **The passphrase must match the key's protection.** An unprotected key with a non-empty
  `SIGNING_PASSWORD`, or a protected key with an empty one, produces the same error.

`scripts/set-publish-secrets.sh` sets all five in one run. GitHub treats secret values as write-only,
so they can never be copied between repositories.

See the [Maven Central Publishing Guide](docs/maven-central-publishing-guide.md) for detail and
troubleshooting.
