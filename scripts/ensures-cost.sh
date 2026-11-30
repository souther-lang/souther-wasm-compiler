#!/bin/sh
# CPU time a call takes, by how many rules a behavior ensures and how many leaves its guards cover.
#
#     scripts/ensures-cost.sh [checkout] [seconds]
#
# Each call folds over 200 values and calls the held behavior once for each (EnsuresBench), which
# prints the CPU time of its thread over the calls it counted, divided by how many it made. Needs
# `mvn test-compile` and target/classpath.txt, as scripts/leaf-position.sh does.
set -eu

checkout=${1:-.}
seconds=${2:-6}
classpath="$checkout/target/classes:$checkout/target/test-classes:$(cat "$checkout/target/classpath.txt")"

cell() {
    work=$1; rules=$2; leaves=$3
    each=$(java -Xmx256m -Xss4m -cp "$classpath" souther.wasm.bench.EnsuresBench \
        "$work" "$rules" "$leaves" "$seconds" | awk '/^CPU_MS_PER_CALL/ {print $2}')
    echo "$work,$rules,$leaves,$each"
}

echo "work,rules,leaves,cpu_ms_per_call"
for rules in 0 1 2 4 8; do
    cell always "$rules" 0
done
for leaves in 4 48 96; do
    for rules in 0 1 2 4 8; do
        cell case "$rules" "$leaves"
    done
done
