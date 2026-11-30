#!/bin/sh
# CPU time a call takes, by how many rules a behavior ensures and how many leaves its guards cover,
# read from JFR as scripts/jfr-leaf-position.sh reads it.
#
#     scripts/jfr-ensures.sh [checkout] [seconds]
#
# Each call folds over 200 values and calls the held behavior once for each (EnsuresBench). Needs
# `mvn test-compile` and target/classpath.txt, as scripts/jfr-leaf-position.sh does.
set -eu

checkout=${1:-.}
seconds=${2:-6}
# Where the JVM on the PATH lives, as it says itself: following the link to `java` finds the JDK on
# Linux and only the launcher stub in /usr/bin on macOS, which has no `jfr` beside it.
java_home=${JAVA_HOME:-$(java -XshowSettings:properties -version 2>&1 | awk -F' = ' '/java.home/ {print $2}')}
recording=$(mktemp -d)/bench.jfr
classpath="$checkout/target/classes:$checkout/target/test-classes:$(cat "$checkout/target/classpath.txt")"

cell() {
    work=$1; rules=$2; leaves=$3
    calls=$("$java_home/bin/java" -Xmx256m -Xss4m \
        -XX:StartFlightRecording=filename="$recording",settings=profile \
        -cp "$classpath" souther.wasm.bench.EnsuresBench "$work" "$rules" "$leaves" "$seconds" \
        2>/dev/null | awk '/^CALLS/ {print $2}')
    samples=$("$java_home/bin/jfr" summary "$recording" | awk '/jdk.ExecutionSample/ {print $2}')
    echo "$work,$rules,$leaves,$calls,$samples,$(echo "scale=3; $samples * 10 / $calls" | bc)"
}

echo "work,rules,leaves,calls,samples,cpu_ms_per_call"
for rules in 0 1 2 4 8; do
    cell always "$rules" 0
done
for leaves in 4 48 96; do
    for rules in 0 1 2 4 8; do
        cell case "$rules" "$leaves"
    done
done
