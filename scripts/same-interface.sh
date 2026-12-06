#!/bin/sh
# Whether the WIT a compile wrote and the component it wrote say one interface.
#
#     scripts/same-interface.sh <written.wit> <component.wasm>
#
# Both are read by wasm-tools and printed by it, so what is compared is what the tool takes each
# to say and not how either was written down: every package, interface, type, function, import
# and export, in the order declared. Two things differ by construction and are left out: the
# text's comment, which a component does not carry, and the world's name, which a component read
# back has no name for and the tool calls root.
set -eu

written=$1
component=$2

said=$(mktemp)
held=$(mktemp)
trap 'rm -f "$said" "$held"' EXIT

wasm-tools component wit "$written" | grep -v '^///' | sed 's/^world [a-z0-9-]* {$/world root {/' > "$said"
wasm-tools component wit "$component" > "$held"

if ! diff "$said" "$held"; then
    echo "$written and $component do not say one interface" >&2
    exit 1
fi
