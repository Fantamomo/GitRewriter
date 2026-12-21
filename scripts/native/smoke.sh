#!/usr/bin/env bash
# Runs the scenarios in scenarios.sh against a native git-rewriter binary.
#
#   scripts/native/smoke.sh <binary>
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
source "$here/scenarios.sh"

binary="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"

work="$(mktemp -d)"
trap 'cd / && rm -rf -- "$work"' EXIT

launch() { "$binary" "$@"; }

run_scenarios
echo "Smoke test passed: $binary"
