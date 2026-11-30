#!/bin/sh
# CPU time a call takes, by how many leaves a sum has and where the leaf is.
#
#     scripts/leaf-position.sh [checkout] [seconds]
#
# For each cell this starts a JVM and runs souther.wasm.bench.LeafPositionBench in it, which prints
# the CPU time of its thread over the calls it counted, divided by how many it made. The checkout
# needs `mvn test-compile` done and the class dependencies in target/classpath.txt
# (`mvn dependency:build-classpath -Dmdep.outputFile=target/classpath.txt`).
set -eu

checkout=${1:-.}
seconds=${2:-6}
classpath="$checkout/target/classes:$checkout/target/test-classes:$(cat "$checkout/target/classpath.txt")"

cell() {
    work=$1; size=$2; position=$3
    each=$(java -Xmx256m -Xss4m -cp "$classpath" souther.wasm.bench.LeafPositionBench \
        "$work" "$size" "$position" "$seconds" | awk '/^CPU_MS_PER_CALL/ {print $2}')
    echo "$work,$size,$position,$each"
}

echo "work,leaves_or_fields,position,cpu_ms_per_call"
for leaves in 2 4 48 96; do
    for where in first middle last; do
        case $where in first) p=0;; middle) p=$((leaves / 2));; last) p=$((leaves - 1));; esac
        for work in read write build sort match; do
            cell "$work" "$leaves" "$p"
        done
    done
done
for fields in 4 16 48; do
    cell product "$fields" 0
done
