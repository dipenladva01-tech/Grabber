#!/bin/sh
# Signs rules/rules.json into rules/rules.signed, the file phones download.
# Raise "version" in rules.json first; phones ignore anything that isn't newer.
set -e
cd "$(dirname "$0")/.."
KEY="${GRABBER_RULES_KEY:-$HOME/.linksaver/grabber-rules-key.pem}"
SIG=$(openssl dgst -sha256 -sign "$KEY" rules/rules.json | base64 | tr -d '\n')
{ printf '%s\n' "$SIG"; cat rules/rules.json; } > rules/rules.signed
echo "Signed. Run ./gradlew test, then commit and push both files."
