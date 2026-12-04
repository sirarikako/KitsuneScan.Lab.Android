#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C
signer="$1"
apk="$2"
report="$("$signer" verify --verbose --print-certs "$apk")"
printf '%s\n' "$report"
if [[ -n "${LAB_SIGNING_KEY_PATH:-}" ]]; then
  # Hash the certificate DER directly, avoiding locale-dependent keytool -list output.
  expected="$(keytool -exportcert -keystore "$LAB_SIGNING_KEY_PATH" -storepass android -alias kitsunelab | sha256sum | cut -d ' ' -f 1)"
  # Older apksigner: Signer #1 certificate ...; newer: V2 Signer: certificate ...
  # Deduplicate identical certificates across signature schemes; reject different ones.
  actual="$(printf '%s\n' "$report" | sed -nE 's/^(Signer #[0-9]+|V[0-9.]+ Signer( #[0-9]+)?):? certificate SHA-256 digest: ([[:xdigit:]]{64})[[:space:]]*$/\3/p' | tr '[:upper:]' '[:lower:]' | sort -u)"
  if ! [[ "$expected" =~ ^[0-9a-f]{64}$ && "$actual" == "$expected" ]]; then
    echo "::error::APK signing certificate missing or mismatched (expected $expected; parsed $actual)"
    exit 1
  fi
  echo "Fixed signing certificate verified: $actual"
fi
