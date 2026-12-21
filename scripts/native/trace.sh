#!/usr/bin/env bash
# Runs git-rewriter on the JVM under the GraalVM tracing agent, over the scenarios in
# scenarios.sh, and merges the reflection/resource metadata it records into <metadata-dir>.
# native-image needs that metadata for everything the code reaches reflectively.
#
#   scripts/native/trace.sh <executable-jar> [<metadata-dir>]
#
# <metadata-dir> defaults to resources/META-INF/native-image/com.fantamomo/git-rewriter, which
# is packed into the app jar. Rerun it when new dependencies or features are added, commit the
# result and package the jar again. Needs a GraalVM JDK (GRAALVM_HOME or JAVA_HOME) and git.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
source "$here/common.sh"
source "$here/scenarios.sh"

jar="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
meta="${2:-$root/resources/META-INF/native-image/com.fantamomo/git-rewriter}"
mkdir -p -- "$meta"
meta="$(cd "$meta" && pwd)"

work="$(mktemp -d)"
trap 'cd / && rm -rf -- "$work"' EXIT

classpath="$(extract_classpath "$jar" "$work")"
java="$(tool java)"
# The filter leaves out the classes the JVM uses to verify a signed jar, should one stay on the
# classpath: native-image cannot build an image that holds certificates.
agent="-agentlib:native-image-agent=config-merge-dir=$(native_path "$meta"),access-filter-file=$(native_path "$here/access-filter.json")"

launch() { "$java" "$agent" -cp "$classpath" "$MAIN_CLASS" "$@"; }

run_scenarios
echo "Metadata merged into $meta"
