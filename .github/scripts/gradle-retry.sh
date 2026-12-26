#!/usr/bin/env bash
# Runs ./gradlew with the given arguments, and again when a download failed (v1.2.2's first release run died because
# a plugin could not be fetched). Compile errors and failing tests are not retried.
set -uo pipefail

ATTEMPTS=3
DOWNLOAD_ERROR='Could not (GET|HEAD|resolve|download)|could not resolve plugin artifact|java\.net\.|javax\.net\.ssl\.|Read timed out|Connection reset'
# The wrapper's own download of Gradle
DOWNLOAD_ERROR+='|Server returned HTTP response code: (429|5[0-9][0-9])'
LOG="$(mktemp)"
trap 'rm -f "$LOG"' EXIT

for ((attempt = 1; ; attempt++)); do
  ./gradlew "$@" 2>&1 | tee "$LOG"
  status=${PIPESTATUS[0]}
  if ((status == 0)); then
    exit 0
  fi
  if ((attempt >= ATTEMPTS)) || ! grep -qE "$DOWNLOAD_ERROR" "$LOG"; then
    exit "$status"
  fi
  echo "::warning::Download failed (attempt $attempt of $ATTEMPTS), trying again"
  sleep "${RETRY_DELAY_SECONDS:-$((attempt * 20))}"
done
