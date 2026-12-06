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
#
# Each reading is a command of its own and not the head of a pipeline, whose status would be that
# of its last command: a reading the tool fails at stops this, whatever it had printed by then.
set -eu

written=$1
component=$2

read=$(mktemp)
said=$(mktemp)
held=$(mktemp)
trap 'rm -f "$read" "$said" "$held"' EXIT

wasm-tools component wit "$written" > "$read"
wasm-tools component wit "$component" > "$held"
sed -e '/^\/\/\//d' -e 's/^world [a-z0-9-]* {$/world root {/' "$read" > "$said"

if ! diff "$said" "$held"; then
    echo "$written and $component do not say one interface" >&2
    exit 1
fi
