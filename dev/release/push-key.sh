#!/usr/bin/env bash
# Hands the build the public key of the push gateway named in SEND_PUSH_GATEWAY, as the gateway itself gives it
# (push-gateway/README.md): copied by hand, one wrong character would leave every phone without push. Without a
# gateway there is nothing to do, and the build doesn't offer Google's push. Adds SEND_PUSH_VAPID to $GITHUB_ENV.
set -euo pipefail

[ -n "${SEND_PUSH_GATEWAY:-}" ] || { echo "No push gateway configured."; exit 0; }
answer=$(curl --fail --silent --show-error --retry 5 --retry-all-errors --max-time 20 "$SEND_PUSH_GATEWAY")
key=$(jq -er '.vapid' <<<"$answer") || { echo "::error::The push gateway names no key." >&2; exit 1; }
# An uncompressed P-256 point: what Google's push service takes, and nothing that merely looks like it.
node -e '
  const bytes = Buffer.from(process.argv[1], "base64url");
  if (bytes.length !== 65 || bytes[0] !== 4) throw new Error("not an uncompressed P-256 key");
  const [x, y] = [bytes.subarray(1, 33), bytes.subarray(33)].map((part) => part.toString("base64url"));
  require("node:crypto").createPublicKey({ key: { kty: "EC", crv: "P-256", x, y }, format: "jwk" });
' "$key" || { echo "::error::The push gateway names a key that is none." >&2; exit 1; }
echo "SEND_PUSH_VAPID=$key" >> "$GITHUB_ENV"
echo "Push gateway key: $key"
