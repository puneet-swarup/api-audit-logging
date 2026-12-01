# Maven Central Publishing Guide

This project can publish library modules to GitHub Packages and Maven Central. GitHub Packages is
published from a GitHub Release. Maven Central is intentionally manual so a Central deployment is not
created accidentally during normal release tagging.

## Prerequisites

1. Create or sign in to a Maven Central Portal account.
2. Verify the namespace used by the project groupId.
3. Generate a Maven Central user token.
4. Create a GPG key for artifact signing and publish the public key.
5. Add the required GitHub repository secrets.

The project uses the GitHub-backed groupId `io.github.puneet-swarup`. Verify this namespace in the
Maven Central Portal before the first Central release. This groupId is intentionally separate from
the Java package names such as `com.api.audit`; Maven coordinates and Java packages do not need to
match.

## Required GitHub Secrets

| Secret | Meaning |
|---|---|
| `MAVEN_CENTRAL_USERNAME` | Maven Central Portal user token username |
| `MAVEN_CENTRAL_PASSWORD` | Maven Central Portal user token password |
| `SIGNING_IN_MEMORY_KEY` | ASCII-armored private GPG key |
| `SIGNING_KEY_ID` | Optional **8-character** short GPG key id |
| `SIGNING_PASSWORD` | GPG private key password |

Export the signing key with:

```bash
gpg --export-secret-keys --armor <key-id>
```

Store the full output, including the begin/end lines, in `SIGNING_IN_MEMORY_KEY`.

Secrets are scoped to a single repository, and GitHub treats them as write-only: no API returns a
secret value, so a key that already publishes another project under the same groupId cannot be read
back or copied across. The values have to be entered once, here. From a checkout of this repository:

```bash
gh secret set MAVEN_CENTRAL_USERNAME      # paste the token username
gh secret set MAVEN_CENTRAL_PASSWORD      # paste the token password
gh secret set SIGNING_IN_MEMORY_KEY < signing-key.asc
gh secret set SIGNING_KEY_ID              # the 8 or 16 character key id, or leave unset
gh secret set SIGNING_PASSWORD            # the key passphrase, or leave unset for a key without one
```

Use the 8-character short key id, which is the last 8 hexadecimal characters of the long id. A
16-character long id or a 40-character fingerprint is accepted by GitHub but rejected by Gradle's
signing plugin, which reports the misleading `Could not read PGP secret key`. Leaving the secret
unset is also valid and lets the plugin use the only key in the block:

```bash
gpg --list-secret-keys --keyid-format=long   # sec   ed25519/B992CBF27219EADB -> short id 7219EADB
```

Passing the key with `<` keeps the real newlines. Pasting an armored key into a single-line field can
store literal `\n` sequences, which the signing plugin cannot read.

The helper script does all five in one run, prompting for each value and never writing it to disk:

```bash
scripts/set-publish-secrets.sh                    # export the key from your local GnuPG keyring
scripts/set-publish-secrets.sh ~/signing-key.asc  # or use an armored key file you already have
```

## Preflight checks

The workflow validates everything it can before spending five minutes on a build. Each check fails
with the secret or setting to fix, and none of them print a secret value.

| Step | Catches |
|---|---|
| *Check publishing secrets* | a missing or empty secret, a non-armored key, a key stored with literal `\n` |
| *Check Central Portal access* | a token whose account does not own the groupId, an expired or revoked token, and a version already published on Maven Central |
| *Inspect signing key* | truncated armor, a long key id or fingerprint in `SIGNING_KEY_ID`, and a passphrase that does not match the key's protection |

The Portal access check calls `GET /api/v1/publisher/namespaces` and looks for the groupId from
`gradle.properties` in the response. That endpoint is not part of the documented publisher API, so its
result is **advisory**: it can confirm ownership, but a `403` or `404` only prints a notice and the
release continues. The authoritative ownership check is the Portal's own deployment validation. That is the same ownership check the Portal applies when
validating a deployment, so a token taken from a different sign-in method (for example the GitHub account that owns the
namespace versus a Gmail account that has no namespaces) shows up in the log immediately rather than
only in the Portal UI.

It also queries `GET /api/v1/publisher/published` for the version in `gradle.properties`, because
Maven Central rejects a second upload of an existing version.

## Troubleshooting

The workflow runs a *Check publishing secrets* step before the build, so a configuration problem
fails in seconds with a named secret instead of surfacing later as a Gradle error.

| Symptom | Cause |
|---|---|
| `Could not read PGP secret key` during `signMavenPublication` | `SIGNING_IN_MEMORY_KEY` is missing, empty, base64-encoded, or not an armored **private** key — or `SIGNING_KEY_ID` is a 16-character long id or a fingerprint instead of the 8-character short id |
| `SIGNING_IN_MEMORY_KEY contains literal \n sequences` | The key was pasted with escaped newlines instead of real ones |
| `401` or `403` from the Central Portal during upload | The user token is expired or the namespace is not verified for this groupId |
| Deployment `FAILED` with every component failing validation, while `repo1.maven.org` stays empty | The token belongs to an account that does not own the namespace. Namespaces are tied to the sign-in method: an account created with GitHub and one created with Google are separate accounts, and only one of them holds the groupId |
| Signature rejected on validation | The public key was not published to a keyserver, or `SIGNING_KEY_ID` names a different key |

## Local Validation

Before publishing, run:

```bash
./gradlew test
./gradlew publishToMavenLocal
```

To validate the Maven Central task wiring without publishing, run:

```bash
./gradlew tasks --all -PenableMavenCentral=true
```

## Publishing

Use the manual GitHub Actions workflow named `Publish to Maven Central`.

The workflow runs the full test suite first, then uploads the signed artifacts through the Maven
Central Portal publishing flow. After upload, review the deployment in the Maven Central Portal and
publish it when validation succeeds.
