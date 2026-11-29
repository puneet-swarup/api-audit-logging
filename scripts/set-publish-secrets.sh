#!/usr/bin/env bash
#
# Sets the GitHub Actions secrets required by .github/workflows/publish-maven-central.yml.
#
# Values are prompted for, never echoed, and never written to disk. GitHub Actions secrets are
# write-only, so an existing secret cannot be read back or copied from another repository: the
# values have to be supplied here once.
#
# Usage:
#   scripts/set-publish-secrets.sh                     # export the key from your GnuPG keyring
#   scripts/set-publish-secrets.sh ~/signing-key.asc   # use an armored key file
#
# Requirements: gh (authenticated), gpg (only when exporting from the keyring)
set -euo pipefail

REPO="${AUDIT_PUBLISH_REPO:-puneet-swarup/api-audit-logging}"
WORKFLOW=".github/workflows/publish-maven-central.yml"

KEY_FILE="${1:-}"
CLEANUP_KEY=""

cleanup() {
  if [ -n "$CLEANUP_KEY" ]; then
    rm -f "$CLEANUP_KEY"
  fi
}
trap cleanup EXIT

command -v gh >/dev/null 2>&1 || { echo "error: gh is not installed" >&2; exit 1; }
gh auth status >/dev/null 2>&1 || { echo "error: run 'gh auth login' first" >&2; exit 1; }

if [ -z "$KEY_FILE" ]; then
  command -v gpg >/dev/null 2>&1 || { echo "error: gpg is not installed; pass an armored key file instead" >&2; exit 1; }
  read -rp "GPG key id to export from your keyring: " gpg_key_id
  KEY_FILE="$(mktemp)"
  CLEANUP_KEY="$KEY_FILE"
  chmod 600 "$KEY_FILE"
  gpg --export-secret-keys --armor "$gpg_key_id" >"$KEY_FILE"
fi

if ! grep -q -- "-----BEGIN PGP PRIVATE KEY BLOCK-----" "$KEY_FILE"; then
  echo "error: $KEY_FILE is not an ASCII-armored private key." >&2
  echo "       Export it with: gpg --export-secret-keys --armor <key-id>" >&2
  exit 1
fi

echo "Setting secrets on $REPO (used by $WORKFLOW)"
echo

read -rp "Maven Central token username: " central_username
read -rsp "Maven Central token password: " central_password
echo
read -rp "Signing key id (optional, press Enter to let the plugin read it from the key): " signing_key_id
read -rsp "Signing key passphrase (optional, press Enter if the key has none): " signing_password
echo

gh secret set MAVEN_CENTRAL_USERNAME --repo "$REPO" --body "$central_username"
gh secret set MAVEN_CENTRAL_PASSWORD --repo "$REPO" --body "$central_password"
gh secret set SIGNING_IN_MEMORY_KEY --repo "$REPO" <"$KEY_FILE"

if [ -n "$signing_key_id" ]; then
  gh secret set SIGNING_KEY_ID --repo "$REPO" --body "$signing_key_id"
else
  echo "Skipped SIGNING_KEY_ID (optional)."
fi

if [ -n "$signing_password" ]; then
  gh secret set SIGNING_PASSWORD --repo "$REPO" --body "$signing_password"
else
  echo "Skipped SIGNING_PASSWORD (optional)."
fi

echo
echo "Done. Confirm with: gh secret list --repo $REPO"
echo "Then run Actions > Publish to Maven Central > Run workflow."
