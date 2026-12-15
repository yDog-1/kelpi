#!/usr/bin/env bash
set -euo pipefail
umask 077
w=$(dirname "$(realpath "$0")")
openssl=${OPENSSL:-openssl}
: > "$w/fixture.jsonl"
mkdir -p "$w/fixture"
env TMPDIR="$w/fixture" python3 docs/evidence/a02/fixture.py > "$w/fixture.jsonl" 2>"$w/fixture.stderr" < /dev/null &
pid=$!
echo "$pid" > "$w/fixture.pid"
cleanup_failure() { kill -TERM "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; rm -f "$w/client.pem" "$w/client.encrypted.pk8" "$w/synthetic-passphrase"; }
trap cleanup_failure ERR
for ((i=0; i<200; i++)); do
    test -s "$w/fixture.jsonl" && break
    kill -0 "$pid"
    sleep 0.1
done
client=$(python3 -c 'import json,sys; print(json.loads(open(sys.argv[1]).readline())["clientKey"])' "$w/fixture.jsonl")
test "${client#"$w/fixture/"}" != "$client"
cp "$client" "$w/client.pem"
ssh-keygen -q -p -m PEM -P '' -N '' -f "$w/client.pem" >/dev/null
"$openssl" rand -hex 24 > "$w/synthetic-passphrase"
"$openssl" pkcs8 -topk8 -v2 aes-256-cbc -in "$w/client.pem" -out "$w/client.encrypted.pk8" -passout "file:$w/synthetic-passphrase"
read -r header < "$w/client.encrypted.pk8"
test "$header" = '-----BEGIN ENCRYPTED PRIVATE KEY-----'
"$openssl" asn1parse -in "$w/client.encrypted.pk8" | grep -E 'OBJECT.*:(PBES2|PBKDF2|aes-256-cbc|hmacWithSHA256)' > "$w/pkcs8-format.log"
rm -f "$w/client.pem"
trap - ERR
