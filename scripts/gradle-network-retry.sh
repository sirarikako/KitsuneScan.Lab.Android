#!/usr/bin/env bash
# Retry only transient Maven HTTP 429 failures during dependency resolution.
# Do not retry compilation, test, signing, or lint failures.
set -euo pipefail
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
for attempt in 1 2 3; do
  set +e
  gradle --no-daemon --max-workers=2 "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  set -e
  if [ "$status" -eq 0 ]; then exit 0; fi
  if [ "$attempt" -eq 3 ] || ! grep -Eq 'Received status code 429|HTTP (status )?429|HTTP.*429 Too Many Requests' "$log" || ! grep -Eq 'Could not resolve|Could not get resource|Could not GET|Could not HEAD' "$log"; then
    exit "$status"
  fi
  # Do not hide genuine code/test errors in mixed-failure logs.
  if grep -Eq '(^e: |tests? completed, [1-9][0-9]* failed|Lint found [1-9][0-9]* errors)' "$log"; then
    exit "$status"
  fi
  delay=$((30 * attempt))
  echo "::warning::Maven dependency resolution rate limited; retry $((attempt+1))/3 after ${delay}s"
  sleep "$delay"
done
