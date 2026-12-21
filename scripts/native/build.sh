#!/usr/bin/env bash
# Compiles the executable jar into one native executable with GraalVM native-image.
#
#   scripts/native/build.sh <executable-jar> <output> [<extra-metadata-dir>]
#
# <output> is the path of the binary without extension (.exe is added on Windows).
# The metadata in resources/META-INF/native-image is part of the jar; an <extra-metadata-dir>
# (for example one written by trace.sh on this OS) is added on top of it.
# Needs a GraalVM JDK (GRAALVM_HOME or JAVA_HOME); on Windows also the MSVC build tools.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
source "$here/common.sh"

jar="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
mkdir -p -- "$(dirname "$2")"
out="$(cd "$(dirname "$2")" && pwd)/$(basename "$2")"

work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT

classpath="$(extract_classpath "$jar" "$work")"
if [[ -n "${3:-}" ]]; then
  # native-image reads META-INF/native-image/** from every classpath entry.
  mkdir -p -- "$work/extra/META-INF/native-image/extra"
  cp -R "$3"/. "$work/extra/META-INF/native-image/extra/"
  classpath="$classpath$(classpath_separator)$(native_path "$work/extra")"
fi

"$(tool native-image)" \
  -cp "$classpath" \
  --no-fallback \
  -O2 \
  -march=compatibility \
  -H:+ReportExceptionStackTraces \
  -o "$(native_path "$out")" \
  "$MAIN_CLASS"

echo "Built $out"
